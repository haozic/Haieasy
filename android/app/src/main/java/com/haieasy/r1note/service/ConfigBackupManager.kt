package com.haieasy.r1note.service

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 跨端通用配置备份与恢复（iOS / Android 互通，format = "r1note_config", version = 1）
 */
object ConfigBackupManager {
    private const val FORMAT_TAG = "r1note_config"
    private const val CURRENT_VERSION = 1

    data class ParsedBackup(
        val rawToken: String?,
        val useDirectTokenBytes: Boolean?,
        val scanAllDevices: Boolean?,
        val selectedEngineId: String?,
        val selectedLanguage: TranscriptLanguage?,
        val vadTrimEnabled: Boolean?,
        val vadMinSilenceSeconds: Double?,
        val cloudProfiles: List<CloudProfile>?,
        val frequentSpeakerNames: List<String>?,
    ) {
        fun previewSummary(): String {
            val lines = mutableListOf<String>()
            val tok = rawToken?.trim().orEmpty()
            if (tok.isNotEmpty()) {
                val masked = if (tok.length > 10) "${tok.take(6)}...${tok.takeLast(4)}" else tok
                lines.add("• 设备 Token：$masked")
            }
            cloudProfiles?.let { lines.add("• 云端转写配置：${it.size} 个") }
            vadTrimEnabled?.let { on ->
                val sec = (vadMinSilenceSeconds ?: 3.0).toInt()
                lines.add("• 端侧 VAD：${if (on) "开启（${sec}秒+）" else "关闭"}")
            }
            frequentSpeakerNames?.takeIf { it.isNotEmpty() }?.let {
                lines.add("• 常用说话人名称：${it.size} 个")
            }
            if (lines.isEmpty()) lines.add("• 未包含可恢复项")
            return lines.joinToString("\n") + "\n\n导入后将覆盖本机现有配置，不会删除已保存的本地录音和文稿。"
        }
    }

    fun exportJson(ble: R1BluetoothManager, speech: SpeechTranscriptionManager): String {
        val bleState = ble.state.value
        val speechState = speech.state.value
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        val bleObj = JSONObject()
            .put("rawToken", bleState.rawToken)
            .put("useDirectTokenBytes", bleState.useDirectTokenBytes)
            .put("scanAllDevices", bleState.scanAllDevices)

        val profilesArr = JSONArray()
        speechState.profiles.forEach { profilesArr.put(it.toJson()) }

        val namesArr = JSONArray()
        speechState.frequentSpeakerNames.forEach { namesArr.put(it) }

        val transObj = JSONObject()
            .put("selectedEngineID", speechState.selectedProfileId)
            .put("selectedLanguage", speechState.selectedLanguage.code)
            .put("vadTrimEnabled", speechState.vadTrimEnabled)
            .put("vadMinSilenceSeconds", speechState.vadMinSilenceSeconds)
            .put("cloudProfiles", profilesArr)
            .put("frequentSpeakerNames", namesArr)

        val root = JSONObject()
            .put("format", FORMAT_TAG)
            .put("version", CURRENT_VERSION)
            .put("exportedAt", isoFmt.format(Date()))
            .put("platform", "android")
            .put("ble", bleObj)
            .put("transcription", transObj)

        return root.toString(2)
    }

    fun parseBackup(rawJson: String): ParsedBackup {
        val root = try {
            JSONObject(rawJson.trim())
        } catch (_: Exception) {
            throw IllegalArgumentException("JSON 格式无效，无法解析")
        }
        if (root.optString("format") != FORMAT_TAG) {
            throw IllegalArgumentException("不是有效的 R1Note 配置备份文件")
        }

        val bleObj = root.optJSONObject("ble")
        val rawToken = bleObj?.optString("rawToken")?.takeIf { it.isNotBlank() }
        val useDirect = if (bleObj != null && bleObj.has("useDirectTokenBytes")) bleObj.optBoolean("useDirectTokenBytes") else null
        val scanAll = if (bleObj != null && bleObj.has("scanAllDevices")) bleObj.optBoolean("scanAllDevices") else null

        val transObj = root.optJSONObject("transcription")
        val selectedEngine = transObj?.optString("selectedEngineID")?.takeIf { it.isNotBlank() }
        val selectedLang = transObj?.optString("selectedLanguage")?.takeIf { it.isNotBlank() }?.let { TranscriptLanguage.fromCode(it) }
        val vadOn = if (transObj != null && transObj.has("vadTrimEnabled")) transObj.optBoolean("vadTrimEnabled") else null
        val vadSec = if (transObj != null && transObj.has("vadMinSilenceSeconds")) transObj.optDouble("vadMinSilenceSeconds") else null

        val profilesArr = transObj?.optJSONArray("cloudProfiles")
        val profiles = if (profilesArr != null) {
            (0 until profilesArr.length()).mapNotNull { i ->
                profilesArr.optJSONObject(i)?.let { CloudProfile.fromJson(it) }
            }.takeIf { it.isNotEmpty() }
        } else null

        val namesArr = transObj?.optJSONArray("frequentSpeakerNames")
        val names = if (namesArr != null) {
            (0 until namesArr.length()).mapNotNull { i ->
                namesArr.optString(i)?.trim()?.takeIf { it.isNotEmpty() }
            }
        } else null

        return ParsedBackup(
            rawToken = rawToken,
            useDirectTokenBytes = useDirect,
            scanAllDevices = scanAll,
            selectedEngineId = selectedEngine,
            selectedLanguage = selectedLang,
            vadTrimEnabled = vadOn,
            vadMinSilenceSeconds = vadSec,
            cloudProfiles = profiles,
            frequentSpeakerNames = names,
        )
    }

    fun applyBackup(backup: ParsedBackup, ble: R1BluetoothManager, speech: SpeechTranscriptionManager) {
        backup.rawToken?.trim()?.takeIf { it.isNotEmpty() }?.let { ble.updateRawToken(it) }
        backup.useDirectTokenBytes?.let { ble.updateDirectToken(it) }
        backup.scanAllDevices?.let { ble.updateScanAll(it) }
        speech.restoreFromBackup(
            profiles = backup.cloudProfiles,
            selectedEngineId = backup.selectedEngineId,
            language = backup.selectedLanguage,
            vadEnabled = backup.vadTrimEnabled,
            vadMinSilence = backup.vadMinSilenceSeconds,
            frequentNames = backup.frequentSpeakerNames,
        )
    }

    fun defaultExportFileName(): String {
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        return "R1Note_Config_${fmt.format(Date())}.json"
    }
}
