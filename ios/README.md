# HaiEasy R1 自用 iOS 客户端（`R1Note`）

纯原生、零第三方依赖的 SwiftUI iOS 客户端（`SwiftUI` + `CoreBluetooth` + `Network` + `CryptoKit` + `AVFoundation` + `Speech`），让已停服的 **HaiEasy AI Note / R1 Note** 在 iPhone 上继续独立使用，并支持本地与云端语音转写。

---

## 主要特性

1. **严格适配实机协议**：
   - 写特征 `00002bb1-...` 全程采用 `.withoutResponse`；
   - 两段式握手，动态从第 1 步 `SSN` 计算 `productCode`；
   - 默认不自动触发 `UNBIND`，避免误清设备闪存内旧录音（仅在「设置」页提供带二次警告的手动排障开关）。
2. **BLE + Wi-Fi 热点双通道同步（实机验证通过，兼容免费 Apple ID）**：
   - **BLE 常规通道**：按 `9000B` 分片 + 字节覆盖位图稳定导出；
   - **Wi-Fi 热点高速传输**：基于系统 `Network.framework`（`NWListener` + `NWProtocolWebSocket`）在本地监听 `TCP 8081`，已适配实机 `cmder=2 {"Status":1}` 鉴权与 `"client ping"` 文本心跳；由于 Apple 限制自动加入热点的 `NEHotspotConfiguration` 仅付费开发者账号可用，本 App 在免费个人 Apple ID 下采用一键开热点 + 自动复制密码方案（首次连过热点后 iOS 会记住密码，之后从控制中心长按 Wi-Fi 1 秒即可切入）。
3. **原生 MP3 下载与播放（播放与导出独立操作）**：
   - 实机验证 R1 导出流本质就是标准 MP3，`AVAudioPlayer` 原生直播、支持进度拖动、快进/快退 10 秒与 `1.0x / 1.25x / 1.5x / 2.0x` 倍速；
   - 设备页与本地库均将 **播放/暂停** 与 **导出/分享** 独立分离，导出不强制自动播放；
   - 支持系统 `ShareLink` 分享到微信/隔空投送，并开启 `UIFileSharingEnabled`（可在 iPhone 自带 **「文件」→「我的 iPhone」→「R1Note」→「Recordings」** 中直接访问），附带原生 App 图标与独立日志页（支持一键复制）。
4. **硬件状态与时间戳精准校准**：
   - 自动校正 R1 固件 `sessionId` 本地挂钟时间戳偏移；
   - 连接时查询 `STATUS (cmd=3)` 实时识别实体按键录音状态，停录推送 `cmd=23` 后自动刷新容量与文件列表。
5. **多引擎语音转写 + 端侧 CAM++ 常用说话人声纹识别**：
   - **Apple 手机本地转写**：iOS 26+ 优先调用原生端侧 `SpeechAnalyzer` / `SpeechTranscriber`，旧系统自动回退 `SFSpeechRecognizer`，零费用离线可用；
   - **阿里云百炼会议转写（`paraformer-v2`）**：整段直传百炼临时 OSS，异步返回**句级毫秒时间戳 + 多说话人分离**，文稿页自动渲染彩色说话人时间轴，点击正文/时间跳转播放；
   - **端侧 CoreML 常用说话人声纹库（`CAMPlus.mlpackage`，约 14 MB）**：内置阿里达摩院 3D-Speaker CAM++ 中英 16 kHz 192 维声纹模型 + 纯 Swift `vDSP` Kaldi FBank。在文稿中点击任意「说话人 1 ✎」标签即可整篇批量改名并记住本机声纹（支持最多 8 条样本融合，越用越准），下次新录音转写后自动认出真实姓名，也支持对历史录音一键离线「识人」；
   - **阿里云百炼极速转写（`qwen3-asr-flash`）**：内置纯 Swift **无损 MP3 帧边界自动分片器**（每 2.5 分钟自动切片流式出字），长录音无需手动切割；
   - **端侧 CoreML Silero VAD v5 静音裁剪（`SileroVAD.mlpackage`，约 1.2 MB）**：云转写前在本地自动过滤纯底噪/空白录音（支持一键强制上传兜底），无损裁剪长静音段（默认 `> 3s`）并精确将云端句级时间戳还原回原录音真实时间，兼顾省费与声纹对齐；
   - **OpenAI 兼容接口（Whisper / Groq / 自建 Faster-Whisper / Whisper.cpp）**：支持自定义端点、模型与 API Key，所有云端配置均支持**提示词/热词、自定义扩展 JSON 参数与自定义 HTTP 请求头**，可在「设置 → 语音转写引擎」保存多套配置随时切换。
6. **卡内与本地双端多选批量删除**：
   - 录音卡页与本地录音页均支持点击「选择」多选/全选，一键批量删除或批量导出（同步清理配对 `.txt` 文稿），并修复了删光最后一条卡内录音后列表不清空的问题。

---

## 编译与安装（无需付费苹果开发者账号）

### 方式 A：在 Mac 上用 Xcode 直接安装（免费个人 Apple ID 即可）
1. 打开 `ios/R1Note.xcodeproj`；
2. 选中 `R1Note` 靶标 → `Signing & Capabilities`：
   - `Team` 选择你自己的个人 Apple ID；
   - 将 `Bundle Identifier`（默认 `com.personal.r1note`）修改为含个人标识的名称（例如 `com.yourname.r1note`）；
3. USB 连接 iPhone，按 `Cmd + R` 运行安装；
4. 首次安装需在 iPhone **设置 → 通用 → VPN 与设备管理** 信任个人证书（iOS 16+ 需开启 **隐私与安全性 → 开发者模式**）。个人免费证书有效期为 7 天，到期重新插线覆盖签名即可，手机内已下载的录音文件不会丢失。

### 方式 B：只有 Windows + iPhone（通过 GitHub Actions 云端打包）
1. Fork 本仓库或在私有仓库开启 Actions；
2. 进入仓库 **Actions** 页面运行 `Build Unsigned iOS IPA`（工作流文件位于 `.github/workflows/build-ipa.yml`）；
3. 下载编译产物并解压得到 `R1Note-unsigned.ipa`；
4. 在 Windows 上用 **Sideloadly** 或 **AltStore**（使用个人免费 Apple ID）自签安装到 iPhone。

---

## 云端转写自定义参数与请求头

进入 **「设置 → 语音转写 → 转写引擎与云端点 → 编辑任意远程配置 → 展开『高级参数与请求头（可选）』」**（默认留空不生效，填写后会实时校验 JSON 语法）：

- **提示词 / 热词 (`Prompt`)**：直接输入人名或专有名词；OpenAI 兼容接口作为 `prompt` 发出，百炼 `qwen3-asr-flash` 写入 `system` 语境提示。
- **自定义扩展参数 (`JSON`)**：合并并可覆盖请求默认字段（设为 `null` 可移除默认字段）：
  - OpenAI / 自建 Whisper：`{"temperature": 0, "beam_size": 5, "vad_filter": true}`
  - 百炼 `paraformer-v2`：`{"speaker_count": 2, "disfluency_removal_enabled": true, "vocabulary_id": "xxx"}`
  - 百炼 `qwen3-asr-flash`：`{"enable_itn": false}`
- **自定义请求头 (`JSON`)**：适用于自建网关、非标鉴权头或 Cloudflare Access，如 `{"X-API-Key": "xxx"}`。

---

## 设备 Token 管理、老用户换绑与多端互通

- **新安装用户**：首次打开 App 会自动生成本机专属随机 Token（`r1_<16位随机字符>`），避免同环境他人设备串连。
- **与桌面端 `python/token.json` / 换机互通**：如果你已用电脑端或另一台手机接管过录音卡，点 **「设置 → 设备鉴权 → 复制」** 备份当前 Token，或直接填入桌面端 `token.json` 中的 `raw_token` 即可免解绑互通（如旧设备使用的是通用凭证，也可点「使用通用兼容凭证」一键切回）。
- **老用户从通用 Token 换为专属随机 Token（4 步）**：
  1. **先导出卡内重要录音**：用当前旧 Token 连上录音卡，将所有未备份的录音下载到手机本地（⚠️ 固件执行解绑后可能会清空卡内剩余录音）；
  2. **执行一次解绑**：保持蓝牙连接状态，在 **「设置 → 诊断与维护」** 点击 **「强制解绑设备 (UNBIND)」** 并确认，设备会清空旧绑定并断开蓝牙；
  3. **生成新凭证**：在 **「设置 → 设备鉴权」** 点击 **「重新生成专属随机凭证」**；
  4. **重新连接绑定**：回到 **「录音卡」** 页重新连接，卡片会自动写入新 Token 完成绑定。


## 免费账号自动续签（推荐 AltStore Classic）

免费 Apple ID 安装的应用通常在 7 天后过期。AltStore Classic 可借助电脑上的 AltServer 在后台尝试刷新签名。电脑关机、网络隔离或 iOS 未安排后台刷新时，需要手动处理。

1. 从 [AltStore 官网](https://altstore.io/) 下载 AltServer，在 Mac 或 Windows 上安装并运行。按官方指南完成依赖安装。
2. 用 USB 连接并信任 iPhone。在 Finder（Mac）或 iTunes（Windows）中启用 Wi-Fi 同步。按系统提示开启 iPhone 开发者模式，并信任开发者。
3. 在 AltServer 中选择 **Install AltStore**，使用自己的 Apple ID 安装 AltStore。
4. 下载本项目 Actions 生成的 `R1Note-unsigned.ipa`，保存到 iPhone 的「文件」。打开 AltStore 的 **My Apps → +**，选择 IPA 安装。
5. 保持电脑运行 AltServer，手机和电脑连接可互相通信的同一局域网。在 AltStore 设置中开启后台刷新，定期查看 My Apps 中 R1Note 的剩余天数。也可点击 **Refresh All** 手动刷新。

官方操作指南：[Mac 安装](https://faq.altstore.io/altstore-classic/how-to-install-altstore-macos) · [Windows 安装](https://faq.altstore.io/altstore-classic/how-to-install-altstore-windows) · [续签与故障排查](https://faq.altstore.io/altstore-classic/troubleshooting-guide)。

### 续签失败怎么办

- 检查 AltServer 是否运行、Wi-Fi 同步是否启用、防火墙是否允许局域网连接。必要时用 USB 连接后刷新。
- 如果 AltStore 本身已过期，使用 AltServer 重新覆盖安装 AltStore，尽量保持原 Apple ID，再刷新 R1Note。
- 续签通常保留应用数据。**不要先卸载 R1Note**，卸载可能删除本地录音、文稿和设置。建议定期通过「文件」→「我的 iPhone」→「R1Note」→「Recordings」或分享功能将录音备份到电脑或其他安全位置；同时可在 **「设置 → 配置备份与恢复」** 提前导出 `.json` 配置文件（或复制配置文本到备忘录），即使重装或更换 Bundle ID 也能一键恢复设备 Token、全部云端转写 Key/参数与常用说话人声纹库。
- 更新 IPA 时尽量保持原 Apple ID、Team 和 Bundle Identifier；签名身份变化可能导致无法覆盖安装。免费账号通常最多同时启用 3 个侧载应用，AltStore 也占一个名额。
