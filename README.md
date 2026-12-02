# SoftEther VPN Gate for Android

A portrait Android browser for public VPN Gate relays. Choose a server, then
choose one of its advertised SoftEther transports. The app saves the latest
successful directory and uses official VPN Gate mirrors if the primary
directory fails. To report a bug, open **More → Report a bug** or visit
[GitHub Issues](https://github.com/somedeveloper00/softether_android/issues).

Choosing another relay or transport ends the active session before starting
the new one. The visible rows refresh their TCP and UDP latency every ten
seconds. A successful probe measures a transport reply and VPN Gate relays
can still fail to forward internet traffic. Use **More → Manage mirrors** to
refresh, add, or remove saved fallback mirrors. Add custom mirrors by public
IP and port. The 20 bundled mirrors are protected.

While connected, select **Speed test** to open Cloudflare in your browser
and measure download and upload speeds through the VPN. Keep the VPN
connected until the test finishes. The test can use up to 200 MB of data.

To enable the kill switch, open **More → Config → Open VPN settings** and
approve VPN access if asked. Tap the gear next to **SoftEther VPN Gate** and
enable **Always-on VPN** and **Block connections without VPN**. Android blocks
other apps' internet access until you select and connect to a relay. The block
continues after disconnecting or closing the app. SoftEther VPN Gate can still
reach the relay directory and establish connections. To turn off the kill
switch, disable **Block connections without VPN** in the same Android settings.

## Build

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

## GitHub releases

Push a new `v<versionName>-<full commit SHA>` tag pointing to a commit on
`master` to start the Android release workflow. From a checkout of the commit
you want to release, set `version` to its `versionName` in `app/build.gradle.kts`.

```sh
version=0.1.14
tag="v$version-$(git rev-parse HEAD)"
git tag "$tag"
git push origin "refs/tags/$tag"
```

The workflow checks that the tag matches the APK version, tests the app, and
publishes the signed ARM64 APK after verifying it is below 5 MB. The GitHub
Release includes a changelog from the previous published release on the tagged
commit's history.

On ARM64 devices, the release app checks GitHub Releases when opened, at most
once per day.

1. In SoftEther VPN Gate, open **More → About → Check for updates**.
2. Tap **Download update** in About or in the update prompt. Your browser
   opens the direct GitHub link for the latest ARM64 release APK.
3. When the download finishes, open the APK from the browser's downloads or
   Android's Downloads folder and follow the system installer prompts.

If you are installing for the first time or have an older version, you can
download the ARM64 APK directly from [GitHub Releases](https://github.com/somedeveloper00/softether_android/releases/latest).

Configure the repository's GitHub Actions secrets with
`ANDROID_RELEASE_KEYSTORE_BASE64` for the release keystore and
`ANDROID_RELEASE_PASSWORD` for its password. The signing alias is
`softether-gate`. Reuse the same release key for app updates.

## Transport and directory behavior

TCP forces SoftEther's TCP transport. UDP uses native reliable UDP directly
when the feed publishes a SoftEther UDP port, or through SoftEther NAT
traversal when the relay advertises UDP support. VPN Gate availability
varies by relay and network. The app routes IPv4 and uses the relay's DHCP DNS
servers. Android blocks IPv6 while this IPv4 tunnel is active. The app's own UID
uses the underlying network for native tunnel sockets and directory requests.

The first successful connection to an IP stores the relay certificate
fingerprint reported by the native engine. Subsequent connections require the
same fingerprint before routing device traffic. The public directory supplies
no certificate identity. HTTP mirrors supply relay metadata and are labeled
in the browser. The app saves new backup mirrors when VPN Gate's HTTPS mirror
list is reachable. The bundled addresses come from official snapshots dated
2026-11-28 through 2026-12-01.

## Credits

- The [VPN Gate Academic Experiment Project](https://www.vpngate.net/en/about_overview.aspx) at the University of Tsukuba provides the public relay directory. Volunteers around the world operate the relay servers.
- [SoftEther VPN 5.2.5191](https://github.com/SoftEtherVPN/SoftEtherVPN/releases/tag/5.2.5191) provides the native libraries, hamcore bundle, and JNI interface. See the [upstream Android source](https://github.com/SoftEtherVPN/SoftEtherVPN/tree/5.2.5191/SoftEtherVPN-Android) at commit `f0aa69b2b3a314598f65c1c1092d9a877d8b23e2`.
- [Kotlin](https://kotlinlang.org/) and [Kotlin Coroutines](https://kotlinlang.org/docs/coroutines-overview.html) power the app and its background work.
- [Jetpack Compose and Material 3](https://developer.android.com/compose), with [AndroidX Activity and Lifecycle](https://developer.android.com/jetpack/androidx), power the UI. [Room](https://developer.android.com/training/data-storage/room) stores the relay cache.
- [jsoup](https://jsoup.org/) parses HTML for relay discovery.
- [Gradle](https://gradle.org/) builds the app, and [JUnit 4](https://junit.org/junit4/) runs its unit tests.

## License

The original app code is licensed under the [MIT License](LICENSE-APP).
SoftEther and its third-party components are covered by the [upstream license](LICENSE) and [bundled notices](app/src/main/assets/softether-licenses/).
