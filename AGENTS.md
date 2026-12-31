# Agent guidance

This repository is Betty's Android keyboard: the app in `Android/` (app ID `app.betty.vikey`; the Kotlin package stays `app.vikey`),
its C++ typing engine in `Engine/`, which the build compiles with the NDK, and the engine's tests and data scripts in `Tools/`. It came
from tonyminibot/Vikey, whose Mac, Windows, Linux and iPhone apps, website and server were removed on 2026-12-24.

Keep the credit to Tony Dinh and Tuyen Mai: the GPL requires the copyright lines in the source files, `LICENSE`, `NOTICES.txt`,
`ACKNOWLEDGEMENTS.md`, the credits in `README.md` and in the app (the `footer` string and `ui/About.kt`).

## Build and test on the orb

`.agents/setup` installs JDK 21 and the Android SDK in `~/android-sdk` (the versions that
`Android/app/build.gradle.kts` pins). It also writes `Android/local.properties` and warms the Gradle cache.
Build and test on the orb:

```sh
cd Android
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # JVM unit tests (app/src/test)
```

Do not pass `-Dorg.gradle.jvmargs`: a small orb lets commands use only 3 GB, and `.agents/setup` sets limits that fit in
`~/.gradle/gradle.properties`. They apply to every build on the orb, also `assembleRelease`, and not to CI.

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
   & $adb @s shell input tap 540 628                   # about where "Try typing here" is; `uiautomator dump` gives its exact place
   cmd /c "`"$adb`" -s emulator-5554 exec-out screencap -p > C:\Users\Admin\vikey-emu\shot.png"
   ```

   On the first launch, the welcome page and the setup steps come first: tap about (540, 2295) for "Get started" and then "Done".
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
the release `v<version>.<run + 100>` (for example `v1.0.34.102`). `<version>` is `marketingVersion` in `Android/app/build.gradle.kts`.
Never rename the workflow file: GitHub counts runs per file, so the version code would go down and the phone would refuse every update.
Never change the signing key or the app ID: the phone cannot update across either change.

## Taking one change from the original project

Do not merge tonyminibot/Vikey: it would bring back the removed apps. When Betty wants one of its improvements, copy that change alone:

```sh
git fetch https://github.com/tonyminibot/Vikey main
git log --oneline 2b04e35..FETCH_HEAD -- Engine Android Tools/autoswitch iOS/Keyboard/'*.bin' iOS/Keyboard/NextWords.tsv App/Resources/Emoji.json
git show <commit> -- Engine Android Tools/autoswitch | git apply --3way                  # code: the paths are the same here
git show FETCH_HEAD:iOS/Keyboard/SuggestVI.bin > Android/app/src/main/assets/SuggestVI.bin   # data: Suggest*.bin, NextWords.tsv, Emoji.json
```

Then run `Tools/autoswitch/check.sh`, the unit tests and `Android/Tests/sentencetest.py`, and name the original commit and its author in the
commit message. `2b04e35` (2026-12-18) is the last version of the original that was merged.
