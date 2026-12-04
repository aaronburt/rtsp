# Versioning and releases

RTSP uses a **MAJOR.MINOR** version, starting at **1.0**.

| Event | Version |
| --- | --- |
| First pull request merged after this scheme | 1.0 |
| Each pull request merged into `main` after that | minor + 1 (1.1, 1.2, … 1.10, 1.11, …) |
| A breaking or headline change, by hand | major + 1, minor back to 0 (2.0) |

There are no patch releases. A fix is just another pull request, so it gets the next minor version.

## What happens when a pull request is merged

[`version.yml`](../.github/workflows/version.yml) runs on every pull request merged into `main`:

1. It finds the highest `v1.x` or later tag and adds one to the minor number. With no such tag yet, it uses 1.0.
2. It pushes the tag `vMAJOR.MINOR.0`, for example `v1.3.0`.
3. It calls [`release.yml`](../.github/workflows/release.yml), which tests, builds and signs the APK, scans it with VirusTotal and publishes a GitHub release titled `1.3` with generated notes.

Merges are queued, so two runs never pick the same number. If several pull requests merge within the same few minutes, GitHub may drop a queued run, and those merges then share one release.

Closed pull requests that were not merged, and pushes made straight to `main`, do not create a release.

## Why the tag ends in .0

The version is MAJOR.MINOR everywhere you see it: the release title, the app's version name in Settings and Android's app info. Only the git tag keeps a `.0` on the end.

App versions before 1.0 only recognise three-part tags when they check GitHub for updates. A `v1.3` tag would look invalid to them and they would never be offered the update. `v1.3.0` keeps every existing install updating. From 1.0 onwards the app reads both forms, and `1.3` and `1.3.0` count as the same version.

## Bumping the major version

Push the tag yourself from your own machine, then let the next merges carry on from it:

```sh
git tag -a v2.0.0 -m "Release 2.0"
git push origin v2.0.0
```

The tag push runs `release.yml` directly. The next merged pull request becomes 2.1.

## Version code

Android's `versionCode` is `major × 1,000,000 + minor × 1,000 + patch`, so 1.3 is 1,003,000. That leaves room for 999 minor versions per major, and every 1.x build sorts above every 0.x build.

## Building locally

Without a tag, a local build is version 0.1. To build as a given version, pass it in:

```sh
./gradlew assembleGithubRelease -PreleaseVersion=1.3
```

## Pre-releases

A tag with a suffix, such as `v2.0.0-rc.1`, is published as a pre-release. The app's update check ignores pre-releases. Create these by hand like a major bump. The automatic bump ignores them and keeps counting from the last full release.

## Merging several PRs at once

Each merged PR starts its own Version run, but the run waits a minute and then stands down if a newer
PR has merged, before it tags anything. PRs merged together therefore make one release (the newest
run, whose merge commit contains the others) and skip the version numbers in between. A PR merged
more than a minute or so after the previous one still gets its own release.
