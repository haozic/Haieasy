package com.haieasy.r1note.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import com.haieasy.r1note.protocol.R1Constants
import com.haieasy.r1note.protocol.R1Formatters
import com.haieasy.r1note.protocol.R1Protocol
import com.haieasy.r1note.protocol.R1RemoteFile
import com.haieasy.r1note.protocol.R1SSNInfo
import com.haieasy.r1note.protocol.R1StorageSpace
import com.haieasy.r1note.protocol.R1USBStatus
import com.haieasy.r1note.protocol.R1WifiCredentials
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

data class R1LogEntry(
    val id: String = UUID.randomUUID().toString(),
    val time: String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
    val message: String,
    val level: Level = Level.INFO,
) {
    enum class Level { INFO, SUCCESS, WARNING, ERROR }
}

data class R1DiscoveredDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val matched: Boolean,
    val device: BluetoothDevice,
)

enum class R1ConnectionPhase(val label: String) {
    IDLE("未连接"),
    SCANNING("正在搜索录音卡..."),
    CONNECTING("正在建立蓝牙连接..."),
    DISCOVERING("正在发现 GATT 服务..."),
    HANDSHAKING("正在执行安全握手..."),
    READY("蓝牙已连接"),
    FAILED("连接失败");

    val isBusy: Boolean
        get() = this == SCANNING || this == CONNECTING || this == DISCOVERING || this == HANDSHAKING
}

data class BleUiState(
    val phase: R1ConnectionPhase = R1ConnectionPhase.IDLE,
    val errorDetail: String? = null,
    val isBluetoothEnabled: Boolean = true,
    val connectedName: String = "",
    val connectedAddress: String = "",
    val hasActiveLink: Boolean = false,
    val discoveredDevices: List<R1DiscoveredDevice> = emptyList(),
    val ssnInfo: R1SSNInfo? = null,
    val batteryPercent: Int? = null,
    val storageSpace: R1StorageSpace? = null,
    val usbStatus: R1USBStatus? = null,
    val wifiCredentials: R1WifiCredentials? = null,
    val remoteFiles: List<R1RemoteFile> = emptyList(),
    val isLoadingFiles: Boolean = false,
    val isDeviceRecording: Boolean = false,
    val statusConfirmed: Boolean = false,
    val downloadingSessionId: Int? = null,
    val downloadReceived: Int = 0,
    val downloadTotal: Int = 0,
    val downloadSpeedKBps: Double = 0.0,
    val statusBanner: String? = null,
    val logs: List<R1LogEntry> = emptyList(),
    val rawToken: String = R1Constants.DEFAULT_RAW_TOKEN,
    val useDirectTokenBytes: Boolean = false,
    val scanAllDevices: Boolean = false,
    val savedAddress: String = "",
) {
    val isReady: Boolean get() = phase == R1ConnectionPhase.READY
}

@SuppressLint("MissingPermission")
class R1BluetoothManager(
    private val context: Context,
    private val audioStorage: AudioPlayerManager,
) {
    private val prefs = context.getSharedPreferences("r1note_ble", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun loadOrInitializeRawToken(): String {
        val saved = prefs.getString("raw_token", null)?.trim()
        if (!saved.isNullOrEmpty()) return saved
        val hasExistingDevice = !prefs.getString("saved_address", "").isNullOrEmpty()
        val initial = if (hasExistingDevice) R1Constants.DEFAULT_RAW_TOKEN else R1Protocol.generateRandomToken()
        prefs.edit().putString("raw_token", initial).apply()
        return initial
    }

    private val _state = MutableStateFlow(
        BleUiState(
            rawToken = loadOrInitializeRawToken(),
            useDirectTokenBytes = prefs.getBoolean("direct_token", false),
            scanAllDevices = prefs.getBoolean("scan_all", false),
            savedAddress = prefs.getString("saved_address", "") ?: "",
        )
    )
    val state: StateFlow<BleUiState> = _state.asStateFlow()

    var onFileSaved: ((File) -> Unit)? = null

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var scanning = false

    private var cccdDeferred: CompletableDeferred<Boolean>? = null
    private var mtuDeferred: CompletableDeferred<Int>? = null
    private var writeDeferred: CompletableDeferred<Int>? = null
    private val sendMutex = Mutex()

    private val cmdBuffer = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
    private data class Waiter(val targetCmd: Int?, val deferred: CompletableDeferred<Unit>)
    private val waiters = CopyOnWriteArrayList<Waiter>()

    // 下载状态
    @Volatile private var downloadCancelled = false
    @Volatile var lastDownloadCancelled = false
        private set
    private var activeDlSessionId: Int? = null
    private var activeDlBuffer: ByteArray? = null
    private var activeDlCovered: BooleanArray? = null
    @Volatile private var activeDlUniqueCount = 0
    @Volatile private var activeDlLastPacketMs = 0L

    fun log(msg: String, level: R1LogEntry.Level = R1LogEntry.Level.INFO) {
        _state.update { s ->
            val next = (s.logs + R1LogEntry(message = msg, level = level)).takeLast(300)
            s.copy(logs = next)
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    fun updateRawToken(token: String) {
        prefs.edit().putString("raw_token", token).apply()
        _state.update { it.copy(rawToken = token) }
    }

    fun updateDirectToken(direct: Boolean) {
        prefs.edit().putBoolean("direct_token", direct).apply()
        _state.update { it.copy(useDirectTokenBytes = direct) }
    }

    fun updateScanAll(scanAll: Boolean) {
        prefs.edit().putBoolean("scan_all", scanAll).apply()
        _state.update { it.copy(scanAllDevices = scanAll) }
    }

    fun forgetSavedDevice() {
        prefs.edit().remove("saved_address").apply()
        _state.update { it.copy(savedAddress = "") }
    }

    fun refreshBluetoothEnabled(): Boolean {
        val enabled = bluetoothAdapter?.isEnabled == true
        _state.update { it.copy(isBluetoothEnabled = enabled) }
        return enabled
    }

    fun connectToSavedOrAutoScan() {
        if (!refreshBluetoothEnabled()) {
            log("系统蓝牙未开启，请先打开蓝牙", R1LogEntry.Level.WARNING)
            return
        }
        val saved = _state.value.savedAddress
        if (saved.isNotEmpty()) {
            val dev = runCatching { bluetoothAdapter?.getRemoteDevice(saved) }.getOrNull()
            if (dev != null) {
                log("命中上次连接的录音卡缓存：$saved")
                connectDevice(dev)
                return
            }
        }
        startScan(autoConnectFirst = true)
    }

    private var autoConnectOnScan = false
    private var activeScanCallback: ScanCallback? = null

    fun startScan(autoConnectFirst: Boolean = false) {
        if (!refreshBluetoothEnabled()) {
            log("系统蓝牙未开启", R1LogEntry.Level.WARNING)
            return
        }
        stopScan()
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        if (scanner == null) {
            log("当前设备无法获取 BLE 扫描器", R1LogEntry.Level.ERROR)
            return
        }
        autoConnectOnScan = autoConnectFirst
        _state.update {
            it.copy(
                phase = R1ConnectionPhase.SCANNING,
                errorDetail = null,
                discoveredDevices = emptyList(),
            )
        }
        log("开始扫描附近 HaiEasy R1 录音卡...")

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val name = result.scanRecord?.deviceName ?: dev.name ?: ""
                val uuids = result.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()
                val mfgData = result.scanRecord?.manufacturerSpecificData
                val hasMfg = mfgData != null && (mfgData.get(0xF360) != null || mfgData.get(0x60F3) != null)
                val matched = R1Constants.VALID_PREFIXES.any { name.startsWith(it, ignoreCase = true) } ||
                    uuids.contains(R1Constants.SERVICE_UUID) || hasMfg

                if (!matched && !_state.value.scanAllDevices) return

                val item = R1DiscoveredDevice(
                    address = dev.address,
                    name = name.ifEmpty { "未命名 (${dev.address.takeLast(5)})" },
                    rssi = result.rssi,
                    matched = matched,
                    device = dev,
                )

                _state.update { s ->
                    val list = s.discoveredDevices.toMutableList()
                    val idx = list.indexOfFirst { it.address == item.address }
                    if (idx >= 0) list[idx] = item else list.add(item)
                    list.sortWith(compareByDescending<R1DiscoveredDevice> { it.matched }.thenByDescending { it.rssi })
                    s.copy(discoveredDevices = list)
                }

                if (autoConnectOnScan && matched) {
                    autoConnectOnScan = false
                    stopScan()
                    connectDevice(dev)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                log("BLE 扫描失败 (code=$errorCode)", R1LogEntry.Level.ERROR)
                _state.update { it.copy(phase = R1ConnectionPhase.FAILED, errorDetail = "扫描失败($errorCode)") }
            }
        }
        activeScanCallback = cb
        scanning = true
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, cb)

        scope.launch {
            delay(10_000)
            if (scanning && _state.value.phase == R1ConnectionPhase.SCANNING) {
                stopScan()
                _state.update { it.copy(phase = R1ConnectionPhase.IDLE) }
                log("扫描结束，共发现 ${_state.value.discoveredDevices.size} 台设备")
            }
        }
    }

    fun stopScan() {
        if (!scanning) return
        scanning = false
        activeScanCallback?.let { cb ->
            runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(cb) }
        }
        activeScanCallback = null
    }

    fun connectDevice(device: BluetoothDevice) {
        stopScan()
        disconnectInternal(keepDiscovery = true)

        val devName = device.name ?: "Haieasy R1"
        _state.update {
            it.copy(
                phase = R1ConnectionPhase.CONNECTING,
                errorDetail = null,
                connectedName = devName,
                connectedAddress = device.address,
                hasActiveLink = true,
            )
        }
        log("正在连接 $devName (${device.address})...")

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (g !== gatt) return
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    _state.update { it.copy(phase = R1ConnectionPhase.DISCOVERING, hasActiveLink = true) }
                    log("底层 BLE 已连接，正在协商 MTU 并发现服务...")
                    scope.launch {
                        runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                        mtuDeferred = CompletableDeferred()
                        g.requestMtu(512)
                        val mtu = withTimeoutOrNull(2000) { mtuDeferred?.await() } ?: 23
                        log("MTU 协商结果：$mtu 字节")
                        delay(150)
                        g.discoverServices()
                    }
                } else {
                    log("蓝牙连接已断开 (status=$status, state=$newState)", R1LogEntry.Level.WARNING)
                    resetSession(keepDiscovery = true)
                    _state.update { it.copy(phase = R1ConnectionPhase.IDLE) }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                mtuDeferred?.complete(mtu)
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (g !== gatt) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    log("发现 GATT 服务失败 (status=$status)", R1LogEntry.Level.ERROR)
                    _state.update { it.copy(phase = R1ConnectionPhase.FAILED, errorDetail = "服务发现失败") }
                    return
                }
                val svc = g.getService(R1Constants.SERVICE_UUID)
                writeChar = svc?.getCharacteristic(R1Constants.WRITE_UUID)
                notifyChar = svc?.getCharacteristic(R1Constants.NOTIFY_UUID)
                if (writeChar == null || notifyChar == null) {
                    log("未找到 R1 业务特征 (1910 / 2bb1 / 2bb0)", R1LogEntry.Level.ERROR)
                    _state.update { it.copy(phase = R1ConnectionPhase.FAILED, errorDetail = "缺少 R1 特征") }
                    return
                }
                log("GATT 特征已就绪，开启 2BB0 通知通道...")
                scope.launch { performHandshake(g) }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                cccdDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onCharacteristicWrite(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) {
                writeDeferred?.complete(status)
            }

            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    val data = characteristic.value ?: return
                    handleIncomingBleData(data)
                }
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                handleIncomingBleData(value)
            }
        }

        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        disconnectInternal(keepDiscovery = true)
        _state.update { it.copy(phase = R1ConnectionPhase.IDLE) }
        log("已主动断开蓝牙连接")
    }

    private fun disconnectInternal(keepDiscovery: Boolean) {
        gatt?.let { g ->
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        gatt = null
        resetSession(keepDiscovery)
    }

    private fun resetSession(keepDiscovery: Boolean) {
        writeChar = null
        notifyChar = null
        activeDlSessionId = null
        activeDlBuffer = null
        activeDlCovered = null
        cccdDeferred?.complete(false)
        cccdDeferred = null
        writeDeferred?.complete(-1)
        writeDeferred = null
        waiters.forEach { it.deferred.complete(Unit) }
        waiters.clear()
        _state.update { s ->
            s.copy(
                hasActiveLink = false,
                ssnInfo = null,
                batteryPercent = null,
                storageSpace = null,
                usbStatus = null,
                wifiCredentials = null,
                remoteFiles = emptyList(),
                isLoadingFiles = false,
                isDeviceRecording = false,
                statusConfirmed = false,
                downloadingSessionId = null,
                discoveredDevices = if (keepDiscovery) s.discoveredDevices else emptyList(),
            )
        }
    }

    private fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(c, true)) return false
        val desc = c.getDescriptor(R1Constants.CCCD_UUID) ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0
        } else {
            @Suppress("DEPRECATION")
            desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(desc)
        }
    }

    /** 硬件强制要求：2BB1 必须使用 WRITE_TYPE_NO_RESPONSE */
    private fun writeNoResponse(data: ByteArray): Int {
        val g = gatt ?: return -1
        val wc = writeChar ?: return -2
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(wc, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        } else {
            @Suppress("DEPRECATION")
            wc.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            wc.value = data
            @Suppress("DEPRECATION")
            if (g.writeCharacteristic(wc)) 0 else 201
        }
    }

    /** 带 BUSY(201) 自动退避重试与 onCharacteristicWrite 同步的安全写入，避免 Android GATT 并发写被静默丢弃 */
    private suspend fun writeNoResponseReliable(data: ByteArray): Boolean {
        var lastCode = -1
        for (attempt in 1..4) {
            val wd = CompletableDeferred<Int>()
            writeDeferred = wd
            val rc = writeNoResponse(data)
            lastCode = rc
            if (rc == 0) {
                withTimeoutOrNull(250) { wd.await() }
                writeDeferred = null
                return true
            }
            writeDeferred = null
            if (attempt < 4) delay(100L * attempt)
        }
        log("⚠️ BLE 写入特征 2BB1 失败 (code=$lastCode, hex=${R1Protocol.toHex(data, 12)})", R1LogEntry.Level.WARNING)
        return false
    }

    private suspend fun sendAndCollect(
        packet: ByteArray,
        waitForCmd: Int?,
        timeoutMs: Long,
    ): List<Pair<Int, ByteArray>> = sendMutex.withLock {
        cmdBuffer.clear()
        val deferred = CompletableDeferred<Unit>()
        val waiter = Waiter(waitForCmd, deferred)
        waiters.add(waiter)
        val ok = writeNoResponseReliable(packet)
        if (ok) {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        }
        waiters.remove(waiter)
        delay(80)
        cmdBuffer.toList()
    }

    private suspend fun performHandshake(g: BluetoothGatt) {
        _state.update { it.copy(phase = R1ConnectionPhase.HANDSHAKING) }
        val nc = notifyChar ?: return
        cccdDeferred = CompletableDeferred()
        if (enableNotify(g, nc)) {
            withTimeoutOrNull(3000) { cccdDeferred?.await() }
        }
        delay(150)

        // Step 1: 读取 SSN
        log("-> 发送 HANDSHAKE Step1 (读 SSN): 01 01 00 02 01 00")
        val ssnFrames = sendAndCollect(R1Protocol.buildHandshakeStep1(), R1Constants.CMD_SSN, 4000)
        val ssnPayload = ssnFrames.firstOrNull { it.first == R1Constants.CMD_SSN }?.second
        val ssn = ssnPayload?.let { R1Protocol.parseSSN(it) }
        if (ssn == null) {
            log("握手失败：未收到 SSN 回包", R1LogEntry.Level.ERROR)
            _state.update { it.copy(phase = R1ConnectionPhase.FAILED, errorDetail = "未收到 SSN 回包") }
            return
        }
        val pc = R1Protocol.calcProductCode(ssn.deviceName)
        _state.update { it.copy(ssnInfo = ssn) }
        log("<- SSN: fw=${ssn.versionFlag}${ssn.firmwareVersion}, isBind=${ssn.isBind}, productCode=$pc")

        // Step 2: Token 鉴权
        val s = _state.value
        val step2 = R1Protocol.buildHandshakeStep2(s.rawToken, ssn.deviceName, s.useDirectTokenBytes)
        log("-> 发送 HANDSHAKE Step2 (Token 鉴权, ${step2.size}B)")
        val hsFrames = sendAndCollect(step2, R1Constants.CMD_HANDSHAKE, 4000)
        val hsPayload = hsFrames.firstOrNull { it.first == R1Constants.CMD_HANDSHAKE }?.second
        val hs = hsPayload?.let { R1Protocol.parseHandshake(it) }
        if (hs == null || !hs.ok) {
            val code = hs?.status ?: -1
            val msg = if (code == 1) {
                "Token 校验失败 (status=1)：请先在「设置」填写原绑定凭证，或确认无重要旧录音后手动解绑"
            } else {
                "握手鉴权失败 (status=$code)"
            }
            log(msg, R1LogEntry.Level.ERROR)
            _state.update { it.copy(phase = R1ConnectionPhase.FAILED, errorDetail = msg, statusBanner = msg) }
            return
        }

        prefs.edit().putString("saved_address", _state.value.connectedAddress).apply()
        val creds = R1Protocol.deriveWifiCredentials(ssn, ssn.deviceName, _state.value.connectedName)
        _state.update {
            it.copy(
                phase = R1ConnectionPhase.READY,
                savedAddress = it.connectedAddress,
                wifiCredentials = creds,
                statusBanner = null,
            )
        }
        log("<- 握手成功！(status=0, tz=${hs.timezone})", R1LogEntry.Level.SUCCESS)

        // 给固件短暂喘息时间，先查 STATUS（不主动在录制中途改写硬件时钟 TIME）
        delay(200)
        refreshDeviceStatus()
        if (_state.value.statusConfirmed && !_state.value.isDeviceRecording) {
            syncTime()
            refreshFileList()
        } else if (_state.value.isDeviceRecording) {
            log("检测到录音卡正在录制中，跳过校时与列表拉取（停止录音后将自动刷新）")
        } else {
            log("⚠️ 未收到设备状态回包，跳过列表拉取以免误判；请点右上角刷新重试", R1LogEntry.Level.WARNING)
            _state.update {
                it.copy(statusBanner = "握手成功但暂未收到设备状态回包（若正在长时间录音或刚重连，请点右上角刷新重试）")
            }
        }
    }

    suspend fun syncTime() {
        if (!_state.value.isReady) return
        val pkt = R1Protocol.buildTimeSync()
        val frames = sendAndCollect(pkt, R1Constants.CMD_TIME, 2000)
        if (frames.any { it.first == R1Constants.CMD_TIME }) {
            log("<- TIME 校时已同步", R1LogEntry.Level.SUCCESS)
        } else {
            log("⚠️ TIME (cmd=4) 校时未收到回包", R1LogEntry.Level.WARNING)
        }
    }

    suspend fun refreshDeviceStatus() {
        if (!_state.value.isReady) return
        var gotStatus = false
        for (attempt in 1..3) {
            if (!_state.value.isReady) return
            if (attempt == 2) {
                // 第 2 次重试前轻发一次心跳包，唤醒可能处于低功耗/长时间录音休眠态的 BLE 任务
                sendAndCollect(R1Protocol.buildHeartbeat(), R1Constants.CMD_HEARTBEAT, 800)
            }
            val statusFrames = sendAndCollect(R1Protocol.buildStatusQuery(), R1Constants.CMD_STATUS, 2200)
            val payload = statusFrames.firstOrNull { it.first == R1Constants.CMD_STATUS }?.second
            if (payload != null) {
                val st = R1Protocol.parseDeviceStatus(payload)
                if (st != null) {
                    gotStatus = true
                    _state.update {
                        it.copy(
                            isDeviceRecording = st.isRecording,
                            statusConfirmed = true,
                            statusBanner = if (it.statusBanner?.contains("暂未收到设备状态") == true) null else it.statusBanner,
                        )
                    }
                    log("<- STATUS state=0x${"%02x".format(st.stateCode)} recording=${st.isRecording} hex=[${R1Protocol.toHex(payload)}]")
                    break
                }
            }
            if (attempt < 3) {
                log("⚠️ STATUS (cmd=3) 第 $attempt 次未收到回包，正在重试...", R1LogEntry.Level.WARNING)
                delay(250)
            }
        }

        if (!gotStatus) {
            _state.update { it.copy(statusConfirmed = false) }
            log("⚠️ STATUS (cmd=3) 连续 3 次未收到回包（设备可能处于长时间录音或蓝牙繁忙）", R1LogEntry.Level.WARNING)
        }

        for (attempt in 1..2) {
            if (!_state.value.isReady) return
            val battFrames = sendAndCollect(R1Protocol.buildBatteryQuery(), R1Constants.CMD_BATTERY, 2000)
            val batt = battFrames.firstOrNull { it.first == R1Constants.CMD_BATTERY }?.second?.let { R1Protocol.parseBattery(it) }
            if (batt != null) {
                _state.update { it.copy(batteryPercent = batt) }
                break
            }
            if (attempt < 2) delay(150)
        }

        if (_state.value.statusConfirmed && !_state.value.isDeviceRecording) {
            val spaceFrames = sendAndCollect(R1Protocol.buildSystemSpaceQuery(), R1Constants.CMD_SYSTEM_SPACE, 2500)
            spaceFrames.firstOrNull { it.first == R1Constants.CMD_SYSTEM_SPACE }?.second?.let { payload ->
                R1Protocol.parseSystemSpace(payload)?.let { space ->
                    _state.update { it.copy(storageSpace = space) }
                }
            }
        }

        val cur = _state.value
        val stateLabel = when {
            cur.isDeviceRecording -> "录音中"
            cur.statusConfirmed -> "空闲"
            else -> "状态未知（未收到 STATUS 回包）"
        }
        val battStr = cur.batteryPercent?.let { "$it%" } ?: "未知"
        val spaceStr = cur.storageSpace?.let {
            "${R1Formatters.formatBytes(it.usedBytes)} / ${R1Formatters.formatBytes(it.totalBytes)}"
        } ?: if (cur.isDeviceRecording) "录制中暂不可读" else "未知"
        log("设备状态：$stateLabel，电量 $battStr，存储 $spaceStr")
    }

    suspend fun refreshFileList() {
        if (!_state.value.isReady) return
        _state.update { it.copy(isLoadingFiles = true) }
        try {
            val bySid = linkedMapOf<Int, R1RemoteFile>()
            var nextStart = 0
            var expectedTotal: Int? = null
            var receivedAnyListPage = false
            var receivedRawListFrame = false

            for (round in 0 until 16) {
                val frames = sendAndCollect(R1Protocol.buildSessionList(start = nextStart, single = 0), R1Constants.CMD_SESSION_LIST, 3000)
                val listFrames = frames.filter { it.first == R1Constants.CMD_SESSION_LIST }
                if (listFrames.isNotEmpty()) receivedRawListFrame = true
                val pages = listFrames.mapNotNull { R1Protocol.parseSessionList(it.second) }
                if (pages.isEmpty()) break
                receivedAnyListPage = true

                var added = 0
                for (page in pages) {
                    expectedTotal = page.totals
                    for (item in page.items) {
                        if (!bySid.containsKey(item.sessionId)) added++
                        bySid[item.sessionId] = item
                    }
                }
                val total = expectedTotal ?: break
                if (bySid.size >= total || total == 0) break

                delay(700)
                cmdBuffer.filter { it.first == R1Constants.CMD_SESSION_LIST }.forEach { (_, p) ->
                    R1Protocol.parseSessionList(p)?.items?.forEach { bySid[it.sessionId] = it }
                }
                if (bySid.size >= total || added == 0) break
                nextStart = bySid.size
            }

            if (!receivedAnyListPage) {
                if ((_state.value.isDeviceRecording || !_state.value.statusConfirmed) && !receivedRawListFrame) {
                    log("⚠️ SESSION_LIST 未收到回包（设备可能正在录音或通信繁忙），保留当前缓存列表", R1LogEntry.Level.WARNING)
                    return
                }
                _state.update { it.copy(remoteFiles = emptyList()) }
                log("读取到 0 个录音文件")
                return
            }

            val sorted = bySid.values.sortedByDescending { it.sessionId }
            _state.update { it.copy(remoteFiles = sorted) }
            log("读取到 ${sorted.size} 个录音文件" + (expectedTotal?.let { "（设备总计 $it）" } ?: ""))
        } finally {
            _state.update { it.copy(isLoadingFiles = false) }
        }
    }

    suspend fun startRemoteRecording() {
        if (!_state.value.isReady) return
        if (_state.value.usbStatus?.isEnabled == true) {
            setUSBMode(false)
        }
        syncTime()
        log("-> 发送开始录音 (cmd=20)")
        val frames = sendAndCollect(R1Protocol.buildRecordingStart(), R1Constants.CMD_RECORDING_START_FROM_DEVICE, 3000)
        if (frames.any { it.first == R1Constants.CMD_RECORDING_START_FROM_DEVICE }) {
            _state.update { it.copy(isDeviceRecording = true) }
            log("<- 录音已开始", R1LogEntry.Level.SUCCESS)
        } else {
            log("未收到开始录音回包", R1LogEntry.Level.WARNING)
        }
    }

    suspend fun stopRemoteRecording() {
        if (!_state.value.isReady) return
        log("-> 发送结束录音 (cmd=23)")
        sendAndCollect(R1Protocol.buildRecordingEnd(), R1Constants.CMD_RECORDING_END, 3500)
        _state.update { it.copy(isDeviceRecording = false) }
        log("<- 录音已结束，正在刷新列表...", R1LogEntry.Level.SUCCESS)
        delay(700)
        refreshDeviceStatus()
        refreshFileList()
    }

    suspend fun setUSBMode(enable: Boolean) {
        if (!_state.value.isReady) return
        log("-> 发送 ENABLE_USB=${if (enable) 1 else 0}")
        val frames = sendAndCollect(R1Protocol.buildEnableUSB(enable), R1Constants.CMD_ENABLE_USB, 3500)
        val payload = frames.firstOrNull { it.first == R1Constants.CMD_ENABLE_USB }?.second
        val usb = payload?.let { R1Protocol.parseEnableUSB(it) }
        if (usb != null) {
            _state.update {
                it.copy(
                    usbStatus = usb,
                    statusBanner = if (usb.isEnabled) "U 盘模式已开启，期间无法录音" else null,
                )
            }
            log(if (usb.isEnabled) "<- U 盘模式已开启" else "<- U 盘模式已关闭", R1LogEntry.Level.SUCCESS)
        }
    }

    suspend fun openWifiHotspot(): R1WifiCredentials? {
        if (!_state.value.isReady) return null
        log("-> 发送 WIFI_OPEN (01 0A 00) 开启设备热点...")
        val frames = sendAndCollect(R1Protocol.buildWifiOpen(), R1Constants.CMD_WIFI_OPEN, 5000)
        val status = frames.firstOrNull { it.first == R1Constants.CMD_WIFI_OPEN }?.second?.firstOrNull()?.toInt()
        if (status == null) {
            log("未收到 WIFI_OPEN 回包", R1LogEntry.Level.WARNING)
            return null
        }
        val creds = R1Protocol.deriveWifiCredentials(
            _state.value.ssnInfo,
            _state.value.ssnInfo?.deviceName ?: "",
            _state.value.connectedName,
        )
        _state.update { it.copy(wifiCredentials = creds) }
        log("<- 热点已开启！SSID=${creds.ssid} (status=$status)", R1LogEntry.Level.SUCCESS)
        return creds
    }

    fun removeCachedRemoteFiles(sessionIds: Set<Int>) {
        if (sessionIds.isEmpty()) return
        _state.update { s -> s.copy(remoteFiles = s.remoteFiles.filterNot { it.sessionId in sessionIds }) }
    }

    private suspend fun sendDeleteSingle(file: R1RemoteFile): Boolean {
        log("-> 删除设备录音 session=${file.sessionId}")
        val frames = sendAndCollect(R1Protocol.buildDeleteRecording(file.sessionId), R1Constants.CMD_RECEIVE_FILE_DELETE, 3500)
        val ok = frames.any { it.first == R1Constants.CMD_RECEIVE_FILE_DELETE }
        if (ok) {
            log("<- 删除已确认 (session=${file.sessionId})", R1LogEntry.Level.SUCCESS)
            _state.update { s -> s.copy(remoteFiles = s.remoteFiles.filterNot { it.sessionId == file.sessionId }) }
        } else {
            log("未收到删除确认 (session=${file.sessionId})，稍后刷新核对", R1LogEntry.Level.WARNING)
        }
        return ok
    }

    suspend fun deleteRemoteFile(file: R1RemoteFile) {
        if (!_state.value.isReady) return
        sendDeleteSingle(file)
        delay(200)
        refreshDeviceStatus()
        refreshFileList()
    }

    suspend fun deleteRemoteFiles(files: List<R1RemoteFile>, onProgress: (Int, Int) -> Unit = { _, _ -> }): Int {
        if (!_state.value.isReady || files.isEmpty()) return 0
        var deleted = 0
        files.forEachIndexed { idx, file ->
            if (!_state.value.isReady) return@forEachIndexed
            onProgress(idx + 1, files.size)
            if (sendDeleteSingle(file)) deleted++
            if (idx + 1 < files.size) delay(180)
        }
        delay(250)
        refreshDeviceStatus()
        refreshFileList()
        return deleted
    }

    /** 高危手动排障：发送强制解绑 UNBIND (01 05 00 01) */
    suspend fun manualForceUnbind() {
        if (gatt == null || writeChar == null) {
            _state.update { it.copy(statusBanner = "请先连接录音卡再执行解绑") }
            return
        }
        log("⚠️ 发送强制解绑 UNBIND (01 05 00 01)...", R1LogEntry.Level.WARNING)
        writeNoResponseReliable(R1Protocol.buildUnbind())
        _state.update { it.copy(statusBanner = "已发送 UNBIND，设备将自动断开，请 2 秒后重新连接") }
        delay(1500)
        disconnect()
    }

    // MARK: - BLE 9000B 分片下载

    suspend fun downloadFile(file: R1RemoteFile): File? {
        if (!_state.value.isReady || file.fileSize <= 0L) return null
        val total = file.fileSize.toInt()
        downloadCancelled = false
        lastDownloadCancelled = false
        activeDlSessionId = file.sessionId
        activeDlBuffer = ByteArray(total)
        activeDlCovered = BooleanArray(total)
        activeDlUniqueCount = 0
        activeDlLastPacketMs = System.currentTimeMillis()
        val startedMs = System.currentTimeMillis()

        _state.update {
            it.copy(
                downloadingSessionId = file.sessionId,
                downloadReceived = 0,
                downloadTotal = total,
                downloadSpeedKBps = 0.0,
            )
        }
        log("BLE 开始下载 ${file.shortTitle} (${R1Formatters.formatBytes(file.fileSize)})...")

        fun isCovered(start: Int, end: Int): Boolean {
            val cov = activeDlCovered ?: return false
            for (i in start until minOf(end, cov.size)) {
                if (!cov[i]) return false
            }
            return true
        }

        var pos = 0
        try {
            while (pos < total && !downloadCancelled) {
                val end = minOf(pos + R1Constants.DOWNLOAD_CHUNK_SIZE, total)
                if (isCovered(pos, end)) {
                    pos = end
                    continue
                }
                var attempt = 0
                while (attempt < 2 && !isCovered(pos, end) && !downloadCancelled) {
                    attempt++
                    activeDlLastPacketMs = System.currentTimeMillis()
                    writeNoResponseReliable(R1Protocol.buildFileHeader(file.sessionId, pos, end))
                    val deadline = System.currentTimeMillis() + 10_000L
                    while (!downloadCancelled && System.currentTimeMillis() < deadline) {
                        delay(60)
                        val rx = activeDlUniqueCount
                        val dtSec = maxOf(0.1, (System.currentTimeMillis() - startedMs) / 1000.0)
                        _state.update {
                            it.copy(downloadReceived = rx, downloadSpeedKBps = rx / dtSec / 1024.0)
                        }
                        if (isCovered(pos, end)) break
                        if (System.currentTimeMillis() - activeDlLastPacketMs > 2500L) break
                    }
                }
                pos = end
            }

            if (downloadCancelled) {
                writeNoResponseReliable(R1Protocol.buildStopTransfer())
                log("BLE 下载已取消", R1LogEntry.Level.WARNING)
                return null
            }

            val rawData = activeDlBuffer ?: return null
            val missing = total - activeDlUniqueCount
            val elapsed = maxOf(0.1, (System.currentTimeMillis() - startedMs) / 1000.0)
            val speed = total / elapsed / 1024.0
            val saved = audioStorage.saveRecordingData(rawData, file.suggestedFilenameBase)
            log(
                String.format(Locale.US, "BLE 下载完成：%s (%.1fs, %.1f KB/s, 缺失 %dB)", saved.name, elapsed, speed, missing),
                if (missing == 0) R1LogEntry.Level.SUCCESS else R1LogEntry.Level.WARNING,
            )
            onFileSaved?.invoke(saved)
            return saved
        } finally {
            activeDlSessionId = null
            activeDlBuffer = null
            activeDlCovered = null
            _state.update { it.copy(downloadingSessionId = null) }
        }
    }

    fun cancelDownload() {
        downloadCancelled = true
        lastDownloadCancelled = true
    }

    private fun handleIncomingBleData(raw: ByteArray) {
        if (raw.isEmpty()) return
        val channel = raw[0].toInt() and 0xFF
        if (channel == 0x02 && raw.size >= 11) {
            val sid = R1Protocol.readInt32LE(raw, 1)
            val offset = R1Protocol.readInt32LE(raw, 5)
            val payloadLen = R1Protocol.readUInt16LE(raw, 9)
            val buf = activeDlBuffer ?: return
            val cov = activeDlCovered ?: return
            if (sid != activeDlSessionId || offset < 0) return
            val avail = minOf(payloadLen, raw.size - 11, buf.size - offset)
            if (avail > 0) {
                System.arraycopy(raw, 11, buf, offset, avail)
                var newlyAdded = 0
                for (i in 0 until avail) {
                    if (!cov[offset + i]) {
                        cov[offset + i] = true
                        newlyAdded++
                    }
                }
                activeDlUniqueCount += newlyAdded
                activeDlLastPacketMs = System.currentTimeMillis()
            }
            return
        }

        if (channel == 0x01 && raw.size >= 3) {
            val cmdId = R1Protocol.readUInt16LE(raw, 1)
            val payload = if (raw.size > 3) raw.copyOfRange(3, raw.size) else ByteArray(0)
            cmdBuffer.add(cmdId to payload)

            when (cmdId) {
                R1Constants.CMD_BATTERY -> {
                    R1Protocol.parseBattery(payload)?.let { batt ->
                        _state.update { it.copy(batteryPercent = batt) }
                    }
                }
                R1Constants.CMD_RECORDING_START_FROM_DEVICE -> {
                    _state.update { it.copy(isDeviceRecording = true, statusConfirmed = true) }
                    log("<- 设备推送开始录音 (cmd=24)")
                }
                R1Constants.CMD_RECORDING_END, R1Constants.CMD_FILE_DELETE_OR_STOP_REC -> {
                    _state.update { it.copy(isDeviceRecording = false, statusConfirmed = true) }
                    log("<- 设备推送停止录音 (cmd=$cmdId)", R1LogEntry.Level.SUCCESS)
                    if (waiters.isEmpty()) {
                        scope.launch {
                            delay(700)
                            refreshDeviceStatus()
                            refreshFileList()
                        }
                    }
                }
                R1Constants.CMD_HANDSHAKE,
                R1Constants.CMD_SSN,
                R1Constants.CMD_STATUS,
                R1Constants.CMD_TIME,
                R1Constants.CMD_SYSTEM_SPACE,
                R1Constants.CMD_SESSION_LIST,
                R1Constants.CMD_RECEIVE_FILE_DELETE,
                R1Constants.CMD_WIFI_OPEN,
                R1Constants.CMD_ENABLE_USB,
                R1Constants.CMD_HEARTBEAT -> Unit
                else -> {
                    log("<- 收到设备指令 cmd=$cmdId len=${payload.size} hex=[${R1Protocol.toHex(payload, 16)}]")
                }
            }

            waiters.firstOrNull { it.targetCmd == null || it.targetCmd == cmdId }?.let { w ->
                waiters.remove(w)
                w.deferred.complete(Unit)
            }
        }
    }
}
