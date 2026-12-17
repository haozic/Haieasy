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
   - 支持 **阿里云百炼 `paraformer-v2`（说话人分离 + 句级时间戳 + 点击跳播 + 整篇批量改名）**、**阿里云百炼 `qwen3-asr-flash`（内置纯 Kotlin 无损 MP3 自动分片器）** 与任意 **OpenAI 兼容 Whisper 端点**，且所有云端配置均支持**提示词/热词、自定义扩展 JSON 参数与自定义 HTTP 请求头**。
4. **端侧 Silero VAD v5 静音裁剪（ONNX Runtime）**：
   - 云转写前在本地自动检测有效人声：空白/纯底噪录音直接拦截不扣费（保留强制上传兜底），长静音段（默认 `> 3s`，可在设置调整）按 MP3 帧无损裁剪，并自动将云端返回的句级时间戳精确映射回原录音真实时间。

## 获取 APK（无需安装 Android Studio）

1. **推荐直接下载**：前往仓库 [GitHub Releases](https://github.com/wrlm/Haieasy/releases) 直接下载最新 **`R1Note-android.apk`**（无需登录 GitHub；仅打包主流 64 位 `arm64-v8a` 并启用 R8 与原生库压缩瘦身，约 `9.4 MB`）；
2. **开发版构建**：也可打开 **GitHub Actions → `Build Android APK`**，下载最新构建产物 `R1Note-android-apk` 解压获取；
3. 直接安装到 Android 手机即可（默认使用调试签名，无需开发者账号、无 7 天过期限制）。

## 云端转写自定义参数与请求头

进入 **「设置 → 云端转写配置 → 点击任意端点 → 展开『高级参数与请求头（可选）』」**（默认留空，填写 JSON 时实时校验语法）：

- **提示词 / 热词 (`Prompt`)**：直接输入人名、公司名或专业术语；OpenAI 兼容接口作为 `prompt` 发出，百炼 `qwen3-asr-flash` 写入 `system` 语境提示。
- **自定义扩展参数 (`JSON`)**：按协议合并并可覆盖请求默认字段（某字段设为 `null` 可移除默认项）：
  - OpenAI / 自建 Whisper：`{"temperature": 0, "beam_size": 5, "vad_filter": true}`
  - 百炼 `paraformer-v2`：`{"speaker_count": 2, "disfluency_removal_enabled": true, "vocabulary_id": "xxx"}`
  - 百炼 `qwen3-asr-flash`：`{"enable_itn": false}`
- **自定义请求头 (`JSON`)**：用于自建反代、非标鉴权头或 Cloudflare Access，如 `{"X-API-Key": "xxx"}`。

## 设备 Token 管理、老用户换绑与多端互通

- **新安装用户**：首次打开 App 会自动生成本机专属随机 Token（`r1_<16位随机字符>`），避免与周围其他用户串连；老版本直接覆盖升级会自动保留旧 Token 不断连。
- **换机 / 重装备份与恢复**：在 **「设置 → 配置备份与恢复」** 可一键导出 `.json` 配置文件或复制配置文本，重装或换机（支持与 iOS 互通）后一键导入即可恢复设备 Token、全部云转写配置与 VAD 设置；单独互通桌面 `python/token.json` 也可点「设置 → 设备鉴权 → 复制凭证」。
- **老用户从通用 Token（`haieasy_local_token_2026`）换为专属随机 Token（4 步）**：
  1. **先导出卡内重要录音**：用当前旧 Token 连上录音卡，把未备份的录音全部导出到手机本地（⚠️ 固件执行解绑后可能会清空卡内剩余录音）；
  2. **执行一次解绑**：保持蓝牙连接状态，进入 **「设置 → 诊断与维护」** 点击 **「强制解绑设备 (UNBIND)」** 并确认，设备会清空旧绑定并断开蓝牙；
  3. **生成新凭证**：在 **「设置 → 设备鉴权」** 点击 **「重新生成专属随机凭证」**；
  4. **重新连接绑定**：回到 **「录音卡」** 页面重新连接，卡片会自动写入新 Token 完成绑定。

## 本地源码编译

用 **Android Studio（JDK 17+）** 打开 `android/` 目录，或执行：

```bash
cd android
gradle assembleRelease
# 产物位置：android/app/build/outputs/apk/release/app-release.apk
```
