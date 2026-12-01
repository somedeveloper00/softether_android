"""Build the offline ARM64 payload from the pinned upstream APK assets."""

import lzma
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import zlib


LIBRARIES = ("libmayaqua.so", "libcedar.so", "libsoftether.so")
HEADER = b"HamCore"
INTEGER = struct.Struct(">I")
ENTRY = struct.Struct(">III")


def read_hamcore(data):
    if not data.startswith(HEADER):
        raise ValueError("Invalid hamcore archive")
    count = INTEGER.unpack_from(data, len(HEADER))[0]
    cursor = len(HEADER) + INTEGER.size
    for _ in range(count):
        length = INTEGER.unpack_from(data, cursor)[0] - 1
        cursor += INTEGER.size
        name = data[cursor:cursor + length]
        cursor += length
        original_size, size, offset = ENTRY.unpack_from(data, cursor)
        cursor += ENTRY.size
        yield name, original_size, data[offset:offset + size]


def compact_hamcore(source, target):
    entries = {name: (size, data) for name, size, data in read_hamcore(source.read_bytes())}
    languages = zlib.decompress(entries[b"languages.txt"][1])
    english = next(line for line in languages.splitlines() if line.startswith(b"1 en "))
    # Keep the client message table and certificates, plus the upstream notices.
    # The remaining archive entries serve the desktop, server, or other locales.
    names = (
        b"strtable_en.stb", b"root_certs.dat", b"chain_certs.txt", b"warning_en.txt",
        b"legal.txt", b"eula.txt", b"authors.txt", b"SOURCES_OF_BINARY_FILES.TXT",
    )
    missing = {b"strtable_en.stb", b"root_certs.dat"} - entries.keys()
    if missing:
        raise ValueError(f"Missing required hamcore entries: {missing!r}")
    compact = [(b"languages.txt", len(english) + 1, zlib.compress(english + b"\n", 9))]
    compact.extend((name, *entries[name]) for name in names if name in entries)
    offset = len(HEADER) + INTEGER.size + sum(
        INTEGER.size + len(name) + ENTRY.size for name, _, _ in compact
    )
    with target.open("wb") as output:
        output.write(HEADER)
        output.write(INTEGER.pack(len(compact)))
        for name, original_size, compressed in compact:
            output.write(INTEGER.pack(len(name) + 1))
            output.write(name)
            output.write(ENTRY.pack(original_size, len(compressed), offset))
            offset += len(compressed)
        for _, _, compressed in compact:
            output.write(compressed)


def main(source, target):
    target.mkdir(parents=True, exist_ok=True)
    compact_hamcore(source / "assets/hamcore.se2", target / "hamcore.se2")
    parts = []
    for filename in LIBRARIES:
        library = (source / "jniLibs/arm64-v8a" / filename).read_bytes()
        parts.extend((INTEGER.pack(len(library)), library))
    payload = b"".join(parts)
    (target / "softether-arm64.xz").write_bytes(compress_libraries(payload))


def compress_libraries(payload):
    filters = [{"id": lzma.FILTER_LZMA2, "preset": 9, "dict_size": 16 << 20}]
    if hasattr(lzma, "FILTER_ARM64"):
        return lzma.compress(payload, filters=[{"id": lzma.FILTER_ARM64}, *filters])
    xz = shutil.which("xz")
    if xz:
        # Older Python builds may omit this filter even when XZ Utils supports it.
        result = subprocess.run(
            [xz, "--arm64", "--lzma2=preset=9,dict=16MiB", "--stdout"],
            input=payload, capture_output=True,
        )
        if result.returncode == 0:
            return result.stdout
    return lzma.compress(payload, filters=filters)


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
