# Silvra TV Legacy (银映 TV 旧版)

[简体中文](README.md) | **English**

Android TV app for Android 4.4 (API 19) and newer, part of the Silvra suite. It is the incremental upgrade of
NAS Poster TV 1.1.0: same poster wall, detail screen, player and remote keys.

- Package: `xyz.sam1112220.silvra.tv.legacy` (Java package `com.nasposter.tv` kept), version 2.0.0 (3).
- Latest APK: [Releases](https://github.com/Sam11112222/Silvra-TV-Legacy/releases/latest).

## What a fresh install does

Only the v1 baseline is on: SMB browsing, read-only posters from the folder (`poster.jpg`, `folder.jpg`,
`<name>-poster.jpg`, posters a v1 app left in `.nasposter/`), and the TV's own player. Everything else is a toggle in
**Settings → Features and compatibility** or **Movie poster API**, all **off** by default. A toggle that is off starts,
loads and initialises nothing (no threads, sockets, mDNS, TLS setup or native libraries).

| Toggle | What it does |
|---|---|
| Poster API | Looks up text info (title, year, plot, rating) on TMDB. Stored on the TV only. Never downloads posters. |
| Read directory config | Reads `silvra-library.json` (written by the Silvra phone app) for API settings and episode data. Missing or broken file: the folder is scanned as usual. Never written by the TV. |
| AList server | Your own AList (or OpenList) server as a second, read-only library. Streams via AList's `/d/` link through the local proxy (TLS 1.2, OkHttp 3.12). |
| Phone remote control | Kore-style receiver: mDNS `_silvra-remote._tcp`, HTTP JSON-RPC `POST /jsonrpc` and WebSocket `/jsonrpc/ws` on port 47800 (47801–47809 if busy). Pairing with a 6-digit code. |
| FFmpeg software audio decoding | Plays through LibVLC: DTS, DTS-HD MA, TrueHD, AC3, E-AC3, MLP, FLAC, Opus decoded in software, downmixed to stereo with `normvol` loudness levelling and a speech-band equalizer for dialogue. |
| Forced software video decoding | Plays through LibVLC with hardware decoding off (MPEG-2, VC-1, Hi10P…). |
| Multi-threaded download acceleration | Settings → Multi-threaded playback acceleration. AList and phone-pushed HTTP/HTTPS videos are fetched over 1–32 independent connections (TLS 1.2) and handed to the player in order; 512 KB–1 MB chunks, read-ahead capped at 8–16 MB; servers without range support are relayed as one stream as before. Thread count via − / + or preset buttons. SMB is skipped. |

**Removed from v1:** downloading missing posters from TMDB and writing posters / `index.json` back to the NAS
(the v1 crash source). The TV is strictly read-only towards SMB and AList.

## Software decoding engine (dependency gate, PROJECT_SPEC §8.2)

`org.videolan.android:libvlc-all:3.6.5` (prebuilt, no NDK build). Checked on 2026-11-24 from Maven Central:

- AAR manifest declares `minSdkVersion 17` (also true for 3.3.14 … 3.7.8), so it installs on Android 4.4.
- `jni/armeabi-v7a/libvlc.so` contains the `truehd`, `mlp`, `dca` (DTS), `eac3`, `flac`, `opus`, `mpeg2video`, `vc1`
  decoders and the `normvol`, `compressor`, `equalizer` audio filters, plus `mediacodec` for hardware video.
- Only `armeabi-v7a` is packaged (Android 4.4 TV boxes are 32-bit ARM). The engine is loaded on first playback with a
  software toggle on; until then no LibVLC code or native library runs.

Not yet verified on a real Android 4.4 TV: run the codec sample matrix (PROJECT_SPEC §8.5) before relying on it.

## Install on a device

```powershell
adb connect <device-ip>:5555
adb install -r "Silvra-TV-Legacy-Android4.4-v2.0.0-release.apk"
```

It installs next to NAS Poster TV (different package), so v1 stays as a backup.

## Build

Requirements: JDK 17, Android SDK platform 34 (`local.properties` with `sdk.dir=…`, or `ANDROID_HOME`).

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-17"
.\gradlew.bat testDebugUnitTest assembleRelease
```

Output: `app/build/outputs/apk/release/Silvra-TV-Legacy-Android4.4-v<version>-release.apk`. Traditional-Chinese
resource folders (`zh-rTW/HK/MO`) are generated from `values-zh` at build time.

## Signing

Updates install only over an app signed with the same key. Release builds read `keystore.properties`
(gitignored; copy [`keystore.properties.example`](keystore.properties.example)) and use the keystore it points to.
Keep the `.jks` file and its password outside the repository and backed up: losing them means users must uninstall
before they can install a new build. Without `keystore.properties`, release builds fall back to the local debug key so a
fresh clone still builds (such APKs cannot update a released app).

## In-app updates (GitHub Releases)

Settings → **检查更新** (Check for updates) shows the installed version (`当前版本: vX.Y.Z`) and checks this
repository's latest release; the app also checks silently once per session at start-up. When `tag_name` is newer than
the installed `versionName`, it offers **立即更新** / **稍后再说** (Update now / Later), downloads the `.apk` asset with
live progress (`正在下载更新... XX%`), checks that it is a complete APK of this app with a higher `versionCode`, and
opens the system installer. All HTTPS to GitHub goes through OkHttp 3.12 with TLS 1.2 forced on and bundled root
certificates (GitHub rejects Android 4.4's default TLS 1.0). Android 4.4–6 install from a `file://` URI
(`Uri.fromFile`), Android 7+ through a FileProvider `content://` URI, Android 8+ after allowing "install unknown apps".

The source is set in [`app/src/main/java/com/nasposter/tv/UpdateConfig.java`](app/src/main/java/com/nasposter/tv/UpdateConfig.java):
`GITHUB_OWNER`, `GITHUB_REPO`, and optional `API_MIRROR` / `DOWNLOAD_MIRROR` prefixes for networks that cannot reach
GitHub directly. The repository must stay **public** so the API works without a token.

### Publishing a release

1. Bump `appVersionName` **and** `appVersionCode` at the top of `app/build.gradle` (Android only installs a
   higher `versionCode`; the updater compares the tag with `versionName`).
2. Build with the release key (see *Signing*): `.\gradlew.bat assembleRelease`.
3. Create the release with the APK as an asset; the tag must be `v` + `versionName`:

```powershell
gh release create v2.0.1 "app/build/outputs/apk/release/Silvra-TV-Legacy-Android4.4-v2.0.1-release.apk" --repo Sam11112222/Silvra-TV-Legacy --title "v2.0.1" --notes "What changed"
```

The release notes become the **更新日志** (release notes) shown in the app. Drafts and pre-releases are ignored by the
updater.

## Related repositories

- [Silvra](https://github.com/Sam11112222/Silvra) — phone app (Android 9+): library manager, poster backfill, TV remote.
- [Silvra-TV](https://github.com/Sam11112222/Silvra-TV) — Android TV app (Android 9+).
- [Silvra-TV-Legacy](https://github.com/Sam11112222/Silvra-TV-Legacy) — Android TV app for Android 4.4+.

Suite contracts: [`docs/PROJECT_SPEC.md`](docs/PROJECT_SPEC.md) and [`docs/PROTOCOL.md`](docs/PROTOCOL.md).
