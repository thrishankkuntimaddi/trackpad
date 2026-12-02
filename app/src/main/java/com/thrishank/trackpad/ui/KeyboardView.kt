package com.thrishank.trackpad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.thrishank.trackpad.R
import com.thrishank.trackpad.gesture.HostOs
import com.thrishank.trackpad.gesture.Mods

/** Receives full keyboard state (like a real HID keyboard): modifiers + up to 6 held keys. */
fun interface KeyboardOutput {
    fun keyboardState(modifiers: Int, keys: IntArray)

    /** Consumer-page key (volume, media, brightness…); 0 means released. */
    fun consumerKey(usage: Int) {}
}

/**
 * Multi-touch Mac-layout keyboard. Keys are pressed on touch-down and released on
 * touch-up, so the Mac handles auto-repeat and chords (hold ⌘ + tap C) naturally.
 * Tapping a modifier on its own latches it for the next key (like an iPad keyboard).
 */
class KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private enum class Half { FULL, TOP, BOTTOM }

    private class Key(
        val label: String,
        val usage: Int,
        val width: Float,
        val shifted: String? = null,
        val modifier: Int = 0,
        val half: Half = Half.FULL,
        val small: Boolean = false,
        /** Consumer Page usage for media/system keys (sent instead of [usage]). */
        val consumer: Int = 0,
        /** App-only key that toggles key-click sounds; never sent to the computer. */
        val soundToggle: Boolean = false,
    ) {
        val rect = RectF()
    }

    private class Row(val height: Float, val keys: List<Key>)

    var output: KeyboardOutput? = null
    /** Vibrate on each key press (uses the motor directly, so it works even if system touch feedback is off). */
    var haptics = true
    /** Play a key-click sound on each key press. */
    var sounds = true
        set(value) { field = value; invalidate() }
    /** Called when the on-keyboard 🔔/🔕 key is tapped, so the choice can be saved. */
    var onSoundsToggled: ((Boolean) -> Unit)? = null

    /**
     * Our own click sounds on the media stream (volume buttons control them). The system
     * key-click effects play on the system stream, which is often muted (e.g. MIUI default).
     */
    private var soundPool: SoundPool? = null
    private val clickIds = IntArray(4)
    private val vibrator: Vibrator? = (
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
    )?.takeIf { it.hasVibrator() }
    private val tick: VibrationEffect =
        if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        else VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE)

    private val density = resources.displayMetrics.density
    private var hostOs = HostOs.MAC
    private var mediaKeys: Set<String> = MediaKey.entries.map { it.name }.toSet()
    private var rows = buildLayout(hostOs)

    /** Relabel / reorder the modifier keys for the connected computer. */
    fun setHost(os: HostOs) {
        hostOs = os
        rebuild()
    }

    /** Which [MediaKey]s (by name) to show in the top row; empty hides the row. */
    fun setMediaKeys(names: Set<String>) {
        if (names == mediaKeys) return
        mediaKeys = names
        rebuild()
    }

    private fun rebuild() {
        releaseAll()
        rows = buildLayout(hostOs)
        requestLayout()
        if (width > 0) onSizeChanged(width, height, width, height)
        invalidate()
    }

    /** pointerId -> key it pressed */
    private val down = HashMap<Int, Key>()
    private var latched = 0
    /** Our best guess at the computer's Caps Lock (toggled each time ⇪ is tapped here). */
    private var capsOn = false
    /** Modifiers whose touch saw another key pressed (so they act as "held", not "latched"). */
    private val modifierUsed = HashSet<Key>()

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(58, 58, 62) }
    private val modKeyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 40, 44) }
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 110, 118) }
    private val latchedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(10, 132, 255) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val unit = w / UNITS_PER_ROW
        // Phones in portrait have narrow keys; keep them tall enough to hit.
        // Short screens (phone landscape) use a lower minimum so the trackpad keeps some room.
        val minKeyDp = if (resources.configuration.screenHeightDp < 600) 28f else MIN_KEY_HEIGHT_DP
        val keyH = maxOf(unit * 0.85f, minKeyDp * density)
        var h = (rows.sumOf { it.height.toDouble() } * keyH).toInt() + (12 * density).toInt()
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val avail = MeasureSpec.getSize(heightMeasureSpec)
            h = h.coerceAtMost((avail * 0.62f).toInt())
        }
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val pad = 6 * density
        val gap = 4 * density
        val unit = (w - 2 * pad) / UNITS_PER_ROW
        val totalRowUnits = rows.sumOf { it.height.toDouble() }.toFloat()
        val rowUnit = (h - 2 * pad) / totalRowUnits
        var y = pad
        for (row in rows) {
            val rowH = row.height * rowUnit
            var x = pad
            var i = 0
            while (i < row.keys.size) {
                val k = row.keys[i]
                val kw = k.width * unit
                when (k.half) {
                    Half.FULL -> k.rect.set(x + gap / 2, y + gap / 2, x + kw - gap / 2, y + rowH - gap / 2)
                    Half.TOP -> k.rect.set(x + gap / 2, y + gap / 2, x + kw - gap / 2, y + rowH / 2 - gap / 4)
                    Half.BOTTOM -> k.rect.set(x + gap / 2, y + rowH / 2 + gap / 4, x + kw - gap / 2, y + rowH - gap / 2)
                }
                // A TOP half shares its column with the following BOTTOM half.
                if (k.half != Half.TOP) x += kw
                i++
            }
            y += rowH
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.rgb(18, 18, 20))
        val r = 6 * density
        val shiftOn = currentModifiers() and Mods.SHIFT != 0
        for (row in rows) for (k in row.keys) {
            val paint = when {
                down.containsValue(k) -> pressedPaint
                k.modifier != 0 && latched and k.modifier != 0 -> latchedPaint
                k.usage == CAPS_LOCK && capsOn -> latchedPaint
                k.modifier != 0 || k.consumer != 0 || k.label.length > 1 -> modKeyPaint
                else -> keyPaint
            }
            canvas.drawRoundRect(k.rect, r, r, paint)
            val label = if (k.soundToggle) (if (sounds) "🔔" else "🔕")
            else if (shiftOn && k.shifted != null) k.shifted
            else if ((shiftOn != capsOn) && k.label.length == 1 && k.label[0].isLetter()) k.label.uppercase()
            else k.label
            textPaint.textSize = (if (k.small || label.length > 2) 13f else 20f) * density
            // Shrink labels that don't fit narrow (phone) keys.
            val room = k.rect.width() - 4 * density
            val w = textPaint.measureText(label)
            if (w > room) textPaint.textSize = maxOf(8f * density, textPaint.textSize * room / w)
            textPaint.textSize = minOf(textPaint.textSize, k.rect.height() * 0.55f)
            val ty = k.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(label, k.rect.centerX(), ty, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(event)
                val i = event.actionIndex
                val key = keyAt(event.getX(i), event.getY(i)) ?: return true
                down[event.getPointerId(i)] = key
                if (key.soundToggle) {
                    sounds = !sounds
                    onSoundsToggled?.invoke(sounds)
                    feedback(key)
                    invalidate()
                    return true
                }
                if (key.consumer != 0) {
                    feedback(key)
                    output?.consumerKey(key.consumer)
                    invalidate()
                    return true
                }
                if (key.modifier == 0) {
                    // Any modifier currently held is now being used as a chord.
                    down.values.filter { it.modifier != 0 }.forEach { modifierUsed.add(it) }
                }
                feedback(key)
                send()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val key = down.remove(event.getPointerId(event.actionIndex)) ?: return true
                if (key.soundToggle) {
                    invalidate()
                    return true
                }
                if (key.consumer != 0) {
                    if (down.values.none { it.consumer != 0 }) output?.consumerKey(0)
                    invalidate()
                    return true
                }
                if (key.usage == CAPS_LOCK) capsOn = !capsOn
                if (key.modifier != 0) {
                    if (key in modifierUsed) {
                        modifierUsed.remove(key)
                    } else {
                        latched = latched xor key.modifier // tap toggles the latch
                    }
                } else if (down.values.none { it.modifier == 0 }) {
                    latched = 0 // one-shot modifiers are consumed by a key
                }
                send()
            }

            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        invalidate()
        return true
    }

    /** Vibration + click for a key press, each according to its own setting. */
    private fun feedback(key: Key) {
        if (haptics) {
            if (vibrator != null) vibrator.vibrate(tick)
            else performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        if (sounds) {
            val id = clickIds[when (key.usage) {
                0x2C -> 1 // space
                0x2A -> 2 // delete
                0x28 -> 3 // return
                else -> 0
            }]
            if (id != 0) soundPool?.play(id, CLICK_VOLUME, CLICK_VOLUME, 1, 0, 1f)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (soundPool != null) return
        soundPool = SoundPool.Builder()
            .setMaxStreams(6)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME) // media volume, low latency
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build().also { pool ->
                listOf(R.raw.key_click, R.raw.key_space, R.raw.key_delete, R.raw.key_return)
                    .forEachIndexed { i, res -> clickIds[i] = pool.load(context, res, 1) }
            }
    }

    override fun onDetachedFromWindow() {
        soundPool?.release()
        soundPool = null
        clickIds.fill(0)
        super.onDetachedFromWindow()
    }

    /** Lift every key (e.g. when the keyboard is hidden). */
    fun releaseAll() {
        if (down.values.any { it.consumer != 0 }) output?.consumerKey(0)
        down.clear()
        modifierUsed.clear()
        latched = 0
        send()
        invalidate()
    }

    private fun currentModifiers(): Int {
        var m = latched
        down.values.forEach { m = m or it.modifier }
        return m
    }

    private fun send() {
        val keys = down.values.filter { it.modifier == 0 && it.consumer == 0 && !it.soundToggle }.map { it.usage }.distinct().take(6).toIntArray()
        output?.keyboardState(currentModifiers(), keys)
    }

    private fun keyAt(x: Float, y: Float): Key? {
        var best: Key? = null
        var bestD = Float.MAX_VALUE
        for (row in rows) for (k in row.keys) {
            if (k.rect.contains(x, y)) return k
            // Snap to the nearest key when landing in a gap.
            val dx = maxOf(k.rect.left - x, 0f, x - k.rect.right)
            val dy = maxOf(k.rect.top - y, 0f, y - k.rect.bottom)
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = k }
        }
        return if (bestD < (12 * density) * (12 * density)) best else null
    }

    private fun bottomRow(os: HostOs): List<Key> {
        fun mod(label: String, m: Int, w: Float) = Key(label, 0, w, modifier = m, small = true)
        val arrows = listOf(
            Key("◀", 0x50, 1f),
            Key("▲", 0x52, 1f, half = Half.TOP),
            Key("▼", 0x51, 1f, half = Half.BOTTOM),
            Key("▶", 0x4F, 1f),
        )
        val mods = when (os) {
            HostOs.MAC, HostOs.IPAD -> listOf(
                mod("⌃ control", Mods.CTRL, 1.25f), mod("⌥ option", Mods.ALT, 1.25f), mod("⌘ command", Mods.CMD, 1.5f),
                Key(" ", 0x2C, 5.25f),
                mod("⌘ command", Mods.CMD, 1.5f), mod("⌥ option", Mods.ALT, 1.25f),
            )
            HostOs.WINDOWS -> listOf(
                mod("Ctrl", Mods.CTRL, 1.25f), mod("⊞ Win", Mods.CMD, 1.25f), mod("Alt", Mods.ALT, 1.5f),
                Key(" ", 0x2C, 5.25f),
                mod("Alt", Mods.ALT, 1.5f), mod("Ctrl", Mods.CTRL, 1.25f),
            )
            else -> listOf(
                mod("Ctrl", Mods.CTRL, 1.25f), mod("Super", Mods.CMD, 1.25f), mod("Alt", Mods.ALT, 1.5f),
                Key(" ", 0x2C, 5.25f),
                mod("Alt", Mods.ALT, 1.5f), mod("Ctrl", Mods.CTRL, 1.25f),
            )
        }
        return mods + arrows
    }

    private fun buildLayout(os: HostOs): List<Row> {
        fun k(label: String, usage: Int, shifted: String? = null, w: Float = 1f) = Key(label, usage, w, shifted)
        fun letters(s: String) = s.map { c -> Key(c.toString(), 0x04 + (c - 'a'), 1f) }
        val fRowKeyW = (UNITS_PER_ROW - 2.5f) / 12f
        val shownMedia = MediaKey.entries.filter { it.name in mediaKeys }
        val mediaRow = if (shownMedia.isEmpty()) emptyList() else listOf(Row(0.6f, shownMedia.map {
            Key(it.label, 0, UNITS_PER_ROW / shownMedia.size, small = true, consumer = it.usage)
        }))
        return mediaRow + listOf(
            Row(0.6f, listOf(Key("esc", 0x29, 1.5f, small = true)) +
                (1..12).map { Key("F$it", 0x39 + it, fRowKeyW, small = true) } +
                Key("🔔", 0, 1f, small = true, soundToggle = true)),
            Row(1f, listOf(
                k("`", 0x35, "~"), k("1", 0x1E, "!"), k("2", 0x1F, "@"), k("3", 0x20, "#"),
                k("4", 0x21, "$"), k("5", 0x22, "%"), k("6", 0x23, "^"), k("7", 0x24, "&"),
                k("8", 0x25, "*"), k("9", 0x26, "("), k("0", 0x27, ")"), k("-", 0x2D, "_"),
                k("=", 0x2E, "+"), k("⌫", 0x2A, w = 2f),
            )),
            Row(1f, listOf(k("⇥ tab", 0x2B, w = 1.5f)) + letters("qwertyuiop") + listOf(
                k("[", 0x2F, "{"), k("]", 0x30, "}"), k("\\", 0x31, "|", w = 1.5f),
            )),
            Row(1f, listOf(k("⇪ caps", 0x39, w = 1.75f)) + letters("asdfghjkl") + listOf(
                k(";", 0x33, ":"), k("'", 0x34, "\""), k("return", 0x28, w = 2.25f),
            )),
            Row(1f, listOf(Key("⇧ shift", 0, 2.25f, modifier = Mods.SHIFT)) + letters("zxcvbnm") + listOf(
                k(",", 0x36, "<"), k(".", 0x37, ">"), k("/", 0x38, "?"),
                Key("⇧ shift", 0, 2.75f, modifier = Mods.SHIFT),
            )),
            Row(1f, bottomRow(os)),
        )
    }

    /** Optional system/media keys (HID Consumer Page usages), in on-screen order. */
    enum class MediaKey(val label: String, val title: String, val usage: Int) {
        BRIGHTNESS_DOWN("☀︎ −", "Brightness down", 0x70),
        BRIGHTNESS_UP("☀︎ +", "Brightness up", 0x6F),
        MIC("🎤 mic", "Microphone / dictation", 0xCF),
        SEARCH("🔍 search", "Search", 0x221),
        PREVIOUS("⏮", "Previous track", 0xB6),
        PLAY_PAUSE("⏯", "Play / pause", 0xCD),
        NEXT("⏭", "Next track", 0xB5),
        MUTE("🔇", "Mute", 0xE2),
        VOLUME_DOWN("🔉", "Volume down", 0xEA),
        VOLUME_UP("🔊", "Volume up", 0xE9),
    }

    private companion object {
        const val UNITS_PER_ROW = 15f
        const val CAPS_LOCK = 0x39
        const val MIN_KEY_HEIGHT_DP = 38f
        /** Keep clicks well below media level; volume buttons scale further. */
        const val CLICK_VOLUME = 0.6f
    }
}
