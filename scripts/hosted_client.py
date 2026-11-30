"""Run the actual client and server only on the authorized ephemeral GitHub runner."""
import json
import os
import pathlib
import signal
import subprocess
import time

if os.environ.get("GITHUB_ACTIONS") != "true":
    raise SystemExit("This verification is restricted to hosted GitHub Actions.")

root = pathlib.Path.cwd()
server_dir = root / "runs/server"
client_dir = root / "runs/client"
server_dir.mkdir(parents=True, exist_ok=True)
client_dir.mkdir(parents=True, exist_ok=True)
config_dir = server_dir / "config/easierstarter"
config_dir.mkdir(parents=True, exist_ok=True)
source = json.loads((root / "src/main/resources/presets/unyielding.json").read_text())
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
    "onboardAccessibility:false\nnarrator:0\nsoundCategory_master:0.0\n")
server_script = next((root / "build").rglob("runServer.sh"))
client_script = next((root / "build").rglob("runClient.sh"))
server_log = root / "build/client-probe-server.log"
client_log = root / "build/client-probe-client.log"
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
        print("Disposable server ready; starting the actual rendered client.", flush=True)
        env = dict(os.environ, LIBGL_ALWAYS_SOFTWARE="1", ALSOFT_DRIVERS="null")
        client = subprocess.Popen(["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24", "bash", str(client_script)],
                                  stdout=clog, stderr=subprocess.STDOUT, env=env, start_new_session=True)
        client.wait(timeout=420)
        candidates = list((client_dir / "ci-client").glob("*.json"))
        results = [json.loads(path.read_text()) for path in candidates]
        if not any(result.get("passed") is True for result in results):
            raise RuntimeError(f"Rendered client probe did not pass (exit {client.returncode}); see {client_log}")
        if client.returncode != 0:
            raise RuntimeError(f"Rendered client exited abnormally ({client.returncode})")
        print("Actual rendered client/server probe passed.", flush=True)
    finally:
        if client is not None and client.poll() is None:
            os.killpg(client.pid, signal.SIGTERM)
            try:
                client.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(client.pid, signal.SIGKILL)
        if server.poll() is None:
            try:
                server.stdin.write("stop\n")
                server.stdin.flush()
                server.wait(timeout=45)
            except (BrokenPipeError, subprocess.TimeoutExpired):
                os.killpg(server.pid, signal.SIGTERM)
