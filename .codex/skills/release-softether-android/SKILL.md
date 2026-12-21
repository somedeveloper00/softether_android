---
name: release-softether-android
description: Bump the Android app version and publish its matching Git release tag for the softether_android repository. Use when asked to bump the release, up the version and tag, or ship a new SoftEther VPN Gate Android build.
---

# Release SoftEther VPN Gate for Android

1. In the softether_android repository, read AGENTS.md and the tag validation in .github/workflows/android-release.yml. Use master and confirm the remote tip can be fast-forwarded. Keep unrelated working-tree changes out of the release commit.
2. In app/build.gradle.kts, increment versionCode by one and the patch component of versionName by one unless the user specified the versionName. Use the current Gradle version as the starting point. Run the repository's required Gradle checks before committing. On Windows, use gradlew.bat with the installed JDK 21 and Android SDK if the environment needs them.
3. Review the staged diff and commit with an imperative subject such as "Bump Android version to 0.1.23". Once the commit exists, use its full SHA-256 from git rev-parse HEAD to form vVERSION-FULL_COMMIT. Confirm the version is unused on origin and create a lightweight tag pointing at that commit, following the existing convention. The tag suffix must match the full commit hash, and its version must match versionName in that commit.
4. For an authorized release, push master and the single new tag together with git push --atomic origin HEAD:refs/heads/master refs/tags/TAG, substituting the actual tag. A newly pushed tag starts the signing and publishing workflow. Leave existing tags and history intact. Confirm the branch and tag point to the release commit on origin. Report the version, versionCode, tag, and whether GitHub has published the release or is still building it. For a bump-only or local-only request, respect that scope and the repository instructions.
