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
        config.tapToDrag = true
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
        config.tapToDrag = true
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
    fun systemCancelIsNotATap() {
        frame(100f to 100f, 150f to 100f, 200f to 100f)
        clock.advance(10)
        engine.cancel()
        clock.advance(1000)
        assertTrue(out.events.isEmpty())
    }

    @Test
    fun cancelDuringDragReleasesButton() {
        config.threeFingerDrag = true
        frame(100f to 100f, 150f to 100f, 200f to 100f)
        for (i in 1..5) { clock.advance(16); frame(100f + i * 10 to 100f, 150f + i * 10 to 100f, 200f + i * 10 to 100f) }
        engine.cancel()
        assertEquals(listOf("down1", "up1"), out.events)
    }

    private fun twoTouch(a: Pair<Float, Float>, b: Pair<Float, Float>) =
        engine.update(listOf(Touch(0, a.first, a.second), Touch(1, b.first, b.second)), clock.time)

    @Test
    fun restingFingerPlusMovingFingerDrags() {
        frame(100f to 500f)                       // left hand rests
        clock.advance(500)
        twoTouch(100f to 500f, 600f to 300f)      // right hand lands
        for (i in 1..10) { clock.advance(16); twoTouch(100f to 500f, 600f + i * 20 to 300f + i * 5) }
        assertEquals(listOf("down1"), out.events)
        assertTrue(out.moveX > 0)
        assertEquals(0f, out.wheel, 0.001f)
        engine.update(listOf(Touch(0, 100f, 500f)), clock.time) // right hand lifts: still holding
        assertEquals(listOf("down1"), out.events)
        clock.advance(16); lift()                  // resting finger lifts: drop
        assertEquals(listOf("down1", "up1"), out.events)
    }

    @Test
    fun restingFingerPlusTapIsClick() {
        frame(100f to 500f)
        clock.advance(500)
        twoTouch(100f to 500f, 600f to 300f)
        clock.advance(60)
        engine.update(listOf(Touch(0, 100f, 500f)), clock.time)
        assertEquals(listOf("click1"), out.events)
        clock.advance(100); lift()
        clock.advance(1000)
        assertEquals(listOf("click1"), out.events)
    }

    @Test
    fun quickTwoFingerScrollIsNotHoldDrag() {
        config.momentumScroll = false
        frame(100f to 400f)
        clock.advance(20)
        twoTouch(100f to 400f, 160f to 400f)
        for (i in 1..10) { clock.advance(16); twoTouch(100f to 400f - i * 20, 160f to 400f - i * 20) }
        lift()
        assertTrue(out.events.isEmpty())
        assertTrue(out.wheel > 5)
    }

    @Test
    fun twoHandPinchWithOnlyOneHandMoving() {
        twoTouch(100f to 400f, 700f to 400f)
        for (i in 1..10) { clock.advance(16); twoTouch(100f to 400f, 700f + i * 30 to 400f) }
        lift()
        assertTrue(out.events.isNotEmpty())
        assertTrue(out.events.all { it == "key${Mods.CMD}:${Keys.EQUAL}" })
    }

    private fun hand(spread: Float) = (0 until 5).map { i ->
        val a = Math.toRadians(i * 72.0)
        Touch(i, 500f + spread * Math.cos(a).toFloat(), 500f + spread * Math.sin(a).toFloat())
    }

    @Test
    fun fiveFingerSpreadShowsDesktop() {
        engine.update(hand(80f), clock.time)
        for (i in 1..10) { clock.advance(16); engine.update(hand(80f + i * 10), clock.time) }
        lift()
        assertEquals(listOf("key0:${Keys.F11}"), out.events)
    }

    @Test
    fun fiveFingerPinchOpensApps() {
        engine.update(hand(200f), clock.time)
        for (i in 1..10) { clock.advance(16); engine.update(hand(200f - i * 12), clock.time) }
        lift()
        clock.advance(500)
        assertEquals(listOf("key${Mods.CMD}:${Keys.SPACE}", "key${Mods.CMD}:${Keys.ONE}"), out.events)
    }

    @Test
    fun fourFingerTapTogglesKeyboard() {
        var toggles = 0
        engine = GestureEngine(out, config, 1f, clock, onFourFingerTap = { toggles++ })
        tap(4)
        clock.advance(1000)
        assertEquals(1, toggles)
        assertTrue(out.events.isEmpty())
    }

    @Test
    fun singleTapIsInstantByDefault() {
        tap()
        assertEquals(listOf("click1"), out.events)
    }

    @Test
    fun pointerHasNoDeadZone() {
        frame(100f to 100f)
        clock.advance(16); frame(103f to 100f) // well under the tap slop
        assertTrue(out.moveX > 0)
    }

    private fun swipe3Up() {
        frame(100f to 400f, 150f to 400f, 200f to 400f)
        for (i in 1..8) { clock.advance(16); frame(100f to 400f - i * 20, 150f to 400f - i * 20, 200f to 400f - i * 20) }
        lift()
    }

    @Test
    fun windowsThreeFingerUpIsTaskView() {
        config.host = HostProfile.WINDOWS
        swipe3Up()
        assertEquals(listOf("key${Mods.CMD}:${Keys.TAB}"), out.events)
    }

    @Test
    fun windowsThreeFingerSideUsesAltTab() {
        config.host = HostProfile.WINDOWS
        frame(400f to 100f, 400f to 150f, 400f to 200f)
        for (i in 1..8) { clock.advance(16); frame(400f + i * 20 to 100f, 400f + i * 20 to 150f, 400f + i * 20 to 200f) }
        lift()
        assertEquals("hold${Mods.ALT}", out.events.first())
        assertEquals("release", out.events.last())
    }

    @Test
    fun windowsScrollIsReversedForNaturalFeel() {
        config.host = HostProfile.WINDOWS
        config.momentumScroll = false
        frame(100f to 400f, 160f to 400f)
        for (i in 1..10) { clock.advance(16); frame(100f to 400f - i * 20, 160f to 400f - i * 20) }
        lift()
        assertTrue("finger up => wheel down on Windows", out.wheel < -5)
    }

    @Test
    fun windowsPinchUsesCtrl() {
        config.host = HostProfile.WINDOWS
        frame(200f to 200f, 260f to 200f)
        for (i in 1..10) { clock.advance(16); frame(200f - i * 15 to 200f, 260f + i * 15 to 200f) }
        lift()
        assertTrue(out.events.isNotEmpty())
        assertTrue(out.events.all { it == "key${Mods.CTRL}:${Keys.EQUAL}" })
    }

    @Test
    fun hostGuessFromName() {
        assertEquals(HostOs.MAC, HostProfile.guess("Thrishank's MacBook Air"))
        assertEquals(HostOs.WINDOWS, HostProfile.guess("DESKTOP-7K2Q9"))
        assertEquals(HostOs.IPAD, HostProfile.guess("My iPad"))
        assertEquals(null, HostProfile.guess("workstation"))
        assertEquals(HostOs.CHROMEOS, HostProfile.guess("Acer Chromebook 314"))
        assertEquals(HostOs.ANDROID, HostProfile.guess("Galaxy S24"))
        assertEquals(HostOs.KDE, HostProfile.guess("kubuntu-laptop"))
        assertEquals(HostOs.OTHER, HostProfile.guess("Samsung Smart TV"))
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
