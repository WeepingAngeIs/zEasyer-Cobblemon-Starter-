"""Focused full-source-roster and real reconnect checks; reuse the exact green beta.2 JAR.

Packaged-launch utilities retain the existing hosted_client.py launch format.
No completed synthetic matrix, unit suite, or GameTests run in this path.
"""
import hashlib
import json
import os
import pathlib
import re
import shlex
import shutil
import signal
import subprocess
import time
import zipfile

if os.environ.get("GITHUB_ACTIONS") != "true":
    raise SystemExit("This verification is restricted to hosted GitHub Actions.")
if os.environ.get("EASIER_STARTER_FIRST_PICK_SCALE") not in (None, "3"):
    raise SystemExit("Only the approved focused GUI scale 3 case is supported.")
FOCUSED_SCALE3 = os.environ.get("EASIER_STARTER_FIRST_PICK_SCALE") == "3"
CLEARANCE = os.environ.get("EASIER_STARTER_CONFIRMATION_CLEARANCE") == "1"
COMPACT = os.environ.get("EASIER_STARTER_COMPACT_CHOICE") == "1"
COMPACT_CLEARANCE = os.environ.get("EASIER_STARTER_COMPACT_CLEARANCE") == "1"
BETA4_MOUSE = os.environ.get("EASIER_STARTER_BETA4_MOUSE") == "1"
BETA4_REJOIN = os.environ.get("EASIER_STARTER_BETA4_REJOIN") == "1"
BETA4_RANDOM = os.environ.get("EASIER_STARTER_BETA4_RANDOM") == "1"
BETA4_BACK = os.environ.get("EASIER_STARTER_BETA4_BACK") == "1"
BETA4_NATIVE = BETA4_MOUSE or BETA4_REJOIN or BETA4_RANDOM or BETA4_BACK
if BETA4_NATIVE and (not FOCUSED_SCALE3 or CLEARANCE or COMPACT or COMPACT_CLEARANCE):
    raise SystemExit("Beta.4 native input verification must run alone in the approved fixture.")
if BETA4_REJOIN and BETA4_MOUSE:
    raise SystemExit("Native rejoin must not repeat the completed mouse layout scope.")
if BETA4_RANDOM and (BETA4_MOUSE or BETA4_REJOIN):
    raise SystemExit("Native Random must run as its own focused scope.")
if BETA4_BACK and (BETA4_MOUSE or BETA4_REJOIN or BETA4_RANDOM):
    raise SystemExit("Native Back and reselection must run as its own focused scope.")
if COMPACT_CLEARANCE and not COMPACT:
    raise SystemExit("Compact clearance requires the compact fixture.")
if COMPACT and (FOCUSED_SCALE3 or CLEARANCE):
    raise SystemExit("The compact keyboard choice must run alone, without the passed scale-3 case.")
if CLEARANCE and not FOCUSED_SCALE3:
    raise SystemExit("Confirmation clearance must use the approved GUI scale 3 fixture.")

root = pathlib.Path.cwd().resolve()
server_dir = root / "runs/server"
client_dir = root / "runs/client"
server_dir.mkdir(parents=True, exist_ok=True)
client_dir.mkdir(parents=True, exist_ok=True)
client_evidence_dir = root / ("build/beta4-back-evidence" if BETA4_BACK else "build/beta4-random-evidence" if BETA4_RANDOM else "build/beta4-rejoin-evidence" if BETA4_REJOIN else "build/beta4-mouse-evidence" if BETA4_MOUSE else "build/compact-choice-evidence" if COMPACT else "build/confirmation-clearance-evidence" if CLEARANCE else
                              "build/first-pick-scale-evidence" if FOCUSED_SCALE3 else "build/unyielding-reconnect-evidence")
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
print(f"Testing exact packaged addon: {artifact.name} SHA-256 {artifact_hash}", flush=True)

CANDIDATE_COMMIT = "490d6ab7a326aba9ec60630cf551bb0deba77008" if BETA4_NATIVE else os.environ["GITHUB_SHA"] if CLEARANCE or COMPACT_CLEARANCE else "9759456e1c996e4e593c6b1dbf7fa60e58d09750" if COMPACT else "e884239df15756fa7f244754247d358b8fe41634"
BASELINE_RUN = "46934861304" if BETA4_NATIVE else "46851644681" if COMPACT else "46731529341"
CANDIDATE_BUILD_RUN = os.environ["GITHUB_RUN_ID"] if CLEARANCE or COMPACT_CLEARANCE else BASELINE_RUN
candidate_comparison = json.loads((root / ("build/compact-clearance-input.json" if COMPACT_CLEARANCE else "build/confirmation-clearance-input.json")).read_text()) if CLEARANCE or COMPACT_CLEARANCE else None
EXPECTED_JAR = "5a53efab74e81e8abc8cbf30ad76a34c32f1fc0c0369a62bc225bea4309a635b" if BETA4_NATIVE else candidate_comparison["sha256"] if CLEARANCE or COMPACT_CLEARANCE else "8f8dccae610914267376db6fa0dedc04d2ef454a15c9b2d2cf3ce9beabceaf34" if COMPACT else "56cec0d118d14cbbcac2d04969c6027b5e27024a2a56729660d659569d9e741c"
EXPECTED_SOURCE = "591835a82ae1bfdc72ef8e07292eae6ea82cd9cd2c2f5971bc41263907d24e6d"
if CLEARANCE or COMPACT_CLEARANCE:
    require(candidate_comparison["commit"] == CANDIDATE_COMMIT
            and candidate_comparison["run_id"] == CANDIDATE_BUILD_RUN
            and candidate_comparison["file"] == artifact.name
            and candidate_comparison["bytes"] == artifact.stat().st_size
            and candidate_comparison["serverGrantNetworkAndRosterBytesUnchanged"] is True,
            "New candidate comparison does not match this exact hosted build")
    (client_evidence_dir / "candidate-comparison.json").write_text(json.dumps(candidate_comparison, indent=2) + "\n")
else:
    require(artifact.stat().st_size == (108683 if BETA4_NATIVE else 108594 if COMPACT else 107858), "Previously green candidate artifact size changed")
    if BETA4_NATIVE:
        require(artifact.name == "Easier-Cobblemon-Starter-0.1.0-beta.4.jar", "Native mouse scope must use exact beta.4")
    elif COMPACT:
        require(artifact.name == "Easier-Cobblemon-Starter-0.1.0-beta.3.jar", "Compact choice must use exact beta.3")
require(artifact_hash == EXPECTED_JAR, "Focused verification must use the exact fingerprinted candidate")
if not (BETA4_REJOIN or BETA4_RANDOM or BETA4_BACK):
    source_path = root / "evidence/source/starters.json"
    require(sha256(source_path) == EXPECTED_SOURCE, "Approved source config bytes changed")
    original = json.loads(source_path.read_text())
    require(len(original["starters"]) == len(source["regions"]) == 16, "Source region count changed")
    for flag in ("allowStarterOnJoin", "promptStarterOnceOnly", "useConfigStarters"):
        require(source[flag] == original[flag], "Source behavior flag changed: " + flag)
    for before, after in zip(original["starters"], source["regions"]):
        for field in ("name", "order", "displayName", "randomStarter"):
            require(before[field] == after[field], "Source region mapping changed: " + field)
        require(before["pokemon"] == [entry["properties"] for entry in after["entries"]],
                "Source starter order or raw species/form properties changed")
    require(sum(len(region["entries"]) for region in source["regions"]) == 153, "Source starter count changed")
with zipfile.ZipFile(artifact) as archive:
    provenance = json.loads(archive.read("presets/provenance.json"))
    preset_hash = hashlib.sha256(archive.read("presets/unyielding.json")).hexdigest()
require(provenance["sourceConfigSha256"] == EXPECTED_SOURCE, "Packaged provenance differs")
dependency_root = pathlib.Path(os.environ.get("GRADLE_USER_HOME", str(pathlib.Path.home() / ".gradle")))
cobblemon_jars = list(dependency_root.glob("caches/modules-2/files-2.1/maven.modrinth/cobblemon/xsVHrAsY/**/*.jar"))
require(len(cobblemon_jars) == 1, "Exact resolved Cobblemon dependency is ambiguous")
with cobblemon_jars[0].open("rb") as stream:
    cobblemon_hash = hashlib.file_digest(stream, "sha512").hexdigest()
require(cobblemon_hash == "060579fb8ac67ddd131c9cc9076ef512cda9e66e7a584c7c82326be9ef0cbb69ce6c99ff772aa78f990dc1b771bac02f3bbba68a9c7ff68c557009c64f733d04",
        "Exact Cobblemon 1.8.4 dependency hash changed")
source_report = {
    "passed": True, "sourceConfigSha256": EXPECTED_SOURCE, "packagedPresetSha256": preset_hash,
    "sourceArchiveCopies": provenance["sourceArchiveCopies"],
    "regions": [{"id": region["id"], "name": region["name"], "entries": len(region["entries"])} for region in source["regions"]],
    "entryCount": 153, "exactOrderPropertiesFormsAndFlagsMatch": True,
    "cobblemonVersion": "1.8.4+1.21.1", "cobblemonSha512": cobblemon_hash,
    "defaultBundledPresetUsed": True,
    "scope": "Exact already-approved config from supplied Unyielding 1.0.14/1.0.15 exports; not a read of a live instance or all external pack files"
}
if BETA4_REJOIN or BETA4_RANDOM or BETA4_BACK:
    source_report = {"passed": True, "packagedPresetSha256": preset_hash,
                     "packagedProvenanceSourceSha256": EXPECTED_SOURCE,
                     "cobblemonVersion": "1.8.4+1.21.1", "cobblemonSha512": cobblemon_hash,
                     "defaultBundledPresetUsed": True, "privateRosterParityRerun": False,
                     "scope": "Immutable approved beta.4 JAR and dependency fingerprint check only; existing source parity evidence reused without rereading its separate config or accessing a private instance"}
(client_evidence_dir / "source-input.json").write_text(json.dumps(source_report, indent=2) + "\n")

# No custom roster is written. The actual addon must create its bundled default on first start.
config_path = server_dir / "config/easierstarter/roster.json"
require(not config_path.exists() and not (server_dir / "world").exists(), "Focused fixture must begin with a fresh disposable world/config")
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
private_dir = root / "build/reconnect-private"
private_dir.mkdir(parents=True, exist_ok=False)
debug_dir = root / "build/reconnect-debug"
debug_dir.mkdir(parents=True, exist_ok=True)
base_env = dict(os.environ, EASIER_STARTER_RECONNECT="1",
                EASIER_STARTER_RECONNECT_PRIVATE=str(private_dir),
                EASIER_STARTER_RECONNECT_EVIDENCE=str(client_evidence_dir),
                EASIER_STARTER_CANDIDATE_COMMIT=CANDIDATE_COMMIT,
                LIBGL_ALWAYS_SOFTWARE="1", ALSOFT_DRIVERS="null")
server = None
server_stream = None
client = None
reports = []
captures = []
server_processes = 0
baseline_identity = None


def start_server():
    global server, server_stream, server_processes
    server_processes += 1
    path = debug_dir / f"server-{server_processes}.log"
    server_stream = path.open("w")
    env = dict(base_env, EASIER_STARTER_SERVER_PROCESS=str(server_processes))
    server = subprocess.Popen(["bash", str(server_script)], stdin=subprocess.PIPE, stdout=server_stream,
                              stderr=subprocess.STDOUT, text=True, env=env, start_new_session=True)
    deadline = time.monotonic() + 240
    while time.monotonic() < deadline:
        require(server.poll() is None, "Disposable dedicated server exited during startup")
        startup = path.read_text(errors="replace")
        require("Starter roster is unavailable:" not in startup, "Addon failed to initialize its starter roster")
        # Vanilla prints Done before NeoForge's ServerStartedEvent has finished.
        # The addon validates/writes its default in that event, then logs ready.
        # Wait for that boundary; keep the exact file comparison below unchanged.
        if "Done (" in startup and "Easier Starter loaded 16 regions / 153 entries, revision " in startup:
            break
        time.sleep(1)
    else:
        raise RuntimeError("Disposable dedicated server and starter addon did not both become ready")
    require(config_path.is_file() and json.loads(config_path.read_text()) == source,
            "Actual default-created roster differs from the exact packaged source")
    server.stdin.write("time set noon\nweather clear\ngamerule doDaylightCycle false\n"
                       "gamerule doWeatherCycle false\ngamerule doMobSpawning false\n"
                       "gamerule spawnRadius 0\nsetworldspawn 0 -60 0\n")
    server.stdin.flush()
    print(f"Disposable server process {server_processes} loaded the exact 16-group/153-entry bundled roster.", flush=True)


def stop_server():
    global server, server_stream
    if server is not None and server.poll() is None:
        server.stdin.write("save-all flush\nstop\n")
        server.stdin.flush()
        server.wait(timeout=60)
        require(server.returncode == 0, "Disposable server did not shut down cleanly")
    if server_stream is not None:
        server_stream.close()
        server_stream = None
    server = None


def await_json(path, seconds=30):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if path.is_file():
            try:
                return json.loads(path.read_text())
            except json.JSONDecodeError:
                pass
        time.sleep(0.25)
    raise RuntimeError("Expected completed report missing: " + path.name)


try:
    start_server()
    for phase in (("compact-choice",) if COMPACT else ("scale3-confirm",) if FOCUSED_SCALE3 else ("before-pick", "choose", "reconnect", "restart")):
        if phase == "reconnect":
            # Operator preview runs only on the disposable fixture, after its one legitimate starter pick.
            server.stdin.write("op EasierCIBot\n")
            server.stdin.flush()
        if phase == "restart":
            stop_server()
            start_server()
        (private_dir / "current-phase.txt").write_text("beta4-grant" if BETA4_REJOIN else phase)
        log_path = debug_dir / ("client-" + phase + ".log")
        print("Starting fresh real client connection: " + phase, flush=True)
        with log_path.open("w") as stream:
            launch = (["python3", str(root / "scripts/hosted_native_mouse.py"), str(client_script)]
                      if BETA4_NATIVE else ["bash", str(client_script)])
            client = subprocess.Popen(["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24", *launch],
                                      stdout=stream, stderr=subprocess.STDOUT,
                                      env=dict(base_env, EASIER_STARTER_RECONNECT_PHASE=phase), start_new_session=True)
            client.wait(timeout=540)
        client_result_path = client_evidence_dir / phase / "result.json"
        client_report = await_json(client_result_path)
        server_report_path = client_evidence_dir / ("server-beta4-rejoin.json" if BETA4_REJOIN else "server-" + phase + ".json")
        server_report = await_json(server_report_path)
        require(client.returncode == 0 and client_report.get("passed") is True,
                f"Real client {phase} failed: {client_report.get('failure', 'missing success')}")
        require(server_report.get("passed") is True, f"Real server {phase} failed: {server_report.get('failure')}")
        for role, report in (("client", client_report), ("server", server_report)):
            runtime = report.get("packagedArtifact", {})
            require(runtime.get("sha256") == artifact_hash and runtime.get("primaryFile") == str(artifact),
                    role + " did not load the exact unchanged packaged JAR")
        require(server_report["exactBundledRosterActive"] is True, "Server changed the active source roster")
        if phase == "before-pick":
            require(client_report["exactBundledRosterReceived"] is True
                    and client_report["sixteenthRegionAndLastEntryReachedThroughUi"] is True
                    and client_report["randomResultShownWithoutGrant"] is True
                    and server_report["unconfirmedDisconnectDidNotReserveOrGrant"] is True,
                    "Full source-roster pre-grant coverage did not complete")
        else:
            ci = (private_dir / ("client-identity-" + phase + ".txt")).read_text()
            si = (private_dir / ("server-identity-beta4-rejoin.txt" if BETA4_REJOIN else "server-identity-" + phase + ".txt")).read_text()
            require(ci == si and re.fullmatch("[0-9a-f]{64}", ci), "Client and server retained different Pokemon")
            if baseline_identity is None:
                baseline_identity = ci
            require(ci == baseline_identity, "A reconnect or restart replaced the previously granted Pokemon")
            client_report["clientServerSamePokemonIdentity"] = True
            server_report["clientServerSamePokemonIdentity"] = True
            if phase == "choose":
                require(client_report["preDisconnectChoiceRejectedAfterRealReconnect"] is True
                        and client_report["freshSessionAfterRealReconnect"] is True
                        and client_report["visibleRandomCandidateGrantedExactlyOnce"] is True,
                        "Pre-grant reconnect or source-roster confirmation coverage missing")
            elif BETA4_BACK:
                cancelled = client_report["cancelledChoice"]
                replacement = client_report["namedChoice"]
                first_region = source["regions"][0]
                require(cancelled["id"] == "kanto-voltorb" and cancelled["speciesId"] == "cobblemon:voltorb"
                        and replacement["id"] == "kanto-cubone" and replacement["speciesId"] == "cobblemon:cubone"
                        and cancelled["regionId"] == replacement["regionId"] == first_region["id"]
                        and first_region["entries"][0]["id"] == cancelled["id"]
                        and first_region["entries"][1] == {"id": replacement["id"], "properties": "Cubone level=10"},
                        "Native Back/reselection did not use the two expected supplied bundled starters")
                require(all(client_report[key] is True for key in [
                    "firstNativeConfirmationOpenedWithoutGrant", "nativeBackReturnedToPickerWithoutGrant",
                    "nativeBackRetainedExactInspectionAndEntry", "nativeReselectionChangedStableEntryAndInspection",
                    "nativeConfirmOpenedWithoutGrant", "nativeReplacementConfirmationPreservesChoice",
                    "nativeFinalConfirmationSentOnce", "cancelledCandidateNotGranted",
                    "replacementCandidateGrantedExactlyOnce", "confirmedCandidateIdentityAndAppearanceMatched"])
                        and client_report["partyCountAfterBack"] == 0 and client_report["grantAcknowledgmentsAfterBack"] == 0
                        and client_report["grantAcknowledgments"] == 1 and client_report["errorAcknowledgments"] == 0,
                        "Native Back or replacement-only one-time grant observation failed")
                require(server_report["entryId"] == replacement["id"] and server_report["sourceProperties"] == "Cubone level=10"
                        and server_report["species"] == replacement["speciesId"]
                        and server_report["form"] == replacement["formName"] == "Normal"
                        and server_report["level"] == replacement["level"] == 10
                        and server_report["partyCount"] == 1 and server_report["starterSelected"] is True
                        and server_report["receiptState"] == "COMMITTED" and server_report["committedReceiptMatchesActualParty"] is True,
                        "Actual dedicated-server party/receipt does not contain only the replacement Cubone")
                native = client_report["nativeMouseInputs"]
                driver = await_json(client_evidence_dir / "native-mouse-driver.json")
                require([hit["action"] for hit in native] == ["OPEN_FIRST_CONFIRMATION", "CANCEL_BACK", "SELECT_CUBONE", "OPEN_CONFIRMATION", "CONFIRM_CHOICE"]
                        and [hit["selectedAfter"] for hit in native] == [cancelled["id"], cancelled["id"], replacement["id"], replacement["id"], replacement["id"]]
                        and driver["passed"] is True and driver["method"] == "X11 XTEST"
                        and driver["events"] == [hit["nativeReceipt"] for hit in native]
                        and all(hit["fullyInsideWindow"] is True and hit["nativeReceipt"]["inputType"] == "mouse"
                                and hit["nativeReceipt"]["pressReleasePairs"] == 1
                                and hit["nativeReceipt"]["ownedWindowVerified"] is True
                                and hit["nativeReceipt"]["directScreenInputCall"] is False for hit in native)
                        and client_report["actualScreenClickHits"] == []
                        and not any(message["status"] == "random_offer" for message in client_report["messages"]),
                        "Native Back/reselection input receipts or stable selections disagree")
                shown = client_report["captures"]
                require(len(shown) == 4 and all(capture["selectedEntryId"] == cancelled["id"]
                        and capture["shownDescriptor"] == cancelled for capture in shown[:2])
                        and shown[2]["selectedEntryId"] == replacement["id"] and shown[2]["shownDescriptor"] == replacement,
                        "Original captures do not show the cancelled and replacement starters in order")
            elif BETA4_RANDOM:
                view = client_report["randomResult"]
                region = next((region for region in source["regions"] if region["id"] == view["regionId"]), None)
                entry = next((entry for entry in region["entries"] if entry["id"] == view["id"]), None) if region else None
                require(entry is not None and client_report["randomResultBelongsToSuppliedBundledRoster"] is True
                        and client_report["randomSourceProperties"] == entry["properties"]
                        and client_report["privateRosterParityClaim"] is False,
                        "Visible Random choice does not belong to the unchanged supplied bundled roster")
                require(client_report["nativeRandomOfferCount"] == 1
                        and client_report["nativeRandomResultMatchesServerOffer"] is True
                        and client_report["randomResultShownWithoutGrant"] is True
                        and client_report["nativeConfirmOpenedWithoutGrant"] is True
                        and client_report["nativeRandomConfirmationPreservesVisibleChoice"] is True
                        and client_report["nativeFinalConfirmationSentOnce"] is True
                        and client_report["visibleRandomCandidateGrantedExactlyOnce"] is True
                        and client_report["confirmedCandidateIdentityAndAppearanceMatched"] is True
                        and client_report["grantAcknowledgments"] == 1 and client_report["errorAcknowledgments"] == 0,
                        "One native Random/Confirm path did not grant exactly its visible inspected Pokemon")
                require(server_report["entryId"] == view["id"] and server_report["sourceProperties"] == entry["properties"]
                        and server_report["species"] == view["speciesId"] and server_report["form"] == view["formName"]
                        and server_report["level"] == view["level"] and server_report["partyCount"] == 1
                        and server_report["starterSelected"] is True and server_report["receiptState"] == "COMMITTED"
                        and server_report["committedReceiptMatchesActualParty"] is True,
                        "Actual server grant differs from the visible source-roster Random choice")
                native = client_report["nativeMouseInputs"]
                driver = await_json(client_evidence_dir / "native-mouse-driver.json")
                require([hit["action"] for hit in native] == ["RANDOM_PICK", "OPEN_CONFIRMATION", "CONFIRM_CHOICE"]
                        and driver["passed"] is True and driver["method"] == "X11 XTEST"
                        and driver["events"] == [hit["nativeReceipt"] for hit in native]
                        and all(hit["selectedAfter"] == view["id"] and hit["fullyInsideWindow"] is True
                                and hit["nativeReceipt"]["inputType"] == "mouse"
                                and hit["nativeReceipt"]["pressReleasePairs"] == 1
                                and hit["nativeReceipt"]["ownedWindowVerified"] is True
                                and hit["nativeReceipt"]["directScreenInputCall"] is False for hit in native)
                        and sum(message["status"] == "random_offer" for message in client_report["messages"]) == 1,
                        "Native Random input receipts, selected result or offer count differ")
                shown = client_report["captures"][:2]
                require(len(shown) == 2 and all(capture["selectedEntryId"] == view["id"]
                        and capture["shownDescriptor"] == view for capture in shown),
                        "Random result and confirmation captures do not show the same inspected Pokemon")
            elif BETA4_REJOIN:
                first_path = client_evidence_dir / "server-beta4-grant.json"
                first = await_json(first_path)
                first_identity = (private_dir / "server-identity-beta4-grant.txt").read_text()
                require(first_identity == ci == si, "Native rejoin changed the one granted Pokemon identity")
                require(first["passed"] is True and first["packagedArtifact"]["sha256"] == artifact_hash
                        and first["connectionOrdinalInServerProcess"] == 1
                        and server_report["connectionOrdinalInServerProcess"] == 2
                        and first["serverProcess"] == server_report["serverProcess"] == "1",
                        "Native reconnect did not make exactly two connections to the same dedicated server")
                for report in (first, server_report):
                    require(report["samePlayerAcrossConnectionsInProcess"] is True
                            and report["partyCount"] == 1 and report["starterSelected"] is True
                            and report["receiptState"] == "COMMITTED" and report["committedReceiptMatchesActualParty"] is True
                            and report["starterGrantEligibilityDenied"] is True and report["committedLedgerBlocksAnotherGrant"] is True
                            and report["entryId"] == "kanto-cubone" and report["species"] == "cobblemon:cubone"
                            and report["form"] == "Normal" and report["level"] == 10,
                            "Starter identity, count, appearance, receipt or eligibility changed across native rejoin")
                    report["clientServerSamePokemonIdentity"] = True
                first_path.write_text(json.dumps(first, indent=2) + "\n")
                require(client_report["nativeDisconnectClosedConnection"] is True
                        and client_report["firstRealServerLogoutVerified"] is True
                        and client_report["nativeLoopbackAddressEntered"] is True
                        and client_report["nativeRejoinConnectedSameIdentity"] is True
                        and client_report["sameClientProcessAcrossNativeRejoin"] is True
                        and client_report["noSecondClaimScreenOrOfferAfterRejoin"] is True
                        and client_report["noStarterReminderAfterRejoin"] is True
                        and client_report["starterCountAfterRejoin"] == 1
                        and client_report["postRejoinObservedTicks"] >= 240 and client_report["postRejoinObservedSeconds"] >= 12
                        and client_report["grantAcknowledgments"] == 1 and client_report["errorAcknowledgments"] == 0,
                        "Native post-grant disconnect/rejoin protection did not complete")
                native = client_report["nativeMouseInputs"]
                driver = await_json(client_evidence_dir / "native-mouse-driver.json")
                actions = [hit["action"] for hit in native]
                expected = ["SELECT_CUBONE", "OPEN_CONFIRMATION", "CONFIRM_CHOICE", "OPEN_PAUSE", "DISCONNECT",
                            "DIRECT_CONNECT", "FILL_SERVER_ADDRESS", "JOIN_SERVER"]
                require(actions == expected or actions == expected[:5] + ["OPEN_MULTIPLAYER"] + expected[5:],
                        "Native rejoin used an unexpected input path")
                require(driver["passed"] is True and driver["method"] == "X11 XTEST"
                        and driver["events"] == [hit["nativeReceipt"] for hit in native]
                        and all(hit["nativeReceipt"]["ownedWindowVerified"] is True
                                and hit["nativeReceipt"]["directScreenInputCall"] is False for hit in native)
                        and not any(message["status"] == "random_offer" for message in client_report["messages"]),
                        "Native input receipts differ, used a direct input substitute, or invoked Random")
                reports.append({"phase": "beta4-grant", "client": phase + "/result.json", "server": first_path.name,
                                "passed": True, "partyCount": 1, "connectionOrdinal": 1, "serverProcess": "1"})
            elif BETA4_MOUSE:
                require(client_report["effectiveGuiScale"] == 3
                        and client_report["physicalWidth"] == 1280 and client_report["physicalHeight"] == 720
                        and client_report["nativeSelectionReachedExpectedStableId"] is True
                        and client_report["nativeConfirmOpenedWithoutGrant"] is True
                        and client_report["nativeFinalConfirmationSentOnce"] is True
                        and client_report["namedCandidateGrantedExactlyOnce"] is True
                        and client_report["confirmedCandidateIdentityAndAppearanceMatched"] is True
                        and client_report["grantAcknowledgments"] == 1 and client_report["errorAcknowledgments"] == 0,
                        "Exact beta.4 normal native-mouse choice did not complete")
                require(server_report["entryId"] == "kanto-cubone" and server_report["sourceProperties"] == "Cubone level=10"
                        and server_report["species"] == "cobblemon:cubone" and server_report["level"] == 10
                        and server_report["form"] == client_report["namedChoice"]["formName"]
                        and server_report["partyCount"] == 1 and server_report["receiptState"] == "COMMITTED",
                        "Native mouse grant differs from the exact inspected source Cubone")
                native = client_report["nativeMouseInputs"]
                driver = await_json(client_evidence_dir / "native-mouse-driver.json")
                require([hit["action"] for hit in native] == ["SELECT_CUBONE", "OPEN_CONFIRMATION", "CONFIRM_CHOICE"]
                        and native[0]["selectedBefore"] == "kanto-voltorb"
                        and all(hit["selectedAfter"] == "kanto-cubone" and hit["guiScale"] == 3
                                and hit["fullyInsideWindow"] is True for hit in native)
                        and native[-1]["outsideNativeReminderColumn"] is True
                        and driver["passed"] is True and driver["method"] == "X11 XTEST"
                        and driver["events"] == [hit["nativeReceipt"] for hit in native]
                        and all(hit["nativeReceipt"]["pressReleasePairs"] == 1
                                and hit["nativeReceipt"]["ownedWindowVerified"] is True
                                and hit["nativeReceipt"]["directScreenInputCall"] is False for hit in native),
                        "Native pointer path, click count or visible target differs from the driver receipts")
                clearance = client_report["confirmationClearance"]
                require(clearance["nativeReminderVisibleAndUnmodified"] is True
                        and clearance["completeWarningUnobstructed"] is True
                        and clearance["bothButtonLabelsAndHitboxesUnobstructed"] is True,
                        "Beta.4 normal native reminder / warning / button clearance was not verified")
                require(not any(message["status"] == "random_offer" for message in client_report["messages"]),
                        "Native normal choice unexpectedly used Random")
            elif phase == "compact-choice":
                require(client_report["effectiveGuiScale"] == 2
                        and client_report["physicalWidth"] == 640 and client_report["physicalHeight"] == 480
                        and client_report["confirmationDefaultedToBack"] is True
                        and client_report["tabFocusedFinalConfirmation"] is True
                        and client_report["keyboardFinalConfirmationSentOnce"] is True
                        and client_report["namedCandidateGrantedExactlyOnce"] is True
                        and client_report["confirmedCandidateIdentityAndAppearanceMatched"] is True
                        and client_report["grantAcknowledgments"] == 1 and client_report["errorAcknowledgments"] == 0,
                        "Compact normal keyboard choice did not complete")
                require(server_report["entryId"] == "kanto-cubone" and server_report["sourceProperties"] == "Cubone level=10"
                        and server_report["species"] == "cobblemon:cubone" and server_report["level"] == 10
                        and server_report["form"] == client_report["namedChoice"]["formName"]
                        and server_report["receiptState"] == "COMMITTED",
                        "Compact grant differs from its preserved normal source entry")
                keys = client_report["actualScreenKeyInputs"]
                require([key["action"] for key in keys] == ["RIGHT", "ENTER_OPEN", "TAB", "ENTER_CONFIRM"]
                        and all(key["dispatchedToActualScreen"] is True and key["guiScale"] == 2 for key in keys)
                        and all(keys[index]["keyPressedReturned"] is True for index in (0, 1, 3))
                        and keys[0]["selectedBefore"] == "kanto-voltorb" and keys[0]["selectedAfter"] == "kanto-cubone"
                        and keys[1]["focusAfter"] == "Back" and keys[2]["focusBefore"] == "Back"
                        and keys[2]["focusAfter"] == "Confirm choice"
                        and keys[3]["focusBefore"] == "Confirm choice",
                        "Normal keyboard path bypassed actual screen navigation or focus")
                clearance = client_report["confirmationClearance"]
                require(clearance["nativeReminderVisibleAndUnmodified"] is True
                        and clearance["completeWarningUnobstructed"] is True
                        and clearance["bothButtonLabelsAndHitboxesUnobstructed"] is True
                        and clearance["warningWrappedWithoutTruncation"] is True
                        and clearance["buttonsStackedWithoutOverlap"] is True,
                        "Compact wrapped warning and stacked confirmation controls were not verified")
                require(not any(message["status"] == "random_offer" for message in client_report["messages"]),
                        "Normal compact choice unexpectedly used Random")
            elif phase == "scale3-confirm":
                require(client_report["effectiveGuiScale"] == 3
                        and client_report["confirmationBackDidNotGrant" if CLEARANCE else "confirmationEscapeDidNotGrant"] is True
                        and client_report["backRetainedExactInspectionAndEntry" if CLEARANCE else "escapeRetainedExactInspectionAndEntry"] is True
                        and client_report["namedCandidateGrantedExactlyOnce"] is True
                        and client_report["confirmedCandidateIdentityAndAppearanceMatched"] is True
                        and client_report["grantAcknowledgments"] == 1
                        and client_report["errorAcknowledgments"] == 0,
                        "Focused GUI scale 3 cancel/confirmation edge did not complete")
                require(server_report["entryId"] == "galar-zorua-hisuian"
                        and server_report["species"] == "cobblemon:zorua" and server_report["form"] == "Hisui"
                        and server_report["level"] == 10 and server_report["receiptState"] == "COMMITTED",
                        "Focused named regional-form grant differs from the exact source entry")
                hits = client_report["actualScreenClickHits"]
                require([hit["button"] for hit in hits] == (["Confirm", "Back", "Confirm", "Confirm choice"] if CLEARANCE else ["Confirm", "Confirm", "Confirm choice"])
                        and all(hit["guiScale"] == 3 and hit["fullyInsideWindow"] is True for hit in hits),
                        "Final confirmation was not clicked once through visible scale 3 screen hitboxes")
                if CLEARANCE:
                    clearance = client_report["confirmationClearance"]
                    require(clearance["nativeReminderVisibleAndUnmodified"] is True
                            and clearance["completeWarningUnobstructed"] is True
                            and clearance["bothButtonLabelsAndHitboxesUnobstructed"] is True
                            and all(hit["outsideNativeReminderColumn"] is True for hit in hits if hit["button"] in ("Back", "Confirm choice")),
                            "Visible native reminder / full warning / both actual button checks did not complete")
                require(not any(message["status"] == "random_offer" for message in client_report["messages"]),
                        "Focused named choice unexpectedly used Random")
            else:
                require(client_report["priorPickPreservedAfterRealReconnect"] is True
                        and client_report["duplicateConfirmationsRejected"] == 2
                        and client_report["randomAndOpenRejectedForPriorPick"] is True,
                        "Post-grant reconnect protection did not complete")
            if phase == "reconnect":
                require(client_report["adminPreviewAfterPriorPickReadOnly"] is True
                        and client_report["adminPreviewForgedConfirmationRejected"] is True,
                        "Actual operator preview of prior-picked player did not complete")
        client_result_path.write_text(json.dumps(client_report, indent=2) + "\n")
        server_report_path.write_text(json.dumps(server_report, indent=2) + "\n")
        for capture in client_report["captures"]:
            image = client_evidence_dir / capture["file"]
            require(image.is_file() and sha256(image) == capture["sha256"], "Original capture checksum changed")
            require(capture["jarSha256"] == EXPECTED_JAR and capture["candidateCommit"] == CANDIDATE_COMMIT,
                    "Capture is attributed to another candidate")
            captures.append(capture)
        reports.append({"phase": "beta4-rejoin" if BETA4_REJOIN else phase, "client": phase + "/result.json", "server": server_report_path.name,
                        "passed": True, "partyCount": server_report["partyCount"],
                        "connectionOrdinal": server_report["connectionOrdinalInServerProcess"],
                        "serverProcess": server_report["serverProcess"]})
        print(f"Passed real connection {phase}: actual party count {server_report['partyCount']}; original captures {len(client_report['captures'])}.", flush=True)
    stop_server()
    require(len(captures) == (4 if BETA4_BACK else 3 if COMPACT or BETA4_NATIVE else 4 if FOCUSED_SCALE3 else 11), "Focused original screenshots incomplete")
    require([item["connectionOrdinal"] for item in reports] == ([1, 2] if BETA4_REJOIN else [1] if FOCUSED_SCALE3 or COMPACT else [1, 2, 3, 1]), "Real server login sequence changed")
    verification = {
        "passed": True, "file": artifact.name, "sha256": artifact_hash, "bytes": artifact.stat().st_size,
        "candidateCommit": CANDIDATE_COMMIT, "candidateBuildRun": CANDIDATE_BUILD_RUN,
        "verificationCommit": os.environ["GITHUB_SHA"], "verificationRun": os.environ["GITHUB_RUN_ID"],
        "minecraft": "1.21.1", "neoforge": "21.1.249", "java": "21", "cobblemon": "1.8.4+1.21.1",
        "sourceConfigSha256": EXPECTED_SOURCE, "sourceRosterGroups": 16, "sourceRosterEntries": 153,
        "freshActualClientConnections": len(reports), "dedicatedServerProcesses": server_processes,
        "clientServerPokemonIdentityMatches": True, "noGrantBeforeConfirmation": True,
        "sourceRosterDefaultAndNetworkMappingVerified": True, "originalCaptureCount": len(captures),
        "reusedGreenRun": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/" + BASELINE_RUN,
        "reusedWithoutRerun": "76 JUnit tests, 547 server assertions and 13 synthetic size/scale scenarios from the exact same candidate",
        "limits": ["Exact supplied approved roster, not a read of a later private live config", "Not the full Unyielding pack",
                   "Software OpenGL and automated screen inputs", "NeoForge development launcher with packaged production JAR and excluded CI helpers",
                   "Abrupt host power loss is not claimed"]
    }
    if BETA4_BACK:
        verification.pop("sourceRosterDefaultAndNetworkMappingVerified")
        verification.update({
            "scope": "Exact unchanged beta.4: native Back cancels one Voltorb confirmation without granting, then native selection and confirmation grants only a different Cubone",
            "nativeMouseClickCount": 5, "cancelledEntryId": cancelled["id"], "cancelledSpecies": cancelled["speciesId"],
            "confirmedEntryId": replacement["id"], "species": replacement["speciesId"],
            "form": replacement["formName"], "level": replacement["level"], "aspects": replacement["aspects"],
            "nativeBackReturnedToPickerWithoutGrant": True, "partyCountAfterBack": 0, "grantAcknowledgmentsAfterBack": 0,
            "nativeReselectionChangedStableEntryAndInspection": True, "cancelledCandidateNotGranted": True,
            "replacementCandidateGrantedExactlyOnce": True, "grantAcknowledgments": 1, "partyCount": 1,
            "committedReceiptMatchesActualParty": True, "candidateJarRebuilt": False,
            "productionSourceUnchangedFromCandidate": True, "unchangedBundledPresetUsed": True,
            "privateRosterParityClaim": False, "privateRosterParityRerun": False,
            "originalCaptureFiles": [capture["file"] for capture in captures],
            "reusedWithoutRerun": "Exact beta.4 Random run 47031599391, normal mouse/layout run 46941464898, compact run 46934861304 and native rejoin runs 46991315359/46992988044 retained. Older Back/Escape evidence remains attributed to its own candidates. No completed matrix, Random, size, overlap, reconnect/restart or private-roster parity scope repeated.",
            "limits": ["One ordinary native Back and reselection sequence; not an exhaustive cancellation or race matrix",
                       "Supplied bundled roster only; no private-roster parity claim",
                       "Actual rendered client and dedicated server with native X11 XTEST input and software OpenGL",
                       "NeoForge development launcher using the unchanged packaged production JAR and excluded CI helpers; no physical hardware or full-pack claim"],
        })
    elif BETA4_RANDOM:
        verification.pop("sourceRosterDefaultAndNetworkMappingVerified")
        verification.update({
            "scope": "One ordinary native Random click followed by Confirm and Confirm choice on exact unchanged beta.4; visible supplied-roster Pokemon granted exactly once",
            "nativeRandomClicks": 1, "nativeMouseClickCount": 3,
            "randomResultBelongsToSuppliedBundledRoster": True,
            "confirmedEntryId": view["id"], "regionId": view["regionId"], "sourceProperties": entry["properties"],
            "species": view["speciesId"], "form": view["formName"], "level": view["level"], "aspects": view["aspects"],
            "visibleRandomInspectionAndGrantedIdentityMatch": True, "grantAcknowledgments": 1, "partyCount": 1,
            "committedReceiptMatchesActualParty": True, "nativeRandomOfferCount": 1,
            "candidateJarRebuilt": False, "productionSourceUnchangedFromCandidate": True,
            "unchangedBundledPresetUsed": True, "privateRosterParityClaim": False, "privateRosterParityRerun": False,
            "originalCaptureFiles": [capture["file"] for capture in captures],
            "reusedWithoutRerun": "Exact beta.4 normal mouse/layout run 46941464898, compact run 46934861304, native rejoin rendered run 46991315359 and receipt run 46992988044 retained. Older beta.2 Random/source/restart evidence remains attributed to its own run. No size, overlap, reconnect/restart, broad matrix or private-roster parity scope rerun.",
            "limits": ["One ordinary Random outcome, not a distribution or all-roster sampling test",
                       "Approved supplied bundled preset; no private-roster parity claim",
                       "Actual rendered client and dedicated server with native X11 XTEST input and software OpenGL",
                       "NeoForge development launcher using the exact packaged production JAR and excluded CI helpers; no physical hardware or full-pack claim"],
        })
    elif BETA4_REJOIN:
        verification.pop("sourceRosterDefaultAndNetworkMappingVerified")
        verification.update({
            "scope": "Exact unchanged beta.4: normal native starter confirmation, native Disconnect and Direct Connection rejoin with the same identity on the same dedicated server",
            "clientProcesses": 1, "freshActualClientConnections": 2, "dedicatedServerProcesses": 1,
            "nativeDisconnectAndRejoinVerified": True, "samePlayerAcrossNativeRejoin": True,
            "samePokemonIdentityBeforeAndAfterRejoin": True, "partyCountBeforeDisconnect": 1, "partyCountAfterRejoin": 1,
            "grantAcknowledgmentsAcrossBothConnections": 1, "starterGrantEligibilityRemainsDenied": True,
            "noSecondClaimScreenOrOfferAfterRejoin": True, "noStarterReminderAfterRejoin": True,
            "postRejoinObservedTicks": client_report["postRejoinObservedTicks"],
            "postRejoinObservedSeconds": client_report["postRejoinObservedSeconds"],
            "confirmedEntryId": "kanto-cubone", "species": "cobblemon:cubone", "form": "Normal", "level": 10,
            "candidateJarRebuilt": False, "productionSourceUnchangedFromCandidate": True,
            "unchangedBundledPresetUsed": True, "privateRosterParityRerun": False,
            "originalCaptureFiles": [capture["file"] for capture in captures],
            "reusedWithoutRerun": "Exact beta.4 native mouse/layout run 46941464898 and compact run 46934861304 retained. Prior beta.2 roster/restart run 46833123125 and headless/matrix run 46731529341 retained with their original candidate attribution. No size, overlap, Random, restart or private-roster parity scope rerun.",
            "limits": ["Approved disposable loopback dedicated server, not a live instance or full Unyielding pack",
                       "Software OpenGL with native X11 XTEST input, not physical mouse/keyboard hardware",
                       "NeoForge development launcher with the exact packaged production JAR and excluded CI helpers",
                       "Post-grant graceful native disconnect/rejoin only; server restart and abrupt interruption are not retested"],
        })
    elif BETA4_MOUSE:
        verification.update({
            "scope": "One exact unchanged beta.4 normal native mouse choice at 1280x720 GUI scale 3; XTEST events through the client window, world visibility and reminder clearance",
            "guiScale": 3, "physicalWidth": 1280, "physicalHeight": 720,
            "confirmedEntryId": "kanto-cubone", "sourceProperties": "Cubone level=10",
            "species": "cobblemon:cubone", "form": client_report["namedChoice"]["formName"], "level": 10,
            "nativeMouseChoiceGrantedExactlyOnce": True, "nativeMouseClickCount": 3,
            "nativeReminderVisibleAndUnmodified": True, "completeWarningAndBothButtonsUnobstructed": True,
            "candidateJarRebuilt": False, "productionSourceUnchangedFromCandidate": True,
            "worldVisibilityOriginalCaptures": [capture["file"] for capture in captures],
            "visualReviewRequired": "Inspect original selection and confirmation captures for visible world and label paint order",
            "reusedWithoutRerun": "Same exact beta.4 compact keyboard/rendering pass: run 46934861304. Prior beta.3 normal screen-click evidence: run 46851644681; prior roster/restart: run 46833123125 and headless/matrix: run 46731529341. No completed prior case was rerun.",
            "limits": ["Exact approved source roster, not a later private live config", "Not the full Unyielding pack",
                       "Software OpenGL; native X11 XTEST events, not a physical mouse",
                       "NeoForge development launcher with packaged production JAR and excluded CI helpers"],
        })
    elif COMPACT:
        verification.update({
            "scope": "One new normal starter choice at 640x480, GUI scale 2, through actual Screen.keyPressed Right/Enter/Tab/Enter; wrapped warning and stacked confirmation buttons",
            "guiScale": 2, "physicalWidth": 640, "physicalHeight": 480,
            "confirmedEntryId": "kanto-cubone", "sourceProperties": "Cubone level=10",
            "species": "cobblemon:cubone", "form": client_report["namedChoice"]["formName"], "level": 10,
            "normalKeyboardChoiceGrantedExactlyOnce": True, "keyboardFocusNavigationVerified": True,
            "wrappedWarningAndStackedButtonsUnobstructed": True, "nativeReminderVisibleAndUnmodified": True,
            "candidateJarRebuilt": COMPACT_CLEARANCE, "productionSourceUnchangedFromCandidate": not COMPACT_CLEARANCE,
            "fixtureWaitsForVanillaAndAddonReadiness": True,
            "priorAttemptStoppedBeforeClient": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/46933526611",
            "priorAttemptStoppedOnTabReturnValue": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/46933960794",
            "reusedRosterRestartRun": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/46833123125",
            "reusedWithoutRerun": "Same beta.3 candidate's 1280x720 scale-3 fix and mouse-confirmation pass: run 46851644681. Earlier beta.2 roster/restart, Escape and headless/synthetic suites remain prior evidence and are not repeated.",
        })
        if COMPACT_CLEARANCE:
            verification.update({
                "scope": "New beta.4 confirmation foreground fix at 640x480 GUI scale 2; normal Cubone choice through actual Right/Enter/Tab/Enter screen input",
                "serverGrantNetworkAndRosterBytesUnchanged": True,
                "changedJarEntries": candidate_comparison["changedJarEntries"],
                "priorCompactRun": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/46934257931",
                "priorCompactVisualFinding": "beta.3 granted correctly, but original screenshot showed footer text crossing Back; prior automated geometry pass was insufficient",
                "visualReviewRequired": "Inspect original compact-keyboard-confirmation.png for Back-label clearance; geometry assertions alone do not establish paint order",
                "reusedWithoutRerun": "Prior beta.3 1280x720 GUI-scale-3 mouse pass: run 46851644681. Prior beta.2 roster/restart: run 46833123125 and headless/synthetic suites: run 46731529341. These remain prior-candidate evidence, not new beta.4 suite passes.",
            })
    elif FOCUSED_SCALE3:
        verification.update({
            "scope": ("New confirmation layout at GUI scale 3: native reminder remains visible, complete warning is clear, actual Back and Confirm choice clicks"
                      if CLEARANCE else "One previously uncovered first-pick edge: GUI scale 3 manual regional-form confirmation, canceled with Escape then reopened and committed"),
            "guiScale": 3, "physicalWidth": 1280, "physicalHeight": 720,
            "confirmedEntryId": "galar-zorua-hisuian", "species": "cobblemon:zorua", "form": "Hisui", "level": 10,
            ("backDidNotGrantOrChangeInspection" if CLEARANCE else "escapeDidNotGrantOrChangeInspection"): True, "namedCandidateGrantedExactlyOnce": True,
            "finalConfirmationHitboxesVisible": True,
            "reusedRosterRestartRun": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/46833123125",
            "reusedWithoutRerun": "Exact-roster/reconnect/restart pass from run 46833123125; 76 JUnit tests, 547 server assertions and 13 synthetic size/scale scenarios from run 46731529341",
        })
        if CLEARANCE:
            verification.update({
                "nativeReminderVisibleAndUnmodified": True, "completeWarningAndBothButtonsUnobstructed": True,
                "serverGrantNetworkAndRosterBytesUnchanged": True,
                "changedJarEntries": candidate_comparison["changedJarEntries"],
                "reusedPriorScale3Run": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/46848517309",
                "reusedWithoutRerun": "Prior beta.2 baseline evidence: exact-roster/reconnect/restart run 46833123125; scale-3 Escape run 46848517309; headless and synthetic matrix run 46731529341. These are retained prior-candidate passes, not new beta.3 suite runs.",
            })
    else:
        verification.update({"clientServerPokemonIdentityPreserved": True, "preGrantReconnectStaleChoiceRejected": True,
                             "postGrantReconnectProtected": True, "cleanServerRestartProtected": True, "actualAdminPreviewReadOnly": True})
    (client_evidence_dir / "verification.json").write_text(json.dumps(verification, indent=2) + "\n")
    manifest = dict(verification, run="https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/" + os.environ["GITHUB_RUN_ID"],
                    namedEvidenceArtifact=("easier-starter-beta4-back-evidence-" if BETA4_BACK else "easier-starter-beta4-random-evidence-" if BETA4_RANDOM else "easier-starter-beta4-rejoin-evidence-" if BETA4_REJOIN else "easier-starter-beta4-mouse-evidence-" if BETA4_MOUSE else "easier-starter-compact-clearance-evidence-" if COMPACT_CLEARANCE else "easier-starter-compact-choice-evidence-" if COMPACT else "easier-starter-confirmation-clearance-evidence-" if CLEARANCE else
                                           "easier-starter-first-pick-scale-evidence-" if FOCUSED_SCALE3 else "easier-starter-roster-reconnect-evidence-") + os.environ["GITHUB_SHA"],
                    separateVisualDemo=False, syntheticRoster=False, originalCaptures=captures, phases=reports,
                    privacy="Original screenshots and structured results only; private handoff tokens, player/world saves, identity fingerprints and raw logs excluded")
    (client_evidence_dir / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    scenario_description = (
        ("One actual native Confirm click opens the first supplied Voltorb's warning. Native Back returns "
         "to the same picker and inspection with zero party Pokemon and no grant acknowledgment. A native "
         "click then selects the different supplied Cubone. Native Confirm and Confirm choice must grant "
         "only that replacement inspected identity once, with client/server species, form, aspects, level, "
         "party count and committed receipt agreeing. No Random or private source comparison is used. "
         "Four original captures show initial confirmation, the returned picker, replacement confirmation "
         "and the final one-Cubone party. Exact beta.4 and approved dependency pins are reused unchanged. "
         "Past successful cases remain at their original runs without reruns.\n\n")
        if BETA4_BACK else
        ("One native X11 XTEST mouse click presses the existing Random button on the unchanged beta.4 picker. "
         "The actual server returns one eligible prepared candidate. The visible highlighted stable entry, pixel "
         "sprite and model must agree with that offered candidate and with one entry in the approved supplied "
         "bundled preset. Native Confirm shows the same candidate without granting; native Confirm choice grants "
         "exactly that Pokemon once. The private inspected/granted identity and actual client/server Pokemon "
         "fingerprints must agree, alongside species, form, aspects, level, party count 1 and the committed receipt. "
         "Three original captures show the Random result, confirmation and granted party. This is one ordinary "
         "outcome, not distribution testing. No source config is reread and no private-roster parity is claimed. "
         "Existing mouse/layout, compact, reconnect, restart and headless evidence remains at its original runs.\n\n")
        if BETA4_RANDOM else
        ("The unchanged exact beta.4 JAR makes one normal native Cubone grant, then the same actual client process "
         "uses native Escape, Disconnect, Direct Connection, address typing and Join Server controls. "
         "The dedicated server stays running and records exactly two logins with the same disposable player identity. "
         "After at least 12 seconds and 240 client ticks of post-rejoin observation, no new claim screen, offer, "
         "starter reminder or grant is permitted. The client and both server logout snapshots must agree on "
         "one original Normal-form level-10 Cubone, the same private Pokemon identity, the committed receipt "
         "and denied starter eligibility. Native driver receipts identify actual window input; no direct "
         "screen callbacks, connection methods or service-level reconnect substitute are used. "
         "The original captures show the first grant, the actual disconnected Minecraft menu and the retained "
         "party after native rejoin. Existing size/overlap, compact, Random, restart and private-roster parity "
         "evidence is retained without rerunning those scopes. No private source config is read.\n\n")
        if BETA4_REJOIN else
        ("The exact existing beta.4 JAR from run 46934861304 is reused without rebuilding. One actual client connects "
         "to the approved disposable dedicated server at 1280x720, GUI scale 3. Three X11 XTEST pointer clicks "
         "select original Kanto Cubone, open Confirm and press Confirm choice. The CI observer only supplies "
         "visible rectangles and checks state; it never calls Screen.mouseClicked or Button.onPress in this scope. "
         "The native driver verifies the target window belongs to the launched client and exports coordinate receipts. "
         "Browsing/opening grants nothing; final confirmation must grant exactly the inspected Normal-form level-10 Cubone once. "
         "Original selection, confirmation and post-grant captures show this same exact JAR. Review them for world visibility, "
         "readability and reminder clearance. The compact beta.4 pass and older successful cases are retained without reruns.\n\n")
        if BETA4_MOUSE else
        ("New beta.4 changes only confirmation drawing and version metadata. The foreground card is drawn after "
         "flushing underlying text and uses its own restored drawing depth so the compact footer cannot paint across Back. "
         "One actual 640x480 GUI-scale-2 client uses Right, Enter, Tab, Enter to choose and confirm the exact original "
         "Cubone. The prior beta.3 screenshot with the overlap is retained unchanged under prior-run-46934257931, "
         "with its own run/commit/hash and failed visual-review scope. Current capture hashes describe this new JAR. "
         "Review the new original confirmation image for label clearance; automatic geometry checks cannot prove paint order. "
         "No prior 1280x720, headless, matrix, reconnect/restart or Random sequence is rerun.\n\n")
        if COMPACT_CLEARANCE else
        ("One fresh actual Minecraft client reuses the exact unchanged beta.3 JAR, natively resizes to 640x480 "
         "and uses GUI scale 2. Right Arrow selects the original second Kanto entry, Cubone level 10; Enter "
         "opens normal confirmation with Back focused by default; Tab moves focus to Confirm choice; Enter "
         "commits once. Inputs use the actual rendered Screen.keyPressed route, not hardware keyboard automation. "
         "The native reminder stays visible. The complete wrapped warning, stacked button labels and rectangles "
         "must be unobstructed. Actual client/server identity and the committed receipt must match the inspection. "
         "The 1280x720 scale-3 case and earlier suites are skipped. Production source is unchanged and the candidate JAR is not rebuilt.\n\n")
        if COMPACT else
        ("One fresh actual Minecraft client uses the exact new beta.3 JAR at GUI scale 3, 1280x720. "
         "The native Cobblemon starter reminder stays attached, rendered and visible. The complete one-time warning, "
         "button labels and actual button rectangles must stay outside its entire right-hand column. "
         "The client clicks Back, retains the same ungranted Hisuian Zorua, reopens the rendered warning, "
         "then clicks Confirm choice once. The actual party identity and committed receipt must match the inspection. "
         "Binary comparison permits only PickerScreen.class and version metadata to differ from beta.2. "
         "No prior headless, synthetic matrix, Random, reconnect/restart or admin-preview suite is rerun.\n\n")
        if CLEARANCE else
        "One fresh actual Minecraft client uses the unchanged packaged beta.2 at GUI scale 3, 1280x720. "
        "It manually reaches the exact Galar/Hisuian Zorua source entry through region-tab and roulette screen inputs, "
        "opens final confirmation, cancels it with Escape without granting or changing the server inspection, "
        "then reopens and clicks the visible final confirmation once. Actual client/server Pokemon identity and the committed receipt must agree. "
        "This run does not repeat Random, reconnect/restart, admin preview, or the synthetic layout matrix. "
        "The actual addon creates its unchanged full source roster; no replacement roster is supplied.\n\n"
        if FOCUSED_SCALE3 else
        "Four fresh actual Minecraft client connections use the same disposable player identity. "
        "The dedicated server remains running between connections 1–3, then shuts down cleanly and restarts for connection 4. "
        "The actual addon creates its bundled default config; the synthetic 15/16/20 fixture is not used.\n\n"
        "The reports establish no grant/reservation before confirmation, stale unconfirmed-token rejection after reconnect, "
        "one exact visible Random candidate grant, duplicate/Random/open rejection after reconnect, real operator preview after an existing pick, "
        "and the same party Pokemon/committed receipt after clean restart.\n\n"
    )
    (client_evidence_dir / "README.txt").write_text(
        ("EASIER STARTER — EXACT BETA.4 NATIVE BACK AND RESELECTION EVIDENCE\n\n" if BETA4_BACK else
         "EASIER STARTER — EXACT BETA.4 NATIVE RANDOM AND CONFIRM EVIDENCE\n\n" if BETA4_RANDOM else
         "EASIER STARTER — EXACT BETA.4 NATIVE DISCONNECT AND REJOIN EVIDENCE\n\n" if BETA4_REJOIN else
         "EASIER STARTER — EXACT BETA.4 NORMAL NATIVE MOUSE EVIDENCE\n\n" if BETA4_MOUSE else
         "EASIER STARTER — NORMAL COMPACT KEYBOARD CHOICE EVIDENCE\n\n" if COMPACT else
         "EASIER STARTER — CONFIRMATION CLEARANCE / GUI SCALE 3 EVIDENCE\n\n" if CLEARANCE else
         "EASIER STARTER — FIRST PICK / GUI SCALE 3 EVIDENCE\n\n" if FOCUSED_SCALE3 else "EASIER STARTER — EXACT SUPPLIED ROSTER / REAL RECONNECT EVIDENCE\n\n")
        + "Run: " + manifest["run"] + "\nVerification commit: " + os.environ["GITHUB_SHA"]
        + "\nCandidate commit: " + CANDIDATE_COMMIT + "\nCandidate build run: " + CANDIDATE_BUILD_RUN
        + "\nJAR: " + artifact.name + "\nSHA-256: " + artifact_hash
        + "\nSource config SHA-256: " + EXPECTED_SOURCE
        + "\n\n" + scenario_description
        + "Reused green evidence, not rerun: " + verification["reusedGreenRun"] + "\n"
        + verification["reusedWithoutRerun"] + ". Headless checks have no screenshots.\n\n"
        + "Limits: " + "; ".join(verification["limits"]) + ".\n\n"
        + "\n".join(capture["file"] + " — " + capture["scenario"] for capture in captures) + "\n")
    artifact_audit["verifiedRealClientConnections"] = len(reports)
    artifact_audit["verifiedServerProcesses"] = server_processes
    print("Exact beta.4 native Back/reselection passed: cancellation granted nothing; only the different inspected Cubone was granted once; original captures recorded." if BETA4_BACK else
          "Exact beta.4 native Random/Confirm passed: visible supplied-roster candidate and actual granted Pokemon match; exactly one grant, original captures recorded." if BETA4_RANDOM else
          "Exact beta.4 native disconnect/rejoin passed: same identity, one retained starter, no second claim UI; original captures recorded." if BETA4_REJOIN else
          "Exact beta.4 normal native mouse choice passed; original UI captures require visual review." if BETA4_MOUSE else
          "Compact beta.4 keyboard/grant assertions passed; original confirmation screenshot requires visual review." if COMPACT_CLEARANCE else
          "Normal compact keyboard starter choice passed on the unchanged beta.3 JAR." if COMPACT else
          "Focused GUI scale 3 confirmation clearance and actual button clicks passed." if CLEARANCE else
          "Focused GUI scale 3 first-pick confirmation passed." if FOCUSED_SCALE3 else "Exact source roster and all real reconnect/restart checks passed.", flush=True)
finally:
    if client is not None and client.poll() is None:
        os.killpg(client.pid, signal.SIGTERM)
        try:
            client.wait(timeout=15)
        except subprocess.TimeoutExpired:
            os.killpg(client.pid, signal.SIGKILL)
    if server is not None and server.poll() is None:
        try:
            stop_server()
        except (BrokenPipeError, subprocess.TimeoutExpired):
            if server is not None and server.poll() is None:
                os.killpg(server.pid, signal.SIGTERM)
    artifact_audit["sha256After"] = sha256(artifact)
    artifact_audit["artifactBytesUnchanged"] = artifact_audit["sha256After"] == EXPECTED_JAR
    audit_path.write_text(json.dumps(artifact_audit, indent=2) + "\n")
    if not (client_evidence_dir / "verification.json").exists():
        # Failure diagnostics contain only a short sanitized tail, never raw player/world files or tokens.
        tails = []
        for log in sorted(debug_dir.glob("*.log")):
            tail = "\n".join(log.read_text(errors="replace").splitlines()[-90:])
            tail = re.sub(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "[fixture-identity-redacted]", tail)
            tails.append(log.name + "\n" + tail.replace(str(root), "$WORKSPACE"))
        (client_evidence_dir / "sanitized-failure-diagnostics.txt").write_text("\n\n".join(tails))
    shutil.rmtree(private_dir, ignore_errors=True)
    require(artifact_audit["artifactBytesUnchanged"], "The exact candidate JAR changed during runtime verification")

