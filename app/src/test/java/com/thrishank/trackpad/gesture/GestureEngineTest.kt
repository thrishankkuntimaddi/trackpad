package com.thrishank.trackpad.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GestureEngineTest {

    private class FakeScheduler : Scheduler {
        var time = 0L
        private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
        override fun now() = time
        override fun postDelayed(delayMs: Long, block: () -> Unit): Cancellable {
            val task = (time + delayMs) to block
            tasks += task
            return Cancellable { tasks.remove(task) }
        }

        fun advance(ms: Long) {
            val target = time + ms
            while (true) {
                val next = tasks.filter { it.first <= target }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                time = next.first
                next.second()
            }
            time = target
        }
    }

    private class Recorder : TrackpadOutput {
        val events = mutableListOf<String>()
        var moveX = 0f
        var moveY = 0f
        var wheel = 0f
        var pan = 0f
        override fun move(dx: Float, dy: Float) { moveX += dx; moveY += dy }
        override fun scroll(vertical: Float, horizontal: Float) { wheel += vertical; pan += horizontal }
        override fun buttonDown(button: Int) { events += "down$button" }
        override fun buttonUp(button: Int) { events += "up$button" }
        override fun click(button: Int) { events += "click$button" }
        override fun key(modifiers: Int, key: Int) { events += "key$modifiers:$key" }
        override fun holdModifiers(modifiers: Int) { events += "hold$modifiers" }
        override fun releaseModifiers() { events += "release" }
    }

    private lateinit var clock: FakeScheduler
    private lateinit var out: Recorder
    private lateinit var config: TrackpadConfig
    private lateinit var engine: GestureEngine

    @Before
    fun setUp() {
        clock = FakeScheduler()
        out = Recorder()
        config = TrackpadConfig()
        engine = GestureEngine(out, config, 1f, clock)
    }

    private fun frame(vararg pts: Pair<Float, Float>) {
        engine.update(pts.mapIndexed { i, p -> Touch(i, p.first, p.second) }, clock.time)
    }

    private fun lift() = engine.update(emptyList(), clock.time)

    private fun tap(fingers: Int = 1) {
        frame(*Array(fingers) { (100f + it * 50) to 100f })
        clock.advance(60)
        lift()
    }

    @Test
    fun singleTapClicksAfterDragWindow() {
        tap()
        assertTrue(out.events.isEmpty())
        clock.advance(GestureEngine.TAP_DRAG_WINDOW_MS + 1)
        assertEquals(listOf("click1"), out.events)
    }

    @Test
    fun singleTapClicksImmediatelyWithoutTapToDrag() {
        config.tapToDrag = false
        tap()
        assertEquals(listOf("click1"), out.events)
    }

    @Test
    fun doubleAndTripleTap() {
        tap()
        clock.advance(80)
        tap()
        assertEquals(listOf("click1", "click1"), out.events)
        clock.advance(80)
        tap()
        assertEquals(listOf("click1", "click1", "click1"), out.events)
        clock.advance(1000)
        assertEquals(3, out.events.size)
    }

    @Test
    fun tapThenDragHoldsButton() {
        tap()
        clock.advance(80)
        frame(100f to 100f)
        clock.advance(16); frame(130f to 100f)
        clock.advance(16); frame(200f to 120f)
        assertEquals(listOf("down1"), out.events)
        clock.advance(16); lift()
        assertEquals(listOf("down1", "up1"), out.events)
        assertTrue(out.moveX > 0)
    }

    @Test
    fun oneFingerMovesPointerWithoutClicking() {
        frame(100f to 100f)
        for (i in 1..10) { clock.advance(16); frame(100f + i * 10 to 100f - i * 5) }
        lift()
        clock.advance(1000)
        assertTrue(out.events.isEmpty())
        assertTrue(out.moveX > 50)
        assertTrue(out.moveY < -20)
    }

    @Test
    fun twoFingerTapIsRightClick() {
        tap(2)
        assertEquals(listOf("click2"), out.events)
    }

    @Test
    fun threeFingerTapIsMiddleClick() {
        tap(3)
        assertEquals(listOf("click4"), out.events)
    }

    @Test
    fun twoFingerSwipeUpScrolls() {
        config.momentumScroll = false
        frame(100f to 400f, 160f to 400f)
        for (i in 1..10) { clock.advance(16); frame(100f to 400f - i * 20, 160f to 400f - i * 20) }
        lift()
        assertTrue(out.events.isEmpty())
        assertTrue("finger up => wheel up (natural)", out.wheel > 5)
        assertEquals(0f, out.pan, 0.001f)
    }

    @Test
    fun momentumContinuesAfterLift() {
        frame(100f to 400f, 160f to 400f)
        for (i in 1..10) { clock.advance(16); frame(100f to 400f - i * 20, 160f to 400f - i * 20) }
        lift()
        val atLift = out.wheel
        clock.advance(500)
        assertTrue(out.wheel > atLift)
    }

    @Test
    fun pinchOutZoomsIn() {
        frame(200f to 200f, 260f to 200f)
        for (i in 1..10) { clock.advance(16); frame(200f - i * 15 to 200f, 260f + i * 15 to 200f) }
        lift()
        assertTrue(out.events.isNotEmpty())
        assertTrue(out.events.all { it == "key${Mods.CMD}:${Keys.EQUAL}" })
    }

    @Test
    fun threeFingerSwipeUpIsMissionControl() {
        frame(100f to 400f, 150f to 400f, 200f to 400f)
        for (i in 1..8) { clock.advance(16); frame(100f to 400f - i * 20, 150f to 400f - i * 20, 200f to 400f - i * 20) }
        lift()
        assertEquals(listOf("key${Mods.CTRL}:${Keys.UP}"), out.events)
    }

    @Test
    fun threeFingerSwipeLeftGoesToNextDesktop() {
        frame(400f to 100f, 400f to 150f, 400f to 200f)
        for (i in 1..8) { clock.advance(16); frame(400f - i * 20 to 100f, 400f - i * 20 to 150f, 400f - i * 20 to 200f) }
        lift()
        assertEquals(listOf("key${Mods.CTRL}:${Keys.RIGHT}"), out.events)
    }

    @Test
    fun fourFingerHorizontalSwipeUsesAppSwitcher() {
        val ys = listOf(100f, 150f, 200f, 250f)
        frame(*ys.map { 200f to it }.toTypedArray())
        for (i in 1..20) { clock.advance(16); frame(*ys.map { 200f + i * 15 to it }.toTypedArray()) }
        lift()
        assertEquals("hold${Mods.CMD}", out.events.first())
        assertEquals("release", out.events.last())
        assertTrue(out.events.count { it == "key0:${Keys.TAB}" } >= 2)
    }

    @Test
    fun threeFingerDragWhenEnabled() {
        config.threeFingerDrag = true
        frame(100f to 100f, 150f to 100f, 200f to 100f)
        for (i in 1..5) { clock.advance(16); frame(100f + i * 10 to 100f, 150f + i * 10 to 100f, 200f + i * 10 to 100f) }
        lift()
        assertEquals(listOf("down1", "up1"), out.events)
        assertTrue(out.moveX > 0)
    }

    @Test
    fun longPressIsNotAClick() {
        frame(100f to 100f)
        clock.advance(600)
        lift()
        clock.advance(1000)
        assertTrue(out.events.isEmpty())
    }
}
