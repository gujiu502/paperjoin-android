from __future__ import annotations

import argparse
import hashlib
import io
import os
import re
import shutil
import zipfile
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from urllib.request import Request, urlopen


VERSION = "26.2.6.3"
PACKAGES = {
    "arm64-v8a": (131, 87_682_841, "751ac3836890b79a56801bf6d9a2788cda3761ab5131a4f0b6abfbad822bb475"),
    "armeabi-v7a": (130, 79_777_589, "1b8ede653604d7a2df9a090cd333942d115132f4ed19bbb84b3ee1d17b5dcf37"),
    "x86_64": (129, 94_772_975, "cfaf9eea5fd695c449e92eb10cc0b1617ec51d068345068cea9b7e1c67968df5"),
    "x86": (128, 90_660_549, "44d41200a07782da26e72a112cf0f4461a42d93c679c3e1a71b0e8bb4006fba6"),
}
MAX_APK_BYTES = 100 * 1024 * 1024
MAX_ASSETS_BYTES = 48 * 1024 * 1024
MAX_ZIP_MEMBERS = 2_000


def digest(path: Path) -> str:
    value = hashlib.sha256()
    with path.open("rb") as source:
        while block := source.read(1024 * 1024):
            value.update(block)
    return value.hexdigest()


def safe_member(info: zipfile.ZipInfo) -> Path:
    name = info.filename
    path = Path(name)
    if not name or "\\" in name or path.is_absolute() or any(part in ("", ".", "..") for part in path.parts):
        raise RuntimeError(f"Unsafe path in LibreOffice APK: {name!r}")
    if (info.external_attr >> 16) & 0o170000 == 0o120000:
        raise RuntimeError(f"Symbolic link in LibreOffice APK: {name}")
    return path


def shared_asset_digest(archive: zipfile.ZipFile, name: str) -> str:
    data = archive.read(name)
    if name == "assets/share/registry/main.xcd":
        root = ET.fromstring(data)
        for node in list(root):
            prefix = "{http://openoffice.org/2001/registry}"
            if (node.tag.endswith("component-data") and node.attrib.get(prefix + "name") == "Common"
                    and node.attrib.get(prefix + "package") == "org.openoffice.Office" and len(node) == 0):
                root.remove(node)
        data = ET.tostring(root, encoding="utf-8")
    elif name == "assets/share/config/images_colibre.zip":
        with zipfile.ZipFile(io.BytesIO(data)) as icons:
            data = b"\n".join(
                entry.encode("utf-8") + b"\0" + hashlib.sha256(icons.read(entry)).digest()
                for entry in sorted(icons.namelist())
            )
    return hashlib.sha256(data).hexdigest()


def download(abi: str, build: Path) -> tuple[str, Path]:
    number, size, expected_hash = PACKAGES[abi]
    package = build / f"libreoffice_{abi}.apk"
    if package.is_file() and package.stat().st_size == size:
        if expected_hash and digest(package) != expected_hash:
            package.unlink()
        else:
            return abi, package

    url = f"https://f-droid.org/repo/org.documentfoundation.libreoffice_{number}.apk"
    part_count = 8
    part_size = (size + part_count - 1) // part_count

    def fetch(index: int) -> Path:
        start = index * part_size
        end = min(size - 1, start + part_size - 1)
        part = build / f"lo-{number}-{index:02d}.part"
        if part.is_file() and part.stat().st_size == end - start + 1:
            return part
        request = Request(url, headers={"Range": f"bytes={start}-{end}", "User-Agent": "PaperJoin-offline-office-build"})
        with urlopen(request, timeout=180) as response:
            if response.status != 206 or response.headers.get("Content-Range") != f"bytes {start}-{end}/{size}":
                raise RuntimeError(f"Unexpected LibreOffice download range for {abi}: {response.status}")
            if not response.url.startswith("https://f-droid.org/repo/"):
                raise RuntimeError(f"Unexpected LibreOffice download host for {abi}")
            if Path(response.url).name != f"org.documentfoundation.libreoffice_{number}.apk":
                raise RuntimeError(f"Unexpected LibreOffice download URL for {abi}")
            remaining = end - start + 1
            with part.open("wb") as destination:
                while remaining:
                    block = response.read(min(1024 * 1024, remaining))
                    if not block:
                        raise RuntimeError(f"Incomplete LibreOffice download for {abi} (part {index})")
                    destination.write(block)
                    remaining -= len(block)
        return part

    with ThreadPoolExecutor(max_workers=part_count) as workers:
        futures = [workers.submit(fetch, index) for index in range(part_count)]
        for future in as_completed(futures):
            future.result()

    temporary = package.with_suffix(".apk.part")
    with temporary.open("wb") as output:
        for index in range(part_count):
            with (build / f"lo-{number}-{index:02d}.part").open("rb") as source:
                shutil.copyfileobj(source, output, 1024 * 1024)
    if temporary.stat().st_size != size:
        raise RuntimeError(f"LibreOffice package size is incorrect for {abi}")
    file_hash = digest(temporary)
    if expected_hash and file_hash != expected_hash:
        raise RuntimeError(f"LibreOffice package checksum is incorrect for {abi}")
    with zipfile.ZipFile(temporary) as archive:
        if len(archive.infolist()) > MAX_ZIP_MEMBERS or archive.testzip():
            raise RuntimeError(f"LibreOffice package is corrupt for {abi}")
        native_name = f"lib/{abi}/liblo-native-code.so"
        if native_name not in archive.namelist():
            raise RuntimeError(f"LibreOffice native engine is missing for {abi}")
    os.replace(temporary, package)
    print(f"Prepared LibreOffice {VERSION} ({abi}), SHA-256 {file_hash}", flush=True)
    return abi, package


def populate(source: Path, abis: list[str], generated: Path) -> None:
    archives: list[tuple[str, zipfile.ZipFile]] = []
    try:
        for abi in sorted(abis):
            number, _, _ = PACKAGES[abi]
            package = source / f"libreoffice_{abi}.apk"
            archive = zipfile.ZipFile(package)
            archives.append((abi, archive))
            if len(archive.infolist()) > MAX_ZIP_MEMBERS or archive.testzip():
                raise RuntimeError(f"LibreOffice package is corrupt for {abi}")

        baseline_abi, baseline = archives[0]
        shared: dict[str, str] = {}
        total = 0
        for info in baseline.infolist():
            name = safe_member(info)
            if info.is_dir() or len(name.parts) < 2 or name.parts[0] != "assets" or name.parts[1] == "dexopt":
                continue
            shared[name.as_posix()] = shared_asset_digest(baseline, name.as_posix())
            total += info.file_size
            if total > MAX_ASSETS_BYTES:
                raise RuntimeError("LibreOffice app assets exceed the expected size")
        required = {"assets/unpack/program/sofficerc", "assets/share/registry/main.xcd", "assets/unpack/program/offapi.rdb"}
        if not required.issubset(shared):
            raise RuntimeError("LibreOffice runtime resources are incomplete")

        for abi, archive in archives[1:]:
            actual: dict[str, str] = {}
            for info in archive.infolist():
                name = safe_member(info)
                if info.is_dir() or len(name.parts) < 2 or name.parts[0] != "assets" or name.parts[1] == "dexopt":
                    continue
                actual[name.as_posix()] = shared_asset_digest(archive, name.as_posix())
            if actual != shared:
                raise RuntimeError(f"Shared LibreOffice resources differ between {baseline_abi} and {abi}")

        assets = generated / "assets"
        for name in shared:
            info = baseline.getinfo(name)
            output = assets.joinpath(*safe_member(info).parts[1:])
            output.parent.mkdir(parents=True, exist_ok=True)
            with baseline.open(info) as input_file, output.open("wb") as output_file:
                shutil.copyfileobj(input_file, output_file, 1024 * 1024)
            if output.stat().st_size != info.file_size:
                raise RuntimeError(f"Could not prepare LibreOffice resource: {name}")

        for abi, archive in archives:
            prefix = f"lib/{abi}/"
            found = set()
            for info in archive.infolist():
                name = safe_member(info)
                if info.is_dir() or not name.as_posix().startswith(prefix):
                    continue
                filename = name.parts[-1]
                if not re.fullmatch(r"lib[a-zA-Z0-9_+.-]+\.so", filename):
                    raise RuntimeError(f"Unexpected LibreOffice native file: {name}")
                target = generated / "jniLibs" / abi / filename
                target.parent.mkdir(parents=True, exist_ok=True)
                with archive.open(info) as input_file, target.open("wb") as output_file:
                    shutil.copyfileobj(input_file, output_file, 1024 * 1024)
                found.add(filename)
            if "liblo-native-code.so" not in found or len(found) < 10:
                raise RuntimeError(f"LibreOffice native runtime is incomplete for {abi}")
        (generated / "OFFICE_VERSION").write_text(f"LibreOffice {VERSION}\n", encoding="ascii")
        print(f"Prepared shared LibreOffice resources ({total:,} bytes) and {len(archives)} ABIs.", flush=True)
    finally:
        for _, archive in archives:
            archive.close()


def main() -> int:
    parser = argparse.ArgumentParser(description="Prepare the pinned, official F-Droid LibreOfficeKit Android binaries.")
    parser.add_argument("--build-dir", required=True, type=Path)
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--abis", default=",".join(PACKAGES), help="Comma-separated Android ABIs; defaults to all four.")
    args = parser.parse_args()
    build = args.build_dir.resolve()
    generated = args.output_dir.resolve()
    if build.parent != generated.parent or build.parent.name != "build":
        raise SystemExit("Build cache and generated bundle must be sibling directories inside the app build directory.")
    build.mkdir(parents=True, exist_ok=True)
    generated.mkdir(parents=True, exist_ok=True)
    abis = list(dict.fromkeys(args.abis.split(",")))
    if not abis or any(abi not in PACKAGES for abi in abis):
        raise SystemExit(f"Supported ABIs: {', '.join(PACKAGES)}")
    with ThreadPoolExecutor(max_workers=len(abis)) as workers:
        results = list(workers.map(lambda abi: download(abi, build), abis))
    populate(build, [abi for abi, _ in results], generated)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, RuntimeError, zipfile.BadZipFile) as error:
        raise SystemExit(str(error)) from error
