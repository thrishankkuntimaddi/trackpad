package com.thrishank.trackpad.hid

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.thrishank.trackpad.gesture.TrackpadOutput
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Registers this phone/tablet as a Bluetooth HID mouse+keyboard and streams reports to the
 * connected host (e.g. a Mac). All report sending happens on a dedicated thread with
 * motion coalescing, so the Bluetooth link never builds up a laggy queue.
 */
@SuppressLint("MissingPermission")
fun BluetoothDevice.safeName(): String = try {
    name ?: address
} catch (_: SecurityException) {
    address
}

@SuppressLint("MissingPermission")
object HidManager : TrackpadOutput, com.thrishank.trackpad.ui.KeyboardOutput {

    enum class State { OFF, STARTING, READY, CONNECTING, CONNECTED }

    fun interface Listener {
        fun onStateChanged(state: State, host: BluetoothDevice?, message: String)
    }

    private const val TAG = "HidManager"
    private const val PREFS = "hid"
    private const val KEY_LAST_HOST = "last_host"
    private const val MIN_REPORT_INTERVAL_MS = 8L
    private const val BOOT_ID_KEYBOARD = 1
    private const val BOOT_ID_MOUSE = 2

    private val main = Handler(Looper.getMainLooper())
    // High priority so reports never wait behind UI/GC work.
    private val txThread = HandlerThread("hid-tx", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val tx = Handler(txThread.looper)
    private val callbackExecutor = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArraySet<Listener>()

    private var appContext: Context? = null
    private var adapter: BluetoothAdapter? = null
    @Volatile private var hid: BluetoothHidDevice? = null
    private var proxyRequested = false
    @Volatile private var registered = false
    @Volatile private var registering = false
    /**
     * True when the host asked for the HID boot protocol (BIOS, some TVs/consoles). Boot hosts
     * ignore our report descriptor and only understand fixed reports: keyboard = ID 1 (8 bytes),
     * mouse = ID 2 (buttons, 8-bit X, 8-bit Y). Android doesn't convert, so we do.
     */
    @Volatile private var bootMode = false

    @Volatile var host: BluetoothDevice? = null
        private set
    @Volatile var state = State.OFF
        private set
    @Volatile var message = "Starting…"
        private set

    // --- tx-thread-only state ---
    private var buttons = 0
    private var heldModifiers = 0
    private var typingModifiers = 0
    private var typingKeys = IntArray(0)
    private var accX = 0f
    private var accY = 0f
    private var accWheel = 0f
    private var accPan = 0f
    private var flushScheduled = false
    private var lastSend = 0L
    private val flushRunnable = Runnable {
        flushScheduled = false
        sendMouse(force = false)
    }

    // ------------------------------------------------------------------ lifecycle

    fun addListener(l: Listener) {
        listeners.add(l)
        l.onStateChanged(state, host, message)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    /** Safe to call repeatedly (e.g. from onResume). */
    fun start(context: Context) {
        appContext = context.applicationContext
        val a = context.getSystemService(BluetoothManager::class.java)?.adapter
        adapter = a
        if (a == null) {
            setState(State.OFF, "This device has no Bluetooth")
            return
        }
        if (!a.isEnabled) {
            setState(State.OFF, "Bluetooth is off")
            return
        }
        if (proxyRequested) {
            // Android unregisters HID apps that drop to the background; re-register if so.
            val h = hid
            if (h != null && !registered && !registering) register(h)
            return
        }
        proxyRequested = true
        setState(State.STARTING, "Starting Bluetooth trackpad…")
        val ok = a.getProfileProxy(appContext, profileListener, BluetoothProfile.HID_DEVICE)
        if (!ok) {
            proxyRequested = false
            setState(State.OFF, "This device doesn't support the Bluetooth HID Device profile")
        }
    }

    /** Unregister completely (call when the user leaves the app for good). */
    fun stop() {
        val h = hid
        try {
            host?.let { h?.disconnect(it) }
            h?.unregisterApp()
        } catch (e: SecurityException) {
            Log.w(TAG, "stop", e)
        }
        h?.let { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) }
        hid = null
        host = null
        registered = false
        registering = false
        proxyRequested = false
        setState(State.OFF, "Stopped")
    }

    fun connect(device: BluetoothDevice) {
        val h = hid ?: return
        setState(State.CONNECTING, "Connecting to ${device.safeName()}…")
        try {
            if (!h.connect(device)) setState(State.READY, "Couldn't connect to ${device.safeName()}")
        } catch (e: SecurityException) {
            setState(State.READY, "Bluetooth permission missing")
        }
    }

    fun disconnect() {
        val d = host ?: return
        try {
            hid?.disconnect(d)
        } catch (_: SecurityException) {
        }
    }

    fun bondedDevices(): List<BluetoothDevice> = try {
        adapter?.bondedDevices?.toList()?.sortedBy { it.safeName() } ?: emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    private fun setState(s: State, msg: String) {
        state = s
        message = msg
        val h = host
        main.post { listeners.forEach { it.onStateChanged(s, h, msg) } }
    }

    private fun lastHost(): BluetoothDevice? {
        val addr = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.getString(KEY_LAST_HOST, null) ?: return null
        return try {
            adapter?.getRemoteDevice(addr)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun saveLastHost(d: BluetoothDevice) {
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString(KEY_LAST_HOST, d.address)?.apply()
    }

    // ------------------------------------------------------------------ Bluetooth callbacks

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            val h = proxy as BluetoothHidDevice
            hid = h
            register(h)
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            hid = null
            host = null
            registered = false
            registering = false
            proxyRequested = false
            setState(State.OFF, "Bluetooth HID service stopped")
        }
    }

    private fun register(h: BluetoothHidDevice) {
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "Pad Trackpad",
                "Multi-touch Bluetooth trackpad",
                "Trackpad App",
                BluetoothHidDevice.SUBCLASS1_COMBO,
                HidDescriptor.DESCRIPTOR,
            )
            val qos = BluetoothHidDeviceAppQosSettings(
                BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
                800, 9, 0, 11250, BluetoothHidDeviceAppQosSettings.MAX,
            )
            setState(State.STARTING, "Starting Bluetooth trackpad…")
            registering = true
            try {
                if (!h.registerApp(sdp, null, qos, callbackExecutor, hidCallback)) {
                    registering = false
                    setState(State.OFF, "Couldn't register the trackpad (is another HID app active?)")
                }
            } catch (e: SecurityException) {
                registering = false
                setState(State.OFF, "Bluetooth permission missing")
            }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            Log.i(TAG, "appStatus registered=$registered plugged=$pluggedDevice")
            this@HidManager.registered = registered
            registering = false
            if (!registered) {
                host = null
                setState(State.OFF, "Trackpad stopped — reopen the app to restart")
                return
            }
            setState(State.READY, "Ready — pair from your computer, or tap Connect")
            val target = pluggedDevice ?: lastHost()
            if (target != null && host == null) connect(target)
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, st: Int) {
            Log.i(TAG, "connection ${device.address} -> $st")
            when (st) {
                BluetoothProfile.STATE_CONNECTED -> {
                    bootMode = false
                    host = device
                    saveLastHost(device)
                    tx.post { resetReports() }
                    setState(State.CONNECTED, "Connected to ${device.safeName()}")
                }
                BluetoothProfile.STATE_CONNECTING ->
                    setState(State.CONNECTING, "Connecting to ${device.safeName()}…")
                BluetoothProfile.STATE_DISCONNECTED -> if (host == null || host == device) {
                    host = null
                    setState(State.READY, "Disconnected — tap Connect to reconnect")
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val size = if (bootMode) {
                if (id.toInt() == BOOT_ID_MOUSE) 3 else HidDescriptor.KEYBOARD_REPORT_SIZE
            } else when (id.toInt()) {
                HidDescriptor.ID_KEYBOARD -> HidDescriptor.KEYBOARD_REPORT_SIZE
                HidDescriptor.ID_CONSUMER -> HidDescriptor.CONSUMER_REPORT_SIZE
                else -> HidDescriptor.MOUSE_REPORT_SIZE
            }
            try {
                hid?.replyReport(device, type, id, ByteArray(size))
            } catch (_: SecurityException) {
            }
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            Log.i(TAG, "setProtocol $protocol")
            bootMode = protocol == BluetoothHidDevice.PROTOCOL_BOOT_MODE
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            try {
                hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            } catch (_: SecurityException) {
            }
        }
    }

    // ------------------------------------------------------------------ TrackpadOutput

    override fun move(dx: Float, dy: Float) {
        tx.post { accX += dx; accY += dy; scheduleFlush() }
    }

    override fun scroll(vertical: Float, horizontal: Float) {
        tx.post { accWheel += vertical; accPan += horizontal; scheduleFlush() }
    }

    override fun buttonDown(button: Int) {
        tx.post { buttons = buttons or button; sendMouse(force = true) }
    }

    override fun buttonUp(button: Int) {
        tx.post { buttons = buttons and button.inv(); sendMouse(force = true) }
    }

    override fun click(button: Int) {
        tx.post {
            buttons = buttons or button
            sendMouse(force = true)
            buttons = buttons and button.inv()
            sendMouse(force = true)
        }
    }

    override fun key(modifiers: Int, key: Int) {
        tx.post {
            sendKeyboard(heldModifiers or modifiers, key)
            sendKeyboard(heldModifiers, 0)
        }
    }

    override fun holdModifiers(modifiers: Int) {
        tx.post { heldModifiers = heldModifiers or modifiers; sendKeyboard(heldModifiers, 0) }
    }

    override fun releaseModifiers() {
        tx.post { heldModifiers = 0; sendKeyboard(0, 0) }
    }

    // ------------------------------------------------------------------ report sending (tx thread)

    private fun resetReports() {
        buttons = 0; heldModifiers = 0; typingModifiers = 0; typingKeys = IntArray(0)
        accX = 0f; accY = 0f; accWheel = 0f; accPan = 0f
    }

    private fun scheduleFlush() {
        if (flushScheduled) return
        flushScheduled = true
        val wait = (lastSend + MIN_REPORT_INTERVAL_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        tx.postDelayed(flushRunnable, wait)
    }

    private fun sendMouse(force: Boolean) {
        val boot = bootMode
        val limit = if (boot) 127 else 32767
        val x = accX.roundToInt().coerceIn(-limit, limit)
        val y = accY.roundToInt().coerceIn(-limit, limit)
        // Boot mice have no wheel; drop scroll instead of letting it pile up.
        val w = if (boot) 0 else accWheel.toInt().coerceIn(-127, 127)
        val p = if (boot) 0 else accPan.toInt().coerceIn(-127, 127)
        if (boot) { accWheel = 0f; accPan = 0f }
        accX -= x; accY -= y; accWheel -= w; accPan -= p
        if (!force && x == 0 && y == 0 && w == 0 && p == 0) return

        if (boot) {
            lastSend = SystemClock.uptimeMillis()
            send(BOOT_ID_MOUSE, byteArrayOf((buttons and 0x07).toByte(), x.toByte(), y.toByte()))
            if (accX.toInt() != 0 || accY.toInt() != 0) scheduleFlush()
            return
        }

        val r = ByteArray(HidDescriptor.MOUSE_REPORT_SIZE)
        r[0] = buttons.toByte()
        r[1] = (x and 0xFF).toByte()
        r[2] = ((x shr 8) and 0xFF).toByte()
        r[3] = (y and 0xFF).toByte()
        r[4] = ((y shr 8) and 0xFF).toByte()
        r[5] = w.toByte()
        r[6] = p.toByte()
        // Pace from when the send starts: sendReport is a blocking IPC that takes ~4-5 ms on
        // Android 13, and counting the interval after it returned dropped us to ~77 reports/s.
        lastSend = SystemClock.uptimeMillis()
        send(HidDescriptor.ID_MOUSE, r)
        // Anything left over (e.g. clamped values) goes out on the next frame.
        if (accX.toInt() != 0 || accY.toInt() != 0 || accWheel.toInt() != 0 || accPan.toInt() != 0) {
            scheduleFlush()
        }
    }

    override fun keyboardState(modifiers: Int, keys: IntArray) {
        val k = keys.copyOf()
        tx.post {
            typingModifiers = modifiers
            typingKeys = k
            sendKeyboardReport(heldModifiers or modifiers, k)
        }
    }

    override fun consumerTap(usage: Int) {
        consumerKey(usage)
        consumerKey(0)
    }

    override fun consumerKey(usage: Int) {
        tx.post {
            if (bootMode) return@post // boot protocol has no media keys
            send(HidDescriptor.ID_CONSUMER, byteArrayOf((usage and 0xFF).toByte(), ((usage shr 8) and 0xFF).toByte()))
        }
    }

    private fun sendKeyboard(modifiers: Int, key: Int) {
        sendKeyboardReport(modifiers or typingModifiers, if (key != 0) intArrayOf(key) else typingKeys)
    }

    private fun sendKeyboardReport(modifiers: Int, keys: IntArray) {
        val r = ByteArray(HidDescriptor.KEYBOARD_REPORT_SIZE)
        r[0] = modifiers.toByte()
        for (i in 0 until minOf(6, keys.size)) r[2 + i] = keys[i].toByte()
        // Same 8-byte layout in both protocols; only the ID differs.
        send(if (bootMode) BOOT_ID_KEYBOARD else HidDescriptor.ID_KEYBOARD, r)
    }

    private fun send(id: Int, report: ByteArray) {
        val h = hid ?: return
        val d = host ?: return
        val t0 = SystemClock.elapsedRealtimeNanos()
        try {
            h.sendReport(d, id, report)
        } catch (e: SecurityException) {
            Log.w(TAG, "sendReport", e)
        }
        if (com.thrishank.trackpad.BuildConfig.DEBUG) recordStat(t0)
    }

    // Debug-only latency stats, logged once a second while reports flow.
    private var statStart = 0L
    private var statCount = 0
    private var statSumUs = 0L
    private var statMaxUs = 0L
    private var statSlow = 0

    private fun recordStat(t0: Long) {
        val now = SystemClock.elapsedRealtimeNanos()
        val us = (now - t0) / 1000
        if (statCount == 0) statStart = now
        statCount++; statSumUs += us
        if (us > statMaxUs) statMaxUs = us
        if (us > 4000) statSlow++
        if (now - statStart >= 1_000_000_000L) {
            Log.i(TAG, "tx stats: ${statCount} reports/s, avg ${statSumUs / statCount}us, max ${statMaxUs}us, >4ms: $statSlow")
            statCount = 0; statSumUs = 0; statMaxUs = 0; statSlow = 0
        }
    }
}
