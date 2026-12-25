#!/usr/bin/env python3
"""Synthetic JPEGs for checking the JPG to HEIC converter on the emulator (docs/HEIC-CONVERT.md, "Checking on the emulator").

    tools/heic/make_fixtures.py OUT_DIR

Needs ffmpeg and sips (macOS) on the host; no pip packages. Writes six JPEGs of about 1 MB into OUT_DIR:

  IMG_20261111_090000.jpg  2001 x 1501 (odd both ways), EXIF size 2001 x 1501
  IMG_20261112_100000.jpg  2001 x 1501, orientation 6 with a thumbnail: upright 1501 x 2001, encoded 1500 x 2000
  IMG_20261113_090000.jpg  Ultra HDR: hdrgm XMP, gain map JPEG appended and listed in an MPF index
  IMG_20261114_090000.jpg  extra image inside: a second picture of 102 KB appended and listed in an MPF index
  IMG_20261115_090000.jpg  odd + Ultra HDR + extra image (all three reasons at once)
  IMG_20261116_090000.jpg  plain control, 2000 x 1500

The even-sized bases are cut from the same picture as the odd ones, so every fixture compresses (a HEIC of it is well under
90 % of the JPG) and a conversion shows.

Every file carries camera EXIF (Make, Model, DateTimeOriginal, PixelX/YDimension), so the library dates it by the camera
and the EXIF update on a trimmed photo can be read back. Nothing here is a real photo; nothing is downloaded.
"""
import os
import struct
import subprocess
import sys
import tempfile


def run(*cmd):
    subprocess.run(cmd, check=True, capture_output=True)


def make_bases(work):
    """base_odd.jpg 2001x1501, base_even.jpg 2000x1500 (test pattern plus noise, about 0.9 MB) and gain.jpg (grayscale noise, 102 KB)."""
    pattern = "testsrc2=size=%s:rate=1,noise=alls=22:allf=t+u"
    big = os.path.join(work, 'big.jpg')
    run('ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', pattern % '2002x1502', '-frames:v', '1', '-q:v', '3', '-pix_fmt', 'yuvj420p', big)
    # ffmpeg only writes even sizes: sips crops one pixel row and column away.
    run('sips', '-c', '1501', '2001', '-s', 'format', 'jpeg', '-s', 'formatOptions', '90', big, '--out', os.path.join(work, 'base_odd.jpg'))
    # The even one is cut from the same picture the same way, so it compresses as the odd one does (a straight ffmpeg file
    # keeps its noise so finely that a HEIC of it is no smaller, and a photo that cannot get 10 % smaller shows no conversion).
    run('sips', '-c', '1500', '2000', '-s', 'format', 'jpeg', '-s', 'formatOptions', '90', big, '--out', os.path.join(work, 'base_even.jpg'))
    run('ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'color=gray:size=500x376:rate=1,noise=alls=40:allf=t+u',
        '-frames:v', '1', '-q:v', '4', '-pix_fmt', 'gray', os.path.join(work, 'gain.jpg'))


def segments(jpeg):
    """The marker segments before SOS as (marker, bytes), then the rest of the file from SOS on."""
    assert jpeg[:2] == b'\xff\xd8'
    i = 2
    out = []
    while jpeg[i] == 0xFF and jpeg[i + 1] != 0xDA:
        length = (jpeg[i + 2] << 8) | jpeg[i + 3]
        out.append((jpeg[i + 1], jpeg[i:i + 2 + length]))
        i += 2 + length
    return out, jpeg[i:]


def seg(marker, payload):
    return b'\xff' + bytes([marker]) + struct.pack('>H', len(payload) + 2) + payload


def exif(date, w, h, orientation=1, thumbnail=False):
    """Little-endian EXIF: Make, Model, Orientation, DateTime in IFD0; DateTimeOriginal and PixelX/YDimension in the Exif IFD."""
    make, model, dt = b'TestCam\0', b'Fixture 1\0', date.encode() + b'\0'
    ifd0_size = 2 + 5 * 12 + 4
    off_make = 8 + ifd0_size
    off_model = off_make + len(make)
    off_dt0 = off_model + len(model)
    off_exif = off_dt0 + len(dt)
    exif_ifd_size = 2 + 3 * 12 + 4
    off_dto = off_exif + exif_ifd_size
    off_ifd1 = off_dto + len(dt)
    ifd0 = struct.pack('<H', 5)
    for tag, typ, count, val in [(0x010F, 2, len(make), off_make), (0x0110, 2, len(model), off_model), (0x0112, 3, 1, orientation),
                                 (0x0132, 2, len(dt), off_dt0), (0x8769, 4, 1, off_exif)]:
        ifd0 += struct.pack('<HHI', tag, typ, count) + (struct.pack('<H', val) + b'\0\0' if typ == 3 else struct.pack('<I', val))
    ifd0 += struct.pack('<I', off_ifd1 if thumbnail else 0)
    exif_ifd = struct.pack('<H', 3) + struct.pack('<HHII', 0x9003, 2, len(dt), off_dto)
    exif_ifd += struct.pack('<HHII', 0xA002, 4, 1, w) + struct.pack('<HHII', 0xA003, 4, 1, h) + struct.pack('<I', 0)
    tiff = b'II*\0' + struct.pack('<I', 8) + ifd0 + make + model + dt + exif_ifd + dt
    if thumbnail:
        # IFD1 pointing at four bytes: enough for the converter to see a thumbnail and drop it when it turns the photo.
        jpeg_at = len(tiff) + 2 + 2 * 12 + 4
        tiff += struct.pack('<H', 2) + struct.pack('<HHII', 0x0201, 4, 1, jpeg_at) + struct.pack('<HHII', 0x0202, 4, 1, 4)
        tiff += struct.pack('<I', 0) + b'\xff\xd8\xff\xd9'
    return seg(0xE1, b'Exif\0\0' + tiff)


def xmp(body):
    return seg(0xE1, b'http://ns.adobe.com/xap/1.0/\0' + body.encode())


def hdr_primary_xmp(gain_len):
    return xmp(
        '<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.2"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
        '<rdf:Description rdf:about="" xmlns:Container="http://ns.google.com/photos/1.0/container/" '
        'xmlns:Item="http://ns.google.com/photos/1.0/container/item/" xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0">'
        '<Container:Directory><rdf:Seq>'
        '<rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg"/></rdf:li>'
        '<rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="GainMap" Item:Mime="image/jpeg" Item:Length="%d"/></rdf:li>'
        '</rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>' % gain_len
    )


def gain_map_jpeg(gain):
    """The gain map: a grayscale JPEG with its own hdrgm XMP and a large gain, so a decode that applied it would look much brighter."""
    parts, rest = segments(gain)
    keep = [s for m, s in parts if m != 0xE1]
    x = xmp(
        '<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
        '<rdf:Description rdf:about="" xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0" hdrgm:GainMapMin="0" '
        'hdrgm:GainMapMax="3" hdrgm:Gamma="1" hdrgm:OffsetSDR="0.015625" hdrgm:OffsetHDR="0.015625" hdrgm:HDRCapacityMin="0" '
        'hdrgm:HDRCapacityMax="3" hdrgm:BaseRenditionIsHDR="False"/></rdf:RDF></x:xmpmeta>'
    )
    return b'\xff\xd8' + x + b''.join(keep) + rest


def mpf(primary_size, others, mp_header_at):
    """MPF APP2 for a primary of primary_size bytes followed directly by the pictures sized in others. Offsets count from the MP header."""
    n = 1 + len(others)
    header = b'MM\0*' + struct.pack('>I', 8)
    entries_at = 8 + 2 + 3 * 12 + 4
    ifd = struct.pack('>H', 3) + struct.pack('>HHI', 0xB000, 7, 4) + b'0100'
    ifd += struct.pack('>HHII', 0xB001, 4, 1, n) + struct.pack('>HHII', 0xB002, 7, 16 * n, entries_at) + struct.pack('>I', 0)
    entries = struct.pack('>IIIHH', 0x030000, primary_size, 0, 0, 0)
    at = primary_size
    for size in others:
        entries += struct.pack('>IIIHH', 0, size, at - mp_header_at, 0, 0)
        at += size
    return seg(0xE2, b'MPF\0' + header + ifd + entries)


def build(work, out_dir, name, base, date, exif_w, exif_h, orientation=1, hdr=False, extra=False, thumbnail=False):
    def read(n):
        with open(os.path.join(work, n), 'rb') as f:
            return f.read()

    parts, rest = segments(read(base))
    keep = [s for m, s in parts if m not in (0xE1, 0xED, 0xE2)]
    others = []
    if hdr:
        others.append(gain_map_jpeg(read('gain.jpg')))
    if extra:
        others.append(read('gain.jpg'))
    head = b'\xff\xd8' + exif(date, exif_w, exif_h, orientation, thumbnail) + (hdr_primary_xmp(len(others[0])) if hdr else b'')
    if others:
        # The MPF segment's size depends only on how many pictures there are: build once to learn it, then with the real offsets.
        size = len(mpf(0, [0] * len(others), 0))
        primary_size = len(head) + size + len(b''.join(keep)) + len(rest)
        body = head + mpf(primary_size, [len(o) for o in others], len(head) + 8) + b''.join(keep) + rest
        assert len(body) == primary_size
    else:
        body = head + b''.join(keep) + rest
    with open(os.path.join(out_dir, name), 'wb') as f:
        f.write(body + b''.join(others))
    print(name, len(body) + sum(len(o) for o in others), 'bytes, pictures after the first:', [len(o) for o in others])


def main(out_dir):
    os.makedirs(out_dir, exist_ok=True)
    with tempfile.TemporaryDirectory() as work:
        make_bases(work)
        build(work, out_dir, 'IMG_20261111_090000.jpg', 'base_odd.jpg', '2026:11:11 09:00:00', 2001, 1501)
        build(work, out_dir, 'IMG_20261112_100000.jpg', 'base_odd.jpg', '2026:11:12 10:00:00', 2001, 1501, orientation=6, thumbnail=True)
        build(work, out_dir, 'IMG_20261113_090000.jpg', 'base_even.jpg', '2026:11:13 09:00:00', 2000, 1500, hdr=True)
        build(work, out_dir, 'IMG_20261114_090000.jpg', 'base_even.jpg', '2026:11:14 09:00:00', 2000, 1500, extra=True)
        build(work, out_dir, 'IMG_20261115_090000.jpg', 'base_odd.jpg', '2026:11:15 09:00:00', 2001, 1501, hdr=True, extra=True)
        build(work, out_dir, 'IMG_20261116_090000.jpg', 'base_even.jpg', '2026:11:16 09:00:00', 2000, 1500)


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
