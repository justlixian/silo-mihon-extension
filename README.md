# Silo for Mihon (unofficial)

A [Mihon](https://mihon.app) extension that reads manga and manhwa from your own [Silo](https://github.com/Silo-Server/silo-server) server.

> Unofficial and not affiliated with Silo or Mihon. You need your own running Silo server with a manga library.

## Install

1. In Mihon, go to **More → Settings → Browse → Extension stores → Add**.
2. Paste this URL and tap **Add**:

   ```
   https://raw.githubusercontent.com/justlixian/silo-mihon-extension/repo/repo.json
   ```

3. Go to **Browse → Extensions**, find **Silo**, and install it.

If your Mihon only accepts the index file directly, use this instead:

```
https://raw.githubusercontent.com/justlixian/silo-mihon-extension/repo/index.pb
```

You can also download the APK from the [`repo` branch](https://github.com/justlixian/silo-mihon-extension/tree/repo/apk) and install it by hand. Mihon will then warn that the extension isn't from a store. That's expected for a sideloaded APK.

## Setup

Open **Browse → Extensions → Silo → settings** and fill in:

| Setting | Required | Notes |
| --- | --- | --- |
| Server URL | Yes | Address of your Silo server, including the port. |
| API key | Yes | Create one in Silo. It is sent as `Authorization: Bearer <key>`. |
| Profile ID | No | Defaults to the account's primary profile. |
| Library ID | No | Limit browsing to one library. Empty means all manga libraries. |

If your server is only reachable over a VPN such as Tailscale, keep it running on your phone while you read.

## How it works

- Browse and search use Silo's `/api/v2/catalog` endpoint with `type=manga`.
- Chapters come from the series' manga files, newest first.
- Pages are read straight from each `.cbz` over HTTP range requests, so a chapter doesn't have to be downloaded in full before it opens.

## Build

Requirements: JDK 17 or newer and the Android SDK.

```
./gradlew :src:all:silo:assembleDebug
```

The APK is written to `src/all/silo/build/outputs/apk/debug/`.

Or run the **Build Silo APK** workflow on GitHub and download the `silo-apk` artifact.

## Releasing

Every push to `main` runs the **Build Silo APK** workflow. It builds the APK, then publishes the APK, icon and store index (`repo.json`, `index.pb`, `index.min.json`) to the `repo` branch. Mihon picks up the update from there.

To release a new version, raise the version code in `src/all/silo/build.gradle.kts` and push to `main`.

Builds are signed with a debug key, so installing an update may require uninstalling the old extension first.

## Credits and license

The build setup is copied from [keiyoushi/extensions-source](https://github.com/keiyoushi/extensions-source). Licensed under Apache-2.0, see [LICENSE](LICENSE).
