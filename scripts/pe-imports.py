#!/usr/bin/env python3
"""List the DLLs a Windows PE file imports (normal and delay-load), one per line, lowercased.

    python3 -I scripts/pe-imports.py <file.exe>      the imports; exit 2 if the file isn't a PE it can read
    python3 -I scripts/pe-imports.py --selftest      builds small PE files in memory and checks the parser
    python3 -I scripts/pe-imports.py --fixture <out> <dll,dll,...>   writes such a PE (for check-helpers' self-test)

Standard library only, so it runs the same on every CI runner and reads x64 and ARM64 binaries alike. Used by
scripts/check-helpers.sh to refuse helpers that need the MSVC runtime DLLs.
"""
import struct
import sys

IMPORT_DIR = 1
DELAY_IMPORT_DIR = 13
IMPORT_DESCRIPTOR_SIZE = 20
DELAY_DESCRIPTOR_SIZE = 32
SECTION_HEADER_SIZE = 40
MAX_DESCRIPTORS = 4096  # far more than any real binary; stops a corrupt table from looping forever
MAX_NAME = 512


class PeError(Exception):
    pass


def u16(b, off):
    if off < 0 or off + 2 > len(b):
        raise PeError(f"read past the end at {off:#x}")
    return struct.unpack_from("<H", b, off)[0]


def u32(b, off):
    if off < 0 or off + 4 > len(b):
        raise PeError(f"read past the end at {off:#x}")
    return struct.unpack_from("<I", b, off)[0]


def imports(b):
    if b[:2] != b"MZ":
        raise PeError("no MZ header")
    pe = u32(b, 0x3C)
    if b[pe:pe + 4] != b"PE\0\0":
        raise PeError("no PE signature")
    coff = pe + 4
    nsections = u16(b, coff + 2)
    opt_size = u16(b, coff + 16)
    opt = coff + 20
    magic = u16(b, opt)
    if magic == 0x20B:  # PE32+
        ndirs, dirs = u32(b, opt + 108), opt + 112
    elif magic == 0x10B:  # PE32
        ndirs, dirs = u32(b, opt + 92), opt + 96
    else:
        raise PeError(f"unknown optional header magic {magic:#x}")
    sections = []
    for i in range(nsections):
        s = opt + opt_size + i * SECTION_HEADER_SIZE
        vsize, vaddr, rawsize, rawptr = u32(b, s + 8), u32(b, s + 12), u32(b, s + 16), u32(b, s + 20)
        sections.append((vaddr, max(vsize, rawsize), rawptr))

    def offset(rva):
        for vaddr, size, rawptr in sections:
            if vaddr <= rva < vaddr + size:
                return rawptr + (rva - vaddr)
        raise PeError(f"RVA {rva:#x} is in no section")

    def name_at(rva):
        off = offset(rva)
        end = b.find(b"\0", off, off + MAX_NAME)
        if end < 0:
            raise PeError(f"unterminated DLL name at {off:#x}")
        return b[off:end].decode("ascii", "replace").lower()

    def directory(index):
        if index >= ndirs:
            return 0, 0
        return u32(b, dirs + 8 * index), u32(b, dirs + 8 * index + 4)

    found = []
    rva, size = directory(IMPORT_DIR)
    if rva:
        off = offset(rva)
        for i in range(MAX_DESCRIPTORS):
            d = off + i * IMPORT_DESCRIPTOR_SIZE
            fields = struct.unpack_from("<5I", b, d) if d + IMPORT_DESCRIPTOR_SIZE <= len(b) else None
            if fields is None:
                raise PeError("import table runs past the end")
            if not any(fields):
                break
            found.append(name_at(fields[3]))
        else:
            raise PeError("import table has no end")
    rva, size = directory(DELAY_IMPORT_DIR)
    if rva:
        off = offset(rva)
        for i in range(MAX_DESCRIPTORS):
            d = off + i * DELAY_DESCRIPTOR_SIZE
            fields = struct.unpack_from("<8I", b, d) if d + DELAY_DESCRIPTOR_SIZE <= len(b) else None
            if fields is None:
                raise PeError("delay-import table runs past the end")
            if not any(fields):
                break
            found.append(name_at(fields[1]))
        else:
            raise PeError("delay-import table has no end")
    return found


def build_pe(dlls, delay=(), pe32plus=True):
    """A minimal PE with one section holding an import table (and a delay-import table) for the given DLLs."""
    sect_rva, file_align = 0x1000, 0x200
    data = bytearray()
    names = {}
    for n in list(dlls) + list(delay):
        names[n] = len(data)
        data += n.encode() + b"\0"
    while len(data) % 4:
        data += b"\0"
    imp_off = len(data)
    for n in dlls:
        data += struct.pack("<5I", 0, 0, 0, sect_rva + names[n], 0)
    data += bytes(IMPORT_DESCRIPTOR_SIZE)
    delay_off = len(data)
    for n in delay:
        data += struct.pack("<8I", 1, sect_rva + names[n], 0, 0, 0, 0, 0, 0)
    data += bytes(DELAY_DESCRIPTOR_SIZE)
    ndirs = 16
    opt_size = (112 if pe32plus else 96) + 8 * ndirs
    pe = 0x40
    headers = bytearray(file_align)
    headers[0:2] = b"MZ"
    struct.pack_into("<I", headers, 0x3C, pe)
    headers[pe:pe + 4] = b"PE\0\0"
    struct.pack_into("<HHIIIHH", headers, pe + 4, 0x8664, 1, 0, 0, 0, opt_size, 0x22)
    opt = pe + 24
    struct.pack_into("<H", headers, opt, 0x20B if pe32plus else 0x10B)
    struct.pack_into("<I", headers, opt + (108 if pe32plus else 92), ndirs)
    dirs = opt + (112 if pe32plus else 96)
    if dlls:
        struct.pack_into("<II", headers, dirs + 8 * IMPORT_DIR, sect_rva + imp_off, len(dlls) * 20)
    if delay:
        struct.pack_into("<II", headers, dirs + 8 * DELAY_IMPORT_DIR, sect_rva + delay_off, len(delay) * 32)
    sect = opt + opt_size
    headers[sect:sect + 8] = b".idata\0\0"
    struct.pack_into("<IIII", headers, sect + 8, len(data), sect_rva, len(data), file_align)
    return bytes(headers) + bytes(data)


def selftest():
    cases = [
        (build_pe(["KERNEL32.dll", "VCRUNTIME140_1.dll"]), ["kernel32.dll", "vcruntime140_1.dll"]),
        (build_pe(["kernel32.dll"], delay=["api-ms-win-crt-runtime-l1-1-0.dll"]),
         ["kernel32.dll", "api-ms-win-crt-runtime-l1-1-0.dll"]),
        (build_pe(["ws2_32.dll"], pe32plus=False), ["ws2_32.dll"]),
        (build_pe([]), []),
    ]
    for pe, want in cases:
        got = imports(pe)
        assert got == want, (got, want)
    for bad in (b"", b"MZ" + bytes(100), b"\x7fELF" + bytes(100), build_pe(["a.dll"])[:0x210]):
        try:
            imports(bad)
        except PeError:
            continue
        raise AssertionError("a broken file was read without an error")
    print("pe-imports selftest: ok")


def main():
    if sys.argv[1:] == ["--selftest"]:
        selftest()
        return 0
    if len(sys.argv) == 4 and sys.argv[1] == "--fixture":
        with open(sys.argv[2], "wb") as f:
            f.write(build_pe([n for n in sys.argv[3].split(",") if n]))
        return 0
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        with open(sys.argv[1], "rb") as f:
            for n in imports(f.read()):
                print(n)
    except (OSError, PeError) as e:
        print(f"pe-imports: {sys.argv[1]}: {e}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
