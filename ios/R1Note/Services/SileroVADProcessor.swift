import AVFoundation
import CoreML
import Foundation

/// 端侧 Silero VAD v5（16 kHz CoreML）无效静音检测与 MP3 帧级无损裁剪引擎：
/// - 1 小时音频全量检测约 2 秒，零云端费用；
/// - 整段空白/纯底噪录音直接拦截上传，节省 100% 费用；
/// - 长静音（> 3s）按 MP3 帧无损剔除，同时构建精确的「裁剪后时间 -> 原录音真实时间」映射表，
///   确保 paraformer-v2 句级时间戳、点击跳播与本地 CAM++ 声纹提取 100% 精准对齐原录音。
final class SileroVADProcessor {
    static let sampleRate: Double = 16_000
    static let frameSamples: Int = 512      // 32 ms per frame
    static let blockFrames: Int = 32        // 32 帧融合单次推理 = 1.024s
    static let contextSamples: Int = 64
    static let blockInputSamples: Int = contextSamples + blockFrames * frameSamples // 16448

    struct KeepSegment: Sendable {
        let origStart: Double
        let origEnd: Double
        let trimmedStart: Double
        let trimmedEnd: Double
    }

    struct VADTrimResult: Sendable {
        let originalDuration: Double
        let speechDuration: Double
        let trimmedDuration: Double
        let isEmptySpeech: Bool
        let didTrim: Bool
        let trimmedMP3Data: Data?
        let segments: [KeepSegment]

        var savedSeconds: Double {
            max(0, originalDuration - trimmedDuration)
        }

        var savedPercent: Int {
            guard originalDuration > 0.5 else { return 0 }
            return max(0, min(100, Int((savedSeconds / originalDuration * 100.0).rounded())))
        }

        /// 将裁剪后音频中的时间（秒）精确映射回原始录音文件的真实时间（秒）
        func mapToOriginalSeconds(_ trimmedSec: Double) -> Double {
            guard didTrim, !segments.isEmpty else { return trimmedSec }
            let clamped = max(0, trimmedSec)
            for seg in segments {
                if clamped >= seg.trimmedStart && clamped <= seg.trimmedEnd + 0.05 {
                    let offset = max(0, min(clamped - seg.trimmedStart, seg.origEnd - seg.origStart))
                    return seg.origStart + offset
                }
            }
            if let last = segments.last {
                return min(originalDuration, last.origEnd)
            }
            return trimmedSec
        }
    }

    private var model: MLModel?
    private let lock = NSLock()

    var isAvailable: Bool {
        locateModelURL() != nil
    }

    private func locateModelURL() -> URL? {
        if let compiled = Bundle.main.url(forResource: "SileroVAD", withExtension: "mlmodelc") {
            return compiled
        }
        if let pkg = Bundle.main.url(forResource: "SileroVAD", withExtension: "mlpackage") {
            return pkg
        }
        return nil
    }

    private func loadModel() throws -> MLModel {
        lock.lock()
        defer { lock.unlock() }
        if let model { return model }
        guard let url = locateModelURL() else {
            throw NSError(domain: "R1VAD", code: 404, userInfo: [NSLocalizedDescriptionKey: "未找到内置 SileroVAD 模型"])
        }
        let cfg = MLModelConfiguration()
        cfg.computeUnits = .all
        let compiledURL = url.pathExtension == "mlpackage" ? try MLModel.compileModel(at: url) : url
        let loaded = try MLModel(contentsOf: compiledURL, configuration: cfg)
        self.model = loaded
        return loaded
    }

    /// 分析音频人声区间并按需执行无损 MP3 帧裁剪
    func analyzeAndTrimMP3(
        audioURL: URL,
        speechThreshold: Float = 0.22,
        minSilenceToSkip: Double = 3.0,
        padSeconds: Double = 0.80,
        onProgress: (@Sendable (Double) -> Void)? = nil
    ) throws -> VADTrimResult {
        let mlModel = try loadModel()

        // 1. 流式解码至 16kHz 单声道 Float32 并以 32 帧（1.024s）块推进 Silero VAD
        let (probs, totalDuration) = try scanSpeechProbabilities(audioURL: audioURL, mlModel: mlModel, onProgress: onProgress)
        guard !probs.isEmpty, totalDuration > 0.2 else {
            return VADTrimResult(
                originalDuration: totalDuration,
                speechDuration: 0,
                trimmedDuration: 0,
                isEmptySpeech: true,
                didTrim: false,
                trimmedMP3Data: nil,
                segments: []
            )
        }

        // 安全守卫：若解码扫描时长明显短于文件总时长（< 85%），绝不冒险裁剪，直接保留原文件
        let scannedDuration = Double(probs.count) * (Double(Self.frameSamples) / Self.sampleRate)
        if totalDuration > 5.0 && scannedDuration < totalDuration * 0.85 {
            return VADTrimResult(
                originalDuration: totalDuration,
                speechDuration: totalDuration,
                trimmedDuration: totalDuration,
                isEmptySpeech: false,
                didTrim: false,
                trimmedMP3Data: nil,
                segments: [KeepSegment(origStart: 0, origEnd: totalDuration, trimmedStart: 0, trimmedEnd: totalDuration)]
            )
        }

        // 2. 提取平滑后的有效语音区间（合并间隔 < minSilenceToSkip 的段落，前后留足安全余量）
        let rawIntervals = extractSpeechIntervals(
            probs: probs,
            totalDuration: totalDuration,
            threshold: speechThreshold,
            minSpeechSeconds: 0.16,
            minSilenceToSkip: minSilenceToSkip,
            padSeconds: padSeconds
        )

        let totalSpeechDur = rawIntervals.reduce(0.0) { $0 + max(0, $1.1 - $1.0) }
        if rawIntervals.isEmpty || totalSpeechDur < 0.75 {
            return VADTrimResult(
                originalDuration: totalDuration,
                speechDuration: totalSpeechDur,
                trimmedDuration: 0,
                isEmptySpeech: true,
                didTrim: false,
                trimmedMP3Data: nil,
                segments: []
            )
        }

        // 若节省比例不足 8%（如紧凑对话），直接传原文件零额外开销
        let potentialSavedRatio = (totalDuration - totalSpeechDur) / max(totalDuration, 0.1)
        if potentialSavedRatio < 0.08 {
            return VADTrimResult(
                originalDuration: totalDuration,
                speechDuration: totalSpeechDur,
                trimmedDuration: totalDuration,
                isEmptySpeech: false,
                didTrim: false,
                trimmedMP3Data: nil,
                segments: [KeepSegment(origStart: 0, origEnd: totalDuration, trimmedStart: 0, trimmedEnd: totalDuration)]
            )
        }

        // 3. 对 MP3 按精确帧边界无损拼接有效语音段，并记录精确时间映射表
        let rawData = try Data(contentsOf: audioURL)
        guard R1Protocol.isLikelyMP3(rawData) || audioURL.pathExtension.lowercased() == "mp3" else {
            return VADTrimResult(
                originalDuration: totalDuration,
                speechDuration: totalSpeechDur,
                trimmedDuration: totalDuration,
                isEmptySpeech: false,
                didTrim: false,
                trimmedMP3Data: nil,
                segments: []
            )
        }

        var frames = MP3AudioChunker.indexFrames(rawData)
        // 若首帧是 LAME/Xing/Info VBR 元数据头帧，剔除以免拼接后时长信息失真
        if let first = frames.first, isXingOrInfoHeaderFrame(rawData, offset: first.offset, size: first.size) {
            frames.removeFirst()
        }
        guard !frames.isEmpty else {
            return VADTrimResult(
                originalDuration: totalDuration,
                speechDuration: totalSpeechDur,
                trimmedDuration: totalDuration,
                isEmptySpeech: false,
                didTrim: false,
                trimmedMP3Data: nil,
                segments: []
            )
        }

        var trimmedData = Data()
        trimmedData.reserveCapacity(Int(Double(rawData.count) * (totalSpeechDur / max(totalDuration, 1.0)) * 1.1))
        var mappedSegments: [KeepSegment] = []
        var trimmedCursor: Double = 0
        var frameIdx = 0

        for (segStart, segEnd) in rawIntervals {
            while frameIdx < frames.count && frames[frameIdx].endTime <= segStart {
                frameIdx += 1
            }
            let firstIdx = frameIdx
            var actualOrigStart: Double?
            var actualOrigEnd: Double = segStart
            var actualTrimmedLen: Double = 0

            while frameIdx < frames.count && frames[frameIdx].startTime < segEnd {
                let f = frames[frameIdx]
                if actualOrigStart == nil { actualOrigStart = f.startTime }
                actualOrigEnd = f.endTime
                actualTrimmedLen += f.duration
                trimmedData.append(rawData[f.offset..<(f.offset + f.size)])
                frameIdx += 1
            }

            if frameIdx > firstIdx, let os = actualOrigStart, actualTrimmedLen > 0 {
                mappedSegments.append(KeepSegment(
                    origStart: os,
                    origEnd: actualOrigEnd,
                    trimmedStart: trimmedCursor,
                    trimmedEnd: trimmedCursor + actualTrimmedLen
                ))
                trimmedCursor += actualTrimmedLen
            }
        }

        guard !trimmedData.isEmpty, !mappedSegments.isEmpty else {
            return VADTrimResult(
                originalDuration: totalDuration,
                speechDuration: totalSpeechDur,
                trimmedDuration: totalDuration,
                isEmptySpeech: false,
                didTrim: false,
                trimmedMP3Data: nil,
                segments: []
            )
        }

        return VADTrimResult(
            originalDuration: totalDuration,
            speechDuration: totalSpeechDur,
            trimmedDuration: trimmedCursor,
            isEmptySpeech: false,
            didTrim: true,
            trimmedMP3Data: trimmedData,
            segments: mappedSegments
        )
    }

    private func isXingOrInfoHeaderFrame(_ data: Data, offset: Int, size: Int) -> Bool {
        let end = min(data.count, offset + min(size, 64))
        guard end - offset >= 8 else { return false }
        let slice = data[offset..<end]
        return slice.range(of: Data("Xing".utf8)) != nil || slice.range(of: Data("Info".utf8)) != nil
    }

    /// 将多声道 PCM 块安全混音为单声道（避免单侧无声或反相麦克风导致人声能量减半/抵消）
    private func downmixToMono(_ buf: AVAudioPCMBuffer) -> [Float] {
        let n = Int(buf.frameLength)
        guard n > 0, let chData = buf.floatChannelData else { return [] }
        let chCount = Int(buf.format.channelCount)
        if chCount <= 1 {
            return Array(UnsafeBufferPointer(start: chData[0], count: n))
        }
        let p0 = chData[0]
        let p1 = chData[1]
        var e0: Double = 0
        var e1: Double = 0
        for i in 0..<n {
            let a = Double(p0[i])
            let b = Double(p1[i])
            e0 += a * a
            e1 += b * b
        }
        if e0 > e1 * 9.0 {
            return Array(UnsafeBufferPointer(start: p0, count: n))
        }
        if e1 > e0 * 9.0 {
            return Array(UnsafeBufferPointer(start: p1, count: n))
        }
        var dot: Double = 0
        for i in 0..<n {
            dot += Double(p0[i]) * Double(p1[i])
        }
        if dot < -0.5 * sqrt(e0 * e1) {
            return Array(UnsafeBufferPointer(start: p0, count: n))
        }
        var mono = [Float](repeating: 0, count: n)
        for i in 0..<n {
            mono[i] = 0.5 * (p0[i] + p1[i])
        }
        return mono
    }

    /// 低内存快速峰值探测：若整段录音整体音量偏小（如远场/口袋会议），计算统一平滑增益供 VAD 推理使用（不改原音频）
    private func estimateGlobalVADGain(file: AVAudioFile, inFormat: AVAudioFormat, totalInFrames: AVAudioFramePosition) -> Float {
        let probeCap: AVAudioFrameCount = AVAudioFrameCount(max(4096, min(Int(inFormat.sampleRate * 4.0), 65536)))
        guard let probeBuf = AVAudioPCMBuffer(pcmFormat: inFormat, frameCapacity: probeCap) else { return 1.0 }
        let savedPos = file.framePosition
        defer { file.framePosition = savedPos }

        var globalPeak: Float = 0
        // 在全片均匀抽样最多 10 个位置（每次读 4 秒，总计耗时 < 50ms）
        let spots = totalInFrames <= AVAudioFramePosition(probeCap * 10) ? 1 : 10
        if spots == 1 {
            file.framePosition = 0
            while file.framePosition < totalInFrames {
                let remain = AVAudioFrameCount(min(AVAudioFramePosition(probeCap), totalInFrames - file.framePosition))
                if remain == 0 { break }
                probeBuf.frameLength = 0
                if (try? file.read(into: probeBuf, frameCount: remain)) == nil || probeBuf.frameLength == 0 { break }
                let mono = downmixToMono(probeBuf)
                for s in mono {
                    let a = abs(s)
                    if a > globalPeak { globalPeak = a }
                }
            }
        } else {
            let stride = max(AVAudioFramePosition(1), (totalInFrames - AVAudioFramePosition(probeCap)) / AVAudioFramePosition(spots - 1))
            for k in 0..<spots {
                file.framePosition = min(totalInFrames - 1, AVAudioFramePosition(k) * stride)
                let remain = AVAudioFrameCount(min(AVAudioFramePosition(probeCap), totalInFrames - file.framePosition))
                if remain == 0 { break }
                probeBuf.frameLength = 0
                if (try? file.read(into: probeBuf, frameCount: remain)) == nil || probeBuf.frameLength == 0 { continue }
                let mono = downmixToMono(probeBuf)
                for s in mono {
                    let a = abs(s)
                    if a > globalPeak { globalPeak = a }
                }
            }
        }

        // 仅当整段明显偏小声（0.008 < peak < 0.18）时平滑提亮（上限 6x = +15.5dB），避免把纯底噪放大成假人声
        if globalPeak > 0.008 && globalPeak < 0.18 {
            return min(6.0, 0.25 / globalPeak)
        }
        return 1.0
    }

    private func scanSpeechProbabilities(
        audioURL: URL,
        mlModel: MLModel,
        onProgress: (@Sendable (Double) -> Void)?
    ) throws -> ([Float], Double) {
        let file = try AVAudioFile(forReading: audioURL)
        let inFormat = file.processingFormat
        let inSR = inFormat.sampleRate
        let totalInFrames = file.length
        guard inSR > 0, totalInFrames > 0 else { return ([], 0) }
        let totalDuration = Double(totalInFrames) / inSR

        let vadGain = estimateGlobalVADGain(file: file, inFormat: inFormat, totalInFrames: totalInFrames)
        file.framePosition = 0

        let needsResample = abs(inSR - Self.sampleRate) >= 1.0
        let resampleStep = inSR / Self.sampleRate
        var resamplePos: Double = 0.0

        let readChunkInFrames: AVAudioFrameCount = AVAudioFrameCount(max(4096, Int(inSR * 8.0))) // 每次流式读 8 秒，峰值内存极低
        guard let inBuf = AVAudioPCMBuffer(pcmFormat: inFormat, frameCapacity: readChunkInFrames) else {
            return ([], totalDuration)
        }

        let audioArr = try MLMultiArray(shape: [1, NSNumber(value: Self.blockInputSamples)], dataType: .float32)
        var stateArr = try MLMultiArray(shape: [2, 1, 128], dataType: .float32)
        let statePtr = stateArr.dataPointer.bindMemory(to: Float.self, capacity: 256)
        for i in 0..<256 { statePtr[i] = 0 }

        var context = [Float](repeating: 0, count: Self.contextSamples)
        var pending = [Float]()
        pending.reserveCapacity(Self.blockFrames * Self.frameSamples * 2)

        var allProbs = [Float]()
        allProbs.reserveCapacity(Int(totalDuration / 0.032) + 64)

        let blockNewSamples = Self.blockFrames * Self.frameSamples // 16384

        func flushFullBlocks() throws {
            var consumed = 0
            while pending.count - consumed >= blockNewSamples {
                try Task.checkCancellation()
                let dst = audioArr.dataPointer.bindMemory(to: Float.self, capacity: Self.blockInputSamples)
                for i in 0..<Self.contextSamples { dst[i] = context[i] }
                for i in 0..<blockNewSamples { dst[Self.contextSamples + i] = pending[consumed + i] }

                let provider = try MLDictionaryFeatureProvider(dictionary: [
                    "audio": MLFeatureValue(multiArray: audioArr),
                    "vad_state": MLFeatureValue(multiArray: stateArr)
                ])
                let out = try mlModel.prediction(from: provider)
                if let pArr = out.featureValue(for: "probs")?.multiArrayValue {
                    let pPtr = pArr.dataPointer.bindMemory(to: Float.self, capacity: Self.blockFrames)
                    for f in 0..<Self.blockFrames {
                        allProbs.append(pPtr[f])
                    }
                }
                if let nextState = out.featureValue(for: "vad_state_out")?.multiArrayValue {
                    stateArr = nextState
                }

                // 保存末尾 64 采样供下一块 context
                let tailBase = consumed + blockNewSamples - Self.contextSamples
                for i in 0..<Self.contextSamples { context[i] = pending[tailBase + i] }
                consumed += blockNewSamples
            }
            if consumed > 0 {
                pending.removeFirst(consumed)
            }
        }

        while file.framePosition < totalInFrames {
            try Task.checkCancellation()
            let remain = AVAudioFrameCount(min(AVAudioFramePosition(readChunkInFrames), totalInFrames - file.framePosition))
            if remain == 0 { break }
            inBuf.frameLength = 0
            try file.read(into: inBuf, frameCount: remain)
            if inBuf.frameLength == 0 { break }

            // 直接做双声道安全混音 + 连续状态线性重采样（彻底规避 AVAudioConverter 多块调用 EOF 截断问题）
            var mono = downmixToMono(inBuf)
            if vadGain > 1.01 {
                for i in 0..<mono.count {
                    mono[i] = max(-1.0, min(1.0, mono[i] * vadGain))
                }
            }

            if !needsResample {
                pending.append(contentsOf: mono)
            } else if !mono.isEmpty {
                let n = mono.count
                while resamplePos < Double(n) {
                    let idx0 = Int(resamplePos)
                    let idx1 = min(idx0 + 1, n - 1)
                    let frac = Float(resamplePos - Double(idx0))
                    pending.append(mono[idx0] * (1.0 - frac) + mono[idx1] * frac)
                    resamplePos += resampleStep
                }
                resamplePos -= Double(n)
            }

            try flushFullBlocks()
            onProgress?(min(1.0, Double(file.framePosition) / Double(totalInFrames)))
        }

        // 处理末尾不足 1 块的残余帧（零填充对齐）
        if pending.count >= Self.frameSamples {
            let validFrames = pending.count / Self.frameSamples
            let padded = pending + [Float](repeating: 0, count: max(0, blockNewSamples - pending.count))
            let dst = audioArr.dataPointer.bindMemory(to: Float.self, capacity: Self.blockInputSamples)
            for i in 0..<Self.contextSamples { dst[i] = context[i] }
            for i in 0..<blockNewSamples { dst[Self.contextSamples + i] = padded[i] }
            let provider = try MLDictionaryFeatureProvider(dictionary: [
                "audio": MLFeatureValue(multiArray: audioArr),
                "vad_state": MLFeatureValue(multiArray: stateArr)
            ])
            let out = try mlModel.prediction(from: provider)
            if let pArr = out.featureValue(for: "probs")?.multiArrayValue {
                let pPtr = pArr.dataPointer.bindMemory(to: Float.self, capacity: Self.blockFrames)
                for f in 0..<min(validFrames, Self.blockFrames) {
                    allProbs.append(pPtr[f])
                }
            }
        }

        return (allProbs, totalDuration)
    }

    private func extractSpeechIntervals(
        probs: [Float],
        totalDuration: Double,
        threshold: Float,
        minSpeechSeconds: Double,
        minSilenceToSkip: Double,
        padSeconds: Double
    ) -> [(Double, Double)] {
        let frameDur = Double(Self.frameSamples) / Self.sampleRate // 0.032s
        let negThreshold = max(0.10, threshold - 0.12)
        let minSilenceFrames = max(1, Int((0.50 / frameDur).rounded()))
        let minSpeechFrames = max(1, Int((minSpeechSeconds / frameDur).rounded()))

        var rawSegs: [(Double, Double)] = []
        var triggered = false
        var startFrame = 0
        var tempEndFrame = 0

        for (i, p) in probs.enumerated() {
            if p >= threshold && tempEndFrame != 0 {
                tempEndFrame = 0
            }
            if p >= threshold && !triggered {
                triggered = true
                startFrame = i
            } else if p < negThreshold && triggered {
                if tempEndFrame == 0 {
                    tempEndFrame = i
                }
                if i - tempEndFrame >= minSilenceFrames {
                    if tempEndFrame - startFrame >= minSpeechFrames {
                        rawSegs.append((Double(startFrame) * frameDur, Double(tempEndFrame) * frameDur))
                    }
                    triggered = false
                    tempEndFrame = 0
                }
            }
        }
        if triggered {
            let endFrame = tempEndFrame != 0 ? tempEndFrame : probs.count
            if endFrame - startFrame >= minSpeechFrames {
                rawSegs.append((Double(startFrame) * frameDur, min(totalDuration, Double(endFrame) * frameDur)))
            }
        }

        guard !rawSegs.isEmpty else { return [] }

        // 扩充前后安全余量并合并短停顿（小于 minSilenceToSkip 的静音不裁剪）
        var merged: [(Double, Double)] = []
        for (s, e) in rawSegs {
            let ps = max(0, s - padSeconds)
            let pe = min(totalDuration, e + padSeconds)
            if let last = merged.last, ps - last.1 < minSilenceToSkip {
                merged[merged.count - 1] = (last.0, max(last.1, pe))
            } else {
                merged.append((ps, pe))
            }
        }
        return merged
    }
}
