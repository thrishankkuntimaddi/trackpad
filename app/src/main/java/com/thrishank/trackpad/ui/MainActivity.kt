package com.thrishank.trackpad.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.CompoundButton
import android.widget.SeekBar
import android.widget.TextView
import com.thrishank.trackpad.R
import com.thrishank.trackpad.gesture.HostOs
import com.thrishank.trackpad.gesture.HostProfile
import com.thrishank.trackpad.hid.HidManager
import com.thrishank.trackpad.hid.safeName
import com.thrishank.trackpad.service.TrackpadService

@SuppressLint("MissingPermission")
class MainActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var statusText: TextView
    private lateinit var statusDot: View
    private lateinit var connectButton: Button
    private var askedNotifications = false
    private lateinit var trackpad: TrackpadView
    private lateinit var keyboard: KeyboardView
    private lateinit var keyboardButton: Button

    private fun setKeyboardVisible(visible: Boolean) {
        if (!visible) keyboard.releaseAll()
        keyboard.haptics = settings.haptics
        keyboard.sounds = settings.keySounds
        keyboard.setMediaKeys(settings.mediaKeys)
        keyboard.visibility = if (visible) View.VISIBLE else View.GONE
        trackpad.compact = visible
        keyboardButton.text = getString(if (visible) R.string.trackpad else R.string.keyboard)
    }

    private var lastHostAddress: String? = null

    /** Apply the computer type for [device], guessing from its name or asking once. */
    private fun applyHost(device: BluetoothDevice) {
        val saved = settings.hostOs(device.address)
        val os = saved ?: HostProfile.guess(device.safeName())
        if (os != null) {
            if (saved == null) settings.setHostOs(device.address, os)
            useHostOs(os)
        } else {
            askHostOs(device)
        }
    }

    private fun useHostOs(os: HostOs) {
        settings.config.host = HostProfile.of(os)
        keyboard.setHost(os)
    }

    private fun askHostOs(device: BluetoothDevice) {
        val options = HostOs.entries
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.which_computer, device.safeName()))
            .setItems(options.map { it.displayName }.toTypedArray()) { _, i ->
                settings.setHostOs(device.address, options[i])
                useHostOs(options[i])
            }
            .setOnDismissListener { hideSystemBars() }
            .show()
    }

    /** Some phones/tablets (Xiaomi, Huawei, OnePlus…) grab 3-finger touches for screenshots. Explain once. */
    private fun explainSystemGestures() {
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        if (prefs.getBoolean("explained_system_gestures", false)) return
        prefs.edit().putBoolean("explained_system_gestures", true).apply()
        AlertDialog.Builder(this)
            .setTitle(R.string.system_gesture_title)
            .setMessage(getString(R.string.system_gesture_msg, Build.MANUFACTURER))
            .setPositiveButton(R.string.open_settings) { _, _ ->
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                }
            }
            .setNegativeButton(android.R.string.ok, null)
            .setOnDismissListener { hideSystemBars() }
            .show()
    }

    private val hidListener = HidManager.Listener { state, host, message ->
        val os = settings.config.host.os
        statusText.text = if (state == HidManager.State.CONNECTED) "$message · ${os.displayName}" else message
        if (state == HidManager.State.CONNECTED && host != null && host.address != lastHostAddress) {
            lastHostAddress = host.address
            applyHost(host)
            statusText.text = "$message · ${settings.config.host.os.displayName}"
        }
        if (state != HidManager.State.CONNECTED) lastHostAddress = null
        val color = when (state) {
            HidManager.State.CONNECTED -> 0xFF34C759.toInt()
            HidManager.State.CONNECTING, HidManager.State.STARTING -> 0xFFFFCC00.toInt()
            HidManager.State.READY -> 0xFF0A84FF.toInt()
            HidManager.State.OFF -> 0xFFFF453A.toInt()
        }
        (statusDot.background as GradientDrawable).setColor(color)
        connectButton.text = getString(
            if (state == HidManager.State.CONNECTED) R.string.disconnect else R.string.connect,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        settings = Settings(this)
        statusText = findViewById(R.id.statusText)
        statusDot = findViewById(R.id.statusDot)
        connectButton = findViewById(R.id.btnConnect)

        trackpad = findViewById(R.id.trackpad)
        keyboard = findViewById(R.id.keyboard)
        keyboardButton = findViewById(R.id.btnKeyboard)
        trackpad.attach(HidManager, settings)
        trackpad.onToggleKeyboard = { setKeyboardVisible(keyboard.visibility != View.VISIBLE) }
        trackpad.onSystemGestureBlocked = { explainSystemGestures() }
        keyboard.output = HidManager
        keyboard.onSoundsToggled = { settings.setBoolean("keySounds", it) }
        keyboardButton.setOnClickListener { setKeyboardVisible(keyboard.visibility != View.VISIBLE) }
        findViewById<Button>(R.id.btnPair).setOnClickListener { pairNew() }
        connectButton.setOnClickListener {
            if (HidManager.state == HidManager.State.CONNECTED) HidManager.disconnect() else chooseHost()
        }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { showSettings() }

        statusDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        HidManager.addListener(hidListener)
        fitScreenWidth()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        fitScreenWidth()
    }

    /**
     * Phones (< 600dp wide) get the status on its own row and the four buttons sharing the full
     * width below it; tablets keep everything on one row. Done in code because rotation doesn't
     * recreate this activity, so layout-w600dp resources would never be re-picked.
     */
    private fun fitScreenWidth() {
        val narrow = resources.configuration.screenWidthDp < 600
        val d = resources.displayMetrics.density
        val topBar = findViewById<LinearLayout>(R.id.topBar)
        val statusRow = findViewById<View>(R.id.statusRow)
        val buttonRow = findViewById<LinearLayout>(R.id.buttonRow)
        topBar.orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        topBar.setPaddingRelative(((if (narrow) 12 else 20) * d).toInt(), (6 * d).toInt(), ((if (narrow) 4 else 12) * d).toInt(), 0)
        statusRow.layoutParams = LinearLayout.LayoutParams(
            if (narrow) LinearLayout.LayoutParams.MATCH_PARENT else 0,
            LinearLayout.LayoutParams.WRAP_CONTENT, if (narrow) 0f else 1f,
        )
        buttonRow.layoutParams = LinearLayout.LayoutParams(
            if (narrow) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        for (i in 0 until buttonRow.childCount) {
            val b = buttonRow.getChildAt(i) as Button
            b.layoutParams = LinearLayout.LayoutParams(
                if (narrow) 0 else LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, if (narrow) 1f else 0f,
            )
            b.textSize = if (narrow) 14f else 15f
            b.maxLines = 1
        }
        val margin = ((if (narrow) 8 else 16) * d).toInt()
        (trackpad.layoutParams as LinearLayout.LayoutParams).setMargins(margin, margin, margin, margin)
        trackpad.compactHints = narrow
        trackpad.requestLayout()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        ensureBluetoothAndStart()
    }

    override fun onDestroy() {
        HidManager.removeListener(hidListener)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ permissions / startup

    private fun missingPermissions(): Array<String> {
        if (Build.VERSION.SDK_INT < 31) return emptyArray()
        val perms = mutableListOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        if (Build.VERSION.SDK_INT >= 33 && !askedNotifications) perms += Manifest.permission.POST_NOTIFICATIONS
        return perms
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            .toTypedArray()
    }

    private fun ensureBluetoothAndStart() {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            requestPermissions(missing, REQ_PERMS)
            return
        }
        val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        if (adapter != null && !adapter.isEnabled) {
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        TrackpadService.start(this)
        HidManager.start(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        askedNotifications = true // optional: the trackpad works without the notification
        if (missingPermissions().isEmpty()) {
            ensureBluetoothAndStart()
        } else {
            statusText.text = getString(R.string.perm_denied)
        }
    }

    // ------------------------------------------------------------------ connection UI

    private fun pairNew() {
        if (missingPermissions().isNotEmpty()) return ensureBluetoothAndStart()
        startActivity(
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120),
        )
        val name = try {
            getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.name
        } catch (_: SecurityException) {
            null
        } ?: "this device"
        AlertDialog.Builder(this)
            .setTitle(R.string.pair_title)
            .setMessage(getString(R.string.pair_steps, name))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun chooseHost() {
        val devices = HidManager.bondedDevices()
        if (devices.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.no_hosts_title)
                .setMessage(R.string.no_hosts_msg)
                .setPositiveButton(R.string.pair_new) { _, _ -> pairNew() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_host)
            .setItems(devices.map { it.label() }.toTypedArray()) { _, i -> HidManager.connect(devices[i]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun BluetoothDevice.label(): String = "${safeName()}  ($address)"

    // ------------------------------------------------------------------ settings

    private fun showSettings() {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)

        fun slider(
            id: Int, valueId: Int, key: String, current: Float,
            min: Float, max: Float, step: Float, format: (Float) -> String,
        ) {
            val bar = view.findViewById<SeekBar>(id)
            val value = view.findViewById<TextView>(valueId)
            bar.max = ((max - min) / step).toInt()
            bar.progress = ((current - min) / step).toInt().coerceIn(0, bar.max)
            value.text = format(current)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p * step
                    value.text = format(v)
                    if (fromUser) settings.setFloat(key, v)
                }

                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        slider(R.id.pointerSpeed, R.id.pointerSpeedValue, "pointerDpi", settings.config.pointerDpi,
            min = 200f, max = 3200f, step = 50f) { "%.0f DPI".format(it) }
        slider(R.id.scrollSpeed, R.id.scrollSpeedValue, "scrollSpeed", settings.config.scrollSpeed,
            min = 0.25f, max = 3f, step = 0.05f) { "%.2f×".format(it) }

        mapOf(
            R.id.swTapToClick to "tapToClick",
            R.id.swTapToDrag to "tapToDrag",
            R.id.swThreeFingerDrag to "threeFingerDrag",
            R.id.swInvertScroll to "invertScroll",
            R.id.swInvertHorizontal to "invertHorizontalScroll",
            R.id.swMomentum to "momentumScroll",
            R.id.swHaptics to "haptics",
            R.id.swKeySounds to "keySounds",
            R.id.swShowTouches to "showTouches",
        ).forEach { (id, key) ->
            view.findViewById<CompoundButton>(id).apply {
                isChecked = settings.getBoolean(key)
                setOnCheckedChangeListener { _, checked ->
                    settings.setBoolean(key, checked)
                    keyboard.haptics = settings.haptics
                    keyboard.sounds = settings.keySounds
                }
            }
        }

        fun link(id: Int, url: Int) = view.findViewById<TextView>(id).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(getString(url))))
            } catch (_: Exception) {
            }
        }
        view.findViewById<TextView>(R.id.mediaKeysOption).setOnClickListener { showMediaKeyPicker() }
        link(R.id.linkPrivacy, R.string.privacy_url)
        link(R.id.linkTerms, R.string.terms_url)
        view.findViewById<TextView>(R.id.versionText).text =
            "Version ${com.thrishank.trackpad.BuildConfig.VERSION_NAME}"

        AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(view)
            .setPositiveButton(R.string.done, null)
            .setNeutralButton(getString(R.string.computer_type, settings.config.host.os.displayName)) { _, _ ->
                val h = HidManager.host
                if (h != null) askHostOs(h) else {
                    val options = HostOs.entries
                    AlertDialog.Builder(this)
                        .setTitle(R.string.computer_type_title)
                        .setItems(options.map { it.displayName }.toTypedArray()) { _, i -> useHostOs(options[i]) }
                        .show()
                }
            }
            .setOnDismissListener { hideSystemBars() }
            .show()
    }

    private fun showMediaKeyPicker() {
        val all = KeyboardView.MediaKey.entries
        val chosen = settings.mediaKeys
        val checked = BooleanArray(all.size) { all[it].name in chosen }
        AlertDialog.Builder(this)
            .setTitle(R.string.media_keys)
            .setMultiChoiceItems(all.map { "${it.label}   ${it.title}" }.toTypedArray(), checked) { _, i, on ->
                checked[i] = on
            }
            .setPositiveButton(R.string.done) { _, _ ->
                settings.mediaKeys = all.filterIndexed { i, _ -> checked[i] }.map { it.name }.toSet()
                keyboard.setMediaKeys(settings.mediaKeys)
            }
            .setOnDismissListener { hideSystemBars() }
            .show()
    }

    // ------------------------------------------------------------------ full screen

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                )
        }
    }

    private companion object {
        const val REQ_PERMS = 1
    }
}
