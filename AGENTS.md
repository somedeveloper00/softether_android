# Repository guidance

## Architecture

- Keep Compose screens focused on rendering state and dispatching user actions. Keep the server browser state and preferences in its ViewModel.
- Keep directory I/O, parsing, and Room persistence in the directory package. Replace the saved relays and source metadata in one transaction after a successful refresh.
- Keep VPN consent in the activity and tunnel ownership in the foreground VPN service. Only a user-selected relay and transport may start a tunnel. The service worker owns the native session and TUN descriptor through teardown.
- Keep VPN Gate's OpenVPN fields separate from its native SoftEther transport metadata. Update the pinned SoftEther release, APK digests, JNI adapter, and licensing information together.
- Run `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` before committing. Exercise tunnel, consent, disconnect, and offline cache changes on Android.

## Versioning

- For every feature or bug fix, increment the patch version, the third number in `versionName`. For example, change `0.1.0` to `0.1.1`. Also increment Android's `versionCode` in `app/build.gradle.kts` as part of the same change.

## Git

- Work on the existing `master` branch. Keep a linear history.
- Make focused, buildable commits with imperative subjects. Review the staged diff and keep unrelated edits out of each commit.
- For every task that changes the repository, commit the task's changes after verification, then push the commit to `origin/master`.
- Keep SDK paths, credentials, signing material, downloaded upstream files, and build output out of Git.
