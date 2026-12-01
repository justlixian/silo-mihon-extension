<p align="center">

<a href="https://github.com/justlixian/silo-mihon-extension/actions/workflows/build.yml">
<img alt="Build Status" src="https://img.shields.io/github/actions/workflow/status/justlixian/silo-mihon-extension/build.yml?label=Build&style=for-the-badge"></a>

<img alt="Current Version" src="https://img.shields.io/badge/dynamic/json?url=https://raw.githubusercontent.com/justlixian/silo-mihon-extension/repo/index.min.json&query=$[0].version&style=for-the-badge&color=61affe&label=Current%20Version">
</p>

# Silo Extension

This repository contains an unofficial [Silo](https://github.com/Silo-Server/silo-server) extension for [Mihon](https://github.com/mihonapp/mihon). It reads manga and manhwa from your own Silo server.

You need your own running Silo server with a manga library.

## How to add the store

In Mihon, go to **More → Settings → Browse → Extension stores → Add**, paste this URL and tap **Add**:

```
https://raw.githubusercontent.com/justlixian/silo-mihon-extension/repo/repo.json
```

Then go to **Browse → Extensions**, find **Silo** and install it.

## Setup

Open **Browse → Extensions → Silo → settings** and fill in:

| Setting | Required | Notes |
| --- | --- | --- |
| Custom Base URL | Yes | Address of your Silo server, including the port. |
| API key | Yes | Create one in Silo. It is sent as `Authorization: Bearer <key>`. |
| Profile | No | Pick a profile from the list. Defaults to the account's primary profile. |
| Libraries | No | Tick one or more manga libraries to show by default. None ticked shows every manga library. |

The Profile and Libraries lists load from your server, so fill in the URL and API key first, then reopen the settings. If they stay empty, the server could not be reached.

If your server is only reachable over a VPN such as Tailscale, keep it running on your phone while you read.

## Browse filters

Tap **Filter** in Browse (and tap **Reset** the first time so the list loads):

- **Sort by**: Title (A-Z), Title (Z-A), Newest added, Oldest added.
- **Libraries**: tick one or more libraries to show just those. With none ticked, the setting is used. When several are ticked, they are listed one after another (all of the first library, then the next).

# Requests

To request a feature or report a bug, [create an issue](https://github.com/justlixian/silo-mihon-extension/issues/new).

This is a small personal project, so a request doesn't guarantee a quick fix. Issues are open for anyone to pick up.

# Contributing

Contributions are welcome. Open an issue or a pull request.

To build it yourself you need JDK 17 or newer and the Android SDK:

```
./gradlew :src:all:silo:assembleDebug
```

The extension code is in `src/all/silo`.

## License

Licensed under the Apache License, Version 2.0, see [LICENSE](LICENSE). You may use, change and share it freely, including commercially, as long as you keep the license and copyright notices.

The build setup is copied from [keiyoushi/extensions-source](https://github.com/keiyoushi/extensions-source), which is also Apache-2.0.

## Disclaimer

This project is not affiliated with Silo, Mihon or Tachiyomi. Don't ask for help with this extension at the official support channels of Silo or Mihon.

The developer of this extension has no affiliation with any content you read through it. It only shows what is on your own server.
