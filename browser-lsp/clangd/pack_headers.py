#!/usr/bin/env python3
"""Packs the C/C++ headers clangd sees into one archive.

usage: pack_headers.py <download dir> <clang resource headers dir> <output> <licenses>

<licenses> receives the licenses of the packages, which have to accompany the headers.

libstdc++ and glibc headers come from Ubuntu 22.04 packages: GCC 12 is what the
hosted clangd sees, and close to the GCC 11 of the judge. The archive layout is
documented next to its reader, ArchiveFS in server/main.cpp.
"""

import hashlib
import io
import posixpath
import re
import struct
import subprocess
import sys
import tarfile
import urllib.request
from pathlib import Path

SNAPSHOT = "https://snapshot.ubuntu.com/ubuntu/20261215T000000Z/pool/"
PACKAGES = {
    "universe/g/gcc-12/libstdc++-12-dev_12.3.0-1ubuntu1~22.04.5_amd64.deb":
        "78d0de2a1d16c85bd6943e0768881b4569787516fb5b5867c9b60867c43802ea",
    "main/g/glibc/libc6-dev_2.35-0ubuntu3.19_amd64.deb":
        "fb10d8aeac0309f49329d38da06abdbe0068dd191153281cf6dfccdb61d2ffa2",
    "main/libx/libxcrypt/libcrypt-dev_4.4.27-1_amd64.deb":
        "a79be2f6e45823dcc09e04d5e98c88ec88d07d5b8895d05b875a8ade8b345efa",
    "main/l/linux/linux-libc-dev_5.15.0-25.25_amd64.deb":
        "1b2a93020593c9e94a25f750ce442da5a6e8ff48a20f52cec92dfc3fa35336d8",
    # These only have licenses.
    "main/g/gcc-12/gcc-12-base_12.3.0-1ubuntu1~22.04.5_amd64.deb":
        "9635868a03bc5bf8bd575f0b4563ea2e1203a2e325c30cfe8abe6eef1c9dcd7a",
    "main/libx/libxcrypt/libcrypt1_4.4.27-1_amd64.deb":
        "3fa566e9f861a08736cbc5a97562d9d6e4f0c00450fbeafcb6d7583423b04a98",
    "main/b/base-files/base-files_12ubuntu4_amd64.deb":
        "e692a0bf2e709b8a46c582a37aed657a03549539e015944987201fc0eeed14e0",
}

# The licenses of those packages, and the full texts that they refer to.
LICENSES = [
    "/usr/share/doc/gcc-12-base/copyright",
    "/usr/share/doc/libc6-dev/copyright",
    "/usr/share/doc/libcrypt1/copyright",
    "/usr/share/doc/linux-libc-dev/copyright",
    "/usr/share/common-licenses/GPL-2",
    "/usr/share/common-licenses/GPL-3",
    "/usr/share/common-licenses/LGPL-2.1",
]

# Everything here is packed, along with whatever it includes.
ROOTS = re.compile(
    r"/usr/include/(c\+\+/|x86_64-linux-gnu/(c\+\+|sys)/|[^/]+$|bits/types/)")
SEARCH_PATH = ["/usr/include/c++/12", "/usr/include/x86_64-linux-gnu/c++/12",
               "/usr/include/x86_64-linux-gnu", "/usr/include"]
INCLUDE = re.compile(rb"^[ \t]*#[ \t]*include(?:_next)?[ \t]*[<\"]([^>\"]+)", re.M)

# Resource headers for other CPUs and offloading languages.
RESOURCE_SKIP = re.compile(
    r"^vecintrin|cuda|hip|hlsl|opencl|altivec|arm|neon|sve|riscv|sifive|andes|"
    r"hexagon|hvx|lasx|lsx|larch|msa|ppc|htm|s390|velintrin|wasm|"
    r"nvptx|amdgpu|amdhsa|amo\.h|spirv|gpu|zos|yvals|module\.modulemap|\.txt$")

# The driver finds the GCC installation by looking for this object.
CRTBEGIN = "/usr/lib/gcc/x86_64-linux-gnu/12/crtbegin.o"


def fetch(path: str, sha256: str, cache: Path) -> bytes:
    file = cache / posixpath.basename(path)
    if not file.exists():
        with urllib.request.urlopen(SNAPSHOT + path) as response:
            file.write_bytes(response.read())
    if hashlib.sha256(file.read_bytes()).hexdigest() != sha256:
        sys.exit(f"checksum mismatch: {file}")
    return subprocess.run(["dpkg-deb", "--fsys-tarfile", file], check=True,
                          stdout=subprocess.PIPE).stdout


def package_files(cache: Path) -> dict[str, bytes]:
    files = {}
    for path, sha256 in PACKAGES.items():
        with tarfile.open(fileobj=io.BytesIO(fetch(path, sha256, cache))) as tar:
            for member in tar:
                name = member.name.removeprefix(".")
                if member.isfile() and (name.startswith("/usr/include/") or name in LICENSES):
                    files[name] = tar.extractfile(member).read()
    return files


def reachable(files: dict[str, bytes]) -> set[str]:
    seen = set()
    todo = [name for name in files if ROOTS.match(name)]
    while todo:
        name = todo.pop()
        if name in seen:
            continue
        seen.add(name)
        for include in INCLUDE.findall(files[name]):
            for directory in [posixpath.dirname(name), *SEARCH_PATH]:
                target = posixpath.normpath(f"{directory}/{include.decode()}")
                if target in files:
                    todo.append(target)
    return seen


def main() -> None:
    cache, resource_dir, output, licenses = map(Path, sys.argv[1:])
    files = package_files(cache)
    licenses.write_bytes(b"".join(
        f"--- {name}\n\n".encode() + files[name] + b"\n" for name in LICENSES))
    files = {name: files[name] for name in reachable(files)}
    for header in resource_dir.iterdir():
        if header.is_file() and not RESOURCE_SKIP.search(header.name):
            files[f"/usr/lib/clang/include/{header.name}"] = header.read_bytes()
    files[CRTBEGIN] = b""

    with output.open("wb") as out:
        for name, data in sorted(files.items()):
            path = name.encode()
            out.write(struct.pack("<II", len(path), len(data)) + path + data + b"\0")


main()
