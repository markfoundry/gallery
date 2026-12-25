"""Checks for check-16kb.py: python3 -B tools/play/test_check_16kb.py (stdlib only, writes nothing outside memory)."""
import importlib.util
import io
import os
import struct
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("check_16kb", os.path.join(HERE, "check-16kb.py"))
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

KB16 = 16384


def elf64(aligns, machine=183, big_endian=False, load_type=1):
    """A minimal ELF64 header with one program header per entry of `aligns` (the PT_LOAD p_align values)."""
    e = ">" if big_endian else "<"
    ident = b"\x7fELF" + bytes([2, 2 if big_endian else 1, 1]) + b"\0" * 9
    header = ident + struct.pack(e + "HHIQQQIHHHHHH", 3, machine, 1, 0, 64, 0, 0, 64, 56, len(aligns), 64, 0, 0)
    phdrs = b"".join(struct.pack(e + "IIQQQQQQ", load_type, 5, 0, 0, 0, 0, 0, a) for a in aligns)
    return header + phdrs


def elf32(aligns):
    ident = b"\x7fELF" + bytes([1, 1, 1]) + b"\0" * 9
    header = ident + struct.pack("<HHIIIIIHHHHHH", 3, 40, 1, 0, 52, 0, 0, 52, 32, len(aligns), 40, 0, 0)
    phdrs = b"".join(struct.pack("<IIIIIIII", 1, 0, 0, 0, 0, 0, 5, a) for a in aligns)
    return header + phdrs


def apk(entries, aligned=True):
    """A zip whose stored entries start on a 16 KB boundary (padding in the LOCAL extra field, like zipalign) or not."""
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for name, data, stored in entries:
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
            if stored and aligned:
                start = buf.tell() + 30 + len(name.encode())
                pad = (-start) % KB16
                info.extra = b"\0" * pad  # the local header carries it; the central directory copy is replaced below
            z.writestr(info, data)
    return buf.getvalue()


class ElfTest(unittest.TestCase):
    def test_reads_every_load_segment(self):
        self.assertEqual([KB16, KB16], check.load_aligns(elf64([KB16, KB16])))

    def test_a_4k_segment_is_reported(self):
        self.assertEqual([4096, KB16], check.load_aligns(elf64([4096, KB16])))

    def test_only_load_segments_count(self):
        self.assertEqual([], check.load_aligns(elf64([4096], load_type=4)))

    def test_32_bit_and_big_endian_headers_are_read(self):
        self.assertEqual([4096], check.load_aligns(elf32([4096])))
        self.assertEqual([KB16], check.load_aligns(elf64([KB16], big_endian=True)))

    def test_not_an_elf_file_raises(self):
        with self.assertRaises(ValueError):
            check.load_aligns(b"PK\x03\x04 not an elf")

    def test_a_truncated_header_raises_instead_of_passing(self):
        with self.assertRaises(ValueError):
            check.load_aligns(elf64([KB16, KB16])[:70])


class ZipTest(unittest.TestCase):
    def results(self, data, kind="apk"):
        return check.check_zip(io.BytesIO(data), "t.apk", kind)

    def test_an_aligned_stored_library_passes(self):
        r = self.results(apk([("lib/arm64-v8a/liba.so", elf64([KB16]), True)]))
        self.assertEqual([], [x for x in r if x.problems])
        self.assertEqual(1, len(r))

    def test_a_library_not_on_a_16k_boundary_fails_in_an_apk(self):
        data = apk([("classes.dex", b"x" * 100, True), ("lib/arm64-v8a/liba.so", elf64([KB16]), True)], aligned=False)
        problems = [p for x in self.results(data) for p in x.problems]
        self.assertTrue(any("not 16 KB aligned in the zip" in p for p in problems), problems)

    def test_a_compressed_library_fails_in_an_apk(self):
        problems = [p for x in self.results(apk([("lib/arm64-v8a/liba.so", elf64([KB16]) + b"\0" * 5000, False)])) for p in x.problems]
        self.assertTrue(any("compressed" in p for p in problems), problems)

    def test_an_elf_with_4k_alignment_fails(self):
        problems = [p for x in self.results(apk([("lib/arm64-v8a/liba.so", elf64([4096]), True)])) for p in x.problems]
        self.assertTrue(any("p_align 0x1000" in p for p in problems), problems)

    def test_the_bundle_checks_the_elf_but_not_the_zip_offsets(self):
        # Play builds the APKs from the bundle: the offsets inside the .aab mean nothing, the ELF segments do.
        data = apk([("base/lib/arm64-v8a/liba.so", elf64([KB16]), False), ("base/lib/arm64-v8a/libb.so", elf64([4096]), False)], aligned=False)
        r = {x.name: x for x in self.results(data, "aab")}
        self.assertEqual([], r["base/lib/arm64-v8a/liba.so"].problems)
        self.assertTrue(r["base/lib/arm64-v8a/libb.so"].problems)

    def test_the_local_extra_length_decides_not_the_central_one(self):
        # zipalign-style padding lives in the LOCAL extra field; a reader that used the central directory's length would be wrong.
        name = "lib/arm64-v8a/liba.so"
        data = apk([(name, elf64([KB16]), True)])
        info = zipfile.ZipFile(io.BytesIO(data)).getinfo(name)
        local = struct.unpack("<HH", data[info.header_offset + 26:info.header_offset + 30])
        self.assertEqual(len(name), local[0])
        self.assertEqual((info.header_offset + 30 + local[0] + local[1]) % KB16, 0)
        self.assertEqual([], [x for x in self.results(data) if x.problems])

    def test_a_zip_with_no_libraries_is_reported_as_empty(self):
        self.assertEqual([], self.results(apk([("classes.dex", b"x", True)])))

    def test_only_lib_paths_count(self):
        self.assertEqual([], self.results(apk([("assets/x.so", b"not elf", True)])))

    def test_an_apks_archive_checks_every_nested_apk(self):
        inner = apk([("lib/arm64-v8a/liba.so", elf64([4096]), True)])
        outer = apk([("splits/base-arm64_v8a.apk", inner, True), ("toc.pb", b"x", True)])
        r = self.results(outer, "apks")
        self.assertEqual(1, len(r))
        self.assertTrue(r[0].problems)
        self.assertTrue(r[0].name.startswith("splits/base-arm64_v8a.apk!"))


class MainTest(unittest.TestCase):
    def test_exit_code_is_nonzero_when_anything_fails(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            good = os.path.join(d, "good.apk")
            bad = os.path.join(d, "bad.apk")
            with open(good, "wb") as f:
                f.write(apk([("lib/arm64-v8a/liba.so", elf64([KB16]), True)]))
            with open(bad, "wb") as f:
                f.write(apk([("lib/arm64-v8a/liba.so", elf64([4096]), True)]))
            self.assertEqual(0, check.main([good]))
            self.assertEqual(1, check.main([good, bad]))
            self.assertEqual(2, check.main([os.path.join(d, "missing.apk")]))
            empty = os.path.join(d, "empty.apk")
            with open(empty, "wb") as f:
                f.write(apk([("classes.dex", b"x", True)]))
            self.assertEqual(1, check.main([empty]), "no native library at all is a failure of the check, not a pass")


if __name__ == "__main__":
    unittest.main()
