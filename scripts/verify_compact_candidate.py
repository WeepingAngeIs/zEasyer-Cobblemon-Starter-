"""Hosted-only binary comparison and original before-image preservation.

Only PickerScreen and version metadata may change from the exact beta.3 JAR.
The earlier 640x480 run passed grant assertions but failed visual review.
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

if os.environ.get("GITHUB_ACTIONS") != "true":
    raise SystemExit("Candidate preparation is restricted to hosted GitHub Actions.")

BASELINE_COMMIT = "9759456e1c996e4e593c6b1dbf7fa60e58d09750"
BASELINE_SHA = "8f8dccae610914267376db6fa0dedc04d2ef454a15c9b2d2cf3ce9beabceaf34"
SOURCE_SHA = "591835a82ae1bfdc72ef8e07292eae6ea82cd9cd2c2f5971bc41263907d24e6d"
baseline = list(Path("build/baseline-input").rglob("Easier-Cobblemon-Starter-0.1.0-beta.3.jar"))
candidates = list(Path("build/libs").glob("*.jar"))
assert len(baseline) == len(candidates) == 1, (baseline, candidates)
old, new = baseline[0], candidates[0]
assert new.name == "Easier-Cobblemon-Starter-0.1.0-beta.4.jar"
assert old.stat().st_size == 108594 and hashlib.sha256(old.read_bytes()).hexdigest() == BASELINE_SHA

subprocess.run([
    "git", "diff", "--exit-code", BASELINE_COMMIT, "HEAD", "--", "src/main/java", "src/main/resources",
    "settings.gradle", "gradle.properties", ":!src/main/java/dev/anya/easierstarter/ci",
    ":!src/main/java/dev/anya/easierstarter/client/PickerScreen.java", ":!src/main/resources/META-INF/neoforge.mods.toml"
], check=True)
for path in ("build.gradle", "src/main/resources/META-INF/neoforge.mods.toml"):
    original = subprocess.check_output(["git", "show", BASELINE_COMMIT + ":" + path])
    assert original.replace(b"0.1.0-beta.3", b"0.1.0-beta.4") == Path(path).read_bytes(), path
assert hashlib.sha256(Path("evidence/source/starters.json").read_bytes()).hexdigest() == SOURCE_SHA

allowed = {"dev/anya/easierstarter/client/PickerScreen.class", "META-INF/MANIFEST.MF", "META-INF/neoforge.mods.toml"}
unchanged, changed = [], []
with zipfile.ZipFile(old) as before, zipfile.ZipFile(new) as after:
    assert before.testzip() is None and after.testzip() is None
    names = {name for name in before.namelist() if not name.endswith("/")}
    assert names == {name for name in after.namelist() if not name.endswith("/")}, "Unexpected JAR entry set change"
    for name in sorted(names):
        if before.read(name) == after.read(name):
            unchanged.append(name)
        else:
            assert name in allowed, "Unexpected changed production entry: " + name
            changed.append(name)
    assert set(changed) == allowed, changed
    for name in ("META-INF/MANIFEST.MF", "META-INF/neoforge.mods.toml"):
        assert before.read(name).replace(b"0.1.0-beta.3", b"0.1.0-beta.4") == after.read(name), name
    assert not any(name.startswith(("dev/anya/easierstarter/ci/", "com/cobblemon/")) for name in names)
    preset_sha = hashlib.sha256(after.read("presets/unyielding.json")).hexdigest()
    assert preset_sha == "b88af2ce8e787542ea49b5a3f3fe7bac9af577d4cb980065ad2b0f4f796e9605"

# Reuse the original failed visual scenario, with its actual run and scope.
# Copy only the original PNG and an explicit attribution, never player files.
prior_root = Path("build/compact-before-input")
prior = json.loads((prior_root / "manifest.json").read_text())
assert prior["verificationRun"] == "46934257931"
assert prior["verificationCommit"] == "40b887c5d52ee5cadf605da601115b5963beca08"
assert prior["candidateCommit"] == BASELINE_COMMIT and prior["sha256"] == BASELINE_SHA
captures = [c for c in prior["originalCaptures"] if c["file"] == "compact-choice/compact-keyboard-confirmation.png"]
assert len(captures) == 1
capture = captures[0]
assert capture["sha256"] == "157b98423344da7e42af3fd36e185b48e8c6836e99500f7e664f21de0abe4480"
before_image = prior_root / capture["file"]
assert hashlib.sha256(before_image.read_bytes()).hexdigest() == capture["sha256"]
destination = Path("build/compact-choice-evidence/prior-run-46934257931")
destination.mkdir(parents=True, exist_ok=True)
shutil.copyfile(before_image, destination / "compact-keyboard-confirmation.png")
(destination / "provenance.json").write_text(json.dumps({
    "run": "https://github.com/WeepingAngeIs/zEasyer-Cobblemon-Starter-/actions/runs/46934257931",
    "candidateCommit": BASELINE_COMMIT, "jarSha256": BASELINE_SHA,
    "verificationCommit": prior["verificationCommit"], "originalCapture": capture,
    "scope": "Prior beta.3 original before-image: keyboard/grant assertions passed, but visual review found footer text crossing Back. Not evidence of the new JAR.",
    "pixelsUnmodified": True, "visualReviewPassed": False,
}, indent=2) + "\n")

receipt = {
    "file": new.name, "sha256": hashlib.sha256(new.read_bytes()).hexdigest(), "bytes": new.stat().st_size,
    "commit": os.environ["GITHUB_SHA"], "run_id": os.environ["GITHUB_RUN_ID"],
    "minecraft": "1.21.1", "neoforge": "21.1.249", "java": "21", "cobblemon": "1.8.4+1.21.1",
    "baselineCandidateCommit": BASELINE_COMMIT, "baselineJarSha256": BASELINE_SHA,
    "baselineCandidateRun": "46851644681", "priorRosterRestartRun": "46833123125",
    "priorCompactRun": "46934257931", "changedJarEntries": changed, "unchangedJarEntryCount": len(unchanged),
    "serverGrantNetworkAndRosterBytesUnchanged": True, "sourceConfigSha256": SOURCE_SHA,
    "packagedPresetSha256": preset_sha,
    "scope": "New JAR with only confirmation foreground rendering and version metadata changed; prior passing suites retained as baseline evidence"
}
Path("build/compact-clearance-input.json").write_text(json.dumps(receipt, indent=2) + "\n")
print(json.dumps(receipt, indent=2))
