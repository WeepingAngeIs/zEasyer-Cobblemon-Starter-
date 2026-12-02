"""Complete the original native rejoin receipt without launching Minecraft again.

Only the known Escape event's optional null mouse-button field is normalized.
Every original input file and capture is fingerprinted and copied unchanged.
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct

if os.environ.get("GITHUB_ACTIONS") != "true":
    raise SystemExit("Evidence reconciliation is restricted to hosted GitHub Actions.")

SOURCE_RUN = "46991315359"
SOURCE_COMMIT = "fbc19936fce0d1115e29d84fec6117fec43bbbfa"
SOURCE_ZIP_SHA256 = "aaeb877f311de348c15ebec332c54b636cb6bc311debdaa4f21a656f9abf15ca"
CANDIDATE_COMMIT = "490d6ab7a326aba9ec60630cf551bb0deba77008"
JAR_SHA256 = "5a53efab74e81e8abc8cbf30ad76a34c32f1fc0c0369a62bc225bea4309a635b"
JAR_NAME = "Easier-Cobblemon-Starter-0.1.0-beta.4.jar"
FILES = {
    "native-mouse-driver.json": "b5147889643f406f485431faa35803eead257d46f2ebdc211f31d3e1b02c9165",
    "packaged-artifact-inputs.json": "be7d3def5c260be78199135901c08e465299cfe6120c6a3b05456305828d8cde",
    "sanitized-failure-diagnostics.txt": "c12b1eb3541d6d592a749fc1b3a5aa6941647cb0df964fd76baa53eb3450d6d9",
    "scale3-confirm/after-native-rejoin.png": "70005ad276228f4035f0213cacac1e1a8c63dd1fcf980f59f5f4006dc799af2e",
    "scale3-confirm/before-native-disconnect.png": "07800a769991a9487d9846dfa269dc071e547abe1d766b15069d5114aa013f3e",
    "scale3-confirm/native-disconnected.png": "2c1471fec0c07524122ad19d734d04cdf12468aaf0386852a0fbfc1306bf8eed",
    "scale3-confirm/result.json": "af45e87e03931c931964cd26740ce14cf975e9cdf4521b640912949e00c7a8b3",
    "server-beta4-grant.json": "4588e50f746a3d0576dc04f398ebed563b6c4abfce405d1f64da03f9af35d68a",
    "server-beta4-rejoin.json": "7a1f76cc8bb831db86a2a825fdc1871a6409dcaee95a20e1681ebd0c729b6776",
    "source-input.json": "0c23df672ebe051f69a336ea0d074a438afab635721fb24acf7733099d921424",
}
source = Path("build/rejoin-original")
output = Path("build/beta4-rejoin-evidence")
original_dir = output / ("original-run-" + SOURCE_RUN)
jar = Path("build/libs") / JAR_NAME


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(name):
    return json.loads((source / name).read_text())


require(digest(jar) == JAR_SHA256 and jar.stat().st_size == 108683, "Exact beta.4 JAR changed")
require({p.relative_to(source).as_posix() for p in source.rglob("*") if p.is_file()} == set(FILES),
        "Original rendered evidence file set changed")
for name, expected in FILES.items():
    require(digest(source / name) == expected, "Original file fingerprint differs: " + name)

client = read("scale3-confirm/result.json")
driver = read("native-mouse-driver.json")
first = read("server-beta4-grant.json")
second = read("server-beta4-rejoin.json")
audit = read("packaged-artifact-inputs.json")
inputs = read("source-input.json")
require(client["passed"] is True and client["harnessCommit"] == SOURCE_COMMIT
        and client["candidateCommit"] == CANDIDATE_COMMIT and client["runId"] == SOURCE_RUN,
        "Original successful client result provenance differs")
require(driver["passed"] is True and driver["failure"] is None and driver["method"] == "X11 XTEST"
        and driver["run"] == SOURCE_RUN and driver["verificationCommit"] == SOURCE_COMMIT,
        "Original native driver did not pass on the rendered commit/run")

for report in (client, first, second):
    runtime = report["packagedArtifact"]
    require(runtime["sha256"] == JAR_SHA256 and runtime["bytes"] == 108683
            and Path(runtime["primaryFile"]).name == JAR_NAME
            and runtime["productionClassResourceMatchesJar"] is True
            and runtime["looseProductionOutputsAbsent"] is True and runtime["ciClassesExcludedFromJar"] is True,
            "Original client/server did not use the exact packaged candidate")
require(audit["sha256Before"] == audit["sha256After"] == JAR_SHA256 and audit["artifactBytesUnchanged"] is True,
        "The rendered candidate changed during verification")
require(inputs["passed"] is True and inputs["defaultBundledPresetUsed"] is True
        and inputs["privateRosterParityRerun"] is False
        and inputs["packagedPresetSha256"] == "b88af2ce8e787542ea49b5a3f3fe7bac9af577d4cb980065ad2b0f4f796e9605"
        and inputs["cobblemonVersion"] == "1.8.4+1.21.1"
        and inputs["cobblemonSha512"] == "060579fb8ac67ddd131c9cc9076ef512cda9e66e7a584c7c82326be9ef0cbb69ce6c99ff772aa78f990dc1b771bac02f3bbba68a9c7ff68c557009c64f733d04",
        "Approved immutable preset/dependency fingerprint differs")

for report, ordinal in ((first, 1), (second, 2)):
    require(report["passed"] is True and report["connectionOrdinalInServerProcess"] == ordinal
            and report["serverProcess"] == "1" and report["samePlayerAcrossConnectionsInProcess"] is True
            and report["partyCount"] == 1 and report["starterSelected"] is True
            and report["receiptState"] == "COMMITTED" and report["committedReceiptMatchesActualParty"] is True
            and report["starterGrantEligibilityDenied"] is True and report["committedLedgerBlocksAnotherGrant"] is True
            and report["entryId"] == "kanto-cubone" and report["species"] == "cobblemon:cubone"
            and report["form"] == "Normal" and report["level"] == 10,
            "Native before/after server snapshot does not preserve the one selected starter")
# The original orchestrator compares first-server, second-server and client
# private identity fingerprints before writing this marker to the first report.
# Its exact source is preserved at SOURCE_COMMIT; no private identity is exported.
require(first["clientServerSamePokemonIdentity"] is True
        and client["samePlayerIdentity"] is True and client["confirmedCandidateIdentityAndAppearanceMatched"] is True,
        "Original three-way private identity comparison did not complete")
for flag in ("namedCandidateGrantedExactlyOnce", "nativeDisconnectClosedConnection", "firstRealServerLogoutVerified",
             "nativeLoopbackAddressEntered", "nativeRejoinConnectedSameIdentity", "sameClientProcessAcrossNativeRejoin",
             "noSecondClaimScreenOrOfferAfterRejoin", "noStarterReminderAfterRejoin"):
    require(client[flag] is True, "Original reconnect condition failed: " + flag)
require(client["starterCountAfterRejoin"] == client["partyCount"] == client["grantAcknowledgments"] == 1
        and client["errorAcknowledgments"] == client["postRejoinOfferCount"] == client["postRejoinClaimScreensObserved"] == 0
        and client["postRejoinObservedTicks"] >= 240 and client["postRejoinObservedSeconds"] >= 12,
        "Post-rejoin count, eligibility observation or quiet period did not pass")
require(not any(message["status"] == "random_offer" for message in client["messages"]), "Unexpected Random path")

expected_actions = ["SELECT_CUBONE", "OPEN_CONFIRMATION", "CONFIRM_CHOICE", "OPEN_PAUSE", "DISCONNECT",
                    "DIRECT_CONNECT", "FILL_SERVER_ADDRESS", "JOIN_SERVER"]
expected_screens = ["PickerScreen", "PickerScreen", "PickerScreen", "gameplay", "PauseScreen",
                    "JoinMultiplayerScreen", "DirectJoinServerScreen", "DirectJoinServerScreen"]
native = client["nativeMouseInputs"]
require([hit["action"] for hit in native] == expected_actions and len(driver["events"]) == 8,
        "Original native path differs from the eight recorded inputs")
normalized = []
for index, (hit, event) in enumerate(zip(native, driver["events"])):
    receipt = hit["nativeReceipt"]
    require(hit["sequence"] == event["sequence"] == index + 1 and event["action"] == expected_actions[index]
            and hit["screenBefore"] == expected_screens[index]
            and event["passed"] is True and event["method"] == "X11 XTEST"
            and event["ownedWindowVerified"] is True and event["directScreenInputCall"] is False
            and event["pixelX"] == hit["pixelX"] and event["pixelY"] == hit["pixelY"],
            "Native input ownership, path or target differs")
    if index == 3:
        require(event["action"] == "OPEN_PAUSE" and event["inputType"] == "key" and event["key"] == "Escape"
                and event["pressReleasePairs"] == 0 and "button" in event and event["button"] is None
                and "button" not in receipt, "The known optional Escape mouse-button field differs")
        comparable = dict(event)
        comparable.pop("button")
        require(comparable == receipt, "Escape receipts differ beyond null versus absent optional button")
        normalized.append({"sequence": 4, "action": "OPEN_PAUSE", "field": "button",
                           "driverValue": None, "javaValue": "absent", "reason": "Keyboard input has no mouse button; Gson omits null members"})
    else:
        require(event == receipt and event["button"] == 1 and event["pressReleasePairs"] == 1,
                "Mouse/address receipts differ")
require(len(normalized) == 1, "Unexpected number of metadata normalization cases")

captures = client["captures"]
expected_capture_names = ["before-native-disconnect.png", "native-disconnected.png", "after-native-rejoin.png"]
require([Path(c["file"]).name for c in captures] == expected_capture_names, "Original captures are incomplete")
for index, capture in enumerate(captures):
    path = source / capture["file"]
    require(capture["originalInGameCapture"] is True and capture["runId"] == SOURCE_RUN
            and capture["harnessCommit"] == SOURCE_COMMIT and capture["candidateCommit"] == CANDIDATE_COMMIT
            and capture["jarSha256"] == JAR_SHA256 and digest(path) == capture["sha256"],
            "Original screenshot fingerprint or provenance differs")
    png = path.read_bytes()
    require(png[:8] == b"\x89PNG\r\n\x1a\n" and struct.unpack(">II", png[16:24]) == (1280, 720),
            "Original image is not the attributed PNG capture")
    require(capture["worldAttachedDuringCapture"] is (index != 1)
            and capture["screen"] == ("JoinMultiplayerScreen" if index == 1 else "gameplay"),
            "Capture connected/disconnected state differs")

require(not output.exists(), "Evidence output must start empty")
shutil.copytree(source, original_dir)
for name, expected in FILES.items():
    require(digest(original_dir / name) == expected, "Original copy changed: " + name)
verification = {
    "passed": True, "scope": "Evidence-only reconciliation of the completed native beta.4 disconnect/rejoin; no gameplay rerun",
    "file": JAR_NAME, "sha256": JAR_SHA256, "bytes": 108683,
    "candidateCommit": CANDIDATE_COMMIT, "candidateBuildRun": "46934861304", "candidateJarRebuilt": False,
    "renderedRun": SOURCE_RUN, "renderedCommit": SOURCE_COMMIT, "renderedWorkflowConclusion": "failure",
    "renderedFailure": "Final receipt comparison only: Escape mouse-button null in Python versus omitted in Gson",
    "receiptVerificationRun": os.environ["GITHUB_RUN_ID"], "receiptVerificationCommit": os.environ["GITHUB_SHA"],
    "gameplayRerun": False, "nativeClientAndServerAssertionsPassed": True,
    "minecraft": "1.21.1", "neoforge": "21.1.249", "java": "21", "cobblemon": "1.8.4+1.21.1",
    "clientProcesses": 1, "dedicatedServerProcesses": 1, "actualConnectionsInRenderedRun": 2,
    "samePlayerIdentity": True, "samePokemonIdentityBeforeAndAfterRejoin": True,
    "partyCountBeforeDisconnect": 1, "partyCountAfterRejoin": 1, "grantAcknowledgments": 1,
    "committedReceiptPreserved": True, "starterEligibilityRemainsDenied": True,
    "noSecondClaimUiOrOffer": True, "noStarterReminderAfterRejoin": True,
    "postRejoinObservedTicks": client["postRejoinObservedTicks"], "postRejoinObservedSeconds": client["postRejoinObservedSeconds"],
    "starter": {"entryId": "kanto-cubone", "species": "cobblemon:cubone", "form": "Normal", "level": 10},
    "nativeMouseClicks": 7, "nativeEscapeKeyInputs": 1, "normalizations": normalized,
    "originalEvidenceArtifact": "easier-starter-beta4-rejoin-evidence-" + SOURCE_COMMIT,
    "originalEvidenceArtifactId": 15665452271, "originalEvidenceZipSha256": SOURCE_ZIP_SHA256,
    "originalFilesUnchanged": FILES, "originalCaptureCount": 3,
    "privateRosterParityRerun": False,
    "reusedWithoutRerun": ["beta.4 normal mouse/layout: 46941464898", "beta.4 compact: 46934861304",
                            "prior beta.2 source/restart: 46833123125", "prior headless/matrix: 46731529341"],
    "limits": ["Original rendered fixture uses software OpenGL, native X11 XTEST input and a packaged JAR with excluded CI helpers",
               "No physical hardware, full-pack, server-restart or abrupt-disconnect claim", "This run checks saved evidence only; every screenshot remains attributed to its original rendered run"],
}
(output / "verification.json").write_text(json.dumps(verification, indent=2) + "\n")
manifest = dict(verification, namedEvidenceArtifact="easier-starter-beta4-rejoin-evidence-" + os.environ["GITHUB_SHA"],
                originalCaptures=[dict(c, artifactPath="original-run-" + SOURCE_RUN + "/" + c["file"]) for c in captures],
                privacy="Original fixture captures and sanitized results only; private identities, tokens and world/player saves excluded")
(output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
(output / "README.txt").write_text(
    "EXACT BETA.4 NATIVE REJOIN — ORIGINAL RENDERED EVIDENCE AND RECEIPT RECONCILIATION\n\n"
    "Rendered run: https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/" + SOURCE_RUN
    + "\nRendered commit: " + SOURCE_COMMIT
    + "\nReceipt-only run: https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/" + os.environ["GITHUB_RUN_ID"]
    + "\nReceipt-only commit: " + os.environ["GITHUB_SHA"]
    + "\nJAR: " + JAR_NAME + "\nSHA-256: " + JAR_SHA256
    + "\n\nThe actual client and both server snapshots passed. The original workflow then failed its final comparison "
      "because the Escape key event has an optional button:null in Python and Gson omits that member. "
      "This job verifies the complete pinned original file set, permits exactly that one metadata representation "
      "difference, and preserves every original byte. It does not launch Minecraft, rebuild the JAR, or repeat gameplay.\n\n"
      "Native confirmation granted one Normal-form level-10 Cubone. Native Disconnect and Direct Connection rejoined "
      "the same player to the same running server. Client and server retained the same one Pokemon and committed "
      "receipt, with eligibility denied and no second claim UI, offer, reminder or grant during 246 ticks / at least "
      "12 seconds of post-rejoin observation. Private identity comparisons completed in the rendered run and are "
      "represented by the persisted three-way comparison marker, not exported identity data.\n\n"
      "All screenshots are original captures from rendered run " + SOURCE_RUN
    + "; there are no screenshots from this headless receipt job. Existing size, overlap, compact and private-roster "
      "parity scopes are not rerun. See manifest.json for exact hashes, attribution and limits.\n")
print("Pinned native rejoin evidence verified: 2 real connections, 1 retained starter, no second claim; no gameplay rerun.")
print("Exactly one Escape optional-button null/absent representation normalized; all original files and captures preserved.")
