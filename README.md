# 银映 TV 旧版（Silvra TV Legacy）

**简体中文** | [English](README.en.md)

适用于 Android 4.4（API 19）及以上的 Android TV 应用，是银映套件的一部分。它是 NAS Poster TV 1.1.0 的渐进式升级版：海报墙、详情页、播放器和遥控按键保持不变。

- 包名：`xyz.sam1112220.silvra.tv.legacy`（保留 Java 包名 `com.nasposter.tv`），版本 2.0.0（3）。
- 最新安装包：[Releases](https://github.com/Sam11112222/Silvra-TV-Legacy/releases/latest)。

## 全新安装后的状态

只开启 v1 的基础功能：浏览 SMB、只读显示文件夹中的海报（`poster.jpg`、`folder.jpg`、`<名称>-poster.jpg`，以及 v1 应用留在 `.nasposter/` 中的海报），并使用电视自带的播放器。其他功能都在 **设置 → 功能与兼容性** 或 **影片海报 API** 中以开关形式提供，默认全部**关闭**。关闭的开关不会启动、加载或初始化任何东西（不创建线程、套接字、mDNS，不做 TLS 设置，也不加载原生库）。

| 开关 | 作用 |
|---|---|
| 海报 API | 从 TMDB 查询文字信息（标题、年份、剧情、评分），只保存在电视上，绝不下载海报。 |
| 读取目录配置 | 读取银映手机应用写入的 `silvra-library.json`，获取 API 设置和剧集数据。文件缺失或损坏时按常规扫描文件夹。电视从不写入该文件。 |
| AList 服务器 | 把你自己的 AList（或 OpenList）服务器作为第二个只读媒体库。通过本地代理串流 AList 的 `/d/` 链接（TLS 1.2，OkHttp 3.12）。 |
| 手机遥控 | Kore 风格的接收端：mDNS `_silvra-remote._tcp`、HTTP JSON-RPC `POST /jsonrpc` 与 WebSocket `/jsonrpc/ws`，端口 47800（被占用时依次尝试 47801–47809），使用 6 位配对码配对。 |
| FFmpeg 软件音频解码 | 通过 LibVLC 播放：软件解码 DTS、DTS-HD MA、TrueHD、AC3、E-AC3、MLP、FLAC、Opus，缩混为立体声，并用 `normvol` 响度均衡和语音频段均衡器增强对白。 |
| 强制软件视频解码 | 通过 LibVLC 播放，关闭硬件解码（MPEG-2、VC-1、Hi10P 等）。 |
| 多线程下载加速 | 设置 → 多线程播放加速。AList 与手机推送的 HTTP/HTTPS 在线视频用 1–32 个独立连接（TLS 1.2）分段并发拉取，按顺序交给播放器；分块 512 KB–1 MB，预读缓冲最多 8–16 MB；服务器不支持分段时照常单线程转发。用 − / + 或常用值按钮调整线程数。SMB 自动跳过。 |

**相对 v1 移除的功能：** 从 TMDB 下载缺失的海报，以及把海报 / `index.json` 写回 NAS（v1 崩溃的根源）。电视对 SMB 和 AList 严格只读。

## 软件解码引擎（依赖检查，PROJECT_SPEC §8.2）

`org.videolan.android:libvlc-all:3.6.5`（预编译，无需 NDK 构建）。2026-11-24 从 Maven Central 核对：

- AAR 清单声明 `minSdkVersion 17`（3.3.14 … 3.7.8 也是如此），因此可安装在 Android 4.4 上。
- `jni/armeabi-v7a/libvlc.so` 包含 `truehd`、`mlp`、`dca`（DTS）、`eac3`、`flac`、`opus`、`mpeg2video`、`vc1` 解码器，`normvol`、`compressor`、`equalizer` 音频滤镜，以及用于硬件视频的 `mediacodec`。
- 只打包 `armeabi-v7a`（Android 4.4 电视盒子是 32 位 ARM）。引擎在开启软件开关后的首次播放时才加载；在此之前不会运行任何 LibVLC 代码或原生库。

尚未在真实的 Android 4.4 电视上验证：使用前请先运行编解码样片矩阵（PROJECT_SPEC §8.5）。

## 安装到设备

```powershell
adb connect <设备IP>:5555
adb install -r "Silvra-TV-Legacy-Android4.4-v2.0.0-release.apk"
```

它与 NAS Poster TV 并存安装（包名不同），因此 v1 仍保留作为备份。

## 构建

环境要求：JDK 17、Android SDK platform 34（在 `local.properties` 中设置 `sdk.dir=…`，或设置 `ANDROID_HOME`）。

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-17"
.\gradlew.bat testDebugUnitTest assembleRelease
```

输出：`app/build/outputs/apk/release/Silvra-TV-Legacy-Android4.4-v<版本号>-release.apk`。繁体中文资源目录（`zh-rTW/HK/MO`）在构建时由 `values-zh` 自动生成。

## 签名

只有使用相同密钥签名的安装包才能覆盖安装更新。发布构建会读取 `keystore.properties`（已被 git 忽略；可复制 [`keystore.properties.example`](keystore.properties.example)），并使用其中指定的密钥库。请把 `.jks` 文件及其密码保存在仓库之外并做好备份：一旦丢失，用户必须先卸载才能安装新版本。没有 `keystore.properties` 时，发布构建会退回使用本机调试密钥，因此新克隆的仓库也能直接构建（但这样的安装包无法更新已发布的应用）。

## 应用内更新（GitHub Releases）

设置 → **检查更新** 会显示已安装的版本（`当前版本: vX.Y.Z`），并检查本仓库的最新发布版本；应用每次启动后也会静默检查一次。当 `tag_name` 比已安装的 `versionName` 新时，会提示 **立即更新** / **稍后再说**，实时显示下载进度（`正在下载更新... XX%`）下载 `.apk` 附件，确认它是本应用完整且 `versionCode` 更高的安装包，然后打开系统安装程序。所有访问 GitHub 的 HTTPS 连接都通过 OkHttp 3.12 并强制使用 TLS 1.2 和内置根证书（GitHub 拒绝 Android 4.4 默认的 TLS 1.0）。Android 4.4–6 通过 `file://` URI（`Uri.fromFile`）安装，Android 7 及以上通过 FileProvider 的 `content://` URI 安装，Android 8 及以上会先请求允许「安装未知应用」。

更新来源在 [`app/src/main/java/com/nasposter/tv/UpdateConfig.java`](app/src/main/java/com/nasposter/tv/UpdateConfig.java) 中设置：`GITHUB_OWNER`、`GITHUB_REPO`，以及供无法直连 GitHub 的网络使用的可选前缀 `API_MIRROR` / `DOWNLOAD_MIRROR`。仓库必须保持**公开**，才能在不使用令牌的情况下调用 API。

### 发布新版本

1. 同时提高 `app/build.gradle` 顶部的 `appVersionName` **和** `appVersionCode`（Android 只会安装 `versionCode` 更高的版本；更新程序用标签与 `versionName` 比较）。
2. 使用发布密钥构建（见「签名」）：`.\gradlew.bat assembleRelease`。
3. 创建发布版本并附上安装包；标签必须是 `v` + `versionName`：

```powershell
gh release create v2.0.1 "app/build/outputs/apk/release/Silvra-TV-Legacy-Android4.4-v2.0.1-release.apk" --repo Sam11112222/Silvra-TV-Legacy --title "v2.0.1" --notes "更新内容"
```

发布说明会作为应用中显示的 **更新日志**。草稿和预发布版本会被更新程序忽略。

## 相关仓库

- [Silvra](https://github.com/Sam11112222/Silvra) — 手机应用（Android 9+）：媒体库管理、海报补全、电视遥控。
- [Silvra-TV](https://github.com/Sam11112222/Silvra-TV) — Android TV 应用（Android 9+）。
- [Silvra-TV-Legacy](https://github.com/Sam11112222/Silvra-TV-Legacy) — 适用于 Android 4.4+ 的 Android TV 应用。

整套应用的规格说明（英文）：[`docs/PROJECT_SPEC.md`](docs/PROJECT_SPEC.md) 与 [`docs/PROTOCOL.md`](docs/PROTOCOL.md)。
