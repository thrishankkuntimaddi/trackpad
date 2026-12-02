# Trackpad — turn any Android phone or tablet into a Bluetooth trackpad + keyboard

Works on **any Android 9+ phone or tablet** and controls **any computer with Bluetooth**: Mac, Windows, Linux, iPad,
Chromebook, Android, TVs. You get multi-finger gestures, tap / double-tap / triple-tap, two-finger scrolling with
momentum, pinch to zoom, three- and four-finger swipes, two-hand gestures and a full on-screen keyboard.

It uses Android's built-in **Bluetooth HID Device** profile. Your phone or tablet pairs as a standard Bluetooth
mouse + keyboard, so **you don't install anything on the computer**.

> iPhones and iPads can't be used *as* the trackpad. iOS doesn't let apps act as a Bluetooth mouse or keyboard.
> They work fine as the computer being controlled.

## Works with every computer
The app checks which kind of computer it's connected to (from the computer's Bluetooth name) and uses that system's
own trackpad conventions. If it can't tell, it asks once. You can change it in **Settings → Computer**.

| Gesture | Mac | Windows | Linux (GNOME/KDE) | iPad | Android / ChromeOS |
|---|---|---|---|---|---|
| 3 fingers ↑ | Mission Control | Task View | Activities | Home | Launcher |
| 3 fingers ↓ | App Exposé | Show desktop | Show desktop | Search | – |
| 3 fingers ← → | Switch desktops | Alt+Tab switcher | Switch workspaces | App switcher | Forward / Back |
| 4 fingers ← → | App switcher (⌘Tab) | Switch desktops | Alt+Tab switcher | App switcher | Alt+Tab |
| 4 fingers ↑ / ↓ | Spotlight / Show Desktop | Task View / Show desktop | Show apps / Show desktop | Home / Search | Launcher |
| Pinch | ⌘ + / − | Ctrl + / − | Ctrl + / − | ⌘ + / − | Ctrl + / − |
| 5 fingers spread / pinch | Show Desktop / Apps | Show desktop / Start | Show desktop / Show apps | Home | Launcher |

Scrolling is always "natural" (content follows your fingers) on every system. Use **Invert scroll** in settings if
you prefer the opposite. The on-screen keyboard labels its modifier keys for the connected system (⌘ ⌥ ⌃, or
Ctrl / Win / Alt, or Ctrl / Super / Alt).

## Low latency
- Touches are read as soon as they arrive (unbuffered input), not batched to the next screen refresh.
- Reports are sent from a high-priority thread and packed to the Bluetooth link rate (~125 Hz), so they never
  queue up and lag behind your finger.
- The cursor moves from the very first pixel (no dead zone).
- Clicks are instant. **Tap-then-drag** is optional (Settings), because it has to delay each click ~180 ms to
  tell a tap from the start of a drag. To drag without it, rest one finger and move another, or turn on
  three-finger drag.

## Gestures (shown for Mac; see the table above for other systems)

| Gesture | What happens on the Mac |
|---|---|
| 1 finger move | Move pointer |
| 1-finger tap | Left click |
| Double tap / triple tap | Double click / triple click (select word / select line) |
| Tap, then touch again and move | Drag (if "Tap then drag" is on in Settings) |
| 2-finger tap | Right click |
| 2-finger move | Scroll vertically and horizontally, with momentum after you lift |
| 2-finger pinch out / in | Zoom in / out (⌘ + / ⌘ −) |
| 3-finger tap | Middle click (opens links in new tab) |
| 3-finger swipe up | Mission Control (⌃↑) |
| 3-finger swipe down | App Exposé (⌃↓) |
| 3-finger swipe left / right | Next / previous desktop (⌃→ / ⌃←) |
| 4-finger swipe left / right | App switcher (⌘ is held while your fingers stay down; keep sliding to pick an app, lift to switch) |
| 4-finger swipe down | Show Desktop (F11) |
| 4-finger swipe up | Spotlight (⌘ Space) |

### Both hands
| Gesture | What happens on the Mac |
|---|---|
| Rest one finger still (~½ s), then move a finger of the other hand | Drag (the resting finger "holds the click"; lift it to drop) |
| Rest one finger, tap with the other hand | Click |
| One finger from each hand moving apart / together | Zoom in / out (works even if only one hand moves) |
| 5+ fingers spread out | Show Desktop |
| 5+ fingers pinch together | Apps (Spotlight's app view) |

### Keyboard
**4-finger tap** (all four fingers touch and lift together) shows a full Mac-layout keyboard. A smaller trackpad
stays above it, and another 4-finger tap there hides the keyboard. The **Keyboard / Trackpad** button in the top
bar does the same.
- Keys press when your finger touches and release when it lifts, so holding a key auto-repeats on the Mac, and chords
  work (hold ⌘ with one finger, tap C with another).
- Tap a modifier (⇧ ⌃ ⌥ ⌘) on its own and it applies to the next key (it turns blue).
- Includes esc, F1–F12, arrows, caps lock, tab, delete and return.

**Three-finger drag** (Settings): when it is on, 3 fingers drag windows and selections the way the macOS
accessibility option does, and each swipe gesture moves up one finger (the 3-finger swipes need 4 fingers,
the 4-finger swipes need 5).

Settings: pointer DPI, scroll speed, tap to click, tap to drag, three-finger drag, invert vertical and horizontal
scroll, momentum, haptics, finger glow.

## Install

1. Build (or download) the APK:
   ```bash
   ./gradlew assembleRelease        # -> app/build/outputs/apk/release/app-release.apk
   ```
2. Install it on the tablet:
   - With USB debugging: `adb install -r app/build/outputs/apk/release/app-release.apk`
   - Or copy the APK to the tablet and open it. You may need to allow "Install unknown apps".

## Pair with your Mac

1. Open **Trackpad** on the tablet and allow the Bluetooth permissions.
2. Tap **Pair new** and allow the tablet to be discoverable.
3. On the Mac, open **System Settings → Bluetooth** and click **Connect** next to the tablet's name.
4. Confirm the pairing code on both screens. The status dot turns green when it's connected.

Next time, open the app and it reconnects to the last Mac automatically. You can also tap **Connect**.

While the trackpad is active, the app shows a "Trackpad active" notification. Android 13+ disconnects Bluetooth HID
apps that go to the background, and that notification keeps the connection alive when the screen turns off or you
switch apps. Tap **Stop** on the notification to shut the trackpad down.

> **Already paired the tablet with the Mac before?** Remove the pairing on both sides first ("Forget This Device"),
> then pair again. Otherwise the Mac won't see the tablet's trackpad (HID) service.

### macOS tips
- **Pointer DPI** (in-app setting, 200–3200, default 600): the number of pointer steps sent for each physical inch your
  finger moves. It's measured from the screen's real pixel density (the Pad 5 is ~276 px/inch), so it works like a
  mouse's DPI: higher means a faster cursor. macOS tunes its acceleration for ~400 DPI mice. Fine-tune with
  **System Settings → Mouse → Tracking speed**.
- If 3-finger swipes switch desktops in the wrong direction or do nothing, check **System Settings → Keyboard →
  Keyboard Shortcuts → Mission Control**. The ⌃←/⌃→/⌃↑/⌃↓ shortcuts must be enabled.
- If Show Desktop doesn't work, enable F11 under the same Mission Control shortcuts.
- If scrolling goes the wrong way, use **Invert vertical / horizontal scroll** in the app settings.

## Xiaomi / MIUI / HyperOS tablets
MIUI's own **3-finger gestures** (swipe down for a screenshot, swipe sideways for split screen) take over any touch
with 3 or more fingers, so the app's 3- and 4-finger gestures get cancelled. Turn them off in
**Settings → Additional settings → Gesture shortcuts**, or over USB:
`adb shell settings put system enable_three_gesture 0`.
When the system does take a gesture, the app shows "Blocked by tablet system gesture".

## Limitations
- A Bluetooth device can only send mouse and keyboard events to macOS. The Mac won't accept the raw multitouch data
  a Magic Trackpad sends. So gestures are translated into clicks, wheel scrolling and keyboard shortcuts. Because
  of that, scrolling is in wheel steps rather than pixel-smooth, and pinch zooms in steps.
- Your tablet's Bluetooth stack must support the HID Device profile. Most phones and tablets on Android 9+ do. If
  yours doesn't, the app shows "doesn't support the Bluetooth HID Device profile".

## Project layout
```
app/src/main/java/com/thrishank/trackpad/
  gesture/GestureEngine.kt   touch frames -> trackpad actions (pure Kotlin, unit tested)
  hid/HidDescriptor.kt       HID report descriptor: mouse (wheel + pan) + keyboard
  hid/HidManager.kt          Bluetooth HID registration, connection, coalesced report sending
  ui/TrackpadView.kt         touch surface + finger visuals
  ui/MainActivity.kt         status bar, pairing, connect, settings
```
Run the tests with `./gradlew testDebugUnitTest`.

## Privacy, terms and Google Play
- [Privacy Policy](https://thrishankkuntimaddi.github.io/trackpad/privacy.html): the app has no internet permission
  and collects no data.
- [Terms of Service](https://thrishankkuntimaddi.github.io/trackpad/terms.html)
- Publishing to Google Play: see [PLAY_STORE.md](PLAY_STORE.md). Listing text and graphics are in [`store/`](store/).
