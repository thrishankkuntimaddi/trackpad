package com.thrishank.trackpad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.thrishank.trackpad.gesture.Cancellable
import com.thrishank.trackpad.gesture.GestureEngine
import com.thrishank.trackpad.gesture.Scheduler
import com.thrishank.trackpad.gesture.Touch
import com.thrishank.trackpad.gesture.TrackpadOutput

/** The full-screen touch surface. Feeds every touch frame into a [GestureEngine]. */
class TrackpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val uiHandler = Handler(Looper.getMainLooper())
    private var engine: GestureEngine? = null
    private var settings: Settings? = null

    private val touches = ArrayList<Touch>(10)
    private var label = ""
    private var labelTime = 0L

    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(28, 28, 32) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(60, 255, 255, 255)
    }
    private val fingerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 255, 255, 255)
        textSize = 15f * density
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    /** Pre-rendered finger glow, so drawing allocates nothing per frame. */
    private val glowBitmap: android.graphics.Bitmap by lazy {
        val radius = 38f * density
        val size = (radius * 2).toInt()
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                radius, radius, radius,
                Color.argb(150, 120, 170, 255), Color.argb(0, 120, 170, 255),
                Shader.TileMode.CLAMP,
            )
        }
        Canvas(bmp).drawCircle(radius, radius, radius, p)
        bmp
    }

    private val scheduler = object : Scheduler {
        override fun now() = SystemClock.uptimeMillis()
        override fun postDelayed(delayMs: Long, block: () -> Unit): Cancellable {
            val r = Runnable { block() }
            uiHandler.postDelayed(r, delayMs)
            return Cancellable { uiHandler.removeCallbacks(r) }
        }
    }

    /** Invoked when the OS cancels a 3+ finger touch (system gesture stole it). */
    var onSystemGestureBlocked: (() -> Unit)? = null

    /** Invoked on a 4-finger tap. */
    var onToggleKeyboard: (() -> Unit)? = null

    /** Smaller hint text when sharing the screen with the keyboard. */
    var compact = false
        set(value) { field = value; invalidate() }

    /** Narrow (phone) screen: shorter hint lines. */
    var compactHints = false
        set(value) { field = value; invalidate() }

    private val wideHints = arrayOf(
        "1 finger: move · tap: click · tap-tap-drag: drag",
        "2 fingers: scroll · pinch: zoom · tap: right click",
        "3 fingers: desktops / overview · 4 fingers: app switcher",
        "4-finger tap: keyboard · rest a finger + move another: drag",
    )
    private val phoneHints = arrayOf(
        "1 finger: move · tap: click",
        "2 fingers: scroll · tap: right click",
        "3–4 fingers: desktops & apps",
        "Rest a finger + move another: drag",
    )
    private val hintBaseSize = 15f * density

    /** Draw centred hint lines, shrinking the text (not below 10sp) so the widest line fits. */
    private fun drawHints(canvas: Canvas, lines: Array<String>) {
        hintPaint.textSize = hintBaseSize
        val avail = width - 32 * density
        var widest = 0f
        for (l in lines) widest = maxOf(widest, hintPaint.measureText(l))
        if (widest > avail) hintPaint.textSize = maxOf(10f * density, hintBaseSize * avail / widest)
        val step = hintPaint.textSize * 1.6f
        var y = height / 2f - step * (lines.size - 1) / 2f
        for (l in lines) {
            canvas.drawText(l, width / 2f, y, hintPaint)
            y += step
        }
    }

    fun attach(output: TrackpadOutput, settings: Settings) {
        this.settings = settings
        engine = GestureEngine(
            output, settings.config, density, scheduler, physicalPpi(),
            onFourFingerTap = { onToggleKeyboard?.invoke() },
            listener = { text, haptic ->
            if (com.thrishank.trackpad.BuildConfig.DEBUG) android.util.Log.i("TrackpadGesture", "GESTURE: $text")
            if (text.startsWith("Blocked")) onSystemGestureBlocked?.invoke()
            label = text
            labelTime = SystemClock.uptimeMillis()
            if (haptic && settings.haptics) {
                performHapticFeedback(
                    if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                    else HapticFeedbackConstants.VIRTUAL_KEY,
                )
            }
            invalidate()
            },
        )
    }

    /** Real screen pixels per inch (Pad 5: ~276). Falls back to the density bucket if the panel reports nonsense. */
    private fun physicalPpi(): Float {
        val m = resources.displayMetrics
        val ppi = (m.xdpi + m.ydpi) / 2f
        return if (ppi in 80f..900f) ppi else m.densityDpi.toFloat()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        // Deliver touches the instant they arrive instead of batching them to the next frame.
        if (action == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(event)
        val liftedIndex = when (action) {
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> event.actionIndex
            else -> -1
        }
        if (com.thrishank.trackpad.BuildConfig.DEBUG && action != MotionEvent.ACTION_MOVE) {
            android.util.Log.i(
                "TrackpadGesture",
                "touch ${MotionEvent.actionToString(action)} fingers=${event.pointerCount}" +
                    (if (action == MotionEvent.ACTION_CANCEL) "  <-- CANCELLED by system" else ""),
            )
        }
        touches.clear()
        if (action != MotionEvent.ACTION_CANCEL) {
            for (i in 0 until event.pointerCount) {
                if (i == liftedIndex) continue
                touches.add(Touch(event.getPointerId(i), event.getX(i), event.getY(i)))
            }
        }
        if (action == MotionEvent.ACTION_CANCEL) engine?.cancel() else engine?.update(touches, event.eventTime)
        invalidate()
        return true
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (Build.VERSION.SDK_INT >= 29) {
            // Keep OS edge-swipe gestures (e.g. "back") from stealing trackpad swipes.
            val w = right - left
            val h = bottom - top
            val band = (40 * density).toInt()
            val maxH = (200 * density).toInt().coerceAtMost(h)
            val top0 = (h - maxH) / 2
            systemGestureExclusionRects = listOf(
                Rect(0, top0, band, top0 + maxH),
                Rect(w - band, top0, w, top0 + maxH),
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = 24f * density
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, r, r, surfacePaint)
        rect.inset(borderPaint.strokeWidth / 2, borderPaint.strokeWidth / 2)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        if (touches.isEmpty() && label.isEmpty()) {
            when {
                compact -> drawHints(canvas, if (compactHints) KEYBOARD_HINT_SHORT else KEYBOARD_HINT)
                compactHints -> drawHints(canvas, phoneHints)
                else -> drawHints(canvas, wideHints)
            }
        }

        if (settings?.showTouches != false) {
            val glow = glowBitmap
            val half = glow.width / 2f
            for (t in touches) canvas.drawBitmap(glow, t.x - half, t.y - half, fingerPaint)
        }

        if (label.isNotEmpty()) {
            val age = SystemClock.uptimeMillis() - labelTime
            if (age < LABEL_MS) {
                labelPaint.alpha = (255 * (1f - age.toFloat() / LABEL_MS)).toInt().coerceIn(0, 255)
                canvas.drawText(label, width / 2f, 56 * density, labelPaint)
                postInvalidateOnAnimation()
            } else {
                label = ""
                invalidate()
            }
        }
    }

    private companion object {
        const val LABEL_MS = 900L
        val KEYBOARD_HINT = arrayOf("Trackpad  ·  4-finger tap: hide keyboard")
        val KEYBOARD_HINT_SHORT = arrayOf("Trackpad")
    }
}
