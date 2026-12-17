# HaiEasy AI Note / R1 录音卡开源救援仓库（脱离官方服务器完全自救指南）

> **致遇到同样问题的朋友：**
> 由于厂商服务器（`ainote.zt357.com` / `agent.zt357.com`）已关停，官方 App 在进入设备时会因为拿不到云端授权码而彻底“假死”。其实录音卡硬件本体完全正常——**所有蓝牙（BLE）通讯、U 盘切换、远程录音与音频导出协议全部保存在设备固件与本地协议中，完全不需要任何厂商服务器即可继续长期使用！**

本仓库提供完整的 **硬件协议逆向文档**、**Windows / macOS / Linux 桌面图形界面与命令行工具（Python）**、**纯原生 iOS App 源码（SwiftUI + CoreML 端侧声纹）** 以及 **原生 Android App 源码与云端自动构建 APK（Kotlin + Jetpack Compose）**，拿到即可直接救活设备。

> 📦 **直接下载安装包**：前往 [GitHub Releases](https://github.com/wrlm/Haieasy/releases) 一键获取最新版 `R1Note-android.apk` 与 `R1Note-unsigned.ipa` ｜ 查看完整版本历史：[CHANGELOG.md](CHANGELOG.md)

---

## ⚠️ 救砖前必读（保护旧录音！）

**在操作任何“解绑”按钮之前，请先花 10 秒看这条警告：**

1. **先做只读探测（`probe`）**：先查清楚设备当前的绑定状态（`isBind`）。如果 `isBind == 0`，**直接用任意本地 Token 绑定即可，完全不需要解绑！**
2. **如果卡里还有未备份的重要旧录音，且设备 `isBind != 0`**：
   - 官方固件在收到强制解绑指令 **`UNBIND (01 05 00 01)`** 后，**可能会出于隐私保护自动清空闪存里的原有录音**！
   - 若旧录音非常重要，请先从你**以前绑定过该卡的旧手机**本地提取原绑定 `token`：
     - **旧安卓手机**（如可访问 App 私有目录）：查找 `SharedPreferences` 中 `BleUtils` 存储的 `'ssn_device112'` 与 `'token'` 键；
     - **旧 iPhone**（若未卸载 App）：连电脑通过 Apple Devices / iTunes 做**加密本地备份**，再用备份查看工具翻找对应 App 沙盒下的 `Library/Preferences/*.plist`；
   - 拿到原 `token` 后直接通过 `--token` 传入即可无损导出旧录音。
3. **如果旧手机已丢、卡已彻底变砖、或确定卡内无重要旧录音**：再使用本仓库的 **解绑接管功能（`takeover --yes-i-understand-unbind` 或 GUI 里的「解绑并接管」）**，一次解除对旧服务器的死锁，重新绑定到你自己的本地 Token！之后卡片就永久归你本地控制了。

> 另外注意：**插 Type-C 数据线出现的 `USB\VID_3654&PID_5155`（串口 COMx）报错 `Firstly, you must execute START command` 是芯片厂产线测试口，并非 App 数据通道**，请勿在串口盲猜，直接用蓝牙（BLE）连接即可！

---

## 支持设备范围

凡是使用同方案（杰理蓝牙协议 `0x1910` 服务 / `0xF360` 厂商广播）的型号理论上均兼容（实机已完整验证 **恒智易 `Haieasy AI Note / R1 Note`**）：
- `Haieasy`（`Haieasy AI Note XXXX`）
- `REC-NOTE` / `Nami AI Note` / `录音笔` / `360-AINOTE` / `Haibot AI` / `BOTSLAB-AINOTE`

---

## 快速上手 A：电脑版桌面端 & 命令行（Windows / macOS / Linux）

### 1. 环境准备（需 Python 3.10+ 与电脑蓝牙）
```bash
cd python
pip install -r requirements.txt
```
*(Windows 用户可直接双击 `python/start_gui.bat`，会自动检查安装 `bleak` 并启动图形界面。)*

### 2. 启动图形界面（推荐新手）
```bash
python python/r1_gui.py
```
界面支持：
- **只读探测**（零写入，先看 `isBind` 与当前 Token 能否通过）；
- **连接设备 / 解绑并接管**（解绑前有弹窗二次警告，接管后自动生成 `python/token.json`）；
- **导出 MP3 录音**（支持 **BLE** 约 `20 KB/s` 与 **Wi-Fi 热点高速传输 TCP `8081`** 双通道；实机验证导出的 `.avo` 本质为标准 **MPEG2 Layer III MP3, 16 kHz, 64 kbps**，自动保存为 `.mp3` 直接可听）；
- **Wi-Fi 热点一键开启/监听/关闭**：自动根据 `productKey` 与 `deviceName` 推算热点 SSID 与密码，一键复制密码、启动本地 WebSocket Server 并在认证后自动切换高速导出与删除；
- **远程开始/结束录音**、**开启/关闭 U 盘模式**（注：U 盘模式开启期间设备无法录音，日常请关闭）、**删除设备文件**。

### 3. 命令行极速操作（适合批量或自动化）
```bash
# 1) 扫描附近设备
python python/r1_cli.py scan

# 2) 安全只读探测（查看 deviceName、isBind 与电量）
python python/r1_cli.py probe

# 3) 若 isBind=0 直接接管；若 isBind!=0 且确定可以清理旧绑定，显式确认解绑接管：
python python/r1_cli.py takeover --yes-i-understand-unbind

# 4) 查看设备上的录音列表
python python/r1_cli.py list

# 5) 导出全部录音到本地 python/downloads/（BLE 常规通道，自动保存为 .mp3）
python python/r1_cli.py download --all

# 6) 使用官方 Wi-Fi 热点高速传输通道导出（先经 BLE 开启热点，再监听 TCP 8081）
python python/r1_cli.py wifi --all --close-wifi

# 7) 若已手动连上设备热点，也可纯 Wi-Fi 模式直接等待设备接入（无需电脑蓝牙）
python python/r1_cli.py wifi --no-ble --all

# 8) 可选：开启 / 关闭 U 盘模式
python python/r1_cli.py usb on
python python/r1_cli.py usb off
```

> 请妥善保管接管后生成的 `python/token.json`！以后在手机或另一台电脑上继续连接时，只需使用里面相同的 `raw_token`，即可多端免解绑直接互通。

---

## 快速上手 B：iPhone 纯原生客户端（[ios/](ios)）

`ios/` 目录内置了一套零第三方依赖的 SwiftUI iOS 客户端（`R1Note`）：
- **无第三方库**：内置纯 Apple `Network.framework`（`NWListener` + `NWProtocolWebSocket`）Wi-Fi 热点高速传输、`AVAudioPlayer` 原生 MP3 直播、实机实体按键录音同步与时间戳校准、**卡内/本地双端多选批量删除**、**端侧 CoreML Silero VAD v5 静音无损裁剪**，以及 **多引擎语音转写 + 端侧 CoreML `CAM++` 常用说话人声纹自动识别**（支持 Apple 端侧转写、阿里云百炼 `paraformer-v2` / `qwen3-asr-flash` 与任意 OpenAI 兼容端点，支持自定义提示词、扩展 JSON 参数与自定义请求头）；
- **免费个人 Apple ID 即可自签安装（无需购买 ¥688 开发者账号）**：
  - **有 Mac**：打开 `ios/R1Note.xcodeproj`，在 `Signing & Capabilities` 选自己的个人 Apple ID，改个专属 `Bundle Identifier` 后插上 iPhone 按 `Cmd + R` 运行（个人免费证书每 7 天续签一次，已保存的录音不会丢）；
  - **只有 Windows + iPhone（无 Mac）**：Fork 本仓库后在 GitHub Actions 运行 `.github/workflows/build-ipa.yml`，下载生成的无签名 `R1Note-unsigned.ipa`，在 Windows 上通过 **Sideloadly / AltStore** 用个人 Apple ID 自签装入 iPhone。

### 免费账号续签

免费 Apple ID 签名通常每 7 天过期。推荐通过 **AltStore Classic + 电脑上的 AltServer** 在同一局域网尝试后台续签。电脑需保持运行 AltServer，开启 Wi-Fi 同步；也可通过 USB 连接手动刷新。后台刷新不保证每次成功，请留意剩余天数。

详细步骤见 [iOS 自动续签与故障排查](ios/README.md#免费账号自动续签推荐-altstore-classic)。续签时请勿先卸载 App，建议提前备份本地录音和文稿。

---

## 快速上手 C：Android 纯原生客户端（[android/](android)）

`android/` 目录提供完整的 **Kotlin + Jetpack Compose** 原生安卓客户端（支持 Android 8.0+，无证书过期烦恼）：
- **一键自动加入录音卡 Wi-Fi 热点**（Android 10+ 原生 `WifiNetworkSpecifier` 弹窗直连）+ 内置 TCP `8081` 高速 WebSocket 服务端；
- 完整支持 BLE 扫描连接、自动校时、实体按键录音同步、U 盘模式、**多选批量删除/批量导出**、本地 MP3 播放倍速分享、**端侧 ONNX Silero VAD v5 静音无损裁剪**，以及 **阿里云百炼（`paraformer-v2` 说话人+时间戳 / `qwen3-asr-flash` 自动分片）与 OpenAI 兼容云转写**（支持自定义提示词、扩展 JSON 参数与自定义请求头）；
- **零环境直接装 APK**：前往 [GitHub Releases](https://github.com/wrlm/Haieasy/releases)（或 Actions → `Build Android APK`）下载 `R1Note-android.apk` 直接安装到手机即可使用（约 `9.4 MB`，仅打包主流 64 位 `arm64-v8a` 架构并启用 R8 与原生库压缩瘦身，详见 [android/README.md](android/README.md)）。

---

## 🎙️ 云端转写与自定义模型高级参数使用说明

iOS 与 Android 端均内置了 **端侧 Silero VAD v5 静音裁剪**（默认开启，可在「设置 → 转写引擎」调整 `2s / 3s / 5s` 阈值或关闭；纯底噪/空白录音会直接拦截不扣费，并保留「忽略检测，仍强制上传」兜底按钮）以及多套云端转写端点管理。

### 自定义高级参数与请求头（iOS + Android 通用）

进入 **「设置 → 转写引擎 → 点击任意云端配置 → 展开『高级参数与请求头（可选）』」**，以下三项均默认留空，不填即保持默认请求行为：

1. **提示词 / 热词（Prompt）**
   - 直接填写人名、公司名、行业术语或会议主题（普通文本，无需 JSON）；
   - **OpenAI 兼容 / 自建 Whisper**：自动作为表单字段 `prompt` 发送；
   - **阿里云百炼 `qwen3-asr-flash`**：自动填入 `system` 语境提示；
   - *(注：`paraformer-v2` 不支持自由文本提示词，请在下方 JSON 中配置 `vocabulary_id`。)*
2. **自定义扩展参数（JSON 对象，保存前自动校验格式）**
   - 按协议自动合并进请求体，并**允许覆盖默认值**；将某个默认字段设为 `null` 可从请求中**彻底移除**该字段（例如 `{"language": null}`）：
   - **OpenAI 兼容 / Groq / 自建 Faster-Whisper**（展开为 `multipart/form-data` 字段；键名以 `[]` 结尾的数组会自动拆分为同名多字段）：
     ```json
     {"temperature": 0, "beam_size": 5, "vad_filter": true}
     ```
   - **阿里云百炼 `paraformer-v2`**（合并至 `parameters`，如指定说话人数、去口语词、绑定热词表）：
     ```json
     {"speaker_count": 2, "disfluency_removal_enabled": true, "vocabulary_id": "your-vocab-id"}
     ```
   - **阿里云百炼 `qwen3-asr-flash`**（合并至 `parameters` / `asr_options`）：
     ```json
     {"enable_itn": false, "enable_lid": true}
     ```
3. **自定义请求头（JSON 对象，保存前自动校验格式）**
   - 用于自建反代、非标鉴权头或 Cloudflare Access 等场景（不会覆盖 multipart 边界头）：
     ```json
     {"X-API-Key": "your-secret", "CF-Access-Client-Id": "xxxx"}
     ```

---

## 🔐 老用户更换专属 Token 与多端互通指南

从 `v1.0.1` 起，iOS 与 Android 端**全新安装首次打开**会自动生成本机专属随机 Token（`r1_<16位随机字符>`），避免同办公环境多人共用默认 Token 造成录音卡互连；而**老版本覆盖升级**会自动沿用你原有的 Token（如 `haieasy_local_token_2026`），确保升级后不断连。

如果老用户想从旧的通用 Token 切换为个人专属随机 Token，请按以下 4 步安全换绑：

1. **先导出卡内重要录音（必做）**：用当前旧 Token 正常连接录音卡，把未备份的录音全部导出到手机或电脑本地。
   - ⚠️ 受录音卡硬件固件限制，更换绑定 Token 必须执行一次解绑，**解绑可能会清空卡内剩余录音**。
2. **保持蓝牙连接状态执行解绑**：进入 App **「设置 → 诊断与维护 → 强制解绑设备 (UNBIND)」** 并确认。卡片收到指令后会清除旧绑定并断开蓝牙。
3. **生成新的专属随机 Token**：进入 **「设置 → 设备鉴权」** 点击 **「重新生成专属随机凭证」**（也可自行输入任意字符串）。
4. **重新连接录音卡完成绑定**：回到 **「录音卡」** 页面重新连接。卡片处于未绑定状态时会自动写入新 Token 完成绑定，此后他人用默认 Token 将无法连接你的设备。

> 💡 **换新手机 / 自签重装防丢配置 / 多端互通**：进入 App **「设置 → 配置备份与恢复」** 可一键导出 `.json` 配置文件或复制配置文本（包含设备 Token、全部云转写端点/API Key/高级参数、VAD 设置及 iOS 常用说话人声纹库，支持 **iOS ↔ Android 互通**）；仅与桌面 `python/token.json` 互通时，也可在「设置 → 设备鉴权」点「复制」填入 `raw_token`。

---

## 技术文档索引

- 完整蓝牙与 Wi-Fi 协议逆向规范：[docs/PROTOCOL.md](docs/PROTOCOL.md)
- 实机验证记录与三大固件细节纠正：[docs/HARDWARE_VERIFICATION.md](docs/HARDWARE_VERIFICATION.md)
- iOS 客户端编译与自签说明：[ios/README.md](ios/README.md)
- Android 客户端与 APK 获取说明：[android/README.md](android/README.md)
- 版本更新记录：[CHANGELOG.md](CHANGELOG.md)

---

## 免责声明与开源许可

- 本项目所有文档与代码均以硬件互操作性研究与个人购买设备的自救恢复为目的，基于合法公开客户端分析与个人自有设备实测整理，**不包含任何原厂专有二进制安装包或云端内容**。
- 在确认卡内数据安全前，请务必先使用只读 `probe` 模式；因使用强制解绑或删除指令造成的数据损失需由使用者自行评估与承担。
- 代码以 [MIT License](LICENSE) 开源，欢迎同型号或同方案（`REC-NOTE` / `Nami AI Note` / `360-AINOTE` / `BOTSLAB-AINOTE` 等）用户提交 PR 补充兼容细节！
