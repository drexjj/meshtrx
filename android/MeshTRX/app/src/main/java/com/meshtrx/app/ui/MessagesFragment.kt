package com.meshtrx.app.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.meshtrx.app.*
import com.meshtrx.app.model.*

/** Since this version the radio broadcasts a voice message to all (a file with address 0000). */
private const val VOICE_ALL_MIN_FW = "4.4.35"

class MessagesFragment : Fragment() {

    private val service: MeshTRXService? get() = (activity as? MainActivity)?.service

    private var destId: String? = null
    private var destName: String? = null
    private lateinit var tvDest: TextView
    private lateinit var rvMessages: RecyclerView
    private var currentFilter: String? = null // null = all
    private val voiceRecorder = VoiceRecorder()
    private val handler = Handler(Looper.getMainLooper())

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val v = inflater.inflate(R.layout.fragment_messages, c, false)

        val spinnerFilter = v.findViewById<Spinner>(R.id.spinnerFilter)
        rvMessages = v.findViewById(R.id.rvMessages)
        tvDest = v.findViewById(R.id.tvDest)
        val btnDest = v.findViewById<ImageButton>(R.id.btnDest)
        val etMessage = v.findViewById<EditText>(R.id.etMessage)
        val btnSend = v.findViewById<ImageButton>(R.id.btnSend)

        rvMessages.layoutManager = LinearLayoutManager(requireContext()).apply {
            stackFromEnd = true
        }

        // The limit is 84 bytes of UTF-8, as the firmware cuts it, not 84 characters: otherwise
        // Russian text longer than 42 letters was silently cut off on the radio
        val tvBytesLeft = v.findViewById<TextView>(R.id.tvBytesLeft)
        etMessage.filters = arrayOf(Utf8LimitFilter(MAX_TEXT_BYTES))
        etMessage.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val left = MAX_TEXT_BYTES - (s?.toString()?.toByteArray(Charsets.UTF_8)?.size ?: 0)
                tvBytesLeft.text = left.toString()
                tvBytesLeft.setTextColor(if (left < 10) Colors.redTx else Colors.textDim)
            }
        })

        // Sending
        btnSend.setOnClickListener {
            val text = etMessage.text.toString().trim()
            if (text.isNotEmpty() && text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES) {
                service?.sendTextMessage(text, destId, destName)
                etMessage.text.clear()
            }
        }

        // Voice message
        val btnVoice = v.findViewById<ImageButton>(R.id.btnVoice)
        val layoutRecording = v.findViewById<LinearLayout>(R.id.layoutRecording)
        val tvRecTime = v.findViewById<TextView>(R.id.tvRecTime)
        val pbRecLevel = v.findViewById<ProgressBar>(R.id.pbRecLevel)
        val tvRecCancel = v.findViewById<TextView>(R.id.tvRecCancel)

        fun updateVoiceButtonVisibility() {
            // The 🎤 button — both in the private chat and in the common channel (since firmware 4.4.35
            // the radio can broadcast a voice message to all). Previously it was only in the private one,
            // and people simply couldn't find it: they write to the common channel most often.
            val connected = ServiceState.connectionState.value == BleState.CONNECTED
            btnVoice.visibility = if (connected) View.VISIBLE else View.GONE
        }

        voiceRecorder.onTimeUpdate = { sec ->
            handler.post { tvRecTime.text = String.format("0:%02d", sec) }
        }
        voiceRecorder.onRmsLevel = { rms ->
            handler.post { pbRecLevel.progress = rms.coerceAtMost(5000) }
        }
        voiceRecorder.onMaxReached = {
            handler.post { finishVoiceRecording(layoutRecording, etMessage, btnSend, btnVoice) }
        }

        btnVoice.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    // Old firmware won't broadcast a voice message "to all" — the radios will drop it
                    if (destId == null && UpdateChecker.firmwareOlder(
                            ServiceState.firmwareVersion.value, VOICE_ALL_MIN_FW)) {
                        Toast.makeText(requireContext(),
                            getString(R.string.voice_all_needs_fw, VOICE_ALL_MIN_FW),
                            Toast.LENGTH_LONG).show()
                        return@setOnTouchListener true
                    }
                    // Start recording
                    voiceRecorder.startRecording()
                    layoutRecording.visibility = View.VISIBLE
                    etMessage.visibility = View.GONE
                    btnSend.visibility = View.GONE
                    tvRecTime.text = "0:00"
                    pbRecLevel.progress = 0
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    finishVoiceRecording(layoutRecording, etMessage, btnSend, btnVoice)
                    true
                }
                else -> false
            }
        }

        tvRecCancel.setOnClickListener {
            voiceRecorder.cancel()
            layoutRecording.visibility = View.GONE
            etMessage.visibility = View.VISIBLE
            btnSend.visibility = View.VISIBLE
        }

        // Recipient choice
        btnDest.setOnClickListener {
            val sheet = FileDestPickerSheet()
            sheet.onSelected = { mac, name ->
                if (mac == null) {
                    destId = null
                    destName = null
                    tvDest.text = getString(R.string.to_all)
                } else {
                    destId = String.format("%02X%02X", mac[0].toInt() and 0xFF, mac[1].toInt() and 0xFF)
                    destName = name
                    tvDest.text = getString(R.string.to_label, name)
                }
                updateVoiceButtonVisibility()
            }
            sheet.show(parentFragmentManager, "msg_dest")
        }

        // Filter
        v.findViewById<ImageButton>(R.id.btnClearChat).setOnClickListener {
            val count = ServiceState.messages.value?.size ?: 0
            if (count == 0) {
                Toast.makeText(requireContext(), getString(R.string.clear_chat_empty),
                    Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // We always ask: the conversation can't be restored, and it's stored
            // only on this phone — the other parties will keep their own copy.
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setMessage(getString(R.string.clear_chat_confirm))
                .setPositiveButton(getString(R.string.clear_chat)) { _, _ ->
                    ServiceState.messages.value = emptyList()
                    service?.saveMessages(emptyList())
                    Toast.makeText(requireContext(), getString(R.string.clear_chat_done),
                        Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
        }

        setupFilter(spinnerFilter)

        // Observers
        ServiceState.connectionState.observe(viewLifecycleOwner) { state ->
            val connected = state == BleState.CONNECTED
            btnSend.isEnabled = connected
            etMessage.isEnabled = connected
            btnDest.isEnabled = connected
            updateVoiceButtonVisibility()
        }

        ServiceState.messages.observe(viewLifecycleOwner) {
            updateFilterOptions(spinnerFilter)
            applyFilter()
        }

        return v
    }

    private fun finishVoiceRecording(layoutRecording: View, etMessage: View, btnSend: View, btnVoice: View) {
        val duration = voiceRecorder.getDurationSec()
        val data = voiceRecorder.stopAndEncode()
        layoutRecording.visibility = View.GONE
        etMessage.visibility = View.VISIBLE
        btnSend.visibility = View.VISIBLE

        if (data != null) {
            // Send through the file protocol; without a recipient — to all (0000)
            val destMac = destId?.let { id -> byteArrayOf(
                id.substring(0, 2).toInt(16).toByte(),
                id.substring(2, 4).toInt(16).toByte()
            ) }
            val fileName = "voice_${java.text.SimpleDateFormat("HHmm", java.util.Locale.getDefault())
                .format(java.util.Date())}.c2"
            // Save the .c2 to disk for playback
            val now = System.currentTimeMillis()
            val localPath = service?.saveVoiceData(fileName, now, data)

            service?.sendFile(fileName, 0x04, data, destMac, destName) // FILE_TYPE_VOICE = 0x04

            // Add to the chat as a voice message
            val msg = ChatMessage(
                id = now, text = "\uD83C\uDFA4 ${duration}s",
                isOutgoing = true, senderId = "me",
                senderName = ServiceState.callSign.value ?: "",
                destId = destId, destName = destName,
                rssi = null, status = MessageStatus.SENDING,
                time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date()),
                timeMs = now,
                voicePath = localPath
            )
            val list = ServiceState.messages.value?.toMutableList() ?: mutableListOf()
            list.add(msg)
            ServiceState.messages.postValue(list)
            service?.saveMessages(list)

            Toast.makeText(requireContext(),
                "Voice ${duration}s → ${destName ?: getString(R.string.to_all)}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupFilter(spinner: Spinner) {
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val item = parent?.getItemAtPosition(pos) as? String ?: return
                currentFilter = if (item == getString(R.string.all)) null else item
                applyFilter()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        updateFilterOptions(spinner)
    }

    private fun updateFilterOptions(spinner: Spinner) {
        val msgs = ServiceState.messages.value ?: emptyList()
        val contacts = mutableSetOf<String>()
        msgs.forEach { m ->
            if (!m.isOutgoing && m.senderId != "??") {
                contacts.add(m.senderName.ifEmpty { "TX-${m.senderId}" })
            }
            if (m.isOutgoing && m.destName != null) {
                contacts.add(m.destName)
            }
        }
        val items = mutableListOf(getString(R.string.all))
        items.addAll(contacts.sorted())

        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, items)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter

        // Restore the selection
        val idx = items.indexOf(currentFilter ?: getString(R.string.all))
        if (idx >= 0) spinner.setSelection(idx)
    }

    private fun applyFilter() {
        val msgs = ServiceState.messages.value ?: emptyList()
        val filtered = if (currentFilter == null) {
            msgs
        } else {
            msgs.filter { m ->
                if (m.isOutgoing) {
                    m.destName == currentFilter
                } else {
                    val name = m.senderName.ifEmpty { "TX-${m.senderId}" }
                    name == currentFilter
                }
            }
        }
        rvMessages.adapter = MessageAdapter(filtered)
        if (filtered.isNotEmpty()) {
            rvMessages.scrollToPosition(filtered.size - 1)
        }
    }

    // === Adapter ===

    inner class MessageAdapter(
        private val messages: List<ChatMessage>
    ) : RecyclerView.Adapter<MessageAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val bubbleLayout: View = view.findViewById(R.id.bubbleLayout)
            val tvSender: TextView = view.findViewById(R.id.tvSender)
            val tvText: TextView = view.findViewById(R.id.tvText)
            val tvMeta: TextView = view.findViewById(R.id.tvMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val msg = messages[position]
            val params = holder.bubbleLayout.layoutParams as FrameLayout.LayoutParams

            if (msg.isOutgoing) {
                // Outgoing — on the right, blue bubble
                params.gravity = Gravity.END
                params.marginStart = 48.dp()
                params.marginEnd = 0
                holder.bubbleLayout.setBackgroundResource(R.drawable.bubble_outgoing)
                holder.tvSender.visibility = View.GONE
            } else {
                // Incoming — on the left, gray bubble
                params.gravity = Gravity.START
                params.marginStart = 0
                params.marginEnd = 48.dp()
                holder.bubbleLayout.setBackgroundResource(R.drawable.bubble_incoming)
                holder.tvSender.visibility = View.VISIBLE
                holder.tvSender.text = msg.senderName.ifEmpty { "TX-${msg.senderId}" }
            }
            holder.bubbleLayout.layoutParams = params

            holder.tvText.text = msg.text

            // Voice message — a play button
            if (msg.voicePath != null) {
                holder.tvText.setCompoundDrawablesWithIntrinsicBounds(
                    android.R.drawable.ic_media_play, 0, 0, 0)
                holder.tvText.compoundDrawablePadding = 8
                holder.bubbleLayout.setOnClickListener {
                    service?.playVoiceFile(msg.voicePath)
                }
            } else {
                holder.tvText.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
                holder.bubbleLayout.setOnClickListener(null)
            }

            // Meta line: time + recipient + RSSI + delivery status
            val rssiStr = msg.rssi?.let { " " + formatRssi(it) } ?: ""
            // When the radio also listens to unencrypted traffic, the person must see what
            // exactly arrived unencrypted — otherwise protected and unprotected look the same.
            val openMark = if (msg.encrypted == false &&
                    !ServiceState.keyFingerprint.value.isNullOrEmpty())
                " " + getString(R.string.msg_open) else ""
            val destStr = if (msg.isOutgoing && msg.destName != null) " → ${msg.destName}" else ""
            val statusStr = if (msg.isOutgoing && msg.destId != null) {
                when (msg.status) {
                    MessageStatus.SENDING -> " \u23F3"    // ⏳ waiting for confirmation
                    MessageStatus.DELIVERED -> " \u2713"  // ✓ the recipient confirmed
                    // The recipient's radio accepted it, but the person hasn't seen it yet: their phone
                    // isn't connected to it. In words, not an icon — a check mark here
                    // would promise more than what happened.
                    MessageStatus.ACCEPTED -> " " + getString(R.string.msg_accepted)
                    // ↑ — went out on air, no confirmation. Not the same as
                    // "not delivered": the reply itself may have been lost.
                    MessageStatus.SENT -> " \u2191"       // ↑
                    MessageStatus.FAILED -> " \u2717"     // ✗
                    else -> ""
                }
            } else if (msg.isOutgoing && msg.status == MessageStatus.FAILED) {
                " \u2717"   // a common message didn't even reach our own radio
            } else ""
            val metaBase = "${msg.time}$destStr$rssiStr"
            if (openMark.isNotEmpty()) {
                val full = "$metaBase$openMark$statusStr"
                val span = android.text.SpannableString(full)
                val start = metaBase.length
                val end = start + openMark.length
                span.setSpan(android.text.style.ForegroundColorSpan(Colors.redTx),
                    start, end, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                holder.tvMeta.text = span
            } else {
                holder.tvMeta.text = "$metaBase$statusStr"
            }

            // Status color
            if (msg.isOutgoing && msg.status == MessageStatus.FAILED) {
                holder.tvMeta.setTextColor(Colors.redTx)
            } else if (msg.isOutgoing && msg.status == MessageStatus.DELIVERED) {
                holder.tvMeta.setTextColor(Colors.greenAccent)
            } else if (msg.isOutgoing && msg.status == MessageStatus.ACCEPTED) {
                holder.tvMeta.setTextColor(Colors.amberAccent)
            } else {
                holder.tvMeta.setTextColor(Colors.textDim)
            }

            // Retry on tapping a FAILED message
            if (msg.isOutgoing && msg.status == MessageStatus.FAILED && msg.voicePath == null) {
                // Text — resend
                holder.bubbleLayout.setOnClickListener {
                    service?.sendTextMessage(msg.text, msg.destId, msg.destName)
                    Toast.makeText(requireContext(), "Retry...", Toast.LENGTH_SHORT).show()
                }
            } else if (msg.isOutgoing && msg.status == MessageStatus.FAILED && msg.voicePath != null) {
                // Voice message — resend the file
                holder.bubbleLayout.setOnClickListener {
                    val file = java.io.File(msg.voicePath)
                    if (file.exists() && msg.destId != null) {
                        val data = file.readBytes()
                        val destMac = byteArrayOf(
                            msg.destId.substring(0, 2).toInt(16).toByte(),
                            msg.destId.substring(2, 4).toInt(16).toByte()
                        )
                        service?.sendFile("voice_retry.c2", 0x04, data, destMac, msg.destName)
                        Toast.makeText(requireContext(), "Retry voice...", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        override fun getItemCount() = messages.size

        private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
    }
}

/** How many bytes of text fit into a packet: as many as the firmware takes (main.cpp, SEND_MESSAGE) */
private const val MAX_TEXT_BYTES = 84

/**
 * Doesn't allow typing more than maxBytes in UTF-8. A paste that doesn't fit
 * is trimmed at whole characters — half of a Russian letter won't go on air.
 */
private class Utf8LimitFilter(private val maxBytes: Int) : android.text.InputFilter {
    override fun filter(source: CharSequence, start: Int, end: Int,
                        dest: android.text.Spanned, dstart: Int, dend: Int): CharSequence? {
        val kept = dest.subSequence(0, dstart).toString() + dest.subSequence(dend, dest.length)
        val room = maxBytes - kept.toByteArray(Charsets.UTF_8).size
        val insert = source.subSequence(start, end).toString()
        if (insert.toByteArray(Charsets.UTF_8).size <= room) return null   // fits entirely
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < insert.length) {
            val cp = insert.codePointAt(i)
            val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (used + n > room) break
            sb.appendCodePoint(cp); used += n; i += Character.charCount(cp)
        }
        return sb.toString()
    }

}
