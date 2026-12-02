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
    var tapToDrag = true
    var threeFingerDrag = false
    var momentumScroll = true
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
    const val SPACE = 0x2C
    const val MINUS = 0x2D
    const val EQUAL = 0x2E
    const val F11 = 0x44
    const val RIGHT = 0x4F
    const val LEFT = 0x50
    const val DOWN = 0x51
    const val UP = 0x52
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
) {
    private enum class Mode { NONE, MOVE, DRAG, SCROLL, PINCH, NAV_DONE, APP_SWITCH, MULTI_DRAG, LIFTING }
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

        removed.forEach { last.remove(it); start.remove(it) }
        for (t in touches) {
            val p = last[t.id]
            if (p == null) {
                last[t.id] = Pt(t.x, t.y)
                start[t.id] = Pt(t.x, t.y)
            } else {
                p.x = t.x; p.y = t.y
            }
        }
        val n = touches.size
        if (n > maxFingers) maxFingers = n

        if (added.isNotEmpty() || removed.isNotEmpty()) {
            onFingerCountChanged(increased = added.isNotEmpty(), time = time)
            resetBase(touches)
            return
        }

        when (mode) {
            Mode.NONE -> classify(touches)
            Mode.MOVE, Mode.DRAG, Mode.MULTI_DRAG -> pointer(dx, dy)
            Mode.SCROLL -> scroll(dx, dy, time)
            Mode.PINCH -> pinch(touches)
            Mode.APP_SWITCH -> appSwitch(dx)
            Mode.NAV_DONE, Mode.LIFTING -> Unit
        }
    }

    // ---------------------------------------------------------------- lifecycle

    private fun begin(time: Long) {
        active = true
        downTime = time
        maxFingers = 0
        mode = Mode.NONE
        everMoved = false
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
            Mode.DRAG, Mode.MULTI_DRAG -> out.buttonUp(Buttons.LEFT)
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
                else -> flushCandidate()
            }
        } else {
            flushCandidate()
            lastTapUp = -1
        }

        active = false
        mode = Mode.NONE
        start.clear()
        last.clear()
    }

    private fun onFingerCountChanged(increased: Boolean, time: Long) {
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

    private fun resetBase(touches: List<Touch>) {
        var cx = 0f
        var cy = 0f
        touches.forEach { cx += it.x; cy += it.y }
        baseX = cx / touches.size
        baseY = cy / touches.size
        baseSpread = spread(touches, baseX, baseY)
    }

    // ---------------------------------------------------------------- classification

    private fun classify(touches: List<Touch>) {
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
            n == 1 -> if (moved > slop) {
                everMoved = true
                if (tapDragCandidate && config.tapToDrag) {
                    tapDragCandidate = false // the pending click becomes the press
                    mode = Mode.DRAG
                    out.buttonDown(Buttons.LEFT)
                    listener.onGesture("Drag", true)
                } else {
                    flushCandidate()
                    mode = Mode.MOVE
                }
                pointer(mx, my)
            }

            n == 2 -> {
                val s = spread(touches, cx, cy)
                val ds = abs(s - baseSpread)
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

            else -> if (moved > swipeDistance) {
                everMoved = true
                flushCandidate()
                val level = if (config.threeFingerDrag) n - 1 else n
                swipe(level, mx, my)
            }
        }
    }

    private fun swipe(level: Int, mx: Float, my: Float) {
        val horizontal = abs(mx) > abs(my)
        mode = Mode.NAV_DONE
        if (level <= 3) {
            when {
                horizontal && mx < 0 -> { out.key(Mods.CTRL, Keys.RIGHT); listener.onGesture("Next desktop →", true) }
                horizontal -> { out.key(Mods.CTRL, Keys.LEFT); listener.onGesture("← Previous desktop", true) }
                my < 0 -> { out.key(Mods.CTRL, Keys.UP); listener.onGesture("Mission Control", true) }
                else -> { out.key(Mods.CTRL, Keys.DOWN); listener.onGesture("App Exposé", true) }
            }
        } else {
            when {
                horizontal -> {
                    mode = Mode.APP_SWITCH
                    appSwitchAcc = 0f
                    out.holdModifiers(Mods.CMD)
                    out.key(if (mx > 0) 0 else Mods.SHIFT, Keys.TAB)
                    listener.onGesture("App Switcher", true)
                }
                my > 0 -> { out.key(0, Keys.F11); listener.onGesture("Show Desktop", true) }
                else -> { out.key(Mods.CMD, Keys.SPACE); listener.onGesture("Spotlight", true) }
            }
        }
    }

    // ---------------------------------------------------------------- continuous gestures

    private fun pointer(dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        val k = config.pointerDpi / pixelsPerInch
        out.move(dx * k, dy * k)
    }

    private fun scroll(dx: Float, dy: Float, time: Long) {
        val k = config.scrollSpeed / (density * SCROLL_DP_PER_TICK)
        var v = -dy * k * (if (config.invertScroll) -1 else 1)
        var h = dx * k * (if (config.invertHorizontalScroll) -1 else 1)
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
            out.key(Mods.CMD, Keys.EQUAL)
            lastZoomSpread = s
            listener.onGesture("Zoom in", true)
        } else if (s < lastZoomSpread / ZOOM_STEP) {
            out.key(Mods.CMD, Keys.MINUS)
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
