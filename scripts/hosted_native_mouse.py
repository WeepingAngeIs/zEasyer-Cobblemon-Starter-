"""Deliver scoped native XTEST input in the existing hosted Xvfb fixture.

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

rejoin = os.environ.get("EASIER_STARTER_BETA4_REJOIN") == "1"
random_scope = os.environ.get("EASIER_STARTER_BETA4_RANDOM") == "1"
back_scope = os.environ.get("EASIER_STARTER_BETA4_BACK") == "1"
if back_scope and (random_scope or rejoin or os.environ.get("EASIER_STARTER_BETA4_MOUSE") == "1"):
    raise SystemExit("Native Back and reselection must run alone.")
if random_scope and (rejoin or os.environ.get("EASIER_STARTER_BETA4_MOUSE") == "1"):
    raise SystemExit("Native Random must run alone.")
if os.environ.get("GITHUB_ACTIONS") != "true" or not (back_scope or rejoin or random_scope or os.environ.get("EASIER_STARTER_BETA4_MOUSE") == "1"):
    raise SystemExit("Native mouse verification is restricted to the approved hosted scope.")
if len(sys.argv) != 2 or not os.environ.get("DISPLAY"):
    raise SystemExit("Expected one packaged client launch inside Xvfb.")

private = Path(os.environ["EASIER_STARTER_RECONNECT_PRIVATE"])
evidence = Path(os.environ["EASIER_STARTER_RECONNECT_EVIDENCE"])
actions = (["OPEN_FIRST_CONFIRMATION", "CANCEL_BACK", "SELECT_CUBONE", "OPEN_CONFIRMATION", "CONFIRM_CHOICE"]
           if back_scope else ["RANDOM_PICK" if random_scope else "SELECT_CUBONE", "OPEN_CONFIRMATION", "CONFIRM_CHOICE"])
if rejoin:
    actions += ["OPEN_PAUSE", "DISCONNECT", "DIRECT_CONNECT", "FILL_SERVER_ADDRESS", "JOIN_SERVER"]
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
        # Vanilla can return to its title or multiplayer screen after Disconnect.
        # Both routes stay native; no programmatic connection fallback is allowed.
        if rejoin and next_sequence == 6 and request["action"] == "OPEN_MULTIPLAYER":
            actions.insert(5, "OPEN_MULTIPLAYER")
        if sequence != next_sequence or not 1 <= sequence <= len(actions) or request["action"] != actions[sequence - 1]:
            raise RuntimeError("Unexpected native mouse sequence")
        kind = request["inputType"]
        expected_kind = "key" if request["action"] == "OPEN_PAUSE" else "address" if request["action"] == "FILL_SERVER_ADDRESS" else "mouse"
        if kind != expected_kind or kind == "key" and request.get("key") != "Escape":
            raise RuntimeError("Unexpected native input type")
        x, y = request["pixelX"], request["pixelY"]
        if type(x) is not int or type(y) is not int or not 0 <= x < 1280 or not 0 <= y < 720:
            raise RuntimeError("Native target is outside the fixture window")
        if request["expectedWidth"] != 1280 or request["expectedHeight"] != 720 or request["guiScale"] != 3:
            raise RuntimeError("Requested native fixture geometry changed")
        window = game_window(client.pid)
        command("windowfocus", "--sync", window)
        if kind == "key":
            command("key", "--clearmodifiers", "Escape")
        else:
            command("mousemove", "--sync", "--window", window, x, y)
            # No --window on button/key commands: use XTEST, not XSendEvent.
            command("mousedown", "1")
            time.sleep(0.12)
            command("mouseup", "1")
            if kind == "address":
                command("key", "--clearmodifiers", "ctrl+a")
                command("type", "--clearmodifiers", "--delay", "25", "127.0.0.1:25565")
        time.sleep(0.10)
        command("mousemove", "--sync", "--window", window, 1268, 620)
        size = geometry(window)
        if size != {"WIDTH": 1280, "HEIGHT": 720}:
            raise RuntimeError("Native window resized during a click")
        receipt = {"passed": True, "sequence": sequence, "action": request["action"],
                   "method": "X11 XTEST", "inputType": kind, "pixelX": x, "pixelY": y,
                   "windowWidth": 1280, "windowHeight": 720,
                   "pressReleasePairs": 0 if kind == "key" else 1, "ownedWindowVerified": True,
                   "directScreenInputCall": False}
        if kind == "key":
            receipt["key"] = "Escape"
        else:
            receipt["button"] = 1
        if kind == "address":
            receipt["fixedLoopbackAddressTyped"] = True
        records.append(receipt)
        acknowledge(sequence, receipt)
        next_sequence += 1
    if client.returncode != 0 or len(records) != len(actions):
        raise RuntimeError("Native client did not complete the exact scoped input sequence")
except Exception as error:
    failure = str(error)
    if 'next_sequence' in globals() and next_sequence <= len(actions):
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
