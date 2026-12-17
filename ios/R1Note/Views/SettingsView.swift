import SwiftUI
import UIKit
import UniformTypeIdentifiers

// MARK: - 跨端通用配置备份模型（iOS / Android 互通，v1）

struct R1ConfigBackup: Codable {
    static let formatTag = "r1note_config"
    static let currentVersion = 1

    struct BLEConfig: Codable {
        var rawToken: String
        var useDirectTokenBytes: Bool
        var scanAllDevices: Bool
    }

    struct TranscriptionConfig: Codable {
        var selectedEngineID: String?
        var selectedLanguage: String?
        var vadTrimEnabled: Bool?
        var vadMinSilenceSeconds: Double?
        var cloudProfiles: [CloudTranscriptionProfile]?
    }

    struct VoiceprintConfig: Codable {
        var isAutoMatchEnabled: Bool?
        var sensitivity: String?
        var profiles: [SpeakerVoiceprint]?
    }

    var format: String
    var version: Int
    var exportedAt: String
    var platform: String
    var ble: BLEConfig?
    var transcription: TranscriptionConfig?
    var voiceprints: VoiceprintConfig?

    @MainActor
    static func capture(
        ble: R1BluetoothManager,
        speech: SpeechTranscriptionManager,
        voiceprints: VoiceprintManager
    ) -> R1ConfigBackup {
        let iso = ISO8601DateFormatter()
        return R1ConfigBackup(
            format: formatTag,
            version: currentVersion,
            exportedAt: iso.string(from: Date()),
            platform: "ios",
            ble: BLEConfig(
                rawToken: ble.rawToken,
                useDirectTokenBytes: ble.useDirectTokenBytes,
                scanAllDevices: ble.scanAllDevices
            ),
            transcription: TranscriptionConfig(
                selectedEngineID: speech.selectedEngineID,
                selectedLanguage: speech.selectedLanguage.rawValue,
                vadTrimEnabled: speech.vadTrimEnabled,
                vadMinSilenceSeconds: speech.vadMinSilenceSeconds,
                cloudProfiles: speech.cloudProfiles
            ),
            voiceprints: VoiceprintConfig(
                isAutoMatchEnabled: voiceprints.isAutoMatchEnabled,
                sensitivity: voiceprints.sensitivity.rawValue,
                profiles: voiceprints.profiles
            )
        )
    }

    func encodePrettyJSON() throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        return try encoder.encode(self)
    }

    static func decode(from data: Data) throws -> R1ConfigBackup {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let parsed: R1ConfigBackup
        do {
            parsed = try decoder.decode(R1ConfigBackup.self, from: data)
        } catch {
            // 兼容数值时间戳日期格式
            let fallback = JSONDecoder()
            parsed = try fallback.decode(R1ConfigBackup.self, from: data)
        }
        guard parsed.format == formatTag else {
            throw NSError(domain: "R1Backup", code: 400, userInfo: [NSLocalizedDescriptionKey: "不是有效的 R1Note 配置备份文件"])
        }
        return parsed
    }

    var previewSummary: String {
        var lines: [String] = []
        if let token = ble?.rawToken.trimmingCharacters(in: .whitespacesAndNewlines), !token.isEmpty {
            let masked = token.count > 10 ? "\(token.prefix(6))...\(token.suffix(4))" : token
            lines.append("• 设备 Token：\(masked)")
        }
        if let count = transcription?.cloudProfiles?.count {
            lines.append("• 云端转写配置：\(count) 个")
        }
        if let vadOn = transcription?.vadTrimEnabled {
            let sec = Int((transcription?.vadMinSilenceSeconds ?? 3.0).rounded())
            lines.append("• 端侧 VAD：\(vadOn ? "开启（\(sec)秒+）" : "关闭")")
        }
        if let vpCount = voiceprints?.profiles?.count, vpCount > 0 {
            lines.append("• 常用说话人声纹：\(vpCount) 人")
        }
        if lines.isEmpty {
            lines.append("• 未包含可恢复项")
        }
        return lines.joined(separator: "\n") + "\n\n导入后将覆盖本机现有配置，不会删除已保存的本地录音和文稿。"
    }

    @MainActor
    func apply(
        ble: R1BluetoothManager,
        speech: SpeechTranscriptionManager,
        voiceprints: VoiceprintManager
    ) {
        if let b = self.ble {
            let trimmedToken = b.rawToken.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedToken.isEmpty {
                ble.rawToken = trimmedToken
            }
            ble.useDirectTokenBytes = b.useDirectTokenBytes
            ble.scanAllDevices = b.scanAllDevices
        }
        if let t = self.transcription {
            if let langStr = t.selectedLanguage, let lang = TranscriptLanguage(rawValue: langStr) {
                speech.selectedLanguage = lang
            }
            if let vadOn = t.vadTrimEnabled {
                speech.vadTrimEnabled = vadOn
            }
            if let vadSec = t.vadMinSilenceSeconds, vadSec >= 1.5 {
                speech.vadMinSilenceSeconds = vadSec
            }
            if let profiles = t.cloudProfiles, !profiles.isEmpty {
                speech.replaceAllCloudProfiles(profiles, selectedEngineID: t.selectedEngineID)
            } else if let sel = t.selectedEngineID {
                speech.replaceAllCloudProfiles([], selectedEngineID: sel)
            }
        }
        if let v = self.voiceprints {
            if let autoMatch = v.isAutoMatchEnabled {
                voiceprints.isAutoMatchEnabled = autoMatch
            }
            if let sensStr = v.sensitivity, let sens = VoiceprintSensitivity(rawValue: sensStr) {
                voiceprints.sensitivity = sens
            }
            if let vpProfiles = v.profiles {
                voiceprints.replaceAllProfiles(vpProfiles)
            }
        }
    }
}

struct R1ConfigBackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    var data: Data

    init(data: Data) {
        self.data = data
    }

    init(configuration: ReadConfiguration) throws {
        self.data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

struct SettingsView: View {
    @EnvironmentObject private var ble: R1BluetoothManager
    @EnvironmentObject private var speech: SpeechTranscriptionManager
    @EnvironmentObject private var voiceprints: VoiceprintManager
    @State private var showUnbindAlert = false
    @State private var copiedToken = false
    @State private var showRegenerateTokenAlert = false
    @State private var showConfigExporter = false
    @State private var exportDocument: R1ConfigBackupDocument?
    @State private var exportFilename = "R1Note_Config.json"
    @State private var showConfigImporter = false
    @State private var pendingImportBackup: R1ConfigBackup?
    @State private var backupNoticeTitle = ""
    @State private var backupNoticeMessage = ""
    @State private var showBackupNotice = false
    @State private var copiedBackup = false

    var body: some View {
        NavigationStack {
            Form {
                if ble.isReady {
                    Section("已连接设备") {
                        if let ssn = ble.ssnInfo {
                            LabeledContent("固件版本") {
                                Text("\(ssn.versionFlag)\(ssn.firmwareVersion)")
                                    .foregroundStyle(.secondary)
                            }
                        }

                        Toggle(isOn: Binding(
                            get: { ble.usbStatus?.isEnabled ?? false },
                            set: { newVal in
                                Task { await ble.setUSBMode(newVal) }
                            }
                        )) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("U 盘模式")
                                Text("连接电脑拷贝文件用，开启时无法录音")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .disabled(ble.downloadingSessionId != nil)
                    }
                }

                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("本地绑定凭证 (Token)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Spacer()
                            Button(copiedToken ? "已复制" : "复制") {
                                UIPasteboard.general.string = ble.rawToken
                                copiedToken = true
                                Task {
                                    try? await Task.sleep(nanoseconds: 1_500_000_000)
                                    copiedToken = false
                                }
                            }
                            .font(.caption.weight(.medium))
                            .buttonStyle(.borderless)
                        }
                        TextField("输入 raw_token", text: $ble.rawToken)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .font(.system(.body, design: .monospaced))
                    }

                    Toggle("直接使用 16 字节原始凭证", isOn: $ble.useDirectTokenBytes)

                    Button("重新生成专属随机凭证") {
                        showRegenerateTokenAlert = true
                    }

                    Button("使用通用兼容凭证 (\(R1Constants.defaultRawToken))") {
                        ble.rawToken = R1Constants.defaultRawToken
                        ble.useDirectTokenBytes = false
                    }
                    .foregroundStyle(.secondary)
                } header: {
                    Text("设备鉴权")
                } footer: {
                    Text("首次打开已自动生成本机专属随机 Token，避免与他人设备串连。换机或与电脑端互通时，点「复制」把同一串 Token 填到另一端即可。")
                }

                Section("语音转写") {
                    NavigationLink {
                        TranscriptionSettingsView()
                    } label: {
                        HStack {
                            Label("转写引擎与云端点", systemImage: "waveform.and.mic")
                            Spacer()
                            Text(speech.currentEngineDisplayName)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }

                    NavigationLink {
                        VoiceprintLibraryView()
                    } label: {
                        HStack {
                            Label("常用说话人声纹库", systemImage: "person.wave.2")
                            Spacer()
                            Text(voiceprints.profiles.isEmpty ? "未录入" : "\(voiceprints.profiles.count) 人")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                Section {
                    Button {
                        do {
                            let backup = R1ConfigBackup.capture(ble: ble, speech: speech, voiceprints: voiceprints)
                            let data = try backup.encodePrettyJSON()
                            let fmt = DateFormatter()
                            fmt.dateFormat = "yyyyMMdd"
                            exportFilename = "R1Note_Config_\(fmt.string(from: Date())).json"
                            exportDocument = R1ConfigBackupDocument(data: data)
                            showConfigExporter = true
                        } catch {
                            backupNoticeTitle = "导出失败"
                            backupNoticeMessage = error.localizedDescription
                            showBackupNotice = true
                        }
                    } label: {
                        Label("导出配置文件 (.json)", systemImage: "square.and.arrow.up")
                    }

                    Button {
                        do {
                            let backup = R1ConfigBackup.capture(ble: ble, speech: speech, voiceprints: voiceprints)
                            let data = try backup.encodePrettyJSON()
                            if let jsonText = String(data: data, encoding: .utf8) {
                                UIPasteboard.general.string = jsonText
                                copiedBackup = true
                                Task {
                                    try? await Task.sleep(nanoseconds: 1_800_000_000)
                                    copiedBackup = false
                                }
                            }
                        } catch {
                            backupNoticeTitle = "复制失败"
                            backupNoticeMessage = error.localizedDescription
                            showBackupNotice = true
                        }
                    } label: {
                        Label(copiedBackup ? "已复制配置 JSON 到剪贴板" : "复制配置文本到剪贴板", systemImage: copiedBackup ? "checkmark.circle.fill" : "doc.on.doc")
                    }

                    Button {
                        showConfigImporter = true
                    } label: {
                        Label("从文件导入配置 (.json)", systemImage: "square.and.arrow.down")
                    }

                    Button {
                        let raw = UIPasteboard.general.string?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                        guard !raw.isEmpty, let data = raw.data(using: .utf8) else {
                            backupNoticeTitle = "剪贴板为空"
                            backupNoticeMessage = "请先复制之前导出的 R1Note 配置 JSON 文本，再点击导入。"
                            showBackupNotice = true
                            return
                        }
                        do {
                            pendingImportBackup = try R1ConfigBackup.decode(from: data)
                        } catch {
                            backupNoticeTitle = "无法解析配置"
                            backupNoticeMessage = "剪贴板内容不是有效的 R1Note 配置备份（\(error.localizedDescription)）。"
                            showBackupNotice = true
                        }
                    } label: {
                        Label("从剪贴板一键导入", systemImage: "doc.on.clipboard")
                    }
                } header: {
                    Text("配置备份与恢复")
                } footer: {
                    Text("自签重装或换机前先导出备份，重装后一键导入即可恢复设备 Token、全部云转写配置与常用说话人声纹库（iOS / Android 互通）。备份含敏感凭证，请妥善保管。")
                }

                Section("蓝牙与文件") {
                    Toggle("扫描附近全部蓝牙设备", isOn: $ble.scanAllDevices)

                    if !ble.savedPeripheralID.isEmpty {
                        Button("忘记上次连接的录音卡") {
                            ble.savedPeripheralID = ""
                        }
                    }

                    LabeledContent("文件存储位置") {
                        Text("文件 → R1Note → Recordings")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Section("诊断与维护") {
                    NavigationLink {
                        CommunicationLogsView()
                    } label: {
                        HStack {
                            Label("通信日志", systemImage: "doc.text.magnifyingglass")
                            Spacer()
                            if !ble.logs.isEmpty {
                                Text("\(ble.logs.count)")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }

                    Button(role: .destructive) {
                        showUnbindAlert = true
                    } label: {
                        Label("强制解绑设备 (UNBIND)", systemImage: "exclamationmark.triangle")
                    }
                }
            }
            .navigationTitle("设置")
            .alert("确定要发送强制解绑 (UNBIND)？", isPresented: $showUnbindAlert) {
                Button("确认解绑", role: .destructive) {
                    Task { await ble.manualForceUnbind() }
                }
                Button("取消", role: .cancel) {}
            } message: {
                Text("仅当设备被未知 Token 锁死时使用。发送后蓝牙会立即断开，且固件可能会清除卡内原有录音。")
            }
            .alert("生成新的专属随机凭证？", isPresented: $showRegenerateTokenAlert) {
                Button("生成新凭证", role: .destructive) {
                    ble.rawToken = R1Protocol.generateRandomToken()
                    ble.useDirectTokenBytes = false
                }
                Button("取消", role: .cancel) {}
            } message: {
                Text("若录音卡已经绑定了当前 Token，更换新 Token 前请先导出重要录音并执行一次「强制解绑」，再使用新 Token 重新连接。")
            }
            .fileExporter(
                isPresented: $showConfigExporter,
                document: exportDocument,
                contentType: .json,
                defaultFilename: exportFilename
            ) { result in
                switch result {
                case .success:
                    backupNoticeTitle = "配置已导出"
                    backupNoticeMessage = "已成功保存 \(exportFilename)。重装或换机后通过「从文件导入配置」即可一键恢复。"
                    showBackupNotice = true
                case .failure(let err):
                    backupNoticeTitle = "导出失败"
                    backupNoticeMessage = err.localizedDescription
                    showBackupNotice = true
                }
            }
            .fileImporter(
                isPresented: $showConfigImporter,
                allowedContentTypes: [.json],
                allowsMultipleSelection: false
            ) { result in
                switch result {
                case .success(let urls):
                    guard let url = urls.first else { return }
                    let accessed = url.startAccessingSecurityScopedResource()
                    defer { if accessed { url.stopAccessingSecurityScopedResource() } }
                    do {
                        let data = try Data(contentsOf: url)
                        pendingImportBackup = try R1ConfigBackup.decode(from: data)
                    } catch {
                        backupNoticeTitle = "导入失败"
                        backupNoticeMessage = error.localizedDescription
                        showBackupNotice = true
                    }
                case .failure(let err):
                    backupNoticeTitle = "导入失败"
                    backupNoticeMessage = err.localizedDescription
                    showBackupNotice = true
                }
            }
            .alert("确认导入配置？", isPresented: Binding(
                get: { pendingImportBackup != nil },
                set: { if !$0 { pendingImportBackup = nil } }
            )) {
                Button("确认覆盖导入", role: .destructive) {
                    if let backup = pendingImportBackup {
                        backup.apply(ble: ble, speech: speech, voiceprints: voiceprints)
                        backupNoticeTitle = "配置已恢复"
                        backupNoticeMessage = "设备 Token、云转写端点与偏好设置已成功导入并生效。"
                        showBackupNotice = true
                    }
                    pendingImportBackup = nil
                }
                Button("取消", role: .cancel) { pendingImportBackup = nil }
            } message: {
                Text(pendingImportBackup?.previewSummary ?? "")
            }
            .alert(backupNoticeTitle, isPresented: $showBackupNotice) {
                Button("好的", role: .cancel) {}
            } message: {
                Text(backupNoticeMessage)
            }
        }
    }
}

private struct CommunicationLogsView: View {
    @EnvironmentObject private var ble: R1BluetoothManager
    @State private var copiedLogs = false

    var body: some View {
        Group {
            if ble.logs.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "doc.text")
                        .font(.largeTitle)
                        .foregroundStyle(.secondary)
                    Text("暂无通信日志")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color(.systemGroupedBackground))
            } else {
                List {
                    ForEach(ble.logs.reversed()) { entry in
                        HStack(alignment: .top, spacing: 8) {
                            Text(entry.time)
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(.secondary)
                            Text(entry.message)
                                .font(.system(.caption, design: .monospaced))
                                .foregroundStyle(color(for: entry.level))
                                .textSelection(.enabled)
                        }
                    }
                }
                .listStyle(.plain)
            }
        }
        .navigationTitle("通信日志")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if !ble.logs.isEmpty {
                    Button(copiedLogs ? "已复制" : "复制") {
                        let text = ble.logs.map { "\($0.time) \($0.message)" }.joined(separator: "\n")
                        UIPasteboard.general.string = text
                        copiedLogs = true
                        Task {
                            try? await Task.sleep(nanoseconds: 1_500_000_000)
                            copiedLogs = false
                        }
                    }

                    Button("清空", role: .destructive) {
                        ble.clearLogs()
                    }
                }
            }
        }
    }

    private func color(for level: R1LogEntry.Level) -> Color {
        switch level {
        case .info: return .primary
        case .success: return .green
        case .warning: return .orange
        case .error: return .red
        }
    }
}

// MARK: - 语音转写引擎与远程端点管理

struct TranscriptionSettingsView: View {
    @EnvironmentObject private var speech: SpeechTranscriptionManager
    var showsDoneButton: Bool = false
    @Environment(\.dismiss) private var dismiss

    @State private var editingProfile: CloudTranscriptionProfile?

    var body: some View {
        Form {
            Section {
                Picker("默认转写方式", selection: $speech.selectedEngineID) {
                    Label("手机本地 (Apple)", systemImage: "iphone")
                        .tag(SpeechTranscriptionManager.localEngineID)
                    ForEach(speech.cloudProfiles) { profile in
                        let suffix = profile.isConfigured ? "" : "（未配置）"
                        Label("\(profile.displayName)\(suffix)", systemImage: "cloud")
                            .tag(profile.id)
                    }
                }
            } header: {
                Text("当前默认引擎")
            } footer: {
                Text("也可以在每次查看录音转写时随时切换「手机本地」或任意已配置的远程端点。")
            }

            Section {
                Toggle(isOn: $speech.vadTrimEnabled) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("上传前跳过无效静音 (Silero VAD)")
                        Text("自动拦截空白录音，并无损裁剪大段静音节省云端费用")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .disabled(!speech.isVADModelReady)

                if speech.vadTrimEnabled && speech.isVADModelReady {
                    Picker("裁剪静音最短时长", selection: $speech.vadMinSilenceSeconds) {
                        Text("2 秒以上").tag(2.0)
                        Text("3 秒以上（推荐）").tag(3.0)
                        Text("5 秒以上（保守）").tag(5.0)
                    }
                }
            } header: {
                Text("端侧人声检测（省费防幻觉）")
            } footer: {
                Text("使用内置 Silero VAD v5 模型在手机离线扫描有效人声，只剔除连续长静音并自动还原原录音时间戳，不破坏点击跳播与本地声纹识别。")
            }

            Section {
                ForEach(speech.cloudProfiles) { profile in
                    Button {
                        editingProfile = profile
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: profile.isConfigured ? "cloud.fill" : "cloud")
                                .foregroundStyle(profile.isConfigured ? .blue : .secondary)
                                .frame(width: 24)

                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 6) {
                                    Text(profile.displayName)
                                        .font(.body.weight(.medium))
                                        .foregroundStyle(.primary)
                                    if speech.selectedEngineID == profile.id {
                                        Text("当前")
                                            .font(.caption2.weight(.semibold))
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(Color.blue.opacity(0.14), in: Capsule())
                                            .foregroundStyle(.blue)
                                    }
                                }

                                if profile.isConfigured {
                                    let host = URL(string: profile.endpoint.trimmingCharacters(in: .whitespacesAndNewlines))?.host ?? profile.endpoint
                                    let modelPart = profile.model.trimmingCharacters(in: .whitespacesAndNewlines)
                                    let advTag = profile.hasAdvancedOptions ? " · 含自定义参数" : ""
                                    Text((modelPart.isEmpty ? host : "\(host) · \(modelPart)") + advTag)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                } else {
                                    Text("点击配置端点与 API Key")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }

                            Spacer()

                            Circle()
                                .fill(profile.isConfigured ? Color.green : Color.secondary.opacity(0.35))
                                .frame(width: 8, height: 8)

                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.tertiary)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .swipeActions(edge: .trailing) {
                        if speech.cloudProfiles.count > 1 {
                            Button(role: .destructive) {
                                speech.deleteProfile(id: profile.id)
                            } label: {
                                Label("删除", systemImage: "trash")
                            }
                        }
                    }
                }

                Button {
                    let created = speech.addNewProfile()
                    editingProfile = created
                } label: {
                    Label("添加远程配置", systemImage: "plus.circle")
                }
            } header: {
                Text("远程云转写端点")
            } footer: {
                Text("支持阿里云百炼（Qwen3-ASR）与标准 OpenAI /v1/audio/transcriptions（OpenAI、Groq、硅基流动、自建 Whisper 等），长录音均会自动沿 MP3 帧边界无损分片。")
            }
        }
        .navigationTitle("语音转写配置")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if showsDoneButton {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("完成") { dismiss() }
                }
            }
        }
        .sheet(item: $editingProfile) { target in
            CloudProfileEditorView(profile: target)
                .environmentObject(speech)
        }
    }
}

private struct CloudProfileEditorView: View {
    @EnvironmentObject private var speech: SpeechTranscriptionManager
    @Environment(\.dismiss) private var dismiss

    @State private var name: String
    @State private var providerType: CloudProviderType
    @State private var endpoint: String
    @State private var apiKey: String
    @State private var model: String
    @State private var prompt: String
    @State private var extraParamsJSON: String
    @State private var extraHeadersJSON: String
    @State private var showKey: Bool = false
    @State private var showAdvanced: Bool = false

    private let profileID: String

    init(profile: CloudTranscriptionProfile) {
        self.profileID = profile.id
        _name = State(initialValue: profile.name)
        _providerType = State(initialValue: profile.providerType)
        _endpoint = State(initialValue: profile.endpoint)
        _apiKey = State(initialValue: profile.apiKey)
        _model = State(initialValue: profile.model)
        _prompt = State(initialValue: profile.prompt)
        _extraParamsJSON = State(initialValue: profile.extraParamsJSON)
        _extraHeadersJSON = State(initialValue: profile.extraHeadersJSON)
        _showAdvanced = State(initialValue: profile.hasAdvancedOptions)
    }

    private var extraParamsError: String? {
        CloudTranscriptionProfile.validateJSONObject(extraParamsJSON)
    }

    private var extraHeadersError: String? {
        CloudTranscriptionProfile.validateHeadersJSON(extraHeadersJSON)
    }

    private var hasValidationError: Bool {
        extraParamsError != nil || extraHeadersError != nil
    }

    private var extraParamsPlaceholder: String {
        switch providerType {
        case .dashscopeParaformer:
            return #"{"speaker_count": 2, "disfluency_removal_enabled": true}"#
        case .dashscopeQwenASR:
            return #"{"enable_itn": false}"#
        case .openAIMultipart:
            return #"{"temperature": 0, "beam_size": 5}"#
        }
    }

    private var draftProfile: CloudTranscriptionProfile {
        CloudTranscriptionProfile(
            id: profileID,
            name: name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "未命名远程" : name.trimmingCharacters(in: .whitespacesAndNewlines),
            providerType: providerType,
            endpoint: endpoint.trimmingCharacters(in: .whitespacesAndNewlines),
            apiKey: apiKey.trimmingCharacters(in: .whitespacesAndNewlines),
            model: model.trimmingCharacters(in: .whitespacesAndNewlines),
            prompt: prompt.trimmingCharacters(in: .whitespacesAndNewlines),
            extraParamsJSON: extraParamsJSON.trimmingCharacters(in: .whitespacesAndNewlines),
            extraHeadersJSON: extraHeadersJSON.trimmingCharacters(in: .whitespacesAndNewlines)
        )
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("基本信息") {
                    LabeledContent("配置名称") {
                        TextField("例如：千问 Qwen3-ASR / Groq", text: $name)
                            .multilineTextAlignment(.trailing)
                    }

                    Picker("接口协议", selection: $providerType) {
                        ForEach(CloudProviderType.allCases) { p in
                            Text(p.label).tag(p)
                        }
                    }
                    .onChange(of: providerType) { newType in
                        let trimmedEp = endpoint.trimmingCharacters(in: .whitespacesAndNewlines)
                        let allDefaultEps = CloudProviderType.allCases.map(\.defaultEndpoint)
                        if trimmedEp.isEmpty || allDefaultEps.contains(trimmedEp) {
                            endpoint = newType.defaultEndpoint
                        }
                        let trimmedModel = model.trimmingCharacters(in: .whitespacesAndNewlines)
                        let allDefaultModels = CloudProviderType.allCases.map(\.defaultModel)
                        if trimmedModel.isEmpty || allDefaultModels.contains(trimmedModel) {
                            model = newType.defaultModel
                        }
                    }
                }

                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("接口端点 (Endpoint URL)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        TextField(providerType.defaultEndpoint, text: $endpoint)
                            .keyboardType(.URL)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .font(.system(.subheadline, design: .monospaced))
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("API Key（局域网自建可留空）")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Spacer()
                            Button(showKey ? "隐藏" : "显示") {
                                showKey.toggle()
                            }
                            .font(.caption)
                        }
                        Group {
                            if showKey {
                                TextField("sk-...", text: $apiKey)
                            } else {
                                SecureField("sk-...", text: $apiKey)
                            }
                        }
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.system(.subheadline, design: .monospaced))
                    }

                    LabeledContent("模型名") {
                        TextField(providerType.defaultModel, text: $model)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .multilineTextAlignment(.trailing)
                            .font(.system(.subheadline, design: .monospaced))
                    }
                } header: {
                    Text("服务端参数")
                } footer: {
                    if providerType == .dashscopeQwenASR {
                        Text("阿里云百炼 Qwen3-ASR 限制单次 3 分钟，App 会自动按 2.5 分钟沿 MP3 帧边界无损分片并实时拼接结果。")
                    } else if providerType == .dashscopeParaformer {
                        Text("通过百炼临时存储直传完整录音，原生支持说话人分离与逐句时间戳（点击文稿时间可直跳播放），单文件支持数小时。")
                    } else {
                        Text("若端点以 /v1 结尾会自动补全 /audio/transcriptions；超过 10 分钟的长录音会自动无损分片上传。")
                    }
                }

                Section {
                    DisclosureGroup("高级参数与请求头（可选）", isExpanded: $showAdvanced) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("提示词 / 热词 (Prompt)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            TextField("例如：人名、公司名或专业术语", text: $prompt, axis: .vertical)
                                .lineLimit(2...4)
                                .font(.subheadline)
                            Text(providerType == .dashscopeParaformer
                                 ? "Paraformer 暂不支持自由文本提示词，请在下方 JSON 中填写 vocabulary_id。"
                                 : "OpenAI 兼容接口会作为 prompt 发送；百炼千问 ASR 会写入 system 语境提示。")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        .padding(.vertical, 4)

                        VStack(alignment: .leading, spacing: 6) {
                            Text("自定义扩展参数 (JSON)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            TextField(extraParamsPlaceholder, text: $extraParamsJSON, axis: .vertical)
                                .lineLimit(3...6)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .font(.system(.caption, design: .monospaced))
                            if let err = extraParamsError {
                                Text(err)
                                    .font(.caption2)
                                    .foregroundStyle(.red)
                            } else {
                                Text("合并进请求体（可覆盖默认值；某字段设为 null 可移除默认项）。")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .padding(.vertical, 4)

                        VStack(alignment: .leading, spacing: 6) {
                            Text("自定义请求头 (JSON)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            TextField(#"{"X-API-Key": "your-key"}"#, text: $extraHeadersJSON, axis: .vertical)
                                .lineLimit(2...4)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .font(.system(.caption, design: .monospaced))
                            if let err = extraHeadersError {
                                Text(err)
                                    .font(.caption2)
                                    .foregroundStyle(.red)
                            } else {
                                Text("适用于自建反代、非标鉴权头或 Cloudflare Access 等场景。")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }

                Section {
                    Button {
                        let saved = draftProfile
                        speech.saveProfile(saved)
                        if saved.isConfigured {
                            speech.selectedEngineID = saved.id
                        }
                        dismiss()
                    } label: {
                        Text("保存并设为当前引擎")
                            .font(.body.weight(.semibold))
                            .frame(maxWidth: .infinity)
                    }
                    .disabled(!draftProfile.isConfigured || hasValidationError)
                }
            }
            .navigationTitle("编辑远程配置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("保存") {
                        speech.saveProfile(draftProfile)
                        dismiss()
                    }
                    .fontWeight(.semibold)
                    .disabled(hasValidationError)
                }
            }
        }
    }
}

// MARK: - 常用说话人声纹库管理（端侧 CoreML CAM++）

struct VoiceprintLibraryView: View {
    @EnvironmentObject private var voiceprints: VoiceprintManager
    @State private var renamingTarget: SpeakerVoiceprint?
    @State private var renameText: String = ""
    @State private var showClearAlert = false

    private static let dateFmt: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "MM-dd HH:mm"
        return f
    }()

    var body: some View {
        Form {
            Section {
                Toggle(isOn: $voiceprints.isAutoMatchEnabled) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("转写后自动识别常用说话人")
                        Text("会议转写完成后自动比对本机声纹并填写真实姓名")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Picker("匹配灵敏度", selection: $voiceprints.sensitivity) {
                    ForEach(VoiceprintSensitivity.allCases) { sens in
                        Text(sens.label).tag(sens)
                    }
                }
            } header: {
                Text("端侧声纹识别")
            } footer: {
                Text("使用内置 192 维 CAM++ 声纹模型在手机本地推理，免费且不上传任何声纹特征。灵敏度越高越不易误认，灵敏度宽松可提高跨环境召回。")
            }

            Section {
                if voiceprints.profiles.isEmpty {
                    VStack(alignment: .leading, spacing: 6) {
                        Label("尚未录入常用说话人", systemImage: "person.crop.circle.badge.questionmark")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.secondary)
                        Text("在任意带说话人区分的录音文稿中，点击「说话人 1」标签即可为其命名并自动提取声纹；下次遇到同一声音就会自动认出。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 6)
                } else {
                    ForEach(voiceprints.profiles) { profile in
                        Button {
                            renamingTarget = profile
                            renameText = profile.name
                        } label: {
                            HStack(spacing: 12) {
                                ZStack {
                                    Circle()
                                        .fill(Color.teal.opacity(0.16))
                                        .frame(width: 36, height: 36)
                                    Text(String(profile.name.prefix(1)))
                                        .font(.subheadline.weight(.bold))
                                        .foregroundStyle(.teal)
                                }

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(profile.name)
                                        .font(.body.weight(.medium))
                                        .foregroundStyle(.primary)
                                    Text("已学习 \(profile.sampleCount) 段声纹 · 更新于 \(Self.dateFmt.string(from: profile.updatedAt))")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }

                                Spacer()

                                Image(systemName: "pencil")
                                    .font(.caption)
                                    .foregroundStyle(.tertiary)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .swipeActions(edge: .trailing) {
                            Button(role: .destructive) {
                                voiceprints.deleteProfile(id: profile.id)
                            } label: {
                                Label("删除", systemImage: "trash")
                            }
                        }
                    }

                    Button(role: .destructive) {
                        showClearAlert = true
                    } label: {
                        Label("清空全部声纹档案", systemImage: "trash")
                    }
                }
            } header: {
                Text("已记住的说话人（\(voiceprints.profiles.count)）")
            } footer: {
                Text("在多次不同录音中标记同一位说话人时，会自动累积最多 8 条声纹样本，识别准确率会越来越高。左滑可删除。")
            }

            Section("端侧模型状态") {
                LabeledContent("声纹模型") {
                    Text(voiceprints.isModelReady ? "CAM++ CoreML 已就绪" : "未加载")
                        .font(.subheadline)
                        .foregroundStyle(voiceprints.isModelReady ? .green : .orange)
                }
                LabeledContent("特征维度") {
                    Text("192 维 · 16 kHz")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle("常用说话人声纹库")
        .navigationBarTitleDisplayMode(.inline)
        .alert("重命名说话人", isPresented: Binding(
            get: { renamingTarget != nil },
            set: { if !$0 { renamingTarget = nil } }
        )) {
            TextField("输入新名称", text: $renameText)
            Button("保存") {
                if let target = renamingTarget {
                    voiceprints.renameProfile(id: target.id, to: renameText)
                }
                renamingTarget = nil
            }
            Button("取消", role: .cancel) { renamingTarget = nil }
        }
        .alert("清空全部常用说话人声纹？", isPresented: $showClearAlert) {
            Button("清空", role: .destructive) {
                voiceprints.clearAllProfiles()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("清空后不会影响已保存的录音和文稿，但下次转写需要重新标记说话人。")
        }
    }
}
