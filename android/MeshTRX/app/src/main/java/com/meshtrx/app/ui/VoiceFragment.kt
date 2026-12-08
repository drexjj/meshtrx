package com.meshtrx.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.switchmaterial.SwitchMaterial
import com.meshtrx.app.*
import com.meshtrx.app.model.*

class VoiceFragment : Fragment() {

    private val service: MeshTRXService? get() = (activity as? MainActivity)?.service
    private var targetId: String? = null   // null = broadcast
    private var targetName: String? = null
    private val voiceRecorder = VoiceRecorder(maxDurationSec = 10)

    /** The button is held after the talk time ran out: wait for it to be released. */
    private var pttBlockedUntilRelease = false
    private var updateTargetUiFn: (() -> Unit)? = null
    private var summaryTicker: Runnable? = null
    // Our own handler, not view.postDelayed: a delayed task can't be removed from a view
    // that's already detached from the window — it stayed in the queue and
    // fired on a destroyed screen. Xiaomi unloads the screens of a minimized
    // app, and a minute after minimizing it crashed.
    private val summaryHandler = android.os.Handler(android.os.Looper.getMainLooper())

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val v = inflater.inflate(R.layout.fragment_voice, c, false)

        val switchVox = v.findViewById<SwitchMaterial>(R.id.switchVox)
        val tvVoxState = v.findViewById<TextView>(R.id.tvVoxState)
        val tvStatusLine = v.findViewById<TextView>(R.id.tvStatusLine)
        val pttButton = v.findViewById<PttButtonView>(R.id.pttButton)
        val btnListenAll = v.findViewById<Button>(R.id.btnListenAll)
        val btnListenMy = v.findViewById<Button>(R.id.btnListenMy)
        val btnSelectTarget = v.findViewById<ImageButton>(R.id.btnSelectTarget)
        val tvTargetName = v.findViewById<TextView>(R.id.tvTargetName)
        val tvTargetSignal = v.findViewById<TextView>(R.id.tvTargetSignal)
        val tvDeliveryStatus = v.findViewById<TextView>(R.id.tvDeliveryStatus)
        val btnCall = v.findViewById<ImageButton>(R.id.btnCall)
        val rvRecent = v.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvRecentCalls)
        rvRecent.layoutManager = LinearLayoutManager(requireContext())

        // Speakerphone — on by default
        val btnSpeaker = v.findViewById<ImageButton>(R.id.btnSpeaker)
        val audioManager = requireContext().getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var speakerOn = true
        audioManager.isSpeakerphoneOn = true
        fun updateSpeakerIcon() {
            btnSpeaker.setImageResource(if (speakerOn) R.drawable.ic_speaker else R.drawable.ic_speaker_off)
            btnSpeaker.setBackgroundResource(if (speakerOn) R.drawable.btn_circle_green else R.drawable.btn_circle_gray)
        }
        updateSpeakerIcon()
        btnSpeaker.setOnClickListener {
            speakerOn = !speakerOn
            audioManager.isSpeakerphoneOn = speakerOn
            updateSpeakerIcon()
        }

        // Listen mode toggle
        fun updateListenButtons(mode: ListenMode) {
            val isAll = mode == ListenMode.ALL
            btnListenAll.setTextColor(if (isAll) Colors.accent else Colors.textMuted)
            btnListenAll.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (isAll) Colors.secondaryBg else Colors.elevated)
            btnListenMy.setTextColor(if (!isAll) Colors.accent else Colors.textMuted)
            btnListenMy.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (!isAll) Colors.secondaryBg else Colors.elevated)
        }
        btnListenAll.setOnClickListener {
            service?.setListenMode(ListenMode.ALL)
            updateListenButtons(ListenMode.ALL)
        }
        btnListenMy.setOnClickListener {
            service?.setListenMode(ListenMode.PRIVATE_ONLY)
            updateListenButtons(ListenMode.PRIVATE_ONLY)
        }
        updateListenButtons(ServiceState.listenMode.value ?: ListenMode.ALL)

        // === Recipient choice ===
        fun updateTargetUI() {
            // VOX is only for broadcast — deactivate it when there's a recipient
            if (targetId != null) {
                if (ServiceState.txMode.value == TxMode.VOX) {
                    service?.setTxMode(TxMode.PTT)
                    switchVox.isChecked = false
                }
                switchVox.isEnabled = false
            } else {
                val connected = ServiceState.connectionState.value == BleState.CONNECTED
                switchVox.isEnabled = connected
            }

            if (targetId == null) {
                tvTargetName.text = getString(R.string.general_channel)
                tvTargetName.setTextColor(Colors.secondary)
                tvTargetSignal.visibility = View.GONE
            } else {
                tvTargetName.text = targetName ?: "TX-$targetId"
                tvTargetName.setTextColor(Colors.greenAccent)
                // Find the peer and show the signal
                val shortTarget = targetId!!.takeLast(4)
                val peer = ServiceState.peers.value?.find { it.deviceId.endsWith(shortTarget) }
                if (peer != null) {
                    val agoMs = System.currentTimeMillis() - peer.lastSeenMs
                    val ago = agoMs / 1000
                    val agoStr = when {
                        ago < 60 -> "${ago}s"
                        ago < 3600 -> "${ago / 60}m"
                        else -> "${ago / 3600}h"
                    }
                    val isStale = agoMs > 15 * 60 * 1000 // >15 min
                    if (isStale) {
                        tvTargetSignal.text = "✗ ${agoStr}"
                        tvTargetSignal.setTextColor(Colors.redTx)
                        tvTargetName.setTextColor(Colors.textDim)
                    } else {
                        tvTargetSignal.text = "${formatRssi(peer.rssi)} / ${peer.snr}dB · $agoStr"
                        tvTargetSignal.setTextColor(Colors.rssiColor(peer.rssi))
                        tvTargetName.setTextColor(Colors.greenAccent)
                    }
                    tvTargetSignal.visibility = View.VISIBLE
                } else {
                    tvTargetSignal.visibility = View.GONE
                }
            }
        }

        updateTargetUiFn = { updateTargetUI() }

        btnSelectTarget.setOnClickListener {
            val sheet = FileDestPickerSheet()
            sheet.customTitle = getString(R.string.select_subscriber)
            sheet.onSelectedFull = { deviceId, name ->
                if (deviceId == null) {
                    targetId = null
                    targetName = null
                } else {
                    targetId = deviceId  // full ID (8 hex characters)
                    targetName = name
                }
                updateTargetUI()
            }
            sheet.show(parentFragmentManager, "target_picker")
        }

        // Call — the recipient is already chosen
        btnCall.setOnClickListener {
            if (targetId == null) {
                // All-call
                service?.bleManager?.send(byteArrayOf(BleManager.CMD_CALL_ALL.toByte()))
                service?.addRecentCall(RecentCall("BROADCAST", getString(R.string.general_channel), true, "ALL"))
                Toast.makeText(requireContext(), getString(R.string.call_general), Toast.LENGTH_SHORT).show()
            } else {
                // Private call to the chosen recipient
                val idBytes = targetId!!.padStart(8, '0').chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                val pkt = ByteArray(1 + 4)
                pkt[0] = BleManager.CMD_CALL_PRIVATE.toByte()
                System.arraycopy(idBytes, 0, pkt, 1, 4.coerceAtMost(idBytes.size))
                service?.bleManager?.send(pkt)
                service?.addRecentCall(RecentCall(targetId!!, targetName ?: "TX-$targetId", true, "PRIVATE",
                    rssi = ServiceState.rssi.value))
                Toast.makeText(requireContext(), "Call → ${targetName}", Toast.LENGTH_SHORT).show()
            }
        }

        // Auto-send when the recording limit is reached
        // Waves around the button during a private recording too: it bypasses AudioEngine,
        // and previously nobody showed the level — it seemed that recording wasn't happening
        voiceRecorder.onRmsLevel = { rms -> ServiceState.rmsLevel.postValue(rms) }
        voiceRecorder.onMaxReached = {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                sendBufferedVoice(tvStatusLine, tvDeliveryStatus, pttButton)
            }
        }

        // PTT — touch: broadcast = realtime, addressed = buffered
        pttButton.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (pttBlockedUntilRelease) {
                        // The talk time ran out, but the finger wasn't taken off the button. Until it's
                        // released we don't start a new transmission, otherwise the channel
                        // would be occupied by an endless series of ten-second
                        // chunks from one person.
                        return@setOnTouchListener true
                    }
                    if (targetId == null) {
                        // Broadcast: the usual realtime PTT
                        service?.pttDown()
                    } else {
                        // Addressed: a buffered recording
                        voiceRecorder.startRecording()
                        pttButton.state = PttButtonView.State.TX
                        tvStatusLine.text = "● recording..."
                        tvStatusLine.setTextColor(Colors.redTx)
                        tvDeliveryStatus.visibility = View.GONE
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pttBlockedUntilRelease = false
                    if (targetId == null) {
                        service?.pttUp()
                    } else {
                        // Stop recording, send
                        sendBufferedVoice(tvStatusLine, tvDeliveryStatus, pttButton)
                    }
                    true
                }
                else -> true
            }
        }

        // VOX switch
        switchVox.setOnCheckedChangeListener { _, isVox ->
            service?.setTxMode(if (isVox) TxMode.VOX else TxMode.PTT)
        }

        // === Observers ===
        ServiceState.connectionState.observe(viewLifecycleOwner) { state ->
            val connected = state == BleState.CONNECTED
            val playing = ServiceState.isPlayingVoice.value == true
            pttButton.isEnabled = connected && !playing
            switchVox.isEnabled = connected && targetId == null
            btnSelectTarget.isEnabled = connected
            btnCall.isEnabled = connected
        }

        ServiceState.isPlayingVoice.observe(viewLifecycleOwner) { playing ->
            val connected = ServiceState.connectionState.value == BleState.CONNECTED
            pttButton.isEnabled = connected && !playing
            if (playing) {
                pttButton.state = PttButtonView.State.RX
                tvStatusLine.text = "● playing..."
                tvStatusLine.setTextColor(Colors.blueAccent)
            } else if (ServiceState.isPttActive.value != true && ServiceState.isReceiving.value != true
                       && ServiceState.isReceivingFile.value != true) {
                val isVox = ServiceState.txMode.value == TxMode.VOX
                pttButton.state = if (isVox) PttButtonView.State.VOX_IDLE else PttButtonView.State.IDLE
                tvStatusLine.text = "● standby"
                tvStatusLine.setTextColor(Colors.greenDim)
            }
        }

        // Receiving an addressed voice file — lock PTT, show RX
        ServiceState.isReceivingFile.observe(viewLifecycleOwner) { receiving ->
            val connected = ServiceState.connectionState.value == BleState.CONNECTED
            val playing = ServiceState.isPlayingVoice.value == true
            pttButton.isEnabled = connected && !receiving && !playing
            if (receiving) {
                pttButton.state = PttButtonView.State.RX
                tvStatusLine.text = "● receiving..."
                tvStatusLine.setTextColor(Colors.blueAccent)
            } else if (!playing && ServiceState.isPttActive.value != true && ServiceState.isReceiving.value != true) {
                val isVox = ServiceState.txMode.value == TxMode.VOX
                pttButton.state = if (isVox) PttButtonView.State.VOX_IDLE else PttButtonView.State.IDLE
                tvStatusLine.text = "● standby"
                tvStatusLine.setTextColor(Colors.greenDim)
            }
        }

        // The remaining talk time: the person must see that the transmission will stop
        // by itself, not guess why they stopped being heard.
        ServiceState.pttSecondsLeft.observe(viewLifecycleOwner) { left ->
            pttButton.secondsLeft = left
            if (left != null && ServiceState.isPttActive.value == true) {
                tvStatusLine.text = "● transmitting… $left s left"
                tvStatusLine.setTextColor(if (left <= 3) Colors.amberAccent else Colors.redTx)
                if (left == 0) {
                    // The transmission was stopped by the limit, not by the person. In
                    // hold mode we wait until the button is released; in voice
                    // activation there's nothing to wait for — the button isn't held there.
                    val isVox = ServiceState.txMode.value == TxMode.VOX
                    pttBlockedUntilRelease = !isVox && pttButton.isPressed
                    tvStatusLine.text = if (isVox)
                        "● 10 s limit — take a pause"
                    else
                        "● 10 s limit — release the button"
                    tvStatusLine.setTextColor(Colors.amberAccent)
                }
            }
        }

        ServiceState.isPttActive.observe(viewLifecycleOwner) { active ->
            if (active) {
                val isVox = ServiceState.txMode.value == TxMode.VOX
                pttButton.state = if (isVox) PttButtonView.State.VOX_TX else PttButtonView.State.TX
                tvStatusLine.text = "● transmitting..."
                tvStatusLine.setTextColor(Colors.redTx)
            } else {
                val isVox = ServiceState.txMode.value == TxMode.VOX
                pttButton.state = if (isVox) PttButtonView.State.VOX_IDLE else PttButtonView.State.IDLE
                tvStatusLine.text = "● standby"
                tvStatusLine.setTextColor(Colors.greenDim)
            }
        }

        ServiceState.txMode.observe(viewLifecycleOwner) { mode ->
            val isVox = mode == TxMode.VOX
            pttButton.state = if (isVox) PttButtonView.State.VOX_IDLE else PttButtonView.State.IDLE
            tvVoxState.visibility = if (isVox) View.VISIBLE else View.GONE
        }

        ServiceState.voxState.observe(viewLifecycleOwner) { state ->
            tvVoxState.text = when (state) {
                VoxEngine.State.IDLE -> ""
                VoxEngine.State.ATTACK -> "..."
                VoxEngine.State.ACTIVE -> ">>> TX <<<"
                VoxEngine.State.HANGTIME -> "TX (pause)"
                else -> ""
            }
        }

        ServiceState.rmsLevel.observe(viewLifecycleOwner) { rms ->
            pttButton.rmsLevel = rms / 5000f
        }

        ServiceState.listenMode.observe(viewLifecycleOwner) { mode ->
            updateListenButtons(mode)
        }

        // === Info about an incoming broadcast call (bubble on the left) ===
        val layoutRxInfo = v.findViewById<View>(R.id.layoutRxInfo)
        val tvRxCallSign = v.findViewById<TextView>(R.id.tvRxCallSign)
        val tvRxSignal = v.findViewById<TextView>(R.id.tvRxSignal)
        val rxHideHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val rxHideRunnable = Runnable { layoutRxInfo.visibility = View.GONE }

        ServiceState.isReceiving.observe(viewLifecycleOwner) { receiving ->
            if (receiving) {
                // Show the bubble with the peer info on any reception
                layoutRxInfo.visibility = View.VISIBLE
                rxHideHandler.removeCallbacks(rxHideRunnable)
                pttButton.state = PttButtonView.State.RX
                tvStatusLine.text = "● receiving"
                tvStatusLine.setTextColor(Colors.blueAccent)
            } else if (ServiceState.isPttActive.value != true
                       && ServiceState.isPlayingVoice.value != true
                       && ServiceState.isReceivingFile.value != true) {
                val isVox = ServiceState.txMode.value == TxMode.VOX
                pttButton.state = if (isVox) PttButtonView.State.VOX_IDLE else PttButtonView.State.IDLE
                tvStatusLine.text = "● standby"
                tvStatusLine.setTextColor(Colors.greenDim)
                // Hide the bubble after 5 s
                rxHideHandler.removeCallbacks(rxHideRunnable)
                rxHideHandler.postDelayed(rxHideRunnable, 5000)
            }
        }
        ServiceState.lastRxCallSign.observe(viewLifecycleOwner) { name ->
            if (name.isNotEmpty()) tvRxCallSign.text = name
        }
        // There used to be an empty subscriber to lastRxDeviceId here. An empty lambda is one
        // shared object for the whole app, and when there became two voice screens
        // (the app was opened again on top of an open one), LiveData crashed:
        // «Cannot add the same observer with different lifecycles».

        // Item 2: auto-select the recipient only on an incoming PRIVATE call
        ServiceState.incomingCall.observe(viewLifecycleOwner) { call ->
            if (call != null && call.callType == CallType.PRIVATE) {
                val senderId = call.senderId
                if (senderId.isNotEmpty() && senderId != "00000000" && senderId != "0000") {
                    targetId = senderId  // full deviceId
                    targetName = call.callSign
                    updateTargetUI()
                }
            }
        }
        ServiceState.lastRxRssi.observe(viewLifecycleOwner) { rssi ->
            val snr = ServiceState.lastRxSnr.value ?: 0
            tvRxSignal.text = "${formatRssi(rssi)} / ${snr}dB"
            tvRxSignal.setTextColor(Colors.rssiColor(rssi))
        }

        fun refreshRecentList() {
            val calls = ServiceState.recentCalls.value ?: emptyList()
            val peers = ServiceState.peers.value ?: emptyList()
            val now = System.currentTimeMillis()
            // Update RSSI from peers, sort by time
            val updated = calls.take(20).map { call ->
                val peer = peers.find { it.deviceId.endsWith(call.deviceId.takeLast(4)) }
                if (peer != null) call.copy(rssi = peer.rssi, callSign = peer.callSign) else call
            }.sortedByDescending { it.timeMs }
            rvRecent.adapter = RecentCallAdapter(updated, now) { call -> redial(call) }
        }
        ServiceState.recentCalls.observe(viewLifecycleOwner) { refreshRecentList() }
        ServiceState.peers.observe(viewLifecycleOwner) { refreshRecentList() }

        // === Network summary at the top of the screen ===
        val tvSummaryNetwork = v.findViewById<TextView>(R.id.tvSummaryNetwork)
        val tvSummaryLast = v.findViewById<TextView>(R.id.tvSummaryLast)

        fun refreshSummary() {
            if (!isAdded || view == null) return
            // Stations heard are counted by the same period as the peer list:
            // a station that went silent an hour ago no longer takes part in the network.
            val timeoutMs = (ServiceState.peerTimeoutMin.value ?: 60) * 60_000L
            val now = System.currentTimeMillis()
            val live = ServiceState.peers.value.orEmpty().filter { now - it.lastSeenMs < timeoutMs }
            val repeater = live.find { it.isRepeater }
            tvSummaryNetwork.text = buildString {
                append(resources.getQuantityString(R.plurals.stations_heard, live.size, live.size))
                append(" · ")
                append(if (repeater != null)
                    getString(R.string.repeater_in_net, repeater.callSign, formatRssi(repeater.rssi))
                else getString(R.string.no_repeater))
            }

            // The last activity on air: who, when and at what level. The level
            // matters more than the name here — it shows whether a reply will reach.
            val last = live.maxByOrNull { it.lastSeenMs }
            tvSummaryLast.text = if (last == null) getString(R.string.air_quiet)
            else {
                val agoSec = ((now - last.lastSeenMs) / 1000).toInt()
                val ago = when {
                    agoSec < 60 -> getString(R.string.ago_sec, agoSec)
                    agoSec < 3600 -> getString(R.string.ago_min, agoSec / 60)
                    else -> getString(R.string.ago_hour, agoSec / 3600)
                }
                getString(R.string.last_activity, last.callSign, ago, formatRssi(last.rssi), last.snr)
            }
        }

        refreshSummary()
        ServiceState.peers.observe(viewLifecycleOwner) { refreshSummary() }
        // "A minute ago" ages by itself, without new events, so the line
        // is recalculated on the same timer as the list of recent calls.
        summaryTicker = object : Runnable {
            override fun run() {
                if (!isAdded || view == null) return
                refreshSummary()
                summaryHandler.postDelayed(this, 15_000)
            }
        }
        summaryHandler.postDelayed(summaryTicker!!, 15_000)

        // Update target info and the call sign when peers change
        ServiceState.peers.observe(viewLifecycleOwner) { peers ->
            if (targetId != null) {
                // Update the call sign from peers (it may have come from a beacon)
                val shortTarget = targetId!!.takeLast(4)
                val peer = peers?.find { it.deviceId.endsWith(shortTarget) }
                if (peer != null && !peer.callSign.startsWith("TX-")) {
                    targetName = peer.callSign
                }
                updateTargetUI()
            }
        }

        return v
    }

    override fun onDestroyView() {
        // The timer holds a reference to the view: if it's not removed, it will poke
        // the layout of an already destroyed screen.
        summaryTicker?.let { summaryHandler.removeCallbacks(it) }
        summaryTicker = null
        super.onDestroyView()
    }

    private fun sendBufferedVoice(tvStatusLine: TextView, tvDeliveryStatus: TextView, pttButton: PttButtonView) {
        val data = voiceRecorder.stopAndEncode()

        if (data == null || targetId == null) {
            pttButton.state = PttButtonView.State.IDLE
            tvStatusLine.text = "● standby"
            tvStatusLine.setTextColor(Colors.greenDim)
            return
        }

        // Gray button + "SENDING"
        pttButton.isEnabled = false
        pttButton.state = PttButtonView.State.SENDING
        tvStatusLine.text = "● sending..."
        tvStatusLine.setTextColor(Colors.amberAccent)
        tvDeliveryStatus.visibility = View.GONE

        val shortId = targetId!!.takeLast(4)
        val destMac = byteArrayOf(
            shortId.substring(0, 2).toInt(16).toByte(),
            shortId.substring(2, 4).toInt(16).toByte()
        )
        val fileName = "ptt_${System.currentTimeMillis()}.c2"
        service?.sendFile(fileName, 0x05, data, destMac, targetName) // FILE_TYPE_PTT_VOICE

        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            // We wait for the result from the radio: "delivered" or "didn't arrive". Previously we waited
            // exactly 15 s and wrote "not delivered", although through a wall with
            // re-requests delivery takes longer — the other person heard everything, but
            // the sender had a red status hanging. The service itself waits until the file
            // timeout and then marks the transfer as failed; here — up to 2 minutes.
            var delivered = false
            for (i in 0 until 240) {
                Thread.sleep(500)
                val transfers = ServiceState.fileTransfers.value
                val last = transfers?.firstOrNull { it.isOutgoing && it.fileName == fileName }
                if (last?.status == com.meshtrx.app.model.FileStatus.DONE) { delivered = true; break }
                if (last?.status == com.meshtrx.app.model.FileStatus.FAILED) break
                // After 15 s we give the button back — you can talk, the delivery result
                // will be shown when it arrives
                if (i == 30) handler.post {
                    pttButton.isEnabled = true
                    pttButton.state = PttButtonView.State.IDLE
                    tvStatusLine.text = "● delivering..."
                }
            }
            handler.post {
                // If during this time the person is already talking or listening again —
                // we don't touch the button and the status line
                val st = pttButton.state
                if (st != PttButtonView.State.IDLE && st != PttButtonView.State.SENDING) return@post
                pttButton.isEnabled = true
                pttButton.state = PttButtonView.State.IDLE
                if (delivered) {
                    tvStatusLine.text = "● delivered"
                    tvStatusLine.setTextColor(Colors.greenAccent)
                    handler.postDelayed({
                        tvStatusLine.text = "● standby"
                        tvStatusLine.setTextColor(Colors.greenDim)
                    }, 3000)
                } else {
                    tvStatusLine.text = "● not delivered"
                    tvStatusLine.setTextColor(Colors.redTx)
                    handler.postDelayed({
                        tvStatusLine.text = "● standby"
                        tvStatusLine.setTextColor(Colors.greenDim)
                    }, 5000)
                }
            }
        }.start()
    }

    private fun redial(call: RecentCall) {
        when (call.callType) {
            "ALL" -> {
                service?.bleManager?.send(byteArrayOf(BleManager.CMD_CALL_ALL.toByte()))
                service?.addRecentCall(call.copy(timeMs = System.currentTimeMillis()))
                // Reset the recipient to the common channel
                targetId = null
                targetName = null
            }
            "PRIVATE" -> {
                // Full deviceId (8 hex = 4 bytes) for the LoRa packet
                val fullId = call.deviceId.padStart(8, '0')
                val idBytes = fullId.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                val pkt = ByteArray(1 + 4)
                pkt[0] = BleManager.CMD_CALL_PRIVATE.toByte()
                System.arraycopy(idBytes, 0, pkt, 1, 4.coerceAtMost(idBytes.size))
                service?.bleManager?.send(pkt)
                service?.addRecentCall(call.copy(timeMs = System.currentTimeMillis()))
                // Set as the recipient for the dialog (full ID)
                targetId = call.deviceId
                targetName = call.callSign
            }
        }
        updateTargetUiFn?.invoke()
        Toast.makeText(requireContext(), getString(R.string.calling, call.callSign), Toast.LENGTH_SHORT).show()
    }

    inner class RecentCallAdapter(
        private val calls: List<RecentCall>,
        private val now: Long,
        private val onRedial: (RecentCall) -> Unit
    ) : androidx.recyclerview.widget.RecyclerView.Adapter<RecentCallAdapter.VH>() {

        inner class VH(view: View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {
            val tvIcon: TextView = view.findViewById(R.id.tvCallIcon)
            val tvName: TextView = view.findViewById(R.id.tvRecentName)
            val tvInfo: TextView = view.findViewById(R.id.tvRecentInfo)
            val btnCall: ImageButton = view.findViewById(R.id.btnRecentCall)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_recent_call, parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val call = calls[position]

            holder.tvIcon.text = if (call.isOutgoing) "→" else "←"
            val typeColor = when (call.callType) {
                "PRIVATE" -> Colors.greenAccent; "ALL" -> Colors.blueAccent
                "GROUP" -> Colors.amberAccent; "SOS" -> Colors.redAccent
                else -> Colors.textDim
            }
            holder.tvIcon.setTextColor(typeColor)

            val name = when {
                call.callType == "ALL" -> getString(R.string.general_channel)
                call.callType == "SOS" -> "SOS"
                call.groupName != null -> call.groupName
                else -> call.callSign
            }
            holder.tvName.text = name
            holder.tvName.setTextColor(Colors.textSecondary)

            val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(call.timeMs))
            val typeStr = when (call.callType) {
                "ALL" -> getString(R.string.call_type_all); "PRIVATE" -> getString(R.string.call_type_private); "GROUP" -> getString(R.string.call_type_group)
                else -> call.callType
            }
            val rssiStr = call.rssi?.let { " · ${formatRssi(it)}" } ?: ""

            // Check whether the peer is current (>15 min = link lost)
            val peer = ServiceState.peers.value?.find { it.deviceId.endsWith(call.deviceId.takeLast(4)) }
            val isStale = peer != null && (now - peer.lastSeenMs > 15 * 60 * 1000)
            val staleStr = if (isStale && call.callType != "ALL") " · ✗" else ""

            holder.tvInfo.text = "$time · $typeStr$rssiStr$staleStr"
            if (isStale && call.callType != "ALL") {
                holder.tvInfo.setTextColor(Colors.redTx)
                holder.tvName.setTextColor(Colors.textDim)
            } else {
                holder.tvInfo.setTextColor(Colors.textDim)
                holder.tvName.setTextColor(Colors.textSecondary)
            }

            holder.btnCall.setOnClickListener { onRedial(call) }
            holder.itemView.setOnClickListener { onRedial(call) }
        }

        override fun getItemCount() = calls.size
    }
}
