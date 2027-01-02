# Moonlight Android — `vibe` fork

This is **alantian's personal fork** of [moonlight-stream/moonlight-android](https://github.com/moonlight-stream/moonlight-android),
tuned for the [Vibeshine](https://github.com/Nonary/vibeshine) host while staying compatible with stock
Sunshine and GFE (every addition is feature-detected and falls back to upstream behaviour).

[![Build (vibe)](https://github.com/alantian/moonlight-android/actions/workflows/build.yml/badge.svg?branch=vibe)](https://github.com/alantian/moonlight-android/actions/workflows/build.yml?query=branch%3Avibe)
[![Latest release](https://img.shields.io/github/v/release/alantian/moonlight-android?label=download)](https://github.com/alantian/moonlight-android/releases/latest)

**Download:** [latest release](https://github.com/alantian/moonlight-android/releases/latest) — APK (root and non-root variants). Every push to `vibe` is also built by [CI](https://github.com/alantian/moonlight-android/actions/workflows/build.yml?query=branch%3Avibe) (development builds under *Artifacts*; GitHub login required).


## What this fork adds over upstream

**Vibeshine host features**
- "Use a virtual display on the host" (Automatic / Always / Never) and "Host display scale" (50–300 %) in Host Settings, same choices as our Qt/iOS clients — from [Artemis](https://github.com/ClassicOldSong/moonlight-android) (sent only to hosts that support them) ([how to use](adds-doc.md#virtual-display-and-host-display-scale))
- Request VRR from host, host warnings, PlayStation controller hint — ported from [Nonary/moonlight-qt](https://github.com/Nonary/moonlight-qt) ([how to use](adds-doc.md#request-vrr-from-host))
- Client name; box-art cache keyed on the host's art version ([how to use](adds-doc.md#client-name))
- Sleep Host from the PC menu, or "Quit App and Sleep Host" while an app is still running (idea from [craigmdennis/moonlight-tvos](https://github.com/craigmdennis/moonlight-tvos)) ([how to use](adds-doc.md#sleep-host))
- On Vibeshine hosts that advertise runtime bitrate: in-stream menu on the Back button (can be disabled) with Increase / Decrease / Set Bitrate…, and Ctrl+Alt+Shift+Up/Down; above 500 Mbps on hosts that allow it. On other hosts Back disconnects and the keys go to the host, as upstream ([how to use](adds-doc.md#stream-menu-and-runtime-bitrate))
- Resolution… / Frame Rate… in that stream menu (so on the same hosts only; not in remote-session tiles): reconnects with the new values for this stream only (from kiyor/moonlight-ios via our iOS client) ([how to use](adds-doc.md#changing-resolution-or-frame-rate-during-a-stream))
- Auto-reconnect after a dropped stream (on by default), with fresh input-encryption keys per attempt — same rules, limits and wording as our Qt/iOS clients, from [qiin2333/moonlight-qt](https://github.com/qiin2333/moonlight-qt) ([how to use](adds-doc.md#auto-reconnect))
- Wait through network dropouts: optional longer wait (15/20/30/60 s instead of 10 s) before a silent network (Wi-Fi roam or dropout, VPN path change) ends the stream; off by default, needs the host's own timeout raised too — same choices and wording as our Qt client, from [RamazanKara/nightjar](https://github.com/RamazanKara/nightjar) ([how to use](adds-doc.md#wait-through-network-dropouts))
- A game that exits on the host (quit from inside the game) ends the stream like a normal game exit instead of "Connection terminated, error -1" and is not auto-reconnected: on -1 Moonlight asks the host's /serverinfo whether a game is still running (any host; no answer or a running game keeps the old behaviour) — same rule on Qt, Android and iOS, from [FoggyBytes/StreamLight](https://github.com/FoggyBytes/StreamLight)
- Host CPU/GPU/encoder metrics and the host frame-limiter setting in the performance overlay (frame limiter also in PC details) ([how to use](adds-doc.md#performance-overlay-host-metrics-and-latency))
- Host OS (Windows / Linux / macOS / FreeBSD) shown in the PC's "View Details" when the host reports it (Vibeshine `HostPlatform`, canary builds; other hosts: no line) — from [Nonary/vibeshine](https://github.com/Nonary/vibeshine) c6c5acf4b; same on Qt and iOS
- Remote Monitor / Remote Input tiles with clear labels and no quit prompt ([how to use](adds-doc.md#remote-monitor-and-remote-input-tiles))
- Clear message when the host refuses a stream for exceeding its pacing limit
- Clear message when the host could not start the stream (RTSP 503), instead of a misleading firewall/port hint — from [Nonary/moonlight-qt](https://github.com/Nonary/moonlight-qt)
- Glass-to-glass latency estimate (capture to display submit) in the performance overlay, on hosts that send capture timestamps — same rules as our Qt/iOS clients (from [Nonary/moonlight-qt](https://github.com/Nonary/moonlight-qt)) ([how to use](adds-doc.md#performance-overlay-host-metrics-and-latency))

**PyroWave codec**
- **[PyroWave user guide](https://github.com/alantian/moonlight-pyrowave/blob/vibe/docs/USER-GUIDE.md)**: settings, link calibration, overlay and troubleshooting, shared by the PC, Android and iOS/tvOS forks
- Vulkan renderer and PyroWave decoder — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android) ([how to use](adds-doc.md#pyrowave-codec))
- Partial decoding of damaged frames, late-frame deadline — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android); Adreno freeze fix — from [Delos](https://github.com/DELOS-STREAM/DELOS-android) ([how to use](adds-doc.md#pyrowave-late-frames))
- Vulkan 1.1 devices supported — ported from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android); offered only when the host clearly advertises PyroWave; follows host-side resolution caps
- PyroWave link calibration from the PC menu (UDP loss test, frame pace remembered per host, entry shown on hosts that advertise PyroWave; the test needs a host with the UDP probe) and the wired link-speed pacing hint — ported from [Nonary/moonlight-qt](https://github.com/Nonary/moonlight-qt) ([how to use](adds-doc.md#pyrowave-link-calibration))
- "Hold Last Good PyroWave Frame" (off by default): briefly keeps the last complete frame instead of a damaged one, ≤100 ms — idea from [aixile/moonlight-ios](https://github.com/aixile/moonlight-ios), same setting as the Qt and iOS forks ([how to use](adds-doc.md#hold-last-good-pyrowave-frame))
- "YUV 4:4:4 (PyroWave)" (off by default): full-resolution colour for PyroWave streams, 8-bit and 10-bit, decoded in the Vulkan renderer; only requested when the host advertises PyroWave 4:4:4 and this device can decode it, otherwise the stream stays 4:2:0 — same behaviour as [Nonary/moonlight-qt](https://github.com/Nonary/moonlight-qt)'s PyroWave 4:4:4, same setting name as the iOS fork ([how to use](adds-doc.md#yuv-444-pyrowave))
- Faster PyroWave 4:4:4 decoding: when the finest detail bands of a colour plane stay empty, the Vulkan decoder skips their reconstruction work (decoded picture unchanged) — from [Nonary/moonlight-qt](https://github.com/Nonary/moonlight-qt), via the shared [moonlight-pyrowave](https://github.com/alantian/moonlight-pyrowave/tree/vibe) stack
- "PyroWave GPU boost" (off by default; more battery use): light GPU work between PyroWave decodes so the GPU keeps its clock up, for faster, steadier decodes on phones whose GPU clocks down — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android) ([how to use](adds-doc.md#pyrowave-gpu-boost))
- Severe packet-loss warning ("Reduce bitrate to prevent shimmering", same thresholds and wording as Qt) — from [Nonary/moonlight-qt](https://github.com/Nonary/moonlight-qt)
- One "Video bitrate" slider for every codec, as our Qt/iOS clients: it goes from 5 to 3000 Mbps (same notch steps as the other codecs) while PyroWave is the codec, and warns below 200 Mbps; for PyroWave it is the total wire budget (picture + FEC, headers, audio, control) and choosing PyroWave raises it to at least the PyroWave default for the stream mode (the author's image recommendation as wire rate, e.g. 285 Mbps at 1080p60, as our Qt client; shared moonlight-pyrowave core) ([how to use](adds-doc.md#pyrowave-codec))
- No client-side bitrate cap: the "Video bitrate" slider goes up to 2000 Mbps for H.264/HEVC/AV1 (the most Sunshine hosts can encode) and 3000 Mbps for PyroWave (steps that grow with the bitrate: 0.5 Mbps at the bottom, 10 Mbps between 30 and 80 Mbps, the same as our Qt and iOS clients; one step per D-pad press; defaults unchanged; the host may still limit the bitrate), as our Qt client ([how to use](adds-doc.md#video-bitrate-range))
- "Metered network bitrate" (off by default): a second bitrate for streams started on mobile data or another metered network; PyroWave keeps the Video bitrate — idea from [Moonlight V+](https://github.com/qiin2333/moonlight-vplus) ([how to use](adds-doc.md#metered-network-bitrate))
- "Bitrate" and "PyroWave frames with missing packets" lines in the performance overlay, as our Qt/iOS clients ([how to use](adds-doc.md#performance-overlay-host-metrics-and-latency))

**Audio**
- AC-3 and E-AC-3 passthrough handles partial audio writes with a per-frame deadline and stops promptly on disconnect ([sherwingm](https://github.com/sherwingm/moonlight-android/commit/500522bc372f192326e2111f0807dc6006e9890e)).
- With adaptive buffering enabled, AudioTrack and AAudio blend away sustained PCM backlog above the refill target (Delos) ([how to use](adds-doc.md#adaptive-audio-buffer)).
- "Auto" surround sound choice (Stereo stays the default): each stream asks for 7.1, 5.1 or stereo depending on the current output's channels and Android 13+ spatial audio; the setting shows what Auto gives now — from [Delos](https://github.com/DELOS-STREAM/DELOS-android) ([how to use](adds-doc.md#surround-sound-auto))
- Dolby AC-3 / E-AC-3 passthrough to receivers (off by default, Android 10+) ([how to use](adds-doc.md#dolby-audio-passthrough))
- "High-quality Dolby audio" (off by default): asks a Vibeshine host for the higher Dolby bitrate during passthrough (the host-side `high_quality_audio` setting moved to the client) ([how to use](adds-doc.md#high-quality-dolby-audio))
- AAudio low-latency output (opt-in) — from [Artemide](https://github.com/derflacco/moonlight-android) ([how to use](adds-doc.md#aaudio-low-latency-audio-output))
- "Adaptive audio buffer" (off by default): fewer audio crackles when Wi-Fi delivers audio in bursts, at the cost of some audio latency after a network stall; works with AudioTrack and AAudio, same setting as our Qt client — from [Aixile/moonlight-ios PR #1](https://github.com/alantian/moonlight-ios/pull/1) ([how to use](adds-doc.md#adaptive-audio-buffer))

**Video**
- Size stream and PyroWave calibration packets for the route to the PC. A split VPN leaves direct LAN traffic at full size ([Delos](https://github.com/DELOS-STREAM/DELOS-android/commit/222c03672e)).
- Release the display mode request as the stream closes to avoid extra TV refresh rate switches ([trexx](https://github.com/trexx/moonlight-android/commit/5b286b27b627289418fb4a4d3d231daa7aba49d3)).
- Avoid decoder hangs and lost HDR changes during consecutive recoveries ([trexx](https://github.com/trexx/moonlight-android/commit/97f3d6993510f07f739d279711a26692d3f86e5f)).
- On Android 13 and later a confirmed Wi-Fi 7 connection keeps the high-performance lock and skips the low-latency lock to avoid link interruptions (Delos).
- A late codec restart during shutdown no longer waits for an exited renderer (reported by Moonlight V+).
- Display selection keeps the current resolution when it fits the stream and supports the selected refresh rate and HDR mode, including on portrait phones (Moonlight X).
- Vulkan video renderer (opt-in, Android 10+) with "Sync to host frame timing" frame pacing, a "Jitter buffer" setting and "Spatial Dithering" (off by default) — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android) ([how to use](adds-doc.md#vulkan-renderer-host-frame-timing-and-dithering))
- "Fractional V-Sync" (off by default): with "Prefer lowest latency" frame pacing on a screen at 2–4× the stream's frame rate (60 FPS on 120 Hz), every frame stays for the same number of refreshes, so motion doesn't judder — ported from [RamazanKara/nightjar](https://github.com/RamazanKara/nightjar) ([how to use](adds-doc.md#fractional-v-sync))
- Opt-in vendor low-latency decoder settings (Qualcomm, MediaTek, Xiaomi XRing from Moonlight V+) — from [Artemis](https://github.com/ClassicOldSong/moonlight-android), [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android), [Artemide](https://github.com/derflacco/moonlight-android) ([how to use](adds-doc.md#ultra-low-latency-decoder-options))
- Decoder-stall recovery: a key frame is requested when the decoder silently drops a frame, and a decoder that stops giving out frames is flushed, then restarted — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android)
- Decoder-hang fallback (automatic): a decoder that takes no input for 5 s is reset instead of leaving the picture frozen until the stream is quit; if it hangs again before it has run well, it is set up again without its vendor low-latency keys (Android's own low-latency flag stays), and that decoder starts without them in later streams until the app or system is updated; a decoder that still hangs ends the stream with a decoder error — from [Nightjar](https://github.com/RamazanKara/nightjar)
- Full-resolution stream surface on 4K TV modes: Android TV lays out apps at 1080p even on a 4K display mode, so the video surface (and the PyroWave Vulkan swapchain) used to be 1080p; it is now sized to the stream (fitted to the display mode, never larger than the stream), for every decoder — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android)
- HDR-capable display mode selection on Android 14+ — ported from [Moonlight V+](https://github.com/qiin2333/moonlight-vplus)
- "TV display keepalive" (Automatic on TVs, Off elsewhere; Always / Off to choose): fixes TVs whose picture stutters, freezes, flashes or restarts unless the performance overlay is shown, by keeping an invisible layer over the video (a transparent child SurfaceControl on Android 10+); Automatic adds it only when the display's frame callbacks die or the picture judders, and keeps it if it helps — from [Artemide](https://github.com/derflacco/moonlight-android), refined after [Nightjar](https://github.com/RamazanKara/nightjar) ([how to use](adds-doc.md#tv-display-keepalive))
- Judder hint: the "Video frame rate" setting shows the display's refresh rate in its title, like "Video frame rate (display is 90Hz)", when the frame rate doesn't fit any refresh rate the display can switch to for the stream — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android)

**Controllers**
- Initialize 8BitDo Xbox-compatible USB receivers and forward their four-step battery reports ([pabragin](https://github.com/pabragin/moonlight-tcl/commit/6d254ff09969b05bf536b365a499211efa9cd15a)).
- The inner analog stick deadzone can be set to 0% (Moonlight X) ([how to use](adds-doc.md#stick-outer-dead-zone-and-trigger-dead-zone)).
- Unbuffered joystick and pointer dispatch now starts once the stream views attach, including after a reattachment (Delos).
- Steam Controller BLE cleans up notifications on disconnect. The rumble hold limit distinguishes game rumble from native Steam haptics (jlobue10) ([how to use](adds-doc.md#steam-controller-2026)).
- Steam Controller touch updates precede button changes in the same sample. Losing focus releases controls and silences feedback until the stream regains focus (jlobue10).
- On Android 17, physical keyboard trackpads use Android’s tap, secondary click and scroll gestures ([V+](https://github.com/qiin2333/moonlight-android/commit/10efaffcc479cbdc0ac2d120f06effcee6bc61a1)). Android shares one capture mode across the window, so connecting a controller with a touchpad gives raw controller contacts priority over trackpad gestures.
- Gamepad touchpads register on first touch and release on focus loss. Mouse capture retries briefly after startup or focus changes (Axixi2233).
- Steam Controller (2026) over USB and Bluetooth (Bluetooth off by default) — from [jlobue10/moonlight-android](https://github.com/jlobue10/moonlight-android) ([how to use](adds-doc.md#steam-controller-2026))
- Steam Controller (2026) over Bluetooth: optional trackpad pacing so a pad used as a mouse is not accelerated by the slow Bluetooth cadence (setting "Even out Bluetooth trackpad motion", off by default) — from [jlobue10/moonlight-android](https://github.com/jlobue10/moonlight-android) ([how to use](adds-doc.md#steam-controller-2026))
- DualSense haptics on the voice coils (USB, off by default) — ported from [Delos](https://github.com/DELOS-STREAM/DELOS-android) ([how to use](adds-doc.md#dualsense-haptics-over-usb))
- Rumble sent only when its strength changes (fixes system restarts on some Android 14 devices) — from [Moonlight X](https://github.com/MoreOrLessSoftware/moonlight-android)
- Controller model sent with the controller arrival (Xbox 360 / Xbox One / Xbox Series, DualShock 4, DualSense, Switch Pro, from the controller's USB vendor/product ID), so a Sunshine host with gamepad type "auto" emulates the matching model; only to hosts that advertise it (Sunshine 2026.12+), others get the plain controller family as before (automatic; same on PC) — for [SunshineStream/Sunshine](https://github.com/SunshineStream/Sunshine)@6537135 (#6251)
- Controller rumble intensity (0–200 %) and a "Haptic" rumble feel (default: rumble exactly as the host sends it) — ported from [Delos](https://github.com/DELOS-STREAM/DELOS-android) ([how to use](adds-doc.md#rumble-feel-and-intensity))
- With the "Haptic" rumble feel, ordinary rumble on a USB DualSense's voice coils (80/160 Hz waveforms) — ported from [Delos](https://github.com/DELOS-STREAM/DELOS-android) ([how to use](adds-doc.md#rumble-feel-and-intensity))
- Stick outer dead zone (0–50 %, full deflection before the rim for worn sticks) and trigger dead zone (Automatic = the controller's own as before, or 0–30 % with the rest of the pull stretched to full); defaults unchanged, any host, same settings on our PC and iOS forks — ported from [RamazanKara/nightjar](https://github.com/RamazanKara/nightjar)@70fae2398 / @1e6fb4d27 ([how to use](adds-doc.md#stick-outer-dead-zone-and-trigger-dead-zone))
- Both hands rumble when a left and a right Joy-Con play as one controller (two halves sharing a controller number, or Switchroot joycond's merged pair): each half gets the stronger of the host's two motors — from [Delos](https://github.com/DELOS-STREAM/DELOS-android)
- DualSense buttons, sticks and triggers mapped correctly on Android 11 devices whose kernel drives it with hid-generic while the hid-playstation key layout is installed (automatic) — from [MatteoGisondi/moonlight-android](https://github.com/MatteoGisondi/moonlight-android) (also kept as an upstream fix)
- No more system-wide input stalls from controller battery polling: a controller's battery level is read from Android once when it connects (it used to be polled every 2 minutes, which stalls input on some devices); SHIELD controllers keep live updates through NVIDIA's own API — idea from [Moonlight V+](https://github.com/qiin2333/moonlight-vplus) (also kept ready for upstream)

**Mouse**
- Middle click works on mice that report the middle button only as a button-press action (never in the button state); if such a middle button is still held when the stream loses focus or input is ungrabbed, it is released on the host — from [Axixi2233/moonlight-android](https://github.com/Axixi2233/moonlight-android) (also kept ready for upstream)

**PCs**
- **Open last PC on startup** opens the last paired library if online (Moonlight X, with initial focus from Moonlight V+) ([how to use](adds-doc.md#open-last-pc-on-startup)).
- Other Wake Addresses (PC menu): MAC addresses of the PC's other network adapters, sent a Wake-on-LAN packet along with the address the host reports, also from home-screen shortcuts (client-only, any host; nothing changes until you add one; shown in View Details) — from [RamazanKara/nightjar](https://github.com/RamazanKara/nightjar)@fbb2e8c3c; same on our Qt and iOS clients ([how to use](adds-doc.md#other-wake-addresses))

**Links**
- `moonlight://stream?host=<name|uuid|address>&app=<app>` links start a stream on an already paired host (by name — spaces and non-ASCII allowed — UUID or address) after a Yes/No confirmation; pair/quit links are rejected, unknown hosts never contacted — same rules and wording as our Qt/iOS clients (from [MrOz59/Hestia](https://github.com/MrOz59/Hestia)) ([how to use](adds-doc.md#moonlight-links))
- **Export Games for Frontends** (PC menu): one `.art` file per game for ES-DE, Daijisho or Pegasus, so handheld frontends list the host's games and start the stream (wakes the PC if needed); can also register a Moonlight system with covers in ES-DE. Artemis-style `.art` files from other tools open too. Any paired host; nothing changes unless you use it — from [RamazanKara/nightjar](https://github.com/RamazanKara/nightjar) ([how to use](adds-doc.md#export-games-for-frontends))

**Diagnostics**
- Settings > Debug logging (off by default, same setting as our Qt client): private debug log file and **Export logs (ZIP)** through the share sheet — system info, the newest debug logs and this run's logcat, with host IP addresses, pairing data, session keys, the client unique id and tokens removed (Qt's redaction rules). Secrets are also kept out of the normal log; typed keys are never logged. While it is on, a frame-flow heartbeat (frames received/decoded/rendered every 5 s, with a status) is logged during a stream, as in Qt ([how to use](adds-doc.md#debug-logging-and-log-export))

## Builds, branches, provenance

- **Builds:** each `v<upstream>-vibe.<n>` tag (e.g. `v12.2-vibe.1`) is published automatically as a [GitHub Release](https://github.com/alantian/moonlight-android/releases) with the CI-built binaries. CI mirrors upstream's AppVeyor checks (`gradlew build connectedCheck`, lint).
- **Branches:** `vibe` = this fork (default). `master` = exact mirror of upstream (only fast-forwarded,
  e.g. via GitHub's "Sync fork"). Upstream is merged into `vibe` (never rebased), so history stays intact.
- **Provenance:** features from other repos are cherry-picked with `-x` keeping their original authors
  (Moonlight X, Artemis, jlobue10, Delos, V+, …); our adaptations are separate `Adapt(...)` commits.
- **Protocol library:** uses [alantian/moonlight-common-c](https://github.com/alantian/moonlight-common-c/tree/vibe) (`vibe`).
- **PyroWave stack:** codec and framing come from [alantian/moonlight-pyrowave](https://github.com/alantian/moonlight-pyrowave/tree/vibe) (`vibe`), shared with the Qt and iOS forks.
- **Workspace:** this fork is maintained together with its sibling forks (Qt, Android, iOS, common-c) from
  [alantian/moonlight-workspace](https://github.com/alantian/moonlight-workspace) — the public, agent-driven control
  plane: repo manifest, sync / port / build / release tools, backlog and fork surveys. Use it to build these clients
  yourself, or to run the same workflow on your own forks.

Please report issues with this fork here, not upstream. Everything below is the original upstream README.

---

# Moonlight Android

[![CI](https://github.com/moonlight-stream/moonlight-android/actions/workflows/ci.yml/badge.svg)](https://github.com/moonlight-stream/moonlight-android/actions/workflows/ci.yml)
[![Translation Status](https://hosted.weblate.org/widgets/moonlight/-/moonlight-android/svg-badge.svg)](https://hosted.weblate.org/projects/moonlight/moonlight-android/)

[Moonlight for Android](https://moonlight-stream.org) is an open source client for NVIDIA GameStream and [Sunshine](https://github.com/LizardByte/Sunshine).

Moonlight for Android will allow you to stream your full collection of games from your Windows PC to your Android device,
whether in your own home or over the internet.

Moonlight also has a [PC client](https://github.com/moonlight-stream/moonlight-qt) and [iOS/tvOS client](https://github.com/moonlight-stream/moonlight-ios).

You can follow development on our [Discord server](https://moonlight-stream.org/discord) and help translate Moonlight into your language on [Weblate](https://hosted.weblate.org/projects/moonlight/moonlight-android/).

## Downloads
* [Google Play Store](https://play.google.com/store/apps/details?id=com.limelight)
* [Amazon App Store](https://www.amazon.com/gp/product/B00JK4MFN2)
* [F-Droid](https://f-droid.org/packages/com.limelight)
* [APK](https://github.com/moonlight-stream/moonlight-android/releases)

## Building
* Install Android Studio and the Android NDK
* Run ‘git submodule update --init --recursive’ from within moonlight-android/
* In moonlight-android/, create a file called ‘local.properties’. Add an ‘ndk.dir=’ property to the local.properties file and set it equal to your NDK directory.
* Build the APK using Android Studio or gradle (prebuilt native dependencies are downloaded automatically by Gradle during the build)

## Authors

* [Cameron Gutman](https://github.com/cgutman)  
* [Diego Waxemberg](https://github.com/dwaxemberg)  
* [Aaron Neyer](https://github.com/Aaronneyer)  
* [Andrew Hennessy](https://github.com/yetanothername)

Moonlight is the work of students at [Case Western](http://case.edu) and was
started as a project at [MHacks](http://mhacks.org).
