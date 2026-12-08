package com.meshtrx.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.meshtrx.app.model.*
import com.meshtrx.app.ui.*

class MainActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLocale(newBase))
    }

    var service: MeshTRXService? = null
    private var bound = false

    // Tab screens. When the window is recreated (Xiaomi does this in the background, and
    // also on a theme or language change) the system restores them itself — we take
    // the restored ones instead of adding new ones on top: the duplicates kept living
    // separately, and the "Voice" screen's timer fired on an already detached one.
    private lateinit var voiceFragment: VoiceFragment
    private lateinit var messagesFragment: MessagesFragment
    private lateinit var filesFragment: FilesFragment
    private lateinit var mapFragment: MapFragment
    private lateinit var settingsFragment: SettingsFragment
    private lateinit var activeFragment: Fragment
    private var locationHelper: LocationHelper? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as MeshTRXService.LocalBinder).getService()
            bound = true
            // Auto-connect
            service?.autoConnect()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            bound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Theme (Main / Khaki) — before the window is created
        com.meshtrx.app.ui.Colors.apply(this)
        setTheme(com.meshtrx.app.ui.Colors.themeRes(this))
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        setContentView(R.layout.activity_main)
        CrashLog.offerReport(this)

        requestPermissions()

        // Service: bind right away, foreground mode — only with the Bluetooth permission
        startServiceIfAllowed()
        bindService(Intent(this, MeshTRXService::class.java), connection, Context.BIND_AUTO_CREATE)
        // Not tied to the lifecycle: a window in the background also holds the service
        // by binding, and until it's closed, the service won't stop.
        ServiceState.exitRequested.value = false
        ServiceState.exitRequested.observeForever(exitObserver)

        // Fragments
        val fm = supportFragmentManager
        val restored = fm.findFragmentByTag("voice") as? VoiceFragment
        if (restored != null) {
            voiceFragment = restored
            messagesFragment = fm.findFragmentByTag("messages") as MessagesFragment
            filesFragment = fm.findFragmentByTag("files") as FilesFragment
            mapFragment = fm.findFragmentByTag("map") as MapFragment
            settingsFragment = fm.findFragmentByTag("settings") as SettingsFragment
            activeFragment = listOf(voiceFragment, messagesFragment, filesFragment,
                mapFragment, settingsFragment).firstOrNull { !it.isHidden } ?: voiceFragment
        } else {
            voiceFragment = VoiceFragment()
            messagesFragment = MessagesFragment()
            filesFragment = FilesFragment()
            mapFragment = MapFragment()
            settingsFragment = SettingsFragment()
            activeFragment = voiceFragment
            fm.beginTransaction()
                .add(R.id.fragmentContainer, settingsFragment, "settings").hide(settingsFragment)
                .add(R.id.fragmentContainer, mapFragment, "map").hide(mapFragment)
                .add(R.id.fragmentContainer, filesFragment, "files").hide(filesFragment)
                .add(R.id.fragmentContainer, messagesFragment, "messages").hide(messagesFragment)
                .add(R.id.fragmentContainer, voiceFragment, "voice")
                .commit()
        }

        // GPS — starts after the permissions are granted
        locationHelper = LocationHelper(this)
        tryStartLocation()

        // BottomNav
        val bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)
        bottomNav.setOnItemSelectedListener { item ->
            openTab(item.itemId)
            val target = when (item.itemId) {
                R.id.nav_voice -> voiceFragment
                R.id.nav_messages -> messagesFragment
                R.id.nav_files -> filesFragment
                R.id.nav_map -> mapFragment
                R.id.nav_settings -> settingsFragment
                else -> voiceFragment
            }
            supportFragmentManager.beginTransaction()
                .hide(activeFragment).show(target).commit()
            activeFragment = target
            true
        }
        bottomNav.setOnItemReselectedListener { openTab(it.itemId) }
        // After the window is recreated we don't reset the counters — we only mark the tab
        openTab(bottomNav.selectedItemId, clear = false)

        // Counters on the tabs: unread — on "Chat", missed
        // calls — on "PTT" (the list of recent calls is there)
        fun showBadge(itemId: Int, n: Int) {
            if (n > 0) {
                val badge = bottomNav.getOrCreateBadge(itemId)
                badge.number = n
                badge.maxCharacterCount = 3
                badge.backgroundColor = Colors.redTx
                badge.badgeTextColor = android.graphics.Color.WHITE
                badge.isVisible = true
            } else {
                bottomNav.removeBadge(itemId)
            }
        }
        ServiceState.unreadMessages.observe(this) { showBadge(R.id.nav_messages, it) }
        ServiceState.missedCalls.observe(this) { showBadge(R.id.nav_voice, it) }

        // === Header observers ===
        val tvCallSign = findViewById<android.widget.TextView>(R.id.tvCallSign)
        val tvDeviceName = findViewById<android.widget.TextView>(R.id.tvDeviceName)
        val ivBleStatus = findViewById<android.widget.ImageView>(R.id.ivBleStatus)
        val ivBattery = findViewById<android.widget.ImageView>(R.id.ivBattery)
        val tvBattery = findViewById<android.widget.TextView>(R.id.tvBattery)

        ServiceState.callSign.observe(this) { cs ->
            tvCallSign.text = if (cs.isNotEmpty()) cs else "MeshTRX"
        }
        ServiceState.deviceName.observe(this) { tvDeviceName.text = it }
        val tvChannelInfo = findViewById<android.widget.TextView>(R.id.tvChannelInfo)
        fun showChannel() {
            val ch = ServiceState.currentChannel.value ?: 0
            val band = ServiceState.band.value ?: Band.DEFAULT
            tvChannelInfo.text = "CH $ch · ${band.mhz(ch)} MHz"
        }
        ServiceState.currentChannel.observe(this) { showChannel() }
        ServiceState.band.observe(this) { showChannel() }
        val tvUsbStatus = findViewById<android.widget.TextView>(R.id.tvUsbStatus)
        // The radio on a cable — the label USB instead of the Bluetooth icon
        fun showLink() {
            val connected = ServiceState.connectionState.value == com.meshtrx.app.model.BleState.CONNECTED
            val usb = connected && ServiceState.viaUsb.value == true
            ivBleStatus.visibility = if (usb) android.view.View.GONE else android.view.View.VISIBLE
            tvUsbStatus.visibility = if (usb) android.view.View.VISIBLE else android.view.View.GONE
            ivBleStatus.setImageResource(
                if (connected) R.drawable.ic_bluetooth else R.drawable.ic_bluetooth_off
            )
        }
        ServiceState.viaUsb.observe(this) { showLink() }
        ServiceState.connectionState.observe(this) { state ->
            val connected = state == com.meshtrx.app.model.BleState.CONNECTED
            showLink()
            // Hide the battery if not connected
            ivBattery.visibility = if (connected) android.view.View.VISIBLE else android.view.View.GONE
            tvBattery.visibility = if (connected) android.view.View.VISIBLE else android.view.View.GONE
        }
        ServiceState.batteryVoltage.observe(this) { voltage ->
            if (voltage > 0.5f) {
                tvBattery.text = "${"%.1f".format(voltage)}v"
                // Icon and color by voltage level
                val (iconRes, color) = when {
                    voltage >= 4.0f -> R.drawable.ic_battery_full to com.meshtrx.app.ui.Colors.greenAccent
                    voltage >= 3.8f -> R.drawable.ic_battery_75 to com.meshtrx.app.ui.Colors.greenAccent
                    voltage >= 3.6f -> R.drawable.ic_battery_50 to com.meshtrx.app.ui.Colors.amberAccent
                    voltage >= 3.4f -> R.drawable.ic_battery_25 to com.meshtrx.app.ui.Colors.redTx
                    else -> R.drawable.ic_battery_empty to com.meshtrx.app.ui.Colors.redTx
                }
                ivBattery.setImageResource(iconRes)
                ivBattery.setColorFilter(color)
                tvBattery.setTextColor(color)
            }
        }

        // Observers for dialogs (an Activity context is needed)
        ServiceState.showPinDialog.observe(this) { show ->
            if (show) {
                ServiceState.showPinDialog.value = false
                showPinDialog()
            }
        }

        ServiceState.showDevicePicker.observe(this) { show ->
            if (show) {
                ServiceState.showDevicePicker.value = false
                // Wait 5 s to collect all devices, then show them
                Handler(Looper.getMainLooper()).postDelayed({
                    val results = ServiceState.scanResults.value ?: emptyList()
                    service?.bleManager?.stopScan()
                    if (results.isNotEmpty()) {
                        showDevicePicker(results)
                    } else {
                        Toast.makeText(this, "No devices found", Toast.LENGTH_SHORT).show()
                        service?.disconnect()
                    }
                }, 5000)
            }
        }

        // Auto-connect on a regular scan (not the picker)
        ServiceState.scanResults.observe(this) { results ->
            if (results.isNotEmpty() &&
                ServiceState.connectionState.value == BleState.SCANNING &&
                ServiceState.showDevicePicker.value != true) {
                service?.bleManager?.stopScan()
                if (results.size == 1) {
                    service?.connect(results[0].device)
                } else {
                    showDevicePicker(results)
                }
            }
        }
    }

    /** Mark the open tab and reset its counter. */
    private fun openTab(itemId: Int, clear: Boolean = true) {
        val tab = when (itemId) {
            R.id.nav_messages -> ServiceState.Tab.MESSAGES
            R.id.nav_files -> ServiceState.Tab.FILES
            R.id.nav_map -> ServiceState.Tab.MAP
            R.id.nav_settings -> ServiceState.Tab.SETTINGS
            else -> ServiceState.Tab.VOICE
        }
        ServiceState.openTab.value = tab
        if (clear) when (tab) {
            ServiceState.Tab.MESSAGES -> ServiceState.clearUnread()
            ServiceState.Tab.VOICE -> ServiceState.clearMissedCalls()
            else -> {}
        }
    }

    override fun onResume() {
        super.onResume()
        // While the screen is in front of the person, message notifications aren't needed: they
        // see them in the chat. The service looks at this flag.
        ServiceState.appVisible.value = true
        // Came back to the app with the chat open — what arrived is already in front of the user
        if (ServiceState.openTab.value == ServiceState.Tab.MESSAGES) ServiceState.clearUnread()
        if (bound && ServiceState.connectionState.value == BleState.DISCONNECTED) {
            service?.autoConnect()
        }
        tryStartLocation()
    }

    override fun onPause() {
        super.onPause()
        ServiceState.appVisible.value = false
    }

    private fun tryStartLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED) {
            locationHelper?.start()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        tryStartLocation()
        startServiceIfAllowed()
        if (bound) service?.autoConnect()
    }

    // Android 14+ allows enabling the "connected device" foreground service
    // only after the Bluetooth permission, otherwise it closes the app. On
    // first launch the permissions dialog is still open — then the service starts from
    // onRequestPermissionsResult.
    private fun startServiceIfAllowed() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) return
        val serviceIntent = Intent(this, MeshTRXService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
    }

    private val exitObserver = androidx.lifecycle.Observer<Boolean> { exit ->
        if (exit == true) finishAndRemoveTask()
    }

    override fun onDestroy() {
        ServiceState.exitRequested.removeObserver(exitObserver)
        locationHelper?.stop()
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    // === Dialogs ===

    fun showConnectionMenu() {
        AlertDialog.Builder(this)
            .setTitle("Connect")
            .setItems(arrayOf("Find device", "New device (forget current)")) { _, which ->
                when (which) {
                    0 -> service?.startScan()
                    1 -> service?.forgetAndScan()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPinDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Enter the PIN shown on the device screen"
            maxLines = 1
        }
        AlertDialog.Builder(this)
            .setTitle("Device PIN")
            .setMessage("Enter the 4-digit code from the OLED display")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val pin = input.text.toString().toIntOrNull() ?: 0
                service?.submitPin(pin)
            }
            .setNegativeButton("Cancel") { _, _ -> service?.disconnect() }
            .setCancelable(false)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun showDevicePicker(results: List<ScanDevice>) {
        val names = results.map { "${it.device.name ?: "?"} (${it.rssi} dBm)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select a device")
            .setItems(names) { _, which -> service?.connect(results[which].device) }
            .setNegativeButton("Cancel") { _, _ -> service?.disconnect() }
            .setCancelable(false)
            .show()
    }

    private fun requestPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val needed = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 1)
        }
    }
}
