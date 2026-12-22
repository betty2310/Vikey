# Agent guidance

In this fork (betty2310/vikey), work only on the Android app in `Android/` (app ID `app.betty.vikey`; the Kotlin package stays `app.vikey`). Do not change,
build or test the iOS, macOS or Windows apps unless the user asks. `Engine/` is shared C++. The Android build
compiles it with the NDK, so change it when the Android work needs it.

## Build and test on the orb

`.agents/setup` installs JDK 21 and the Android SDK in `~/android-sdk` (the versions that
`Android/app/build.gradle.kts` pins). It also writes `Android/local.properties` and warms the Gradle cache.
Build and test on the orb:

```sh
cd Android
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # JVM unit tests (app/src/test)
```

Do not start a Mac satellite. The Android build does not need a Mac, and the emulator on a Mac satellite has no
acceleration and freezes. If you change `.agents/setup`, run it two times and make sure the second run is fast.

## Emulator and screenshots: use the Windows runner, not the orb

The orb has no /dev/kvm, so its emulator runs in software mode only. Do not use it: on 2026-12-14, the
`android-35 aosp_atd x86_64` image took 7.7 minutes to boot, and then the Android system process died during
the first APK install.

For emulator checks, screenshots and `Android/Tests/livetest.py`, start one thread on Betty's Windows runner
(`create_thread`, `executor: runner`, `runner_id: meow-amp-app`, working directory `C:\Users\Admin`). It has
WHPX acceleration, and a cold boot takes about 40 s. The runner has these items:

- The SDK in `C:\Users\Admin\AppData\Local\Android\Sdk` (emulator, platform-tools, `system-images/android-35/aosp_atd/x86_64`).
- The AVD `Vikey-Dev` (Pixel 7 profile, 1080x2400 at 2.625 density, which `tap_type.py` needs).
- JDK 21, git, Python 3, and a clone of the repo in `C:\Users\Admin\vikey`. Pull before you use the clone.
- The shell is PowerShell 7. The runner may not see the new user PATH, so use full paths.

Tell the runner thread to do these steps:

1. Get the APK from the orb thread with the `download_thread_file` tool from the amp module (about 95 MB).
   Give the runner thread your thread ID and the APK path
   (`/home/user/workspace/repo/Android/app/build/outputs/apk/debug/app-debug.apk`).
2. Boot the emulator and install the APK:

   ```powershell
   $sdk = "$env:LOCALAPPDATA\Android\Sdk"; $adb = "$sdk\platform-tools\adb.exe"; $s = '-s','emulator-5554'
   Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd','Vikey-Dev','-no-window','-no-audio','-no-snapshot-save','-no-boot-anim' -WindowStyle Hidden
   & $adb wait-for-device; do { Start-Sleep 2 } until ((& $adb @s shell getprop sys.boot_completed) -match '1')
   & $adb @s shell setprop debug.hwui.drawing_enabled 1   # the ATD image draws nothing (black screenshots) without this
   & $adb @s shell svc power stayon true
   & $adb @s install -r app-debug.apk
   & $adb @s shell ime enable app.betty.vikey/app.vikey.ime.VikeyIME
   & $adb @s shell ime set app.betty.vikey/app.vikey.ime.VikeyIME     # again after every `am force-stop app.betty.vikey`
   & $adb @s shell am start -W -n app.betty.vikey/app.vikey.MainActivity
   & $adb @s shell input tap 540 394                   # the "Try the keyboard" field opens the keyboard
   cmd /c "`"$adb`" -s emulator-5554 exec-out screencap -p > C:\Users\Admin\vikey-emu\shot.png"
   ```

   On the first launch, the onboarding screens come first: tap (540, 2294) for "Get started", "Continue" and "Done".
   Run the `setprop` before you start the app, because a process that started before it stays black.
3. Live test, from `C:\Users\Admin\vikey` with the app's main screen open:
   `$env:PYTHONUTF8='1'; $env:PATH="$env:LOCALAPPDATA\Android\Sdk\platform-tools;$env:PATH"; python Android\Tests\livetest.py`.
   It takes about 9 minutes. On 2026-12-14 it passed 68 of 83 cases and skipped 8. The 15 failures are shared
   desktop cases that use `{left}`, `{right}`, `{set:...}` or `[`, which the script does not skip yet.
   `Android\Tests\sentencetest.py` runs the same way. It types the cases of the auto switch that reads the whole
   sentence (`Tools/autoswitch/scorer/cases.tsv`) in about 3 minutes, and all 25 passed on 2026-12-22.
4. Look at each screenshot, then send it back with `send_thread_message` and `media_paths`.
5. Stop the emulator with `& $adb @s emu kill`. Keep the SDK and the AVD.

Betty's Samsung phone (serial `R5CY40K5MKE`) connects to the runner over USB only when she plugs it in. To use
it, she must turn on USB debugging and accept the prompt on the phone. Do not install, uninstall or change
anything on the phone unless Betty asks. The phone gets the release build through Obtainium from this fork's GitHub
Releases, and a debug APK has the same app ID with a different signature. Installing it would need an uninstall, and
that deletes her settings.

## Releases

Each push to main that changes the app runs `.github/workflows/fork-android.yml`, the only workflow this fork runs.
It runs the engine tests (`Tools/autoswitch/check.sh`) and the Android unit tests and build side by side, signs the
release APK with the key in the `ANDROID_KEYSTORE_B64` and `ANDROID_KEYSTORE_PROPERTIES` secrets, and publishes it as
the release `v<version>.<run + 100>` (for example `v1.0.34.102`). Upstream's workflows (`android`, `linux`, `windows`,
`Engine rules`, `PR report`) are disabled in the repository's Actions settings, not deleted, so merges from upstream
do not conflict with them. Keep their files as upstream has them. Never change the signing key or the app ID: the phone cannot update across either change.
