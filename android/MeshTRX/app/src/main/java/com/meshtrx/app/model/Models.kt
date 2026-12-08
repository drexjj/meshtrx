package com.meshtrx.app.model

import android.bluetooth.BluetoothDevice

enum class BleState { DISCONNECTED, SCANNING, CONNECTING, CONNECTED }
enum class TxMode { PTT, VOX }
enum class ListenMode { ALL, PRIVATE_ONLY }
// ACCEPTED — the recipient's radio accepted it, but it has no phone: the message waits
// on the radio and will be shown when the person connects (since 4.4.32).
enum class MessageStatus { SENDING, SENT, ACCEPTED, DELIVERED, FAILED }

data class ChatMessage(
    val id: Long,
    val text: String,
    val isOutgoing: Boolean,
    val senderId: String,      // who sent it (deviceId or "me")
    val senderName: String = "",// sender's call sign
    val destId: String? = null, // to whom (deviceId), null = broadcast
    val destName: String? = null,// recipient's call sign
    val rssi: Int?,
    val status: MessageStatus,
    val time: String,
    val timeMs: Long = System.currentTimeMillis(),
    val voicePath: String? = null,  // path to the voice message's .c2 file
    // The number under which the message went on air. The delivery confirmation comes
    // with it, and without it there's nothing to match the reply to the message with: the send
    // time has nothing to do with the number.
    val seq: Int? = null,
    // Whether the message was encrypted. null — the firmware is old and didn't say;
    // false with a key set means the message arrived unencrypted.
    val encrypted: Boolean? = null,
    // Arrived to us personally, not to the common chat. Not filled in for outgoing ones: there
    // the recipient is in destId anyway. Needed for notifications — a private message and
    // a common conversation are worth different things.
    val toMe: Boolean = false
)

data class Peer(
    val deviceId: String,
    val callSign: String,
    val rssi: Int,
    val snr: Int,
    val txPower: Int,
    val batteryPct: Int?,
    val lastSeenMs: Long,
    val lat: Double? = null,  // null if GPS is unavailable
    val lon: Double? = null,
    // The station works as a repeater — comes as a flag in the beacon. For a person
    // this is the main thing they want to know about the network: whether their voice will reach beyond
    // their own hearing range.
    val isRepeater: Boolean = false
)

const val KM_PER_MILE = 1.609344

/** A distance for display in US units: feet under a tenth of a mile, otherwise miles */
fun formatDistance(km: Double): String {
    val mi = km / KM_PER_MILE
    return if (mi < 0.1) "${Math.round(mi * 5280)} ft" else "%.1f mi".format(mi)
}

/** Haversine — distance in km between two coordinates */
fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val R = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
    return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
}

data class RecentCall(
    val deviceId: String,
    val callSign: String,
    val isOutgoing: Boolean,
    val callType: String,      // "ALL", "PRIVATE", "GROUP", "SOS"
    val groupName: String? = null,
    val rssi: Int? = null,
    val timeMs: Long = System.currentTimeMillis()
)

enum class CallType(val code: Int) {
    ALL(0), PRIVATE(1), GROUP(2), EMERGENCY(3);
    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: ALL
    }
}

data class IncomingCall(
    val callType: CallType,
    val senderId: String,
    val callSign: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val callSeq: Int,
    val rssi: Int = 0,
    val timeMs: Long = System.currentTimeMillis()
)

enum class FileStatus { PENDING, TRANSFERRING, DONE, FAILED }

data class FileTransfer(
    val sessionId: Int,
    val fileName: String,
    val fileType: Int,      // 0x01=photo, 0x02=text, 0x03=binary
    val totalSize: Int,
    val chunksTotal: Int,
    val chunksDone: Int,
    val isOutgoing: Boolean,
    val status: FileStatus,
    val timeMs: Long = System.currentTimeMillis(),
    val data: ByteArray? = null, // in memory (during transfer)
    val localPath: String? = null, // path to the file on disk
    val destMac: ByteArray? = null, // recipient (2 MAC bytes), null = broadcast
    val destName: String? = null // recipient name for display
) {
    /** Load the data: from RAM or from disk */
    fun loadData(): ByteArray? {
        if (data != null) return data
        val path = localPath ?: return null
        return try { java.io.File(path).readBytes() } catch (_: Exception) { null }
    }
}

data class ScanDevice(
    val device: BluetoothDevice,
    val rssi: Int
)

/** Signal level for a person.
 *
 *  Zero dBm isn't "no signal" but the top of the scale: the receiver computes the level as
 *  minus half of an unsigned number, so the value can't go above zero
 *  and hits it when the radios are next to each other. Showing a bare zero in that case
 *  would mislead in exactly the opposite way. */
fun formatRssi(rssi: Int): String = if (rssi >= 0) "≥0dBm" else "${rssi}dBm"
