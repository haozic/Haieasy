import SwiftUI
import UIKit

struct LibraryView: View {
    @EnvironmentObject private var audio: AudioPlayerManager
    @EnvironmentObject private var speech: SpeechTranscriptionManager

    @State private var itemToRename: LocalRecordingItem?
    @State private var renameText: String = ""
    @State private var searchText: String = ""
    @State private var itemForTranscript: LocalRecordingItem?
    @State private var isSelectionMode = false
    @State private var selectedItemIDs: Set<URL> = []
    @State private var showBatchDeleteAlert = false

    private var selectedItems: [LocalRecordingItem] {
        filteredRecordings.filter { selectedItemIDs.contains($0.id) }
    }

    private var filteredRecordings: [LocalRecordingItem] {
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return audio.localRecordings }
        return audio.localRecordings.filter { item in
            let friendly = R1DisplayName.friendlyLocalTitle(from: item.name)
            return item.name.localizedCaseInsensitiveContains(q)
                || friendly.localizedCaseInsensitiveContains(q)
        }
    }

    private var totalBytes: Int64 {
        audio.localRecordings.reduce(0) { $0 + $1.sizeBytes }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if let err = audio.playerError {
                    HStack(spacing: 8) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.red)
                        Text(err)
                            .font(.footnote)
                            .foregroundStyle(.primary)
                        Spacer()
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(Color.red.opacity(0.1))
                }

                if audio.localRecordings.isEmpty {
                    emptyStateView
                } else {
                    List {
                        Section {
                            ForEach(filteredRecordings) { item in
                                recordingRow(item)
                            }
                        } header: {
                            Text("共 \(audio.localRecordings.count) 条 · \(R1Formatters.formatBytes(totalBytes))")
                                .textCase(nil)
                        }
                    }
                    .listStyle(.insetGrouped)
                    .refreshable {
                        audio.reloadRecordings()
                    }
                }

                if isSelectionMode && !audio.localRecordings.isEmpty {
                    localBatchDeleteBar
                } else if audio.currentPlayingURL != nil {
                    MiniPlayerBar()
                }
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle("本地录音")
            .searchable(text: $searchText, prompt: "搜索录音")
            .onChange(of: audio.localRecordings.map(\.id)) { ids in
                selectedItemIDs = selectedItemIDs.intersection(Set(ids))
                if ids.isEmpty {
                    isSelectionMode = false
                }
            }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    if isSelectionMode && !filteredRecordings.isEmpty {
                        let allSelected = selectedItems.count == filteredRecordings.count
                        Button(allSelected ? "取消全选" : "全选") {
                            if allSelected {
                                selectedItemIDs.removeAll()
                            } else {
                                selectedItemIDs = Set(filteredRecordings.map(\.id))
                            }
                        }
                    }
                }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if !audio.localRecordings.isEmpty {
                        Button(isSelectionMode ? "完成" : "选择") {
                            if isSelectionMode {
                                isSelectionMode = false
                                selectedItemIDs.removeAll()
                            } else {
                                selectedItemIDs.removeAll()
                                isSelectionMode = true
                            }
                        }
                    }
                    if !isSelectionMode {
                        Button {
                            audio.reloadRecordings()
                        } label: {
                            Image(systemName: "arrow.clockwise")
                        }
                    }
                }
            }
            .alert("批量删除本地录音？", isPresented: $showBatchDeleteAlert) {
                Button("删除 \(selectedItems.count) 条", role: .destructive) {
                    let targets = selectedItems
                    audio.deleteLocalRecordings(targets)
                    selectedItemIDs.removeAll()
                    isSelectionMode = false
                }
                Button("取消", role: .cancel) {}
            } message: {
                let bytes = selectedItems.reduce(Int64(0)) { $0 + $1.sizeBytes }
                Text("将从手机永久删除选中的 \(selectedItems.count) 条本地录音（共 \(R1Formatters.formatBytes(bytes))）及其转写文稿。")
            }
            .alert("重命名录音", isPresented: Binding(
                get: { itemToRename != nil },
                set: { if !$0 { itemToRename = nil } }
            )) {
                TextField("输入新名称", text: $renameText)
                Button("保存") {
                    if let target = itemToRename {
                        _ = audio.renameLocalRecording(target, newNameWithoutExt: renameText)
                    }
                }
                Button("取消", role: .cancel) {}
            }
            .sheet(item: $itemForTranscript) { target in
                TranscriptSheetView(item: target)
                    .environmentObject(audio)
                    .environmentObject(speech)
                    .presentationDetents([.large, .medium])
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private var emptyStateView: some View {
        VStack(spacing: 12) {
            Spacer()
            Image(systemName: "waveform.circle")
                .font(.system(size: 52))
                .foregroundStyle(.secondary.opacity(0.6))
            Text("暂无本地录音")
                .font(.headline)
            Text("在「R1 录音卡」页面导出录音后，即可离线播放或转发。")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 36)
            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var localBatchDeleteBar: some View {
        let count = selectedItems.count
        return HStack(spacing: 12) {
            Text(count == 0 ? "请选择要删除的录音" : "已选择 \(count) 条录音")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Spacer()
            Button {
                showBatchDeleteAlert = true
            } label: {
                Label("删除 (\(count))", systemImage: "trash")
                    .font(.subheadline.weight(.semibold))
                    .padding(.horizontal, 18)
                    .padding(.vertical, 10)
                    .background(count == 0 ? Color.red.opacity(0.2) : Color.red, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .foregroundStyle(.white)
            }
            .buttonStyle(.plain)
            .disabled(count == 0)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.ultraThinMaterial)
        .overlay(alignment: .top) {
            Divider()
        }
    }

    private func recordingRow(_ item: LocalRecordingItem) -> some View {
        let _ = speech.transcriptVersion
        let isCurrent = audio.isCurrentItem(item.url)
        let isThisPlaying = isCurrent && audio.isPlaying
        let hasTxt = speech.hasTranscript(for: item.url)
        let isTranscribingThis = speech.isTranscribing && speech.activeRecordingURL?.path == AudioPlayerManager.normalizedURL(item.url).path
        let displayTitle = R1DisplayName.friendlyLocalTitle(from: item.name)
        let isSelected = selectedItemIDs.contains(item.id)

        return HStack(spacing: 12) {
            if isSelectionMode {
                Button {
                    if isSelected {
                        selectedItemIDs.remove(item.id)
                    } else {
                        selectedItemIDs.insert(item.id)
                    }
                } label: {
                    HStack(spacing: 12) {
                        Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                            .font(.title3)
                            .foregroundStyle(isSelected ? Color.blue : Color.secondary.opacity(0.5))
                            .frame(width: 28)

                        VStack(alignment: .leading, spacing: 3) {
                            Text(displayTitle)
                                .font(.body.weight(isSelected ? .semibold : .regular))
                                .foregroundStyle(.primary)
                                .lineLimit(1)

                            HStack(spacing: 6) {
                                if item.durationSeconds > 0 {
                                    Text(AudioPlayerManager.formatDuration(item.durationSeconds))
                                    Text("·")
                                }
                                Text(R1Formatters.formatBytes(item.sizeBytes))
                                if hasTxt {
                                    Text("· 已转写")
                                        .foregroundStyle(.teal)
                                }
                            }
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                        }

                        Spacer(minLength: 6)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
            } else {
                Button {
                    audio.togglePlay(item)
                } label: {
                    HStack(spacing: 12) {
                        ZStack {
                            Circle()
                                .fill(isThisPlaying ? Color.orange.opacity(0.16) : (isCurrent ? Color.blue.opacity(0.18) : Color.blue.opacity(0.1)))
                                .frame(width: 38, height: 38)
                            Image(systemName: isThisPlaying ? "pause.fill" : "play.fill")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(isThisPlaying ? .orange : .blue)
                                .offset(x: isThisPlaying ? 0 : 1)
                        }

                        VStack(alignment: .leading, spacing: 3) {
                            Text(displayTitle)
                                .font(.body.weight(isCurrent ? .semibold : .regular))
                                .foregroundStyle(.primary)
                                .lineLimit(1)

                            HStack(spacing: 6) {
                                if item.durationSeconds > 0 {
                                    Text(AudioPlayerManager.formatDuration(item.durationSeconds))
                                    Text("·")
                                }
                                Text(R1Formatters.formatBytes(item.sizeBytes))
                                if isThisPlaying {
                                    Text("· 播放中")
                                        .foregroundStyle(.blue)
                                } else if isCurrent {
                                    Text("· 已暂停")
                                        .foregroundStyle(.orange)
                                } else if hasTxt {
                                    Text("· 已转写")
                                        .foregroundStyle(.teal)
                                }
                            }
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)

                Spacer(minLength: 6)

                Button {
                    itemForTranscript = item
                } label: {
                    Group {
                        if isTranscribingThis {
                            ProgressView()
                                .controlSize(.small)
                        } else {
                            Image(systemName: hasTxt ? "doc.text.fill" : "text.quote")
                                .font(.subheadline.weight(.medium))
                                .foregroundStyle(hasTxt ? .teal : .indigo)
                        }
                    }
                    .frame(width: 34, height: 34)
                    .background((hasTxt ? Color.teal : Color.indigo).opacity(0.12), in: Circle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(hasTxt ? "查看转写文稿" : "语音转文字")

                ShareLink(item: item.url) {
                    Image(systemName: "square.and.arrow.up")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.blue)
                        .frame(width: 34, height: 34)
                        .background(Color.blue.opacity(0.1), in: Circle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("导出分享")
            }
        }
        .padding(.vertical, 3)
        .contextMenu {
            Button {
                audio.togglePlay(item)
            } label: {
                Label(isThisPlaying ? "暂停" : "播放", systemImage: isThisPlaying ? "pause.fill" : "play.fill")
            }

            Button {
                itemForTranscript = item
            } label: {
                Label(hasTxt ? "查看转写文稿" : "Apple 本地转写", systemImage: "text.quote")
            }

            Button {
                renameText = item.url.deletingPathExtension().lastPathComponent
                itemToRename = item
            } label: {
                Label("重命名", systemImage: "pencil")
            }

            Button(role: .destructive) {
                audio.deleteLocalRecording(item)
            } label: {
                Label("删除", systemImage: "trash")
            }
        }
        .swipeActions(edge: .trailing) {
            Button(role: .destructive) {
                audio.deleteLocalRecording(item)
            } label: {
                Label("删除", systemImage: "trash")
            }

            Button {
                renameText = item.url.deletingPathExtension().lastPathComponent
                itemToRename = item
            } label: {
                Label("重命名", systemImage: "pencil")
            }
            .tint(.orange)
        }
    }
}

// MARK: - 悬浮毛玻璃播放控制卡片

struct MiniPlayerBar: View {
    @EnvironmentObject private var audio: AudioPlayerManager

    var body: some View {
        let title = R1DisplayName.friendlyLocalTitle(from: audio.currentPlayingURL?.lastPathComponent ?? "")

        VStack(spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: audio.isPlaying ? "waveform" : "waveform.slash")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(audio.isPlaying ? .blue : .secondary)

                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)

                Spacer()

                Button {
                    audio.cyclePlaybackRate()
                } label: {
                    Text(String(format: "%.2gx", audio.playbackRate))
                        .font(.caption.monospacedDigit().weight(.semibold))
                        .padding(.horizontal, 9)
                        .padding(.vertical, 4)
                        .background(Color.primary.opacity(0.08), in: Capsule())
                        .foregroundStyle(.primary)
                }
                .buttonStyle(.plain)

                Button {
                    audio.stopPlayback()
                } label: {
                    Image(systemName: "xmark")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.secondary)
                        .frame(width: 26, height: 26)
                        .background(Color.primary.opacity(0.06), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("关闭播放器")
            }

            VStack(spacing: 4) {
                Slider(
                    value: Binding(
                        get: { min(audio.currentTime, max(0.1, audio.duration)) },
                        set: { audio.seek(to: $0) }
                    ),
                    in: 0...max(0.1, audio.duration)
                )
                .tint(.blue)

                HStack {
                    Text(AudioPlayerManager.formatDuration(audio.currentTime))
                    Spacer()
                    Text(AudioPlayerManager.formatDuration(audio.duration))
                }
                .font(.caption2.monospacedDigit())
                .foregroundStyle(.secondary)
            }

            HStack(spacing: 34) {
                Button {
                    audio.seek(to: audio.currentTime - 10)
                } label: {
                    Image(systemName: "gobackward.10")
                        .font(.title3)
                        .foregroundStyle(.primary)
                        .frame(width: 40, height: 36)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)

                Button {
                    audio.toggleCurrentPlayback()
                } label: {
                    ZStack {
                        Circle()
                            .fill(Color.blue)
                            .frame(width: 44, height: 44)
                        Image(systemName: audio.isPlaying ? "pause.fill" : "play.fill")
                            .font(.body.weight(.bold))
                            .foregroundStyle(.white)
                            .offset(x: audio.isPlaying ? 0 : 1.5)
                    }
                }
                .buttonStyle(.plain)

                Button {
                    audio.seek(to: audio.currentTime + 10)
                } label: {
                    Image(systemName: "goforward.10")
                        .font(.title3)
                        .foregroundStyle(.primary)
                        .frame(width: 40, height: 36)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .stroke(Color.primary.opacity(0.08), lineWidth: 0.8)
        )
        .shadow(color: .black.opacity(0.1), radius: 10, y: 4)
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
    }
}

// MARK: - Apple 端侧语音转写详情弹层

private struct TranscriptSheetView: View {
    let item: LocalRecordingItem

    @EnvironmentObject private var audio: AudioPlayerManager
    @EnvironmentObject private var speech: SpeechTranscriptionManager
    @EnvironmentObject private var voiceprints: VoiceprintManager
    @Environment(\.dismiss) private var dismiss

    @State private var copied = false
    @State private var showCloudConfig = false
    @State private var forcePlainText = false
    @State private var taggingSpeaker: SpeakerTagTarget?
    @State private var isMatchingVoiceprints = false
    @State private var voiceprintToast: String?

    private struct SpeakerTagTarget: Identifiable {
        let id: String
        let speakerLabel: String
        let lineCount: Int
    }

    private struct TranscriptLineItem: Identifiable {
        let id: Int
        let seconds: TimeInterval?
        let timeLabel: String?
        let speaker: String?
        let speakerIndex: Int
        let text: String
    }

    private func parseTimelineLines(from text: String) -> [TranscriptLineItem] {
        let rawLines = text.components(separatedBy: .newlines).filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
        var items: [TranscriptLineItem] = []
        var speakerColorIndexMap: [String: Int] = [:]

        for (idx, line) in rawLines.enumerated() {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            guard trimmed.hasPrefix("["), let closeBracket = trimmed.firstIndex(of: "]") else {
                continue
            }
            let timeStr = String(trimmed[trimmed.index(after: trimmed.startIndex)..<closeBracket])
            guard let secs = parseTimestampSeconds(timeStr) else { continue }
            var rest = String(trimmed[trimmed.index(after: closeBracket)...]).trimmingCharacters(in: .whitespaces)
            var speaker: String? = nil
            var speakerIdx = 0
            if let colonRange = rest.range(of: "：") ?? rest.range(of: ":") {
                let candidate = String(rest[..<colonRange.lowerBound]).trimmingCharacters(in: .whitespaces)
                let forbidden = CharacterSet(charactersIn: "，。！？；、,.!?;")
                if !candidate.isEmpty,
                   candidate.count <= 20,
                   candidate.rangeOfCharacter(from: forbidden) == nil {
                    speaker = candidate
                    if let existing = speakerColorIndexMap[candidate] {
                        speakerIdx = existing
                    } else if candidate.hasPrefix("说话人") || candidate.lowercased().hasPrefix("speaker") {
                        let digits = candidate.filter(\.isNumber)
                        let assigned = max(0, (Int(digits) ?? (speakerColorIndexMap.count + 1)) - 1)
                        speakerColorIndexMap[candidate] = assigned
                        speakerIdx = assigned
                    } else {
                        let assigned = speakerColorIndexMap.count
                        speakerColorIndexMap[candidate] = assigned
                        speakerIdx = assigned
                    }
                    rest = String(rest[colonRange.upperBound...]).trimmingCharacters(in: .whitespaces)
                }
            }
            items.append(TranscriptLineItem(
                id: idx,
                seconds: secs,
                timeLabel: timeStr,
                speaker: speaker,
                speakerIndex: speakerIdx,
                text: rest
            ))
        }
        return items
    }

    private func showToast(_ msg: String) {
        voiceprintToast = msg
        Task {
            try? await Task.sleep(nanoseconds: 2_800_000_000)
            if voiceprintToast == msg {
                voiceprintToast = nil
            }
        }
    }

    private func runManualVoiceprintMatch() {
        guard !displayedText.isEmpty, !isMatchingVoiceprints else { return }
        let currentText = displayedText
        let segs = VoiceprintManager.extractSpeakerSegments(from: currentText, audioDuration: item.durationSeconds)
        guard !segs.isEmpty else {
            showToast("文稿中没有可匹配的说话人时间段")
            return
        }
        isMatchingVoiceprints = true
        Task {
            let matched = await voiceprints.identifySpeakers(audioURL: normalizedURL, speakerSegments: segs)
            isMatchingVoiceprints = false
            if matched.isEmpty {
                showToast("未发现匹配的常用说话人（可在设置调整灵敏度）")
                return
            }
            var replaceMap: [String: String] = [:]
            var summaryParts: [String] = []
            for (oldLabel, hit) in matched {
                if oldLabel != hit.name {
                    replaceMap[oldLabel] = hit.name
                }
                summaryParts.append("\(hit.name)(\(Int(hit.score * 100))%)")
            }
            if !replaceMap.isEmpty {
                let updated = VoiceprintManager.replaceSpeakerLabels(in: currentText, mapping: replaceMap)
                speech.saveTranscript(updated, for: normalizedURL)
                showToast("已识别并更新：\(summaryParts.joined(separator: "、"))")
            } else {
                showToast("已确认匹配：\(summaryParts.joined(separator: "、"))")
            }
        }
    }

    private func parseTimestampSeconds(_ s: String) -> TimeInterval? {
        let parts = s.split(separator: ":").compactMap { Int($0) }
        if parts.count == 2 {
            return TimeInterval(parts[0] * 60 + parts[1])
        } else if parts.count == 3 {
            return TimeInterval(parts[0] * 3600 + parts[1] * 60 + parts[2])
        }
        return nil
    }

    private func speakerColor(for index: Int) -> Color {
        let palette: [Color] = [.blue, .teal, .purple, .orange, .pink, .indigo]
        return palette[abs(index) % palette.count]
    }

    private func jumpAndPlay(to seconds: TimeInterval) {
        if !audio.isCurrentItem(item.url) {
            audio.startPlayback(url: item.url)
        }
        audio.seek(to: seconds)
        if !audio.isPlaying {
            audio.toggleCurrentPlayback()
        }
    }

    private var normalizedURL: URL {
        AudioPlayerManager.normalizedURL(item.url)
    }

    private var isTranscribingThis: Bool {
        speech.isTranscribing && speech.activeRecordingURL?.path == normalizedURL.path
    }

    private var savedText: String? {
        let _ = speech.transcriptVersion
        return speech.loadTranscript(for: normalizedURL)
    }

    private var displayedText: String {
        if isTranscribingThis {
            return speech.liveText
        }
        return savedText ?? ""
    }

    var body: some View {
        let isThisPlaying = audio.isCurrentItem(item.url) && audio.isPlaying
        let title = R1DisplayName.friendlyLocalTitle(from: item.name)

        NavigationStack {
            VStack(spacing: 14) {
                // 顶部录音信息 + 伴听播放键 + 语言切换
                HStack(spacing: 12) {
                    Button {
                        audio.togglePlay(item)
                    } label: {
                        ZStack {
                            Circle()
                                .fill(isThisPlaying ? Color.orange.opacity(0.16) : Color.blue.opacity(0.14))
                                .frame(width: 40, height: 40)
                            Image(systemName: isThisPlaying ? "pause.fill" : "play.fill")
                                .font(.subheadline.weight(.bold))
                                .foregroundStyle(isThisPlaying ? .orange : .blue)
                                .offset(x: isThisPlaying ? 0 : 1)
                        }
                    }
                    .buttonStyle(.plain)

                    VStack(alignment: .leading, spacing: 2) {
                        Text(title)
                            .font(.subheadline.weight(.semibold))
                            .lineLimit(1)
                        HStack(spacing: 6) {
                            if item.durationSeconds > 0 {
                                Text(AudioPlayerManager.formatDuration(item.durationSeconds))
                                Text("·")
                            }
                            Text(R1Formatters.formatBytes(item.sizeBytes))
                        }
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                    }

                    Spacer()
                }
                .padding(14)
                .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))

                // 转写引擎选择（手机本地 / 远程 A / B / C）+ 语言选择
                HStack(spacing: 10) {
                    Menu {
                        Button {
                            speech.selectedEngineID = SpeechTranscriptionManager.localEngineID
                        } label: {
                            if speech.selectedEngineID == SpeechTranscriptionManager.localEngineID {
                                Label("手机本地 (Apple)", systemImage: "checkmark")
                            } else {
                                Label("手机本地 (Apple)", systemImage: "iphone")
                            }
                        }

                        Divider()

                        ForEach(speech.cloudProfiles) { profile in
                            Button {
                                speech.selectedEngineID = profile.id
                                if !profile.isConfigured {
                                    showCloudConfig = true
                                }
                            } label: {
                                let labelText = profile.isConfigured ? profile.displayName : "\(profile.displayName)（未配置）"
                                if speech.selectedEngineID == profile.id {
                                    Label(labelText, systemImage: "checkmark")
                                } else {
                                    Label(labelText, systemImage: "cloud")
                                }
                            }
                        }

                        Divider()

                        Button {
                            showCloudConfig = true
                        } label: {
                            Label("配置远程端点与 Key...", systemImage: "slider.horizontal.3")
                        }
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: speech.selectedCloudProfile == nil ? "iphone" : "cloud.fill")
                                .foregroundStyle(speech.selectedCloudProfile == nil ? .indigo : .blue)
                            Text(speech.currentEngineDisplayName)
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                            Image(systemName: "chevron.up.chevron.down")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .frame(maxWidth: .infinity)
                        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                    .disabled(isTranscribingThis)

                    Menu {
                        ForEach(TranscriptLanguage.allCases) { lang in
                            Button {
                                speech.selectedLanguage = lang
                            } label: {
                                if speech.selectedLanguage == lang {
                                    Label(lang.label, systemImage: "checkmark")
                                } else {
                                    Text(lang.label)
                                }
                            }
                        }
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "globe")
                                .foregroundStyle(.secondary)
                            Text(speech.selectedLanguage.label)
                                .foregroundStyle(.primary)
                            Image(systemName: "chevron.up.chevron.down")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                    .disabled(isTranscribingThis)
                }

                if let err = speech.errorMessage, speech.activeRecordingURL?.path == normalizedURL.path {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundStyle(.orange)
                            Text(err)
                                .font(.footnote)
                                .foregroundStyle(.primary)
                            Spacer()
                        }
                        if speech.vadBlockedEmptyURL?.path == normalizedURL.path {
                            Button {
                                speech.transcribe(audioURL: item.url, bypassVAD: true)
                            } label: {
                                Text("忽略检测，仍强制上传")
                                    .font(.caption.weight(.semibold))
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 6)
                                    .background(Color.orange.opacity(0.2), in: Capsule())
                                    .foregroundStyle(.orange)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(12)
                    .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                }

                if let vadNotice = speech.lastVADNotice,
                   speech.activeRecordingURL?.path == normalizedURL.path {
                    HStack(spacing: 8) {
                        Image(systemName: "waveform.badge.minus")
                            .foregroundStyle(.green)
                        Text(vadNotice)
                            .font(.caption.weight(.medium))
                            .foregroundStyle(.primary)
                        Spacer()
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(Color.green.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                }

                if isTranscribingThis {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(speech.statusText.isEmpty ? "正在本地转写..." : speech.statusText)
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Button("取消", role: .destructive) {
                            speech.cancel()
                        }
                        .font(.footnote.weight(.medium))
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(Color.indigo.opacity(0.1), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                }

                if let toast = voiceprintToast {
                    HStack(spacing: 8) {
                        Image(systemName: "person.wave.2.fill")
                            .foregroundStyle(.teal)
                        Text(toast)
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(.primary)
                        Spacer()
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 9)
                    .background(Color.teal.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .transition(.opacity)
                }

                // 主文稿展示区
                if !displayedText.isEmpty {
                    let timelineItems = parseTimelineLines(from: displayedText)
                    let hasTimeline = !timelineItems.isEmpty
                    let hasSpeakers = timelineItems.contains { $0.speaker != nil }

                    ScrollView {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack(spacing: 8) {
                                Label(
                                    speech.lastEngineLabel.isEmpty ? "转写文稿" : "\(speech.lastEngineLabel)",
                                    systemImage: hasTimeline ? "person.2.wave.2.fill" : "sparkles"
                                )
                                .font(.caption.weight(.medium))
                                .foregroundStyle(.teal)
                                .lineLimit(1)
                                Spacer()
                                if hasSpeakers && !voiceprints.profiles.isEmpty && !isTranscribingThis {
                                    Button {
                                        runManualVoiceprintMatch()
                                    } label: {
                                        HStack(spacing: 4) {
                                            if isMatchingVoiceprints {
                                                ProgressView()
                                                    .controlSize(.mini)
                                            } else {
                                                Image(systemName: "person.wave.2")
                                                    .font(.caption2)
                                            }
                                            Text("识人")
                                        }
                                        .font(.caption.weight(.medium))
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 3)
                                        .background(Color.teal.opacity(0.14), in: Capsule())
                                        .foregroundStyle(.teal)
                                    }
                                    .buttonStyle(.plain)
                                    .disabled(isMatchingVoiceprints)
                                }
                                if hasTimeline {
                                    Button(forcePlainText ? "时间轴" : "纯文本") {
                                        forcePlainText.toggle()
                                    }
                                    .font(.caption.weight(.medium))
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 3)
                                    .background(Color(.tertiarySystemFill), in: Capsule())
                                }
                                Text("\(displayedText.count) 字")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.secondary)
                            }
                            if hasSpeakers && !forcePlainText {
                                Text("点击说话人标签可批量改名并记住声纹，下次录音自动识别")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                            Divider()

                            if hasTimeline && !forcePlainText {
                                LazyVStack(alignment: .leading, spacing: 12) {
                                    ForEach(timelineItems) { seg in
                                        let isActive = audio.isCurrentItem(item.url)
                                            && seg.seconds != nil
                                            && audio.currentTime >= (seg.seconds ?? 0)
                                            && {
                                                if let nextSeg = timelineItems.first(where: { $0.id == seg.id + 1 }),
                                                   let nextSec = nextSeg.seconds {
                                                    return audio.currentTime < nextSec
                                                }
                                                return true
                                            }()

                                        VStack(alignment: .leading, spacing: 8) {
                                            HStack(spacing: 10) {
                                                if let spk = seg.speaker {
                                                    Button {
                                                        let count = timelineItems.filter { $0.speaker == spk }.count
                                                        taggingSpeaker = SpeakerTagTarget(id: spk, speakerLabel: spk, lineCount: count)
                                                    } label: {
                                                        HStack(spacing: 5) {
                                                            Text(spk)
                                                            Image(systemName: "pencil")
                                                                .font(.system(size: 10, weight: .semibold))
                                                                .opacity(0.8)
                                                        }
                                                        .font(.caption.weight(.semibold))
                                                        .padding(.horizontal, 11)
                                                        .padding(.vertical, 6)
                                                        .background(speakerColor(for: seg.speakerIndex).opacity(0.16), in: Capsule())
                                                        .foregroundStyle(speakerColor(for: seg.speakerIndex))
                                                        .contentShape(Capsule())
                                                    }
                                                    .buttonStyle(.borderless)
                                                }

                                                if let timeLabel = seg.timeLabel, let secs = seg.seconds {
                                                    Button {
                                                        jumpAndPlay(to: secs)
                                                    } label: {
                                                        HStack(spacing: 4) {
                                                            Image(systemName: "play.fill")
                                                                .font(.system(size: 9))
                                                            Text(timeLabel)
                                                                .font(.caption.monospacedDigit().weight(.medium))
                                                        }
                                                        .padding(.horizontal, 9)
                                                        .padding(.vertical, 6)
                                                        .background(Color.blue.opacity(isActive ? 0.22 : 0.1), in: Capsule())
                                                        .foregroundStyle(.blue)
                                                        .contentShape(Capsule())
                                                    }
                                                    .buttonStyle(.borderless)
                                                }

                                                Spacer()
                                            }

                                            Text(seg.text)
                                                .font(.body)
                                                .lineSpacing(5)
                                                .foregroundStyle(.primary)
                                                .textSelection(.enabled)
                                                .frame(maxWidth: .infinity, alignment: .leading)
                                                .contentShape(Rectangle())
                                                .onTapGesture {
                                                    if let secs = seg.seconds {
                                                        jumpAndPlay(to: secs)
                                                    }
                                                }
                                        }
                                        .padding(10)
                                        .background(
                                            isActive ? Color.blue.opacity(0.08) : Color(.tertiarySystemGroupedBackground).opacity(0.6),
                                            in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        )
                                    }
                                }
                            } else {
                                Text(displayedText)
                                    .font(.body)
                                    .lineSpacing(6)
                                    .textSelection(.enabled)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                        .padding(16)
                    }
                    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                } else if !isTranscribingThis {
                    VStack(spacing: 14) {
                        Spacer()
                        Image(systemName: speech.selectedCloudProfile == nil ? "text.bubble" : "cloud.fill")
                            .font(.system(size: 46))
                            .foregroundStyle(speech.selectedCloudProfile == nil ? Color.indigo.opacity(0.75) : Color.blue.opacity(0.8))
                        Text(speech.selectedCloudProfile == nil ? "手机端侧语音转文字" : "远程云转写 · \(speech.currentEngineDisplayName)")
                            .font(.headline)
                        Text(speech.selectedCloudProfile == nil
                             ? "使用 Apple 端侧模型免费离线转写，也可在上方切换至远程云转写获取更高精度。"
                             : (speech.selectedCloudProfile?.isConfigured == true
                                ? "将上传音频到「\(speech.currentEngineDisplayName)」进行高精度转写，结果会自动保存为 .txt 文稿。"
                                : "「\(speech.currentEngineDisplayName)」尚未配置端点与 API Key，请点击下方按钮完成配置。"))
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 24)
                        Spacer()
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                } else {
                    Spacer()
                }

                // 底部操作按钮
                if !displayedText.isEmpty && !isTranscribingThis {
                    HStack(spacing: 10) {
                        Button {
                            UIPasteboard.general.string = displayedText
                            copied = true
                            Task {
                                try? await Task.sleep(nanoseconds: 1_500_000_000)
                                copied = false
                            }
                        } label: {
                            Label(copied ? "已复制" : "复制全文", systemImage: copied ? "checkmark" : "doc.on.doc")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 12)
                                .background(Color.blue, in: RoundedRectangle(cornerRadius: 13, style: .continuous))
                                .foregroundStyle(.white)
                        }

                        ShareLink(item: displayedText) {
                            Label("分享", systemImage: "square.and.arrow.up")
                                .font(.subheadline.weight(.semibold))
                                .padding(.horizontal, 18)
                                .padding(.vertical, 12)
                                .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 13, style: .continuous))
                        }

                        Button {
                            if let profile = speech.selectedCloudProfile, !profile.isConfigured {
                                showCloudConfig = true
                            } else {
                                speech.transcribe(audioURL: item.url)
                            }
                        } label: {
                            Image(systemName: "arrow.clockwise")
                                .font(.subheadline.weight(.semibold))
                                .padding(.horizontal, 14)
                                .padding(.vertical, 12)
                                .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 13, style: .continuous))
                        }
                        .accessibilityLabel("使用当前引擎重新转写")
                    }
                } else if !isTranscribingThis {
                    if let profile = speech.selectedCloudProfile, !profile.isConfigured {
                        Button {
                            showCloudConfig = true
                        } label: {
                            Label("配置「\(profile.displayName)」端点与 Key", systemImage: "slider.horizontal.3")
                                .font(.body.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 13)
                                .background(Color.blue, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .foregroundStyle(.white)
                        }
                    } else {
                        Button {
                            speech.transcribe(audioURL: item.url)
                        } label: {
                            Label("使用「\(speech.currentEngineDisplayName)」开始转写", systemImage: speech.selectedCloudProfile == nil ? "waveform.and.mic" : "cloud.fill")
                                .font(.body.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 13)
                                .background(speech.selectedCloudProfile == nil ? Color.indigo : Color.blue, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .foregroundStyle(.white)
                        }
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(Color(.systemGroupedBackground))
            .navigationTitle("语音转文字")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("完成") { dismiss() }
                }
            }
            .sheet(isPresented: $showCloudConfig) {
                NavigationStack {
                    TranscriptionSettingsView(showsDoneButton: true)
                        .environmentObject(speech)
                }
            }
            .sheet(item: $taggingSpeaker) { target in
                SpeakerTagSheetView(
                    originalLabel: target.speakerLabel,
                    lineCount: target.lineCount,
                    audioURL: normalizedURL,
                    audioDuration: item.durationSeconds,
                    transcriptText: displayedText
                ) { newName, enrollResult in
                    let updated = VoiceprintManager.replaceSpeakerLabels(
                        in: displayedText,
                        mapping: [target.speakerLabel: newName]
                    )
                    speech.saveTranscript(updated, for: normalizedURL)
                    if let enrollMsg = enrollResult {
                        showToast(enrollMsg)
                    } else {
                        showToast("已将「\(target.speakerLabel)」全部替换为「\(newName)」")
                    }
                }
                .environmentObject(voiceprints)
                .presentationDetents([.medium, .large])
            }
        }
    }
}

private struct SpeakerTagSheetView: View {
    let originalLabel: String
    let lineCount: Int
    let audioURL: URL
    let audioDuration: Double
    let transcriptText: String
    let onSaved: (String, String?) -> Void

    @EnvironmentObject private var voiceprints: VoiceprintManager
    @Environment(\.dismiss) private var dismiss

    @State private var nameInput: String
    @State private var rememberVoiceprint: Bool = true
    @State private var isEnrolling: Bool = false
    @State private var errorText: String?

    init(
        originalLabel: String,
        lineCount: Int,
        audioURL: URL,
        audioDuration: Double,
        transcriptText: String,
        onSaved: @escaping (String, String?) -> Void
    ) {
        self.originalLabel = originalLabel
        self.lineCount = lineCount
        self.audioURL = audioURL
        self.audioDuration = audioDuration
        self.transcriptText = transcriptText
        self.onSaved = onSaved
        let isGeneric = originalLabel.hasPrefix("说话人") || originalLabel.lowercased().hasPrefix("speaker")
        _nameInput = State(initialValue: isGeneric ? "" : originalLabel)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        Text("当前标签")
                            .foregroundStyle(.secondary)
                        Spacer()
                        Text("\(originalLabel)（本篇 \(lineCount) 句）")
                            .fontWeight(.medium)
                    }

                    TextField("输入姓名或称呼（如：我、张总、李经理）", text: $nameInput)
                        .autocorrectionDisabled()
                } header: {
                    Text("标记说话人")
                }

                if !voiceprints.profiles.isEmpty {
                    Section("常用说话人快捷选择") {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(voiceprints.profiles) { profile in
                                    let isSelected = nameInput.trimmingCharacters(in: .whitespacesAndNewlines) == profile.name
                                    Button {
                                        nameInput = profile.name
                                    } label: {
                                        HStack(spacing: 4) {
                                            Image(systemName: "person.fill")
                                                .font(.caption2)
                                            Text(profile.name)
                                                .font(.subheadline.weight(.medium))
                                        }
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 7)
                                        .background(isSelected ? Color.blue : Color(.tertiarySystemFill), in: Capsule())
                                        .foregroundStyle(isSelected ? .white : .primary)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                            .padding(.vertical, 4)
                        }
                    }
                }

                Section {
                    Toggle(isOn: $rememberVoiceprint) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("记住声纹，下次自动识别")
                            Text("使用本机内置 CAM++ 声纹模型提取特征，仅保存在手机本地，不上传云端")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .disabled(!voiceprints.isModelReady)
                } footer: {
                    if !voiceprints.isModelReady {
                        Text("未检测到内置声纹模型，仅执行批量改名。")
                    } else {
                        Text("多次标记同一说话人会自动融合多条声纹样本，跨会议识别越用越准。")
                    }
                }

                if let errorText {
                    Section {
                        Text(errorText)
                            .font(.footnote)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("标记说话人")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("取消") { dismiss() }
                        .disabled(isEnrolling)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if isEnrolling {
                        ProgressView()
                    } else {
                        Button("保存") {
                            saveAction()
                        }
                        .fontWeight(.semibold)
                        .disabled(nameInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
        }
    }

    private func saveAction() {
        let trimmed = nameInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        guard rememberVoiceprint && voiceprints.isModelReady else {
            onSaved(trimmed, nil)
            dismiss()
            return
        }

        let segsMap = VoiceprintManager.extractSpeakerSegments(from: transcriptText, audioDuration: audioDuration)
        let targetSegs = segsMap[originalLabel] ?? []

        guard !targetSegs.isEmpty else {
            onSaved(trimmed, "已替换为「\(trimmed)」（有效语音片段过短，未写入声纹）")
            dismiss()
            return
        }

        isEnrolling = true
        errorText = nil
        Task {
            do {
                let saved = try await voiceprints.enrollSpeaker(
                    name: trimmed,
                    audioURL: audioURL,
                    segments: targetSegs
                )
                isEnrolling = false
                onSaved(trimmed, "已记住「\(saved.name)」的声纹（共 \(saved.sampleCount) 条样本）")
                dismiss()
            } catch {
                isEnrolling = false
                errorText = "声纹提取失败：\(error.localizedDescription)"
            }
        }
    }
}
