# Vikey for Android

Gradle project for the Android keyboard (app ID `app.betty.vikey`, Kotlin package `app.vikey`). See `PLAN.md` for how it maps to the iOS keyboard and how
to build, test and release. Quick start:

```sh
source ~/.tools/android_env.sh          # JDK 21 + Android SDK/NDK paths (on the Mac mini)
cd Android && ./gradlew assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell ime enable app.betty.vikey/app.vikey.ime.VikeyIME && adb shell ime set app.betty.vikey/app.vikey.ime.VikeyIME
python3 Tests/livetest.py               # 14 typing cases through the real touch path
```

Release builds are signed when `Android/keystore.properties` exists (storeFile, storePassword, keyAlias,
keyPassword; never committed). Release certificate SHA-256 (this fork's key):
`48:04:F4:21:AE:E0:67:03:02:13:17:DB:97:66:D8:54:B7:0C:61:7A:BB:33:D8:13:8C:D2:37:FB:F0:53:4B:EE`.

Each push to main that changes the app publishes a signed APK as a GitHub release (`v1.0.34.<run number + 100>`, from `.github/workflows/fork-android.yml`), and
Obtainium on the phone tracks https://github.com/betty2310/vikey for updates.
