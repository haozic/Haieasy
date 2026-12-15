# HaiEasy R1 原生 Android 客户端（`R1Note`）

纯原生 Kotlin + Jetpack Compose（Material 3）Android 客户端，零冗余重依赖，支持 Android 8.0+（推荐 Android 10+ 体验一键自动连热点）。

## 主要特性

1. **完整 BLE 硬件接管协议**：
   - 自动扫描过滤与历史设备快速重连，兼容 Android 12+ 蓝牙权限与 Android 11- 位置权限；
   - 严格使用 `WRITE_TYPE_NO_RESPONSE` 写 `2bb1` 特征、自动协商 MTU 512、两段式握手与 `productCode` 计算；
   - 自动校时（校正 `sessionId` 本地挂钟偏移）、实时同步实体按键录音状态（`STATUS cmd=3` 与停录推送 `cmd=23`）、`SYSTEM_SPACE` KB 存储显示、单删与**多选批量删除/导出**；
   - 安全设计：永不自动发送 `UNBIND`，仅在「设置」提供二次确认手动排障入口。
2. **Wi-Fi 热点高速传输（支持一键自动加入热点）**：
   - Android 10+ 原生通过 `WifiNetworkSpecifier` 弹窗一键自动加入录音卡热点（`Haieasy AI Note XXXX`）并自动绑定热点网络路由；
   - 内置纯标准库 RFC 6455 WebSocket 服务端（TCP `8081`），适配实机 `cmder=2 {"Status":1}` 鉴权与 `"client ping"` 文本心跳。
3. **本地录音库与多引擎云端转写**：
   - 原生 `MediaPlayer` 播放、进度条拖动、快进/快退 10 秒、`1.0x~2.0x` 倍速、重命名、单删与多选批量删除、一键系统分享；
   - 支持 **阿里云百炼 `paraformer-v2`（说话人分离 + 句级时间戳 + 点击跳播 + 整篇批量改名）**、**阿里云百炼 `qwen3-asr-flash`（内置纯 Kotlin 无损 MP3 自动分片器）** 与任意 **OpenAI 兼容 Whisper 端点**。

## 获取 APK（无需安装 Android Studio）

1. **推荐直接下载**：前往仓库 [GitHub Releases](https://github.com/wrlm/Haieasy/releases) 直接下载最新 **`R1Note-android.apk`**（无需登录 GitHub）；
2. **开发版构建**：也可打开 **GitHub Actions → `Build Android APK`**，下载最新构建产物 `R1Note-android-apk` 解压获取；
3. 直接安装到 Android 手机即可（默认使用调试签名，无需开发者账号、无 7 天过期限制）。

## 本地源码编译

用 **Android Studio（JDK 17+）** 打开 `android/` 目录，或执行：

```bash
cd android
gradle assembleRelease
# 产物位置：android/app/build/outputs/apk/release/app-release.apk
```
