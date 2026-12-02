package com.thrishank.trackpad.gesture

import kotlin.math.abs
import kotlin.math.hypot

/** One finger currently on the surface. Coordinates are in screen pixels. */
data class Touch(val id: Int, val x: Float, val y: Float)

fun interface Cancellable {
    fun cancel()
}

/** Abstracts time + delayed callbacks so the engine can be unit tested. */
interface Scheduler {
    fun now(): Long
    fun postDelayed(delayMs: Long, block: () -> Unit): Cancellable
}

/** User-tunable behaviour. Read on every event, so changes apply live. */
class TrackpadConfig {
    /** Pointer counts sent per physical inch of finger travel (like a mouse's DPI). */
    var pointerDpi = 600f
    var scrollSpeed = 1.0f
    var invertScroll = false
    var invertHorizontalScroll = false
    var tapToClick = true
    /** Off by default: when on, single clicks wait ~180 ms to see if a drag follows. */
    var tapToDrag = false
    var threeFingerDrag = false
    var momentumScroll = true

    /** Which computer we're controlling; decides shortcuts and scroll direction. */
    var host: HostProfile = HostProfile.MAC
}

/** HID mouse buttons. */
object Buttons {
    const val LEFT = 0x01
    const val RIGHT = 0x02
    const val MIDDLE = 0x04
}

/** HID keyboard modifier bits. */
object Mods {
    const val CTRL = 0x01
    const val SHIFT = 0x02
    const val ALT = 0x04
    const val CMD = 0x08
}

/** HID keyboard usage codes (page 0x07) used by gestures. */
object Keys {
    const val TAB = 0x2B
    const val A = 0x04
    const val D = 0x07
    const val H = 0x0B
    const val S = 0x16
    const val ONE = 0x1E
    const val LEFT_BRACKET = 0x2F
    const val RIGHT_BRACKET = 0x30
    const val SPACE = 0x2C
    const val MINUS = 0x2D
    const val EQUAL = 0x2E
    const val F11 = 0x44
    const val RIGHT = 0x4F
    const val LEFT = 0x50
    const val DOWN = 0x51
    const val UP = 0x52
    const val W = 0x1A
    const val ESC = 0x29
    const val F1 = 0x3A
    const val F2 = 0x3B
    const val F9 = 0x42
    const val F12 = 0x45
    const val PAGE_UP = 0x4B
    const val PAGE_DOWN = 0x4E
}

/** Where gesture results go (implemented by the Bluetooth HID sender). */
interface TrackpadOutput {
    /** Relative pointer motion in HID counts (fractional values are accumulated). */
    fun move(dx: Float, dy: Float)

    /** Scroll in wheel ticks; positive vertical = wheel up, positive horizontal = pan right. */
    fun scroll(vertical: Float, horizontal: Float)
    fun buttonDown(button: Int)
    fun buttonUp(button: Int)
    fun click(button: Int)
    fun key(modifiers: Int, key: Int)
    fun holdModifiers(modifiers: Int)
    fun releaseModifiers()

    /** Press and release one Consumer Page key (e.g. ChromeOS "show windows"). */
    fun consumerTap(usage: Int) {}
}

/** Feedback for the UI: a short label and whether to buzz. */
fun interface GestureListener {
    fun onGesture(label: String, haptic: Boolean)
}

/**
 * Turns raw multi-touch frames into Mac-trackpad style actions.
 *
 * Call [update] with the full set of fingers currently down after every touch event
 * (an empty list means all fingers lifted).
 */
class GestureEngine(
    private val out: TrackpadOutput,
    private val config: TrackpadConfig,
    private val density: Float,
    private val scheduler: Scheduler,
    /** Physical screen pixels per inch; used to make [TrackpadConfig.pointerDpi] real DPI. */
    private val pixelsPerInch: Float = density * 160f,
    private val listener: GestureListener = GestureListener { _, _ -> },
    /** Called on a 4-finger tap (used to show / hide the on-screen keyboard). */
    private val onFourFingerTap: () -> Unit = {},
) {
    private enum class Mode {
        NONE, MOVE, DRAG, SCROLL, PINCH, NAV_DONE, APP_SWITCH, MULTI_DRAG, LIFTING,

        /** One finger is resting (held still); a second finger has landed. */
        REST_PENDING,

        /** Resting finger holds the left button while other fingers move the pointer. */
        REST_DRAG,
    }
    private enum class Axis { FREE, VERTICAL, HORIZONTAL }

    private class Pt(var x: Float, var y: Float)

    private val start = HashMap<Int, Pt>()
    private val last = HashMap<Int, Pt>()

    private var active = false
    private var downTime = 0L
    private var maxFingers = 0
    private var mode = Mode.NONE
    private var everMoved = false

    private var baseX = 0f
    private var baseY = 0f
    private var baseSpread = 0f
    private var lastZoomSpread = 0f
    private var appSwitchAcc = 0f

    // Resting finger for "hold-click with one hand, move with the other"
    private var restId = -1
    private var restX = 0f
    private var restY = 0f

    private var scrollAxis = Axis.FREE
    private var velV = 0f // wheel ticks per ms
    private var velH = 0f
    private var lastScrollTime = 0L
    private var momentumTask: Cancellable? = null

    // Tap sequence (single / double / triple tap, tap-and-drag)
    private var pendingClick: Cancellable? = null
    private var tapDragCandidate = false
    private var lastTapUp = -1L
    private var tapCount = 0

    private val slop get() = SLOP_DP * density
    private val swipeDistance get() = SWIPE_DP * density
    private val appSwitchStep get() = APP_SWITCH_STEP_DP * density

    fun update(touches: List<Touch>, time: Long) {
        if (touches.isEmpty()) {
            if (active) end(time)
            return
        }
        if (!active) begin(time)

        val ids = HashSet<Int>(touches.size)
        touches.forEach { ids.add(it.id) }
        val removed = last.keys.filter { it !in ids }
        val added = touches.filter { it.id !in last }

        // Average movement of fingers that were already down (robust to count changes).
        var sumDx = 0f
        var sumDy = 0f
        var common = 0
        for (t in touches) {
            val p = last[t.id] ?: continue
            sumDx += t.x - p.x
            sumDy += t.y - p.y
            common++
        }
        val dx = if (common > 0) sumDx / common else 0f
        val dy = if (common > 0) sumDy / common else 0f

        // Same, but excluding the resting finger (for hold + drag).
        var oDx = 0f
        var oDy = 0f
        var oCount = 0
        for (t in touches) {
            if (t.id == restId) continue
            val p = last[t.id] ?: continue
            oDx += t.x - p.x
            oDy += t.y - p.y
            oCount++
        }
        if (oCount > 0) { oDx /= oCount; oDy /= oCount }
        val previousCount = last.size

        removed.forEach { last.remove(it); start.remove(it); order.remove(it) }
        for (t in touches) {
            val p = last[t.id]
            if (p == null) {
                last[t.id] = Pt(t.x, t.y)
                start[t.id] = Pt(t.x, t.y)
                order.add(t.id)
            } else {
                p.x = t.x; p.y = t.y
            }
        }
        val n = touches.size
        if (n > maxFingers) maxFingers = n

        if (added.isNotEmpty() || removed.isNotEmpty()) {
            onFingerCountChanged(added.isNotEmpty(), removed, previousCount, touches, time)
            resetBase(touches)
            return
        }

        when (mode) {
            Mode.NONE -> classify(touches, dx, dy)
            Mode.MOVE, Mode.DRAG, Mode.MULTI_DRAG -> pointer(dx, dy)
            Mode.SCROLL -> scroll(dx, dy, time)
            Mode.PINCH -> pinch(touches)
            Mode.APP_SWITCH -> appSwitch(dx)
            Mode.REST_PENDING -> restPending(touches)
            Mode.REST_DRAG -> pointer(oDx, oDy)
            Mode.NAV_DONE, Mode.LIFTING -> Unit
        }
    }

    /**
     * The OS took the touch stream away (e.g. a system 3-finger screenshot gesture).
     * Abort cleanly: never treat this as a tap, and release anything held down.
     */
    fun cancel() {
        if (!active) return
        when (mode) {
            Mode.DRAG, Mode.MULTI_DRAG, Mode.REST_DRAG -> out.buttonUp(Buttons.LEFT)
            Mode.APP_SWITCH -> out.releaseModifiers()
            else -> Unit
        }
        flushCandidate()
        if (maxFingers >= 3) listener.onGesture("Blocked by system gesture", false)
        lastTapUp = -1
        active = false
        mode = Mode.NONE
        start.clear()
        last.clear()
    }

    // ---------------------------------------------------------------- lifecycle

    private fun begin(time: Long) {
        active = true
        downTime = time
        maxFingers = 0
        mode = Mode.NONE
        everMoved = false
        restId = -1
        order.clear()
        stopMomentum()
        tapDragCandidate = false
        pendingClick?.let {
            it.cancel()
            pendingClick = null
            tapDragCandidate = true
        }
    }

    private fun end(time: Long) {
        val duration = time - downTime
        when (mode) {
            Mode.DRAG, Mode.MULTI_DRAG, Mode.REST_DRAG -> out.buttonUp(Buttons.LEFT)
            Mode.APP_SWITCH -> out.releaseModifiers()
            Mode.SCROLL -> startMomentum(time)
            else -> Unit
        }

        val timeout = if (maxFingers == 1) TAP_TIMEOUT_MS else MULTI_TAP_TIMEOUT_MS
        val isTap = !everMoved && mode == Mode.NONE && duration <= timeout && config.tapToClick
        if (isTap) {
            when (maxFingers) {
                1 -> oneFingerTap(time)
                2 -> { flushCandidate(); out.click(Buttons.RIGHT); listener.onGesture("Right click", true); lastTapUp = -1 }
                3 -> { flushCandidate(); out.click(Buttons.MIDDLE); listener.onGesture("Middle click", true); lastTapUp = -1 }
                4 -> { flushCandidate(); lastTapUp = -1; onFourFingerTap() }
                else -> flushCandidate()
            }
        } else {
            flushCandidate()
            lastTapUp = -1
        }

        active = false
        mode = Mode.NONE
        restId = -1
        start.clear()
        last.clear()
    }

    private fun onFingerCountChanged(
        increased: Boolean,
        removed: List<Int>,
        previousCount: Int,
        touches: List<Touch>,
        time: Long,
    ) {
        if (mode == Mode.REST_PENDING || mode == Mode.REST_DRAG) {
            if (restId in removed) {
                // Resting finger lifted: drop whatever was being dragged.
                if (mode == Mode.REST_DRAG) out.buttonUp(Buttons.LEFT)
                restId = -1
                everMoved = true
                mode = Mode.MOVE
            } else if (!increased && mode == Mode.REST_PENDING) {
                // The other hand tapped while one finger rests: that's a click.
                out.click(Buttons.LEFT)
                listener.onGesture("Click", true)
            }
            return
        }
        if (increased && mode == Mode.NONE && !everMoved && previousCount == 1 &&
            touches.size == 2 && time - downTime >= REST_HOLD_MS
        ) {
            // First finger was held still long enough: it becomes a resting "click" finger.
            val rest = touches.firstOrNull { isOlder(it.id) }
            if (rest != null) {
                flushCandidate()
                restId = rest.id
                restX = rest.x
                restY = rest.y
                mode = Mode.REST_PENDING
                return
            }
        }
        if (increased) {
            mode = when (mode) {
                Mode.MOVE, Mode.SCROLL -> Mode.NONE // allow e.g. 1 → 2 fingers to become a scroll
                else -> mode
            }
        } else {
            mode = when (mode) {
                Mode.SCROLL -> { startMomentum(time); Mode.LIFTING }
                Mode.PINCH, Mode.NAV_DONE -> Mode.LIFTING
                else -> mode
            }
        }
    }

    private val order = LinkedHashSet<Int>()

    /** True if [id] is the earliest finger still down. */
    private fun isOlder(id: Int) = order.firstOrNull { it in last } == id

    private fun restPending(touches: List<Touch>) {
        val rest = touches.firstOrNull { it.id == restId } ?: return
        if (hypot(rest.x - restX, rest.y - restY) > slop) {
            // The "resting" finger moved too: treat as a normal 2-finger gesture.
            restId = -1
            mode = Mode.NONE
            resetBase(touches)
            return
        }
        val othersMoved = touches.any { t ->
            t.id != restId && start[t.id]?.let { hypot(t.x - it.x, t.y - it.y) > slop } == true
        }
        if (othersMoved) {
            everMoved = true
            mode = Mode.REST_DRAG
            out.buttonDown(Buttons.LEFT)
            listener.onGesture("Hold + drag", true)
        }
    }

    private fun resetBase(touches: List<Touch>) {
        var cx = 0f
        var cy = 0f
        touches.forEach { cx += it.x; cy += it.y }
        baseX = cx / touches.size
        baseY = cy / touches.size
        baseSpread = spread(touches, baseX, baseY)
    }

    // ---------------------------------------------------------------- classification

    private fun classify(touches: List<Touch>, dx: Float, dy: Float) {
        var cx = 0f
        var cy = 0f
        touches.forEach { cx += it.x; cy += it.y }
        cx /= touches.size
        cy /= touches.size
        val mx = cx - baseX
        val my = cy - baseY
        val moved = hypot(mx, my)
        val n = touches.size

        when {
            n == 1 -> if (tapDragCandidate && config.tapToDrag) {
                if (moved > slop) {
                    everMoved = true
                    tapDragCandidate = false // the pending click becomes the press
                    mode = Mode.DRAG
                    out.buttonDown(Buttons.LEFT)
                    listener.onGesture("Drag", true)
                    pointer(mx, my)
                }
            } else {
                // Zero dead-zone: the cursor follows from the very first pixel. A tiny
                // wobble still counts as a tap because we only commit to MOVE past slop.
                pointer(dx, dy)
                if (moved > slop) {
                    everMoved = true
                    flushCandidate()
                    mode = Mode.MOVE
                }
            }

            n == 2 -> {
                val s = spread(touches, cx, cy)
                // Change in distance between the two fingers (works even if only one hand moves).
                val ds = abs(s - baseSpread) * 2f
                val isPinch = ds > slop * PINCH_SLOP_FACTOR && ds > moved * 1.2f
                if (isPinch || moved > slop) {
                    everMoved = true
                    flushCandidate()
                    if (isPinch) {
                        mode = Mode.PINCH
                        lastZoomSpread = baseSpread.coerceAtLeast(1f)
                        listener.onGesture("Zoom", false)
                        pinch(touches)
                    } else {
                        mode = Mode.SCROLL
                        scrollAxis = when {
                            abs(my) > abs(mx) * AXIS_LOCK_RATIO -> Axis.VERTICAL
                            abs(mx) > abs(my) * AXIS_LOCK_RATIO -> Axis.HORIZONTAL
                            else -> Axis.FREE
                        }
                        velV = 0f; velH = 0f
                        lastScrollTime = scheduler.now()
                        listener.onGesture("Scroll", false)
                    }
                }
            }

            n == 3 && config.threeFingerDrag -> if (moved > slop) {
                everMoved = true
                flushCandidate()
                mode = Mode.MULTI_DRAG
                out.buttonDown(Buttons.LEFT)
                listener.onGesture("Three-finger drag", true)
                pointer(mx, my)
            }

            else -> {
                val s = spread(touches, cx, cy)
                val ratio = if (baseSpread > 0f) s / baseSpread else 1f
                if (n >= 5 && (ratio > HAND_SPREAD_RATIO || ratio < 1f / HAND_SPREAD_RATIO) &&
                    abs(s - baseSpread) > slop * 2
                ) {
                    everMoved = true
                    flushCandidate()
                    mode = Mode.NAV_DONE
                    perform(if (ratio > 1f) config.host.handSpread else config.host.handPinch, mx)
                } else if (moved > swipeDistance) {
                    everMoved = true
                    flushCandidate()
                    val level = if (config.threeFingerDrag) n - 1 else n
                    swipe(level, mx, my)
                }
            }
        }
    }

    private fun swipe(level: Int, mx: Float, my: Float) {
        val horizontal = abs(mx) > abs(my)
        val map = if (level <= 3) config.host.threeFinger else config.host.fourFinger
        val action = when {
            horizontal && mx < 0 -> map.left
            horizontal -> map.right
            my < 0 -> map.up
            else -> map.down
        }
        mode = Mode.NAV_DONE
        perform(action, mx)
    }

    /** Runs a host action; [dx] picks the initial direction for the app switcher. */
    private fun perform(action: HostAction, dx: Float) {
        val host = config.host
        when (action) {
            HostAction.NONE -> return
            HostAction.APP_SWITCHER -> {
                mode = Mode.APP_SWITCH
                appSwitchAcc = 0f
                out.holdModifiers(host.appSwitchModifier)
                out.key(if (dx >= 0) 0 else Mods.SHIFT, Keys.TAB)
            }
            else -> for (stroke in host.strokes(action)) {
                val send = {
                    if (stroke.consumer != 0) out.consumerTap(stroke.consumer) else out.key(stroke.mods, stroke.key)
                }
                if (stroke.delayMs > 0) scheduler.postDelayed(stroke.delayMs) { send() } else send()
            }
        }
        listener.onGesture(host.label(action), true)
    }

    // ---------------------------------------------------------------- continuous gestures

    private fun pointer(dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        val k = config.pointerDpi / pixelsPerInch
        out.move(dx * k, dy * k)
    }

    private fun scroll(dx: Float, dy: Float, time: Long) {
        val k = config.scrollSpeed / (density * SCROLL_DP_PER_TICK)
        // Content follows the fingers ("natural"). Hosts that don't reverse the wheel
        // themselves (Windows, Linux, Android) need the opposite wheel direction.
        val base = if (config.host.hostNaturalScroll) 1 else -1
        var v = -dy * k * base * (if (config.invertScroll) -1 else 1)
        var h = dx * k * base * (if (config.invertHorizontalScroll) -1 else 1)
        when (scrollAxis) {
            Axis.VERTICAL -> h = 0f
            Axis.HORIZONTAL -> v = 0f
            Axis.FREE -> Unit
        }
        if (v == 0f && h == 0f) return
        out.scroll(v, h)

        val dt = (time - lastScrollTime).coerceAtLeast(1L).toFloat()
        lastScrollTime = time
        velV = 0.6f * (v / dt) + 0.4f * velV
        velH = 0.6f * (h / dt) + 0.4f * velH
    }

    private fun startMomentum(time: Long) {
        if (!config.momentumScroll) return
        if (time - lastScrollTime > MOMENTUM_MAX_IDLE_MS) return
        if (abs(velV) < MOMENTUM_MIN_VELOCITY && abs(velH) < MOMENTUM_MIN_VELOCITY) return
        stopMomentum()
        var vV = velV
        var vH = velH
        lateinit var step: () -> Unit
        step = {
            out.scroll(vV * FRAME_MS, vH * FRAME_MS)
            vV *= MOMENTUM_FRICTION
            vH *= MOMENTUM_FRICTION
            momentumTask = if (abs(vV) > MOMENTUM_STOP_VELOCITY || abs(vH) > MOMENTUM_STOP_VELOCITY) {
                scheduler.postDelayed(FRAME_MS.toLong(), step)
            } else null
        }
        momentumTask = scheduler.postDelayed(FRAME_MS.toLong(), step)
    }

    private fun stopMomentum() {
        momentumTask?.cancel()
        momentumTask = null
    }

    private fun pinch(touches: List<Touch>) {
        var cx = 0f
        var cy = 0f
        touches.forEach { cx += it.x; cy += it.y }
        val s = spread(touches, cx / touches.size, cy / touches.size)
        if (s > lastZoomSpread * ZOOM_STEP) {
            out.key(config.host.zoomModifier, Keys.EQUAL)
            lastZoomSpread = s
            listener.onGesture("Zoom in", true)
        } else if (s < lastZoomSpread / ZOOM_STEP) {
            out.key(config.host.zoomModifier, Keys.MINUS)
            lastZoomSpread = s
            listener.onGesture("Zoom out", true)
        }
    }

    private fun appSwitch(dx: Float) {
        appSwitchAcc += dx
        while (appSwitchAcc > appSwitchStep) {
            out.key(0, Keys.TAB); appSwitchAcc -= appSwitchStep
        }
        while (appSwitchAcc < -appSwitchStep) {
            out.key(Mods.SHIFT, Keys.TAB); appSwitchAcc += appSwitchStep
        }
    }

    // ---------------------------------------------------------------- taps

    private fun oneFingerTap(time: Long) {
        when {
            tapDragCandidate -> {
                // Second tap arrived before the first click was sent: double click now.
                tapDragCandidate = false
                out.click(Buttons.LEFT)
                out.click(Buttons.LEFT)
                tapCount = 2
                lastTapUp = time
                listener.onGesture("Double click", true)
            }

            lastTapUp >= 0 && time - lastTapUp <= MULTI_TAP_WINDOW_MS -> {
                out.click(Buttons.LEFT)
                tapCount++
                lastTapUp = time
                listener.onGesture(tapLabel(tapCount), true)
            }

            config.tapToDrag -> {
                // Hold the click briefly so a tap-then-drag becomes a real drag (like macOS).
                listener.onGesture("Click", true)
                pendingClick = scheduler.postDelayed(TAP_DRAG_WINDOW_MS) {
                    pendingClick = null
                    out.click(Buttons.LEFT)
                    tapCount = 1
                    lastTapUp = scheduler.now()
                }
            }

            else -> {
                out.click(Buttons.LEFT)
                tapCount = 1
                lastTapUp = time
                listener.onGesture("Click", true)
            }
        }
    }

    private fun flushCandidate() {
        if (tapDragCandidate) {
            tapDragCandidate = false
            out.click(Buttons.LEFT)
        }
    }

    private fun tapLabel(count: Int) = when (count) {
        1 -> "Click"
        2 -> "Double click"
        3 -> "Triple click"
        else -> "$count× click"
    }

    private fun spread(touches: List<Touch>, cx: Float, cy: Float): Float {
        if (touches.size < 2) return 0f
        var sum = 0f
        touches.forEach { sum += hypot(it.x - cx, it.y - cy) }
        return sum / touches.size
    }

    companion object {
        const val SLOP_DP = 10f
        const val SWIPE_DP = 60f
        const val APP_SWITCH_STEP_DP = 80f
        const val SCROLL_DP_PER_TICK = 14f
        const val PINCH_SLOP_FACTOR = 1.5f
        const val AXIS_LOCK_RATIO = 2f
        const val ZOOM_STEP = 1.25f

        const val REST_HOLD_MS = 350L
        const val HAND_SPREAD_RATIO = 1.3f
        const val TAP_TIMEOUT_MS = 250L
        const val MULTI_TAP_TIMEOUT_MS = 300L
        const val TAP_DRAG_WINDOW_MS = 180L
        const val MULTI_TAP_WINDOW_MS = 400L

        const val FRAME_MS = 16f
        const val MOMENTUM_FRICTION = 0.94f
        const val MOMENTUM_MAX_IDLE_MS = 60L
        const val MOMENTUM_MIN_VELOCITY = 0.01f
        const val MOMENTUM_STOP_VELOCITY = 0.002f
    }
}
