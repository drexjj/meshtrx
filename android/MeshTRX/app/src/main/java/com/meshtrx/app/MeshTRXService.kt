package com.meshtrx.app

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import com.meshtrx.app.model.*

class MeshTRXService : Service() {

    companion object {
        private const val TAG = "MeshTRXService"
        private const val NOTIF_CHANNEL = "meshtrx_service"
        private const val NOTIF_ID = 1
        /** The "Exit" button in the notification: the service keeps the link even after the
         *  window is closed, and there was no other way to stop it except "Force stop" in
         *  the Android settings. */
        const val ACTION_EXIT = "com.meshtrx.app.EXIT"
        // Separate channels for incoming messages: a private one should make a sound,
        // the common chat should arrive silently. One channel can't handle this:
        // in Android importance is set per channel, not per notification.
        private const val NOTIF_CHANNEL_PRIVATE = "meshtrx_msg_private"
        private const val NOTIF_CHANNEL_ALL = "meshtrx_msg_all"
        // Message notifications are numbered from this boundary, so as not to
        // collide with the service's persistent notification (NOTIF_ID = 1).
        private const val NOTIF_MSG_BASE = 1000
        // Notification mode: the settings key and values
        const val NOTIFY_PREF = "notify_mode"
        const val NOTIFY_OFF = 0
        const val NOTIFY_PRIVATE = 1
        const val NOTIFY_ALL = 2
        // How often to remind the device that the app is alive
        private const val KEEPALIVE_INTERVAL_MS = 15_000L
        // Limit of a single transmission; the same value is used in the firmware and in voice
        // message recording, so the rule is the same for all modes
        const val PTT_MAX_SECONDS = 10
        // Receive is amplified twofold by default: with voice from Codec2 at the phone's normal
        // volume nothing can be heard outdoors
        const val DEFAULT_RX_VOLUME = 200
    }

    inner class LocalBinder : Binder() {
        fun getService(): MeshTRXService = this@MeshTRXService
    }

    private val binder = LocalBinder()
    lateinit var bleManager: BleManager
    lateinit var usbLink: UsbLink
    lateinit var headsetPtt: HeadsetPtt
    lateinit var audioEngine: AudioEngine
    lateinit var voxEngine: VoxEngine

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("meshtrx", 0) }
    private var pendingDeviceAddr: String? = null
    private var msgSeq = 0
    private var reconnectAttempts = 0
    private var wasConnected = false  // whether it was connected (for auto-reconnect)

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Log.d(TAG, "Service created")

        createNotificationChannel()
        goForeground()

        bleManager = BleManager(applicationContext)
        usbLink = UsbLink(applicationContext)
        headsetPtt = HeadsetPtt(applicationContext) { handler.post { toggleHeadsetPtt() } }
        bleManager.usbLink = usbLink
        audioEngine = AudioEngine()
        voxEngine = VoxEngine()

        audioEngine.init()
        loadAudioSettings()
        setupCallbacks()
        setupGpsForwarding()
        loadSavedPeers()
        loadRecentCalls()
        loadFileTransfers()
        loadMessages()
        startPeerCleanup()
        registerReceiver(adapterReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        usbLink.start()

        // Load the call sign
        val saved = prefs.getString("my_callsign", null)
        if (!saved.isNullOrEmpty()) {
            ServiceState.callSign.value = saved
        }
    }

    private fun setupCallbacks() {
        bleManager.onConnected = {
            ServiceState.connectionState.postValue(BleState.CONNECTED)
            ServiceState.statusMessage.postValue("Connected")
            audioEngine.startPlayback()
            if (headsetPttEnabled()) handler.post { headsetPtt.enable() }
            bleManager.requestSettings()
            // The radio may have been changed to firmware for another band: we reset the grid
            // and ask again (the BAND_INFO reply comes after the version).
            // Writes without response go one at a time: a command sent right after
            // requestSettings is lost, so — with a pause, and a reply that didn't
            // arrive is re-requested by the keepalive.
            ServiceState.band.postValue(Band.DEFAULT)
            ServiceState.firmwareVersion.postValue("")
            handler.postDelayed({ bleManager.requestFirmwareVersion() }, 700)
            bleManager.scanPeers()      // the peer list should fill up right away
            wasConnected = true
            reconnectAttempts = 0
            handler.removeCallbacks(reconnectRunnable)
            handler.removeCallbacks(keepAliveRunnable)
            handler.postDelayed(keepAliveRunnable, KEEPALIVE_INTERVAL_MS)
            // Send GPS to the ESP32 right on connection
            sendGpsToDevice()
            pendingDeviceAddr?.let { addr ->
                prefs.edit()
                    .putString("last_device_addr", addr)
                    .putString("last_device_name", ServiceState.deviceName.value ?: "")
                    .apply()
            }
            updateNotification("Connected — ${ServiceState.deviceName.value}")
        }

        bleManager.onDisconnected = onDisconnected@{
            // Bluetooth dropped, but the radio is on a cable — there's a link, we don't turn anything off
            if (usbLink.isOpen) return@onDisconnected
            handler.post { headsetPtt.disable() }
            handler.removeCallbacks(keepAliveRunnable)
            ServiceState.connectionState.postValue(BleState.DISCONNECTED)
            ServiceState.statusMessage.postValue("Disconnected")
            audioEngine.stopPlayback()
            if (ServiceState.txMode.value == TxMode.VOX) {
                audioEngine.stopVoxMonitoring()
                voxEngine.reset()
            }
            updateNotification("Disconnected")
            // We reconnect even if the connection has never succeeded in this
            // session: the service lives longer than the screen, and a saved device is
            // the user's explicit choice, not a random find of the scanner.
            val saved = prefs.getString("last_device_addr", null)
            if (wasConnected || (saved != null && isDeviceAuthorized(saved))) {
                scheduleReconnect()
            }
        }

        bleManager.onScanResult = { device, rssi ->
            val current = ServiceState.scanResults.value?.toMutableList() ?: mutableListOf()
            if (current.none { it.device.address == device.address }) {
                current.add(ScanDevice(device, rssi))
                ServiceState.scanResults.postValue(current)
            }
        }

        bleManager.onNeedPin = {
            val addr = pendingDeviceAddr ?: ""
            if (isDeviceAuthorized(addr)) {
                Log.d(TAG, "Device $addr already authorized")
                bleManager.onConnected?.invoke()
            } else {
                Log.d(TAG, "Need PIN for $addr")
                ServiceState.connectionState.postValue(BleState.CONNECTING)
                handler.post { ServiceState.showPinDialog.value = true }
            }
        }

        bleManager.onDataReceived = { data -> handleBleData(data) }

        // The cable takes priority over Bluetooth: since the radio was plugged in with a wire, through it
        // is how we work. We don't ask for a PIN — having the wire in hand already gives access to the radio.
        usbLink.onData = { data -> handleBleData(data) }
        usbLink.onOpened = { board ->
            handler.post {
                stopReconnect()
                if (bleManager.isBleConnected()) bleManager.disconnect()
                pendingDeviceAddr = null      // the radio saved for Bluetooth stays the same
                ServiceState.deviceName.value = board
                ServiceState.viaUsb.value = true
                bleManager.onConnected?.invoke()
            }
        }
        usbLink.onClosed = {
            handler.post {
                ServiceState.viaUsb.value = false
                bleManager.onDisconnected?.invoke()
            }
        }

        audioEngine.onAudioEncoded = { encoded ->
            if (ServiceState.isPttActive.value == true && bleManager.isConnected()) {
                bleManager.sendAudioData(encoded)
            }
        }

        audioEngine.onRmsLevel = { rms ->
            ServiceState.rmsLevel.postValue(rms)
            if (ServiceState.txMode.value == TxMode.VOX) {
                voxEngine.process(rms)
            }
        }

        voxEngine.onTxActivated = {
            Log.d(TAG, "VOX: TX activated")
            ServiceState.isPttActive.postValue(true)
            audioEngine.sendAudio = true
            bleManager.sendPttStart()
            // The speech limit is the same for all modes, so the countdown here
            // is the same too: in voice activation the button isn't held, and without a counter
            // the person won't understand why they stopped being heard.
            startPttLimit()
        }

        voxEngine.onTxDeactivated = {
            Log.d(TAG, "VOX: TX deactivated")
            stopPttLimit()
            ServiceState.isPttActive.postValue(false)
            audioEngine.sendAudio = false
            Thread { Thread.sleep(100); bleManager.sendPttEnd() }.start()
        }

        voxEngine.onStateChanged = { state ->
            ServiceState.voxState.postValue(state)
        }
    }

    // === Public commands (called by fragments via binding) ===

    fun startScan(showPicker: Boolean = false) {
        if (!hasBlePermission()) {
            ServiceState.connectionState.value = BleState.DISCONNECTED
            ServiceState.statusMessage.value = "No Bluetooth access — allow it in the phone settings"
            return
        }
        ServiceState.scanResults.value = emptyList()
        ServiceState.connectionState.value = BleState.SCANNING
        if (showPicker) {
            ServiceState.showDevicePicker.value = true
        }
        bleManager.startScan()
    }

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        ServiceState.connectionState.postValue(BleState.CONNECTING)
        ServiceState.deviceName.postValue(device.name ?: "MeshTRX")
        pendingDeviceAddr = device.address
        bleManager.connect(device)
    }

    fun disconnect() {
        stopReconnect()
        usbLink.close()
        if (ServiceState.txMode.value == TxMode.VOX) {
            audioEngine.stopVoxMonitoring()
            voxEngine.reset()
        }
        bleManager.disconnect()
        ServiceState.connectionState.postValue(BleState.DISCONNECTED)
    }

    fun forgetAndScan() {
        disconnect()
        // We forget the device, not the app's whole life. Previously there was a
        // clear() here: together with the node address, the conversations, file history,
        // peer list, call sign and audio settings disappeared — although the person in the menu
        // only chose "New device".
        val editor = prefs.edit()
            .remove("last_device_addr")
            .remove("last_device_name")
        prefs.all.keys.filter { it.startsWith("auth_") }.forEach { editor.remove(it) }
        editor.apply()
        ServiceState.deviceName.value = ""
        startScan(showPicker = true)
    }

    // Bluetooth was turned off in the notification shade. The stack is often silent about the disconnect, and
    // the app kept showing "connected" or an eternal "connecting"
    // until the person pressed "cancel" themselves. So we watch the adapter ourselves:
    // turned off — no connection; turned on — reconnect to our radio.
    private val adapterReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    Log.d(TAG, "Bluetooth is off")
                    handler.removeCallbacks(reconnectRunnable)
                    bleManager.dropLink("Bluetooth is off")
                    // The radio is on a cable: it doesn't need Bluetooth, we don't touch the link
                    if (!usbLink.isOpen) {
                        // If there was no connection, dropLink stays silent — we set the status ourselves
                        ServiceState.connectionState.postValue(BleState.DISCONNECTED)
                        ServiceState.statusMessage.postValue("Bluetooth is off")
                    }
                }
                BluetoothAdapter.STATE_ON -> {
                    Log.d(TAG, "Bluetooth is on, reconnecting")
                    reconnectAttempts = 0
                    handler.removeCallbacks(reconnectRunnable)
                    handler.postDelayed(reconnectRunnable, 1500) // the stack needs to come up
                }
            }
        }
    }

    // The device frees the slot from a silent client: otherwise an abandoned
    // connection makes the radio invisible to everyone else. The app may
    // just listen to the air for hours, so we periodically remind it about ourselves.
    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (ServiceState.connectionState.value == BleState.CONNECTED) {
                // The write failed — there's actually no connection, although nobody
                // reported a disconnect. We don't pretend everything is fine.
                if (!bleManager.requestSettings() && !bleManager.isConnected()) {
                    bleManager.dropLink("keepalive was not sent")
                }
                // The version and the frequency grid come together; until they arrive — we ask.
                // Firmware before 4.4.22 will never answer, that's harmless.
                if (ServiceState.firmwareVersion.value.isNullOrEmpty()) {
                    handler.postDelayed({ bleManager.requestFirmwareVersion() }, 700)
                }
            }
            handler.postDelayed(this, KEEPALIVE_INTERVAL_MS)
        }
    }

    private val reconnectRunnable = Runnable { autoConnect() }

    private fun scheduleReconnect() {
        // We never stop the attempts: previously after ten failures the service
        // went silent forever, and the radio stayed "dead" until a manual
        // reconnect — even when the device showed up nearby again.
        // The user stops reconnecting themselves (stopReconnect).
        reconnectAttempts++
        // A growing delay capped at a minute: often at first, rarely later
        val delaySec = when {
            reconnectAttempts <= 1 -> 3L
            reconnectAttempts <= 2 -> 5L
            reconnectAttempts <= 3 -> 7L
            reconnectAttempts <= 6 -> 10L
            reconnectAttempts <= 10 -> 20L
            reconnectAttempts <= 20 -> 30L
            else -> 60L
        }
        Log.d(TAG, "Reconnect #$reconnectAttempts in ${delaySec}s")
        ServiceState.statusMessage.postValue("Reconnecting #$reconnectAttempts in ${delaySec}s...")
        if (reconnectAttempts > 3) updateNotification("No link, reconnecting...")
        handler.removeCallbacks(reconnectRunnable)
        handler.postDelayed(reconnectRunnable, delaySec * 1000)
    }

    fun stopReconnect() {
        handler.removeCallbacks(reconnectRunnable)
        reconnectAttempts = 0
        wasConnected = false
    }

    @SuppressLint("MissingPermission")
    fun autoConnect() {
        // The microphone may have been allowed after the service started — add the
        // "microphone" type to it while the window is open: from the background Android 14 won't allow it
        if (inForeground && !foregroundMic) goForeground()
        // The window opened — check the cable: the radio may have been plugged in while
        // the app was minimized, and then the notification about it bypassed the service
        usbLink.probe()
        if (usbLink.isOpen) return
        if (!hasBlePermission()) return
        val addr = prefs.getString("last_device_addr", null) ?: return
        val name = prefs.getString("last_device_name", "") ?: ""
        if (!isDeviceAuthorized(addr)) return
        if (ServiceState.connectionState.value != BleState.DISCONNECTED) return
        if (!bleManager.isAdapterOn()) {
            // Trying is pointless; turning the adapter on will wake us up by itself
            ServiceState.statusMessage.postValue("Bluetooth is off")
            return
        }

        Log.d(TAG, "Auto-connecting to $name ($addr)")
        ServiceState.deviceName.postValue(name)
        ServiceState.connectionState.postValue(BleState.CONNECTING)
        ServiceState.statusMessage.postValue("Connecting to $name...")
        pendingDeviceAddr = addr

        val adapter = (applicationContext.getSystemService(Context.BLUETOOTH_SERVICE)
                as android.bluetooth.BluetoothManager).adapter
        val device = adapter?.getRemoteDevice(addr)
        if (device == null) {
            // Previously there was a silent return after CONNECTING here — the status got stuck,
            // and the next attempt waited for DISCONNECTED and never started.
            ServiceState.connectionState.postValue(BleState.DISCONNECTED)
            return
        }
        bleManager.connect(device)
    }

    fun submitPin(pin: Int) {
        bleManager.sendPinCheck(pin)
    }

    // Speech is time-limited: in half-duplex the speaker occupies the whole channel,
    // and while they hold the button, the others can't even answer.
    private val pttLimitRunnable = Runnable {
        if (ServiceState.isPttActive.value != true) return@Runnable
        ServiceState.statusMessage.postValue(
            "Reached the $PTT_MAX_SECONDS s limit — transmission ended")
        if (ServiceState.txMode.value == TxMode.VOX) {
            // In voice activation there's no button: we stop the transmission ourselves and reset
            // the engine, otherwise it will keep thinking the person is still talking.
            stopPttLimit()
            voxEngine.reset()
            ServiceState.isPttActive.postValue(false)
            audioEngine.sendAudio = false
            Thread { Thread.sleep(100); bleManager.sendPttEnd() }.start()
        } else {
            pttUp()
        }
    }

    /** Start the speech countdown: both for holding the button and for voice activation. */
    private fun startPttLimit() {
        ServiceState.pttSecondsLeft.postValue(PTT_MAX_SECONDS)
        handler.removeCallbacks(pttLimitRunnable)
        handler.removeCallbacks(pttTickRunnable)
        handler.postDelayed(pttLimitRunnable, PTT_MAX_SECONDS * 1000L)
        handler.postDelayed(pttTickRunnable, 1000L)
    }

    private fun stopPttLimit() {
        handler.removeCallbacks(pttLimitRunnable)
        handler.removeCallbacks(pttTickRunnable)
        ServiceState.pttSecondsLeft.postValue(null)
    }

    fun pttDown() {
        if (ServiceState.txMode.value != TxMode.PTT) return
        ServiceState.isPttActive.value = true
        bleManager.sendPttStart()
        audioEngine.startRecording()
        startPttLimit()
    }

    private var hwPttDown = false
    private fun hardwarePtt(down: Boolean) {
        if (down) {
            if (ServiceState.txMode.value != TxMode.PTT || ServiceState.isPttActive.value == true) return
            hwPttDown = true
            pttDown()
        } else if (hwPttDown) {
            hwPttDown = false
            // The 10 s limit may have already ended the transmission itself — we don't stop it a second time
            if (ServiceState.isPttActive.value == true) pttUp()
        }
    }

    fun pttUp() {
        if (ServiceState.txMode.value != TxMode.PTT) return
        stopPttLimit()
        ServiceState.isPttActive.value = false
        audioEngine.stopRecording()
        audioEngine.preferredInput = null
        headsetPtt.stopSco()
        Thread { Thread.sleep(100); bleManager.sendPttEnd() }.start()
    }

    /** A countdown for the button: the person must see how much is left. */
    private val pttTickRunnable = object : Runnable {
        override fun run() {
            val left = (ServiceState.pttSecondsLeft.value ?: 0) - 1
            ServiceState.pttSecondsLeft.postValue(left.coerceAtLeast(0))
            if (left > 0 && ServiceState.isPttActive.value == true) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    fun setTxMode(mode: TxMode) {
        val prev = ServiceState.txMode.value
        ServiceState.txMode.value = mode

        if (prev == TxMode.VOX && mode == TxMode.PTT) {
            audioEngine.stopVoxMonitoring()
            voxEngine.reset()
            ServiceState.isPttActive.value = false
            ServiceState.voxState.value = VoxEngine.State.IDLE
        }
        if (mode == TxMode.VOX && ServiceState.connectionState.value == BleState.CONNECTED) {
            voxEngine.reset()
            audioEngine.startVoxMonitoring()
        }
    }

    /** Refresh the peer list at the user's request. */
    fun refreshPeers() {
        bleManager.scanPeers()
    }

    fun setChannel(ch: Int) {
        bleManager.setChannel(ch)
        ServiceState.currentChannel.value = ch
    }

    fun setListenMode(mode: ListenMode) {
        ServiceState.listenMode.value = mode
    }

    fun acceptCall(call: IncomingCall) {
        val pkt = ByteArray(2)
        pkt[0] = BleManager.CMD_CALL_ACCEPT.toByte()
        pkt[1] = call.callSeq.toByte()
        bleManager.send(pkt)
        ServiceState.incomingCall.postValue(null)
        ServiceState.callActive.postValue(true)
        audioEngine.startPlayback()
        Log.d(TAG, "Call ACCEPTED: ${call.callSign}")
    }

    fun rejectCall(call: IncomingCall) {
        val pkt = ByteArray(2)
        pkt[0] = BleManager.CMD_CALL_REJECT.toByte()
        pkt[1] = call.callSeq.toByte()
        bleManager.send(pkt)
        ServiceState.incomingCall.postValue(null)
        Log.d(TAG, "Call REJECTED: ${call.callSign}")
    }

    private fun launchIncomingCallScreen(call: IncomingCall) {
        val intent = Intent(this, IncomingCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(IncomingCallActivity.EXTRA_CALL_TYPE, call.callType.code)
            putExtra(IncomingCallActivity.EXTRA_SENDER_ID, call.senderId)
            putExtra(IncomingCallActivity.EXTRA_CALL_SIGN, call.callSign)
            putExtra(IncomingCallActivity.EXTRA_CALL_SEQ, call.callSeq)
            putExtra(IncomingCallActivity.EXTRA_RSSI, call.rssi)
            call.lat?.let { putExtra(IncomingCallActivity.EXTRA_LAT, it) }
            call.lon?.let { putExtra(IncomingCallActivity.EXTRA_LON, it) }
        }
        startActivity(intent)
    }

    // === File transfer ===

    private var fileSessionCounter = 0
    private var fileDest = byteArrayOf(0, 0)

    // Buffer for receiving a file over BLE in chunks
    private var incomingFileBuffer: ByteArray? = null
    private var incomingFileSize = 0
    private var incomingFileOffset = 0
    private var incomingFileType = 0
    private var incomingFileName = ""
    private var incomingFileSender = ""

    /** Directory for storing transfer files */
    private val transfersDir: java.io.File by lazy {
        java.io.File(filesDir, "transfers").also { it.mkdirs() }
    }

    /** Save the file data to disk, return the path */
    private fun saveFileData(name: String, timeMs: Long, data: ByteArray): String {
        val safe = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = java.io.File(transfersDir, "${timeMs}_$safe")
        file.writeBytes(data)
        return file.absolutePath
    }

    /** Delete the data file from disk */
    fun deleteFileData(localPath: String?) {
        if (localPath == null) return
        try { java.io.File(localPath).delete() } catch (_: Exception) {}
    }

    /** destMac: the last 2 bytes of the recipient's MAC, or null for broadcast */
    /** File Transfer v2: upload the file to ESP32 RAM → the ESP32 will send it over LoRa itself */
    fun sendFile(fileName: String, fileType: Int, data: ByteArray, destMac: ByteArray? = null, destName: String? = null) {
        val dest = destMac ?: byteArrayOf(0, 0)
        val timeMs = System.currentTimeMillis()
        val localPath = saveFileData(fileName, timeMs, data)

        // File name — truncate keeping the extension (max 19 bytes)
        val shortName = if (fileName.length > 19) {
            val ext = fileName.substringAfterLast('.', "")
            if (ext.isNotEmpty() && ext.length < 6) {
                fileName.take(19 - ext.length - 1) + "." + ext
            } else fileName.take(19)
        } else fileName

        // FILE_UPLOAD_START: cmd(1) + type(1) + dest(2) + size(4) + name(20) = 28
        val header = ByteArray(28)
        header[0] = BleManager.CMD_FILE_UPLOAD_START.toByte()
        header[1] = fileType.toByte()
        header[2] = dest[0]; header[3] = dest[1]
        header[4] = (data.size and 0xFF).toByte()
        header[5] = ((data.size shr 8) and 0xFF).toByte()
        header[6] = ((data.size shr 16) and 0xFF).toByte()
        header[7] = ((data.size shr 24) and 0xFF).toByte()
        val nameBytes = shortName.toByteArray(Charsets.UTF_8)
        System.arraycopy(nameBytes, 0, header, 8, nameBytes.size.coerceAtMost(20))
        bleManager.send(header)

        // Add to the list
        val sessionId = (++fileSessionCounter) and 0xFF
        val totalChunks = (data.size + 120 - 1) / 120
        val transfer = FileTransfer(sessionId, fileName, fileType, data.size,
            totalChunks, 0, true, FileStatus.TRANSFERRING, timeMs = timeMs,
            data = data, localPath = localPath, destMac = destMac, destName = destName)
        val initList = ArrayList(ServiceState.fileTransfers.value ?: emptyList())
        val existIdx = initList.indexOfFirst { it.fileName == fileName && it.isOutgoing }
        if (existIdx >= 0) initList[existIdx] = transfer else initList.add(0, transfer)
        ServiceState.fileTransfers.value = initList

        // Upload the data to the ESP32 over BLE in chunks (120 bytes)
        Thread {
            Thread.sleep(50) // give the ESP32 time to allocate the buffer
            val bleChunkSize = 120
            var offset = 0
            while (offset < data.size) {
                val len = minOf(bleChunkSize, data.size - offset)
                val chunk = ByteArray(1 + len)
                chunk[0] = BleManager.CMD_FILE_UPLOAD_DATA.toByte()
                System.arraycopy(data, offset, chunk, 1, len)
                bleManager.send(chunk)
                offset += len
                Thread.sleep(50) // BLE throughput (NimBLE MTU 128)
            }
            Log.d(TAG, "File uploaded to ESP32: $fileName (${data.size} bytes)")

            // Wait for UPLOAD_STATUS = DELIVERED(3) or FAILED(4) or a timeout
            val timeoutMs = prefs.getInt("file_timeout", 120) * 1000L  // 120 s by default
            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < timeoutMs) {
                Thread.sleep(500)
                val current = ServiceState.fileTransfers.value?.find {
                    it.fileName == fileName && it.isOutgoing
                }
                if (current?.status == FileStatus.DONE || current?.status == FileStatus.FAILED) {
                    break
                }
            }
            // If timed out and the status didn't update — error
            val current = ServiceState.fileTransfers.value?.find {
                it.fileName == fileName && it.isOutgoing
            }
            if (current?.status != FileStatus.DONE) {
                updateFileProgress(sessionId, 0, FileStatus.FAILED)
            }
            saveFileTransfers()
        }.start()
    }

    /** Save the call sign locally (without sending it to the device) */
    fun saveCallSignLocal(cs: String) {
        prefs.edit().putString("my_callsign", cs).apply()
        ServiceState.callSign.postValue(cs)
    }

    fun setCallSign(cs: String) {
        saveCallSignLocal(cs)
        // Send to the device through settings
        val json = """{"callsign":"$cs"}"""
        bleManager.sendSettings(json)
    }

    // Audio settings survive a restart. Before this they lived only in memory:
    // a person tuned the VOX threshold to their voice and the surrounding noise, closed
    // the app — and the next conversation started with the factory values, and
    // silently. That's hard to notice: it looks like "VOX triggers at the wrong
    // time again", not like a lost setting.
    private fun loadAudioSettings() {
        val volume = prefs.getInt("rx_volume", DEFAULT_RX_VOLUME)
        audioEngine.volumeBoost = volume / 100f
        audioEngine.squelchThreshold = prefs.getInt("ptt_rms", 0)
        audioEngine.rogerBeep = prefs.getBoolean("roger_beep", true)
        voxEngine.threshold = prefs.getInt("vox_threshold", VoxEngine.DEFAULT_THRESHOLD)
        voxEngine.hangtimeMs = prefs.getLong("vox_hangtime", VoxEngine.DEFAULT_HANGTIME_MS)
        ServiceState.rxVolume.value = volume
        // How long to keep a station in the list and how long to keep the file history —
        // also phone settings; previously they lived only in memory, and the settings
        // screen reset them to 60 min and 30 days on every opening
        ServiceState.peerTimeoutMin.value = prefs.getInt("peer_timeout_min", 60)
        ServiceState.fileHistoryDays.value = prefs.getInt("file_history_days", 30)
    }

    fun setRxVolume(percent: Int) {
        audioEngine.volumeBoost = percent / 100f
        ServiceState.rxVolume.value = percent
        prefs.edit().putInt("rx_volume", percent).apply()
    }

    fun setPttRms(value: Int) {
        audioEngine.squelchThreshold = value
        prefs.edit().putInt("ptt_rms", value).apply()
    }

    fun setVoxThreshold(value: Int) {
        voxEngine.threshold = value
        prefs.edit().putInt("vox_threshold", value).apply()
    }

    fun setVoxHangtime(ms: Long) {
        voxEngine.hangtimeMs = ms
        prefs.edit().putLong("vox_hangtime", ms).apply()
    }

    fun setRogerBeep(enabled: Boolean) {
        audioEngine.rogerBeep = enabled
        prefs.edit().putBoolean("roger_beep", enabled).apply()
    }

    fun rxVolume(): Int = prefs.getInt("rx_volume", DEFAULT_RX_VOLUME)
    fun pttRms(): Int = prefs.getInt("ptt_rms", 0)
    fun voxThreshold(): Int = voxEngine.threshold
    fun voxHangtime(): Long = voxEngine.hangtimeMs
    fun rogerBeepEnabled(): Boolean = prefs.getBoolean("roger_beep", true)

    // A Bluetooth headset button as PTT. Off by default: while it's
    // on, MeshTRX takes the pause button away from music apps.
    fun headsetPttEnabled(): Boolean = prefs.getBoolean("headset_ptt", false)

    fun setHeadsetPtt(enabled: Boolean) {
        prefs.edit().putBoolean("headset_ptt", enabled).apply()
        if (enabled && bleManager.isConnected()) headsetPtt.enable() else headsetPtt.disable()
    }

    // The headset microphone is separate and off by default. To use it,
    // the headset switches to "call" mode, and on many models the button in that mode
    // goes to the phone as a voice assistant call, not as "play/pause": the transmission can then
    // no longer be stopped (that's what happened with the Redmi AirDots 2 — Gemini popped up).
    fun headsetMicEnabled(): Boolean = prefs.getBoolean("headset_mic", false)

    fun setHeadsetMic(enabled: Boolean) {
        prefs.edit().putBoolean("headset_mic", enabled).apply()
    }

    /** A headset button press: transmission in progress — end it, not — start it. */
    private fun toggleHeadsetPtt() {
        if (ServiceState.isPttActive.value == true) { pttUp(); return }
        if (ServiceState.txMode.value != TxMode.PTT || !bleManager.isConnected()) return
        headsetPtt.beep()
        if (!headsetMicEnabled()) { pttDown(); return }
        headsetPtt.startSco {
            audioEngine.preferredInput = headsetPtt.scoInput()
            pttDown()
        }
    }

    fun sendTextMessage(text: String, destId: String? = null, destName: String? = null) {
        val seq = msgSeq++
        // Previously the write result was thrown away: with Bluetooth off
        // a message got "sent", and the link status didn't change.
        val written = bleManager.sendMessage(seq, destId, text)
        if (!written && (!bleManager.isAdapterOn() || !bleManager.isConnected())) {
            bleManager.dropLink("message was not sent to the radio")
        }
        val now = System.currentTimeMillis()
        val isAddressed = destId != null && destId.isNotEmpty()
        val msg = ChatMessage(
            id = now,
            text = text, isOutgoing = true, senderId = "me",
            senderName = ServiceState.callSign.value ?: "",
            destId = destId, destName = destName,
            rssi = null,
            status = when {
                !written -> MessageStatus.FAILED
                isAddressed -> MessageStatus.SENDING
                else -> MessageStatus.SENT
            },
            time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date()),
            timeMs = now,
            seq = seq
        )
        val list = ServiceState.messages.value?.toMutableList() ?: mutableListOf()
        list.add(msg)
        ServiceState.messages.postValue(list)
        saveMessages(list)

        // Addressed: we repeat until a confirmation arrives.
        //
        // The pauses grow: through a repeater the round trip is longer — the message goes to
        // it, from there to the recipient, the confirmation flies back and again through
        // the repeater. Two seconds weren't enough for this, and the app started
        // sending retries on top of the reply that hadn't arrived yet, occupying the same
        // half-duplex channel the reply has to come back on.
        if (isAddressed && written) {
            val msgId = now
            Thread {
                for (pause in longArrayOf(3000, 5000, 8000)) {
                    Thread.sleep(pause)
                    val current = ServiceState.messages.value?.find { it.id == msgId }
                    if (current?.status == MessageStatus.DELIVERED ||
                        current?.status == MessageStatus.ACCEPTED) return@Thread
                    Log.d(TAG, "[Text] Retry for seq=$seq")
                    bleManager.sendMessage(seq, destId, text)
                }
                // Still no confirmation. That doesn't mean "not delivered":
                // the message may have arrived, and the confirmation may have been lost —
                // it has to come back over the same busy channel. The cross was lying here,
                // and a person checking the range alone turned
                // back too early. So "sent, no reply" is a separate
                // state, not a failure.
                val current = ServiceState.messages.value?.find { it.id == msgId }
                if (current?.status != MessageStatus.DELIVERED &&
                    current?.status != MessageStatus.ACCEPTED) {
                    updateMessageStatus(msgId, MessageStatus.SENT)
                }
            }.start()
        }
    }

    fun saveVoiceData(name: String, timeMs: Long, data: ByteArray): String {
        return saveFileData(name, timeMs, data)
    }

    /** withBeep — a private PTT recording: a signal at the end, like live speech and like on the iPhone */
    fun playVoiceMessage(data: ByteArray, withBeep: Boolean = false) {
        ServiceState.isPlayingVoice.postValue(true)
        Thread {
            val codec2 = Codec2Wrapper()
            codec2.init(Codec2Wrapper.MODE_3200)
            val totalFrames = data.size / Codec2Wrapper.FRAME_BYTES
            val pcm = ShortArray(totalFrames * Codec2Wrapper.FRAME_SAMPLES)
            for (i in 0 until totalFrames) {
                val frame = ByteArray(Codec2Wrapper.FRAME_BYTES)
                System.arraycopy(data, i * Codec2Wrapper.FRAME_BYTES, frame, 0, Codec2Wrapper.FRAME_BYTES)
                val decoded = codec2.decode(frame) ?: ShortArray(Codec2Wrapper.FRAME_SAMPLES)
                System.arraycopy(decoded, 0, pcm, i * Codec2Wrapper.FRAME_SAMPLES, Codec2Wrapper.FRAME_SAMPLES)
            }
            codec2.destroy()
            audioEngine.playPcmDirect(pcm, withBeep)
            // Wait for playback to end
            Thread.sleep((pcm.size * 1000L / 8000) + 200)
            ServiceState.isPlayingVoice.postValue(false)
        }.start()
    }

    fun playVoiceFile(path: String) {
        val data = java.io.File(path).readBytes()
        playVoiceMessage(data)
    }

    private fun updateMessageStatus(msgId: Long, status: MessageStatus) {
        val list = ServiceState.messages.value?.toMutableList() ?: return
        val idx = list.indexOfFirst { it.id == msgId }
        if (idx >= 0) {
            list[idx] = list[idx].copy(status = status)
            ServiceState.messages.postValue(list)
            saveMessages(list)
        }
    }

    // === BLE data handling ===

    private fun handleBleData(data: ByteArray) {
        if (data.isEmpty()) return
        when (data[0].toInt() and 0xFF) {
            BleManager.CMD_AUDIO_RX -> {
                // cmd(1) + flags(1) + sender(2) + payload(32) = 36 bytes
                val pktSize = 4 + Codec2Wrapper.PACKET_BYTES // 36
                if (data.size >= pktSize) {
                    val flags = data[1].toInt() and 0xFF
                    val senderId = String.format("%02X%02X", data[2].toInt() and 0xFF, data[3].toInt() and 0xFF)
                    val audio = data.copyOfRange(4, pktSize)
                    val isLast = (flags and 0x02) != 0 // PKT_FLAG_PTT_END
                    // Play if: we listen to all OR the call is accepted
                    val listen = ServiceState.listenMode.value == ListenMode.ALL
                    val active = ServiceState.callActive.value == true
                    if (listen || active) {
                        audioEngine.playEncodedPacket(audio, isLast)
                    }
                    // Update the peer info on the PTT screen
                    if (senderId != "0000") {
                        val currentRssi = ServiceState.rssi.value ?: 0
                        val currentSnr = ServiceState.snr.value ?: 0
                        val peerName = ServiceState.peers.value
                            ?.find { it.deviceId.endsWith(senderId) }?.callSign ?: "TX-$senderId"
                        ServiceState.lastRxCallSign.postValue(peerName)
                        ServiceState.lastRxDeviceId.postValue(senderId)
                        ServiceState.lastRxRssi.postValue(currentRssi)
                        ServiceState.lastRxSnr.postValue(currentSnr)
                        ServiceState.isReceiving.postValue(!isLast)
                    }
                    // On PTT_END update the peer
                    if (isLast && senderId != "0000") {
                        val currentRssi = ServiceState.rssi.value ?: 0
                        addMinimalPeer(senderId, currentRssi)
                    }
                }
            }
            BleManager.CMD_STATUS_UPDATE -> {
                if (data.size >= 5) {
                    ServiceState.currentChannel.postValue(data[1].toInt() and 0xFF)
                    val r = (data[2].toInt() and 0xFF) or ((data[3].toInt() and 0xFF) shl 8)
                    ServiceState.rssi.postValue(r.toShort().toInt())
                    ServiceState.snr.postValue(data[4].toInt())
                    if (data.size >= 6) {
                        val batRaw = data[5].toInt() and 0xFF
                        if (batRaw > 0) {
                            ServiceState.batteryVoltage.postValue(batRaw / 10.0f)
                        }
                    }
                }
            }
            BleManager.CMD_RECV_MESSAGE -> {
                if (data.size >= 4) {
                    val rssiVal = data[1].toInt()
                    // We look for the end of the text starting from the third byte, not from the start
                    // of the packet. At the start are the command and the RSSI, and when the RSSI is
                    // zero, the search for the "first zero" found exactly it: the text
                    // boundary moved to the end, two bytes of the sender address got
                    // glued to the message — those very "mt" and "с" with
                    // garbage from the group — and the sender itself became
                    // unknown, "TX-??".
                    val textEnd = (2 until data.size).firstOrNull { data[it] == 0.toByte() }
                        ?: data.size
                    val text = String(data, 2, textEnd - 2, Charsets.UTF_8)
                    var senderId = "??"
                    if (textEnd + 2 < data.size) {
                        senderId = String.format("%02X%02X", data[textEnd + 1].toInt() and 0xFF, data[textEnd + 2].toInt() and 0xFF)
                    }
                    // The last byte (if present) says whether the message was
                    // encrypted. Old firmware doesn't send it — then there's simply
                    // no mark, and that's more honest than guessing.
                    val encrypted = if (textEnd + 3 < data.size)
                        data[textEnd + 3].toInt() == 1 else null
                    // Firmware before 4.4.31 doesn't send the flag. Then we treat
                    // the message as common: waking someone for nothing is worse than staying silent.
                    val toMe = textEnd + 4 < data.size && data[textEnd + 4].toInt() == 1
                    // Since 4.4.32 a message that sat on the radio without a phone
                    // arrives with its age in seconds — the time in the chat is set
                    // by receipt, not by when the phone connected.
                    val ageSec = if (textEnd + 8 < data.size)
                        (data[textEnd + 5].toLong() and 0xFF) or
                        ((data[textEnd + 6].toLong() and 0xFF) shl 8) or
                        ((data[textEnd + 7].toLong() and 0xFF) shl 16) or
                        ((data[textEnd + 8].toLong() and 0xFF) shl 24) else 0L

                    // Find the sender's call sign from peers
                    val senderName = ServiceState.peers.value
                        ?.find { it.deviceId.endsWith(senderId) }?.callSign ?: "TX-$senderId"
                    val now = System.currentTimeMillis()
                    val rxAt = now - ageSec * 1000
                    val msg = ChatMessage(
                        id = now,
                        text = text, isOutgoing = false,
                        senderId = senderId, senderName = senderName,
                        rssi = rssiVal, status = MessageStatus.DELIVERED,
                        time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                            .format(java.util.Date(rxAt)),
                        timeMs = rxAt,
                        encrypted = encrypted,
                        toMe = toMe
                    )
                    val list = ServiceState.messages.value?.toMutableList() ?: mutableListOf()
                    list.add(msg)
                    ServiceState.messages.postValue(list)
                    saveMessages(list)
                    ServiceState.addUnread()
                    notifyIncomingMessage(msg)

                    if (senderId != "??") {
                        addMinimalPeer(senderId, rssiVal)
                    }
                }
            }
            BleManager.CMD_CRYPTO_ALIEN -> {
                if (data.size >= 3) {
                    val n = ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
                    ServiceState.alienPackets.postValue(n)
                    Log.d(TAG, "Someone nearby uses a different key: $n packets")
                }
            }
            BleManager.CMD_FW_VERSION -> {
                if (data.size >= 2) {
                    val v = String(data, 1, data.size - 1, Charsets.US_ASCII).trim()
                    ServiceState.firmwareVersion.postValue(v)
                    Log.d(TAG, "Radio firmware: $v")
                }
            }
            BleManager.CMD_PTT_BUTTON -> {
                // The button on the node talks to the common channel in real time, like
                // the on-screen "Talk" without a recipient: that way it also works with the
                // screen off, when there's no app window.
                if (data.size >= 2) {
                    val down = data[1].toInt() != 0
                    handler.post { hardwarePtt(down) }
                }
            }
            BleManager.CMD_BAND_INFO -> {
                // [cmd, base kHz u32 LE, step kHz u16 LE, channels, max dBm, min dBm]
                if (data.size >= 10) {
                    val bb = java.nio.ByteBuffer.wrap(data, 1, 9).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    val band = Band(bb.int, bb.short.toInt() and 0xFFFF,
                        bb.get().toInt() and 0xFF, bb.get().toInt(), bb.get().toInt())
                    if (band.count in 1..120) {
                        ServiceState.band.postValue(band)
                        Log.d(TAG, "Radio band plan: $band")
                    }
                }
            }
            BleManager.CMD_KEY_STATE -> {
                if (data.size >= 6) {
                    val has = data[1].toInt() == 1
                    val fp = String(data, 2, 4, Charsets.US_ASCII)
                    ServiceState.keyFingerprint.postValue(if (has) fp else "")
                    if (data.size >= 7) {
                        ServiceState.hearPlaintext.postValue(data[6].toInt() == 1)
                    }
                    Log.d(TAG, "Channel key: ${if (has) "set, fingerprint $fp" else "cleared"}")
                }
            }
            BleManager.CMD_SCAN_RESULT -> {
                // [cmd, best channel, levels of all channels in the grid] — the levels are signed
                if (data.size >= 3) {
                    val best = data[1].toInt() and 0xFF
                    val levels = (2 until data.size).map { data[it].toInt() }
                    ServiceState.channelNoise.postValue(levels)
                    ServiceState.channelBest.postValue(best)
                    Log.d(TAG, "Scan: quietest channel $best (${levels.getOrNull(best)} dBm)")
                }
            }
            BleManager.CMD_MESSAGE_ACK -> {
                val ackSeq = data[1].toInt() and 0xFF
                // The third byte (since 4.4.32): 1 — the recipient's radio accepted it, but
                // it has no phone, the message waits there. Old firmware doesn't
                // send it — that's "delivered", as before.
                val stored = data.size >= 3 && data[2].toInt() == 1
                Log.d(TAG, "Message ACK seq=$ackSeq stored=$stored")
                // Find the message with this seq and mark it as delivered
                val list = ServiceState.messages.value?.toMutableList() ?: return
                // We look it up by the number under which the message went on air. Previously
                // the remainder of the send time was compared — the time and the number aren't
                // related at all, so a match occurred roughly once in
                // two hundred fifty-six: the confirmation arrived but didn't
                // find its message. The person saw a "not
                // delivered" cross on a message that had arrived, and the app also
                // repeated it three times, occupying the air for nothing.
                // We also look among those already marked "no reply": the confirmation
                // may have arrived after we stopped waiting — and then it's more honest
                // to set the check mark retroactively than to leave doubt.
                val idx = list.indexOfLast { it.isOutgoing && it.seq != null &&
                    (it.status == MessageStatus.SENDING || it.status == MessageStatus.SENT) &&
                    (it.seq and 0xFF) == ackSeq }
                if (idx >= 0) {
                    list[idx] = list[idx].copy(status =
                        if (stored) MessageStatus.ACCEPTED else MessageStatus.DELIVERED)
                    ServiceState.messages.postValue(list)
                    saveMessages(list)
                }
            }
            BleManager.CMD_PEER_SEEN -> {
                if (data.size >= 28) {
                    val id = String.format("%02X%02X%02X%02X",
                        data[1].toInt() and 0xFF, data[2].toInt() and 0xFF,
                        data[3].toInt() and 0xFF, data[4].toInt() and 0xFF)
                    val cs = String(data, 5, 9, Charsets.UTF_8).trimEnd('\u0000')
                    // Coordinates: bytes 14-17=lat_e7, 18-21=lon_e7 (int32 LE)
                    val latE7 = getInt(data, 14)
                    val lonE7 = getInt(data, 18)
                    val pRssi = ((data[22].toInt() and 0xFF) or
                            ((data[23].toInt() and 0xFF) shl 8)).toShort().toInt()
                    val pSnr = data[24].toInt()
                    val txPwr = data[25].toInt() and 0xFF
                    val batt = data[26].toInt() and 0xFF
                    val flags = if (data.size >= 28) data[27].toInt() and 0xFF else 0
                    val isRepeater = (flags and BleManager.BEACON_FLAG_REPEATER) != 0

                    val lat = if (latE7 != 0 || lonE7 != 0) latE7 / 1e7 else null
                    val lon = if (latE7 != 0 || lonE7 != 0) lonE7 / 1e7 else null

                    Log.d(TAG, "PEER_SEEN: id=$id cs='$cs' rssi=$pRssi snr=$pSnr")

                    val list = ServiceState.peers.value?.toMutableList() ?: mutableListOf()
                    // Find an existing peer (by the exact ID or by the last 4 characters)
                    val shortId = id.takeLast(4)
                    val existing = list.find { it.deviceId == id || it.deviceId.endsWith(shortId) }
                    // Keep the call sign if it's empty in the beacon but was known earlier
                    val finalCs = if (cs.isNotEmpty()) cs
                        else existing?.callSign?.takeIf { it != "TX-$shortId" }
                        ?: "TX-$shortId"
                    list.removeAll { it.deviceId == id || it.deviceId.endsWith(shortId) }
                    val peer = Peer(id, finalCs, pRssi, pSnr, txPwr,
                        if (batt == 0xFF) null else batt,
                        System.currentTimeMillis(), lat, lon, isRepeater)
                    list.add(peer)
                    ServiceState.peers.postValue(list)
                    savePeers(list)
                }
            }
            BleManager.CMD_GET_LOCATION -> {
                // The ESP32 requests coordinates for the beacon
                val lat = ServiceState.myLat.value
                val lon = ServiceState.myLon.value
                if (lat != null && lon != null) {
                    val latE7 = (lat * 1e7).toInt()
                    val lonE7 = (lon * 1e7).toInt()
                    bleManager.sendLocationUpdate(latE7, lonE7, 0)
                    Log.d(TAG, "Location sent: $lat, $lon")
                } else {
                    bleManager.sendLocationUpdate(0, 0, 0)
                    Log.d(TAG, "Location requested but GPS not available")
                }
            }
            BleManager.CMD_SETTINGS_RESP -> {
                val json = String(data, 1, data.size - 1, Charsets.UTF_8)
                Log.d(TAG, "Settings: $json")
                try {
                    val doc = org.json.JSONObject(json)
                    if (doc.has("tx_power")) doc.optInt("tx_power").let {
                        if (ServiceState.deviceTxPower.value != it) ServiceState.deviceTxPower.postValue(it) }
                    if (doc.has("duty_cycle")) doc.optBoolean("duty_cycle").let {
                        if (ServiceState.deviceDutyCycle.value != it) ServiceState.deviceDutyCycle.postValue(it) }
                    if (doc.has("beacon_interval")) doc.optInt("beacon_interval").let {
                        if (ServiceState.deviceBeaconSec.value != it) ServiceState.deviceBeaconSec.postValue(it) }
                } catch (_: Exception) {}
                // Call sign: priority — the locally saved one, otherwise from the device
                val saved = prefs.getString("my_callsign", null)
                if (!saved.isNullOrEmpty()) {
                    ServiceState.callSign.postValue(saved)
                    // Sync to the device if different
                    try {
                        val doc = org.json.JSONObject(json)
                        val deviceCs = doc.optString("callsign", "")
                        if (deviceCs != saved) {
                            Log.d(TAG, "CallSign mismatch: device='$deviceCs' local='$saved', syncing to device")
                            bleManager.sendSettings("""{"callsign":"$saved"}""")
                        }
                    } catch (_: Exception) {}
                } else {
                    // If empty locally — take it from the device
                    try {
                        val doc = org.json.JSONObject(json)
                        val deviceCs = doc.optString("callsign", "")
                        if (deviceCs.isNotEmpty() && !deviceCs.startsWith("TX-")) {
                            prefs.edit().putString("my_callsign", deviceCs).apply()
                            ServiceState.callSign.postValue(deviceCs)
                            Log.d(TAG, "CallSign loaded from device: $deviceCs")
                        }
                    } catch (_: Exception) {}
                }
            }
            BleManager.CMD_PIN_RESULT -> {
                if (data.size >= 2) {
                    val ok = data[1].toInt() == 1
                    if (ok) {
                        Log.d(TAG, "PIN accepted!")
                        pendingDeviceAddr?.let { authorizeDevice(it) }
                        bleManager.onConnected?.invoke()
                    } else {
                        Log.d(TAG, "PIN rejected!")
                        ServiceState.statusMessage.postValue("Wrong PIN")
                        bleManager.disconnect()
                        // disconnect() doesn't report the disconnect — without this the status
                        // stayed "connecting"
                        ServiceState.connectionState.postValue(BleState.DISCONNECTED)
                    }
                }
            }
            BleManager.CMD_FILE_PROGRESS -> {
                if (data.size >= 6) {
                    val sid = data[1].toInt() and 0xFF
                    val done = (data[2].toInt() and 0xFF) or ((data[3].toInt() and 0xFF) shl 8)
                    val total = (data[4].toInt() and 0xFF) or ((data[5].toInt() and 0xFF) shl 8)
                    val list = ServiceState.fileTransfers.value?.toMutableList() ?: mutableListOf()
                    val idx = list.indexOfFirst { it.sessionId == sid }
                    if (idx >= 0) {
                        list[idx] = list[idx].copy(chunksDone = done, status = FileStatus.TRANSFERRING)
                        ServiceState.fileTransfers.postValue(list)
                    }
                }
            }
            BleManager.CMD_FILE_UPLOAD_STATUS -> {
                // File v2: status from the ESP32 — 0=ACCEPTED, 1=BUSY, 2=SENDING, 3=DELIVERED, 4=FAILED, 5=NO_MEMORY,
                // 6=SENT (sent to all — nobody to confirm, since 4.4.35)
                if (data.size >= 3) {
                    val status = data[1].toInt() and 0xFF
                    val sid = data[2].toInt() and 0xFF
                    Log.d(TAG, "UPLOAD_STATUS: status=$status session=$sid")
                    val list = ServiceState.fileTransfers.value?.toMutableList() ?: mutableListOf()
                    // Find by the last outgoing file
                    val idx = list.indexOfLast { it.isOutgoing && it.status == FileStatus.TRANSFERRING }
                    if (idx >= 0) {
                        when (status) {
                            1 -> { // BUSY
                                list[idx] = list[idx].copy(status = FileStatus.FAILED)
                                ServiceState.statusMessage.postValue("Device busy")
                            }
                            3, 6 -> { // DELIVERED / SENT to all
                                list[idx] = list[idx].copy(status = FileStatus.DONE)
                            }
                            4 -> { // FAILED
                                list[idx] = list[idx].copy(status = FileStatus.FAILED)
                            }
                            5 -> { // NO_MEMORY
                                list[idx] = list[idx].copy(status = FileStatus.FAILED)
                                ServiceState.statusMessage.postValue("File too large")
                            }
                        }
                        ServiceState.fileTransfers.postValue(list)
                        // A voice message in the chat is the same file, and until now
                        // its fate didn't reach the chat: text got a check mark, but
                        // a voice message stayed "sending" forever. For the person
                        // it's the same message, so we carry the status over.
                        updateVoiceMessageStatus(list[idx].fileName, when (status) {
                            3 -> MessageStatus.DELIVERED
                            6 -> MessageStatus.SENT
                            1, 4, 5 -> MessageStatus.FAILED
                            else -> null
                        })
                    }
                }
            }
            BleManager.CMD_FILE_RECV -> {
                // New format: cmd(1)+type(1)+size(4)+chunks(1)+sender(2)+name(20)=29
                // Old format: cmd(1)+type(1)+size(4)+chunks(1)+name(20)=27
                if (data.size >= 7) {
                    incomingFileType = data[1].toInt() and 0xFF
                    incomingFileSize = (data[2].toInt() and 0xFF) or
                        ((data[3].toInt() and 0xFF) shl 8) or
                        ((data[4].toInt() and 0xFF) shl 16) or
                        ((data[5].toInt() and 0xFF) shl 24)
                    if (data.size >= 29) {
                        // New format with sender
                        val senderId = String.format("%02X%02X", data[7].toInt() and 0xFF, data[8].toInt() and 0xFF)
                        incomingFileName = String(data, 9, 20.coerceAtMost(data.size - 9), Charsets.UTF_8).trimEnd('\u0000')
                        incomingFileSender = senderId
                        val currentRssi = ServiceState.rssi.value ?: 0
                        addMinimalPeer(senderId, currentRssi)
                    } else if (data.size >= 27) {
                        // Old format without sender
                        incomingFileName = String(data, 7, 20, Charsets.UTF_8).trimEnd('\u0000')
                        incomingFileSender = ""
                    } else {
                        incomingFileName = ""
                        incomingFileSender = ""
                    }
                    incomingFileBuffer = ByteArray(incomingFileSize)
                    incomingFileOffset = 0
                    if (incomingFileType == 0x05) {
                        ServiceState.isReceivingFile.postValue(true)
                    }
                    Log.d(TAG, "File recv header: type=$incomingFileType size=$incomingFileSize name=$incomingFileName sender=$incomingFileSender")
                }
            }
            BleManager.CMD_FILE_DATA -> {
                // Data chunk: cmd(1) + data
                if (data.size > 1 && incomingFileBuffer != null) {
                    val chunk = data.copyOfRange(1, data.size)
                    val remaining = incomingFileSize - incomingFileOffset
                    val toCopy = chunk.size.coerceAtMost(remaining)
                    System.arraycopy(chunk, 0, incomingFileBuffer!!, incomingFileOffset, toCopy)
                    incomingFileOffset += toCopy

                    // The file was received completely
                    if (incomingFileOffset >= incomingFileSize) {
                        val fileData = incomingFileBuffer!!
                        val fileType = incomingFileType

                        var recvFileName = if (incomingFileName.isNotEmpty()) {
                            // Add an extension if missing
                            val n = incomingFileName
                            if (!n.contains('.')) {
                                when (fileType) { 0x01 -> "$n.jpg"; 0x02 -> "$n.txt"; else -> "$n.bin" }
                            } else n
                        } else when (fileType) {
                            0x01 -> "photo_received.jpg"
                            0x02 -> "text_received.txt"
                            else -> "file_received.bin"
                        }

                        var senderName = "??"
                        if (incomingFileSender.isNotEmpty()) {
                            senderName = ServiceState.peers.value
                                ?.find { it.deviceId.endsWith(incomingFileSender) }?.callSign
                                ?: "TX-$incomingFileSender"
                        } else {
                            val peers = ServiceState.peers.value
                            if (!peers.isNullOrEmpty()) {
                                val recent = peers.maxByOrNull { it.lastSeenMs }
                                if (recent != null) senderName = recent.callSign
                            }
                        }

                        if (fileType == 0x05) {
                            ServiceState.isReceivingFile.postValue(false)
                        }
                        Log.d(TAG, "File complete: type=$fileType size=${fileData.size} from=$senderName")
                        val timeMs = System.currentTimeMillis()
                        val localPath = saveFileData(recvFileName, timeMs, fileData)

                        if (fileType == 0x05) {
                            // Addressed PTT voice — autoplay, don't store
                            val expectedSize = incomingFileSize
                            val isPartial = fileData.size < expectedSize
                            if (isPartial) {
                                Log.w(TAG, "PTT voice partial: ${fileData.size}/$expectedSize bytes from $senderName")
                                // Show "error" but try to play
                                ServiceState.statusMessage.postValue("receive error")
                            } else {
                                Log.d(TAG, "PTT voice received: ${fileData.size} bytes from $senderName")
                            }
                            // Play in any case (even if corrupted)
                            playVoiceMessage(fileData, withBeep = true)
                            deleteFileData(localPath)
                        } else if (fileType == 0x04) {
                            // A voice message from the chat — add to the chat, not to files
                            val durationSec = fileData.size / Codec2Wrapper.FRAME_BYTES *
                                Codec2Wrapper.FRAME_SAMPLES / 8000
                            val msg = ChatMessage(
                                id = timeMs, text = "\uD83C\uDFA4 ${durationSec}s",
                                isOutgoing = false, senderId = incomingFileSender.ifEmpty { "??" },
                                senderName = senderName, destId = null, destName = null,
                                rssi = ServiceState.rssi.value,
                                status = MessageStatus.DELIVERED,
                                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date()),
                                timeMs = timeMs,
                                voicePath = localPath
                            )
                            val msgList = ServiceState.messages.value?.toMutableList() ?: mutableListOf()
                            msgList.add(msg)
                            ServiceState.messages.postValue(msgList)
                            saveMessages(msgList)
                            ServiceState.addUnread()
                        } else {
                            val transfer = FileTransfer(
                                sessionId = 0, fileName = "$recvFileName from $senderName", fileType = fileType,
                                totalSize = fileData.size, chunksTotal = 0, chunksDone = 0,
                                isOutgoing = false, status = FileStatus.DONE, timeMs = timeMs,
                                data = fileData, localPath = localPath
                            )
                            val list = ServiceState.fileTransfers.value?.toMutableList() ?: mutableListOf()
                            list.add(0, transfer)
                            ServiceState.fileTransfers.postValue(list)
                            saveFileTransfers()
                        }

                        incomingFileBuffer = null
                    }
                }
            }
            BleManager.CMD_INCOMING_CALL -> {
                if (data.size >= 24) {
                    val callTypeCode = data[1].toInt() and 0xFF
                    val ct = CallType.fromCode(callTypeCode)
                    val sid = String.format("%02X%02X%02X%02X",
                        data[2].toInt() and 0xFF, data[3].toInt() and 0xFF,
                        data[4].toInt() and 0xFF, data[5].toInt() and 0xFF)
                    val cs = String(data, 6, 9, Charsets.UTF_8).trimEnd('\u0000')
                    val latE7 = getInt(data, 15)
                    val lonE7 = getInt(data, 19)
                    val lat = if (latE7 != 0 || lonE7 != 0) latE7 / 1e7 else null
                    val lon = if (latE7 != 0 || lonE7 != 0) lonE7 / 1e7 else null
                    val seq = data[23].toInt() and 0xFF
                    val currentRssi = ServiceState.rssi.value ?: 0

                    // Update/add the peer from the call
                    val peerList = ServiceState.peers.value?.toMutableList() ?: mutableListOf()
                    val existingPeer = peerList.find { it.deviceId == sid || it.deviceId.endsWith(sid.takeLast(4)) }
                    if (existingPeer != null) {
                        peerList.remove(existingPeer)
                        peerList.add(existingPeer.copy(
                            deviceId = sid, // update to the full ID
                            callSign = if (cs.isNotEmpty()) cs else existingPeer.callSign,
                            rssi = currentRssi,
                            lastSeenMs = System.currentTimeMillis(),
                            lat = lat ?: existingPeer.lat,
                            lon = lon ?: existingPeer.lon
                        ))
                    } else {
                        peerList.add(Peer(
                            deviceId = sid,
                            callSign = if (cs.isNotEmpty()) cs else "TX-${sid.takeLast(4)}",
                            rssi = currentRssi, snr = 0, txPower = 0,
                            batteryPct = null,
                            lastSeenMs = System.currentTimeMillis(),
                            lat = lat, lon = lon
                        ))
                    }
                    ServiceState.peers.postValue(peerList)
                    savePeers(peerList)

                    val listenMode = ServiceState.listenMode.value ?: ListenMode.ALL
                    val shouldShow = when {
                        ct == CallType.EMERGENCY -> true
                        ct == CallType.PRIVATE -> true
                        listenMode == ListenMode.ALL -> true
                        else -> false
                    }

                    if (shouldShow && ServiceState.incomingCall.value == null) {
                        val call = IncomingCall(ct, sid, cs, lat, lon, seq, currentRssi)
                        ServiceState.incomingCall.postValue(call)
                        addRecentCall(RecentCall(sid, cs, false, ct.name, rssi = currentRssi))
                        launchIncomingCallScreen(call)
                    }
                }
            }
            BleManager.CMD_CALL_STATUS -> {
                if (data.size >= 2) {
                    val status = data[1].toInt() and 0xFF
                    // 3=TIMEOUT, 4=CANCELLED → clear
                    if (status >= 3) {
                        // The call ended, and it was neither accepted nor declined —
                        // missed
                        ServiceState.incomingCall.value?.let { ServiceState.addMissedCall(it) }
                        ServiceState.incomingCall.postValue(null)
                        ServiceState.callActive.postValue(false)
                    }
                }
            }
        }
    }

    // === Peers persistence ===

    fun savePeers(peerList: List<Peer>? = null) {
        val peers = peerList ?: ServiceState.peers.value ?: return
        val json = peers.joinToString(";") { p ->
            "${p.deviceId},${p.callSign},${p.rssi},${p.snr},${p.txPower}," +
            "${p.batteryPct ?: -1},${p.lastSeenMs},${p.lat ?: ""},${p.lon ?: ""}"
        }
        prefs.edit().putString("saved_peers", json).commit()
    }

    private fun loadSavedPeers() {
        val json = prefs.getString("saved_peers", null) ?: return
        val timeoutMs = (ServiceState.peerTimeoutMin.value ?: 60) * 60_000L
        val now = System.currentTimeMillis()
        val peers = json.split(";").mapNotNull { entry ->
            val p = entry.split(",")
            if (p.size < 7) return@mapNotNull null
            val lastSeen = p[6].toLongOrNull() ?: return@mapNotNull null
            if (now - lastSeen > timeoutMs) return@mapNotNull null // stale
            // Drop peers with corrupted IDs (from the old String.format bug without and 0xFF)
            if (p[0].contains("FFFFFF")) return@mapNotNull null
            Peer(
                deviceId = p[0], callSign = p[1],
                rssi = p[2].toIntOrNull() ?: 0,
                snr = p[3].toIntOrNull() ?: 0,
                txPower = p[4].toIntOrNull() ?: 0,
                batteryPct = p[5].toIntOrNull()?.let { if (it < 0) null else it },
                lastSeenMs = lastSeen,
                lat = p.getOrNull(7)?.toDoubleOrNull(),
                lon = p.getOrNull(8)?.toDoubleOrNull()
            )
        }
        if (peers.isNotEmpty()) {
            ServiceState.peers.value = peers
            Log.d(TAG, "Loaded ${peers.size} saved peers")
        }
    }

    private fun startPeerCleanup() {
        // Every 60 s — remove stale ones, save
        handler.postDelayed(object : Runnable {
            override fun run() {
                cleanupPeers()
                savePeers()
                handler.postDelayed(this, 60_000)
            }
        }, 60_000)
    }

    private fun cleanupPeers() {
        val timeoutMs = (ServiceState.peerTimeoutMin.value ?: 60) * 60_000L
        val now = System.currentTimeMillis()
        val list = ServiceState.peers.value?.toMutableList() ?: return
        val groupIds = getGroupMemberIds()
        val before = list.size
        list.removeAll { peer ->
            (now - peer.lastSeenMs > timeoutMs) && !groupIds.contains(peer.deviceId)
        }
        if (list.size != before) {
            ServiceState.peers.postValue(list)
            savePeers()
            Log.d(TAG, "Peers cleanup: $before → ${list.size}")
        }
    }

    // === Recent calls ===

    fun addRecentCall(call: RecentCall) {
        val list = ServiceState.recentCalls.value?.toMutableList() ?: mutableListOf()
        // Remove obsolete types
        list.removeAll { it.callType == "SOS" }
        // Dedup: ALL — by callType, the others — by deviceId (endsWith)
        if (call.callType == "ALL") {
            list.removeAll { it.callType == "ALL" }
        } else {
            val shortId = call.deviceId.takeLast(4)
            list.removeAll { it.deviceId.endsWith(shortId) && it.callType == call.callType }
        }
        list.add(0, call) // newest on top
        // At most 20
        while (list.size > 20) list.removeAt(list.size - 1)
        ServiceState.recentCalls.postValue(list)
        saveRecentCalls(list)
    }

    private fun saveRecentCalls(calls: List<RecentCall>) {
        val json = calls.joinToString("\n") { c ->
            "${c.deviceId}\t${c.callSign}\t${c.isOutgoing}\t${c.callType}\t${c.groupName ?: ""}\t${c.rssi ?: ""}\t${c.timeMs}"
        }
        prefs.edit().putString("recent_calls", json).commit()
    }

    private fun loadRecentCalls() {
        val json = prefs.getString("recent_calls", null) ?: return
        val calls = json.split("\n").mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 7) return@mapNotNull null
            if (p[3] == "SOS") return@mapNotNull null // remove stale ones
            RecentCall(
                deviceId = p[0], callSign = p[1],
                isOutgoing = p[2] == "true", callType = p[3],
                groupName = p[4].ifEmpty { null },
                rssi = p[5].toIntOrNull(),
                timeMs = p[6].toLongOrNull() ?: 0
            )
        }.toMutableList()
        // Dedup: keep only the last ALL and one PRIVATE per deviceId
        val deduped = mutableListOf<RecentCall>()
        var hasAll = false
        val seenPrivate = mutableSetOf<String>()
        for (c in calls) {
            if (c.callType == "ALL") {
                if (!hasAll) { deduped.add(c); hasAll = true }
            } else {
                val key = c.deviceId.takeLast(4)
                if (key !in seenPrivate) { deduped.add(c); seenPrivate.add(key) }
            }
        }
        ServiceState.recentCalls.value = deduped
        if (deduped.size != calls.size) saveRecentCalls(deduped)
    }

    // === File transfers persistence ===

    private fun updateFileProgress(sessionId: Int, chunksDone: Int, newStatus: FileStatus?) {
        val list = ArrayList(ServiceState.fileTransfers.value ?: emptyList())
        val idx = list.indexOfFirst { it.sessionId == sessionId && it.isOutgoing }
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                chunksDone = chunksDone,
                status = newStatus ?: list[idx].status
            )
            ServiceState.fileTransfers.postValue(list)
            if (newStatus == FileStatus.DONE || newStatus == FileStatus.FAILED) saveFileTransfers()
        }
    }

    fun saveFileTransfers() {
        val transfers = ServiceState.fileTransfers.value ?: return
        val json = transfers.filter { it.status == FileStatus.DONE || it.status == FileStatus.FAILED }
            .joinToString("\n") { t ->
                "${t.sessionId}\t${t.fileName}\t${t.fileType}\t${t.totalSize}\t${t.chunksTotal}\t" +
                "${t.chunksDone}\t${t.isOutgoing}\t${t.status.name}\t${t.timeMs}\t${t.localPath ?: ""}\t" +
                "${t.destMac?.joinToString(",") { (it.toInt() and 0xFF).toString() } ?: ""}\t${t.destName ?: ""}"
            }
        prefs.edit().putString("file_transfers", json).commit() // commit instead of apply — guarantees the write
    }

    private fun loadFileTransfers() {
        val json = prefs.getString("file_transfers", null) ?: return
        val maxAgeMs = (ServiceState.fileHistoryDays.value ?: 30) * 86_400_000L
        val now = System.currentTimeMillis()
        val transfers = json.split("\n").mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 9) return@mapNotNull null
            val timeMs = p[8].toLongOrNull() ?: return@mapNotNull null
            if (now - timeMs > maxAgeMs) {
                // Stale — delete the file from disk
                val oldPath = p.getOrNull(9)
                if (!oldPath.isNullOrEmpty()) deleteFileData(oldPath)
                return@mapNotNull null
            }
            val localPath = p.getOrNull(9)?.ifEmpty { null }
            // Check that the file exists
            val validPath = if (localPath != null && java.io.File(localPath).exists()) localPath else null
            val destMacStr = p.getOrNull(10)?.ifEmpty { null }
            val destMac = destMacStr?.split(",")?.let { parts ->
                if (parts.size == 2) byteArrayOf(parts[0].toInt().toByte(), parts[1].toInt().toByte()) else null
            }
            val destName = p.getOrNull(11)?.ifEmpty { null }
            FileTransfer(
                sessionId = p[0].toIntOrNull() ?: 0,
                fileName = p[1],
                fileType = p[2].toIntOrNull() ?: 0,
                totalSize = p[3].toIntOrNull() ?: 0,
                chunksTotal = p[4].toIntOrNull() ?: 0,
                chunksDone = p[5].toIntOrNull() ?: 0,
                isOutgoing = p[6] == "true",
                status = try { FileStatus.valueOf(p[7]) } catch (_: Exception) { FileStatus.DONE },
                timeMs = timeMs,
                localPath = validPath,
                destMac = destMac,
                destName = destName
            )
        }
        if (transfers.isNotEmpty()) {
            ServiceState.fileTransfers.value = transfers
            Log.d(TAG, "Loaded ${transfers.size} file transfers")
        }
    }

    /** Device IDs tied to groups — don't delete on cleanup */
    private fun getGroupMemberIds(): Set<String> {
        val json = prefs.getString("saved_groups", null) ?: return emptySet()
        val ids = mutableSetOf<String>()
        json.split(";").forEach { entry ->
            val parts = entry.split(":")
            if (parts.size == 2) {
                parts[1].split(",").forEach { ids.add(it.trim()) }
            }
        }
        return ids
    }

    /** Add a peer with minimal information (from text/audio, not a beacon) */
    private fun addMinimalPeer(shortId: String, rssi: Int) {
        val list = ServiceState.peers.value?.toMutableList() ?: mutableListOf()
        val existing = list.find { it.deviceId.endsWith(shortId) }
        if (existing != null) {
            // Update RSSI, SNR and time (callSign and deviceId are kept from the beacon)
            val snr = ServiceState.snr.value ?: 0
            list.remove(existing)
            list.add(existing.copy(rssi = rssi, snr = snr, lastSeenMs = System.currentTimeMillis()))
        } else {
            // A new peer — we only know the last 2 bytes of the MAC
            list.add(Peer(
                deviceId = "0000$shortId",
                callSign = "TX-$shortId",
                rssi = rssi, snr = 0, txPower = 0,
                batteryPct = null,
                lastSeenMs = System.currentTimeMillis()
            ))
        }
        ServiceState.peers.postValue(list)
        savePeers(list)
    }

    private fun getInt(data: ByteArray, offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or
               ((data[offset + 1].toInt() and 0xFF) shl 8) or
               ((data[offset + 2].toInt() and 0xFF) shl 16) or
               ((data[offset + 3].toInt() and 0xFF) shl 24)
    }

    // === GPS forwarding to ESP32 ===

    private var lastGpsSentMs = 0L

    private fun setupGpsForwarding() {
        ServiceState.myLat.observeForever { sendGpsToDevice() }
    }

    private fun sendGpsToDevice() {
        val now = System.currentTimeMillis()
        if (now - lastGpsSentMs < 10_000) return // no more often than once every 10 s
        val lat = ServiceState.myLat.value ?: return
        val lon = ServiceState.myLon.value ?: return
        if (ServiceState.connectionState.value != BleState.CONNECTED) return
        val latE7 = (lat * 1e7).toInt()
        val lonE7 = (lon * 1e7).toInt()
        bleManager.sendLocationUpdate(latE7, lonE7, 0)
        lastGpsSentMs = now
        Log.d(TAG, "GPS sent to device: $lat, $lon")
    }

    // === Messages persistence ===

    /** Carry the outcome of a file transfer over to the voice message in the chat.
     *
     * The link is by file name: the voice message is saved to disk under the same name
     * it goes out on air with, and the path to it is stored in the message itself. */
    private fun updateVoiceMessageStatus(fileName: String, status: MessageStatus?) {
        if (status == null) return
        val list = ServiceState.messages.value?.toMutableList() ?: return
        val idx = list.indexOfLast {
            it.isOutgoing && it.status == MessageStatus.SENDING &&
                it.voicePath != null && it.voicePath.endsWith(fileName)
        }
        if (idx < 0) return
        list[idx] = list[idx].copy(status = status)
        ServiceState.messages.postValue(list)
        saveMessages(list)
    }

    // We pass the list explicitly: postValue is applied later, and value right after
    // it is still the old one. That's how it was saved before — after a restart the check marks
    // rolled back to ⏳, and a message that had just arrived could be lost.
    fun saveMessages(list: List<ChatMessage>? = null) {
        val msgs = list ?: ServiceState.messages.value ?: return
        val json = msgs.joinToString("\n") { m ->
            "${m.id}\t${m.text.replace("\t", " ").replace("\n", " ")}\t${m.isOutgoing}\t${m.senderId}\t" +
            "${m.senderName}\t${m.destId ?: ""}\t${m.destName ?: ""}\t${m.rssi ?: ""}\t" +
            "${m.status.name}\t${m.time}\t${m.timeMs}\t${m.voicePath ?: ""}\t${m.seq ?: ""}"
        }
        prefs.edit().putString("saved_messages", json).commit()
    }

    private fun loadMessages() {
        val json = prefs.getString("saved_messages", null) ?: return
        val maxAgeMs = (ServiceState.messageHistoryDays.value ?: 30) * 86_400_000L
        val now = System.currentTimeMillis()
        val msgs = json.split("\n").mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 11) return@mapNotNull null
            val timeMs = p[10].toLongOrNull() ?: return@mapNotNull null
            if (now - timeMs > maxAgeMs) return@mapNotNull null
            val voicePath = p.getOrNull(11)?.ifEmpty { null }
            // Check that the voice file exists
            val validVoice = if (voicePath != null && java.io.File(voicePath).exists()) voicePath else null
            ChatMessage(
                id = p[0].toLongOrNull() ?: 0,
                text = p[1],
                isOutgoing = p[2] == "true",
                senderId = p[3],
                senderName = p[4],
                destId = p[5].ifEmpty { null },
                destName = p[6].ifEmpty { null },
                rssi = p[7].toIntOrNull(),
                status = try { MessageStatus.valueOf(p[8]) } catch (_: Exception) { MessageStatus.DELIVERED },
                time = p[9],
                timeMs = timeMs,
                voicePath = validVoice,
                seq = p.getOrNull(12)?.toIntOrNull()
            )
        }
        if (msgs.isNotEmpty()) {
            ServiceState.messages.value = msgs
            Log.d(TAG, "Loaded ${msgs.size} messages")
        }
    }

    // === Auth ===

    private fun isDeviceAuthorized(addr: String) = prefs.getBoolean("auth_$addr", false)
    private fun authorizeDevice(addr: String) = prefs.edit().putBoolean("auth_$addr", true).apply()

    // === Notifications ===

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(NOTIF_CHANNEL, "MeshTRX", NotificationManager.IMPORTANCE_LOW)
            channel.description = getString(R.string.notif_chan_service)
            nm.createNotificationChannel(channel)

            val priv = NotificationChannel(NOTIF_CHANNEL_PRIVATE,
                getString(R.string.notif_chan_private), NotificationManager.IMPORTANCE_HIGH)
            priv.description = getString(R.string.notif_chan_private_desc)
            priv.enableVibration(true)
            nm.createNotificationChannel(priv)

            val all = NotificationChannel(NOTIF_CHANNEL_ALL,
                getString(R.string.notif_chan_all), NotificationManager.IMPORTANCE_DEFAULT)
            all.description = getString(R.string.notif_chan_all_desc)
            nm.createNotificationChannel(all)
        }
    }

    /**
     * Notification about an incoming message. We stay silent when the person is already looking at
     * the app: a notification about what they see on the screen is noise.
     * Each sender gets their own notification, otherwise the second message overwrites
     * the first and "who wrote" gets lost.
     */
    private fun notifyIncomingMessage(msg: ChatMessage) {
        val mode = prefs.getInt(NOTIFY_PREF, NOTIFY_ALL)
        if (mode == NOTIFY_OFF) return
        if (mode == NOTIFY_PRIVATE && !msg.toMe) return
        if (ServiceState.appVisible.value == true) return

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra("open_chat", true)
        }
        val pi = PendingIntent.getActivity(this, msg.senderId.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val who = msg.senderName.ifEmpty { "TX-${msg.senderId}" }
        val title = if (msg.toMe) getString(R.string.notif_private_from, who)
                    else getString(R.string.notif_all_from, who)
        val notif = NotificationCompat.Builder(this,
                if (msg.toMe) NOTIF_CHANNEL_PRIVATE else NOTIF_CHANNEL_ALL)
            .setContentTitle(title)
            .setContentText(msg.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg.text))
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setPriority(if (msg.toMe) NotificationCompat.PRIORITY_HIGH
                         else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        // Notification ID: separate for each sender and separately for private and
        // common. Otherwise a silent message to the common chat overwrites a private one from the same
        // person — and these are two different conversations, only one of which makes a sound.
        val notifId = NOTIF_MSG_BASE + ((msg.senderId.hashCode() and 0x7F) shl 1) +
            (if (msg.toMe) 1 else 0)
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(notifId, notif)
        } catch (e: SecurityException) {
            // Notification permission not granted — that's the person's choice, not a failure
            Log.d(TAG, "notification not shown: no permission")
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val exit = PendingIntent.getService(this, 1,
            Intent(this, MeshTRXService::class.java).setAction(ACTION_EXIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        return NotificationCompat.Builder(this, NOTIF_CHANNEL)
            .setContentTitle("MeshTRX")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pi)
            .addAction(0, getString(R.string.exit_app), exit)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val notif = buildNotification(text)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, notif)
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT) {
            exitApp()
            return START_NOT_STICKY
        }
        goForeground()
        return super.onStartCommand(intent, flags, startId)
    }

    /** Whether there's a Bluetooth permission. Before Android 12 it's granted at install time. */
    fun hasBlePermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED

    // The "connected device" foreground service. Android 14+ closes the app
    // if it's started before the person has allowed Bluetooth — that's why RuStore
    // rejected 4.4.25: on first launch the permissions dialog is still open, while
    // the service has already started. Without the permission the service just lives bound to
    // the screen; MainActivity will start it again once the permission is given.
    //
    // Microphone: since Android 11 recording with the screen off is allowed only for a service
    // with the "microphone" type, and without it the PTT button on the node would go silent as soon as
    // the screen turned off. We add the type only when the microphone is already allowed — otherwise
    // Android 14 closes the app; if it's allowed later — the window will call us again.
    private var inForeground = false
    private var foregroundMic = false
    private fun hasMicPermission(): Boolean =
        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun goForeground() {
        val mic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMicPermission()
        if ((inForeground && (foregroundMic || !mic)) || !hasBlePermission()) return
        val notif = buildNotification("Starting...")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIF_ID, notif, type)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            inForeground = true
            foregroundMic = mic
        } catch (e: Exception) {
            Log.w(TAG, "foreground service not started: ${e.message}")
        }
    }

    /** Disconnect from the radio, remove the notification and stop. The window, if
     *  it's open, will close by itself — via ServiceState.exitRequested. */
    private fun exitApp() {
        disconnect()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
        inForeground = false
        ServiceState.exitRequested.postValue(true)
        stopSelf()
    }

    override fun onDestroy() {
        stopReconnect()
        try { unregisterReceiver(adapterReceiver) } catch (_: Exception) {}
        savePeers()
        saveFileTransfers()
        saveMessages()
        audioEngine.destroy()
        usbLink.stop()
        headsetPtt.disable()
        bleManager.disconnect()
        Log.d(TAG, "Service destroyed")
        super.onDestroy()
    }
}
