# native 1.1.6

1. Fixed missing native crash frames when Android loads JNI libraries directly from a standalone APK or an App Bundle ABI split. Apps that set `useLegacyPackaging = true` solely for ft-native can now use the default JNI packaging.
2. On Android 6–9, the SDK reuses a matching executable crash dumper even if its directory is read-only. It atomically replaces outdated or incomplete copies and falls back to the app's private code cache if the primary directory is unavailable. If neither location works, the report includes a diagnostic message and an emergency backtrace.

---

# native 1.1.6-beta01

1. Fixed missing native crash frames when Android loads JNI libraries directly from a standalone APK or an App Bundle ABI split. Apps can keep the default JNI packaging.
2. On Android 6–9, the SDK reuses a matching executable dumper even in a read-only directory and atomically replaces outdated or incomplete copies. If the primary directory is unavailable, the SDK tries the app's private code cache. If neither location works, the crash report includes a diagnostic message and an emergency backtrace.

---

# native 1.1.6-alpha02

1. On Android 6–9, direct APK loading reuses an executable dumper that matches the installed APK, including when its directory has become read-only. A changed or incomplete dumper is replaced atomically.

---

# native 1.1.6-alpha01

1. Fixed Native crash stack collection when Android loads JNI libraries directly from a standalone APK or an App Bundle ABI split. Hosts can use the default JNI packaging without setting `useLegacyPackaging = true`.
2. On Android 6–9, native crash collection retries dumper extraction in the app's private code cache if its primary directory is unavailable. If the dumper cannot be installed, the crash report records the reason and includes an emergency backtrace.

---

# native 1.1.5

1. Fixed truncated native crash stacks across supported ABIs by honoring DWARF address widths and inherited unwind rules. On arm64, unwinding now also handles signed return addresses.
2. With Agent 1.7.7, reusable crash-report reserves use a separate cache directory. Completed reports and in-progress ANR traces stay in the original files directory. Older Agents continue to use the single-directory layout.

---
# native 1.1.5-beta02

1. Fixed native crash stack unwinding across supported ABIs by reading the address width declared in DWARF frame tables and applying inherited unwind rules to frames with no instructions of their own.
2. Fixed truncated arm64 backtraces in functions that use signed return addresses.

---

# native 1.1.5-beta01

1. Added a separate cache directory for reusable crash-report reserves. Completed reports and in-progress ANR traces stay in the existing files directory. Older Agent versions continue to use the single-directory layout.

---
# native 1.1.4
1. Fixed custom logcat settings being applied under the wrong collection switch: Native Crash settings now follow Native Crash enablement, and ANR settings follow native ANR enablement. This restores custom logcat line limits when only one collector is enabled, including Native Crash on Android 11+ where the Agent disables native ANR collection.
2. Improved public API Javadocs. Public method signatures and bundled native `.so` libraries are unchanged from 1.1.3.

---
# native 1.1.4-beta01
1. Fixed custom logcat settings being applied under the wrong collection switch: Native Crash settings now follow Native Crash enablement, and ANR settings follow native ANR enablement. This restores custom logcat line limits when only one collector is enabled, including Native Crash on Android 11+ where the Agent disables native ANR collection.
2. Improved public API Javadocs. Public method signatures and bundled native `.so` libraries are unchanged from 1.1.3.

---
# native 1.1.3
1. Added null address detection for native crashes, and made libft_native_exp_lib.so use stricter null and wild pointer checks when performing backtraces with libunwind.so.
2. Prevented secondary crashes in libunwind.so during native crash handling.

----------------------
# native 1.1.3-alpha02
1. Prevented secondary crashes in libunwind.so.

----------------------
# native 1.1.3-alpha01
1. Added null address detection for native crashes, and made libft_native_exp_lib.so use stricter null 
   and wild pointer checks when performing backtraces with libunwind.so.

----------------------
# native 1.1.2
1. Added support for Android 16K page size (Android 15+ compatibility)

----------------------
# native 1.1.1
1. Add logcat configuration functionality for Native Crash and ANR

----------------------
# native 1.1.1-alpha01
1. Add logcat configuration functionality for Native Crash and ANR

----------------------
# native 1.1.0
1. Support capturing ANR Crash
2. Support capturing C/C++ Native Crash
3. Support collecting application runtime status during crashes
4. Support ANR and Native Crash trigger callbacks

----------------------
# native 1.1.0-beta01
1. native 1.1.0-alpha01

----------------------
# native 1.1.0-alpha01
1. Add ANR and Native Crash callbacks

----------------------
# native 1.0.0-beta01
1. Adjust package structure

----------------------
# native 1.0.0-alpha05
1. Lower android miniSDK version

----------------------
# native 1.0.0-alpha03
1. Add runtime status data collection

----------------------
# native 1.0.0-alpha02
1. Add native crash data collection
