"""Project-local tool preparation and real platform/integration verification."""
import argparse
import base64
import hashlib
import json
import os
import re
import platform
import signal
from pathlib import Path
import shutil
import subprocess
import secrets
import socket
import sys
import time
import uuid
import xml.etree.ElementTree as ET
import plistlib
import threading
import sqlite3
import urllib.request
import urllib.error
import urllib.parse
import zipfile
import stat

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / "tools" / ".runtime"
ANDROID_QA_SDK = ROOT / "verification" / "android-sdk"


def fetch(url):
    with urllib.request.urlopen(url, timeout=90) as response:
        return response.read()


def installed_android_images(sdk, abi):
    images = []
    for image in sdk.glob("system-images/android-*/*/" + abi + "/system.img"):
        match = re.fullmatch(r"android-(\d+)", image.parents[2].name)
        if match and int(match.group(1)) >= 26:
            images.append((int(match.group(1)), image.parent))
    return images


def support_environment_inventory():
    """Observe exact minimum environments; availability never means a test passed."""
    output = ROOT / "verification/support-environments" / uuid.uuid4().hex
    output.mkdir(parents=True, mode=0o700)
    abi = "arm64-v8a" if platform.machine().lower() in ("arm64", "aarch64") else "x86_64"
    installed = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
                     or Path.home() / "Library/Android/sdk")
    report = {"host_architecture": platform.machine(), "host_android_abi": abi,
              "claim": "Read-only environment inventory; no product acceptance", "android": [],
              "ios": {"status": "UNKNOWN"}, "mobile_chrome": {"status": "NOT_RUN", "reason": "Requires an owned Android browser session"}}
    for sdk in dict.fromkeys((ANDROID_QA_SDK, installed)):
        report["android"].extend({"api": api, "abi": abi, "sdk": str(sdk), "image": str(image)}
                                 for api, image in installed_android_images(sdk, abi))
    report["android_api26_available"] = any(item["api"] == 26 for item in report["android"])
    report["android_api26_catalogs"] = {}
    for repository, tag in (("google_apis", "google_apis"), ("android", "default")):
        catalog = "https://dl.google.com/android/repository/sys-img/" + repository + "/sys-img2-3.xml"
        try:
            payload = fetch(catalog)
            (output / (repository + "-catalog.xml")).write_bytes(payload)
            packages = [item.attrib.get("path", "") for item in ET.fromstring(payload).iter()
                        if item.tag.rsplit("}", 1)[-1] == "remotePackage"]
            if not packages:
                raise ValueError("Official image catalog contained no packages")
            report["android_api26_catalogs"][repository] = {"status": "OBSERVED", "source": catalog,
                "sha256": hashlib.sha256(payload).hexdigest(),
                "packages": [value for value in packages if value.startswith("system-images;android-26;")],
                "host_package_available": "system-images;android-26;" + tag + ";" + abi in packages}
        except (OSError, ValueError, ET.ParseError) as error:
            report["android_api26_catalogs"][repository] = {"status": "UNKNOWN", "source": catalog, "reason": str(error)}
    # A Play-capable image is a preparation option, never latest-Chrome proof.
    play_catalog = "https://dl.google.com/android/repository/sys-img/google_apis_playstore/sys-img2-3.xml"
    try:
        payload = fetch(play_catalog)
        (output / "google-play-catalog.xml").write_bytes(payload)
        packages = [item.attrib.get("path", "") for item in ET.fromstring(payload).iter()
                    if item.tag.rsplit("}", 1)[-1] == "remotePackage"]
        if not packages:
            raise ValueError("Official Play image catalog contained no packages")
        candidates = []
        for package in packages:
            parts = package.split(";")
            if len(parts) == 4 and parts[0] == "system-images" and parts[2:] == ["google_apis_playstore", abi]:
                match = re.fullmatch(r"android-(\d+)", parts[1])
                if match and int(match.group(1)) >= 26:
                    candidates.append({"api": int(match.group(1)), "package": package})
        report["android_play_catalog"] = {
            "status": "OBSERVED", "source": play_catalog,
            "sha256": hashlib.sha256(payload).hexdigest(),
            "host_abi": abi, "candidates": sorted(candidates, key=lambda item: item["api"]),
            "claim": "Catalog availability only; no image installation, account login or browser validation"}
    except (OSError, ValueError, ET.ParseError) as error:
        report["android_play_catalog"] = {"status": "UNKNOWN", "source": play_catalog, "reason": str(error)}
    if shutil.which("xcrun"):
        try:
            result = subprocess.run(["xcrun", "simctl", "list", "runtimes", "--json"],
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=30)
            (output / "ios-runtimes.log").write_text(result.stdout)
            if result.returncode:
                raise RuntimeError("simctl runtime inventory failed")
            runtimes = json.loads(result.stdout)["runtimes"]
            report["ios"] = {"status": "OBSERVED", "runtimes": [
                {key: item.get(key) for key in ("identifier", "version", "isAvailable", "availabilityError")}
                for item in runtimes if ".iOS-" in item.get("identifier", "")]}
            report["ios"]["ios16_available"] = any(item["isAvailable"] and str(item["version"]).split(".")[0] == "16"
                                                     for item in report["ios"]["runtimes"])
        except (OSError, ValueError, KeyError, RuntimeError, subprocess.TimeoutExpired) as error:
            report["ios"] = {"status": "UNKNOWN", "reason": str(error)}
    (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
    return {"report": str(output / "report.json"), "claim": report["claim"]}


def prepare_font():
    """Vendor the static Korean font and its license from one pinned upstream commit."""
    commit = "f8d157532fbfaeda587e826d4cd5b21a49186f7c"
    base = ROOT / "composeApp/src/commonMain/composeResources"
    specs = [("Sans/OTF/Korean/NotoSansCJKkr-Regular.otf", base / "font/noto_sans_kr.otf"),
             ("Sans/LICENSE", base / "files/noto_sans_kr_OFL.txt")]
    manifest = RUNTIME / "font.json"
    if manifest.is_file():
        recorded = json.loads(manifest.read_text())
        if recorded.get("commit") == commit and all(path.is_file() and
                hashlib.sha256(path.read_bytes()).hexdigest() == recorded.get("sha256", {}).get(str(path.relative_to(ROOT)))
                for _, path in specs):
            return recorded
    recorded = {"repository": "https://github.com/notofonts/noto-cjk", "commit": commit, "sha256": {}}
    for source, destination in specs:
        metadata = json.loads(fetch("https://api.github.com/repos/notofonts/noto-cjk/contents/" + source + "?ref=" + commit))
        payload = destination.read_bytes() if destination.is_file() else fetch(
            "https://raw.githubusercontent.com/notofonts/noto-cjk/" + commit + "/" + source)
        blob = b"blob " + str(len(payload)).encode() + b"\0" + payload
        if hashlib.sha1(blob).hexdigest() != metadata["sha"]:
            raise RuntimeError("Pinned font/license Git blob mismatch; existing file preserved")
        if destination.suffix == ".otf" and (payload[:4] != b"OTTO" or len(payload) > 20 * 1024 * 1024):
            raise RuntimeError("Invalid pinned Korean font")
        destination.parent.mkdir(parents=True, exist_ok=True)
        if not destination.exists():
            temporary = destination.with_suffix(destination.suffix + ".tmp")
            temporary.write_bytes(payload)
            temporary.replace(destination)
        recorded["sha256"][str(destination.relative_to(ROOT))] = hashlib.sha256(payload).hexdigest()
    RUNTIME.mkdir(parents=True, exist_ok=True)
    manifest.write_text(json.dumps(recorded, indent=2))
    return recorded


def desktop_bundle_digest(app):
    rows = []
    for path in app.rglob("*"):
        relative = path.relative_to(app).as_posix()
        if path.is_symlink():
            rows.append(["l", relative, os.readlink(path)])
        elif path.is_dir():
            rows.append(["d", relative, ""])
        elif path.is_file():
            measured = hashlib.sha256()
            with path.open("rb") as source:
                for data in iter(lambda: source.read(1024 * 1024), b""):
                    measured.update(data)
            rows.append(["f", relative, measured.hexdigest()])
        else:
            raise RuntimeError("Unsupported Chrome bundle member")
    rows.sort(key=lambda row: row[1].encode("utf-8"))
    return hashlib.sha256(json.dumps(rows, ensure_ascii=False, separators=(",", ":")).encode()).hexdigest()


def prepare_desktop_chrome():
    """Selected official CfT stable for this Mac; project-local test tooling only."""
    if platform.system() != "Darwin" or platform.machine().lower() not in {"arm64", "aarch64"}:
        return {"status": "NOT_APPLICABLE", "reason": "Selected mac-arm64 test artifact"}
    version = "158.0.8127.88"
    url = "https://storage.googleapis.com/chrome-for-testing-public/" + version + "/mac-arm64/chrome-mac-arm64.zip"
    if RUNTIME.is_symlink() or not RUNTIME.resolve().is_relative_to(ROOT):
        raise RuntimeError("Chrome preparation requires owned project runtime storage")
    cache = RUNTIME / "chrome-for-testing"
    cache.mkdir(parents=True, exist_ok=True)
    if cache.is_symlink() or not cache.resolve().is_relative_to(ROOT):
        raise RuntimeError("Chrome test cache must remain project-local")
    install = cache / version
    if install.is_symlink():
        raise RuntimeError("Chrome installation must not be a symlink")
    stage = cache / ("stage-" + uuid.uuid4().hex)
    manifest = RUNTIME / "chrome-for-testing.json"
    if manifest.is_symlink():
        raise RuntimeError("Chrome preparation manifest must not be a symlink")
    previous = json.loads(manifest.read_text()) if manifest.is_file() else None
    reused = install.exists()

    def bundle(directory):
        app = directory / "contents/chrome-mac-arm64/Google Chrome for Testing.app"
        executable = app / "Contents/MacOS/Google Chrome for Testing"
        if directory.is_symlink() or not executable.is_file() or not os.access(executable, os.X_OK):
            raise RuntimeError("Invalid project-local Chrome test executable")
        for path in directory.rglob("*"):
            if path.is_symlink() and not path.resolve(strict=True).is_relative_to(directory.resolve()):
                raise RuntimeError("Chrome test bundle link escapes installation")
        info = plistlib.loads((app / "Contents/Info.plist").read_bytes())
        if info.get("CFBundleShortVersionString") != version:
            raise RuntimeError("Chrome test bundle version differs from selected release")
        verified = subprocess.run(["/usr/bin/codesign", "--verify", "--deep", "--strict", str(app)],
                                  capture_output=True, text=True, timeout=120)
        described = subprocess.run(["/usr/bin/codesign", "--display", "--verbose=4", str(app)],
                                   capture_output=True, text=True, timeout=30)
        # codesign infers an enclosing .app even when given its executable path.
        # Verify identical Mach-O bytes outside that bundle; do not re-sign it or
        # claim the absent publisher/resource seal has been verified.
        probe = directory / ("executable-signature-probe-" + uuid.uuid4().hex)
        try:
            with executable.open("rb") as source, probe.open("xb") as target:
                shutil.copyfileobj(source, target)
            executable_verified = subprocess.run(["/usr/bin/codesign", "--verify", "--strict", str(probe)],
                                                 capture_output=True, text=True, timeout=120)
        finally:
            probe.unlink(missing_ok=True)
        evidence = ROOT / "verification/chrome-for-testing"
        evidence.mkdir(parents=True, exist_ok=True)
        signature_report = evidence / (uuid.uuid4().hex + ".json")
        signature_report.write_text(json.dumps({"selected_version": version, "source": url,
            "app": str(app), "verify_returncode": verified.returncode,
            "verify_stdout": verified.stdout, "verify_stderr": verified.stderr,
            "display_returncode": described.returncode, "display_stdout": described.stdout,
            "display_stderr": described.stderr, "executable_verify_returncode": executable_verified.returncode,
            "executable_verify_stdout": executable_verified.stdout, "executable_verify_stderr": executable_verified.stderr,
            "executable_verify_scope": "Identical standalone main Mach-O bytes; not the unsealed app resources",
            "publisher_verified": False}, indent=2))
        # The selected official CfT artifact has an ad-hoc linker signature and
        # no bundle resource seal. This is not a Google publisher attestation.
        observed_unsealed_cft = ("Signature=adhoc" in described.stderr and
            "(adhoc,linker-signed)" in described.stderr and "Sealed Resources=none" in described.stderr and
            "code has no resources but signature indicates they must be present" in verified.stderr)
        if executable_verified.returncode or (verified.returncode and not observed_unsealed_cft):
            raise RuntimeError("Chrome test bundle signature verification failed: " + verified.stderr.strip() + "; evidence=" + str(signature_report))
        return app, executable, "ADHOC_EXECUTABLE_ONLY" if observed_unsealed_cft else "BUNDLE_INTEGRITY_ONLY"

    try:
        if not install.exists():
            stage.mkdir()
            archive = stage / "chrome.zip"
            with urllib.request.urlopen(url, timeout=90) as response, archive.open("xb") as target:
                if response.geturl() != url:
                    raise RuntimeError("Unexpected Chrome test download redirect")
                size = 0
                while data := response.read(1024 * 1024):
                    size += len(data)
                    if size > 512 * 1024 * 1024:
                        raise RuntimeError("Chrome test archive exceeds preparation limit")
                    target.write(data)
            extracted = stage / "contents"
            extracted.mkdir()

            def parents(path):
                current = extracted
                for part in path.relative_to(extracted).parts:
                    current /= part
                    if not current.exists():
                        current.mkdir()
                    if current.is_symlink() or not stat.S_ISDIR(current.lstat().st_mode):
                        raise RuntimeError("Archive parent must be an owned real directory")

            # Write regular files before creating any links: never extract through a link.
            with zipfile.ZipFile(archive) as zipped:
                entries, seen, expanded = [], set(), 0
                for item in zipped.infolist():
                    name = item.filename.rstrip("/")
                    parts = name.split("/")
                    if not name or "\\" in name or "\0" in name or any(p in {"", ".", ".."} for p in parts) or parts[0] != "chrome-mac-arm64" or name in seen:
                        raise RuntimeError("Invalid or duplicate Chrome archive path")
                    seen.add(name)
                    mode = item.external_attr >> 16
                    kind = stat.S_IFMT(mode)
                    if kind not in {0, stat.S_IFREG, stat.S_IFDIR, stat.S_IFLNK} or item.flag_bits & 1:
                        raise RuntimeError("Unsupported Chrome archive member")
                    expanded += item.file_size
                    if expanded > 2 * 1024 ** 3 or len(seen) > 30000:
                        raise RuntimeError("Chrome archive expansion exceeds preparation limit")
                    entries.append((item, extracted.joinpath(*parts), mode))
                for item, path, mode in entries:
                    if item.is_dir():
                        parents(path)
                    elif not stat.S_ISLNK(mode):
                        parents(path.parent)
                        with zipped.open(item) as source, path.open("xb") as target:
                            shutil.copyfileobj(source, target)
                        path.chmod(stat.S_IMODE(mode) & 0o777 or 0o644)
                for item, path, mode in entries:
                    if stat.S_ISLNK(mode):
                        parents(path.parent)
                        if item.file_size > 4096:
                            raise RuntimeError("Invalid Chrome archive link")
                        target = zipped.read(item).decode("utf-8")
                        if not target or target.startswith("/") or "\0" in target or "\\" in target:
                            raise RuntimeError("Invalid Chrome archive link target")
                        path.symlink_to(target)
                for _, path, _ in entries:
                    if path.is_symlink() and not path.resolve(strict=True).is_relative_to(extracted.resolve()):
                        raise RuntimeError("Chrome archive link escapes extracted tree")
            bundle(stage)
            stage.rename(install)
        app, executable, signature_scope = bundle(install)
        bundle_sha = desktop_bundle_digest(app)
        if reused and (not previous or previous.get("version") != version or previous.get("bundle_sha256") != bundle_sha):
            raise RuntimeError("Chrome cached bundle differs from its preparation manifest")
        def digest(path):
            measured = hashlib.sha256()
            with path.open("rb") as source:
                for data in iter(lambda: source.read(1024 * 1024), b""):
                    measured.update(data)
            return measured.hexdigest()
        recorded = {"schema_version": 1, "version": version, "platform": "mac-arm64", "channel": "Stable",
                    "as_of": "2026-11-29T22:11:36.422Z", "source": url,
                    "catalog": "https://googlechromelabs.github.io/chrome-for-testing/last-known-good-versions-with-downloads.json",
                    "app": str(app.relative_to(ROOT)), "executable": str(executable.relative_to(ROOT)),
                    "archive_sha256": digest(install / "chrome.zip"), "executable_sha256": digest(executable),
                    "bundle_sha256": bundle_sha, "signature_verification": signature_scope, "publisher_verified": False,
                    "checksum_authority": "Locally observed; official HTTPS source, no published archive hash in catalog",
                    "claim": "TOOL_PREPARATION_ONLY; dated selected stable, not perpetual latest-browser certification"}
        temporary = manifest.with_name(manifest.name + "." + uuid.uuid4().hex + ".tmp")
        temporary.write_text(json.dumps(recorded, indent=2))
        temporary.replace(manifest)
        return recorded
    finally:
        if stage.is_dir() and not stage.is_symlink():
            shutil.rmtree(stage)


def bootstrap():
    RUNTIME.mkdir(parents=True, exist_ok=True)
    wrapper = ROOT / "gradle" / "wrapper"
    jar = fetch("https://raw.githubusercontent.com/gradle/gradle/v8.14.0/gradle/wrapper/gradle-wrapper.jar")
    expected = fetch("https://services.gradle.org/distributions/gradle-8.14-wrapper.jar.sha256").decode().strip().split()[0]
    if hashlib.sha256(jar).hexdigest() != expected:
        raise RuntimeError("Gradle wrapper checksum mismatch")
    distribution_sha = fetch("https://services.gradle.org/distributions/gradle-8.14-bin.zip.sha256").decode().strip().split()[0]
    if len(distribution_sha) != 64 or any(char not in "0123456789abcdef" for char in distribution_sha):
        raise RuntimeError("Invalid Gradle distribution checksum")
    properties = wrapper / "gradle-wrapper.properties"
    lines = [line for line in properties.read_text().splitlines() if not line.startswith("distributionSha256Sum=")]
    temporary_properties = wrapper / "gradle-wrapper.properties.tmp"
    temporary_properties.write_text("\n".join(lines + ["distributionSha256Sum=" + distribution_sha]) + "\n")
    temporary_properties.replace(properties)
    temporary_jar = wrapper / "gradle-wrapper.jar.tmp"
    temporary_jar.write_bytes(jar)
    temporary_jar.replace(wrapper / "gradle-wrapper.jar")
    font = prepare_font()
    emoji = prepare_emoji_font()
    desktop_chrome = prepare_desktop_chrome()
    android_image = prepare_android_image()
    support_environments = support_environment_inventory()
    inventory = json.loads(Path(support_environments["report"]).read_text())
    android_play_image = None
    android_play_browser = None
    play_package = "system-images;android-36;google_apis_playstore;" + inventory["host_android_abi"]
    if any(item["package"] == play_package for item in inventory.get("android_play_catalog", {}).get("candidates", [])):
        android_play_image = prepare_android_image(api=36, play_store=True)
        android_play_browser = probe_android_play_browser()
        support_environments = support_environment_inventory()
    minimum_android_image = None
    if not inventory["android_api26_available"] and inventory["android_api26_catalogs"].get("google_apis", {}).get("host_package_available"):
        minimum_android_image = prepare_android_image(api=26)
        support_environments = support_environment_inventory()
    sdk = os.environ.get("ANDROID_HOME") or str(Path.home() / "Library/Android/sdk")
    doctor = {
        "gradle": "8.14", "wrapper_sha256": expected,
        "distribution_sha256": distribution_sha,
        "java": shutil.which("java"), "android_sdk_present": Path(sdk).is_dir(),
        "xcodebuild": shutil.which("xcodebuild"), "node": shutil.which("node"),
        "docker": shutil.which("docker"),
        "font": font,
        "emoji": emoji,
        "desktop_chrome": desktop_chrome,
        "android_image": android_image,
        "android_play_image": android_play_image,
        "android_play_browser": android_play_browser,
        "support_environments": support_environments,
        "minimum_android_image": minimum_android_image,
        "claim": "Tool detection and checksum verification only; no product acceptance.",
    }
    (RUNTIME / "doctor.json").write_text(json.dumps(doctor, indent=2))
    print(json.dumps(doctor, indent=2))


def probe_android_play_browser():
    """Observe a bundled browser on a fresh owned device, without account actions."""
    sdk = ANDROID_QA_SDK
    abi = "arm64-v8a" if platform.machine().lower() in ("arm64", "aarch64") else "x86_64"
    image = sdk / "system-images/android-36/google_apis_playstore" / abi
    fingerprint = hashlib.sha256((image / "source.properties").read_bytes()).hexdigest()
    cached = RUNTIME / "android-play-browser-probe.json"
    if cached.is_file():
        previous = json.loads(cached.read_text())
        if previous.get("probe_version") == 2 and previous.get("image_properties_sha256") == fingerprint and previous.get("status") == "OBSERVED" and Path(previous.get("report", "")).is_file():
            return {**previous, "reused_observation": True}
    output = ROOT / "verification/play-browser-preparation" / uuid.uuid4().hex
    output.mkdir(parents=True, mode=0o700)
    report = {"probe_version": 2, "status": "NOT_RUN", "image_properties_sha256": fingerprint,
              "image": str(image), "claim": "Bundled browser inventory only; no product or latest-mobile PASS",
              "account_actions": False, "cleanup": []}
    environment = os.environ.copy()
    environment.update(ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk))
    for key, directory in (("ANDROID_AVD_HOME", "avds"), ("ANDROID_USER_HOME", "android-home"), ("ANDROID_EMULATOR_HOME", "emulator-home")):
        path = output / directory
        path.mkdir()
        environment[key] = str(path)
    avd = "memo_play_probe_" + uuid.uuid4().hex
    device = output / "device.avd"
    device.mkdir()
    (Path(environment["ANDROID_AVD_HOME"]) / (avd + ".ini")).write_text("avd.ini.encoding=UTF-8\npath=" + str(device) + "\ntarget=android-36\n")
    values = {"AvdId": avd, "avd.ini.encoding": "UTF-8", "abi.type": abi,
              "hw.cpu.arch": "arm64" if abi == "arm64-v8a" else "x86_64", "hw.cpu.ncore": "2", "hw.ramSize": "2048",
              "hw.keyboard": "yes", "hw.gpu.enabled": "yes", "hw.gpu.mode": "swiftshader",
              "hw.lcd.width": "1080", "hw.lcd.height": "1920", "hw.lcd.density": "420",
              "disk.dataPartition.size": "2147483648", "image.sysdir.1": str(image) + os.sep,
              "tag.id": "google_apis_playstore", "PlayStore.enabled": "true", "showDeviceFrame": "no"}
    (device / "config.ini").write_text("\n".join(key + "=" + value for key, value in values.items()) + "\n")
    children, streams, previous_signals = [], [], {}
    def stop_preparation(signum, frame):
        report.update(status="NOT_RUN", reason="Preparation interrupted by signal " + str(signum))
        raise SystemExit(128 + signum)
    try:
        for watched in (signal.SIGTERM, signal.SIGINT):
            previous_signals[watched] = signal.signal(watched, stop_preparation)
        console = None
        for candidate in range(5554, 5682, 2):
            sockets = []
            try:
                for number in (candidate, candidate + 1):
                    listener = socket.socket()
                    sockets.append(listener)
                    listener.bind(("127.0.0.1", number))
                console = candidate
                break
            except OSError:
                pass
            finally:
                for listener in sockets:
                    listener.close()
        if console is None:
            raise RuntimeError("No unused owned emulator port pair")
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            adb_port = listener.getsockname()[1]
        environment.update(ADB_SERVER_SOCKET="tcp:127.0.0.1:" + str(adb_port), ANDROID_ADB_SERVER_PORT=str(adb_port))
        adb = str(sdk / "platform-tools/adb")
        for label, argv in (("adb", [adb, "-L", "tcp:" + str(adb_port), "server", "nodaemon"]),
                            ("emulator", [str(sdk / "emulator/emulator"), "-avd", avd, "-port", str(console),
                                          "-no-window", "-no-audio", "-no-snapshot", "-no-boot-anim", "-gpu", "swiftshader"])):
            stream = (output / (label + ".log")).open("w")
            streams.append(stream)
            child = subprocess.Popen(argv, cwd=ROOT, env=environment, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
            children.append((label, child))
            if label == "adb":
                ready = time.monotonic() + 15
                while time.monotonic() < ready:
                    if child.poll() is not None:
                        raise RuntimeError("Owned preparation ADB exited before readiness")
                    try:
                        with socket.create_connection(("127.0.0.1", adb_port), timeout=0.5):
                            break
                    except OSError:
                        time.sleep(0.1)
                else:
                    raise RuntimeError("Owned preparation ADB readiness timeout")
        serial = "127.0.0.1:" + str(console + 1)
        report["owned_device"] = {"avd": avd, "serial": serial, "adb_port": adb_port,
                                  "pids": {label: child.pid for label, child in children}}
        def observe(args):
            if any(child.poll() is not None for _, child in children):
                raise RuntimeError("Owned preparation process exited")
            result = subprocess.run([adb, "-P", str(adb_port), *args], env=environment,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=10)
            return result.returncode, result.stdout
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            try:
                observe(["connect", serial])
                code, text = observe(["-s", serial, "shell", "getprop", "sys.boot_completed"])
            except subprocess.TimeoutExpired:
                continue
            if code == 0 and text.strip() == "1":
                break
            time.sleep(2)
        else:
            raise RuntimeError("Owned Play probe boot timeout")
        code, api = observe(["-s", serial, "shell", "getprop", "ro.build.version.sdk"])
        if code or api.strip() != "36":
            raise RuntimeError("Play probe runtime API mismatch")
        report["actual_api"] = int(api.strip())
        code, chrome = observe(["-s", serial, "shell", "dumpsys", "package", "com.android.chrome"])
        (output / "chrome-package.log").write_text(chrome)
        version = re.search(r"versionName=([^\s]+)", chrome)
        if code or not version:
            raise RuntimeError("Bundled Chrome package/version unavailable")
        report.update(status="OBSERVED", chrome_version=version.group(1))
    except Exception as error:
        report["reason"] = str(error)
    finally:
        for watched in previous_signals:
            signal.signal(watched, signal.SIG_IGN)
        try:
            for label, child in reversed(children):
                stopped = False
                try:
                    try:
                        os.killpg(child.pid, signal.SIGTERM)
                    except ProcessLookupError:
                        pass
                    try:
                        child.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        os.killpg(child.pid, signal.SIGKILL)
                        child.wait(timeout=10)
                    try:
                        os.killpg(child.pid, 0)
                    except ProcessLookupError:
                        stopped = True
                    if not stopped:
                        os.killpg(child.pid, signal.SIGKILL)
                        deadline = time.monotonic() + 10
                        while time.monotonic() < deadline:
                            try:
                                os.killpg(child.pid, 0)
                            except ProcessLookupError:
                                stopped = True
                                break
                            time.sleep(0.1)
                except (OSError, subprocess.TimeoutExpired) as error:
                    report["cleanup_error"] = str(error)
                report["cleanup"].append({"resource": label, "stopped": stopped})
            for stream in streams:
                stream.close()
            clean = len(children) == 2 and all(item["stopped"] for item in report["cleanup"])
            if not clean:
                report["status"] = "NOT_RUN"
            else:
                for directory in ("device.avd", "avds", "android-home", "emulator-home"):
                    shutil.rmtree(output / directory)
            path = output / "report.json"
            report["report"] = str(path)
            path.write_text(json.dumps(report, indent=2))
        finally:
            for watched, handler in previous_signals.items():
                signal.signal(watched, handler)
    if report["status"] == "OBSERVED" and clean:
        cached.write_text(json.dumps(report, indent=2))
    return report


def prepare_emoji_font():
    """Bundle a pinned OFL emoji font; web Skia cannot use the OS emoji fallback."""
    commit = "22e564626297b4df0a40570ad81d6c05cc7c38bd"
    base = ROOT / "composeApp/src/commonMain/composeResources"
    specs = [("fonts/NotoColorEmoji.ttf", base / "font/noto_color_emoji.ttf"),
             ("fonts/LICENSE", base / "files/noto_color_emoji_OFL.txt")]
    manifest = RUNTIME / "emoji-font.json"
    if manifest.is_file():
        recorded = json.loads(manifest.read_text())
        if recorded.get("commit") == commit and all(path.is_file() and
                hashlib.sha256(path.read_bytes()).hexdigest() == recorded.get("sha256", {}).get(str(path.relative_to(ROOT)))
                for _, path in specs):
            return recorded
    recorded = {"repository": "https://github.com/googlefonts/noto-emoji", "commit": commit, "sha256": {}}
    for source, destination in specs:
        metadata = json.loads(fetch("https://api.github.com/repos/googlefonts/noto-emoji/contents/" + source + "?ref=" + commit))
        payload = fetch("https://raw.githubusercontent.com/googlefonts/noto-emoji/" + commit + "/" + source)
        if hashlib.sha1(b"blob " + str(len(payload)).encode() + b"\0" + payload).hexdigest() != metadata["sha"]:
            raise RuntimeError("Pinned emoji font/license Git blob mismatch")
        if destination.suffix == ".ttf" and (payload[:4] != b"\x00\x01\x00\x00" or len(payload) > 20 * 1024 * 1024):
            raise RuntimeError("Invalid pinned emoji font")
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(payload)
        recorded["sha256"][str(destination.relative_to(ROOT))] = hashlib.sha256(payload).hexdigest()
    manifest.write_text(json.dumps(recorded, indent=2))
    return recorded


def prepare_android_image(api=36, play_store=False):
    """Install only the missing test image in project storage, never the system SDK."""
    installed = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Library/Android/sdk")
    abi = "arm64-v8a" if platform.machine().lower() in ("arm64", "aarch64") else "x86_64"
    if not play_store and any((number == api or (api == 36 and number >= 26)) and image.parent.name != "google_apis_playstore"
                              for number, image in installed_android_images(installed, abi)):
        return {"sdk": str(installed), "source": "existing compatible image"}
    sdk = ANDROID_QA_SDK
    previous = RUNTIME / "android-sdk"
    if not sdk.exists() and previous.is_dir() and not previous.is_symlink():
        sdk.parent.mkdir(parents=True, exist_ok=True)
        previous.rename(sdk)
    sdk.mkdir(parents=True, exist_ok=True)
    # Copy accepted licenses rather than write through a link to the user's SDK.
    if (installed / "licenses").is_dir() and not (sdk / "licenses").exists():
        shutil.copytree(installed / "licenses", sdk / "licenses")
    tag = "google_apis_playstore" if play_store else "google_apis"
    package = "system-images;android-" + str(api) + ";" + tag + ";" + abi
    image = sdk / ("system-images/android-" + str(api)) / tag / abi / "system.img"
    if not image.is_file():
        manager = installed / "cmdline-tools/latest/bin/sdkmanager"
        if not manager.is_file():
            raise RuntimeError("Android sdkmanager is required to prepare a project-local image")
        environment = os.environ.copy()
        environment.update(ANDROID_USER_HOME=str(RUNTIME / "android-user"))
        if not environment.get("JAVA_HOME") and Path("/usr/libexec/java_home").is_file():
            environment["JAVA_HOME"] = subprocess.check_output(["/usr/libexec/java_home", "-v", "17"], text=True).strip()
        result = subprocess.run([str(manager), "--sdk_root=" + str(sdk), package], env=environment,
                                stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, timeout=1800)
        log = RUNTIME / ("android-image-install-" + str(api) + ("-play" if play_store else "") + ".log")
        log.write_text(result.stdout)
        if result.returncode or not image.is_file():
            raise RuntimeError("Project-local Android image preparation failed; see " + str(log))
    # Build tools remain read-only links to the existing SDK. AVDs and caches are owned locally.
    for name in ("cmdline-tools", "platform-tools", "emulator", "platforms", "build-tools"):
        link = sdk / name
        if not link.exists() and (installed / name).exists():
            link.symlink_to(installed / name, target_is_directory=True)
    return {"sdk": str(sdk), "package": package, "source": "project-local image; existing tools read-only"}


def integration_smoke(fixture_mode=None, web_origin=None):
    """Own a disposable PostgreSQL workspace; never reuse a user's database."""
    if fixture_mode not in (None, "database", "web"):
        raise ValueError("Unsupported owned fixture mode")
    if fixture_mode == "web":
        parsed = urllib.parse.urlsplit(web_origin or "")
        if (parsed.scheme != "http" or parsed.hostname != "127.0.0.1" or not parsed.port
                or parsed.username or parsed.password or parsed.path or parsed.query or parsed.fragment):
            raise ValueError("Owned fixture requires the local browser origin")
    output = ROOT / "verification" / ("fixtures" if fixture_mode else "integration") / str(uuid.uuid4())
    output.mkdir(parents=True)
    os.chmod(output, 0o700)
    report = {"status": "NOT_RUN", "checks": [], "cleanup": [],
              "scope": "Actual PostgreSQL/Ktor, browser journeys and separately reported native UI/network/vault/storage/migration checks; not whole-product certification"}
    if fixture_mode:
        report.update(scope="Owned fixture readiness and cleanup only; no product test verdict", fixture_mode=fixture_mode)
    else:
        # Reset each required full-suite path before fixture/build preparation.
        initial_cases = {
            "android": ["actualDriverPreservesDirtyDatabaseAcrossFailedAndSuccessfulUpgrade","createUnicodeMemo","reopenCancelAndDelete","connectAndCreateSyncedMemo","reopenAndUploadWithoutConnecting","sqliteFailureKeepsInputCopyAndLeaveCancelUntilRetry","recoveredInputSurvivesRestartAndDeleteSyncs"],
            "android-api26": ["actualDriverPreservesDirtyDatabaseAcrossFailedAndSuccessfulUpgrade","createUnicodeMemo","reopenCancelAndDelete","connectAndCreateSyncedMemo","reopenAndUploadWithoutConnecting","sqliteFailureKeepsInputCopyAndLeaveCancelUntilRetry","recoveredInputSurvivesRestartAndDeleteSyncs"],
            "ios": ["testUnicodePersistenceAndDelete","testServerVaultAndStorageRecovery"],
            "web": ["initial SQLite schema available","actual web migration failure preserves legacy dirty DB and repaired upgrade preserves operation identity","same profile two tabs serialize queued writes and preserve both edits after reload","Korean/emoji UI edit and SQLite commit","empty-list guidance leads through New memo to a durable editable note","modal hides background accessibility and Tab/Escape dismissal restores editable main tree","IndexedDB commit abort preserves original, input copy, leave cancellation and retry/reload","page reload persistence","browser process restart persistence","delete cancelled and same note remains editable","delete confirmed","isolated API auth/idempotency/payload mismatch","zero-result guidance and Clear search restore the stored list","search selects a seeded note from 120 stored notes","two independent browser profiles synchronize edits both ways","completed synchronization is visible in the list status","offline retention guidance and Retry show progress then synchronized recovery","offline edit, offline reload and reconnect preserve the same note","simultaneous edits preserve original/copy without retry duplicates","confirmed deletion synchronizes a tombstone"],
        }
        for suite_name, cases in initial_cases.items():
            ProtectionJUnit(suite_name, cases, output / "protected-initial" / suite_name)
    container = "memo-qa-" + uuid.uuid4().hex
    created = False
    server = None
    server_log = None
    password, token = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
    environment = os.environ.copy()
    # Docker Desktop may be installed without optional global CLI symlinks.
    desktop_bin = Path("/Applications/Docker.app/Contents/Resources/bin")
    if not shutil.which("docker") and (desktop_bin / "docker").is_file():
        environment["PATH"] = str(desktop_bin) + os.pathsep + environment.get("PATH", "")
    environment["GRADLE_USER_HOME"] = str(RUNTIME / "gradle")
    environment["KONAN_DATA_DIR"] = str(RUNTIME / "konan")

    def clean_text(value):
        return value.replace(password, "[REDACTED]").replace(token, "[REDACTED]")

    def stop_group(child, name):
        try:
            os.killpg(child.pid, signal.SIGTERM)
        except ProcessLookupError:
            pass
        try:
            captured, _ = child.communicate(timeout=10)
        except subprocess.TimeoutExpired:
            os.killpg(child.pid, signal.SIGKILL)
            captured, _ = child.communicate(timeout=10)
        # A direct child may exit while a TERM-resistant grandchild remains.
        try:
            os.killpg(child.pid, 0)
        except ProcessLookupError:
            return captured
        os.killpg(child.pid, signal.SIGKILL)
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            try:
                os.killpg(child.pid, 0)
            except ProcessLookupError:
                return captured
            time.sleep(0.1)
        raise RuntimeError(name + " owned process group cleanup could not be confirmed")

    def run(name, argv, timeout=900, env=None):
        child = subprocess.Popen(argv, cwd=ROOT, env=env or environment, start_new_session=True,
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        try:
            captured, _ = child.communicate(timeout=timeout)
        except subprocess.TimeoutExpired:
            captured = stop_group(child, name)
            (output / (name + ".log")).write_text(clean_text(captured))
            raise RuntimeError(name + " timed out; owned process group terminated")
        except BaseException:
            captured = stop_group(child, name)
            (output / (name + ".log")).write_text(clean_text(captured or ""))
            raise
        (output / (name + ".log")).write_text(clean_text(captured))
        report["checks"].append({"name": name, "exit_code": child.returncode,
                                 "result": "PASS" if child.returncode == 0 else "FAIL"})
        if child.returncode:
            raise RuntimeError(name + " failed; inspect its redacted log")
        return captured

    def unused_port():
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            return listener.getsockname()[1]

    def launch_server():
        nonlocal server, server_log
        launchers = list((ROOT / "server/build/install").glob("*/bin/server"))
        if len(launchers) != 1:
            raise RuntimeError("Expected one built Ktor server launcher")
        if server_log is None:
            server_log = (output / "server.log").open("w")
        server = subprocess.Popen(["sh", str(launchers[0])], cwd=ROOT, env=environment,
                                  stdout=server_log, stderr=subprocess.STDOUT)
        origin = "http://127.0.0.1:" + str(server_port)
        deadline = time.monotonic() + 60
        while True:
            if server.poll() is not None:
                raise RuntimeError("Ktor exited before readiness")
            try:
                with urllib.request.urlopen(origin + "/health", timeout=2) as response:
                    if response.status == 200:
                        return origin
            except (OSError, urllib.error.URLError):
                pass
            if time.monotonic() >= deadline:
                raise RuntimeError("Ktor readiness timeout")
            time.sleep(0.5)

    def hold_fixture(database_url, origin=""):
        signal.setitimer(signal.ITIMER_REAL, 0)
        # Only the owning test runner reads this private pipe; never copy it to logs.
        values = [fixture_mode, database_url, "memo", password, origin,
                  token if origin else "", str(output / "report.json")]
        print("MEMO_FIXTURE_V1\t" + "\t".join(base64.urlsafe_b64encode(value.encode()).decode() for value in values), flush=True)
        sys.stdin.read()
        report["status"] = "PASS"

    previous_signals = {}
    if fixture_mode:
        def fixture_startup_timeout(_signum, _frame):
            raise TimeoutError("Owned fixture readiness exceeded 600 seconds")
        def stop_fixture(signum, _frame):
            for watched in previous_signals:
                signal.signal(watched, signal.SIG_IGN)
            report.update(status="NOT_RUN", reason="Owned fixture interrupted by signal " + str(signum))
            raise SystemExit(1)
        for watched in (signal.SIGTERM, signal.SIGINT):
            previous_signals[watched] = signal.signal(watched, stop_fixture)
        previous_signals[signal.SIGALRM] = signal.signal(signal.SIGALRM, fixture_startup_timeout)
        # Owners wait 780 seconds, allowing this 600-second setup plus cleanup.
        signal.setitimer(signal.ITIMER_REAL, 600)

    try:
        if not shutil.which("docker", path=environment.get("PATH")) or (fixture_mode is None and not shutil.which("node", path=environment.get("PATH"))):
            raise RuntimeError("NOT_RUN: Docker and Node are required")
        if not (ROOT / "gradle/wrapper/gradle-wrapper.jar").is_file():
            raise RuntimeError("NOT_RUN: run the approved bootstrap first")
        if fixture_mode is None:
            prepare_font()
        ready = subprocess.run(["docker", "info"], cwd=ROOT, env=environment,
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=30, text=True)
        (output / "docker-initial.log").write_text(clean_text(ready.stdout))
        if ready.returncode and sys.platform == "darwin" and (desktop_bin / "docker").is_file():
            run("docker-desktop-open", ["open", "-a", "/Applications/Docker.app"], timeout=30)
            deadline = time.monotonic() + 120
            while time.monotonic() < deadline:
                ready = subprocess.run(["docker", "info"], cwd=ROOT, env=environment,
                                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=15, text=True)
                if ready.returncode == 0:
                    break
                time.sleep(2)
        if ready.returncode:
            raise RuntimeError("NOT_RUN: Docker engine is unavailable; finish Docker Desktop first-run setup")
        (output / "docker-doctor.log").write_text(clean_text(ready.stdout))
        report["checks"].append({"name": "docker-doctor", "result": "PASS"})
        # Recover only resources recorded by earlier runs of this driver whose cleanup failed.
        # Their original reports remain untouched; ownership is verified with the daemon.
        previous_logs = list(output.parent.glob("*/postgres-start.log")) if fixture_mode is None else []
        processes = subprocess.run(["ps", "-axo", "pid,ppid,args"], text=True,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
        if processes.returncode:
            raise RuntimeError("Cannot verify other integration workers before recovery")
        process_rows = {}
        for line in processes.stdout.splitlines():
            fields = line.strip().split(None, 2)
            if len(fields) == 3 and fields[0].isdigit() and fields[1].isdigit():
                process_rows[int(fields[0])] = (int(fields[1]), fields[2])
        ancestors = set()
        current_pid = os.getpid()
        while current_pid in process_rows and current_pid not in ancestors:
            ancestors.add(current_pid)
            current_pid = process_rows[current_pid][0]
        if any(pid not in ancestors and "tools/dev.py integration-smoke" in args
               for pid, (_, args) in process_rows.items()):
            report["cleanup"].append({"previous_resources_retained": "another integration worker is active"})
            previous_logs = []
        for start_log in previous_logs:
            previous = start_log.parent / "report.json"
            old = json.loads(previous.read_text()) if previous.is_file() else {}
            if previous.is_file() and not old.get("cleanup_error"):
                continue
            old_name = start_log.read_text().strip()
            if not re.fullmatch(r"memo-qa-[0-9a-f]{32}", old_name):
                raise RuntimeError("Invalid recorded container name; refusing recovery")
            listed = subprocess.run(["docker", "container", "ls", "--all", "--filter",
                "label=com.yeobaek.memo.qa=" + old_name, "--format", "{{.Names}}"], env=environment,
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30, text=True)
            if listed.returncode:
                (output / "previous-container-list-error.log").write_text(clean_text(listed.stderr))
                raise RuntimeError("Cannot list previously owned QA container")
            if old_name not in listed.stdout.splitlines():
                report["cleanup"].append({"previous_container": old_name, "result": "already absent"})
                continue
            inspected = subprocess.run(["docker", "inspect", "--format",
                '{{index .Config.Labels "com.yeobaek.memo.qa"}}', old_name], env=environment,
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30, text=True)
            if inspected.returncode:
                (output / "previous-container-inspect-error.log").write_text(clean_text(inspected.stderr))
                raise RuntimeError("Cannot inspect previously owned QA container")
            if inspected.stdout.strip() != old_name:
                raise RuntimeError("Previous QA container ownership mismatch; refusing removal")
            run("previous-container-cleanup-" + old_name, ["docker", "rm", "-f", "-v", old_name], timeout=60)
            report["cleanup"].append({"previous_container": old_name, "source_report": str(previous), "result": "removed owned resource"})
        # Values are inherited through the child environment, never command arguments.
        environment.update(POSTGRES_PASSWORD=password, POSTGRES_USER="memo", POSTGRES_DB="memo")
        created = True  # A timeout can occur after the daemon has already created it.
        run("postgres-create", ["docker", "create", "--name", container,
            "--label", "com.yeobaek.memo.qa=" + container,
            "-p", "127.0.0.1::5432", "-e", "POSTGRES_PASSWORD", "-e", "POSTGRES_USER",
            "-e", "POSTGRES_DB", "postgres:16"], timeout=300)
        run("postgres-start", ["docker", "start", container], timeout=60)
        deadline = time.monotonic() + 90
        while True:
            ready = subprocess.run(["docker", "exec", container, "pg_isready", "-U", "memo", "-d", "memo"],
                                   env=environment, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
            if ready.returncode == 0:
                break
            if time.monotonic() >= deadline:
                raise RuntimeError("PostgreSQL readiness timeout")
            time.sleep(1)
        binding = json.loads(run("postgres-binding", ["docker", "inspect", "--format",
                         '{{json .NetworkSettings.Ports}}', container], timeout=30))
        db_port = int(binding["5432/tcp"][0]["HostPort"])
        server_port, web_port = unused_port(), unused_port()
        while web_port == server_port:
            web_port = unused_port()
        database_url = "jdbc:postgresql://127.0.0.1:" + str(db_port) + "/memo"
        if fixture_mode == "database":
            hold_fixture(database_url)
            return
        environment.update(DATABASE_URL=database_url, DATABASE_USER="memo", DATABASE_PASSWORD=password,
                           MEMO_TOKEN=token, MEMO_HOST="127.0.0.1", MEMO_PORT=str(server_port),
                           MEMO_ALLOWED_ORIGINS=web_origin or "http://127.0.0.1:" + str(web_port),
                           MEMO_TEST_DATABASE_URL=database_url,
                           MEMO_TEST_DATABASE_USER="memo", MEMO_TEST_DATABASE_PASSWORD=password)
        if fixture_mode == "web":
            run("server-build", ["sh", "gradlew", ":server:installDist"], timeout=1800)
            hold_fixture(database_url, launch_server())
            return
        run("server-and-web-build", ["sh", "gradlew", ":server:installDist", ":server:test",
            ":composeApp:jsBrowserDevelopmentExecutableDistribution", ":androidApp:assembleDebug",
            ":androidApp:assembleDebugAndroidTest", "--rerun-tasks"], timeout=1800)
        results = list((ROOT / "server/build/test-results/test").glob("TEST-*.xml"))
        counts = {key: 0 for key in ("tests", "failures", "errors", "skipped")}
        if not results:
            raise RuntimeError("Server test reports missing")
        for result in results:
            suite = ET.parse(result).getroot()
            for key in counts:
                counts[key] += int(suite.get(key, "0"))
            shutil.copyfile(result, output / result.name)
        report["server_tests"] = counts
        if counts["tests"] == 0 or any(counts[key] for key in ("failures", "errors", "skipped")):
            raise RuntimeError("Server tests absent, failed or skipped; PostgreSQL acceptance not established")
        try:
            run("client-unit-tests", ["sh", "gradlew", ":composeApp:testDebugUnitTest", "--rerun-tasks"], timeout=1200)
            unit_counts = {key: 0 for key in ("tests", "failures", "errors", "skipped")}
            for result in (ROOT / "composeApp/build/test-results/testDebugUnitTest").glob("TEST-*.xml"):
                suite = ET.parse(result).getroot()
                for key in unit_counts:
                    unit_counts[key] += int(suite.get(key, "0"))
                shutil.copyfile(result, output / ("client-" + result.name))
            report["client_unit_tests"] = unit_counts
            if not unit_counts["tests"] or any(unit_counts[key] for key in ("failures", "errors", "skipped")):
                raise RuntimeError("Required client unit tests absent, failed or skipped")
            report["client_unit_status"] = "PASS"
        except RuntimeError as error:
            report["client_unit_status"] = "FAIL"
            report["client_unit_error"] = clean_text(str(error))
        origin = launch_server()
        environment.update(MEMO_QA_SERVER=origin, MEMO_QA_TOKEN=token, MEMO_QA_ISOLATED="1",
                           MEMO_QA_WEB_PORT=str(web_port))
        try:
            run("browser-product", ["node", "qa-tools/browser-check.mjs", "--product"],
                timeout=900, env=environment)
            report["server_browser_status"] = "PASS"
        except RuntimeError as error:
            if "cleanup" in str(error):
                raise
            report["server_browser_status"] = "FAIL"
            report["browser_error"] = str(error)
        # Local native checks are independent of a browser UI failure and use fresh devices.
        fixture = {"server": origin, "token": token}
        retained = {"opId": str(uuid.uuid4()), "noteId": str(uuid.uuid4()), "baseRevision": 0,
                    "action": "upsert", "title": "서버 재시작 유지 검증", "body": "재시작 뒤에도 내용과 opId 보존 👋"}
        retained_response = fixture_sync(fixture, [retained])
        before_restart = fixture_sync(fixture)
        server.terminate()
        try:
            server.wait(timeout=15)
        except subprocess.TimeoutExpired:
            server.kill(); server.wait(timeout=10)
        report["cleanup"].append({"previous_owned_server_stopped_for_restart": server.poll() is not None})
        launch_server()
        deadline = time.monotonic() + 60
        while True:
            if server.poll() is not None:
                raise RuntimeError("Owned Ktor server exited during restart")
            try:
                after_restart = fixture_sync(fixture)
                break
            except OSError:
                if time.monotonic() >= deadline:
                    raise RuntimeError("Owned Ktor restart readiness timeout")
                time.sleep(0.2)
        replay = fixture_sync(fixture, [retained])
        expected_receipt = dict(retained_response["results"][0], kind="duplicate")
        if (after_restart != before_restart
                or replay["cursor"] != before_restart["cursor"]
                or replay["changes"] != before_restart["changes"]
                or replay["results"] != [expected_receipt]):
            raise RuntimeError("Server restart changed persisted notes, cursor or idempotent receipt")
        report["server_restart_persistence_and_idempotency"] = "PASS"
        report["native_android"] = android_smoke(fixture)
        report["native_android_minimum"] = android_smoke(fixture, required_api=26)
        report["native_ios"] = ios_ui_smoke(fixture)
        report["minimum_os_status"] = report["native_android_minimum"]["status"]
        states = [report["client_unit_status"], report["server_browser_status"], report["native_android"]["status"], report["native_ios"]["status"]]
        report["status"] = "FAIL" if "FAIL" in states else "NOT_RUN" if "NOT_RUN" in states else "PASS"
        report["reason"] = "Selected actual browser/native/backend integration journeys; full acceptance and independent visual QA are separate"
        report["native_sync"] = "PASS" if all(report[key]["status"] == "PASS" for key in ("native_android", "native_ios")) else "NOT_ESTABLISHED"
    except Exception as error:
        report["status"] = "NOT_RUN" if str(error).startswith("NOT_RUN:") else "FAIL"
        report["reason"] = clean_text(str(error))
    finally:
        if fixture_mode:
            signal.setitimer(signal.ITIMER_REAL, 0)
            for watched in (signal.SIGTERM, signal.SIGINT):
                signal.signal(watched, signal.SIG_IGN)
        if server is not None:
            try:
                if server.poll() is None:
                    server.terminate()
                    try:
                        server.wait(timeout=15)
                    except subprocess.TimeoutExpired:
                        server.kill()
                        server.wait(timeout=10)
                report["cleanup"].append({"owned_server_stopped": server.poll() is not None})
            except Exception as error:
                report["status"] = "FAIL"
                report["cleanup"].append({"server_cleanup_error": clean_text(str(error))})
        if server_log is not None:
            try:
                server_log.close()
                log_path = output / "server.log"
                log_path.write_text(clean_text(log_path.read_text(errors="replace")))
            except Exception as error:
                report["status"] = "FAIL"
                report["cleanup"].append({"server_log_cleanup_error": clean_text(str(error))})
        if created:
            try:
                owned = subprocess.run(["docker", "inspect", "--format",
                    '{{index .Config.Labels "com.yeobaek.memo.qa"}}', container],
                    env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30, text=True)
                if owned.returncode != 0:
                    report["cleanup"].append({"container_cleanup": "No inspectable container; creation/daemon state must be checked"})
                    raise RuntimeError("Cannot confirm owned container cleanup after create attempt")
                if owned.stdout.strip() != container:
                    raise RuntimeError("Container ownership label mismatch; refusing removal")
                removed = subprocess.run(["docker", "rm", "-f", "-v", container],
                                         env=environment, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60, text=True)
                report["cleanup"].append({"owned_container": container, "exit_code": removed.returncode})
                if removed.returncode:
                    report["status"] = "FAIL"
                    report["cleanup_error"] = clean_text(removed.stdout)
            except Exception as error:
                report["status"] = "FAIL"
                report["cleanup_error"] = clean_text(str(error))
        (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
        print(json.dumps({"status": report["status"], "report": str(output / "report.json")}, ensure_ascii=False))
        for watched, handler in previous_signals.items():
            signal.signal(watched, handler)
        if fixture_mode and report["status"] != "PASS":
            raise SystemExit(1)
    if report["status"] != "PASS":
        raise SystemExit(1)


def fixture_sync(fixture, mutations=None):
    request = urllib.request.Request(fixture["server"] + "/v1/sync",
        data=json.dumps({"sinceCursor": 0, "mutations": mutations or []}).encode(),
        headers={"Content-Type": "application/json", "Authorization": "Bearer " + fixture["token"]})
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.load(response)


class ProtectionJUnit:
    """Serial invocation observations; original JSON/log/xcresult are preserved."""
    def __init__(self, name, names, output):
        self.name, self.output, self.required = name, output, tuple(names)
        self.rows = {case: ("SKIP", "Not executed in this invocation") for case in names}
        self.rows.update(ownedResourceCleanup=("SKIP", "Cleanup has not completed"),
                         invocationCompleted=("SKIP", "Invocation has not completed"))
        self.properties = {"run_id": next((part for part in reversed(output.parts) if re.fullmatch(r"[0-9a-f-]{32,36}", part)), output.name), "raw_report": str(output / "report.json"),
                           "completion": "INCOMPLETE", "observed_api": "UNKNOWN",
                           "observed_runtime": "UNKNOWN"}
        self.publish()

    def publish(self):
        root = ET.Element("testsuite", name=self.name, tests=str(len(self.rows)),
                          failures=str(sum(state == "FAIL" for state, _ in self.rows.values())),
                          errors="0", skipped=str(sum(state == "SKIP" for state, _ in self.rows.values())))
        properties = ET.SubElement(root, "properties")
        for name, value in self.properties.items():
            ET.SubElement(properties, "property", name=name, value=str(value))
        for name, (state, reason) in self.rows.items():
            case = ET.SubElement(root, "testcase", classname="memo.protected." + self.name, name=name)
            if state != "PASS":
                ET.SubElement(case, "failure" if state == "FAIL" else "skipped", message=reason).text = reason
        payload = ET.tostring(root, encoding="utf-8", xml_declaration=True)
        for target in (self.output / "junit.xml", ROOT / "verification/protected-results" / (self.name + ".xml")):
            if not target.resolve().is_relative_to(ROOT) or any(path.is_symlink() for path in (target, *target.parents) if path != ROOT and ROOT in path.parents):
                raise RuntimeError("Protected result path must remain inside owned verification directories")
            target.parent.mkdir(parents=True, exist_ok=True)
            temporary = target.with_name(target.name + "." + uuid.uuid4().hex + ".tmp")
            try:
                temporary.write_bytes(payload)
                temporary.replace(target)
            finally:
                temporary.unlink(missing_ok=True)

    def passed(self, name):
        if name not in self.required:
            raise RuntimeError("Unplanned scenario cannot be marked PASS")
        self.rows[name] = ("PASS", "")
        self.publish()

    def failed(self, name, not_run=False):
        if not_run:
            self.properties["not_run_reason"] = "Environment unavailable; inspect original report"
            if name in self.rows:
                self.rows[name] = ("SKIP", self.properties["not_run_reason"])
        else:
            # No permanent normal-path infrastructure case: add only on error.
            self.rows[name] = ("FAIL", "Failed; inspect original report and log")
        self.publish()

    def finish(self, report):
        def failed_cleanup(value):
            if isinstance(value, dict):
                return any(("error" in key.lower() and bool(item)) or
                           (key in {"exit_code", "returncode"} and item != 0) or
                           item is False or failed_cleanup(item)
                           for key, item in value.items())
            if isinstance(value, list):
                return any(failed_cleanup(item) for item in value)
            return False
        cleanup_failed = bool(report.get("cleanup_error")) or failed_cleanup(report.get("cleanup", []))
        self.properties.update(observed_api=report.get("actual_device_api", "UNKNOWN"),
                               observed_runtime=report.get("owned_device", {}).get("runtime", "UNKNOWN"),
                               raw_result=report["status"])
        self.rows["ownedResourceCleanup"] = ("FAIL", "Owned cleanup failed; inspect original report") if cleanup_failed else ("PASS", "")
        if report["status"] == "PASS" and not cleanup_failed and all(self.rows[name][0] == "PASS" for name in self.required):
            self.rows["invocationCompleted"] = ("PASS", "")
            self.properties["completion"] = "COMPLETE"
        self.publish()


def observe_fixture(fixture, title, body=None, deleted=False, *, note_id=None):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        matches = [note for note in fixture_sync(fixture)["changes"]
                   if note["title"] == title and note["deleted"] == deleted
                   and (body is None or note["body"] == body)
                   and (note_id is None or note["id"] == note_id)]
        if len(matches) > 1:
            raise RuntimeError("Ambiguous native fixture observation; note identity is required")
        if matches:
            return matches[0]
        time.sleep(0.2)
    raise RuntimeError("Real server observation timed out (credentials and payload omitted)")


def remote_fixture_edit(fixture, note, body):
    fixture_sync(fixture, [{"opId": str(uuid.uuid4()), "noteId": note["id"], "baseRevision": note["revision"],
                            "action": "upsert", "title": note["title"], "body": body}])



def new_mobile_protection(output):
    suites = (
        ProtectionJUnit("mobile-chrome-basic", ["actualAndroidChromeDomIndexedDbOfflineRestart"], output / "mobile-junit/basic"),
        ProtectionJUnit("mobile-chrome", ["latestMobileChromeSupport"], output / "mobile-junit/latest"),
    )
    for suite in suites:
        suite.properties.update(run_id=output.name, raw_report=str(output / "mobile-browser-report.json"),
                                owner_raw_report=str(output / "report.json"), observed_api="UNKNOWN",
                                observed_browser="UNKNOWN", completion="INCOMPLETE")
        suite.publish()
    return suites


def finish_mobile_protection(suites, report, output):
    mobile = report.get("mobile_browser", {"status": "NOT_RUN", "reason": "Mobile flow was not executed"})
    # Called only after the owner finishes AVD/ADB and path cleanup.
    cleanup = list(report.get("cleanup", []))
    if mobile.get("cleanup_errors"):
        cleanup.append({"mobile_cleanup_error": "; ".join(mobile["cleanup_errors"])})
    owner = {"status": mobile["status"], "actual_device_api": report.get("actual_device_api", "UNKNOWN"),
             "cleanup": cleanup, "cleanup_error": report.get("cleanup_error")}
    actual = mobile.get("observed_browser", "UNKNOWN")
    for suite in suites:
        suite.properties.update(observed_api=owner["actual_device_api"], observed_browser=actual)
    basic, latest = suites
    if mobile["status"] == "PASS":
        basic.passed("actualAndroidChromeDomIndexedDbOfflineRestart")
    else:
        basic.failed("actualAndroidChromeDomIndexedDbOfflineRestart", mobile["status"] == "NOT_RUN")
    eligible = mobile.get("latest_stable", {}).get("status") == "PASS"
    if eligible and mobile["status"] == "PASS":
        latest.passed("latestMobileChromeSupport")
    elif eligible and mobile["status"] == "FAIL":
        latest.failed("latestMobileChromeSupport")
    else:
        latest.failed("latestMobileChromeSupport", True)
    latest_owner = dict(owner, status=owner["status"] if eligible else "NOT_RUN")
    # The per-run mobile report is finalized here; earlier helper report stays linked.
    raw_path = output / "mobile-browser-report.json"
    raw = json.loads(raw_path.read_text()) if raw_path.is_file() else dict(mobile)
    raw.update(owner_raw_report=str(output / "report.json"), owner_cleanup=cleanup,
               actual_device_api=owner["actual_device_api"])
    temporary = raw_path.with_suffix(".final.tmp")
    temporary.write_text(json.dumps(raw, ensure_ascii=False, indent=2))
    os.chmod(temporary, 0o600)
    temporary.replace(raw_path)
    basic.finish(owner)
    latest.finish(latest_owner)


def mobile_chrome_smoke(output, adb_argv, serial, fixture, environment, run, chrome_version):
    """Selected actual Android Chrome flows on this driver's fresh owned AVD."""
    run_id = output.name
    checkpoint = output / "mobile-checkpoint.json"
    path = output / "mobile-browser-report.json"
    report = {"status": "NOT_RUN", "run_id": run_id, "phases": [],
              "scope": "Actual mobile basic/restart/offline UI only; not latest-browser certification",
              "latest_stable": {"status": "NOT_RUN", "required": "158.0.8127.92",
                                "observed": chrome_version, "reason": "Separate required browser coverage; no old-browser substitution"}}
    api = urllib.parse.urlsplit(fixture["server"])
    if api.scheme != "http" or api.hostname != "127.0.0.1" or not api.port:
        raise RuntimeError("NOT_RUN: owned mobile fixture must use a loopback Ktor server")
    web_port = int(fixture["mobile_web_port"])
    if not 0 < web_port < 65536 or web_port == api.port:
        raise RuntimeError("Invalid fixed mobile web port")
    forwarded = None
    reversed_ports = []
    debug_configured = False

    def device(name, args, **kwargs):
        return run("mobile-" + name, adb_argv + ["-s", serial] + args, **kwargs)

    def launch():
        result = device("launch-chrome", ["shell", "am", "start", "-W", "-n",
                        "com.android.chrome/com.google.android.apps.chrome.Main",
                        "-a", "android.intent.action.VIEW", "-d", "about:blank"])
        if re.search(r"Error:|Exception|Status:\s*(?:timeout|error)", result, re.I):
            raise RuntimeError("NOT_RUN: owned Chrome activity could not launch")

    try:
        checkpoint.unlink(missing_ok=True)
        device("stop-native-app", ["shell", "am", "force-stop", "com.yeobaek.memo"])
        device("stop-chrome-initial", ["shell", "am", "force-stop", "com.android.chrome"])
        # Only this fresh owned AVD; never change an external device or user profile.
        device("debug-chrome", ["shell", "am", "set-debug-app", "--persistent", "com.android.chrome"])
        debug_configured = True
        device("first-run-flags", ["shell", "-T", "tee", "/data/local/tmp/chrome-command-line"],
               stdin="chrome --no-first-run --no-default-browser-check --disable-fre\n")
        for port in (web_port, api.port):
            device("reverse-" + str(port), ["reverse", "tcp:" + str(port), "tcp:" + str(port)])
            reversed_ports.append(port)
        forwarded = int(device("forward-devtools", ["forward", "tcp:0", "localabstract:chrome_devtools_remote"]).strip())
        if not 0 < forwarded < 65536:
            raise RuntimeError("Invalid owned Chrome forwarding port")
        try:
            launch()
        except RuntimeError as error:
            raise RuntimeError("NOT_RUN: owned Chrome launch failed") from error
        for phase in ("phase1", "phase2"):
            if phase == "phase2":
                if not checkpoint.is_file():
                    raise RuntimeError("Mobile phase1 did not create its private checkpoint")
                device("force-stop-between-phases", ["shell", "am", "force-stop", "com.android.chrome"])
                try:
                    launch()
                except RuntimeError as error:
                    raise RuntimeError("NOT_RUN: owned Chrome relaunch failed") from error
            phase_env = dict(environment, MEMO_MOBILE_OWNED="1", MEMO_MOBILE_PHASE=phase,
                             MEMO_MOBILE_RUN=run_id, MEMO_MOBILE_CHECKPOINT=str(checkpoint),
                             MEMO_MOBILE_CDP="http://127.0.0.1:" + str(forwarded),
                             MEMO_MOBILE_CHROME_VERSION=chrome_version,
                             MEMO_QA_WEB_PORT=str(web_port), MEMO_QA_SERVER=fixture["server"],
                             MEMO_QA_TOKEN=fixture["token"], MEMO_QA_ISOLATED="1")
            command_ok = True
            try:
                captured = run("mobile-browser-" + phase, ["node", "qa-tools/browser-check.mjs", "--mobile-product"],
                               timeout=360, env=phase_env)
            except RuntimeError:
                command_ok = False
                log = output / ("mobile-browser-" + phase + ".log")
                captured = log.read_text() if log.is_file() else ""
            try:
                result = json.loads(captured.strip().splitlines()[-1])
            except (ValueError, IndexError):
                raise RuntimeError("Mobile child returned no current phase result; inspect its raw log")
            if result.get("run_id") != run_id or result.get("phase") != phase:
                raise RuntimeError("Mobile phase result did not match its actual invocation")
            report["phases"].append(result)
            report["observed_browser"] = result.get("observed_browser", "UNKNOWN")
            if isinstance(result.get("latest_stable"), dict):
                report["latest_stable"] = result["latest_stable"]
            if result.get("status") != "PASS":
                prefix = "NOT_RUN: " if result.get("status") == "NOT_RUN" else ""
                raise RuntimeError(prefix + "Mobile " + phase + " did not pass; inspect " + result.get("evidence", "raw log"))
            if not command_ok:
                raise RuntimeError("Mobile process exited unsuccessfully despite a PASS payload")
        report["status"] = "PASS"
    except Exception as error:
        report["status"] = "NOT_RUN" if str(error).startswith("NOT_RUN:") else "FAIL"
        report["reason"] = str(error).replace(fixture["token"], "[REDACTED]")
    finally:
        cleanup_errors = []
        operations = [("stop-chrome-final", ["shell", "am", "force-stop", "com.android.chrome"]),
                      ("remove-first-run-flags", ["shell", "rm", "-f", "/data/local/tmp/chrome-command-line"])]
        if debug_configured:
            operations.append(("clear-debug-chrome", ["shell", "am", "clear-debug-app"]))
        if forwarded is not None:
            operations.append(("remove-forward", ["forward", "--remove", "tcp:" + str(forwarded)]))
        operations.extend(("remove-reverse-" + str(port), ["reverse", "--remove", "tcp:" + str(port)])
                          for port in reversed(reversed_ports))
        for name, args in operations:
            try:
                device(name, args)
            except Exception as error:
                cleanup_errors.append(str(error).replace(fixture["token"], "[REDACTED]"))
        if cleanup_errors:
            report["status"] = "FAIL"
        report["cleanup_errors"] = cleanup_errors
        checkpoint.unlink(missing_ok=True)
        checkpoint.with_name(checkpoint.name + ".tmp").unlink(missing_ok=True)
        path = output / "mobile-browser-report.json"
        temporary = path.with_suffix(".tmp")
        temporary.write_text(json.dumps(report, ensure_ascii=False, indent=2))
        os.chmod(temporary, 0o600)
        temporary.replace(path)
    return {"status": report["status"], "report": str(path),
            "observed_browser": report.get("observed_browser", "UNKNOWN"),
            "cleanup_errors": report.get("cleanup_errors", []),
            "latest_stable": report["latest_stable"]}



def android_smoke(fixture=None, required_api=None):
    """Build and drive instrumentation on a newly created, disposable AVD only."""
    output = ROOT / "verification" / "android" / uuid.uuid4().hex
    output.mkdir(parents=True)
    os.chmod(output, 0o700)
    report = {"status": "NOT_RUN", "checks": [], "cleanup": [],
              "scope": "Actual Android local UI/driver upgrade" + (" and real backend/vault/storage-failure journeys" if fixture else "; backend journey not requested"),
              "required_api": required_api}
    junit_cases = ["actualDriverPreservesDirtyDatabaseAcrossFailedAndSuccessfulUpgrade","createUnicodeMemo","reopenCancelAndDelete","connectAndCreateSyncedMemo","reopenAndUploadWithoutConnecting","sqliteFailureKeepsInputCopyAndLeaveCancelUntilRetry","recoveredInputSurvivesRestartAndDeleteSyncs"]
    if not fixture:
        junit_cases = junit_cases[:3]
    junit_name = "android-local" if not fixture else "android-api26" if required_api == 26 else "android"
    junit = ProtectionJUnit(junit_name, junit_cases, output)
    mobile_protection = new_mobile_protection(output) if fixture and required_api is None and "mobile_web_port" in fixture else None
    junit_active = "driverInfrastructure"
    environment = os.environ.copy()
    installed_sdk = Path(environment.get("ANDROID_HOME") or environment.get("ANDROID_SDK_ROOT")
                         or Path.home() / "Library/Android/sdk")
    abi = "arm64-v8a" if platform.machine().lower() in ("arm64", "aarch64") else "x86_64"
    # A project-local Play image alone must not shadow a usable native image
    # in the existing SDK, including when an exact minimum API is requested.
    sdk = next((candidate for candidate in dict.fromkeys((ANDROID_QA_SDK, installed_sdk))
                if any(image.parent.name != "google_apis_playstore"
                       and (required_api is None or api == required_api)
                       for api, image in installed_android_images(candidate, abi))), installed_sdk)
    environment.update(ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk))
    environment.update(ANDROID_AVD_HOME=str(output / "avds"),
                       ANDROID_USER_HOME=str(output / "android-home"),
                       ANDROID_EMULATOR_HOME=str(output / "emulator-home"))
    for key in ("ANDROID_AVD_HOME", "ANDROID_USER_HOME", "ANDROID_EMULATOR_HOME"):
        Path(environment[key]).mkdir()
    emulator = None
    emulator_log = None
    adb_server = None
    adb_log = None
    adb_argv = []

    def run(name, argv, timeout=180, stdin=None, env=None):
        if adb_server is not None and str(argv[0]) == str(adb) and adb_server.poll() is not None:
            raise RuntimeError("Owned ADB server exited; refusing automatic replacement")
        child = subprocess.Popen([str(item) for item in argv], cwd=ROOT, env=env or environment,
                                 stdin=subprocess.PIPE if stdin is not None else subprocess.DEVNULL,
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                                 start_new_session=True)
        try:
            captured, _ = child.communicate(input=stdin, timeout=timeout)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(child.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            captured, _ = child.communicate(timeout=15)
            if fixture:
                captured = captured.replace(fixture["token"], "[REDACTED]")
            (output / (name + ".log")).write_text(captured)
            raise RuntimeError(name + " timed out")
        if fixture:
            captured = captured.replace(fixture["token"], "[REDACTED]")
        (output / (name + ".log")).write_text(captured)
        report["checks"].append({"name": name, "exit_code": child.returncode})
        if child.returncode:
            raise RuntimeError(name + " failed")
        return captured

    def free_port():
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            return listener.getsockname()[1]

    try:
        avd_managers = sorted(sdk.glob("cmdline-tools/*/bin/avdmanager"))
        adb, emulator_binary = sdk / "platform-tools/adb", sdk / "emulator/emulator"
        if not avd_managers or not adb.is_file() or not emulator_binary.is_file():
            raise RuntimeError("NOT_RUN: Android command-line tools, adb and emulator are required")
        images = [item for item in installed_android_images(sdk, abi)
                  if item[1].parent.name != "google_apis_playstore"]
        report["installed_host_apis"] = sorted({api for api, _ in images})
        if required_api is not None:
            images = [item for item in images if item[0] == required_api]
        if not images:
            raise RuntimeError("NOT_RUN: no installed " + ("API" + str(required_api) if required_api is not None else "API26+") + " system image matching host ABI " + abi)
        prepare_font()
        # Native runs never silently fall back to the separately prepared Play image.
        image = max(images, key=lambda item: (item[0], str(item[1])))[1]
        package = ";".join(image.relative_to(sdk).parts)
        avd_name = "memo_qa_" + uuid.uuid4().hex
        if sdk == ANDROID_QA_SDK:
            # The installed avdmanager resolves its physical (global) SDK even
            # through a link. Configure only this fresh AVD with an absolute
            # project-local image path; the emulator validates it during boot.
            device = output / "device.avd"
            device.mkdir()
            (Path(environment["ANDROID_AVD_HOME"]) / (avd_name + ".ini")).write_text(
                "avd.ini.encoding=UTF-8\npath=" + str(device) + "\ntarget=" + image.parents[1].name + "\n")
            values = {"AvdId": avd_name, "avd.ini.encoding": "UTF-8", "abi.type": abi,
                "hw.cpu.arch": "arm64" if abi == "arm64-v8a" else "x86_64", "hw.cpu.ncore": "2",
                "hw.ramSize": "2048", "hw.keyboard": "yes", "hw.gpu.enabled": "yes", "hw.gpu.mode": "swiftshader",
                "hw.lcd.width": "1080", "hw.lcd.height": "1920", "hw.lcd.density": "420",
                "disk.dataPartition.size": "2147483648", "image.sysdir.1": str(image) + os.sep,
                "tag.id": image.parent.name, "tag.display": image.parent.name, "showDeviceFrame": "no"}
            (device / "config.ini").write_text("\n".join(key + "=" + value for key, value in values.items()) + "\n")
            report["checks"].append({"name": "avd-create", "result": "CONFIG_PREPARED", "method": "owned absolute image configuration"})
        else:
            run("avd-create", [avd_managers[-1], "create", "avd", "--name", avd_name,
                              "--package", package, "--path", output / "device.avd"], stdin="no\n")
        # Select an unused console/ADB pair. Never attach to a pre-existing emulator.
        console_port = None
        for candidate in range(5554, 5682, 2):
            sockets = []
            try:
                for number in (candidate, candidate + 1):
                    listener = socket.socket()
                    sockets.append(listener)
                    listener.bind(("127.0.0.1", number))
                console_port = candidate
                break
            except OSError:
                pass
            finally:
                for listener in sockets:
                    listener.close()
        if console_port is None:
            raise RuntimeError("NOT_RUN: no available owned emulator port pair")
        adb_port = free_port()
        adb_argv = [str(adb), "-P", str(adb_port)]
        environment["ADB_SERVER_SOCKET"] = "tcp:127.0.0.1:" + str(adb_port)
        environment["ANDROID_ADB_SERVER_PORT"] = str(adb_port)
        adb_log = (output / "owned-adb-server.log").open("w")
        adb_server = subprocess.Popen([str(adb), "-L", "tcp:" + str(adb_port), "server", "nodaemon"],
            cwd=ROOT, env=environment, stdout=adb_log, stderr=subprocess.STDOUT, start_new_session=True)
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            if adb_server.poll() is not None:
                raise RuntimeError("Owned ADB server exited before readiness")
            try:
                with socket.create_connection(("127.0.0.1", adb_port), timeout=0.5):
                    break
            except OSError:
                time.sleep(0.1)
        else:
            raise RuntimeError("Owned ADB server readiness timeout")
        emulator_log = (output / "emulator.log").open("w")
        emulator = subprocess.Popen([str(emulator_binary), "-avd", avd_name, "-port", str(console_port),
            "-no-window", "-no-audio", "-no-snapshot", "-no-boot-anim", "-gpu", "swiftshader"],
            cwd=ROOT, env=environment, stdout=emulator_log, stderr=subprocess.STDOUT, start_new_session=True)
        serial = "127.0.0.1:" + str(console_port + 1)
        report["owned_device"] = {"avd": avd_name, "serial": serial, "api": image.parents[1].name,
                                  "emulator_pid": emulator.pid, "adb_server_port": adb_port}
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            if emulator.poll() is not None:
                raise RuntimeError("Owned emulator exited before boot")
            if adb_server.poll() is not None:
                raise RuntimeError("Owned ADB server exited during boot")
            try:
                subprocess.run(adb_argv + ["connect", serial], env=environment,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10)
                boot = subprocess.run(adb_argv + ["-s", serial, "shell", "getprop", "sys.boot_completed"],
                                      env=environment, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                      timeout=10, text=True)
            except subprocess.TimeoutExpired:
                continue
            if boot.returncode == 0 and boot.stdout.strip() == "1":
                break
            time.sleep(2)
        else:
            raise RuntimeError("Owned emulator boot timeout")
        run("wake-owned-device", adb_argv + ["-s", serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP"])
        run("dismiss-owned-keyguard", adb_argv + ["-s", serial, "shell", "wm", "dismiss-keyguard"])
        actual_api = run("actual-device-api", adb_argv + ["-s", serial, "shell", "getprop", "ro.build.version.sdk"]).strip()
        expected_api = image.parents[1].name.removeprefix("android-")
        if actual_api != expected_api:
            raise RuntimeError("Booted Android API differs from selected image")
        report["actual_device_api"] = int(actual_api)
        try:
            package = run("mobile-chrome-package", adb_argv + ["-s", serial, "shell", "dumpsys", "package", "com.android.chrome"])
            version = re.search(r"\bversionName=([^\s]+)", package)
            report["mobile_chrome"] = {"status": "AVAILABLE_NOT_TESTED", "package": "com.android.chrome", "version": version.group(1)} if version else {
                "status": "NOT_RUN", "reason": "Chrome package/version not found on owned emulator"}
        except RuntimeError as error:
            report["mobile_chrome"] = {"status": "UNKNOWN", "reason": str(error)}
        run("build-apks", ["sh", "gradlew", ":androidApp:assembleDebug", ":androidApp:assembleDebugAndroidTest"], timeout=1200)
        app_apk = ROOT / "androidApp/build/outputs/apk/debug/androidApp-debug.apk"
        test_apk = ROOT / "androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk"
        run("install-app", adb_argv + ["-s", serial, "install", str(app_apk)])
        run("install-tests", adb_argv + ["-s", serial, "install", "-t", str(test_apk)])
        junit_active = "actualDriverPreservesDirtyDatabaseAcrossFailedAndSuccessfulUpgrade"
        upgraded = run("native-driver-upgrade", adb_argv + ["-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class",
            "com.yeobaek.memo.DatabaseUpgradeTest", "com.yeobaek.memo.test/androidx.test.runner.AndroidJUnitRunner"], timeout=180)
        if not re.search(r"OK\s*\(1 test\)", upgraded) or "FAILURES" in upgraded:
            raise RuntimeError("Actual Android driver upgrade test failed")
        report["native_dirty_upgrade_failure_preservation_retry"] = "PASS"
        junit.passed(junit_active)
        junit_active = "driverInfrastructure"
        # Only this just-created disposable emulator/app is reset, before any connection is stored.
        run("reset-owned-migration-fixture", adb_argv + ["-s", serial, "shell", "pm", "clear", "com.yeobaek.memo"])
        synced_note_id = None
        phases = ["createUnicodeMemo", "reopenCancelAndDelete"]
        if fixture:
            phases += ["connectAndCreateSyncedMemo", "reopenAndUploadWithoutConnecting",
                       "sqliteFailureKeepsInputCopyAndLeaveCancelUntilRetry", "recoveredInputSurvivesRestartAndDeleteSyncs"]
        for phase in phases:
            junit_active = "driverInfrastructure"
            run("force-stop-" + phase, adb_argv + ["-s", serial, "shell", "am", "force-stop", "com.yeobaek.memo"])
            if phase == "connectAndCreateSyncedMemo":
                value = {"server": fixture["server"].replace("127.0.0.1", "10.0.2.2"), "token": fixture["token"]}
                run("prepare-private-fixture-directory", adb_argv + ["-s", serial, "shell", "-T", "run-as", "com.yeobaek.memo", "mkdir", "-p", "files"])
                payload = json.dumps(value)
                run("write-private-test-fixture", adb_argv + ["-s", serial, "shell", "-T", "run-as", "com.yeobaek.memo", "tee", "files/memo-qa.json"], stdin=payload)
                size = run("check-private-test-fixture", adb_argv + ["-s", serial, "shell", "run-as", "com.yeobaek.memo", "wc", "-c", "files/memo-qa.json"])
                if not size.strip().startswith(str(len(payload.encode())) + " "):
                    raise RuntimeError("Private Android fixture byte count mismatch")
            junit_active = phase
            result = run(phase, adb_argv + ["-s", serial, "shell", "am", "instrument", "-w", "-r",
                "-e", "class", "com.yeobaek.memo.MemoSmokeTest#" + phase,
                "com.yeobaek.memo.test/androidx.test.runner.AndroidJUnitRunner"], timeout=180)
            if not re.search(r"OK\s*\(1 test\)", result) or re.search(r"FAILURES|INSTRUMENTATION_FAILED|Process crashed", result):
                raise RuntimeError(phase + " instrumentation did not report one passing test")
            if phase == "connectAndCreateSyncedMemo":
                note = observe_fixture(fixture, "Android 실제 서버·Keystore 검증", "첫째 줄 한글\n두 번째 줄 café 日本語 📝\n오프라인 저장 확인")
                synced_note_id = note["id"]
                report["native_fixture_note_id"] = synced_note_id
                remote_fixture_edit(fixture, note, "다른 클라이언트에서 내려온 본문 👋")
                report["native_initial_upload"] = "PASS"
            elif phase == "reopenAndUploadWithoutConnecting":
                observe_fixture(fixture, "Android 실제 서버·Keystore 검증", "토큰 재입력 없이 재시작 후 업로드 👋", note_id=synced_note_id)
                report["native_download_restart_vault_upload"] = "PASS"
            elif phase == "sqliteFailureKeepsInputCopyAndLeaveCancelUntilRetry":
                observe_fixture(fixture, "Android 실제 서버·Keystore 검증", "DB 쓰기 실패 후 복사·이탈 취소·재시도 복구 👋", note_id=synced_note_id)
                report["sqlite_failure_copy_cancel_retry"] = "PASS"
            elif phase == "recoveredInputSurvivesRestartAndDeleteSyncs":
                observe_fixture(fixture, "Android 실제 서버·Keystore 검증", deleted=True, note_id=synced_note_id)
                report["native_delete_and_recovered_restart"] = "PASS"
            # Mark only after instrumentation parser and phase host assertions pass.
            junit.passed(phase)
            junit_active = "driverInfrastructure"
        if fixture and required_api is None and "mobile_web_port" in fixture:
            chrome = report.get("mobile_chrome", {})
            if chrome.get("version"):
                report["mobile_browser"] = mobile_chrome_smoke(output, adb_argv, serial, fixture, environment, run, chrome["version"])
            else:
                report["mobile_browser"] = {"status": "NOT_RUN", "reason": "Chrome package unavailable on this owned AVD"}
        run("pull-captures", adb_argv + ["-s", serial, "pull", "/sdcard/Android/data/com.yeobaek.memo/files/qa", str(output / "captures")])
        for name in ("01-unicode-saved.png", "02-restarted-content.png", "03-delete-confirmation.png", "04-deleted-empty-list.png"):
            matches = list((output / "captures").rglob(name))
            if len(matches) != 1:
                raise RuntimeError("Missing or duplicate device capture: " + name)
            header = matches[0].read_bytes()[:24]
            if len(header) != 24 or header[:8] != b"\x89PNG\r\n\x1a\n" or header[12:16] != b"IHDR" or not all(int.from_bytes(header[index:index+4], "big") > 0 for index in (16, 20)):
                raise RuntimeError("Invalid device PNG: " + name)
        report["status"] = "PASS"
    except Exception as error:
        report["status"] = "NOT_RUN" if str(error).startswith("NOT_RUN:") else "FAIL"
        report["reason"] = str(error)
        junit.failed(junit_active, report["status"] == "NOT_RUN")
    finally:
        def stop_owned(child, label):
            if child is None:
                return True
            try:
                try:
                    os.killpg(child.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
                try:
                    child.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    os.killpg(child.pid, signal.SIGKILL)
                    child.wait(timeout=10)
                try:
                    os.killpg(child.pid, 0)
                except ProcessLookupError:
                    stopped = True
                else:
                    os.killpg(child.pid, signal.SIGKILL)
                    stopped = False
                    deadline = time.monotonic() + 10
                    while time.monotonic() < deadline:
                        try:
                            os.killpg(child.pid, 0)
                        except ProcessLookupError:
                            stopped = True
                            break
                        time.sleep(0.1)
                report["cleanup"].append({"resource": label, "process_group_stopped": stopped})
                if not stopped:
                    report["status"] = "FAIL"
                return stopped
            except Exception as error:
                report["status"] = "FAIL"
                report["cleanup"].append({"resource": label, "error": str(error)})
                return False
        emulator_stopped = stop_owned(emulator, "emulator")
        adb_stopped = stop_owned(adb_server, "adb-server")
        for stream in (emulator_log, adb_log):
            try:
                if stream is not None:
                    stream.close()
            except Exception as error:
                report["status"] = "FAIL"
                report["cleanup"].append({"log_close_error": str(error)})
        if emulator_stopped and adb_stopped:
            for name in ("device.avd", "avds", "android-home", "emulator-home"):
                try:
                    path = output / name
                    if path.is_dir():
                        shutil.rmtree(path)
                except Exception as error:
                    report["status"] = "FAIL"
                    report["cleanup"].append({"owned_path": str(path), "error": str(error)})
        (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
        junit.finish(report)
        if mobile_protection is not None:
            finish_mobile_protection(mobile_protection, report, output)
    return {"status": report["status"], "report": str(output / "report.json"),
            "mobile_browser": report.get("mobile_browser", {"status": "NOT_RUN", "reason": "Mobile browser flow not requested"})}


def ios_ui_smoke(fixture=None, required_major=None):
    """Real XCUITest on a fresh, owned iPhone simulator; retain its xcresult."""
    output = ROOT / "verification" / "ios" / uuid.uuid4().hex
    output.mkdir(parents=True)
    os.chmod(output, 0o700)
    report = {"status": "NOT_RUN", "checks": [], "cleanup": [],
              "scope": "Actual iOS local UI" + (" and real backend/Keychain/storage/driver-upgrade journeys" if fixture else "; backend journey not requested"),
              "required_major": required_major}
    junit_cases = ["testUnicodePersistenceAndDelete","testServerVaultAndStorageRecovery"]
    if not fixture:
        junit_cases = junit_cases[:1]
    junit = ProtectionJUnit("ios16" if required_major == 16 else "ios", junit_cases, output)
    junit_active = "driverInfrastructure"
    name = "memo-qa-" + uuid.uuid4().hex
    device_id = None
    create_attempted = False

    def run(label, argv, timeout=180):
        child = subprocess.Popen(argv, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                 text=True, start_new_session=True)
        try:
            captured, _ = child.communicate(timeout=timeout)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(child.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            try:
                captured, _ = child.communicate(timeout=15)
            except subprocess.TimeoutExpired:
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                captured, _ = child.communicate(timeout=15)
            stopped = False
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline:
                try:
                    os.killpg(child.pid, 0)
                except ProcessLookupError:
                    stopped = True
                    break
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    stopped = True
                    break
                time.sleep(0.1)
            report["cleanup"].append({"timed_out_command": label, "owned_process_group_stopped": stopped})
            if fixture:
                captured = captured.replace(fixture["token"], "[REDACTED]")
            (output / (label + ".log")).write_text(captured)
            raise RuntimeError(label + (" timeout" if stopped else " timeout; process-group cleanup unconfirmed"))
        if fixture:
            captured = captured.replace(fixture["token"], "[REDACTED]")
        (output / (label + ".log")).write_text(captured)
        report["checks"].append({"name": label, "exit_code": child.returncode})
        if child.returncode:
            raise RuntimeError(label + " failed")
        return captured

    try:
        if sys.platform != "darwin" or not shutil.which("xcrun") or not shutil.which("xcodebuild"):
            raise RuntimeError("NOT_RUN: Xcode and macOS are required")
        # Only settle disposable devices proved by this driver's unfinished logs.
        unfinished = [proof for proof in output.parent.glob("*/create-owned-device.log")
                      if not (proof.parent / "report.json").exists() and proof.parent != output]
        if unfinished:
            listed = json.loads(run("previous-owned-device-list", ["xcrun", "simctl", "list", "devices", "--json"]))
            devices = {item["udid"].lower(): item for group in listed["devices"].values() for item in group}
            active = subprocess.run(["ps", "-axo", "pid,args"], text=True, stdout=subprocess.PIPE,
                                    stderr=subprocess.PIPE, timeout=15)
            if active.returncode:
                raise RuntimeError("Cannot verify interrupted native worker ownership")
            for proof in unfinished:
                recorded = proof.read_text().strip()
                if not re.fullmatch(r"[0-9A-Fa-f-]{36}", recorded):
                    raise RuntimeError("Invalid recorded disposable simulator identity")
                device = devices.get(recorded.lower())
                if device:
                    if not re.fullmatch(r"memo-qa-[0-9a-f]{32}", device["name"]):
                        raise RuntimeError("Recorded simulator ownership name mismatch")
                    if any("xcodebuild" in line and (recorded.lower() in line.lower() or str(proof.parent) in line)
                           for line in active.stdout.splitlines()):
                        report["cleanup"].append({"interrupted_simulator_retained_for_active_worker": recorded})
                        continue
                    if device["state"] == "Booted":
                        run("shutdown-interrupted-owned-device", ["xcrun", "simctl", "shutdown", recorded])
                    run("delete-interrupted-owned-device", ["xcrun", "simctl", "delete", recorded])
                (proof.parent / "private-fixture.json").unlink(missing_ok=True)
                report["cleanup"].append({"interrupted_owned_simulator_settled": recorded})
        runtimes = json.loads(run("runtimes", ["xcrun", "simctl", "list", "runtimes", "--json"]))["runtimes"]
        available = [item for item in runtimes if item.get("isAvailable") and ".iOS-" in item.get("identifier", "")
                     and int(item.get("version", "0").split(".")[0]) >= 16]
        report["available_ios_versions"] = [item["version"] for item in available]
        if required_major is not None:
            available = [item for item in available if int(item["version"].split(".")[0]) == required_major]
        if not available:
            raise RuntimeError("NOT_RUN: no installed available iOS" + (str(required_major) if required_major is not None else "16+") + " simulator runtime")
        types = json.loads(run("device-types", ["xcrun", "simctl", "list", "devicetypes", "--json"]))["devicetypes"]
        known = {item["identifier"] for item in types}
        runtime, selected = None, None
        for candidate in sorted(available, key=lambda item: (tuple(int(part) for part in item["version"].split(".")), len(item.get("supportedDeviceTypes", []))), reverse=True):
            compatible = [item for item in candidate.get("supportedDeviceTypes", [])
                          if item.get("productFamily") == "iPhone" and item["identifier"] in known]
            if compatible:
                preferred = ["com.apple.CoreSimulator.SimDeviceType.iPhone-" + suffix for suffix in ("16", "15", "14")]
                selected = next((identifier for identifier in preferred if any(item["identifier"] == identifier for item in compatible)), compatible[0]["identifier"])
                runtime = candidate
                break
        if selected is None:
            raise RuntimeError("NOT_RUN: no iPhone profile confirmed compatible by an installed runtime")
        create_attempted = True
        created = run("create-owned-device", ["xcrun", "simctl", "create", name, selected, runtime["identifier"]])
        device_id = str(uuid.UUID(created.strip()))
        report["owned_device"] = {"name": name, "id": device_id, "runtime": runtime["identifier"]}
        run("boot", ["xcrun", "simctl", "boot", device_id])
        run("boot-ready", ["xcrun", "simctl", "bootstatus", device_id, "-b"], timeout=240)
        junit_active = "testUnicodePersistenceAndDelete"
        result_bundle = output / "UI.xcresult"
        captured = run("xcuitest", ["xcodebuild", "-project", "iosApp/iosApp.xcodeproj", "-scheme", "iosApp",
            "-configuration", "Debug", "-destination", "platform=iOS Simulator,id=" + device_id.upper(),
            "-parallel-testing-enabled", "NO",
            "-derivedDataPath", str(output / "DerivedData"), "-resultBundlePath", str(result_bundle),
            "-only-testing:MemoUITests/MemoSmokeTests/testUnicodePersistenceAndDelete",
            "CODE_SIGNING_ALLOWED=YES", "CODE_SIGN_IDENTITY=-", "test"], timeout=1800)
        if "** TEST SUCCEEDED **" not in captured or not re.search(r"Executed 1 test, with 0 failures", captured):
            raise RuntimeError("XCUITest must execute its one UI test successfully")
        run("export-captures", ["xcrun", "xcresulttool", "export", "attachments", "--path", str(result_bundle),
            "--output-path", str(output / "captures")])
        captures = list((output / "captures").rglob("*.png"))
        if len(captures) < 4:
            raise RuntimeError("Actual XCUITest screenshot attachments are missing")
        report["captures"] = [str(path.relative_to(output)) for path in captures]
        junit.passed("testUnicodePersistenceAndDelete")
        junit_active = "driverInfrastructure"
        if fixture:
            junit_active = "testServerVaultAndStorageRecovery"
            ios_backend_probe(output, device_id, fixture, run, report)
            # Native parser, API/SQLite monitor and capture export all completed.
            junit.passed("testServerVaultAndStorageRecovery")
            junit_active = "driverInfrastructure"
        report["status"] = "PASS"
    except Exception as error:
        report["status"] = "NOT_RUN" if str(error).startswith("NOT_RUN:") else "FAIL"
        report["reason"] = str(error)
        junit.failed(junit_active, report["status"] == "NOT_RUN")
        result_bundle = output / "UI.xcresult"
        if result_bundle.is_dir():
            try:
                run("export-failure-diagnostics", ["xcrun", "xcresulttool", "export", "diagnostics",
                    "--path", str(result_bundle), "--output-path", str(output / "diagnostics")])
                report["diagnostics"] = str(output / "diagnostics")
                run("export-failure-captures", ["xcrun", "xcresulttool", "export", "attachments",
                    "--path", str(result_bundle), "--output-path", str(output / "failure-captures")])
                report["failure_captures"] = str(output / "failure-captures")
            except Exception as diagnostic_error:
                report["diagnostics_error"] = str(diagnostic_error)
    finally:
        if create_attempted:
            try:
                # The unique creation name also recovers creation that completed after a CLI timeout.
                listing = json.loads(run("cleanup-list", ["xcrun", "simctl", "list", "devices", "--json"]))
                owned = [item for group in listing["devices"].values() for item in group if item.get("name") == name]
                if len(owned) > 1 or (device_id and any(item["udid"].lower() != device_id for item in owned)):
                    raise RuntimeError("Owned simulator identity mismatch; refusing cleanup")
                for item in owned:
                    if item.get("state") == "Booted":
                        run("shutdown-owned-device", ["xcrun", "simctl", "shutdown", item["udid"]])
                    run("delete-owned-device", ["xcrun", "simctl", "delete", item["udid"]])
                    report["cleanup"].append({"owned_simulator_deleted": item["udid"]})
            except Exception as error:
                report["status"] = "FAIL"
                report["cleanup_error"] = str(error)
        (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
        junit.finish(report)
    return {"status": report["status"], "report": str(output / "report.json")}


def ios_backend_probe(output, device_id, fixture, run, report):
    """A second real UI test uses private runner config and host-side API/SQLite observations."""
    control = output / "native-control"
    control.mkdir(mode=0o700)
    config = output / "private-fixture.json"
    stopped = threading.Event()
    failures = []
    container = Path(run("owned-migration-container", ["xcrun", "simctl", "get_app_container", device_id, "com.yeobaek.memo", "data"]).strip()).resolve()
    if device_id.lower() not in str(container).lower():
        raise RuntimeError("Owned simulator container identity mismatch")
    matches = list(container.rglob("yeobaek.db"))
    if len(matches) != 1:
        raise RuntimeError("Expected one fresh owned native database")
    database_path = matches[0]
    terminated = subprocess.run(["xcrun", "simctl", "terminate", device_id, "com.yeobaek.memo"],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=30)
    if terminated.returncode and "not running" not in terminated.stdout.lower() and "found nothing to terminate" not in terminated.stdout.lower():
        raise RuntimeError("Could not stop owned app before migration fixture")

    def raw_state(database):
        return [database.execute(sql).fetchall() for sql in (
            "SELECT type,name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type,name",
            "SELECT * FROM local_note ORDER BY id", "SELECT * FROM pending_mutation ORDER BY sequence_number",
            "SELECT * FROM sync_meta", "PRAGMA user_version")]

    with sqlite3.connect(str(database_path), timeout=30) as database:
        if database.execute("SELECT COUNT(*) FROM local_note").fetchone()[0] or database.execute("SELECT COUNT(*) FROM pending_mutation").fetchone()[0]:
            raise RuntimeError("Native migration fixture requires the empty owned CRUD database")
        database.execute("PRAGMA foreign_keys=OFF")
        for table in ("pending_mutation", "local_note", "sync_meta"):
            database.execute("DROP TABLE " + table)
        sql = (ROOT / "composeApp/src/androidUnitTest/resources/memo-v1.sql").read_text()
        for statement in filter(None, (item.strip() for item in sql.split(';'))):
            database.execute(statement)
        database.execute("ALTER TABLE sync_meta ADD COLUMN generation INTEGER NOT NULL DEFAULT 17")
        database.commit()
        before_failed_upgrade = raw_state(database)
    database.close()

    def wait_marker(name):
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline:
            if stopped.is_set():
                raise RuntimeError("Native fixture stopped before " + name)
            if (control / name).is_file():
                return
            time.sleep(0.1)
        raise RuntimeError("Native fixture phase timed out: " + name)

    def signal_marker(name):
        (control / name).write_text("")

    def observed_input(name, original, insertion):
        observed = json.loads((control / name).read_text())
        value = observed.get("body")
        if not isinstance(value, str) or insertion in original or value.count(insertion) != 1 or value.replace(insertion, "") != original:
            raise RuntimeError("UI insertion expectation did not preserve the exact original")
        return value

    def monitor():
        database = None
        try:
            title = "iOS 실제 서버·Keychain 검증"
            wait_marker("migration-failed")
            # Xcode may relocate the data container when installing the test
            # build. Resolve it again after the runner has launched the app.
            current_container = Path(run("native-current-container", ["xcrun", "simctl", "get_app_container", device_id, "com.yeobaek.memo", "data"]).strip()).resolve()
            if device_id.lower() not in str(current_container).lower():
                raise RuntimeError("Owned native container identity changed unexpectedly")
            current_databases = list(current_container.rglob("yeobaek.db"))
            if len(current_databases) != 1:
                raise RuntimeError("Expected one relocated owned native database")
            database = sqlite3.connect(str(current_databases[0]), timeout=30)
            if raw_state(database) != before_failed_upgrade:
                raise RuntimeError("Native migration failure changed legacy schema or dirty data")
            database.execute("ALTER TABLE sync_meta DROP COLUMN generation")
            database.commit()
            signal_marker("migration-repaired")
            wait_marker("migration-open")
            if database.execute("PRAGMA user_version").fetchone() != (2,) or database.execute("SELECT cursor,next_sequence,generation FROM sync_meta").fetchone() != (4, 2, 0):
                raise RuntimeError("Actual native driver upgrade did not preserve cursor/sequence")
            if database.execute("SELECT body,local_version,dirty FROM local_note").fetchone() != ("dirty 본문 👋", 7, 1):
                raise RuntimeError("Actual native upgrade changed dirty content")
            if database.execute("SELECT op_id,base_revision,attempted FROM pending_mutation").fetchone() != ("00000000-0000-4000-8000-000000000002", 4, 1):
                raise RuntimeError("Actual native upgrade changed uncertain operation identity")
            report["native_dirty_upgrade_failure_preservation_retry"] = "PASS"
            signal_marker("migration-verified")
            wait_marker("migration-cleanup")
            database.execute("DELETE FROM pending_mutation")
            database.execute("DELETE FROM local_note")
            database.execute("UPDATE sync_meta SET cursor=0,next_sequence=1,generation=0")
            database.commit()
            database.close()
            database = None
            signal_marker("migration-cleaned")
            wait_marker("clipboard-requested")
            verified = subprocess.run(["xcrun", "simctl", "pbpaste", device_id], text=True,
                                      stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=20)
            if verified.returncode != 0 or verified.stdout != fixture["token"]:
                raise RuntimeError("Owned simulator clipboard preparation did not round-trip")
            signal_marker("clipboard-ready")
            wait_marker("connected")
            report["native_token_entry"] = "manual UI after system paste denied" if (control / "manual-token-entry").is_file() else "system paste UI"
            first = observe_fixture(fixture, title, "iOS 실제 서버 첫 업로드 👋")
            report["native_fixture_note_id"] = first["id"]
            report["native_initial_upload"] = "PASS"
            remote_body = "다른 클라이언트에서 내려온 본문 👋"
            remote_fixture_edit(fixture, first, remote_body)
            signal_marker("remote-ready")
            wait_marker("restart-edited")
            restarted_body = observed_input("restart-input.json", remote_body, restart_marker)
            observe_fixture(fixture, title, restarted_body, note_id=first["id"])
            report["native_download_restart_vault_upload"] = "PASS"
            container = Path(run("owned-app-container", ["xcrun", "simctl", "get_app_container", device_id, "com.yeobaek.memo", "data"]).strip()).resolve()
            if device_id.lower() not in str(container).lower():
                raise RuntimeError("Owned simulator container identity mismatch")
            matches = list(container.rglob("yeobaek.db"))
            if len(matches) != 1:
                raise RuntimeError("Expected one owned application SQLite database")
            database = sqlite3.connect(str(matches[0]), timeout=30)
            if database.execute("SELECT body,deleted FROM local_note WHERE id=?", (first["id"],)).fetchone() != (restarted_body, 0):
                raise RuntimeError("Expected the active native fixture note before write failure injection")
            for action in ("INSERT", "UPDATE"):
                database.execute("CREATE TRIGGER qa_fail_" + action.lower() + " BEFORE " + action + " ON local_note BEGIN SELECT RAISE(ABORT, 'qa injected durable write failure'); END")
            database.commit()
            signal_marker("fault-ready")
            wait_marker("copy-requested")
            recovered_body = observed_input("recovery-input.json", restarted_body, recovery_marker)
            expected_copy = title + "\n\n" + recovered_body
            clipboard_deadline = time.monotonic() + 10
            while True:
                clipboard = subprocess.run(["xcrun", "simctl", "pbpaste", device_id], text=True,
                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=20)
                if clipboard.returncode == 0 and clipboard.stdout == expected_copy:
                    break
                if time.monotonic() >= clipboard_deadline:
                    break
                time.sleep(0.1)
            report["native_copy_observation"] = {
                "matches": clipboard.returncode == 0 and clipboard.stdout == expected_copy,
                "actual_characters": len(clipboard.stdout), "expected_characters": len(expected_copy),
                "actual_sha256": hashlib.sha256(clipboard.stdout.encode()).hexdigest(),
                "expected_sha256": hashlib.sha256(expected_copy.encode()).hexdigest(),
            }
            if not report["native_copy_observation"]["matches"]:
                raise RuntimeError("Owned simulator clipboard did not preserve failed input")
            signal_marker("copy-verified")
            wait_marker("fault-observed")
            value = database.execute("SELECT body,deleted FROM local_note WHERE id=?", (first["id"],)).fetchone()
            if value != (restarted_body, 0):
                raise RuntimeError("Failed write changed the durable original")
            observe_fixture(fixture, title, restarted_body, note_id=first["id"])
            database.execute("DROP TRIGGER qa_fail_insert")
            database.execute("DROP TRIGGER qa_fail_update")
            database.commit()
            signal_marker("fault-cleared")
            wait_marker("retry-saved")
            observe_fixture(fixture, title, recovered_body, note_id=first["id"])
            signal_marker("retry-verified")
            wait_marker("deleted")
            observe_fixture(fixture, title, deleted=True, note_id=first["id"])
            signal_marker("delete-verified")
            report["native_server_sync_keychain_restart_storage_recovery"] = "PASS"
        except Exception as error:
            failures.append(str(error).replace(fixture["token"], "[REDACTED]"))
            signal_marker("failed")
        finally:
            if database is not None:
                try:
                    database.execute("DROP TRIGGER IF EXISTS qa_fail_insert")
                    database.execute("DROP TRIGGER IF EXISTS qa_fail_update")
                    database.commit()
                finally:
                    database.close()

    thread = None
    native_result = output / "NativeSync.xcresult"
    restart_marker = " · 재시작 입력 👋 [" + uuid.uuid4().hex + "]"
    recovery_marker = " · 저장 실패 보존 👋 [" + uuid.uuid4().hex + "]"
    try:
        config.write_text(json.dumps(dict(fixture, control=str(control), restartMarker=restart_marker, recoveryMarker=recovery_marker)))
        os.chmod(config, 0o600)
        common = ["xcodebuild", "-project", "iosApp/iosApp.xcodeproj", "-scheme", "iosApp", "-configuration", "Debug",
                  "-destination", "platform=iOS Simulator,id=" + device_id.upper(),
                  "-derivedDataPath", str(output / "DerivedData"), "CODE_SIGNING_ALLOWED=YES", "CODE_SIGN_IDENTITY=-"]
        run("build-for-native-fixture", common + ["build-for-testing"], timeout=1200)
        native_apps = list((output / "DerivedData/Build/Products/Debug-iphonesimulator").glob("Yeobaek.app"))
        if len(native_apps) != 1:
            raise RuntimeError("Expected one signed simulator application")
        run("native-app-signature", ["codesign", "--verify", "--strict", str(native_apps[0])])
        run("native-app-entitlements", ["codesign", "-d", "--entitlements", ":-", str(native_apps[0])])
        candidates = list((output / "DerivedData/Build/Products").glob("*.xctestrun"))
        if len(candidates) != 1:
            raise RuntimeError("Expected one owned xctestrun configuration")
        settings = plistlib.loads(candidates[0].read_bytes())
        updated = []

        def configure(value):
            if isinstance(value, dict):
                if "TestBundlePath" in value:
                    value.setdefault("EnvironmentVariables", {})["MEMO_QA_FIXTURE"] = str(config)
                    updated.append(True)
                for item in list(value.values()):
                    configure(item)
            elif isinstance(value, list):
                for item in value:
                    configure(item)
        configure(settings)
        if not updated:
            raise RuntimeError("No test runner environment found")
        runner = candidates[0].with_name("MemoPrivateFixture.xctestrun")
        runner.write_bytes(plistlib.dumps(settings))
        thread = threading.Thread(target=monitor, daemon=True)
        thread.start()
        captured = run("native-server-vault-storage-ui", ["xcodebuild", "-xctestrun", str(runner),
            "-destination", "platform=iOS Simulator,id=" + device_id.upper(), "-parallel-testing-enabled", "NO",
            "-resultBundlePath", str(native_result),
            "-only-testing:MemoUITests/MemoSmokeTests/testServerVaultAndStorageRecovery", "test-without-building"], timeout=1800)
        if "** TEST EXECUTE SUCCEEDED **" not in captured or not re.search(r"Executed 1 test, with 0 failures", captured):
            raise RuntimeError("Native backend XCUITest did not execute successfully")
        thread.join(timeout=15)
        if thread.is_alive() or failures or report.get("native_server_sync_keychain_restart_storage_recovery") != "PASS":
            raise RuntimeError("Native backend host observations incomplete: " + "; ".join(failures))
        run("export-native-captures", ["xcrun", "xcresulttool", "export", "attachments", "--path", str(native_result),
                                      "--output-path", str(output / "native-captures")])
    except Exception:
        try:
            run("native-clipboard-metadata", ["xcrun", "simctl", "spawn", device_id, "log", "show", "--last", "5m", "--style", "compact", "--predicate", 'eventMessage BEGINSWITH "MemoClipboard "'])
        except Exception as diagnostic_error:
            report["native_clipboard_diagnostic_error"] = str(diagnostic_error)
        if native_result.is_dir():
            try:
                run("export-native-failure-diagnostics", ["xcrun", "xcresulttool", "export", "diagnostics", "--path", str(native_result),
                    "--output-path", str(output / "native-diagnostics")])
                run("export-native-failure-captures", ["xcrun", "xcresulttool", "export", "attachments", "--path", str(native_result),
                    "--output-path", str(output / "native-failure-captures")])
            except Exception as capture_error:
                report["native_failure_capture_error"] = str(capture_error)
        raise
    finally:
        stopped.set()
        if thread is not None:
            thread.join(timeout=15)
        subprocess.run(["xcrun", "simctl", "pbcopy", device_id], input="", text=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20)
        config.unlink(missing_ok=True)
        if failures:
            report["native_probe_errors"] = failures


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["bootstrap", "android-smoke", "integration-smoke", "fixture-database", "fixture-web"])
    parser.add_argument("--web-origin")
    args = parser.parse_args()
    if args.action == "bootstrap":
        bootstrap()
    elif args.action == "integration-smoke":
        integration_smoke()
    elif args.action in ("fixture-database", "fixture-web"):
        integration_smoke("database" if args.action == "fixture-database" else "web", args.web_origin)
    elif args.action == "android-smoke":
        result = android_smoke()
        print(json.dumps(result, ensure_ascii=False))
        if result["status"] != "PASS":
            raise SystemExit(1)
    else:
        raise SystemExit("NOT_RUN: platform integration runner is not implemented yet")


if __name__ == "__main__":
    main()
