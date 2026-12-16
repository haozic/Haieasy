package com.haieasy.r1note.service

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.haieasy.r1note.protocol.R1Protocol
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 端侧 Silero VAD v5 (ONNX Runtime, 16kHz) 无效静音检测与 MP3 帧级无损裁剪器：
 * - 整段空白/纯底噪录音拦截不上传，省 100% 费用；
 * - 长静音（> 3s）按 MP3 帧无损裁剪，同时记录「裁剪后时间 -> 原录音真实时间」映射表，
 *   确保 paraformer-v2 返回的句级时间戳与点击跳播 100% 精准对齐原录音。
 */
class SileroVadProcessor(private val context: Context) {

    data class KeepSegment(
        val origStart: Double,
        val origEnd: Double,
        val trimmedStart: Double,
        val trimmedEnd: Double,
    )

    data class VadTrimResult(
        val originalDuration: Double,
        val speechDuration: Double,
        val trimmedDuration: Double,
        val isEmptySpeech: Boolean,
        val didTrim: Boolean,
        val trimmedMp3Data: ByteArray?,
        val segments: List<KeepSegment>,
    ) {
        val savedSeconds: Double get() = max(0.0, originalDuration - trimmedDuration)
        val savedPercent: Int
            get() = if (originalDuration > 0.5) {
                ((savedSeconds / originalDuration) * 100.0).roundToInt().coerceIn(0, 100)
            } else 0

        fun mapToOriginalSeconds(trimmedSec: Double): Double {
            if (!didTrim || segments.isEmpty()) return trimmedSec
            val clamped = max(0.0, trimmedSec)
            for (seg in segments) {
                if (clamped >= seg.trimmedStart && clamped <= seg.trimmedEnd + 0.05) {
                    val off = (clamped - seg.trimmedStart).coerceIn(0.0, seg.origEnd - seg.origStart)
                    return seg.origStart + off
                }
            }
            return segments.lastOrNull()?.origEnd?.coerceAtMost(originalDuration) ?: trimmedSec
        }
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private val lock = Any()

    val isAvailable: Boolean
        get() = runCatching {
            context.assets.open("silero_vad.onnx").use { true }
        }.getOrDefault(false)

    private fun ensureSession(): Pair<OrtEnvironment, OrtSession> {
        synchronized(lock) {
            val existingEnv = ortEnv
            val existingSess = ortSession
            if (existingEnv != null && existingSess != null) {
                return existingEnv to existingSess
            }
            val env = OrtEnvironment.getEnvironment()
            val modelBytes = context.assets.open("silero_vad.onnx").use { it.readBytes() }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
            }
            val sess = env.createSession(modelBytes, opts)
            ortEnv = env
            ortSession = sess
            return env to sess
        }
    }

    fun analyzeAndTrimMp3(
        audioFile: File,
        speechThreshold: Float = 0.35f,
        minSilenceToSkip: Double = 3.0,
        padSeconds: Double = 0.50,
        isCancelled: () -> Boolean = { false },
    ): VadTrimResult {
        val (env, session) = ensureSession()
        val (probs, totalDuration) = scanSpeechProbabilities(audioFile, env, session, isCancelled)
        if (probs.isEmpty() || totalDuration <= 0.2) {
            return VadTrimResult(totalDuration, 0.0, 0.0, isEmptySpeech = true, didTrim = false, null, emptyList())
        }

        val intervals = extractSpeechIntervals(
            probs = probs,
            totalDuration = totalDuration,
            threshold = speechThreshold,
            minSpeechSeconds = 0.22,
            minSilenceToSkip = minSilenceToSkip,
            padSeconds = padSeconds,
        )

        val totalSpeech = intervals.sumOf { max(0.0, it.second - it.first) }
        if (intervals.isEmpty() || totalSpeech < 0.75) {
            return VadTrimResult(totalDuration, totalSpeech, 0.0, isEmptySpeech = true, didTrim = false, null, emptyList())
        }

        val potentialSavedRatio = (totalDuration - totalSpeech) / max(totalDuration, 0.1)
        if (potentialSavedRatio < 0.08) {
            return VadTrimResult(
                originalDuration = totalDuration,
                speechDuration = totalSpeech,
                trimmedDuration = totalDuration,
                isEmptySpeech = false,
                didTrim = false,
                trimmedMp3Data = null,
                segments = listOf(KeepSegment(0.0, totalDuration, 0.0, totalDuration)),
            )
        }

        val rawBytes = audioFile.readBytes()
        if (!R1Protocol.isLikelyMP3(rawBytes) && !audioFile.extension.equals("mp3", ignoreCase = true)) {
            return VadTrimResult(totalDuration, totalSpeech, totalDuration, false, false, null, emptyList())
        }

        val frames = Mp3AudioChunker.indexFrames(rawBytes)
        if (frames.isEmpty()) {
            return VadTrimResult(totalDuration, totalSpeech, totalDuration, false, false, null, emptyList())
        }

        val outStream = ByteArrayOutputStream(max(4096, (rawBytes.size * (totalSpeech / max(totalDuration, 1.0)) * 1.1).toInt()))
        val mapped = mutableListOf<KeepSegment>()
        var trimmedCursor = 0.0
        var fIdx = 0

        for ((segStart, segEnd) in intervals) {
            while (fIdx < frames.size && frames[fIdx].endTime <= segStart) {
                fIdx++
            }
            val first = fIdx
            var actualOrigStart: Double? = null
            var actualOrigEnd = segStart
            var actualTrimmed = 0.0

            while (fIdx < frames.size && frames[fIdx].startTime < segEnd) {
                val f = frames[fIdx]
                if (actualOrigStart == null) actualOrigStart = f.startTime
                actualOrigEnd = f.endTime
                actualTrimmed += f.duration
                outStream.write(rawBytes, f.offset, f.size)
                fIdx++
            }

            if (fIdx > first && actualOrigStart != null && actualTrimmed > 0.0) {
                mapped.add(KeepSegment(actualOrigStart, actualOrigEnd, trimmedCursor, trimmedCursor + actualTrimmed))
                trimmedCursor += actualTrimmed
            }
        }

        val trimmedBytes = outStream.toByteArray()
        if (trimmedBytes.isEmpty() || mapped.isEmpty()) {
            return VadTrimResult(totalDuration, totalSpeech, totalDuration, false, false, null, emptyList())
        }

        return VadTrimResult(
            originalDuration = totalDuration,
            speechDuration = totalSpeech,
            trimmedDuration = trimmedCursor,
            isEmptySpeech = false,
            didTrim = true,
            trimmedMp3Data = trimmedBytes,
            segments = mapped,
        )
    }

    private fun scanSpeechProbabilities(
        audioFile: File,
        env: OrtEnvironment,
        session: OrtSession,
        isCancelled: () -> Boolean,
    ): Pair<FloatArray, Double> {
        val extractor = MediaExtractor()
        extractor.setDataSource(audioFile.absolutePath)
        var audioTrack = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrack = i
                format = f
                break
            }
        }
        if (audioTrack < 0 || format == null) {
            extractor.release()
            return FloatArray(0) to 0.0
        }
        extractor.selectTrack(audioTrack)

        val mime = format.getString(MediaFormat.KEY_MIME)!!
        var srcRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 16000
        var srcChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val probs = ArrayList<Float>(max(64, (durationUs / 32_000L).toInt() + 16))
        val srTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16000L)), longArrayOf())
        var stateArr = FloatArray(2 * 1 * 128)
        val ctx = FloatArray(64)
        val frameInput = FloatArray(64 + 512)
        val pending = FloatArray(4096)
        var pendingSize = 0
        var totalSamples16k = 0L

        fun runOneFrame(samples512: FloatArray, startOff: Int) {
            System.arraycopy(ctx, 0, frameInput, 0, 64)
            System.arraycopy(samples512, startOff, frameInput, 64, 512)
            System.arraycopy(samples512, startOff + 512 - 64, ctx, 0, 64)

            val inTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(frameInput), longArrayOf(1, 576))
            val stTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(stateArr), longArrayOf(2, 1, 128))
            try {
                session.run(mapOf("input" to inTensor, "state" to stTensor, "sr" to srTensor)).use { res ->
                    val outProb = res.get(0).value as Array<FloatArray>
                    probs.add(outProb[0][0])
                    val nextSt = res.get(1).value as Array<Array<FloatArray>>
                    var idx = 0
                    for (d0 in 0 until 2) {
                        val row = nextSt[d0][0]
                        System.arraycopy(row, 0, stateArr, idx, 128)
                        idx += 128
                    }
                }
            } finally {
                inTensor.close()
                stTensor.close()
            }
        }

        fun pushMono16k(chunk: FloatArray, len: Int) {
            var pos = 0
            while (pos < len) {
                val space = pending.size - pendingSize
                val take = min(space, len - pos)
                System.arraycopy(chunk, pos, pending, pendingSize, take)
                pendingSize += take
                pos += take
                totalSamples16k += take

                var consumed = 0
                while (pendingSize - consumed >= 512) {
                    if (isCancelled()) return
                    runOneFrame(pending, consumed)
                    consumed += 512
                }
                if (consumed > 0) {
                    val left = pendingSize - consumed
                    if (left > 0) System.arraycopy(pending, consumed, pending, 0, left)
                    pendingSize = left
                }
            }
        }

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var resamplePos = 0.0

        try {
            while (!outputDone && !isCancelled()) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val totalShorts = shortBuf.remaining()
                            val framesCount = totalShorts / max(1, srcChannels)
                            val mono = FloatArray(framesCount)
                            if (srcChannels == 1) {
                                for (i in 0 until framesCount) {
                                    mono[i] = shortBuf.get(i) / 32768.0f
                                }
                            } else {
                                for (i in 0 until framesCount) {
                                    var sum = 0f
                                    for (c in 0 until srcChannels) {
                                        sum += shortBuf.get(i * srcChannels + c) / 32768.0f
                                    }
                                    mono[i] = sum / srcChannels
                                }
                            }

                            if (srcRate == 16000) {
                                pushMono16k(mono, mono.size)
                            } else if (mono.isNotEmpty()) {
                                val step = srcRate.toDouble() / 16000.0
                                val estOut = ((mono.size - resamplePos) / step).toInt() + 2
                                if (estOut > 0) {
                                    val resampled = FloatArray(estOut)
                                    var outCount = 0
                                    while (resamplePos < mono.size && outCount < resampled.size) {
                                        val idx0 = resamplePos.toInt()
                                        val idx1 = min(idx0 + 1, mono.size - 1)
                                        val frac = (resamplePos - idx0).toFloat()
                                        resampled[outCount++] = mono[idx0] * (1f - frac) + mono[idx1] * frac
                                        resamplePos += step
                                    }
                                    resamplePos -= mono.size
                                    if (outCount > 0) pushMono16k(resampled, outCount)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            srTensor.close()
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { extractor.release() }
        }

        val computedDur = totalSamples16k / 16000.0
        val finalDur = if (computedDur > 0.2) computedDur else (durationUs / 1_000_000.0)
        return probs.toFloatArray() to finalDur
    }

    private fun extractSpeechIntervals(
        probs: FloatArray,
        totalDuration: Double,
        threshold: Float,
        minSpeechSeconds: Double,
        minSilenceToSkip: Double,
        padSeconds: Double,
    ): List<Pair<Double, Double>> {
        val frameDur = 512.0 / 16000.0
        val negThreshold = max(0.15f, threshold - 0.15f)
        val minSilenceFrames = max(1, (0.35 / frameDur).roundToInt())
        val minSpeechFrames = max(1, (minSpeechSeconds / frameDur).roundToInt())

        val rawSegs = mutableListOf<Pair<Double, Double>>()
        var triggered = false
        var startFrame = 0
        var tempEndFrame = 0

        for (i in probs.indices) {
            val p = probs[i]
            if (p >= threshold && tempEndFrame != 0) tempEndFrame = 0
            if (p >= threshold && !triggered) {
                triggered = true
                startFrame = i
            } else if (p < negThreshold && triggered) {
                if (tempEndFrame == 0) tempEndFrame = i
                if (i - tempEndFrame >= minSilenceFrames) {
                    if (tempEndFrame - startFrame >= minSpeechFrames) {
                        rawSegs.add((startFrame * frameDur) to (tempEndFrame * frameDur))
                    }
                    triggered = false
                    tempEndFrame = 0
                }
            }
        }
        if (triggered) {
            val endFrame = if (tempEndFrame != 0) tempEndFrame else probs.size
            if (endFrame - startFrame >= minSpeechFrames) {
                rawSegs.add((startFrame * frameDur) to min(totalDuration, endFrame * frameDur))
            }
        }
        if (rawSegs.isEmpty()) return emptyList()

        val merged = mutableListOf<Pair<Double, Double>>()
        for ((s, e) in rawSegs) {
            val ps = max(0.0, s - padSeconds)
            val pe = min(totalDuration, e + padSeconds)
            val last = merged.lastOrNull()
            if (last != null && ps - last.second < minSilenceToSkip) {
                merged[merged.lastIndex] = last.first to max(last.second, pe)
            } else {
                merged.add(ps to pe)
            }
        }
        return merged
    }
}
