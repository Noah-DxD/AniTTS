# Build and verify AniTTS

## Toolchain

Use JDK 17, Android SDK Platform 35 and Build Tools 35.0.0. Set `JAVA_HOME` and `ANDROID_HOME`. An Android Studio-generated `local.properties` also works. Use the repository's Gradle wrapper. The Android Gradle Plugin is 8.6.1, Kotlin is 1.9.25, and ONNX Runtime is 1.27.0.

For the full ARM64 build on x64 Linux or Windows, install NDK r28b (`sdkmanager "ndk;28.1.13356709"`), PowerShell 7, Python 3.12+, Ninja, Git, curl, tar and CMake. The native scripts use the NDK's host toolchain. They download the codec.cpp ARM64 libraries with a fixed SHA-256, check the codec.cpp and submodule commits, then compile the local JNI bridge. Use `-RuntimeOnly` to build without downloading models.

```sh
pwsh -File experiments/pocket/fetch.ps1 -RuntimeOnly
pwsh -File experiments/pocket/build-native.ps1 -Ndk "$ANDROID_HOME/ndk/28.1.13356709"
pwsh -File experiments/pocket/package-native.ps1 -Ndk "$ANDROID_HOME/ndk/28.1.13356709"
python3 tools/build-opus.py --ndk "$ANDROID_HOME/ndk/28.1.13356709"
./gradlew --no-daemon -PfastOpus=true :app:assembleRelease :app:testDebugUnitTest :benchmark:test :probe:assembleDebug :app:assembleDebugAndroidTest
pwsh -File tools/verify-apk.ps1 -Apk app/build/outputs/apk/release/app-release-unsigned.apk
```

In Windows PowerShell, use `"$env:ANDROID_HOME/ndk/28.1.13356709"` and `.\gradlew.bat` in the equivalent commands. The build scripts produce local files under `.work`. The Gradle build packages the libraries from `.work/pocket-jni/arm64-v8a`. An `assembleDebug` build without the native step can test Fish. An x86-64 emulator build uses `-Px86Emulator=true :app:assembleDebug` and outputs under `.work/android-x86-build`.

The build reproduces the source inputs, dependencies and library set. APK bytes can vary with host toolchains and signing keys.

The 1.0 application ID is `dev.animetts.beta`. The suffix preserves compatibility with the signed candidate. The original v0.9.1 ID requires its own historical key. The public and private integration builds share a provider authority. To test beside either one, build with `-PtestInstall=true -PfastOpus=true :app:assembleDebug :app:assembleDebugAndroidTest`. This uses a separate test package and authority, so it cannot validate an external Maps client.

## Release signing

Keep release keys and credentials outside Git. Use the same privately managed key for releases that should install as updates. The unsigned release APK from Gradle is already aligned. Sign it with Build Tools 35.0.0 and verify the signed file before creating the checksum. The example lets `apksigner` prompt for the password.

```sh
mkdir -p .release/v1.0.1
apk=.release/v1.0.1/AniTTS-v1.0.1-arm64-v8a.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" sign --ks /path/to/private-release-key.p12 --ks-key-alias anitts-beta --out "$apk" app/build/outputs/apk/release/app-release-unsigned.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$apk"
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 -v 4 "$apk"
pwsh -File tools/verify-apk.ps1 -Apk "$apk"
(cd .release/v1.0.1 && sha256sum AniTTS-v1.0.1-arm64-v8a.apk > SHA256SUMS.txt)
```

Verify a new installation on a clean ARM64 test device with `adb install`, launch AniTTS and confirm Android's system TTS settings list it. Use a permitted reference and an installed model for offline synthesis checks. Keep device IDs, device logs, generated audio and reference data out of public artifacts.

## Optional Maps client download

The `maps_client_download_url` resource in `app/src/main/res/values/strings.xml` opens the [CustomTTS Setup v1.1.0 installer](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/tag/v1.1.0) with Maps and microG. The standalone Coverage11 APK remains available separately. No Maps or microG binaries are packaged in AniTTS. Only authorized accounts can download it. Clearing this resource restores the manual HTTPS link prompt. The link is visible in the APK. Never embed credentials or signed temporary URLs. If the destination changes, update the confirmation copy and setup guide too.
