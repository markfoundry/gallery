#!/usr/bin/env python3
"""Checks that every native library in an APK, an AAB, a bundletool .apks archive or a folder works with 16 KB memory pages.

    python3 tools/play/check-16kb.py app/build/outputs/apk/release/app-release.apk app/build/outputs/bundle/release/app-release.aab

Play requires it of apps that target Android 15 or newer (arm64-v8a and x86_64 libraries). Two things must hold:
  1. ELF: every PT_LOAD segment has p_align >= 0x4000 (16 KB). Read from the program headers, no tools needed.
  2. ZIP (APK and .apks only): the library is STORED (not compressed) and its data starts on a 16 KB boundary of the file, so the
     system can map it straight from the APK. The offset is computed from the LOCAL file header (30 + name + local extra length),
     because zipalign's padding is in the local extra field and the central directory's copy of the length can differ.
  An .aab is checked for the ELF part only: Play builds the APKs from it, and what a phone gets is what `bundletool build-apks` makes
  (check that .apks archive with this script too).

Python 3 standard library only. Exit code: 0 all fine, 1 a library fails (or the file has none), 2 a file could not be read.
"""
import io
import os
import struct
import sys
import zipfile

KB16 = 16384
PT_LOAD = 1


class Result:
    def __init__(self, name):
        self.name = name
        self.problems = []
        self.detail = ""

    @property
    def ok(self):
        return not self.problems


def load_aligns(data):
    """p_align of every PT_LOAD segment of an ELF image (32 or 64 bit, either byte order). ValueError when it is not one."""
    if len(data) < 20 or data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    wide = {1: False, 2: True}.get(data[4])
    e = {1: "<", 2: ">"}.get(data[5])
    if wide is None or e is None:
        raise ValueError("unknown ELF class or byte order")
    if wide:
        if len(data) < 64:
            raise ValueError("truncated ELF header")
        phoff, = struct.unpack_from(e + "Q", data, 32)
        phentsize, phnum = struct.unpack_from(e + "HH", data, 54)
        field = lambda base: struct.unpack_from(e + "Q", data, base + 48)[0]  # p_align
    else:
        if len(data) < 52:
            raise ValueError("truncated ELF header")
        phoff, = struct.unpack_from(e + "I", data, 28)
        phentsize, phnum = struct.unpack_from(e + "HH", data, 42)
        field = lambda base: struct.unpack_from(e + "I", data, base + 28)[0]
    aligns = []
    for i in range(phnum):
        base = phoff + i * phentsize
        if base + phentsize > len(data):
            raise ValueError("program headers run past the end of the file")
        if struct.unpack_from(e + "I", data, base)[0] == PT_LOAD:
            aligns.append(field(base))
    return aligns


def elf_problems(data):
    try:
        aligns = load_aligns(data)
    except ValueError as err:
        return [str(err)], []
    problems = []
    if not aligns:
        problems.append("no PT_LOAD segment")
    for a in aligns:
        if a < KB16:
            problems.append("PT_LOAD p_align 0x%x is below 0x4000" % a)
    return problems, aligns


def local_data_offset(raw, info):
    """Where the entry's bytes start: its local header, 30 bytes, the name and the LOCAL extra field."""
    raw.seek(info.header_offset)
    head = raw.read(30)
    if len(head) < 30 or head[:4] != b"PK\x03\x04":
        raise ValueError("bad local header for " + info.filename)
    name_len, extra_len = struct.unpack("<HH", head[26:30])
    return info.header_offset + 30 + name_len + extra_len


def is_native_lib(name, kind):
    parts = name.split("/")
    if not name.endswith(".so"):
        return False
    return (parts[0] == "lib") if kind in ("apk", "apks") else (len(parts) > 2 and parts[1] == "lib")


def check_zip(raw, label, kind):
    """Results for every native library in the zip `raw` (a binary file object). kind: apk, aab or apks."""
    results = []
    with zipfile.ZipFile(raw) as z:
        for info in z.infolist():
            if kind == "apks" and info.filename.endswith(".apk"):
                for inner in check_zip(io.BytesIO(z.read(info)), info.filename, "apk"):
                    inner.name = info.filename + "!" + inner.name
                    results.append(inner)
                continue
            if not is_native_lib(info.filename, "apk" if kind == "apks" else kind):
                continue
            r = Result(info.filename)
            problems, aligns = elf_problems(z.read(info))
            r.problems += problems
            r.detail = "segments " + ",".join("0x%x" % a for a in aligns)
            if kind != "aab":
                if info.compress_type != zipfile.ZIP_STORED:
                    r.problems.append("compressed in the zip (must be stored)")
                else:
                    off = local_data_offset(raw, info)
                    r.detail += ", stored at offset %d (mod 16 KB = %d)" % (off, off % KB16)
                    if off % KB16:
                        r.problems.append("not 16 KB aligned in the zip (offset %d, remainder %d)" % (off, off % KB16))
            results.append(r)
    return results


def detect_kind(raw):
    with zipfile.ZipFile(raw) as z:
        names = z.namelist()
    raw.seek(0)
    if "BundleConfig.pb" in names:
        return "aab"
    if "AndroidManifest.xml" not in names and any(n.endswith(".apk") for n in names):
        return "apks"
    return "apk"


def check_path(path):
    if os.path.isdir(path):
        out = []
        for root, _, files in os.walk(path):
            for f in sorted(files):
                if f.endswith((".so", ".apk", ".aab", ".apks")):
                    out += check_path(os.path.join(root, f))
        return out
    if path.endswith(".so"):
        with open(path, "rb") as f:
            r = Result(path)
            r.problems, aligns = elf_problems(f.read())
            r.detail = "segments " + ",".join("0x%x" % a for a in aligns)
        return [r]
    with open(path, "rb") as f:
        kind = detect_kind(f)
        results = check_zip(f, path, kind)
    for r in results:
        r.name = "%s: %s" % (os.path.basename(path), r.name)
    return results


def main(argv):
    if not argv or argv[0] in ("-h", "--help"):
        print(__doc__)
        return 2
    code = 0
    for path in argv:
        try:
            results = check_path(path)
        except (OSError, ValueError, zipfile.BadZipFile) as err:
            print("ERROR  %s: %s" % (path, err))
            code = max(code, 2)
            continue
        if not results:
            print("FAIL   %s: no native library found (check the right file was given)" % path)
            code = max(code, 1)
        for r in results:
            print("%s  %s  (%s)" % ("PASS" if r.ok else "FAIL", r.name, r.detail))
            for p in r.problems:
                print("          - " + p)
            if not r.ok:
                code = max(code, 1)
    print("16 KB check: %s" % ("PASS" if code == 0 else "FAIL"))
    return code


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
