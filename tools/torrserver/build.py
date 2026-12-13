"""Rebuild the TorrServer native engine without bundled site-specific defaults."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import io
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile

REF = "0b03be8e9cbd6330a5f75397d8856efc1bd35376"
SOURCE_URL = f"https://gitlab.com/api/v4/projects/83484393/repository/archive.zip?sha={REF}"
AAR_URL = "https://repo.maven.apache.org/maven2/io/github/secozzi/torrserver/0.1.1/torrserver-0.1.1.aar"
AAR_SHA256 = "b59452445baf3a130444bf74ebd3bf4dc8279bfd772309493b29fe5eda5ca713"
ABIS = {
    "arm64-v8a": ("arm64", "aarch64-linux-android26", ""),
    "armeabi-v7a": ("arm", "armv7a-linux-androideabi26", "7"),
    "x86_64": ("amd64", "x86_64-linux-android26", ""),
}
# Match the OpenTor domain, not the generic Go symbols OpenTorrent and OpenTorrentFile.
SITES = re.compile(rb"rutor|rutracker|t-ru[.]org|opentor[.]org", re.I)
HERE = Path(__file__).resolve().parent
OUTPUT = HERE.parents[1] / "build/torrserver/torrserver.aar"


def download(url, limit):
    with urllib.request.urlopen(url, timeout=60) as response:
        data = response.read(limit + 1)
    if len(data) > limit:
        raise ValueError(f"Unexpected download size: {url}")
    return data


def unpack_source(data, work):
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        paths = [PurePosixPath(name) for name in archive.namelist()]
        roots = {path.parts[0] for path in paths}
        if len(roots) != 1 or REF not in next(iter(roots)):
            raise ValueError("Unexpected source archive root")
        if any(p.is_absolute() or ".." in p.parts or "\\" in str(p) or ":" in str(p) for p in paths):
            raise ValueError("Unsafe source archive entry")
        archive.extractall(work)
    return work / next(iter(roots))


def build(args):
    ndk_bin = args.ndk_toolchain.resolve() / "bin"
    clang = ndk_bin / ("clang.exe" if os.name == "nt" else "clang")
    go = shutil.which(args.go)
    if not clang.is_file() or not go:
        raise SystemExit("Go and the Android NDK LLVM toolchain are required")
    args.output = args.output.resolve()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    upstream_aar = args.upstream_aar.read_bytes() if args.upstream_aar else download(AAR_URL, 64 * 1024 * 1024)
    if hashlib.sha256(upstream_aar).hexdigest() != AAR_SHA256:
        raise ValueError("Unexpected upstream AAR checksum")
    source_archive = download(SOURCE_URL, 16 * 1024 * 1024)
    work_root = args.work_dir.resolve() if args.work_dir else args.output.parent
    work_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="native-", dir=work_root) as directory:
        work = Path(directory)
        source = unpack_source(source_archive, work)
        patch = (HERE / "no-bundled-sources.patch").read_bytes().replace(b"\r\n", b"\n").rstrip(b"\n") + b"\n"
        subprocess.run(["git", "apply", "--recount", "-"], cwd=source, input=patch, check=True)

        def compile_abi(item):
            abi, (goarch, target, goarm) = item
            env = dict(os.environ, GOOS="android", GOARCH=goarch, CGO_ENABLED="1",
                       GOTOOLCHAIN="local", CC=f'"{clang.as_posix()}" --target={target}')
            if goarm:
                env["GOARM"] = goarm
            else:
                env.pop("GOARM", None)
            target_file = work / abi / "libtorrserver.so"
            target_file.parent.mkdir()
            subprocess.run(
                [go, "build", "-mod=readonly", "-buildmode=c-shared", "-trimpath",
                 "-tags=nosqlite,nomsgpack", "-ldflags=-s -w -checklinkname=0",
                 "-o", str(target_file), "./bridge"],
                cwd=source / "server", env=env, check=True,
            )
            data = target_file.read_bytes()
            if not data.startswith(b"\x7fELF"):
                raise ValueError(f"Not an ELF binary: {abi}")
            markers = sorted({match.group().lower() for match in SITES.finditer(data)})
            if markers:
                raise ValueError(f"Bundled site markers in {abi}: {markers}")
            print(f"Built and checked {abi}", flush=True)
            return f"jni/{abi}/libtorrserver.so", target_file

        with ThreadPoolExecutor(max_workers=args.jobs) as pool:
            replacements = dict(pool.map(compile_abi, ABIS.items()))

        temporary = args.output.with_suffix(".tmp")
        try:
            with zipfile.ZipFile(io.BytesIO(upstream_aar)) as original, zipfile.ZipFile(
                temporary, "w", compression=zipfile.ZIP_DEFLATED
            ) as result:
                if not set(replacements).issubset(original.namelist()):
                    raise ValueError("Missing native libraries in upstream AAR")
                for entry in original.infolist():
                    name = entry.filename
                    if name.startswith("jni/") and not entry.is_dir() and name.split("/")[1] not in ABIS:
                        continue
                    data = replacements[name].read_bytes() if name in replacements else original.read(entry)
                    if SITES.search(data):
                        raise ValueError(f"Bundled site marker in {name}")
                    result.writestr(entry, data)
            temporary.replace(args.output)
        finally:
            temporary.unlink(missing_ok=True)
    print(args.output, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--go", default="go")
    parser.add_argument("--ndk-toolchain", type=Path, required=True)
    parser.add_argument("--upstream-aar", type=Path, help="Reuse a local copy of the pinned upstream AAR")
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--work-dir", type=Path, help="Directory for temporary native build files")
    parser.add_argument("--jobs", type=int, default=1)
    build(parser.parse_args())