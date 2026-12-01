"""Run the actual client and server only on the authorized ephemeral GitHub runner."""
import hashlib
import json
import os
import pathlib
import shlex
import shutil
import signal
import subprocess
import time
import zipfile

if os.environ.get("GITHUB_ACTIONS") != "true":
    raise SystemExit("This verification is restricted to hosted GitHub Actions.")

root = pathlib.Path.cwd().resolve()
server_dir = root / "runs/server"
client_dir = root / "runs/client"
server_dir.mkdir(parents=True, exist_ok=True)
client_dir.mkdir(parents=True, exist_ok=True)
client_evidence_dir = client_dir / "ci-client"
client_evidence_dir.mkdir(parents=True, exist_ok=True)


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def generated_launch(path):
    """Read the known MDG 2.0.149 Unix format without executing generated shell text."""
    environment = {}
    command = None
    working_directory = None
    for raw_line in path.read_text().splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            tokens = shlex.split(line)
            require(len(tokens) == 2 and "=" in tokens[1], f"Unknown MDG export format in {path}")
            name, value = tokens[1].split("=", 1)
            environment[name] = value
            continue
        lexer = shlex.shlex(line, posix=True, punctuation_chars="();")
        lexer.whitespace_split = True
        lexer.commenters = ""
        tokens = list(lexer)
        require(command is None and len(tokens) == 12 and tokens[:2] == ["(", "cd"]
                and tokens[3:5] == [";", "exec"] and tokens[-1] == ")",
                f"Unknown MDG launch format in {path}")
        working_directory = pathlib.Path(tokens[2]).resolve()
        command = tokens[5:-1]
    require(command is not None and len(command) == 6, f"No MDG Java launch in {path}")
    require(command[4] == "net.neoforged.devlaunch.Main"
            and command[3].startswith("-Dfml.modFolders=")
            and all(command[index].startswith("@") for index in (1, 2, 5)),
            f"Unexpected MDG Java argument structure in {path}")
    groups = []
    for part in command[3].split("=", 1)[1].split(os.pathsep):
        require("%%" in part, f"Ungrouped MDG mod path in {path}")
        name, location = part.split("%%", 1)
        groups.append((name, pathlib.Path(location).resolve()))
    own_paths = [location for name, location in groups if name == "easierstarter"]
    require(own_paths, f"No easierstarter mod group in {path}")
    return {"source": path, "environment": environment, "command": command,
            "working_directory": working_directory, "groups": groups, "own_paths": own_paths}


def java_arg(value):
    """Quote one Java @argument-file token using the launcher's double-quote rules."""
    require("\n" not in value and "\r" not in value, "Newline in a launch argument")
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


def packaged_launch(parsed, role, artifact, expected_hash, probe_root, all_loose_paths):
    command = list(parsed["command"])
    classpath_source = pathlib.Path(command[1][1:])
    classpath_tokens = shlex.split(classpath_source.read_text(), comments=True)
    require(len(classpath_tokens) == 2 and classpath_tokens[0] == "-classpath",
            f"Unknown MDG classpath argument-file format: {classpath_source}")
    original_classpath = [pathlib.Path(part).resolve() for part in classpath_tokens[1].split(os.pathsep)]
    require(all(path in original_classpath for path in parsed["own_paths"]),
            f"An original {role} mod output is absent from its runtime classpath")
    runtime_classpath = [path for path in original_classpath
                         if path not in all_loose_paths and path not in (artifact, probe_root)]
    runtime_classpath.extend((artifact, probe_root))
    require(not any(path in all_loose_paths for path in runtime_classpath), "Loose production output retained")
    # VM/program argument files must not contain a second, unhandled reference to loose mod output.
    # The 2.0.149 generated format stores these outputs only in the classpath and mod group.
    for index in (2, 5):
        content = pathlib.Path(command[index][1:]).read_text()
        require(not any(str(path) in content for path in all_loose_paths),
                f"Unexpected loose mod output in {role} auxiliary arguments")
    launch_dir = root / "build/packaged-client-probe"
    launch_dir.mkdir(parents=True, exist_ok=True)
    classpath_file = launch_dir / f"{role}-classpath.args"
    classpath_file.write_text("-classpath\n" + java_arg(os.pathsep.join(map(str, runtime_classpath))) + "\n")
    command[1] = "@" + str(classpath_file)
    groups = [(name, location) for name, location in parsed["groups"] if name != "easierstarter"]
    groups.extend((("easierstarter", artifact), ("easierstarter", probe_root)))
    mod_folders = os.pathsep.join(name + "%%" + str(location) for name, location in groups)
    command[3] = "-Dfml.modFolders=" + mod_folders
    command[4:4] = ["-Deasierstarter.ci.artifact=" + str(artifact),
                    "-Deasierstarter.ci.artifactSha256=" + expected_hash,
                    "-Deasierstarter.ci.probeRoot=" + str(probe_root),
                    "-Deasierstarter.ci.excludedRoots=" + os.pathsep.join(map(str, sorted(all_loose_paths)))]
    environment = dict(parsed["environment"])
    environment.pop("MOD_CLASSES", None)
    require(not any(str(path) in value for path in all_loose_paths for value in environment.values()),
            f"Unhandled loose mod output in {role} launch environment")
    script = launch_dir / f"run-{role}-packaged.sh"
    lines = ["#!/usr/bin/env bash", "set -euo pipefail", "unset MOD_CLASSES"]
    lines.extend("export " + shlex.quote(name + "=" + value) for name, value in environment.items())
    lines.extend(("cd " + shlex.quote(str(parsed["working_directory"])),
                  "exec " + " ".join(map(shlex.quote, command))))
    script.write_text("\n".join(lines) + "\n")
    return script, {"generatedScript": str(parsed["source"]), "packagedScript": str(script),
                    "removedLooseOutputs": sorted(map(str, all_loose_paths)),
                    "runtimeClasspath": list(map(str, runtime_classpath)), "modFolders": mod_folders}


jars = list((root / "build/libs").glob("*.jar"))
require(len(jars) == 1, f"Expected one unchanged distributable JAR, found: {jars}")
artifact = jars[0].resolve()
artifact_hash = sha256(artifact)
with zipfile.ZipFile(artifact) as archive:
    require("dev/anya/easierstarter/EasierStarter.class" in archive.namelist(), "Addon entry point missing from JAR")
    require(not any(name.startswith("dev/anya/easierstarter/ci/") for name in archive.namelist()),
            "Distributable unexpectedly includes CI helpers")
    source = json.loads(archive.read("presets/unyielding.json"))

server_generated = list((root / "build").rglob("runServer.sh"))
client_generated = list((root / "build").rglob("runClient.sh"))
require(len(server_generated) == len(client_generated) == 1, "Generated client/server launch scripts are ambiguous")
server_launch = generated_launch(server_generated[0])
client_launch = generated_launch(client_generated[0])
require(server_launch["working_directory"] == server_dir and client_launch["working_directory"] == client_dir,
        "Generated launches do not target the disposable client/server directories")
loose_paths = set(server_launch["own_paths"]) | set(client_launch["own_paths"])
require(all(path.is_dir() for path in loose_paths), "Original mod group should contain loose build directories")
probe_root = root / "build/ci-probe-only"
if probe_root.exists():
    shutil.rmtree(probe_root)
probe_root.mkdir(parents=True)
probe_entries = {}
prefix = pathlib.Path("dev/anya/easierstarter/ci")
for loose in sorted(loose_paths):
    for source_file in sorted((loose / prefix).rglob("*.class")):
        require(not source_file.is_symlink(), "CI class source must be a regular build file")
        relative = source_file.relative_to(loose)
        target = probe_root / relative
        digest = sha256(source_file)
        key = relative.as_posix()
        require(key not in probe_entries or probe_entries[key] == digest, "Conflicting CI helper class outputs")
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source_file, target)
        require(sha256(target) == digest, "CI helper copy changed its bytes")
        probe_entries[key] = digest
for required in ("ClientProbe.class", "ServerProbe.class", "PackagedArtifactEvidence.class"):
    require((prefix / required).as_posix() in probe_entries, f"Required CI helper missing: {required}")
require(all(path.relative_to(probe_root).as_posix().startswith(prefix.as_posix() + "/")
            and path.suffix == ".class" for path in probe_root.rglob("*") if path.is_file()),
        "CI helper directory contains production files")
server_script, server_input = packaged_launch(server_launch, "server", artifact, artifact_hash, probe_root, loose_paths)
client_script, client_input = packaged_launch(client_launch, "client", artifact, artifact_hash, probe_root, loose_paths)
artifact_audit = {"artifact": str(artifact), "bytes": artifact.stat().st_size, "sha256Before": artifact_hash,
                  "ciClassHashes": probe_entries, "serverLaunch": server_input, "clientLaunch": client_input}
audit_path = client_evidence_dir / "packaged-artifact-inputs.json"
audit_path.write_text(json.dumps(artifact_audit, indent=2) + "\n")
print(f"Testing unchanged packaged addon: {artifact.name} SHA-256 {artifact_hash}", flush=True)

config_dir = server_dir / "config/easierstarter"
config_dir.mkdir(parents=True, exist_ok=True)
reference = [e["properties"] for r in source["regions"] for e in r["entries"]]
fixture = {"schemaVersion": 1, "allowStarterOnJoin": True, "promptStarterOnceOnly": True, "useConfigStarters": True, "regions": []}
for count in (15, 16, 20):
    region_id = f"ci{count}"
    entries = [{"id": f"{region_id}-{i+1:02d}", "properties": reference[i]} for i in range(count)]
    entries[-1]["properties"] = "Zorua level=10 Hisuian" if count == 20 else "Vulpix Alolan level=10"
    fixture["regions"].append({"id": region_id, "name": f"CI {count} slots", "order": count,
                               "displayName": f"CI {count} slots", "entries": entries, "randomStarter": False})
(config_dir / "roster.json").write_text(json.dumps(fixture, indent=2) + "\n")
(server_dir / "eula.txt").write_text("eula=true\n")
(server_dir / "server.properties").write_text(
    "server-ip=127.0.0.1\nserver-port=25565\nonline-mode=false\nenforce-secure-profile=false\n"
    "use-native-transport=false\nview-distance=2\nsimulation-distance=2\nspawn-protection=0\n"
    "level-type=minecraft:flat\ngenerate-structures=false\ndifficulty=peaceful\ngamemode=creative\n"
    "max-tick-time=180000\nlevel-seed=1\nspawn-animals=false\nspawn-monsters=false\n")
(client_dir / "options.txt").write_text(
    "renderDistance:2\nsimulationDistance:2\ngraphicsMode:0\nmipmapLevels:0\nparticles:2\n"
    "renderClouds:false\nenableVsync:false\nmaxFps:30\nskipMultiplayerWarning:true\n"
    "onboardAccessibility:false\nnarrator:0\nsoundCategory_master:0.0\ntutorialStep:none\n")
server_log = root / "build/client-probe-server.log"
client_log = root / "build/client-probe-client.log"
server_evidence_path = server_dir / "client-network-server-evidence.json"
client_result_path = client_evidence_dir / "result.json"
server_evidence_path.unlink(missing_ok=True)
client_result_path.unlink(missing_ok=True)


def await_server_evidence(seconds=20):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if server_evidence_path.is_file():
            try:
                return json.loads(server_evidence_path.read_text())
            except json.JSONDecodeError:
                pass  # A logout callback may still be completing its small evidence write.
        time.sleep(0.25)
    return None


with server_log.open("w") as slog, client_log.open("w") as clog:
    server = subprocess.Popen(["bash", str(server_script)], stdin=subprocess.PIPE, stdout=slog, stderr=subprocess.STDOUT,
                              text=True, start_new_session=True)
    client = None
    try:
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            if server.poll() is not None:
                raise RuntimeError(f"Disposable server exited early ({server.returncode}); see {server_log}")
            if "Done (" in server_log.read_text(errors="replace"):
                break
            time.sleep(1)
        else:
            raise RuntimeError("Disposable server did not become ready within four minutes")
        # A deterministic daylight world makes the no-dimming UI evidence readable.
        # These console commands apply only to the disposable loopback CI world.
        server.stdin.write("time set noon\nweather clear\ngamerule doDaylightCycle false\n"
                           "gamerule doWeatherCycle false\ngamerule doMobSpawning false\n"
                           "gamerule spawnRadius 0\nsetworldspawn 0 -60 0\n")
        server.stdin.flush()
        print("Disposable server ready; starting the actual rendered client.", flush=True)
        env = dict(os.environ, LIBGL_ALWAYS_SOFTWARE="1", ALSOFT_DRIVERS="null")
        client = subprocess.Popen(["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24", "bash", str(client_script)],
                                  stdout=clog, stderr=subprocess.STDOUT, env=env, start_new_session=True)
        client.wait(timeout=600)
        # Let the real disconnect reach the server before stopping it and clearing the service.
        server_report = await_server_evidence()
        require(client_result_path.is_file(), f"Rendered client did not write result.json; see {client_log}")
        client_report = json.loads(client_result_path.read_text())
        require(client_report.get("passed") is True,
                f"Rendered client probe did not pass (exit {client.returncode}); see {client_log}")
        require(client.returncode == 0, f"Rendered client exited abnormally ({client.returncode})")
        require(server_report is not None and server_report.get("passed") is True,
                f"Actual server party/receipt evidence did not pass; see {server_log}")
        require(client_report.get("clientPokemonIdentityFingerprint") == server_report.get("pokemonIdentityFingerprint")
                and client_report.get("clientPokemonIdentityFingerprint"),
                "Client and server did not observe the same granted Pokémon identity")
        require(client_report.get("confirmedEntryId") == server_report.get("entryId"),
                "Server committed another entry than the shown Random result")
        require(client_report.get("randomPreviewMatchesGrantedPokemon") is True
                and client_report.get("randomResultShownBeforeConfirmation") is True
                and client_report.get("confirmationCancelDidNotGrant") is True,
                "Random preview/confirmation did not complete through the real client")
        client_report["clientServerPokemonIdentityMatches"] = True
        server_report["clientServerPokemonIdentityMatches"] = True
        client_report.pop("clientPokemonIdentityFingerprint", None)
        server_report.pop("pokemonIdentityFingerprint", None)
        client_result_path.write_text(json.dumps(client_report, indent=2) + "\n")
        server_evidence_path.write_text(json.dumps(server_report, indent=2) + "\n")
        for role, report in (("client", client_report), ("server", server_report)):
            runtime = report.get("packagedArtifact", {})
            require(runtime.get("sha256") == artifact_hash and runtime.get("primaryFile") == str(artifact),
                    f"{role} did not verify the exact packaged addon artifact")
        artifact_audit["clientAndServerVerifiedExactJar"] = True
        artifact_audit["clientServerPokemonIdentityMatches"] = True
        print("Actual rendered client/server probe passed.", flush=True)
        captures = client_report.get("captures", [])
        expected_captures = 13 + 2 + 2 + 3  # final entries, held drags, world baseline/picker pair, Random/confirm/post-grant
        require(len(captures) == expected_captures, "Required roulette screenshots are incomplete")
        require(client_report.get("outsideChromeWorldUndimmed") is True,
                "Paired actual-frame world comparison did not pass")
        for capture in captures:
            image = client_evidence_dir / capture["file"]
            require(image.is_file() and sha256(image) == capture["sha256"],
                    "Original capture bytes differ from the client-side screenshot receipt")
        manifest = {
            "run": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/" + os.environ["GITHUB_RUN_ID"],
            "runId": os.environ["GITHUB_RUN_ID"], "commit": os.environ["GITHUB_SHA"],
            "jar": artifact.name, "jarSha256": artifact_hash, "jarBytes": artifact.stat().st_size,
            "namedEvidenceArtifact": "easier-starter-evidence-" + os.environ["GITHUB_SHA"],
            "scope": client_report["scope"], "separateVisualDemo": False,
            "syntheticFixture": "Three disposable test regions containing 15, 16 and 20 slots; full Unyielding pack gameplay is not claimed",
            "spriteScope": "Static pixel portraits cached from the installed Cobblemon renderer with server-authored species/aspects; no standalone Cobblemon assets are bundled",
            "originalCaptures": captures,
            "results": "runs/client/ci-client/result.json and runs/server/client-network-server-evidence.json record actual real-client grants and rejection outcomes",
            "headlessEvidence": {
                "screenshots": False,
                "scope": "JUnit and actual-server GameTests use headless execution; simulated reconnect/concurrency coverage is not client footage",
                "reports": ["build/test-results/test/", "runs/gameTestServer/easierstarter-runtime-evidence.json"]},
            "privacy": "No player/world saves or inspection tokens are included; transient client/server identity fingerprints are removed after equality verification"
        }
        (client_evidence_dir / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
        (client_evidence_dir / "README.txt").write_text(
            "EASIER STARTER - ROULETTE REVISION ORIGINAL IN-GAME EVIDENCE\n"
            + "Run: " + manifest["run"] + "\nCommit: " + manifest["commit"]
            + "\nJAR: " + artifact.name + "\nSHA-256: " + artifact_hash + "\n\n"
            + manifest["scope"] + "\n" + manifest["syntheticFixture"] + "\n"
            + manifest["spriteScope"] + "\n\n"
            + "Screenshots show actual frames: a paired no-screen/picker world baseline, mid-drag, final-entry snap at 13 size/scale combinations, "
              "shown server Random result, explicit confirmation, and returned world after grant. "
              "The final world frame is not a storage inspection; synchronized party and committed receipt checks are in the results.\n\n"
            + "HEADLESS: no screenshots for unit tests, 21-entry rejection, permission/reload and simulated reconnect/concurrency checks.\n\n"
            + "\n".join(capture["file"] + " - " + capture["scenario"] for capture in captures) + "\n")
    finally:
        if client is not None and client.poll() is None:
            os.killpg(client.pid, signal.SIGTERM)
            try:
                client.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(client.pid, signal.SIGKILL)
        if server.poll() is None:
            if client is not None and client.poll() is not None and not server_evidence_path.is_file():
                await_server_evidence()
            try:
                server.stdin.write("stop\n")
                server.stdin.flush()
                server.wait(timeout=45)
            except (BrokenPipeError, subprocess.TimeoutExpired):
                os.killpg(server.pid, signal.SIGTERM)
        for evidence_path in (client_result_path, server_evidence_path):
            if evidence_path.is_file():
                try:
                    public_report = json.loads(evidence_path.read_text())
                    public_report.pop("clientPokemonIdentityFingerprint", None)
                    public_report.pop("pokemonIdentityFingerprint", None)
                    evidence_path.write_text(json.dumps(public_report, indent=2) + "\n")
                except json.JSONDecodeError:
                    pass
        artifact_audit["sha256After"] = sha256(artifact)
        artifact_audit["artifactBytesUnchanged"] = artifact_audit["sha256After"] == artifact_hash
        audit_path.write_text(json.dumps(artifact_audit, indent=2) + "\n")
        require(artifact_audit["artifactBytesUnchanged"], "The distributable JAR changed during client/server acceptance")
