# Silo for Mihon (unofficial)

A Mihon extension that reads manga/manhwa from your own [Silo](https://github.com/Silo-Server/silo-server) server.
Unofficial and not affiliated with Silo.

Build: `./gradlew :src:all:silo:assembleDebug` (JDK 17+ and the Android SDK), or run the
"Build Silo APK" workflow and download the `silo-apk` artifact.

Setup in Mihon: Browse > Extensions > Silo > settings. Enter the server URL, an API key, and optionally a profile
ID and library ID.

The build setup is copied from [keiyoushi/extensions-source](https://github.com/keiyoushi/extensions-source)
(Apache-2.0, see LICENSE).
