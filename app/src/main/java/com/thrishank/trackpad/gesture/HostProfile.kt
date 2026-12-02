package com.thrishank.trackpad.gesture

/** The computer/tablet being controlled. Each one gets its native gesture conventions. */
enum class HostOs(val displayName: String) {
    MAC("Mac"),
    WINDOWS("Windows"),
    LINUX("Linux (GNOME / other)"),
    KDE("Linux (KDE Plasma)"),
    CHROMEOS("Chromebook"),
    ANDROID("Android phone / tablet"),
    IPAD("iPad"),
    OTHER("TV / console / other"),
}

/** Something a gesture can trigger on the host. */
enum class HostAction { NONE, NEXT_DESKTOP, PREV_DESKTOP, OVERVIEW, APP_WINDOWS, SHOW_DESKTOP, SEARCH, APPS, BACK, FORWARD, APP_SWITCHER }

/** One key combo; [delayMs] is waited before sending it (for multi-step shortcuts). */
data class Stroke(val mods: Int, val key: Int, val delayMs: Long = 0, val consumer: Int = 0)

/** What a multi-finger swipe does, by the direction the fingers move. */
data class Swipes(val up: HostAction, val down: HostAction, val left: HostAction, val right: HostAction)

class HostProfile(
    val os: HostOs,
    /** True when the host itself reverses the wheel for "natural" scrolling (macOS, iPadOS). */
    val hostNaturalScroll: Boolean,
    val zoomModifier: Int,
    /** Modifier held while cycling apps (⌘ on Apple, Alt elsewhere). */
    val appSwitchModifier: Int,
    val threeFinger: Swipes,
    val fourFinger: Swipes,
    val handSpread: HostAction,
    val handPinch: HostAction,
    private val strokes: Map<HostAction, List<Stroke>>,
    private val labels: Map<HostAction, String>,
) {
    fun strokes(action: HostAction): List<Stroke> = strokes[action] ?: emptyList()
    fun label(action: HostAction): String = labels[action] ?: ""

    companion object {
        private const val CTRL = Mods.CTRL
        private const val ALT = Mods.ALT
        private const val GUI = Mods.CMD // ⌘ / Windows key / Super – same HID key

        val MAC = HostProfile(
            os = HostOs.MAC,
            hostNaturalScroll = true,
            zoomModifier = GUI,
            appSwitchModifier = GUI,
            threeFinger = Swipes(HostAction.OVERVIEW, HostAction.APP_WINDOWS, HostAction.NEXT_DESKTOP, HostAction.PREV_DESKTOP),
            fourFinger = Swipes(HostAction.SEARCH, HostAction.SHOW_DESKTOP, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            handSpread = HostAction.SHOW_DESKTOP,
            handPinch = HostAction.APPS,
            strokes = mapOf(
                HostAction.NEXT_DESKTOP to listOf(Stroke(CTRL, Keys.RIGHT)),
                HostAction.PREV_DESKTOP to listOf(Stroke(CTRL, Keys.LEFT)),
                HostAction.OVERVIEW to listOf(Stroke(CTRL, Keys.UP)),
                HostAction.APP_WINDOWS to listOf(Stroke(CTRL, Keys.DOWN)),
                HostAction.SHOW_DESKTOP to listOf(Stroke(0, Keys.F11)),
                HostAction.SEARCH to listOf(Stroke(GUI, Keys.SPACE)),
                HostAction.APPS to listOf(Stroke(GUI, Keys.SPACE), Stroke(GUI, Keys.ONE, 250)),
                HostAction.BACK to listOf(Stroke(GUI, Keys.LEFT_BRACKET)),
                HostAction.FORWARD to listOf(Stroke(GUI, Keys.RIGHT_BRACKET)),
            ),
            labels = mapOf(
                HostAction.NEXT_DESKTOP to "Next desktop →", HostAction.PREV_DESKTOP to "← Previous desktop",
                HostAction.OVERVIEW to "Mission Control", HostAction.APP_WINDOWS to "App Exposé",
                HostAction.SHOW_DESKTOP to "Show Desktop", HostAction.SEARCH to "Spotlight",
                HostAction.APPS to "Apps", HostAction.APP_SWITCHER to "App Switcher",
            ),
        )

        /** Mirrors Windows Precision Touchpad defaults. */
        val WINDOWS = HostProfile(
            os = HostOs.WINDOWS,
            hostNaturalScroll = false,
            zoomModifier = CTRL,
            appSwitchModifier = ALT,
            threeFinger = Swipes(HostAction.OVERVIEW, HostAction.SHOW_DESKTOP, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            fourFinger = Swipes(HostAction.OVERVIEW, HostAction.SHOW_DESKTOP, HostAction.NEXT_DESKTOP, HostAction.PREV_DESKTOP),
            handSpread = HostAction.SHOW_DESKTOP,
            handPinch = HostAction.APPS,
            strokes = mapOf(
                HostAction.NEXT_DESKTOP to listOf(Stroke(CTRL or GUI, Keys.RIGHT)),
                HostAction.PREV_DESKTOP to listOf(Stroke(CTRL or GUI, Keys.LEFT)),
                HostAction.OVERVIEW to listOf(Stroke(GUI, Keys.TAB)),
                HostAction.SHOW_DESKTOP to listOf(Stroke(GUI, Keys.D)),
                HostAction.SEARCH to listOf(Stroke(GUI, Keys.S)),
                HostAction.APPS to listOf(Stroke(GUI, 0)), // Start menu
                HostAction.BACK to listOf(Stroke(ALT, Keys.LEFT)),
                HostAction.FORWARD to listOf(Stroke(ALT, Keys.RIGHT)),
            ),
            labels = mapOf(
                HostAction.NEXT_DESKTOP to "Next desktop →", HostAction.PREV_DESKTOP to "← Previous desktop",
                HostAction.OVERVIEW to "Task View", HostAction.SHOW_DESKTOP to "Show desktop",
                HostAction.SEARCH to "Search", HostAction.APPS to "Start", HostAction.APP_SWITCHER to "Alt + Tab",
            ),
        )

        /**
         * GNOME defaults. Super+Page Up/Down switches workspaces on both old (3.x, vertical) and
         * new (40+, horizontal) GNOME. GNOME has no default "show desktop" key, so swiping down
         * toggles the overview instead.
         */
        val LINUX = HostProfile(
            os = HostOs.LINUX,
            hostNaturalScroll = false,
            zoomModifier = CTRL,
            appSwitchModifier = ALT,
            threeFinger = Swipes(HostAction.OVERVIEW, HostAction.OVERVIEW, HostAction.NEXT_DESKTOP, HostAction.PREV_DESKTOP),
            fourFinger = Swipes(HostAction.APPS, HostAction.OVERVIEW, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            handSpread = HostAction.OVERVIEW,
            handPinch = HostAction.APPS,
            strokes = mapOf(
                HostAction.NEXT_DESKTOP to listOf(Stroke(GUI, Keys.PAGE_DOWN)),
                HostAction.PREV_DESKTOP to listOf(Stroke(GUI, Keys.PAGE_UP)),
                HostAction.OVERVIEW to listOf(Stroke(GUI, 0)), // Activities overview
                HostAction.SEARCH to listOf(Stroke(GUI, 0)),
                HostAction.APPS to listOf(Stroke(GUI, Keys.A)),
                HostAction.BACK to listOf(Stroke(ALT, Keys.LEFT)),
                HostAction.FORWARD to listOf(Stroke(ALT, Keys.RIGHT)),
            ),
            labels = mapOf(
                HostAction.NEXT_DESKTOP to "Next workspace →", HostAction.PREV_DESKTOP to "← Previous workspace",
                HostAction.OVERVIEW to "Activities", HostAction.SHOW_DESKTOP to "Show desktop",
                HostAction.SEARCH to "Search", HostAction.APPS to "Show apps", HostAction.APP_SWITCHER to "Alt + Tab",
            ),
        )

        val IPAD = HostProfile(
            os = HostOs.IPAD,
            hostNaturalScroll = true,
            zoomModifier = GUI,
            appSwitchModifier = GUI,
            threeFinger = Swipes(HostAction.OVERVIEW, HostAction.SEARCH, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            fourFinger = Swipes(HostAction.OVERVIEW, HostAction.SEARCH, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            handSpread = HostAction.OVERVIEW,
            handPinch = HostAction.OVERVIEW,
            strokes = mapOf(
                HostAction.OVERVIEW to listOf(Stroke(GUI, Keys.H)), // Home
                HostAction.SEARCH to listOf(Stroke(GUI, Keys.SPACE)),
                HostAction.BACK to listOf(Stroke(GUI, Keys.LEFT_BRACKET)),
                HostAction.FORWARD to listOf(Stroke(GUI, Keys.RIGHT_BRACKET)),
            ),
            labels = mapOf(
                HostAction.OVERVIEW to "Home", HostAction.SEARCH to "Search", HostAction.APP_SWITCHER to "App Switcher",
            ),
        )

        /**
         * KDE Plasma 5 and 6 defaults: Meta+Ctrl+arrows switch desktops, Ctrl+F12 peeks at the
         * desktop, Alt+F1 opens the launcher, Alt+F2 opens KRunner, Meta+W opens Overview (5.25+).
         */
        val KDE = HostProfile(
            os = HostOs.KDE,
            hostNaturalScroll = false,
            zoomModifier = CTRL,
            appSwitchModifier = ALT,
            threeFinger = Swipes(HostAction.OVERVIEW, HostAction.SHOW_DESKTOP, HostAction.NEXT_DESKTOP, HostAction.PREV_DESKTOP),
            fourFinger = Swipes(HostAction.APPS, HostAction.SHOW_DESKTOP, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            handSpread = HostAction.SHOW_DESKTOP,
            handPinch = HostAction.APPS,
            strokes = mapOf(
                HostAction.NEXT_DESKTOP to listOf(Stroke(CTRL or GUI, Keys.RIGHT)),
                HostAction.PREV_DESKTOP to listOf(Stroke(CTRL or GUI, Keys.LEFT)),
                HostAction.OVERVIEW to listOf(Stroke(GUI, Keys.W)),
                HostAction.SHOW_DESKTOP to listOf(Stroke(CTRL, Keys.F12)),
                HostAction.SEARCH to listOf(Stroke(ALT, Keys.F2)),
                HostAction.APPS to listOf(Stroke(ALT, Keys.F1)),
                HostAction.BACK to listOf(Stroke(ALT, Keys.LEFT)),
                HostAction.FORWARD to listOf(Stroke(ALT, Keys.RIGHT)),
            ),
            labels = mapOf(
                HostAction.NEXT_DESKTOP to "Next desktop →", HostAction.PREV_DESKTOP to "← Previous desktop",
                HostAction.OVERVIEW to "Overview", HostAction.SHOW_DESKTOP to "Peek at desktop",
                HostAction.SEARCH to "KRunner", HostAction.APPS to "Application launcher", HostAction.APP_SWITCHER to "Alt + Tab",
            ),
        )

        /**
         * ChromeOS. Overview is the "show windows" key, sent as Consumer "AC Desktop Show All
         * Windows" (0x29F), which ChromeOS maps to that key. On a non-Chromebook keyboard the
         * Windows/⌘ key acts as Search, so Search+[ / ] switch desks.
         */
        val CHROMEOS = HostProfile(
            os = HostOs.CHROMEOS,
            hostNaturalScroll = false,
            zoomModifier = CTRL,
            appSwitchModifier = ALT,
            threeFinger = Swipes(HostAction.OVERVIEW, HostAction.OVERVIEW, HostAction.FORWARD, HostAction.BACK),
            fourFinger = Swipes(HostAction.APPS, HostAction.OVERVIEW, HostAction.NEXT_DESKTOP, HostAction.PREV_DESKTOP),
            handSpread = HostAction.OVERVIEW,
            handPinch = HostAction.APPS,
            strokes = mapOf(
                HostAction.OVERVIEW to listOf(Stroke(0, 0, consumer = 0x29F)),
                HostAction.NEXT_DESKTOP to listOf(Stroke(GUI, Keys.RIGHT_BRACKET)),
                HostAction.PREV_DESKTOP to listOf(Stroke(GUI, Keys.LEFT_BRACKET)),
                HostAction.APPS to listOf(Stroke(GUI, 0)), // Launcher
                HostAction.SEARCH to listOf(Stroke(GUI, 0)),
                HostAction.BACK to listOf(Stroke(ALT, Keys.LEFT)),
                HostAction.FORWARD to listOf(Stroke(ALT, Keys.RIGHT)),
            ),
            labels = mapOf(
                HostAction.OVERVIEW to "Overview", HostAction.NEXT_DESKTOP to "Next desk →",
                HostAction.PREV_DESKTOP to "← Previous desk", HostAction.APPS to "Launcher",
                HostAction.BACK to "← Back", HostAction.FORWARD to "Forward →", HostAction.APP_SWITCHER to "Alt + Tab",
            ),
        )

        /**
         * Android phones/tablets. Android's default key map turns Esc into Back and Meta+Esc into
         * Home (works on every Android version); Alt+Tab opens recents.
         */
        val ANDROID = HostProfile(
            os = HostOs.ANDROID,
            hostNaturalScroll = false,
            zoomModifier = CTRL,
            appSwitchModifier = ALT,
            threeFinger = Swipes(HostAction.APPS, HostAction.NONE, HostAction.FORWARD, HostAction.BACK),
            fourFinger = Swipes(HostAction.APPS, HostAction.NONE, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            handSpread = HostAction.APPS,
            handPinch = HostAction.APPS,
            strokes = mapOf(
                HostAction.APPS to listOf(Stroke(GUI, Keys.ESC)), // Home
                HostAction.BACK to listOf(Stroke(0, Keys.ESC)),
                HostAction.FORWARD to listOf(Stroke(ALT, Keys.RIGHT)),
            ),
            labels = mapOf(
                HostAction.APPS to "Home", HostAction.BACK to "← Back", HostAction.FORWARD to "Forward →",
                HostAction.APP_SWITCHER to "Recent apps",
            ),
        )

        /** TVs, consoles and anything else: plain mouse + browser-style navigation. */
        val OTHER = HostProfile(
            os = HostOs.OTHER,
            hostNaturalScroll = false,
            zoomModifier = CTRL,
            appSwitchModifier = ALT,
            threeFinger = Swipes(HostAction.OVERVIEW, HostAction.NONE, HostAction.FORWARD, HostAction.BACK),
            fourFinger = Swipes(HostAction.OVERVIEW, HostAction.NONE, HostAction.APP_SWITCHER, HostAction.APP_SWITCHER),
            handSpread = HostAction.OVERVIEW,
            handPinch = HostAction.OVERVIEW,
            strokes = mapOf(
                HostAction.OVERVIEW to listOf(Stroke(GUI, 0)), // launcher / all apps
                HostAction.BACK to listOf(Stroke(ALT, Keys.LEFT)),
                HostAction.FORWARD to listOf(Stroke(ALT, Keys.RIGHT)),
            ),
            labels = mapOf(
                HostAction.OVERVIEW to "Launcher", HostAction.BACK to "← Back", HostAction.FORWARD to "Forward →",
                HostAction.APP_SWITCHER to "Alt + Tab",
            ),
        )

        fun of(os: HostOs) = when (os) {
            HostOs.MAC -> MAC
            HostOs.WINDOWS -> WINDOWS
            HostOs.LINUX -> LINUX
            HostOs.KDE -> KDE
            HostOs.CHROMEOS -> CHROMEOS
            HostOs.ANDROID -> ANDROID
            HostOs.IPAD -> IPAD
            HostOs.OTHER -> OTHER
        }

        /** Best guess from the host's Bluetooth name; null when we can't tell. */
        fun guess(deviceName: String?): HostOs? {
            val n = deviceName?.lowercase() ?: return null
            return when {
                "macbook" in n || "imac" in n || "mac mini" in n || "mac pro" in n || "mac studio" in n ||
                    n.endsWith(" mac") || n == "mac" -> HostOs.MAC
                "ipad" in n -> HostOs.IPAD
                n.startsWith("desktop-") || n.startsWith("laptop-") || "windows" in n || "surface" in n -> HostOs.WINDOWS
                "kde" in n || "kubuntu" in n || "neon" in n || "plasma" in n -> HostOs.KDE
                "ubuntu" in n || "fedora" in n || "linux" in n || "debian" in n || "arch" in n -> HostOs.LINUX
                "chromebook" in n || "chromebox" in n -> HostOs.CHROMEOS
                " tv" in n || n.endsWith("tv") || "bravia" in n || "playstation" in n || "xbox" in n -> HostOs.OTHER
                "android" in n || "pixel" in n || "galaxy" in n || "redmi" in n || "xiaomi" in n ||
                    "oneplus" in n || "poco" in n -> HostOs.ANDROID
                else -> null
            }
        }
    }
}
