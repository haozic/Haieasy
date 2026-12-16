# 版本更新记录（Changelog）

本项目采用语义化版本号（[Semantic Versioning](https://semver.org/lang/zh-CN/)），所有可直接安装的成品包均发布在 [GitHub Releases](https://github.com/wrlm/Haieasy/releases)。

---

## [v1.0.1] - 2026-12-16

安全隔离升级：避免不同用户在同办公环境因共用默认 Token 造成录音卡互连。

### 新增与改进（Changed & Added）
- **首次打开自动生成本机专属随机 Token（Android + iOS）**：
  - 全新安装首次打开 App 时，使用系统密码学安全随机数自动生成 `r1_<16位随机字母数字>` 专属凭证并持久化保存，确保每位用户的录音卡互不串连；
  - **老用户无感平滑升级**：检测到本地已存在历史已连设备缓存时，自动沿用原默认凭证并固化保存，升级后不断连。
- **设置页设备鉴权增强（Android + iOS）**：
  - 新增一键 **「复制凭证」**（方便换机或与桌面 Python 端互通）、**「重新生成专属随机凭证」**（带安全提示）以及 **「使用通用兼容凭证 (`haieasy_local_token_2026`)」** 快捷入口。

---

## [v1.0.0] - 2026-12-15

首个跨平台完整正式版，同时提供 **Android APK**、**iOS IPA** 与 **Python 桌面端（Windows / macOS / Linux）**。

### 新增（Added）
- **原生 Android 客户端（`android/`）与云端 APK 自动构建**：
  - 全新 Kotlin + Jetpack Compose（Material 3）三 Tab 极简界面（录音卡 / 本地录音 / 设置）；
  - 完整复刻 BLE 接管协议（Android 8～16 蓝牙权限兼容、无应答写 `2bb1`、MTU 512 协商、自动校时、实体键录音态同步、U 盘模式、单删与多选批量删除/导出）；
  - **Android 10+ 一键自动加入录音卡 Wi-Fi 热点**（原生 `WifiNetworkSpecifier`）+ 内置零外部依赖 RFC 6455 WebSocket 服务端（TCP `8081`）；
  - 原生 `MediaPlayer` 播放/倍速/分享，集成阿里云百炼（`paraformer-v2` 说话人时间轴 / `qwen3-asr-flash` 自动无损 MP3 分片）与 OpenAI 兼容云转写；
  - 新增 `.github/workflows/build-apk.yml`，自动产出免签名过期烦恼的 `R1Note-android.apk`。
- **iOS 端侧 CoreML 常用说话人声纹识别**：
  - 内置阿里达摩院 **3D-Speaker CAM++（16 kHz 中英 192 维）** CoreML FP16 模型（约 14 MB）与纯 Swift `vDSP` Kaldi FBank 特征提取器；
  - 在会议文稿中点击任意说话人标签即可整篇批量改名并提取本机声纹（支持每人物最多融合 8 条样本，不上传云端），下次新录音转写后自动认出真实姓名；
  - 支持对历史已转写录音一键离线「识人」，并在设置页新增「常用说话人声纹库」管理与灵敏度调节。
- **卡内与本地双端多选批量删除**：
  - 录音卡页支持多选/全选一键批量删除与批量导出选中；
  - 本地录音页支持多选一键批量删除（自动清理关联的 `.txt` 转写文稿）。

### 修复（Fixed）
- **修复删光最后一个卡内录音后列表残留的问题**：仅在设备处于录音中时保留列表缓存；空闲态 `SESSION_LIST` 返回空包或无回包时正确清空列表，并在收到删除确认后立即同步移除。
- **优化说话人标签点击热区**：解除外层卡片跳播手势对说话人按钮的拦截，扩大整个「说话人 + 编辑图标」胶囊的可点区域。

---

## 早期开发演进（2026-12-08 ~ 2026-12-10）

### 2026-12-10 · 语音转写、时间戳校准与实体按键状态同步 (`642fe52`)
- **iOS 多引擎语音转写**：新增 Apple 端侧离线转写（iOS 26+ `SpeechAnalyzer` / 旧版 `SFSpeechRecognizer`）、阿里云百炼 `qwen3-asr-flash`（纯 Swift 无损 MP3 帧边界自动分片）、阿里云百炼 `paraformer-v2`（临时 OSS 直传 + 说话人分离 + 句级毫秒时间戳点击跳播）及 OpenAI 兼容 Whisper 多配置管理。
- **硬件时间戳校准**：实机抓包确认 `TIME (cmd=4)` 写入 `(unix_utc, tz_hours)` 后固件将 `sessionId` 存为本地挂钟秒数，修正 iOS 与 Python 端 +8h 偏移。
- **实体按键录音状态同步**：接入 `STATUS (cmd=3)` 9 字节状态块识别实体键录音中态（`0x03`），避免录制期间拉取列表报错，收到停录推送 `cmd=23` 后自动刷新。

### 2026-12-08 · 极简 UI 重构与 Wi-Fi 8081 实机打通 (`f6a06a3` ~ `bee36e4`)
- **实机验证 Wi-Fi TCP 8081 高速传输**：修正实机固件鉴权回包 `cmder=2 {"Status":1}`（大写 `S`）、防 1.5s 死循环保护与纯文本 `"client ping"` / `"server pong"` 心跳，Python 与 iOS 双端实机跑通。
- **修复存储容量单位 1024× 偏差**：实机确认 `SYSTEM_SPACE (cmd=6)` 返回单位为 **KB** 而非字节（64 GB 卡格式化约 `58.25 GB`）。
- **iOS 极简界面重设计**：暗钛金硬件主卡、独立播放/导出按钮、悬浮毛玻璃播放条、独立日志页与原生 App 图标。
- **开源初版发布**：完成 HaiEasy AI Note / R1 协议逆向文档、安全接管指南、Python 图形界面与命令行工具、零第三方依赖 iOS 源码及 GitHub Actions 无签名 IPA 自动构建。
