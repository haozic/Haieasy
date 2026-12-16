package com.haieasy.r1note.protocol

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

object R1Constants {
    val SERVICE_UUID: UUID = UUID.fromString("00001910-0000-1000-8000-00805f9b34fb")
    val WRITE_UUID: UUID = UUID.fromString("00002bb1-0000-1000-8000-00805f9b34fb")
    val NOTIFY_UUID: UUID = UUID.fromString("00002bb0-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    val VALID_PREFIXES = listOf(
        "Haieasy",
        "REC-NOTE",
        "Nami AI Note",
        "录音笔",
        "360-AINOTE",
        "Haibot AI",
        "BOTSLAB-AINOTE",
    )

    const val COMPANY_CODE = "59"
    const val DEFAULT_RAW_TOKEN = "haieasy_local_token_2026"
    const val DOWNLOAD_CHUNK_SIZE = 9000
    const val WIFI_PORT = 8081

    const val CMD_HANDSHAKE = 1
    const val CMD_SSN = 2
    const val CMD_STATUS = 3
    const val CMD_TIME = 4
    const val CMD_UNBIND = 5
    const val CMD_SYSTEM_SPACE = 6
    const val CMD_BATTERY = 9
    const val CMD_WIFI_OPEN = 10
    const val CMD_SCENE_CHANGE_NOTICE = 11
    const val CMD_ENABLE_USB = 12
    const val CMD_RECORDING_START_FROM_APP = 20
    const val CMD_RECORDING_PAUSE = 21
    const val CMD_RECORDING_RESUME = 22
    const val CMD_RECORDING_END = 23
    const val CMD_RECORDING_START_FROM_DEVICE = 24
    const val CMD_SESSION_LIST = 26
    const val CMD_FILE_HEADER = 28
    const val CMD_STOP_TRANSFER = 29
    const val CMD_FILE_DELETE_OR_STOP_REC = 30
    const val CMD_RECEIVE_FILE_DELETE = 31
    const val CMD_HEARTBEAT = 110
}

data class R1SSNInfo(
    val rawSSN: String,
    val deviceName: String,
    val deviceSecret: String,
    val versionFlag: String,
    val firmwareVersion: String,
    val isBind: Int,
) {
    val isBound: Boolean get() = isBind != 0
}

data class R1HandshakeResult(
    val status: Int,
    val timezone: Int,
    val trailing: Int?,
) {
    val ok: Boolean get() = status == 0
}

data class R1StorageSpace(
    val totalKB: Long,
    val freeKB: Long,
) {
    val totalBytes: Long get() = totalKB * 1024L
    val freeBytes: Long get() = freeKB * 1024L
    val usedBytes: Long get() = if (totalBytes >= freeBytes) totalBytes - freeBytes else 0L
}

data class R1DeviceStatus(
    val stateCode: Int,
    val flags: Int,
    val scene: Int,
    val raw: ByteArray,
) {
    val isRecording: Boolean get() = stateCode == 0x03 || stateCode == 0x02
}

data class R1USBStatus(
    val result: Int,
    val usbConfig: Int,
    val usbmsCtl: Int,
) {
    val isEnabled: Boolean get() = usbmsCtl == 1
}

data class R1WifiCredentials(
    val ssid: String,
    val password: String,
)

data class R1RemoteFile(
    val sessionId: Int,
    val fileSize: Long,
    val attr: Int,
) {
    /**
     * 实机固件收到 TIME (unix_utc, tz_hours) 后，以本地挂钟秒数 (unix_utc + tz_hours * 3600) 作为 sessionId。
     * 因此用 UTC/GMT 格式化即可直接还原出准确的本地录制时间。
     */
    val isTimestampLike: Boolean
        get() = sessionId > 1_000_000_000 && sessionId < 2_100_000_000

    val displayTitle: String
        get() {
            if (!isTimestampLike) return "会话 $sessionId"
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date(sessionId.toLong() * 1000L))
        }

    val shortTitle: String
        get() {
            if (!isTimestampLike) return "录音 #$sessionId"
            val fmt = SimpleDateFormat("M月d日 HH:mm", Locale.getDefault())
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date(sessionId.toLong() * 1000L))
        }

    val suggestedFilenameBase: String
        get() {
            val stamp = if (isTimestampLike) {
                val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                fmt.timeZone = TimeZone.getTimeZone("UTC")
                fmt.format(Date(sessionId.toLong() * 1000L))
            } else {
                SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            }
            return "R1_${stamp}_$sessionId"
        }
}

data class R1SessionListPage(
    val uid: Int,
    val totals: Int,
    val start: Int,
    val items: List<R1RemoteFile>,
)

data class R1WifiFrame(
    val version: Int,
    val cmder: Int,
    val json: JSONObject?,
    val binData: ByteArray,
) {
    companion object {
        fun encode(cmder: Int, json: JSONObject? = null, binData: ByteArray? = null): ByteArray {
            val body = ByteArrayOutputStream()
            body.write(0x01)
            writeUInt16LE(body, cmder)
            if (json != null) {
                val jb = json.toString().toByteArray(Charsets.UTF_8)
                writeUInt16LE(body, jb.size)
                body.write(jb)
            }
            if (binData != null && binData.isNotEmpty()) {
                body.write(binData)
            }
            val bodyBytes = body.toByteArray()
            val totalLen = bodyBytes.size + 3
            val out = ByteArray(totalLen)
            out[0] = (totalLen and 0xFF).toByte()
            out[1] = ((totalLen ushr 8) and 0xFF).toByte()
            out[2] = ((totalLen ushr 16) and 0xFF).toByte()
            System.arraycopy(bodyBytes, 0, out, 3, bodyBytes.size)
            return out
        }

        fun decode(raw: ByteArray): R1WifiFrame? {
            if (raw.size < 6) return null
            val totalLen = (raw[0].toInt() and 0xFF) or
                ((raw[1].toInt() and 0xFF) shl 8) or
                ((raw[2].toInt() and 0xFF) shl 16)
            val version = raw[3].toInt() and 0xFF
            val cmder = readUInt16LE(raw, 4)
            if (raw.size < 8 || totalLen <= 6) {
                return R1WifiFrame(version, cmder, null, ByteArray(0))
            }
            val jsonLen = readUInt16LE(raw, 6)
            var pos = 8
            var parsedJson: JSONObject? = null
            if (jsonLen > 0 && pos + jsonLen <= raw.size) {
                val str = String(raw, pos, jsonLen, Charsets.UTF_8)
                pos += jsonLen
                parsedJson = runCatching { JSONObject(str) }.getOrNull()
            }
            val endBound = if (totalLen in pos..raw.size) totalLen else raw.size
            val bin = if (endBound > pos) raw.copyOfRange(pos, endBound) else ByteArray(0)
            return R1WifiFrame(version, cmder, parsedJson, bin)
        }

        fun parseSessionItems(binData: ByteArray): List<R1RemoteFile> {
            val items = mutableListOf<R1RemoteFile>()
            var off = 0
            while (off + 10 <= binData.size) {
                val sid = readInt32LE(binData, off)
                val size = readUInt32LE(binData, off + 4)
                val attr = readUInt16LE(binData, off + 8)
                items.add(R1RemoteFile(sid, size, attr))
                off += 10
            }
            return items
        }

        private fun writeUInt16LE(out: ByteArrayOutputStream, v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        private fun readUInt16LE(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

        private fun readInt32LE(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xFF) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 3].toInt() and 0xFF) shl 24)

        private fun readUInt32LE(b: ByteArray, off: Int): Long =
            readInt32LE(b, off).toLong() and 0xFFFFFFFFL
    }
}

object R1Protocol {

    private fun mapToChar(byteVal: Int): Char {
        val v = (byteVal and 0xFF) % 62
        return when {
            v < 10 -> ('0'.code + v).toChar()
            v < 36 -> ('A'.code + v - 10).toChar()
            else -> ('a'.code + v - 36).toChar()
        }
    }

    fun calcProductCode(deviceName: String, companyCode: String = R1Constants.COMPANY_CODE): String {
        if (deviceName.length < 2 || companyCode.length < 2) return ""
        val sn = deviceName.takeLast(2).toByteArray(Charsets.UTF_8)
        val cc = companyCode.toByteArray(Charsets.UTF_8)
        val b0 = ((sn[1].toInt() and 0xFF) xor (cc[0].toInt() and 0xFF)) and 0xFF
        val b1 = ((sn[0].toInt() and 0xFF) xor (cc[1].toInt() and 0xFF)) and 0xFF
        val value = (b0 * 17 + b1 * 7) % 0xFFFF
        return "${mapToChar((value ushr 8) and 0xFF)}${mapToChar(value and 0xFF)}"
    }

    fun buildToken16Bytes(rawToken: String, useDirectTokenBytes: Boolean = false): ByteArray {
        val s16 = when {
            rawToken.isEmpty() -> "0000000000000000"
            useDirectTokenBytes && rawToken.length <= 16 -> rawToken.padEnd(16, '0')
            else -> {
                val md5 = MessageDigest.getInstance("MD5").digest(rawToken.toByteArray(Charsets.UTF_8))
                val hex = md5.joinToString("") { "%02x".format(it) }
                hex.substring(8, 24)
            }
        }
        val raw = s16.toByteArray(Charsets.UTF_8)
        val out = ByteArray(16)
        System.arraycopy(raw, 0, out, 0, minOf(16, raw.size))
        return out
    }

    fun token16String(rawToken: String, useDirectTokenBytes: Boolean = false): String {
        val b = buildToken16Bytes(rawToken, useDirectTokenBytes)
        val len = b.indexOf(0.toByte()).let { if (it < 0) b.size else it }
        return String(b, 0, len, Charsets.UTF_8)
    }

    /** 使用密码学安全随机数生成本机专属随机 Token（格式：r1_<16位小写字母数字>） */
    fun generateRandomToken(): String {
        val alphabet = "0123456789abcdefghjkmnpqrstuvwxyz"
        val rng = SecureRandom()
        val sb = StringBuilder("r1_")
        repeat(16) {
            sb.append(alphabet[rng.nextInt(alphabet.length)])
        }
        return sb.toString()
    }

    fun deriveWifiCredentials(ssn: R1SSNInfo?, deviceName: String = "", bleName: String = ""): R1WifiCredentials {
        val dn = (ssn?.deviceName?.takeIf { it.isNotEmpty() }) ?: deviceName
        val secret = ssn?.deviceSecret ?: ""
        val last4 = if (dn.length >= 4) dn.takeLast(4) else dn
        val pw = if (dn.length >= 8) dn.takeLast(8) else dn
        val ssid = when {
            secret.contains("b69bc59a4655") ->
                if (last4.isNotEmpty()) "BOTSLAB-AINOTE-$last4" else (bleName.ifEmpty { "BOTSLAB-AINOTE" })
            secret.contains("c198b09eb259") || (ssn?.rawSSN?.contains("+") == true) || dn.isNotEmpty() ->
                "Haieasy AI Note $last4".trim()
            else ->
                if (bleName.isNotEmpty() && last4.isNotEmpty()) "$bleName-$last4" else (bleName.ifEmpty { "Haieasy AI Note" })
        }
        return R1WifiCredentials(ssid = ssid, password = pw)
    }

    // MARK: - BLE 组包

    fun buildHandshakeStep1(): ByteArray = byteArrayOf(0x01, 0x01, 0x00, 0x02, 0x01, 0x00)

    fun buildHandshakeStep2(rawToken: String, deviceName: String, useDirectTokenBytes: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x01, 0x01, 0x00, 0x02, 0x01, 0x01))
        out.write(buildToken16Bytes(rawToken, useDirectTokenBytes))
        val pc = calcProductCode(deviceName)
        if (pc.length == 2) {
            out.write(pc.toByteArray(Charsets.UTF_8))
        } else {
            out.write(ByteArray(9))
        }
        out.write(0x04)
        out.write("note".toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    fun buildStatusQuery(): ByteArray = byteArrayOf(0x01, 0x03, 0x00)
    fun buildBatteryQuery(): ByteArray = byteArrayOf(0x01, 0x09, 0x00)
    fun buildSystemSpaceQuery(): ByteArray = byteArrayOf(0x01, 0x06, 0x00)
    fun buildHeartbeat(): ByteArray = byteArrayOf(0x01, 0x6E, 0x00)
    fun buildWifiOpen(): ByteArray = byteArrayOf(0x01, 0x0A, 0x00)
    fun buildUnbind(): ByteArray = byteArrayOf(0x01, 0x05, 0x00, 0x01)
    fun buildEnableUSB(enable: Boolean): ByteArray = byteArrayOf(0x01, 0x0C, 0x00, if (enable) 0x01 else 0x00)
    fun buildRecordingStart(): ByteArray = byteArrayOf(0x01, 0x14, 0x00)
    fun buildRecordingEnd(): ByteArray = byteArrayOf(0x01, 0x17, 0x00)
    fun buildStopTransfer(): ByteArray = byteArrayOf(0x01, 0x1D, 0x00)

    fun buildTimeSync(nowMillis: Long = System.currentTimeMillis()): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x01, 0x04, 0x00))
        val unixSec = (nowMillis / 1000L).toInt()
        writeInt32LE(out, unixSec)
        val tzHours = (TimeZone.getDefault().getOffset(nowMillis) / 3_600_000).coerceIn(-12, 14)
        out.write(tzHours and 0xFF)
        return out.toByteArray()
    }

    fun buildSessionList(start: Int = 0, single: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x01, 0x1A, 0x00))
        writeInt32LE(out, start)
        writeInt32LE(out, single)
        out.write(0x00)
        return out.toByteArray()
    }

    fun buildFileHeader(sessionId: Int, startOffset: Int, endOffset: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x01, 0x1C, 0x00))
        writeInt32LE(out, sessionId)
        writeInt32LE(out, startOffset)
        writeInt32LE(out, endOffset)
        out.write(0x00)
        return out.toByteArray()
    }

    fun buildDeleteRecording(sessionId: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x01, 0x1E, 0x00))
        writeInt32LE(out, sessionId)
        return out.toByteArray()
    }

    // MARK: - BLE 解包

    fun parseSSN(payload: ByteArray): R1SSNInfo? {
        if (payload.size < 56) return null
        val ssnBytes = payload.copyOfRange(0, 56)
        val zeroIdx = ssnBytes.indexOf(0.toByte()).let { if (it < 0) ssnBytes.size else it }
        val rawSSN = String(ssnBytes, 0, zeroIdx, Charsets.UTF_8)
        val parts = rawSSN.split("+", limit = 2)
        val devName = parts.getOrElse(0) { "" }
        val devSecret = parts.getOrElse(1) { "" }
        val verFlag = if (payload.size > 56) (payload[56].toInt() and 0xFF).toChar().toString() else "?"
        val fw = if (payload.size >= 60) {
            "${payload[57].toInt() and 0xFF}.${payload[58].toInt() and 0xFF}.${payload[59].toInt() and 0xFF}"
        } else {
            "0.0.0"
        }
        val isBind = if (payload.size > 60) (payload[60].toInt() and 0xFF) else -1
        return R1SSNInfo(rawSSN, devName, devSecret, verFlag, fw, isBind)
    }

    fun parseHandshake(payload: ByteArray): R1HandshakeResult? {
        if (payload.isEmpty()) return null
        val status = payload[0].toInt() and 0xFF
        val tz = if (payload.size >= 3) {
            ((payload[1].toInt() and 0xFF) or ((payload[2].toInt() and 0xFF) shl 8)).toShort().toInt()
        } else 0
        val trailing = if (payload.size >= 4) payload.last().toInt() and 0xFF else null
        return R1HandshakeResult(status, tz, trailing)
    }

    fun parseDeviceStatus(payload: ByteArray): R1DeviceStatus? {
        if (payload.isEmpty()) return null
        val state = payload[0].toInt() and 0xFF
        val flags = if (payload.size > 1) payload[1].toInt() and 0xFF else 0
        val scene = if (payload.size > 6) payload[6].toInt() and 0xFF else 0
        return R1DeviceStatus(state, flags, scene, payload)
    }

    fun parseBattery(payload: ByteArray): Int? {
        if (payload.size < 2 || payload[0].toInt() != 0) return null
        return payload[1].toInt() and 0xFF
    }

    fun parseSystemSpace(payload: ByteArray): R1StorageSpace? {
        if (payload.size < 8) return null
        val totalKB = readUInt32LE(payload, 0)
        val freeKB = readUInt32LE(payload, 4)
        return R1StorageSpace(totalKB, freeKB)
    }

    fun parseEnableUSB(payload: ByteArray): R1USBStatus? {
        if (payload.size < 3) return null
        return R1USBStatus(
            result = payload[0].toInt() and 0xFF,
            usbConfig = payload[1].toInt() and 0xFF,
            usbmsCtl = payload[2].toInt() and 0xFF,
        )
    }

    fun parseSessionList(payload: ByteArray): R1SessionListPage? {
        if (payload.size < 8) return null
        val uid = readInt32LE(payload, 0)
        val totals = readUInt16LE(payload, 4)
        val start = readUInt16LE(payload, 6)
        val items = mutableListOf<R1RemoteFile>()
        var off = 8
        while (off + 10 <= payload.size) {
            val sid = readInt32LE(payload, off)
            val size = readUInt32LE(payload, off + 4)
            val attr = readUInt16LE(payload, off + 8)
            items.add(R1RemoteFile(sid, size, attr))
            off += 10
        }
        return R1SessionListPage(uid, totals, start, items)
    }

    fun isLikelyMP3(data: ByteArray): Boolean =
        data.size >= 2 && (data[0].toInt() and 0xFF) == 0xFF && (data[1].toInt() and 0xE0) == 0xE0

    fun writeInt32LE(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    fun readUInt16LE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    fun readInt32LE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    fun readUInt32LE(b: ByteArray, off: Int): Long =
        readInt32LE(b, off).toLong() and 0xFFFFFFFFL

    fun toHex(data: ByteArray, maxBytes: Int = 32): String =
        data.take(maxBytes).joinToString(" ") { "%02x".format(it) }
}

object R1Formatters {
    fun formatBytes(bytes: Long): String {
        val b = maxOf(0L, bytes)
        return when {
            b < 1024L -> "$b B"
            b < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatDuration(seconds: Double): String {
        val s = maxOf(0, seconds.toInt())
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    fun friendlyLocalTitle(filename: String): String {
        val base = filename.substringBeforeLast('.')
        val regex = Regex("^R1_(\\d{4})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})(\\d{2})_\\d+$")
        val m = regex.matchEntire(base)
        if (m != null) {
            val month = m.groupValues[2].toIntOrNull() ?: 0
            val day = m.groupValues[3].toIntOrNull() ?: 0
            val hour = m.groupValues[4]
            val min = m.groupValues[5]
            return "${month}月${day}日 $hour:$min"
        }
        return base
    }
}
