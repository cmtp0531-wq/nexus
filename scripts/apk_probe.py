#!/usr/bin/env python3
"""APK 하나를 열어 ABI(네이티브 라이브러리) 폴더를 점검한다.

출력은 GitHub Actions 의 GITHUB_OUTPUT 에 그대로 append 할 수 있는 key=value 줄.
  exists=true|false
  apk_bytes=<int>
  abis=<comma separated, e.g. arm64-v8a,armeabi-v7a>
  lib_count=<int>
  has_x86_64=true|false   ← x86_64 에뮬레이터에 설치 가능한가 (lib/ 자체가 없으면 true)
"""
import os
import sys
import zipfile

path = sys.argv[1] if len(sys.argv) > 1 else ""


def out(**kv):
    for k, v in kv.items():
        print(f"{k}={v}")


if not path or not os.path.isfile(path):
    out(exists="false", apk_bytes=0, abis="", lib_count=0, has_x86_64="false")
    sys.exit(0)

try:
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
except Exception as exc:  # noqa: BLE001
    out(exists="false", apk_bytes=os.path.getsize(path), abis="", lib_count=0, has_x86_64="false")
    print(f"error={type(exc).__name__}")
    sys.exit(0)

abi_dirs = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and n.count("/") >= 2})
solibs = [n for n in names if n.startswith("lib/") and n.endswith(".so")]
has_any_lib = len(solibs) > 0
has_x86_64 = ("x86_64" in abi_dirs) or (not has_any_lib)

out(
    exists="true",
    apk_bytes=os.path.getsize(path),
    abis=",".join(abi_dirs),
    lib_count=len(solibs),
    has_x86_64="true" if has_x86_64 else "false",
)
