# Unofficial SoftEther VPN Gate for Android By AI

This project brings the SoftEther VPN Gate project to Android for free. The project is so called "vibe coded" as in, no code is written by humans; although precise human instructions is part of the workflow. The app is in its initial phase, so please report any bug you see.

| Russian | Persian |
| --- | --- |
| <img src="readme-res/screenshot_ru.jpg" width="280" alt="SoftEther VPN Gate in Russian"> | <img src="readme-res/screenshot_per.jpg" width="280" alt="SoftEther VPN Gate in Persian"> |

## Features
* Using tens of backup mirrors, encrypted into the source code for maximum protection against lazy government ip blacklisting
* Kill Switch (instructions)
* Android Widgets
* Supports русский, فارسی, 日本語 and English langauges
* Minimal size (<5MB)
* Pinging servers
* In-app speed-test
* Auto-Update

## Future Features
* Backup repository of backup mirrors.
* Connect on boot

## Install and update

1. Download the ARM64 APK from [GitHub Releases](https://github.com/somedeveloper00/softether_android/releases/latest). In the app, **More → About → Check for updates → Download update** opens the direct APK link in your browser when a newer version is available.
2. Open the downloaded APK and follow Android's installer prompts.

## Build (instructions given by AI)
Use JDK 21, Android SDK Platform 35, and Android Build Tools 35.0.0. Set
`ANDROID_HOME` to the SDK directory or open the project in Android Studio.
Run the Gradle wrapper from the repository root.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

On Windows, use `gradlew.bat`. The debug APK is at
`app/build/outputs/apk/debug/app-debug.apk` and supports arm64-v8a,
armeabi-v7a, and x86_64 on Android 10 and newer.

Gradle downloads and SHA-256 checks the upstream Android release APKs and
extracts the matching native libraries and hamcore asset. For an offline build,
place the three upstream Android APKs in `.downloads/` and use the Gradle
dependency cache. No Windows installation files are required.

Build the smallest offline ARM64 release with
`./gradlew :app:assembleRelease -PcompactNative=true`. This option uses
Python 3 to pack the native libraries and client assets.
The first connection extracts the libraries into Android's private code cache.
Native engine messages use the English string table in this variant.
[XZ for Java](https://tukaani.org/xz/java.html) decompresses the bundled files.

## Credits
- The [VPN Gate Academic Experiment Project](https://www.vpngate.net/en/about_overview.aspx) at the University of Tsukuba provides the public relay directory. Volunteers around the world operate the relay servers.
- [SoftEther VPN 5.2.5191](https://github.com/SoftEtherVPN/SoftEtherVPN/releases/tag/5.2.5191) provides the native libraries, hamcore bundle, and JNI interface. See the [upstream Android source](https://github.com/SoftEtherVPN/SoftEtherVPN/tree/5.2.5191/SoftEtherVPN-Android) at commit `f0aa69b2b3a314598f65c1c1092d9a877d8b23e2`.
- [jsoup](https://jsoup.org/) parses HTML for relay discovery.

## License
The original app code is licensed under the [MIT License](LICENSE-APP).
SoftEther and its third-party components are covered by the [upstream license](LICENSE) and [bundled notices](app/src/main/assets/softether-licenses/).
