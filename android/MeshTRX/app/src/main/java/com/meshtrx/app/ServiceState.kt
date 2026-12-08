package com.meshtrx.app

import androidx.lifecycle.MutableLiveData
import com.meshtrx.app.model.*

/**
 * Singleton — the single source of state.
 * The Service writes, Fragments read via observe.
 */
object ServiceState {
    val connectionState = MutableLiveData(BleState.DISCONNECTED)
    val currentChannel = MutableLiveData(0)
    val rssi = MutableLiveData(0)
    val snr = MutableLiveData(0)
    val isPttActive = MutableLiveData(false)
    // How many seconds of talk are left; null — no transmission in progress
    val pttSecondsLeft = MutableLiveData<Int?>(null)
    val txMode = MutableLiveData(TxMode.PTT)
    val listenMode = MutableLiveData(ListenMode.ALL)
    val voxState = MutableLiveData(VoxEngine.State.IDLE)
    val messages = MutableLiveData<List<ChatMessage>>(emptyList())
    val peers = MutableLiveData<List<Peer>>(emptyList())
    val scanResults = MutableLiveData<List<ScanDevice>>(emptyList())
    val deviceName = MutableLiveData("")
    /** The radio is connected by cable, not over Bluetooth */
    val viaUsb = MutableLiveData(false)
    val callSign = MutableLiveData("")  // call sign (from settings or from a beacon)
    val rmsLevel = MutableLiveData(0)
    val statusMessage = MutableLiveData("Not connected")
    val batteryVoltage = MutableLiveData(0f)
    val myLat = MutableLiveData<Double?>(null)
    val myLon = MutableLiveData<Double?>(null)

    val peerTimeoutMin = MutableLiveData(60)
    val fileHistoryDays = MutableLiveData(30) // days to keep the file history
    val messageHistoryDays = MutableLiveData(30) // days to keep the message history
    val rxVolume = MutableLiveData(200) // receive volume 0-300 (100=normal, 200=x2, 300=x3)
    val messageFilter = MutableLiveData<String?>(null) // null=all, senderId=filter
    // Whether the person is looking at the app right now. The service uses it to decide
    // whether to show a notification about an incoming message: reporting what's already on
    // the screen is noise. Set in MainActivity on onResume/onPause.
    val appVisible = MutableLiveData(false)
    // The person pressed "Exit" in the notification: the window closes, the service is already stopped
    val exitRequested = MutableLiveData(false)
    val recentCalls = MutableLiveData<List<RecentCall>>(emptyList())

    // Counters on the tabs: unread messages ("Chat") and missed
    // calls ("PTT"). The open tab is the one currently on screen; what arrives
    // in the open tab on a visible screen, the person already sees.
    enum class Tab { VOICE, MESSAGES, FILES, MAP, SETTINGS }
    val openTab = MutableLiveData(Tab.VOICE)
    val unreadMessages = MutableLiveData(0)
    val missedCalls = MutableLiveData(0)
    private val unreadN = java.util.concurrent.atomic.AtomicInteger(0)
    private val missedN = java.util.concurrent.atomic.AtomicInteger(0)

    private fun onScreen(tab: Tab) = appVisible.value == true && openTab.value == tab

    fun addUnread() {
        if (onScreen(Tab.MESSAGES)) return
        unreadMessages.postValue(unreadN.incrementAndGet())
    }

    fun clearUnread() {
        unreadN.set(0); unreadMessages.postValue(0)
    }

    // The end of a call is seen both by the call screen (30 seconds without an answer) and by the service
    // (the radio reported "time ran out"): one call is counted once.
    @Volatile private var lastMissed = ""

    fun addMissedCall(call: IncomingCall) {
        val key = "${call.senderId}:${call.callSeq}:${call.timeMs}"
        if (key == lastMissed) return
        lastMissed = key
        missedCalls.postValue(missedN.incrementAndGet())
    }

    fun clearMissedCalls() {
        missedN.set(0); missedCalls.postValue(0)
    }

    val fileTransfers = MutableLiveData<List<FileTransfer>>(emptyList())
    val incomingCall = MutableLiveData<IncomingCall?>(null)
    val callActive = MutableLiveData(false)

    // The last received peer (PTT screen)
    val lastRxCallSign = MutableLiveData("")
    val lastRxDeviceId = MutableLiveData("")
    val lastRxRssi = MutableLiveData(0)
    val lastRxSnr = MutableLiveData(0)
    val isReceiving = MutableLiveData(false)
    val isPlayingVoice = MutableLiveData(false) // playback of an addressed voice message
    val isReceivingFile = MutableLiveData(false) // receiving a file (addressed PTT etc.)

    // Noise level per channel after a scan: "channel → dBm" pairs.
    // Empty until the person asks to listen to the air.
    val channelNoise = MutableLiveData<List<Int>>(emptyList())
    val channelBest = MutableLiveData(-1)
    // The key fingerprint — four characters used to check that everyone has the same one.
    // An empty string means the air is unencrypted.
    val keyFingerprint = MutableLiveData("")
    // The radio's firmware version. An empty string means "the radio didn't say": that's how
    // devices before 4.4.22 answer, where the firmware had no version at all.
    val firmwareVersion = MutableLiveData("")
    // How many packets nearby the radio couldn't decrypt with its key. Zero —
    // either everyone is ours, or it's quiet nearby; growing — means the keys have diverged.
    val alienPackets = MutableLiveData(0)
    // Whether the radio listens to unencrypted traffic when a key is set
    val hearPlaintext = MutableLiveData(false)
    // The radio's frequency grid: the firmware reports it after the version (since 4.4.34).
    // Until it does — we assume the US915 grid this build's firmware uses.
    val band = MutableLiveData(Band.DEFAULT)
    // The settings currently in the radio (the reply to the settings request).
    // null — the radio hasn't answered yet.
    val deviceTxPower = MutableLiveData<Int?>(null)
    val deviceDutyCycle = MutableLiveData<Boolean?>(null)
    val deviceBeaconSec = MutableLiveData<Int?>(null)

    // Events (one-shot) — the UI subscribes
    val showPinDialog = MutableLiveData(false)
    val showDevicePicker = MutableLiveData(false)
}

/** The radio's channel grid: the frequency of channel n = base + n*step. */
data class Band(val baseKhz: Int, val stepKhz: Int, val count: Int,
                val maxDbm: Int, val minDbm: Int) {
    fun freqMhz(ch: Int): Double = (baseKhz + ch.toLong() * stepKhz) / 1000.0
    val is433: Boolean get() = baseKhz < 500_000
    // Europe's 868 band: above 14 dBm (25 mW) the settings show a warning.
    val isEu868: Boolean get() = baseKhz in 863_000..870_000
    // A grid on whole 10 kHz steps (868) needs two decimals; 902.125 or 433.225 need three.
    fun mhz(ch: Int): String =
        (if (baseKhz % 10 != 0 || stepKhz % 10 != 0) "%.3f" else "%.2f").format(freqMhz(ch))
    fun label(ch: Int): String = "CH $ch — ${mhz(ch)} MHz"

    companion object {
        // A limit of 28 — like the V4 with an amplifier: firmware before 4.4.34 doesn't
        // report the grid, and the slider shouldn't cut their power. A V3 radio
        // will clip the excess to its 22 dBm by itself.
        val EU868 = Band(863_150, 300, 23, 28, -9)
        // US915 (FCC Part 15): 104 channels of 250 kHz, 902.125–927.875 MHz
        val US915 = Band(902_125, 250, 104, 28, -9)
        val DEFAULT = US915
    }
}
