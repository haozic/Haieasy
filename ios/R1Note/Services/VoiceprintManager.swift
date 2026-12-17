import Accelerate
import AVFoundation
import CoreML
import Foundation

// MARK: - Kaldi 兼容 80 维 FBank 特征提取器（16 kHz, 25ms/10ms, Povey 窗, 零第三方依赖）

enum KaldiFBankExtractor {
    static let sampleRate: Double = 16_000
    static let frameLength: Int = 400      // 25 ms @ 16 kHz
    static let frameShift: Int = 160       // 10 ms @ 16 kHz
    static let fftSize: Int = 512          // nextPow2(400)
    static let halfFFT: Int = 256          // fftSize / 2
    static let numMelBins: Int = 80
    static let lowFreq: Double = 20.0
    static let highFreq: Double = 8_000.0
    static let preemph: Float = 0.97
    static let epsilon: Float = 1.1920929e-7

    /// 预计算 Povey 窗: (0.5 - 0.5 * cos(2*pi*n/(N-1)))^0.85
    private static let poveyWindow: [Float] = {
        let n = frameLength
        let denom = Double(n - 1)
        return (0..<n).map { i in
            let hann = 0.5 - 0.5 * cos(2.0 * Double.pi * Double(i) / denom)
            return Float(pow(max(0.0, hann), 0.85))
        }
    }()

    /// 预计算 Kaldi 三角 Mel 滤波器组 [numMelBins][halfFFT + 1]
    /// 对应 torchaudio.compliance.kaldi.get_mel_banks（Kaldi 约定 Nyquist bin 256 权重为 0）
    private static let melFilterbank: [[Float]] = {
        @inline(__always)
        func hzToMel(_ hz: Double) -> Double {
            1127.0 * log(1.0 + hz / 700.0)
        }
        let melLow = hzToMel(lowFreq)
        let melHigh = hzToMel(highFreq)
        let melDelta = (melHigh - melLow) / Double(numMelBins + 1)
        let fftBinWidth = sampleRate / Double(fftSize)

        var banks = Array(repeating: Array(repeating: Float(0), count: halfFFT + 1), count: numMelBins)
        for m in 0..<numMelBins {
            let leftMel = melLow + Double(m) * melDelta
            let centerMel = melLow + Double(m + 1) * melDelta
            let rightMel = melLow + Double(m + 2) * melDelta
            for k in 0..<halfFFT {
                let mel = hzToMel(Double(k) * fftBinWidth)
                if mel > leftMel && mel < rightMel {
                    let up = (mel - leftMel) / (centerMel - leftMel)
                    let down = (rightMel - mel) / (rightMel - centerMel)
                    banks[m][k] = Float(max(0.0, min(up, down)))
                }
            }
        }
        return banks
    }()

    /// 从 16 kHz 单声道 Float32 波形提取 [numFrames, 80] 的 FBank（可选 CMVN 减均值）
    static func extract(samples: [Float], applyCMVN: Bool = true) -> [[Float]] {
        guard samples.count >= frameLength else { return [] }
        let numFrames = 1 + (samples.count - frameLength) / frameShift
        guard numFrames > 0 else { return [] }

        let log2n = vDSP_Length(9) // 2^9 = 512
        guard let fftSetup = vDSP_create_fftsetup(log2n, FFTRadix(kFFTRadix2)) else {
            return []
        }
        defer { vDSP_destroy_fftsetup(fftSetup) }

        var frameBuf = [Float](repeating: 0, count: frameLength)
        var padded = [Float](repeating: 0, count: fftSize)
        var realPart = [Float](repeating: 0, count: halfFFT)
        var imagPart = [Float](repeating: 0, count: halfFFT)
        var powerSpec = [Float](repeating: 0, count: halfFFT + 1)

        var features = [[Float]]()
        features.reserveCapacity(numFrames)

        let window = poveyWindow
        let banks = melFilterbank

        for f in 0..<numFrames {
            let start = f * frameShift
            for i in 0..<frameLength {
                frameBuf[i] = samples[start + i]
            }

            // 1. remove_dc_offset = True
            var meanVal: Float = 0
            vDSP_meanv(frameBuf, 1, &meanVal, vDSP_Length(frameLength))
            var negMean = -meanVal
            vDSP_vsadd(frameBuf, 1, &negMean, &frameBuf, 1, vDSP_Length(frameLength))

            // 2. preemphasis_coefficient = 0.97 (Kaldi: x[0] *= (1 - a), x[n] = x[n] - a * x[n-1])
            for i in stride(from: frameLength - 1, through: 1, by: -1) {
                frameBuf[i] -= preemph * frameBuf[i - 1]
            }
            frameBuf[0] -= preemph * frameBuf[0]

            // 3. Povey 窗
            vDSP_vmul(frameBuf, 1, window, 1, &frameBuf, 1, vDSP_Length(frameLength))

            // 4. 补零至 512 点并做实数 FFT
            for i in 0..<frameLength {
                padded[i] = frameBuf[i]
            }
            for i in frameLength..<fftSize {
                padded[i] = 0
            }

            realPart.withUnsafeMutableBufferPointer { realBuf in
                imagPart.withUnsafeMutableBufferPointer { imagBuf in
                    var split = DSPSplitComplex(realp: realBuf.baseAddress!, imagp: imagBuf.baseAddress!)
                    padded.withUnsafeBufferPointer { padBuf in
                        padBuf.baseAddress!.withMemoryRebound(to: DSPComplex.self, capacity: halfFFT) { complexPtr in
                            vDSP_ctoz(complexPtr, 2, &split, 1, vDSP_Length(halfFFT))
                        }
                    }
                    vDSP_fft_zrip(fftSetup, &split, 1, log2n, FFTDirection(FFT_FORWARD))

                    // vDSP_fft_zrip 内部放大了 2 倍，还原幅度需除以 2，即功率除以 4
                    let scale: Float = 0.25
                    let dc = realBuf[0]
                    let nyq = imagBuf[0]
                    powerSpec[0] = dc * dc * scale
                    powerSpec[halfFFT] = nyq * nyq * scale
                    for k in 1..<halfFFT {
                        let r = realBuf[k]
                        let im = imagBuf[k]
                        powerSpec[k] = (r * r + im * im) * scale
                    }
                }
            }

            // 5. 乘 Mel 滤波器组并取自然对数
            var melRow = [Float](repeating: 0, count: numMelBins)
            for m in 0..<numMelBins {
                var energy: Float = 0
                vDSP_dotpr(powerSpec, 1, banks[m], 1, &energy, vDSP_Length(halfFFT + 1))
                melRow[m] = logf(max(energy, epsilon))
            }
            features.append(melRow)
        }

        // 6. 帧级 CMVN 减均值
        if applyCMVN && !features.isEmpty {
            let invT = 1.0 / Float(features.count)
            for m in 0..<numMelBins {
                var sum: Float = 0
                for t in 0..<features.count {
                    sum += features[t][m]
                }
                let meanM = sum * invT
                for t in 0..<features.count {
                    features[t][m] -= meanM
                }
            }
        }

        return features
    }
}

// MARK: - 原生音频片段解码器（仅解码指定时间戳区间至 16 kHz 单声道 Float32）

enum AudioSegmentDecoder {
    struct TimeRange: Sendable {
        let startSeconds: Double
        let endSeconds: Double
        var duration: Double { max(0, endSeconds - startSeconds) }
    }

    /// 按需读取音频文件中指定时间区间并重采样为 16 kHz Float32 单声道
    static func decodeMono16k(url: URL, startSeconds: Double, endSeconds: Double) throws -> [Float] {
        let file = try AVAudioFile(forReading: url)
        let inFormat = file.processingFormat
        let inSR = inFormat.sampleRate
        let totalFrames = file.length
        guard inSR > 0, totalFrames > 0 else { return [] }

        let startFrame = max(AVAudioFramePosition(0), min(totalFrames, AVAudioFramePosition(startSeconds * inSR)))
        let endFrame = max(startFrame, min(totalFrames, AVAudioFramePosition(endSeconds * inSR)))
        let framesToRead = AVAudioFrameCount(endFrame - startFrame)
        guard framesToRead > 0 else { return [] }

        file.framePosition = startFrame
        guard let inBuffer = AVAudioPCMBuffer(pcmFormat: inFormat, frameCapacity: framesToRead) else {
            return []
        }
        try file.read(into: inBuffer, frameCount: framesToRead)
        guard inBuffer.frameLength > 0 else { return [] }

        // 若本来就是 16 kHz 单声道 Float32，直接拷贝
        if abs(inSR - 16_000) < 1.0,
           inFormat.channelCount == 1,
           let ch = inBuffer.floatChannelData?[0] {
            return Array(UnsafeBufferPointer(start: ch, count: Int(inBuffer.frameLength)))
        }

        guard let outFormat = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: 16_000,
            channels: 1,
            interleaved: false
        ), let converter = AVAudioConverter(from: inFormat, to: outFormat) else {
            return []
        }

        let ratio = 16_000.0 / inSR
        let outCap = AVAudioFrameCount(ceil(Double(inBuffer.frameLength) * ratio)) + 128
        guard let outBuffer = AVAudioPCMBuffer(pcmFormat: outFormat, frameCapacity: outCap) else {
            return []
        }

        var didProvide = false
        var convError: NSError?
        converter.convert(to: outBuffer, error: &convError) { _, outStatus in
            if didProvide {
                outStatus.pointee = .endOfStream
                return nil
            }
            didProvide = true
            outStatus.pointee = .haveData
            return inBuffer
        }

        if let convError {
            throw convError
        }
        guard outBuffer.frameLength > 0, let ch = outBuffer.floatChannelData?[0] else {
            return []
        }
        return Array(UnsafeBufferPointer(start: ch, count: Int(outBuffer.frameLength)))
    }
}

// MARK: - CoreML CAM++ 端侧声纹推理引擎（192 维单位向量）

final class CAMPlusVoiceprintEngine {
    static let targetFrames = 300       // 固定 3.0s 窗，Apple Neural Engine 100% 全图加速
    static let windowHopFrames = 150    // 1.5s 滑窗步长
    static let embeddingDim = 192

    private var model: MLModel?
    private let lock = NSLock()

    var isAvailable: Bool {
        locateCompiledModelURL() != nil
    }

    private func locateCompiledModelURL() -> URL? {
        if let compiled = Bundle.main.url(forResource: "CAMPlus", withExtension: "mlmodelc") {
            return compiled
        }
        if let pkg = Bundle.main.url(forResource: "CAMPlus", withExtension: "mlpackage") {
            return pkg
        }
        return nil
    }

    private func loadModel() throws -> MLModel {
        lock.lock()
        defer { lock.unlock() }
        if let model { return model }

        guard let url = locateCompiledModelURL() else {
            throw NSError(
                domain: "R1Voiceprint",
                code: 404,
                userInfo: [NSLocalizedDescriptionKey: "未找到内置 CAMPlus 声纹模型"]
            )
        }
        let config = MLModelConfiguration()
        config.computeUnits = .all
        let compiledURL: URL
        if url.pathExtension == "mlpackage" {
            compiledURL = try MLModel.compileModel(at: url)
        } else {
            compiledURL = url
        }
        let loaded = try MLModel(contentsOf: compiledURL, configuration: config)
        self.model = loaded
        return loaded
    }

    /// 对任意长度（建议 >= 0.8s）的 16 kHz 单声道波形提取 192 维 L2-normalized 声纹向量
    func extractEmbedding(from samples: [Float]) throws -> [Float] {
        // 至少需要 0.6s 语音才有可靠声纹
        guard samples.count >= 9_600 else {
            throw NSError(domain: "R1Voiceprint", code: 400, userInfo: [NSLocalizedDescriptionKey: "语音片段过短（不足 0.6 秒），无法提取有效声纹"])
        }

        // 先对整段提取 FBank（不做全局 CMVN，改在每个 300 帧窗内做 CMVN，与训练分布完全一致）
        let allFrames = KaldiFBankExtractor.extract(samples: samples, applyCMVN: false)
        guard !allFrames.isEmpty else {
            throw NSError(domain: "R1Voiceprint", code: 400, userInfo: [NSLocalizedDescriptionKey: "声学特征提取失败"])
        }

        var windows: [[[Float]]] = []
        if allFrames.count < Self.targetFrames {
            // 短片段循环拼接补足 300 帧（3D-Speaker 评估标准做法）
            var tiled = [[Float]]()
            tiled.reserveCapacity(Self.targetFrames)
            while tiled.count < Self.targetFrames {
                let remain = Self.targetFrames - tiled.count
                tiled.append(contentsOf: allFrames.prefix(remain))
            }
            windows.append(tiled)
        } else {
            var start = 0
            while start + Self.targetFrames <= allFrames.count {
                windows.append(Array(allFrames[start..<(start + Self.targetFrames)]))
                start += Self.windowHopFrames
                if windows.count >= 8 { break }
            }
            // 补上尾部窗覆盖末尾语音
            let tailStart = allFrames.count - Self.targetFrames
            if tailStart > 0 && (windows.isEmpty || (tailStart % Self.windowHopFrames) != 0) && windows.count < 8 {
                windows.append(Array(allFrames[tailStart..<allFrames.count]))
            }
        }

        var sumVec = [Float](repeating: 0, count: Self.embeddingDim)
        for win in windows {
            let normalizedWin = Self.applyWindowCMVN(win)
            let emb = try runSingleWindow(normalizedWin)
            for i in 0..<Self.embeddingDim {
                sumVec[i] += emb[i]
            }
        }

        return Self.l2Normalize(sumVec)
    }

    /// 从音频文件多段时间戳中抽取并融合为一条高精度声纹向量
    func extractEmbedding(audioURL: URL, segments: [AudioSegmentDecoder.TimeRange]) throws -> [Float] {
        // 优先选择清晰较长句（1.8s~10s），凑满约 18 秒总语音
        let validSegs = segments.filter { $0.duration >= 0.7 }
        guard !validSegs.isEmpty else {
            throw NSError(domain: "R1Voiceprint", code: 400, userInfo: [NSLocalizedDescriptionKey: "该说话人有效语音片段过短"])
        }

        let prioritized = validSegs.sorted { a, b in
            let scoreA = (a.duration >= 2.0 && a.duration <= 9.0) ? (100.0 + a.duration) : a.duration
            let scoreB = (b.duration >= 2.0 && b.duration <= 9.0) ? (100.0 + b.duration) : b.duration
            return scoreA > scoreB
        }

        var chosen: [AudioSegmentDecoder.TimeRange] = []
        var totalDur: Double = 0
        for seg in prioritized {
            let clippedEnd = min(seg.endSeconds, seg.startSeconds + 10.0)
            let clipped = AudioSegmentDecoder.TimeRange(startSeconds: seg.startSeconds, endSeconds: clippedEnd)
            chosen.append(clipped)
            totalDur += clipped.duration
            if totalDur >= 18.0 || chosen.count >= 6 { break }
        }

        var weightedSum = [Float](repeating: 0, count: Self.embeddingDim)
        var totalWeight: Float = 0
        var shortBucket: [Float] = []

        for seg in chosen {
            guard let pcm = try? AudioSegmentDecoder.decodeMono16k(
                url: audioURL,
                startSeconds: seg.startSeconds,
                endSeconds: seg.endSeconds
            ), !pcm.isEmpty else { continue }

            // 过短片段先合并进桶里一起算，避免单句太短方差大
            if pcm.count < 24_000 { // < 1.5s
                shortBucket.append(contentsOf: pcm)
                continue
            }

            if let emb = try? extractEmbedding(from: pcm) {
                let w = Float(min(seg.duration, 8.0))
                for i in 0..<Self.embeddingDim {
                    weightedSum[i] += emb[i] * w
                }
                totalWeight += w
            }
        }

        if shortBucket.count >= 9_600 {
            if let emb = try? extractEmbedding(from: shortBucket) {
                let w = Float(min(Double(shortBucket.count) / 16_000.0, 6.0))
                for i in 0..<Self.embeddingDim {
                    weightedSum[i] += emb[i] * w
                }
                totalWeight += w
            }
        }

        guard totalWeight > 0 else {
            throw NSError(domain: "R1Voiceprint", code: 400, userInfo: [NSLocalizedDescriptionKey: "未能从音频中提取出有效声纹"])
        }

        return Self.l2Normalize(weightedSum)
    }

    private func runSingleWindow(_ frames: [[Float]]) throws -> [Float] {
        let mlModel = try loadModel()
        let arr = try MLMultiArray(shape: [1, NSNumber(value: Self.targetFrames), 80], dataType: .float32)
        let ptr = arr.dataPointer.bindMemory(to: Float.self, capacity: Self.targetFrames * 80)
        for t in 0..<Self.targetFrames {
            let row = frames[t]
            let base = t * 80
            for m in 0..<80 {
                ptr[base + m] = row[m]
            }
        }

        let input = try MLDictionaryFeatureProvider(dictionary: ["fbank": MLFeatureValue(multiArray: arr)])
        let output = try mlModel.prediction(from: input)
        guard let outArray = output.featureValue(for: "embedding")?.multiArrayValue else {
            throw NSError(domain: "R1Voiceprint", code: 500, userInfo: [NSLocalizedDescriptionKey: "声纹模型未返回 embedding 输出"])
        }

        var result = [Float](repeating: 0, count: Self.embeddingDim)
        let count = min(Self.embeddingDim, outArray.count)
        if outArray.dataType == .float32 {
            let outPtr = outArray.dataPointer.bindMemory(to: Float.self, capacity: count)
            for i in 0..<count {
                result[i] = outPtr[i]
            }
        } else {
            for i in 0..<count {
                result[i] = outArray[i].floatValue
            }
        }
        return Self.l2Normalize(result)
    }

    private static func applyWindowCMVN(_ frames: [[Float]]) -> [[Float]] {
        var out = frames
        let tCount = out.count
        guard tCount > 0 else { return out }
        let invT = 1.0 / Float(tCount)
        for m in 0..<80 {
            var sum: Float = 0
            for t in 0..<tCount { sum += out[t][m] }
            let mean = sum * invT
            for t in 0..<tCount { out[t][m] -= mean }
        }
        return out
    }

    static func l2Normalize(_ v: [Float]) -> [Float] {
        var normSq: Float = 0
        vDSP_dotpr(v, 1, v, 1, &normSq, vDSP_Length(v.count))
        let norm = sqrtf(max(normSq, 1e-12))
        var inv = 1.0 / norm
        var out = [Float](repeating: 0, count: v.count)
        vDSP_vsmul(v, 1, &inv, &out, 1, vDSP_Length(v.count))
        return out
    }

    static func cosineSimilarity(_ a: [Float], _ b: [Float]) -> Float {
        guard a.count == b.count, !a.isEmpty else { return 0 }
        var dot: Float = 0
        vDSP_dotpr(a, 1, b, 1, &dot, vDSP_Length(a.count))
        return dot
    }
}

// MARK: - 常用说话人声纹档案与本地管理

struct SpeakerVoiceprint: Identifiable, Codable, Equatable {
    let id: String
    var name: String
    /// 历史多条 192 维 L2-normalized 声纹样本（最多保留最近 8 条，越用越准）
    var embeddings: [[Float]]
    var updatedAt: Date

    var sampleCount: Int { embeddings.count }

    /// 计算该人物的质心声纹向量
    var centroidEmbedding: [Float] {
        guard let first = embeddings.first else { return [] }
        if embeddings.count == 1 { return first }
        var sum = [Float](repeating: 0, count: first.count)
        for vec in embeddings where vec.count == first.count {
            for i in 0..<first.count {
                sum[i] += vec[i]
            }
        }
        return CAMPlusVoiceprintEngine.l2Normalize(sum)
    }

    /// 综合相似度：0.65 * 质心相似度 + 0.35 * 最佳单样本相似度（兼顾稳定性与多场景容错）
    func matchScore(against query: [Float]) -> Float {
        guard !embeddings.isEmpty else { return 0 }
        let centroidScore = CAMPlusVoiceprintEngine.cosineSimilarity(centroidEmbedding, query)
        var maxSampleScore: Float = -1
        for sample in embeddings {
            let s = CAMPlusVoiceprintEngine.cosineSimilarity(sample, query)
            if s > maxSampleScore { maxSampleScore = s }
        }
        return 0.65 * centroidScore + 0.35 * maxSampleScore
    }
}

enum VoiceprintSensitivity: String, CaseIterable, Identifiable {
    case strict = "strict"
    case balanced = "balanced"
    case relaxed = "relaxed"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .strict: return "严格 (0.60)"
        case .balanced: return "均衡 (0.50)"
        case .relaxed: return "宽松 (0.42)"
        }
    }

    var threshold: Float {
        switch self {
        case .strict: return 0.60
        case .balanced: return 0.50
        case .relaxed: return 0.42
        }
    }
}

@MainActor
final class VoiceprintManager: ObservableObject {
    @Published private(set) var profiles: [SpeakerVoiceprint] = []
    @Published var isAutoMatchEnabled: Bool {
        didSet { UserDefaults.standard.set(isAutoMatchEnabled, forKey: Self.autoMatchKey) }
    }
    @Published var sensitivity: VoiceprintSensitivity {
        didSet { UserDefaults.standard.set(sensitivity.rawValue, forKey: Self.sensitivityKey) }
    }
    @Published var lastMatchSummary: String = ""

    let engine = CAMPlusVoiceprintEngine()

    private static let autoMatchKey = "r1_voiceprint_auto_match"
    private static let sensitivityKey = "r1_voiceprint_sensitivity"
    private static let maxSamplesPerSpeaker = 8

    var isModelReady: Bool { engine.isAvailable }

    init() {
        if UserDefaults.standard.object(forKey: Self.autoMatchKey) == nil {
            self.isAutoMatchEnabled = true
        } else {
            self.isAutoMatchEnabled = UserDefaults.standard.bool(forKey: Self.autoMatchKey)
        }
        let savedSens = UserDefaults.standard.string(forKey: Self.sensitivityKey) ?? VoiceprintSensitivity.balanced.rawValue
        self.sensitivity = VoiceprintSensitivity(rawValue: savedSens) ?? .balanced
        loadProfiles()
    }

    private var storageURL: URL {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let dir = docs.appendingPathComponent("Voiceprints", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("speakers_v1.json")
    }

    private func loadProfiles() {
        guard let data = try? Data(contentsOf: storageURL),
              let decoded = try? JSONDecoder().decode([SpeakerVoiceprint].self, from: data) else {
            profiles = []
            return
        }
        profiles = decoded.sorted { $0.updatedAt > $1.updatedAt }
    }

    private func saveProfiles() {
        if let data = try? JSONEncoder().encode(profiles) {
            try? data.write(to: storageURL, options: .atomic)
        }
    }

    func renameProfile(id: String, to newName: String) {
        let trimmed = newName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let idx = profiles.firstIndex(where: { $0.id == id }) else { return }
        profiles[idx].name = trimmed
        profiles[idx].updatedAt = Date()
        saveProfiles()
    }

    func deleteProfile(id: String) {
        profiles.removeAll { $0.id == id }
        saveProfiles()
    }

    func clearAllProfiles() {
        profiles.removeAll()
        saveProfiles()
    }

    func replaceAllProfiles(_ newProfiles: [SpeakerVoiceprint]) {
        profiles = newProfiles.sorted { $0.updatedAt > $1.updatedAt }
        saveProfiles()
    }

    /// 从指定录音与该说话人的时间戳片段提取声纹，并注册/追加到对应姓名
    func enrollSpeaker(
        name rawName: String,
        audioURL: URL,
        segments: [AudioSegmentDecoder.TimeRange]
    ) async throws -> SpeakerVoiceprint {
        let name = rawName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else {
            throw NSError(domain: "R1Voiceprint", code: 400, userInfo: [NSLocalizedDescriptionKey: "说话人名称不能为空"])
        }

        let engineRef = engine
        let embedding = try await Task.detached(priority: .userInitiated) {
            try engineRef.extractEmbedding(audioURL: audioURL, segments: segments)
        }.value

        if let idx = profiles.firstIndex(where: { $0.name.caseInsensitiveCompare(name) == .orderedSame }) {
            // 若和已有某条样本几乎完全相同（>0.985，说明是同一段重复点保存），不重复叠加
            let isDuplicate = profiles[idx].embeddings.contains {
                CAMPlusVoiceprintEngine.cosineSimilarity($0, embedding) > 0.985
            }
            if !isDuplicate {
                profiles[idx].embeddings.append(embedding)
                if profiles[idx].embeddings.count > Self.maxSamplesPerSpeaker {
                    profiles[idx].embeddings.removeFirst(profiles[idx].embeddings.count - Self.maxSamplesPerSpeaker)
                }
            }
            profiles[idx].name = name
            profiles[idx].updatedAt = Date()
            let updated = profiles[idx]
            profiles.sort { $0.updatedAt > $1.updatedAt }
            saveProfiles()
            return updated
        } else {
            let item = SpeakerVoiceprint(
                id: UUID().uuidString,
                name: name,
                embeddings: [embedding],
                updatedAt: Date()
            )
            profiles.insert(item, at: 0)
            saveProfiles()
            return item
        }
    }

    /// 针对一组匿名/待识别说话人及其时间片段，执行一对一最高分匹配
    /// 返回映射：[原说话人标签 -> (匹配姓名, 相似度)]
    func identifySpeakers(
        audioURL: URL,
        speakerSegments: [String: [AudioSegmentDecoder.TimeRange]]
    ) async -> [String: (name: String, score: Float)] {
        let snapshotProfiles = profiles
        let threshold = sensitivity.threshold
        guard !snapshotProfiles.isEmpty, !speakerSegments.isEmpty, engine.isAvailable else {
            return [:]
        }

        let engineRef = engine
        return await Task.detached(priority: .userInitiated) {
            // 1. 提取本次录音每个说话人的 192 维声纹向量
            var speakerEmbeddings: [String: [Float]] = [:]
            for (label, segs) in speakerSegments {
                if let emb = try? engineRef.extractEmbedding(audioURL: audioURL, segments: segs) {
                    speakerEmbeddings[label] = emb
                }
            }
            guard !speakerEmbeddings.isEmpty else { return [:] }

            // 2. 构建候选对 (speakerLabel, profileID, profileName, score) 按分值降序做一对一贪心分配
            struct Candidate {
                let label: String
                let profileID: String
                let profileName: String
                let score: Float
            }

            var candidates: [Candidate] = []
            for (label, emb) in speakerEmbeddings {
                for p in snapshotProfiles {
                    let s = p.matchScore(against: emb)
                    if s >= threshold {
                        candidates.append(Candidate(label: label, profileID: p.id, profileName: p.name, score: s))
                    }
                }
            }
            candidates.sort { $0.score > $1.score }

            var assignedLabels = Set<String>()
            var assignedProfiles = Set<String>()
            var result: [String: (name: String, score: Float)] = [:]

            for c in candidates {
                if assignedLabels.contains(c.label) || assignedProfiles.contains(c.profileID) {
                    continue
                }
                assignedLabels.insert(c.label)
                assignedProfiles.insert(c.profileID)
                result[c.label] = (c.profileName, c.score)
            }
            return result
        }.value
    }

    /// 解析已保存文稿（如 `[00:12] 说话人 1：...`）中各说话人的近似时间区间（用于对历史录音重新匹配或一键注册声纹）
    static func extractSpeakerSegments(
        from transcriptText: String,
        audioDuration: Double
    ) -> [String: [AudioSegmentDecoder.TimeRange]] {
        struct ParsedLine {
            let start: Double
            let speaker: String
        }

        let lines = transcriptText.components(separatedBy: .newlines)
        var parsed: [ParsedLine] = []

        for raw in lines {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard trimmed.hasPrefix("["),
                  let closeIdx = trimmed.firstIndex(of: "]") else { continue }
            let tsStr = String(trimmed[trimmed.index(after: trimmed.startIndex)..<closeIdx])
            guard let sec = parseTimestampSeconds(tsStr) else { continue }
            let rest = String(trimmed[trimmed.index(after: closeIdx)...]).trimmingCharacters(in: .whitespaces)

            let speaker: String?
            if let colon = rest.range(of: "：") {
                speaker = String(rest[..<colon.lowerBound]).trimmingCharacters(in: .whitespaces)
            } else if let colon = rest.range(of: ":") {
                speaker = String(rest[..<colon.lowerBound]).trimmingCharacters(in: .whitespaces)
            } else {
                speaker = nil
            }
            if let spk = speaker, !spk.isEmpty, spk.count <= 24 {
                parsed.append(ParsedLine(start: sec, speaker: spk))
            }
        }

        var map: [String: [AudioSegmentDecoder.TimeRange]] = [:]
        for i in 0..<parsed.count {
            let cur = parsed[i]
            let nextStart: Double
            if i + 1 < parsed.count {
                nextStart = max(cur.start + 0.5, min(parsed[i + 1].start, cur.start + 12.0))
            } else {
                let fallbackEnd = audioDuration > cur.start ? audioDuration : (cur.start + 5.0)
                nextStart = min(fallbackEnd, cur.start + 12.0)
            }
            let seg = AudioSegmentDecoder.TimeRange(startSeconds: cur.start, endSeconds: nextStart)
            if seg.duration >= 0.6 {
                map[cur.speaker, default: []].append(seg)
            }
        }
        return map
    }

    /// 批量替换文稿中的说话人标签（支持精确匹配 `[MM:SS] 旧名：` 前缀，不误伤正文内容）
    static func replaceSpeakerLabels(in transcriptText: String, mapping: [String: String]) -> String {
        guard !mapping.isEmpty else { return transcriptText }
        let lines = transcriptText.components(separatedBy: .newlines)
        let updated = lines.map { line -> String in
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            guard trimmed.hasPrefix("["),
                  let closeIdx = trimmed.firstIndex(of: "]") else { return line }
            let prefix = String(trimmed[...closeIdx])
            let rest = String(trimmed[trimmed.index(after: closeIdx)...]).trimmingCharacters(in: .whitespaces)
            if let colon = rest.range(of: "：") {
                let spk = String(rest[..<colon.lowerBound]).trimmingCharacters(in: .whitespaces)
                if let newName = mapping[spk] {
                    let body = String(rest[colon.upperBound...])
                    return "\(prefix) \(newName)：\(body)"
                }
            } else if let colon = rest.range(of: ":") {
                let spk = String(rest[..<colon.lowerBound]).trimmingCharacters(in: .whitespaces)
                if let newName = mapping[spk] {
                    let body = String(rest[colon.upperBound...])
                    return "\(prefix) \(newName)：\(body)"
                }
            }
            return line
        }
        return updated.joined(separator: "\n")
    }

    static func parseTimestampSeconds(_ ts: String) -> Double? {
        let parts = ts.split(separator: ":").compactMap { Double($0) }
        if parts.count == 2 {
            return parts[0] * 60 + parts[1]
        } else if parts.count == 3 {
            return parts[0] * 3600 + parts[1] * 60 + parts[2]
        }
        return nil
    }
}
