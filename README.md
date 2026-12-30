# WaGo (spike v0.1.1, tablet)

WhatsApp Web wrapper for Android tablets (built for Xiaomi Pad 8 Pro, landscape)
with injected privacy blur — the tablet sibling of WaGo for Windows.

Single-module Kotlin, plain system WebView, no AndroidX. Desktop Chrome UA,
persistent session (DOM storage + cookies), fail-closed blur injection
(dark veil until the page confirms blur is active — no unblurred flash).

## Blur

Per-category CSS blur, same categories as WaGo desktop: names, previews,
messages, profile pictures, media & stickers, composer. Blur is **on by
default**. The floating WaGo icon (frameless master icon, no plate/outline,
~40dp, always verbatim full colour — no grayscale/dimming/idle fade) opens
the toggle panel; settings persist and apply live. Drag the icon
anywhere — on release it snaps to the nearest left/right edge and the
position persists across restarts; long-press resets it to the default
corner. Blur on/off state shows in the panel, not on the icon. Tapping
the icon opens the panel as a popup above or below the icon, whichever
side has more room, so the icon itself is never covered; the panel
height is capped to that side's space and its middle scrolls, with the
update footer pinned.

**Press-and-hold** an element to peek; release re-blurs. Composer reveals
while focused.

## Wrapper, smooth animations kept

WaGo Android is a WhatsApp Web wrapper (system WebView engine, ~0.9 MB APK)
with injected privacy blur. WhatsApp Web transitions and animations are
left untouched for a smooth feel. The only performance work is invisible:
the blur image-tagging observer is throttled (400 ms), reads no layout
properties, and pauses while the page is hidden. The eye panel Diagnostics
shows the app's real PSS memory on the device, so footprint is measured,
not claimed. A native client like WaGo desktop would be lighter, but on
Android that means a 25-50 day port, the highest ban risk (unofficial
protocol client), and still no push notifications — the wrapper is kept.

## Spike checklist (Boss, on the pad)

1. **Login**: scan QR (or phone-number code) from primary phone. Uses 1 of 4
   linked-device slots.
2. **Session persistence**: force-stop the app, relaunch — still logged in?
   Reboot the pad, relaunch — still logged in?
3. **Blur no-flash**: cold start — chats must never appear unblurred, not
   even for a frame. Veil lifts only after blur is confirmed.
4. **Press-hold feel**: hold a name / message / avatar — reveals while held,
   re-blurs on release, doesn't accidentally open the chat.
5. **Toggles**: eye button panel, each category on/off, master off/on.
   Kill and relaunch — settings remembered?
6. **Upload**: send a photo and a document from the pad.
7. **Download**: save a received photo/document; check Downloads.
8. **Voice note**: record and send one (mic permission prompt expected).
9. **Call attempt**: 1:1 voice call, then video. WhatsApp Web calling is a
   gradual 2026 rollout and unproven in Android WebView — record what happens.
10. **Notification shim**: lock the pad 10 minutes, send yourself messages
    from another account — any notification? (Expected: unreliable.
    The phone remains the notifier.)

## Known limits (spike)

- **Background notifications are best-effort only.** Android WebView has no
  Push/Notification API and WhatsApp will not push to this app. A JS shim
  posts native notifications while the page is alive; HyperOS/Doze will
  freeze/kill it. Keep official WhatsApp on the phone for alerts.
  No foreground service in the spike (MVP decision).
- **Calls unproven** in WebView (see checklist #9).
- **Grey-zone UA**: WhatsApp Web officially supports desktop OSes only.
  Server sees a genuine WhatsApp Web linked device; the deviations are the
  desktop user-agent and local CSS injection. No automation/scraping/bulk —
  blur only. Meta can change UA gating at any time (breakage, forced logout).
- **Selector fragility**: blur targets structural/`data-testid` selectors,
  not obfuscated classes, but a WhatsApp Web DOM update can still break a
  category until selectors are patched. Fail-closed veil covers cold start,
  not a mid-session DOM change.
- Session ends on clear-data/uninstall, primary phone unused >14 days, or
  ~30 days of linked-device inactivity.

## Build

GitHub Actions on push to `main`: JDK 21, Gradle wrapper, signed release APK
(keystore from Actions secrets), published as a GitHub Release asset.
Package `com.boss.wagopad`, minSdk 26, targetSdk 36.

## Updates

Manual only: eye panel footer shows the current version and a
**Check for update** button. It queries this repo's latest GitHub Release;
if newer, **Download & install** fetches the APK and opens the system
installer (allow "Install unknown apps" for WaGo once). Same signing
certificate, so installing over keeps the WhatsApp session and settings.
No background auto-check.
