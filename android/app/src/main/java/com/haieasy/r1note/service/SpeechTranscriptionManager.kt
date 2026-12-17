package com.haieasy.r1note.service

import android.content.Context
import com.haieasy.r1note.protocol.R1Formatters
import com.haieasy.r1note.protocol.R1Protocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale
import java.util.UUID

enum class TranscriptLanguage(val code: String, val label: String, val isoCode: String?, val openAICode: String?) {
    AUTO("auto", "自动检测", null, null),
    ZH_CN("zh-CN", "简体中文", "zh", "zh"),
    EN_US("en-US", "English", "en", "en"),
    ZH_HK("zh-HK", "粤语", "yue", "zh"),
    JA_JP("ja-JP", "日本語", "ja", "ja");

    companion object {
        fun fromCode(code: String?): TranscriptLanguage = entries.firstOrNull { it.code == code } ?: ZH_CN
    }
}

enum class CloudProviderType(
    val id: String,
    val label: String,
    val defaultEndpoint: String,
    val defaultModel: String,
    val maxChunkSeconds: Double,
    val maxChunkBytes: Int,
) {
    DASHSCOPE_QWEN_ASR(
        "dashscope_qwen_asr",
        "阿里云百炼 (Qwen3-ASR 极速)",
        "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation",
        "qwen3-asr-flash",
        150.0,
        6 * 1024 * 1024,
    ),
    DASHSCOPE_PARAFORMER(
        "dashscope_paraformer",
        "阿里云百炼会议 (说话人+时间戳)",
        "https://dashscope.aliyuncs.com/api/v1/services/audio/asr/transcription",
        "paraformer-v2",
        7200.0,
        500 * 1024 * 1024,
    ),
    OPENAI_MULTIPART(
        "openai_multipart",
        "OpenAI 兼容 (Whisper)",
        "https://api.openai.com/v1/audio/transcriptions",
        "whisper-1",
        600.0,
        10 * 1024 * 1024,
    );

    companion object {
        fun fromId(id: String?): CloudProviderType = entries.firstOrNull { it.id == id } ?: OPENAI_MULTIPART
    }
}

data class CloudProfile(
    val id: String,
    val name: String,
    val providerType: CloudProviderType,
    val endpoint: String,
    val apiKey: String,
    val model: String,
    val prompt: String = "",
    val extraParamsJson: String = "",
    val extraHeadersJson: String = "",
) {
    val isConfigured: Boolean
        get() = endpoint.trim().isNotEmpty() && (providerType == CloudProviderType.OPENAI_MULTIPART || apiKey.trim().isNotEmpty())

    val displayName: String get() = name.trim().ifEmpty { "未命名端点" }

    val hasAdvancedOptions: Boolean
        get() = prompt.trim().isNotEmpty() || extraParamsJson.trim().isNotEmpty() || extraHeadersJson.trim().isNotEmpty()

    val effectiveProviderType: CloudProviderType
        get() {
            val ep = endpoint.lowercase(Locale.US)
            val m = model.lowercase(Locale.US)
            return when {
                ep.contains("/audio/asr/transcription") || m.contains("paraformer") || m.contains("fun-asr") ->
                    CloudProviderType.DASHSCOPE_PARAFORMER
                ep.contains("multimodal-generation") || (ep.contains("dashscope") && !ep.contains("audio/transcriptions")) ->
                    CloudProviderType.DASHSCOPE_QWEN_ASR
                else -> providerType
            }
        }

    fun parsedExtraParams(): JSONObject? {
        val trimmed = extraParamsJson.trim()
        if (trimmed.isEmpty()) return null
        return try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            throw RuntimeException("自定义扩展参数 JSON 格式无效，请检查设置")
        }
    }

    fun parsedExtraHeaders(): Map<String, String> {
        val trimmed = extraHeadersJson.trim()
        if (trimmed.isEmpty()) return emptyMap()
        val obj = try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            throw RuntimeException("自定义请求头 JSON 格式无效，请检查设置")
        }
        val map = linkedMapOf<String, String>()
        val iter = obj.keys()
        while (iter.hasNext()) {
            val rawKey = iter.next()
            val cleanKey = rawKey.trim()
            if (cleanKey.isEmpty()) continue
            val v = obj.opt(rawKey)
            if (v == null || v == JSONObject.NULL || v is JSONObject || v is JSONArray) continue
            map[cleanKey] = v.toString()
        }
        return map
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("providerType", providerType.id)
        .put("endpoint", endpoint)
        .put("apiKey", apiKey)
        .put("model", model)
        .put("prompt", prompt)
        .put("extraParamsJSON", extraParamsJson)
        .put("extraHeadersJSON", extraHeadersJson)

    companion object {
        fun validateExtraParamsJson(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return try {
                JSONObject(trimmed)
                null
            } catch (_: Exception) {
                "格式无效：请填写合法 JSON 对象，例如 {\"temperature\": 0}"
            }
        }

        fun validateExtraHeadersJson(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val obj = try {
                JSONObject(trimmed)
            } catch (_: Exception) {
                return "格式无效：请填写合法 JSON 对象，例如 {\"X-API-Key\": \"xxx\"}"
            }
            val iter = obj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                if (k.trim().isEmpty()) return "请求头名称不能为空"
                val v = obj.opt(k)
                if (v == null || v == JSONObject.NULL || v is JSONObject || v is JSONArray) {
                    return "请求头「$k」的值必须为字符串或数字"
                }
            }
            return null
        }

        fun fromJson(obj: JSONObject): CloudProfile = CloudProfile(
            id = obj.optString("id", UUID.randomUUID().toString()),
            name = obj.optString("name", "远程配置"),
            providerType = CloudProviderType.fromId(obj.optString("providerType")),
            endpoint = obj.optString("endpoint", ""),
            apiKey = obj.optString("apiKey", ""),
            model = obj.optString("model", ""),
            prompt = obj.optString("prompt", ""),
            extraParamsJson = obj.optString("extraParamsJSON", ""),
            extraHeadersJson = obj.optString("extraHeadersJSON", ""),
        )

        fun defaultProfiles(): List<CloudProfile> = listOf(
            CloudProfile(
                id = "remote-a",
                name = "远程 A (千问 ASR)",
                providerType = CloudProviderType.DASHSCOPE_QWEN_ASR,
                endpoint = CloudProviderType.DASHSCOPE_QWEN_ASR.defaultEndpoint,
                apiKey = "",
                model = CloudProviderType.DASHSCOPE_QWEN_ASR.defaultModel,
            ),
            CloudProfile(
                id = "remote-b",
                name = "远程 B (百炼会议)",
                providerType = CloudProviderType.DASHSCOPE_PARAFORMER,
                endpoint = CloudProviderType.DASHSCOPE_PARAFORMER.defaultEndpoint,
                apiKey = "",
                model = CloudProviderType.DASHSCOPE_PARAFORMER.defaultModel,
            ),
            CloudProfile(
                id = "remote-c",
                name = "远程 C (Whisper)",
                providerType = CloudProviderType.OPENAI_MULTIPART,
                endpoint = "",
                apiKey = "",
                model = "whisper-1",
            ),
        )
    }
}

/** 纯 Kotlin 无损 MP3 帧边界自动分片器（精准支持 R1 MPEG2 16kHz 64kbps 与标准 MP3） */
object Mp3AudioChunker {
    data class IndexedFrame(
        val offset: Int,
        val size: Int,
        val startTime: Double,
        val duration: Double,
    ) {
        val endTime: Double get() = startTime + duration
    }

    private val mpeg1L3Bitrates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val mpeg2L3Bitrates = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val mpeg1SampleRates = intArrayOf(44100, 48000, 32000, 0)
    private val mpeg2SampleRates = intArrayOf(22050, 24000, 16000, 0)
    private val mpeg25SampleRates = intArrayOf(11025, 12000, 8000, 0)

    fun indexFrames(data: ByteArray): List<IndexedFrame> {
        val total = data.size
        if (total <= 4) return emptyList()
        var offset = 0
        if (total >= 10 && data[0] == 'I'.code.toByte() && data[1] == 'D'.code.toByte() && data[2] == '3'.code.toByte()) {
            val tagSize = ((data[6].toInt() and 0x7F) shl 21) or
                ((data[7].toInt() and 0x7F) shl 14) or
                ((data[8].toInt() and 0x7F) shl 7) or
                (data[9].toInt() and 0x7F)
            if (10 + tagSize < total) offset = 10 + tagSize
        }
        val frames = ArrayList<IndexedFrame>(maxOf(64, total / 288))
        var cursor = 0.0
        while (offset + 4 <= total) {
            val f = parseFrame(data, offset)
            if (f != null && offset + f.first <= total) {
                frames.add(IndexedFrame(offset, f.first, cursor, f.second))
                offset += f.first
                cursor += f.second
            } else {
                offset++
            }
        }
        return frames
    }

    fun splitMp3(data: ByteArray, maxDurationSeconds: Double, maxBytes: Int): List<ByteArray> {
        val total = data.size
        if (total <= 4) return listOf(data)

        var offset = 0
        if (total >= 10 && data[0] == 'I'.code.toByte() && data[1] == 'D'.code.toByte() && data[2] == '3'.code.toByte()) {
            val tagSize = ((data[6].toInt() and 0x7F) shl 21) or
                ((data[7].toInt() and 0x7F) shl 14) or
                ((data[8].toInt() and 0x7F) shl 7) or
                (data[9].toInt() and 0x7F)
            if (10 + tagSize < total) offset = 10 + tagSize
        }

        val chunks = mutableListOf<ByteArray>()
        var chunkStart = offset
        var chunkDur = 0.0
        var parsedAny = false

        while (offset + 4 <= total) {
            val frame = parseFrame(data, offset)
            if (frame != null && offset + frame.first <= total) {
                parsedAny = true
                val curBytes = offset - chunkStart
                if (curBytes > 0 && (chunkDur + frame.second > maxDurationSeconds || curBytes + frame.first > maxBytes)) {
                    chunks.add(data.copyOfRange(chunkStart, offset))
                    chunkStart = offset
                    chunkDur = 0.0
                }
                offset += frame.first
                chunkDur += frame.second
            } else {
                offset++
            }
        }
        if (!parsedAny) return listOf(data)
        if (chunkStart < total) {
            chunks.add(data.copyOfRange(chunkStart, total))
        }
        return chunks.ifEmpty { listOf(data) }
    }

    private fun parseFrame(data: ByteArray, off: Int): Pair<Int, Double>? {
        val b0 = data[off].toInt() and 0xFF
        val b1 = data[off + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return null
        val versionBits = (b1 ushr 3) and 0x03
        val layerBits = (b1 ushr 1) and 0x03
        if (layerBits != 1 || versionBits == 1) return null

        val b2 = data[off + 2].toInt() and 0xFF
        val bitrateIdx = (b2 ushr 4) and 0x0F
        val srIdx = (b2 ushr 2) and 0x03
        val padding = (b2 ushr 1) and 0x01

        val isMpeg1 = versionBits == 3
        val kbps = if (isMpeg1) mpeg1L3Bitrates[bitrateIdx] else mpeg2L3Bitrates[bitrateIdx]
        val sr = when (versionBits) {
            3 -> mpeg1SampleRates[srIdx]
            2 -> mpeg2SampleRates[srIdx]
            else -> mpeg25SampleRates[srIdx]
        }
        if (kbps <= 0 || sr <= 0) return null

        val coeff = if (isMpeg1) 144 else 72
        val samplesPerFrame = if (isMpeg1) 1152.0 else 576.0
        val frameSize = (coeff * kbps * 1000) / sr + padding
        if (frameSize < 24) return null
        return frameSize to (samplesPerFrame / sr)
    }
}

data class SpeechUiState(
    val profiles: List<CloudProfile> = CloudProfile.defaultProfiles(),
    val selectedProfileId: String = "remote-b",
    val selectedLanguage: TranscriptLanguage = TranscriptLanguage.ZH_CN,
    val vadTrimEnabled: Boolean = true,
    val vadMinSilenceSeconds: Double = 3.0,
    val activeFilePath: String? = null,
    val isTranscribing: Boolean = false,
    val statusText: String = "",
    val liveText: String = "",
    val errorMessage: String? = null,
    val lastVadNotice: String? = null,
    val vadBlockedEmptyPath: String? = null,
    val lastEngineLabel: String = "",
    val transcriptVersion: Int = 0,
    val frequentSpeakerNames: List<String> = emptyList(),
) {
    val selectedProfile: CloudProfile
        get() = profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.first()
}

class SpeechTranscriptionManager(context: Context) {
    private val prefs = context.getSharedPreferences("r1note_speech", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val vadProcessor = SileroVadProcessor(context)
    val isVadModelReady: Boolean get() = vadProcessor.isAvailable

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<SpeechUiState> = _state.asStateFlow()

    private var currentJob: Job? = null

    private fun loadInitialState(): SpeechUiState {
        val profilesJson = prefs.getString("profiles_v1", null)
        val profiles = if (!profilesJson.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(profilesJson)
                (0 until arr.length()).map { CloudProfile.fromJson(arr.getJSONObject(it)) }
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: CloudProfile.defaultProfiles()
        } else {
            CloudProfile.defaultProfiles()
        }
        val selectedId = prefs.getString("selected_profile_id", null)
            ?.takeIf { id -> profiles.any { it.id == id } }
            ?: profiles.first().id
        val lang = TranscriptLanguage.fromCode(prefs.getString("language", TranscriptLanguage.ZH_CN.code))
        val vadEnabled = prefs.getBoolean("vad_trim_enabled", true)
        val vadMinSil = prefs.getFloat("vad_min_silence", 3.0f).toDouble().coerceAtLeast(1.5)
        val namesRaw = prefs.getString("frequent_speakers", "") ?: ""
        val names = namesRaw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        return SpeechUiState(
            profiles = profiles,
            selectedProfileId = selectedId,
            selectedLanguage = lang,
            vadTrimEnabled = vadEnabled,
            vadMinSilenceSeconds = vadMinSil,
            frequentSpeakerNames = names,
        )
    }

    fun setVadTrimEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("vad_trim_enabled", enabled).apply()
        _state.update { it.copy(vadTrimEnabled = enabled) }
    }

    fun setVadMinSilenceSeconds(seconds: Double) {
        prefs.edit().putFloat("vad_min_silence", seconds.toFloat()).apply()
        _state.update { it.copy(vadMinSilenceSeconds = seconds) }
    }

    private fun persistProfiles(list: List<CloudProfile>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("profiles_v1", arr.toString()).apply()
    }

    fun selectProfile(id: String) {
        prefs.edit().putString("selected_profile_id", id).apply()
        _state.update { it.copy(selectedProfileId = id) }
    }

    fun selectLanguage(lang: TranscriptLanguage) {
        prefs.edit().putString("language", lang.code).apply()
        _state.update { it.copy(selectedLanguage = lang) }
    }

    fun saveProfile(profile: CloudProfile) {
        _state.update { s ->
            val list = s.profiles.toMutableList()
            val idx = list.indexOfFirst { it.id == profile.id }
            if (idx >= 0) list[idx] = profile else list.add(profile)
            persistProfiles(list)
            s.copy(profiles = list)
        }
    }

    fun addNewProfile(): CloudProfile {
        val idx = _state.value.profiles.size + 1
        val item = CloudProfile(
            id = UUID.randomUUID().toString(),
            name = "远程 $idx",
            providerType = CloudProviderType.OPENAI_MULTIPART,
            endpoint = "",
            apiKey = "",
            model = "whisper-1",
        )
        saveProfile(item)
        return item
    }

    fun deleteProfile(id: String) {
        _state.update { s ->
            if (s.profiles.size <= 1) return@update s
            val list = s.profiles.filterNot { it.id == id }
            persistProfiles(list)
            val nextSel = if (s.selectedProfileId == id) list.first().id else s.selectedProfileId
            prefs.edit().putString("selected_profile_id", nextSel).apply()
            s.copy(profiles = list, selectedProfileId = nextSel)
        }
    }

    fun rememberSpeakerName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        _state.update { s ->
            val next = (listOf(clean) + s.frequentSpeakerNames.filterNot { it.equals(clean, ignoreCase = true) }).take(20)
            prefs.edit().putString("frequent_speakers", next.joinToString("\n")).apply()
            s.copy(frequentSpeakerNames = next)
        }
    }

    fun restoreFromBackup(
        profiles: List<CloudProfile>?,
        selectedEngineId: String?,
        language: TranscriptLanguage?,
        vadEnabled: Boolean?,
        vadMinSilence: Double?,
        frequentNames: List<String>?,
    ) {
        _state.update { s ->
            val nextProfiles = if (!profiles.isNullOrEmpty()) {
                persistProfiles(profiles)
                profiles
            } else s.profiles

            val nextSel = when {
                selectedEngineId != null && nextProfiles.any { it.id == selectedEngineId } -> selectedEngineId
                nextProfiles.any { it.id == s.selectedProfileId } -> s.selectedProfileId
                else -> nextProfiles.first().id
            }
            prefs.edit().putString("selected_profile_id", nextSel).apply()

            val nextLang = language ?: s.selectedLanguage
            prefs.edit().putString("language", nextLang.code).apply()

            val nextVadOn = vadEnabled ?: s.vadTrimEnabled
            prefs.edit().putBoolean("vad_trim_enabled", nextVadOn).apply()

            val nextVadSil = vadMinSilence?.takeIf { it >= 1.5 } ?: s.vadMinSilenceSeconds
            prefs.edit().putFloat("vad_min_silence", nextVadSil.toFloat()).apply()

            val nextNames = if (frequentNames != null) {
                val cleaned = frequentNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(20)
                prefs.edit().putString("frequent_speakers", cleaned.joinToString("\n")).apply()
                cleaned
            } else s.frequentSpeakerNames

            s.copy(
                profiles = nextProfiles,
                selectedProfileId = nextSel,
                selectedLanguage = nextLang,
                vadTrimEnabled = nextVadOn,
                vadMinSilenceSeconds = nextVadSil,
                frequentSpeakerNames = nextNames,
            )
        }
    }

    fun hasTranscript(audioFile: File): Boolean = transcriptFile(audioFile).exists()

    fun loadTranscript(audioFile: File): String? {
        val f = transcriptFile(audioFile)
        if (!f.exists()) return null
        return runCatching { f.readText(Charsets.UTF_8).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    fun saveTranscript(text: String, audioFile: File) {
        runCatching { transcriptFile(audioFile).writeText(text, Charsets.UTF_8) }
        _state.update { it.copy(transcriptVersion = it.transcriptVersion + 1) }
    }

    fun cancel() {
        currentJob?.cancel()
        currentJob = null
        _state.update { it.copy(isTranscribing = false, statusText = "") }
    }

    fun transcribe(audioFile: File, bypassVad: Boolean = false) {
        cancel()
        val cur = _state.value
        val profile = cur.selectedProfile
        val language = cur.selectedLanguage
        val shouldRunVad = !bypassVad && cur.vadTrimEnabled && vadProcessor.isAvailable
        val minSilence = cur.vadMinSilenceSeconds

        if (!profile.isConfigured) {
            _state.update {
                it.copy(
                    activeFilePath = audioFile.absolutePath,
                    errorMessage = "「${profile.displayName}」尚未配置端点或 API Key，请先点击配置。",
                )
            }
            return
        }

        _state.update {
            it.copy(
                activeFilePath = audioFile.absolutePath,
                isTranscribing = true,
                errorMessage = null,
                lastVadNotice = null,
                vadBlockedEmptyPath = null,
                liveText = "",
                statusText = if (shouldRunVad) "正在本地 Silero VAD 检测有效人声..." else "正在连接「${profile.displayName}」...",
                lastEngineLabel = profile.displayName,
            )
        }

        currentJob = scope.launch {
            try {
                var vadRes: SileroVadProcessor.VadTrimResult? = null
                if (shouldRunVad) {
                    val res = vadProcessor.analyzeAndTrimMp3(
                        audioFile = audioFile,
                        speechThreshold = 0.22f,
                        minSilenceToSkip = minSilence,
                        padSeconds = 0.80,
                        isCancelled = { !isActive },
                    )
                    if (!isActive) throw CancellationException()
                    if (res.isEmptySpeech) {
                        _state.update {
                            it.copy(
                                vadBlockedEmptyPath = audioFile.absolutePath,
                                errorMessage = "Silero VAD 未检测到有效人声（不足 0.8 秒），已自动拦截上传以节省费用。",
                            )
                        }
                        return@launch
                    }
                    val notice = if (res.didTrim) {
                        "Silero VAD 已裁剪 ${R1Formatters.formatDuration(res.savedSeconds)} 无效静音（省 ${res.savedPercent}% 费用）"
                    } else {
                        "Silero VAD 检测全段均为有效语音，直接上传"
                    }
                    _state.update { it.copy(lastVadNotice = notice) }
                    vadRes = res
                }

                val result = when (profile.effectiveProviderType) {
                    CloudProviderType.DASHSCOPE_PARAFORMER -> transcribeWithParaformer(audioFile, profile, language, vadRes)
                    CloudProviderType.DASHSCOPE_QWEN_ASR -> transcribeChunked(audioFile, profile, language, isQwen = true, vadRes = vadRes)
                    CloudProviderType.OPENAI_MULTIPART -> transcribeChunked(audioFile, profile, language, isQwen = false, vadRes = vadRes)
                }.trim()

                if (result.isEmpty()) {
                    _state.update { it.copy(errorMessage = "未识别到清晰人声，请重试或切换模型。") }
                } else {
                    saveTranscript(result, audioFile)
                    _state.update { it.copy(liveText = result) }
                }
            } catch (_: CancellationException) {
                // 用户取消
            } catch (e: Exception) {
                _state.update { it.copy(errorMessage = "转写失败：${e.message ?: e.javaClass.simpleName}") }
            } finally {
                _state.update { it.copy(isTranscribing = false, statusText = "") }
            }
        }
    }

    private suspend fun transcribeChunked(
        audioFile: File,
        profile: CloudProfile,
        language: TranscriptLanguage,
        isQwen: Boolean,
        vadRes: SileroVadProcessor.VadTrimResult? = null,
    ): String {
        val raw = vadRes?.trimmedMp3Data ?: audioFile.readBytes()
        val ext = audioFile.extension.lowercase(Locale.US).ifEmpty { "mp3" }
        val provider = profile.effectiveProviderType
        val chunks = if (ext == "mp3" || R1Protocol.isLikelyMP3(raw)) {
            Mp3AudioChunker.splitMp3(raw, provider.maxChunkSeconds, provider.maxChunkBytes)
        } else {
            listOf(raw)
        }

        val parts = mutableListOf<String>()
        chunks.forEachIndexed { idx, chunk ->
            if (!scope.isActive) throw CancellationException()
            _state.update {
                it.copy(
                    statusText = if (chunks.size > 1) {
                        "正在转写第 ${idx + 1} / ${chunks.size} 段（${profile.displayName}）..."
                    } else {
                        "正在上传至「${profile.displayName}」转写..."
                    }
                )
            }
            val text = if (isQwen) {
                callDashScopeQwen(chunk, ext, profile, language)
            } else {
                callOpenAIMultipart(chunk, "${audioFile.nameWithoutExtension}_part${idx + 1}.$ext", ext, profile, language)
            }.trim()
            if (text.isNotEmpty()) {
                parts.add(text)
                _state.update { it.copy(liveText = parts.joinToString("\n")) }
            }
        }
        return parts.joinToString("\n")
    }

    private fun callDashScopeQwen(
        chunk: ByteArray,
        ext: String,
        profile: CloudProfile,
        language: TranscriptLanguage,
    ): String {
        val mime = when (ext) {
            "wav" -> "wav"
            "m4a" -> "mp4"
            else -> "mp3"
        }
        val customHeaders = profile.parsedExtraHeaders()
        val extraParams = profile.parsedExtraParams()
        val systemPrompt = profile.prompt.trim()

        val b64 = Base64.getEncoder().encodeToString(chunk)
        val dataUri = "data:audio/$mime;base64,$b64"
        val asrOptions = JSONObject().put("enable_itn", true)
        language.isoCode?.let { asrOptions.put("language", it) }
        val parameters = JSONObject().put("result_format", "message")
        val knownAsrKeys = setOf("enable_itn", "enable_lid", "language", "corpus")

        fun mergeIntoQwen(obj: JSONObject) {
            val iter = obj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                val v = obj.opt(k)
                when {
                    k == "asr_options" && v is JSONObject -> {
                        val aIter = v.keys()
                        while (aIter.hasNext()) {
                            val ak = aIter.next()
                            val av = v.opt(ak)
                            if (av == null || av == JSONObject.NULL) asrOptions.remove(ak) else asrOptions.put(ak, av)
                        }
                    }
                    k == "parameters" && v is JSONObject -> mergeIntoQwen(v)
                    k in knownAsrKeys -> {
                        if (v == null || v == JSONObject.NULL) asrOptions.remove(k) else asrOptions.put(k, v)
                    }
                    else -> {
                        if (v == null || v == JSONObject.NULL) parameters.remove(k) else parameters.put(k, v)
                    }
                }
            }
        }
        extraParams?.let { mergeIntoQwen(it) }
        parameters.put("asr_options", asrOptions)

        val payload = JSONObject()
            .put("model", profile.model.trim().ifEmpty { "qwen3-asr-flash" })
            .put(
                "input",
                JSONObject().put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", JSONArray().put(JSONObject().put("text", systemPrompt))))
                        .put(JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("audio", dataUri)))),
                ),
            )
            .put("parameters", parameters)

        val (code, resp) = httpPostJson(profile.endpoint.trim(), payload.toString(), bearerHeader(profile.apiKey), customHeaders)
        if (code !in 200..299) {
            throw RuntimeException("百炼返回 $code：${extractError(resp)}")
        }
        val root = JSONObject(resp)
        val choices = root.optJSONObject("output")?.optJSONArray("choices")
        val content = choices?.optJSONObject(0)?.optJSONObject("message")?.opt("content")
        return when (content) {
            is JSONArray -> (0 until content.length()).joinToString("") { content.optJSONObject(it)?.optString("text", "") ?: "" }
            is String -> content
            else -> ""
        }
    }

    private suspend fun transcribeWithParaformer(
        audioFile: File,
        profile: CloudProfile,
        language: TranscriptLanguage,
        vadRes: SileroVadProcessor.VadTrimResult? = null,
    ): String {
        val auth = bearerHeader(profile.apiKey) ?: throw RuntimeException("请先填写百炼 API Key")
        val modelName = profile.model.trim().ifEmpty { "paraformer-v2" }
        val customHeaders = profile.parsedExtraHeaders()
        val extraParams = profile.parsedExtraParams()

        // Step 1: 获取百炼临时 OSS 上传凭证
        _state.update { it.copy(statusText = "正在申请百炼临时上传凭证...") }
        val policyUrl = "https://dashscope.aliyuncs.com/api/v1/uploads?action=getPolicy&model=${URLEncoder.encode(modelName, "UTF-8")}"
        val (pCode, pResp) = httpGet(policyUrl, auth, customHeaders)
        if (pCode !in 200..299) throw RuntimeException("获取上传凭证失败 ($pCode)：${extractError(pResp)}")
        val d = JSONObject(pResp).optJSONObject("data") ?: throw RuntimeException("解析上传凭证失败")
        val uploadHost = d.getString("upload_host")
        val uploadDir = d.getString("upload_dir")
        val accessKeyId = d.getString("oss_access_key_id")
        val signature = d.getString("signature")
        val policy = d.getString("policy")
        val acl = d.getString("x_oss_object_acl")
        val forbidOverwrite = d.getString("x_oss_forbid_overwrite")

        // Step 2: 上传音频（或 VAD 精简版）至百炼临时 OSS
        val audioBytes = vadRes?.trimmedMp3Data ?: audioFile.readBytes()
        val ext = audioFile.extension.lowercase(Locale.US).ifEmpty { "mp3" }
        val remoteName = "r1_${UUID.randomUUID().toString().take(8)}.$ext"
        val ossKey = "$uploadDir/$remoteName"
        val vadTag = if (vadRes?.didTrim == true) "（VAD 精简版）" else ""
        _state.update { it.copy(statusText = "正在上传音频$vadTag (${R1Formatters.formatBytes(audioBytes.size.toLong())})...") }

        val fields = linkedMapOf(
            "OSSAccessKeyId" to accessKeyId,
            "Signature" to signature,
            "policy" to policy,
            "x-oss-object-acl" to acl,
            "x-oss-forbid-overwrite" to forbidOverwrite,
            "key" to ossKey,
            "success_action_status" to "200",
        )
        val (uCode, uResp) = httpPostMultipart(uploadHost, null, fields, "file", remoteName, "audio/mpeg", audioBytes)
        if (uCode !in 200..299) throw RuntimeException("临时存储上传失败 ($uCode)：${extractError(uResp)}")

        // Step 3: 提交异步会议转写任务（开启说话人分离）
        _state.update { it.copy(statusText = "已上传，正在提交说话人分离任务...") }
        val hints = when (language) {
            TranscriptLanguage.ZH_HK -> JSONArray().put("yue").put("zh")
            TranscriptLanguage.EN_US -> JSONArray().put("en").put("zh")
            TranscriptLanguage.JA_JP -> JSONArray().put("ja").put("zh")
            else -> JSONArray().put("zh").put("en")
        }
        val parameters = JSONObject().put("diarization_enabled", true).put("language_hints", hints)
        val submitPayload = JSONObject()
            .put("model", modelName)
            .put("input", JSONObject().put("file_urls", JSONArray().put("oss://$ossKey")))

        if (extraParams != null) {
            val nestedParams = extraParams.optJSONObject("parameters")
            if (nestedParams != null) {
                val pIter = nestedParams.keys()
                while (pIter.hasNext()) {
                    val k = pIter.next()
                    val v = nestedParams.opt(k)
                    if (v == null || v == JSONObject.NULL) parameters.remove(k) else parameters.put(k, v)
                }
                val topIter = extraParams.keys()
                while (topIter.hasNext()) {
                    val k = topIter.next()
                    if (k == "parameters" || k == "input") continue
                    val v = extraParams.opt(k)
                    if (v == null || v == JSONObject.NULL) submitPayload.remove(k) else submitPayload.put(k, v)
                }
            } else {
                val pIter = extraParams.keys()
                while (pIter.hasNext()) {
                    val k = pIter.next()
                    val v = extraParams.opt(k)
                    if (v == null || v == JSONObject.NULL) parameters.remove(k) else parameters.put(k, v)
                }
            }
        }
        submitPayload.put("parameters", parameters)

        val submitEndpoint = profile.endpoint.trim().ifEmpty { CloudProviderType.DASHSCOPE_PARAFORMER.defaultEndpoint }
        val submitHeaders = linkedMapOf(
            "X-DashScope-Async" to "enable",
            "X-DashScope-OssResourceResolve" to "enable",
        ).apply { putAll(customHeaders) }
        val (sCode, sResp) = httpPostJson(submitEndpoint, submitPayload.toString(), auth, submitHeaders)
        if (sCode !in 200..299) throw RuntimeException("提交转写任务失败 ($sCode)：${extractError(sResp)}")
        val taskId = JSONObject(sResp).optJSONObject("output")?.optString("task_id")
            ?.takeIf { it.isNotEmpty() } ?: throw RuntimeException("未返回有效 task_id")

        // Step 4: 轮询任务状态并下载带时间戳与说话人的结果
        val taskUrl = "https://dashscope.aliyuncs.com/api/v1/tasks/$taskId"
        val startMs = System.currentTimeMillis()
        for (i in 0 until 480) {
            delay(1500)
            val elapsed = ((System.currentTimeMillis() - startMs) / 1000L).toInt()
            _state.update { it.copy(statusText = "云端正在识别说话人与时间戳（已耗时 ${elapsed}s）...") }
            val (_, tResp) = httpGet(taskUrl, auth, customHeaders)
            val out = runCatching { JSONObject(tResp).optJSONObject("output") }.getOrNull() ?: continue
            when (out.optString("task_status")) {
                "SUCCEEDED" -> {
                    val resObj = out.optJSONArray("results")?.optJSONObject(0)
                    val transUrl = resObj?.optString("transcription_url")
                        ?.takeIf { it.isNotEmpty() } ?: throw RuntimeException(resObj?.optString("message") ?: "未返回结果链接")
                    _state.update { it.copy(statusText = "正在拉取转写文稿...") }
                    val (_, resultJson) = httpGet(transUrl, null)
                    return formatParaformerResult(resultJson, vadRes)
                }
                "FAILED", "CANCELED" -> {
                    val msg = out.optString("message").ifEmpty {
                        out.optJSONArray("results")?.optJSONObject(0)?.optString("message") ?: "云端任务失败"
                    }
                    throw RuntimeException(msg)
                }
            }
        }
        throw RuntimeException("等待云端转写超时")
    }

    private fun callOpenAIMultipart(
        chunk: ByteArray,
        fileName: String,
        ext: String,
        profile: CloudProfile,
        language: TranscriptLanguage,
    ): String {
        val customHeaders = profile.parsedExtraHeaders()
        val extraParams = profile.parsedExtraParams()

        var ep = profile.endpoint.trim().trimEnd('/')
        if (ep.lowercase(Locale.US).endsWith("/v1")) ep += "/audio/transcriptions"
        val fieldMap = linkedMapOf<String, List<String>>()
        profile.model.trim().takeIf { it.isNotEmpty() }?.let { fieldMap["model"] = listOf(it) }
        language.openAICode?.let { fieldMap["language"] = listOf(it) }
        fieldMap["response_format"] = listOf("json")
        profile.prompt.trim().takeIf { it.isNotEmpty() }?.let { fieldMap["prompt"] = listOf(it) }

        if (extraParams != null) {
            val iter = extraParams.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                if (k == "file") continue
                val v = extraParams.opt(k)
                if (v == null || v == JSONObject.NULL) {
                    fieldMap.remove(k)
                } else if (v is JSONArray && k.endsWith("[]")) {
                    val items = mutableListOf<String>()
                    for (i in 0 until v.length()) {
                        val elem = v.opt(i)
                        if (elem != null && elem != JSONObject.NULL) items.add(elem.toString())
                    }
                    fieldMap[k] = items
                } else {
                    fieldMap[k] = listOf(v.toString())
                }
            }
        }
        val flatFields = fieldMap.entries.flatMap { (k, vals) -> vals.map { k to it } }
        val mime = if (ext == "wav") "audio/wav" else "audio/mpeg"
        val (code, resp) = httpPostMultipartList(ep, bearerHeader(profile.apiKey), flatFields, "file", fileName, mime, chunk, customHeaders)
        if (code !in 200..299) throw RuntimeException("服务端返回 $code：${extractError(resp)}")
        return runCatching {
            val obj = JSONObject(resp)
            obj.optString("text").ifEmpty { obj.optString("transcript").ifEmpty { resp } }
        }.getOrDefault(resp)
    }

    private fun formatParaformerResult(
        rawJson: String,
        vadRes: SileroVadProcessor.VadTrimResult? = null,
    ): String {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return rawJson
        val transcripts = root.optJSONArray("transcripts") ?: return rawJson
        val lines = mutableListOf<String>()
        for (i in 0 until transcripts.length()) {
            val tr = transcripts.optJSONObject(i) ?: continue
            val sentences = tr.optJSONArray("sentences")
            if (sentences != null && sentences.length() > 0) {
                for (j in 0 until sentences.length()) {
                    val s = sentences.optJSONObject(j) ?: continue
                    val text = s.optString("text", "").trim()
                    if (text.isEmpty()) continue
                    val beginSec = s.optDouble("begin_time", 0.0) / 1000.0
                    val origSec = vadRes?.mapToOriginalSeconds(beginSec) ?: beginSec
                    val ts = formatTimestamp(origSec)
                    if (s.has("speaker_id") && !s.isNull("speaker_id")) {
                        val spk = s.optInt("speaker_id", 0) + 1
                        lines.add("[$ts] 说话人 $spk：$text")
                    } else {
                        lines.add("[$ts] $text")
                    }
                }
            } else {
                val full = tr.optString("text", "").trim()
                if (full.isNotEmpty()) lines.add(full)
            }
        }
        return lines.joinToString("\n")
    }

    private fun bearerHeader(rawKey: String): String? {
        val k = rawKey.trim()
        if (k.isEmpty()) return null
        return if (k.startsWith("Bearer ", ignoreCase = true)) k else "Bearer $k"
    }

    private fun httpGet(
        urlStr: String,
        auth: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 30_000
            if (auth != null) setRequestProperty("Authorization", auth)
            setRequestProperty("Content-Type", "application/json")
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return readHttpResponse(conn)
    }

    private fun httpPostJson(
        urlStr: String,
        body: String,
        auth: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 180_000
            setRequestProperty("Content-Type", "application/json")
            if (auth != null) setRequestProperty("Authorization", auth)
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return readHttpResponse(conn)
    }

    private fun httpPostMultipart(
        urlStr: String,
        auth: String?,
        fields: Map<String, String>,
        fileField: String,
        fileName: String,
        mimeType: String,
        fileBytes: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Int, String> = httpPostMultipartList(
        urlStr = urlStr,
        auth = auth,
        fields = fields.entries.map { it.key to it.value },
        fileField = fileField,
        fileName = fileName,
        mimeType = mimeType,
        fileBytes = fileBytes,
        extraHeaders = extraHeaders,
    )

    private fun httpPostMultipartList(
        urlStr: String,
        auth: String?,
        fields: List<Pair<String, String>>,
        fileField: String,
        fileName: String,
        mimeType: String,
        fileBytes: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val boundary = "Boundary-${UUID.randomUUID()}"
        val body = ByteArrayOutputStream()
        fields.forEach { (k, v) ->
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n".toByteArray(Charsets.UTF_8))
        }
        body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"\r\nContent-Type: $mimeType\r\n\r\n".toByteArray(Charsets.UTF_8))
        body.write(fileBytes)
        body.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        val payload = body.toByteArray()

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 240_000
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (auth != null) setRequestProperty("Authorization", auth)
            extraHeaders.forEach { (k, v) ->
                if (!k.equals("Content-Type", ignoreCase = true)) {
                    setRequestProperty(k, v)
                }
            }
            setFixedLengthStreamingMode(payload.size)
        }
        conn.outputStream.use { it.write(payload) }
        return readHttpResponse(conn)
    }

    private fun readHttpResponse(conn: HttpURLConnection): Pair<Int, String> {
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun extractError(resp: String): String = runCatching {
        val obj = JSONObject(resp)
        obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotEmpty() }
            ?: obj.optString("message").takeIf { it.isNotEmpty() }
            ?: obj.optString("detail").takeIf { it.isNotEmpty() }
            ?: resp.take(160)
    }.getOrDefault(resp.take(160))

    companion object {
        fun transcriptFile(audioFile: File): File =
            File(audioFile.parentFile, "${audioFile.nameWithoutExtension}.txt")

        fun formatTimestamp(seconds: Double): String {
            val total = maxOf(0, seconds.toInt())
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
            else String.format(Locale.US, "%02d:%02d", m, s)
        }

        fun replaceSpeakerLabels(transcript: String, oldLabel: String, newName: String): String {
            return transcript.lines().joinToString("\n") { line ->
                val trimmed = line.trim()
                val closeIdx = if (trimmed.startsWith("[")) trimmed.indexOf(']') else -1
                if (closeIdx < 0) return@joinToString line
                val prefix = trimmed.substring(0, closeIdx + 1)
                val rest = trimmed.substring(closeIdx + 1).trimStart()
                val colonIdx = rest.indexOf('：').takeIf { it >= 0 } ?: rest.indexOf(':')
                if (colonIdx > 0) {
                    val spk = rest.substring(0, colonIdx).trim()
                    if (spk == oldLabel) {
                        val body = rest.substring(colonIdx + 1)
                        return@joinToString "$prefix $newName：$body"
                    }
                }
                line
            }
        }
    }
}
