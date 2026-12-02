"""Deliver three native XTEST clicks in the existing hosted Xvfb fixture.

The Java observer supplies visible control rectangles, but never invokes a
screen/button input method. All clicks go through the Minecraft window and
GLFW. No window IDs, process IDs, player data or private tokens are exported.
"""
import json
import os
from pathlib import Path
import subprocess
import sys
import time

if os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("EASIER_STARTER_BETA4_MOUSE") != "1":
    raise SystemExit("Native mouse verification is restricted to the approved hosted scope.")
if len(sys.argv) != 2 or not os.environ.get("DISPLAY"):
    raise SystemExit("Expected one packaged client launch inside Xvfb.")

private = Path(os.environ["EASIER_STARTER_RECONNECT_PRIVATE"])
evidence = Path(os.environ["EASIER_STARTER_RECONNECT_EVIDENCE"])
actions = ["SELECT_CUBONE", "OPEN_CONFIRMATION", "CONFIRM_CHOICE"]
records = []


def command(*args, check=True):
    try:
        result = subprocess.run(["xdotool", *map(str, args)], check=False, capture_output=True, text=True, timeout=10)
    except subprocess.TimeoutExpired as error:
        raise RuntimeError("Native input command timed out: " + str(args[0])) from error
    if check and result.returncode != 0:
        raise RuntimeError("Native input command failed: " + str(args[0]))
    return result


def geometry(window):
    # Parse the fixed key/value response as data; never eval shell output.
    data = {}
    for line in command("getwindowgeometry", "--shell", window).stdout.splitlines():
        key, value = line.split("=", 1)
        if key in ("WIDTH", "HEIGHT"):
            data[key] = int(value)
    return data


def game_window(pid):
    found = command("search", "--onlyvisible", "--pid", pid, check=False)
    if found.returncode not in (0, 1):
        raise RuntimeError("Cannot inspect the disposable Minecraft window")
    matches = []
    for window in found.stdout.splitlines():
        if not window.isdigit():
            raise RuntimeError("Unexpected native window identifier")
        size = geometry(window)
        if size == {"WIDTH": 1280, "HEIGHT": 720}:
            if int(command("getwindowpid", window).stdout.strip()) != pid:
                raise RuntimeError("Window owner differs from the launched client")
            matches.append(window)
    if len(matches) != 1:
        raise RuntimeError("Expected exactly one visible 1280x720 window owned by the disposable Minecraft client")
    return matches[0]


def acknowledge(sequence, receipt):
    temporary = private / f"native-mouse-{sequence}.ack.tmp"
    temporary.write_text(json.dumps(receipt, indent=2) + "\n")
    temporary.replace(private / f"native-mouse-{sequence}.ack.json")


client = subprocess.Popen(["bash", sys.argv[1]])
failure = None
try:
    next_sequence = 1
    while client.poll() is None:
        request_path = private / f"native-mouse-{next_sequence}.request.json"
        if not request_path.is_file():
            time.sleep(0.025)
            continue
        request = json.loads(request_path.read_text())
        sequence = request["sequence"]
        if sequence != next_sequence or not 1 <= sequence <= 3 or request["action"] != actions[sequence - 1]:
            raise RuntimeError("Unexpected native mouse sequence")
        x, y = request["pixelX"], request["pixelY"]
        if type(x) is not int or type(y) is not int or not 0 <= x < 1280 or not 0 <= y < 720:
            raise RuntimeError("Native target is outside the fixture window")
        if request["expectedWidth"] != 1280 or request["expectedHeight"] != 720 or request["guiScale"] != 3:
            raise RuntimeError("Requested native fixture geometry changed")
        window = game_window(client.pid)
        command("windowfocus", "--sync", window)
        command("mousemove", "--sync", "--window", window, x, y)
        # Separate invocations, with no --window on button commands, use XTEST
        # rather than XSendEvent. There is no screen/button method substitute.
        command("mousedown", "1")
        time.sleep(0.12)
        command("mouseup", "1")
        time.sleep(0.10)
        command("mousemove", "--sync", "--window", window, 1268, 620)
        size = geometry(window)
        if size != {"WIDTH": 1280, "HEIGHT": 720}:
            raise RuntimeError("Native window resized during a click")
        receipt = {"passed": True, "sequence": sequence, "action": request["action"],
                   "method": "X11 XTEST", "pixelX": x, "pixelY": y,
                   "windowWidth": 1280, "windowHeight": 720, "button": 1,
                   "pressReleasePairs": 1, "ownedWindowVerified": True,
                   "directScreenInputCall": False}
        records.append(receipt)
        acknowledge(sequence, receipt)
        next_sequence += 1
    if client.returncode != 0 or len(records) != 3:
        raise RuntimeError("Native client did not complete exactly three mouse clicks")
except Exception as error:
    failure = str(error)
    if 'next_sequence' in globals() and next_sequence <= 3:
        acknowledge(next_sequence, {"passed": False, "failure": failure})
finally:
    if client.poll() is None:
        client.terminate()
        try:
            client.wait(timeout=15)
        except subprocess.TimeoutExpired:
            client.kill()
            client.wait(timeout=10)
    evidence.mkdir(parents=True, exist_ok=True)
    (evidence / "native-mouse-driver.json").write_text(json.dumps({
        "passed": failure is None, "method": "X11 XTEST", "events": records,
        "failure": failure, "run": os.environ["GITHUB_RUN_ID"],
        "verificationCommit": os.environ["GITHUB_SHA"],
        "scope": "Native pointer/button delivery to the approved disposable client window; no physical mouse or full-pack claim",
    }, indent=2) + "\n")
if failure is not None:
    raise SystemExit(failure)
