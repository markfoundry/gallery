#!/usr/bin/env python3
"""Writes the oracle: the JCA format code of the trunk commit below, copied with ONE change, the namespace
`com.markfoundry.gallery.` (the code's namespace at that commit) made `com.markfoundry.sealedbucket.oracle.` (so it cannot clash
with, or call, the code it judges).
oracle-sources.txt lists each file's git blob id at that commit; OracleCopyTest undoes the one change and checks the id,
so a hand edit of the oracle fails the build. Run from anywhere: python3 -I kotlin/oracle/copy.py. It reads that commit, so it runs
only in a clone that has it (the gallery repository, where the package was made); the paths below are the paths of that commit.
"""
import pathlib
import subprocess

COMMIT = "44c47874"
FILES = [
    "backup/cloud/CloudFormat.kt",
    "backup/cloud/CloudCrypto.kt",
    "backup/cloud/CloudEntry.kt",
    "backup/cloud/CloudCode.kt",
    "backup/cloud/SealedBucketInternal.kt",
    "backup/cloud/StrictJson.kt",
    "backup/cloud/Utf8.kt",
    "net/SigV4.kt",
    "vault/RecoveryCode.kt",
    # Stage 1b: the object address check, the Kotlin the parsers differential holds the Rust check to. ShareManifest and ShareLink are not
    # copied: they need ShareSeal and ShareId, which need the whole index; they stay Kotlin in the package (no main caller reads with them).
    "net/ShareAddress.kt",
    "net/BucketEndpoint.kt",
]
SRC = "cloudcore/src/main/kotlin/com/markfoundry/gallery/"  # the folder at COMMIT, before the namespace rename and the move
FROM, TO = "com.markfoundry.gallery.", "com.markfoundry.sealedbucket.oracle."

here = pathlib.Path(__file__).resolve().parent
root = here.parent.parent  # the package (kotlin/oracle is two folders down)
out = here / "src/main/kotlin/com/markfoundry/sealedbucket/oracle"
lines = [f"# The oracle's sources: git blob id at {COMMIT}, path. Written by copy.py; never edit by hand."]
for f in FILES:
    path = SRC + f
    text = subprocess.run(["git", "show", f"{COMMIT}:{path}"], cwd=root, check=True, capture_output=True).stdout.decode("utf-8")
    assert TO not in text, f"{f} already names the oracle namespace"
    blob = subprocess.run(["git", "rev-parse", f"{COMMIT}:{path}"], cwd=root, check=True, capture_output=True).stdout.decode().strip()
    target = out / f
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text.replace(FROM, TO), encoding="utf-8")
    lines.append(f"{blob} {f}")
# The matrix's oracle column: the Kotlin driver of the same commit over the oracle's classes (one more change: its class name).
driver = "tools/vectors/KotlinDriver.java"  # its path at COMMIT; the package keeps it at the same path
text = subprocess.run(["git", "show", f"{COMMIT}:{driver}"], cwd=root, check=True, capture_output=True).stdout.decode("utf-8")
blob = subprocess.run(["git", "rev-parse", f"{COMMIT}:{driver}"], cwd=root, check=True, capture_output=True).stdout.decode().strip()
(root / "tools/vectors/OracleDriver.java").write_text(text.replace(FROM, TO).replace("KotlinDriver", "OracleDriver"), encoding="utf-8")
lines.append(f"{blob} ../../tools/vectors/OracleDriver.java")
(here / "oracle-sources.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"copied {len(FILES)} files and the driver from {COMMIT}")
