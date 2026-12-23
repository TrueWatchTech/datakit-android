"""Check the crash report from an installed debug fixture (standalone APK or ABI splits).

Build with ./gradlew -PftNativeCrashFixture :ft-native-crash-fixture:assembleDebug
and :ft-native-crash-fixture:makeApkFromBundleForDebug. Install the standalone APK
or the device-matched splits from bundle.apks, then run this script with --serial.

For an upgrade, build the baseline with -PftNativeFixtureBaseline and the target
with -PftNativeFixtureAar=/path/to/the/release.aar. Add -PftNativeFixtureLegacy
to both builds and pass --dumper-location extracted for legacy JNI packaging.
Pass the two saved APKs (or split
sets) with --baseline-apk and --target-apk, and the expected process ABI with
--abi. The script installs and removes a dedicated upgrade fixture.
Pass --baseline-apk alone to exercise the released 1.1.5 before any upgrade.
For saved prerelease builds, pass the matching version, for example --target-version 1.1.6-beta01.
"""

import argparse
import re
import subprocess
import time
import uuid
from contextlib import contextmanager, nullcontext
from pathlib import Path


PACKAGE = "com.ft.fixture.nativecrash"
TARGET_VERSION = "1.1.6"
REPORTS = "files/reports"
ABIS = {"arm64-v8a": "arm64", "armeabi-v7a": "arm", "x86": "x86", "x86_64": "x86_64"}


def verify(adb, package, output, blocked, abi, expected_location):
    activity = package + "/" + PACKAGE + ".CrashActivity"

    def reports():
        files = adb("shell", "run-as", package, "ls", REPORTS)
        return {name for name in files.splitlines() if name.endswith(".native.log")}

    adb("shell", "am", "force-stop", package)
    api = int(adb("shell", "getprop", "ro.build.version.sdk").strip())
    if blocked and not 23 <= api <= 28:
        raise ValueError("Dumper extraction is used on API 23–28")
    ps = ["ps", "-A"] if api >= 26 else ["ps"]
    adb("shell", "am", "start", "-W", "-n", activity)
    location = adb("exec-out", "run-as", package, "cat", "files/fixture-dumper-location").strip()
    if location != expected_location:
        raise RuntimeError(f"Class loader resolved dumper from {location}, expected {expected_location}")
    print("Dumper location:", location)
    before = reports()
    adb("shell", "am", "force-stop", package)
    extras = ["--es", "blockDumperDir", blocked] if blocked else []
    adb("shell", "am", "start", "--activity-clear-task", "-n", activity, "--ez", "crash", "true",
        "--es", "crashRun", uuid.uuid4().hex, *extras)
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        new = reports() - before
        if new:
            processes = adb("shell", *ps)
            app_pids = {
                row[1] for row in map(str.split, processes.splitlines())
                if len(row) > 1 and row[-1] == package
            }
            if not app_pids:
                break
            if len(new) == 1:
                # Android can restart the Activity before the next poll. Wait for the crashed PID.
                header = adb("exec-out", "run-as", package, "head", "-c", "4096", REPORTS + "/" + next(iter(new)))
                crashed = re.search(r"^pid:\s*(\d+),\s*tid:", header, re.MULTILINE)
                if crashed and crashed[1] not in app_pids:
                    break
        time.sleep(0.5)
    else:
        listing = adb("shell", "run-as", package, "ls", REPORTS).splitlines()
        raise RuntimeError(f"Timed out waiting for the test crash and its report; files: {listing}")

    if len(new) != 1:
        raise RuntimeError(f"Expected one new native report, got {new}")
    adb("shell", "am", "force-stop", package)
    adb("shell", "am", "start", "-W", "-n", activity)
    report = adb("exec-out", "run-as", package, "cat", REPORTS + "/" + new.pop())
    adb("shell", "am", "force-stop", package)
    if output:
        output.write_text(report)
    if abi and not re.search(r"^ABI: '" + re.escape(ABIS[abi]) + r"'$", report, re.MULTILINE):
        raise RuntimeError("Crash report did not come from the requested ABI " + abi)
    diagnostic = re.search(r"^ftNative error:\n([^\n]+)", report, re.MULTILINE)
    backtrace = re.search(r"^backtrace:\s*\n((?:[ \t]+#\d+ [^\n]+\n?)+)", report, re.MULTILINE)
    if blocked == "both":
        if not diagnostic or "dumper unavailable at initialization" not in diagnostic[1]:
            raise RuntimeError("The report does not identify the unavailable dumper")
        if "signal 6 (SIGABRT)" not in report or not backtrace:
            raise RuntimeError("Expected an emergency report for the test SIGABRT")
        print(backtrace[0])
        return
    if diagnostic:
        raise RuntimeError(diagnostic[1])
    if "signal 6 (SIGABRT)" not in report:
        raise RuntimeError("The report is missing the fixture's SIGABRT")
    if not backtrace or "Java_com_ft_fixture_nativecrash_CrashActivity_triggerNativeCrash" not in backtrace[1]:
        raise RuntimeError("The crashed thread's native backtrace does not identify the test JNI function")
    print(backtrace[0])


@contextmanager
def readonly_dumper_dirs(adb, package, abi):
    if not 23 <= int(adb("shell", "getprop", "ro.build.version.sdk")) <= 28:
        raise ValueError("Read-only reuse verification requires Android 6–9")

    def run_as(*command):
        return adb("shell", "run-as", package, *command).strip()

    adb("shell", "am", "start", "-W", "-n", package + "/" + PACKAGE + ".CrashActivity")
    primary = "no_backup/ftnative/" + abi
    backup = "code_cache/ftnative/" + abi
    dumper = primary + "/libft_native_dump_mgr.so"
    inode = run_as("stat", "-c", "%i", dumper)
    run_as("mkdir", "-p", backup)
    if run_as("ls", "-A", backup):
        raise RuntimeError("Expected an empty fallback directory")
    modes = {path: run_as("stat", "-c", "%a", path) for path in (primary, backup)}
    try:
        run_as("chmod", "0555", primary, backup)
        yield
        if inode != run_as("stat", "-c", "%i", dumper) or run_as("ls", "-A", backup):
            raise RuntimeError("The existing primary dumper was not reused")
        print("Reused executable inode", inode, "with both dumper directories read-only")
    finally:
        for path, mode in modes.items():
            run_as("chmod", mode, path)


def verify_upgrade(adb, baseline, target, output, blocked, abi, check_reuse, expected_location,
                   target_version=TARGET_VERSION):
    package = PACKAGE + ".upgrade"
    if "package:" + package in adb("shell", "pm", "list", "packages").splitlines():
        raise RuntimeError("Upgrade fixture is already installed on this device")

    def install(apks, replace=False):
        command = ["install-multiple" if len(apks) > 1 else "install"]
        if replace:
            command.append("-r")
        if abi:
            command.extend(["--abi", abi])
        result = adb(*command, *map(str, apks))
        if "Success" not in result:
            raise RuntimeError(result)

    def check_version(version):
        metadata = adb("shell", "dumpsys", "package", package)
        if not re.search(r"^\s*versionName=" + re.escape(version) + r"\s*$", metadata, re.MULTILINE):
            raise RuntimeError("Unexpected installed fixture version, expected " + version)
        if abi and not re.search(r"^\s*primaryCpuAbi=" + re.escape(abi) + r"\s*$", metadata, re.MULTILINE):
            raise RuntimeError("Unexpected installed fixture ABI, expected " + abi)
        print("Installed fixture:", version, abi or "(default ABI)")

    install(baseline)
    try:
        check_version("1.1.5")
        if not target:
            verify(adb, package, output, blocked, abi, expected_location)
            return
        adb("shell", "am", "start", "-W", "-n", package + "/" + PACKAGE + ".CrashActivity")
        adb("shell", "run-as", package, "ls", REPORTS)
        marker = "files/upgrade-" + uuid.uuid4().hex
        uid = adb("shell", "run-as", package, "id", "-u").strip()
        adb("shell", "run-as", package, "touch", marker)
        # A foreground package update can relaunch its old Activity without the crash intent.
        adb("shell", "am", "force-stop", package)
        install(target, replace=True)
        check_version(target_version)
        adb("shell", "run-as", package, "ls", marker)
        if uid != adb("shell", "run-as", package, "id", "-u").strip():
            raise RuntimeError("Application UID changed across the update")
        with (readonly_dumper_dirs(adb, package, abi) if check_reuse else nullcontext()):
            verify(adb, package, output, blocked, abi, expected_location)
        print(f"1.1.5 -> {target_version}: retained UID", uid, "and private marker")
    finally:
        adb("uninstall", package)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--report", type=Path, help="Save the report, including on assertion failure")
    parser.add_argument("--abi", choices=ABIS, help="Require the crash report to identify this ABI")
    parser.add_argument("--dumper-location", choices=["apk", "extracted"], default="apk",
                        help="Require the process class loader to resolve the dumper from this location")
    parser.add_argument("--baseline-apk", nargs="+", type=Path, help="Official 1.1.5 fixture APK or splits")
    parser.add_argument("--target-apk", nargs="+", type=Path, help="Target fixture APK or splits to install over it")
    parser.add_argument("--target-version", default=TARGET_VERSION,
                        help="Expected versionName of the target fixture (default: %(default)s)")
    parser.add_argument("--check-reuse", action="store_true",
                        help="After upgrade, make both dumper directories read-only and require the original inode")
    parser.add_argument("--block-dumper-dir", choices=["primary", "both"],
                        help="Simulate unavailable private dumper storage on Android 6–9")
    args = parser.parse_args()
    if args.target_apk and not args.baseline_apk:
        parser.error("--target-apk requires --baseline-apk")
    if args.check_reuse and (
        not args.target_apk or not args.abi or args.block_dumper_dir or args.dumper_location != "apk"
    ):
        parser.error("--check-reuse requires an APK-loaded upgrade with --abi and ordinary directory selection")

    def adb(*command):
        timeout = 180 if command[0] in ("install", "install-multiple") else 90
        return subprocess.check_output(["adb", "-s", args.serial, *command], text=True, timeout=timeout)

    if args.baseline_apk:
        verify_upgrade(adb, args.baseline_apk, args.target_apk, args.report, args.block_dumper_dir,
                       args.abi, args.check_reuse, args.dumper_location, args.target_version)
    else:
        verify(adb, PACKAGE, args.report, args.block_dumper_dir, args.abi, args.dumper_location)
