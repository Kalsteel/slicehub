#!/usr/bin/env python3
"""Copies the compiled OrcaSlicer engine (.so files) out of an official OrcaSlicer-Mobile release APK.

Usage: python3 extract_native.py <release.apk> <path-to-OrcaSlicer-Mobile>
Libraries already in the source tree (libc++_shared, gmp, mpfr) are skipped to avoid duplicates.
"""
import sys
from pathlib import Path
from zipfile import ZipFile

apk = Path(sys.argv[1])
repo = Path(sys.argv[2]).resolve()
abi = "arm64-v8a"
out = repo / "app" / "src" / "prebuiltNative" / "jniLibs" / abi
existing_dirs = [repo / "app" / "src" / "main" / "jniLibs" / abi,
                 repo / "app" / "src" / "main" / "occt" / "jniLibs" / abi]
out.mkdir(parents=True, exist_ok=True)

copied = []
with ZipFile(apk) as z:
    for name in z.namelist():
        parts = name.split("/")
        if len(parts) != 3 or parts[0] != "lib" or parts[1] != abi or not parts[2].endswith(".so"):
            continue
        if any((d / parts[2]).exists() for d in existing_dirs):
            continue
        (out / parts[2]).write_bytes(z.read(name))
        copied.append(parts[2])

print(f"Copied {len(copied)} native libraries: {', '.join(sorted(copied))}")
if "libslic3r.so" not in copied:
    sys.exit("libslic3r.so (the slicing engine) was not found in the release APK")
