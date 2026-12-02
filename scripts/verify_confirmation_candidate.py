"""Hosted-only artifact comparison for the confirmation layout fix.

The old green JAR is an input for byte comparison, never relaunched here.
Only PickerScreen and version metadata may differ in the new distributable.
"""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import zipfile

if os.environ.get("GITHUB_ACTIONS") != "true":
    raise SystemExit("Candidate preparation is restricted to hosted GitHub Actions.")

BASELINE_COMMIT = "e884239df15756fa7f244754247d358b8fe41634"
BASELINE_SHA = "56cec0d118d14cbbcac2d04969c6027b5e27024a2a56729660d659569d9e741c"
SOURCE_SHA = "591835a82ae1bfdc72ef8e07292eae6ea82cd9cd2c2f5971bc41263907d24e6d"
baseline = list(Path("build/baseline-input").rglob("Easier-Cobblemon-Starter-0.1.0-beta.2.jar"))
candidates = list(Path("build/libs").glob("*.jar"))
assert len(baseline) == len(candidates) == 1, (baseline, candidates)
old, new = baseline[0], candidates[0]
assert new.name == "Easier-Cobblemon-Starter-0.1.0-beta.3.jar"
assert old.stat().st_size == 107858 and hashlib.sha256(old.read_bytes()).hexdigest() == BASELINE_SHA

subprocess.run([
    "git", "diff", "--exit-code", BASELINE_COMMIT, "HEAD", "--", "src/main/java", "src/main/resources",
    "settings.gradle", "gradle.properties", ":!src/main/java/dev/anya/easierstarter/ci",
    ":!src/main/java/dev/anya/easierstarter/client/PickerScreen.java", ":!src/main/resources/META-INF/neoforge.mods.toml"
], check=True)
for path in ("build.gradle", "src/main/resources/META-INF/neoforge.mods.toml"):
    original = subprocess.check_output(["git", "show", BASELINE_COMMIT + ":" + path])
    assert original.replace(b"0.1.0-beta.2", b"0.1.0-beta.3") == Path(path).read_bytes(), path
assert hashlib.sha256(Path("evidence/source/starters.json").read_bytes()).hexdigest() == SOURCE_SHA

allowed = {"dev/anya/easierstarter/client/PickerScreen.class", "META-INF/MANIFEST.MF", "META-INF/neoforge.mods.toml"}
unchanged = []
changed = []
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
        assert before.read(name).replace(b"0.1.0-beta.2", b"0.1.0-beta.3") == after.read(name), name
    assert not any(name.startswith(("dev/anya/easierstarter/ci/", "com/cobblemon/")) for name in names)
    preset_sha = hashlib.sha256(after.read("presets/unyielding.json")).hexdigest()
    assert preset_sha == "b88af2ce8e787542ea49b5a3f3fe7bac9af577d4cb980065ad2b0f4f796e9605"

receipt = {
    "file": new.name, "sha256": hashlib.sha256(new.read_bytes()).hexdigest(), "bytes": new.stat().st_size,
    "commit": os.environ["GITHUB_SHA"], "run_id": os.environ["GITHUB_RUN_ID"],
    "minecraft": "1.21.1", "neoforge": "21.1.249", "java": "21", "cobblemon": "1.8.4+1.21.1",
    "baselineCandidateCommit": BASELINE_COMMIT, "baselineJarSha256": BASELINE_SHA,
    "baselineCandidateRun": "46731529341", "priorRosterRestartRun": "46833123125", "priorScale3Run": "46848517309",
    "changedJarEntries": changed, "unchangedJarEntryCount": len(unchanged),
    "serverGrantNetworkAndRosterBytesUnchanged": True, "sourceConfigSha256": SOURCE_SHA,
    "packagedPresetSha256": preset_sha,
    "scope": "New JAR with only confirmation layout and version metadata changed; prior passing suites retained as baseline evidence"
}
Path("build/confirmation-clearance-input.json").write_text(json.dumps(receipt, indent=2) + "\n")
print(json.dumps(receipt, indent=2))
