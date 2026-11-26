# TicTube 2.1

**A fast, modern YouTube Client for Wear OS**

Watch YouTube videos, Shorts, live streams, and audio-only podcasts/music directly from your smartwatch! ⌚️🎥🎧

### Demo

![TicTube Demo](assets/demo.gif)

---

## About

TicTube is a full-featured YouTube client engineered specifically for Android Wear OS smartwatches (both round and square displays). Built with Jetpack Compose for Wear OS and Media3, it is heavily optimized for OLED power efficiency, rotary crown navigation, low-RAM budgets, and smooth background/offline playback.

### Key Features & Capabilities

* **True Multi-Resolution Playback (`360p` / `480p` / `720p` / `1080p` + `Audio Only 🎧`):**
  * Adaptive video + original-language audio merging via Media3 `MergingMediaSource` (with clipped duration sync), preferring hardware-accelerated codecs (`H.264` / `AAC`), normalizing vertical Shorts resolution tiers (`720x1280` -> `720p`), and avoiding software `AV1` battery drain on Wear OS SoCs.
  * **0-ms Instant Quality Switching** right inside the player without losing your playback timestamp (preserving play/pause state and resume position even if switched while loading), backed by an in-memory `StreamResolver` LRU cache.
  * Dedicated **Audio-Only Mode** with an instant 1-tap **Live Audio-Only / Video** toggle directly in the player controls for 24/7 live streams (disabling video decoding with zero re-buffering) and a clean artwork stage.
  * **Smart Error Recovery:** Single-shot stream refresh with automatic safe muxed fallback (never loops infinitely) and 1-tap **"Play Offline"** fallback when a local copy exists.
* **Smartwatch Gestures, Glanceable Controls, Haptics & Rotary Controls:**
  * **Glanceable Local Clock Time** right in the player overlay, round-screen safe control insets, **Pinch-to-Zoom (`1x–3.2x`) & Clamped Pan** on the video surface, and OLED-safe dynamic `keepScreenOn` (only while actively playing/buffering).
  * **Double-Tap Seek (`-10s` / `+10s`)** with accumulating feedback (`-20s`, `+30s`) and haptic feedback; center double-tap resets zoom and toggles `Fit` / `Fill`.
  * **Interactive Scrubber Bar** with clickable active **Chapter** badge (jumps directly to Chapters), persisted **Playback Speed (`0.75x`–`2.0x`)** configurable both in-player and in Settings, **Repeat One (`🔂`)**, **Autoplay Up Next**, **Sleep Timer (`🌙`)**, and **Rotary Crown Volume Ring**.
* **Infinite Shorts Feed & YouTube Deep Links:**
  * Vertical swipe up/down for next/previous Shorts with decoupled background queue replenishment (unaffected by rapid swiping) and next-track stream prefetching.
  * Open `youtube.com` / `youtu.be` / `/shorts/` / `/live/` links directly from watch notifications in TicTube.
* **Full Search Experience, Channel Discovery & Non-Destructive Navigation:**
  * **On-watch Keyboard Search** with live debounced **YouTube Autocomplete Suggestions**, **Voice Search (`🎤`)**, removable **Recent Searches**, and **Search Filters (`All` | `Videos` | `Channels` | `Playlists`)**.
  * Dedicated **Channel Cards** in Search results with avatar, subscriber count, 1-tap open channel, and quick Subscribe/Subscribed toggle.
  * Instant back-stack restoration with scroll-position preservation (opening Search, Settings, or Topics no longer wipes and reloads your Feed).
* **Rich Video Info, Queue Viewer, Chapters & Up Next:**
  * Swipe up (or tap `ℹ️` / active chapter) for views, likes, expandable description, compact **Repeat One & Sleep Timer** toggles, **Active Playback Queue** jumper, highlighted **Video Chapters**, **Up Next / Related Videos**, and paginated **Comments**.
* **Personalization, Subscriptions Feed, Bookmarks & Background Offline Downloads:**
  * **Google Sign-In** with batched YouTube Data API v3 sync + **"Latest from Subs"** chronological feed (also powered by local subscriptions even without Google Sign-In!).
  * **Channel Pages** with Subscribe/Unsubscribe toggle and `Videos` / `Shorts` / `Live` / `Playlists` tabs.
  * Live-reactive **Saved Videos (`⭐`)** and **Offline Downloads (`.mp4` / `.m4a`)** with **Play All** / **Shuffle** queue controls, 2-tap **Clear Saved** / **Clear History** safety confirmations, used + available watch storage readout, and automatic resume positions for both online and offline media.
* **Native Wear OS MediaSession & Background Queue:**
  * Standard Media3 `MediaSessionService` + `ForwardingPlayer` supporting background queue auto-advance, Wear OS Ongoing Activity, and Bluetooth earbud Next/Previous controls.

---

## Support

If you like this project and want to support its development, you can buy me a coffee! ☕

<a href="https://buymeacoffee.com/vadson?ref=tictube&utm_source=github&utm_medium=readme&utm_campaign=tictube" target="_blank"><img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy Me A Coffee" style="height: 60px !important;width: 217px !important;" ></a>
