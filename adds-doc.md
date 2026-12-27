# How to use what this fork adds

This page explains the features of this fork that you have to turn on, choose or trigger yourself.
Features that work on their own (fixes, automatic fallbacks, warnings) are listed in the
[README](README.md#what-this-fork-adds-over-upstream) only.

**Settings** means the settings screen opened with the gear icon on the PC list. It is one long list
split into categories (Basic Settings, Audio Settings, Gamepad Settings, Input Settings, On-screen
Controls Settings, Host Settings, UI Settings, Advanced Settings, Debug logging). Each entry below
names the category and the exact label.

**PC menu** means the menu you get by long-pressing a PC on the PC list. **App menu** means the menu
you get by long-pressing an app in a PC's app list.

"Vibeshine host" means a PC running [Vibeshine](https://github.com/Nonary/vibeshine). Everything here
is detected per host: on stock Sunshine or GeForce Experience the Vibeshine-only items are simply
not shown or not sent, and streaming works as in upstream Moonlight.

Contents:

- Host features: [virtual display and host display scale](#virtual-display-and-host-display-scale) ·
  [request VRR from host](#request-vrr-from-host) · [client name](#client-name) ·
  [Sleep Host](#sleep-host) · [stream menu](#stream-menu-and-runtime-bitrate) ·
  [auto-reconnect](#auto-reconnect) · [wait through network dropouts](#wait-through-network-dropouts) ·
  [performance overlay](#performance-overlay-host-metrics-and-latency) ·
  [Remote Monitor and Remote Input](#remote-monitor-and-remote-input-tiles)
- PyroWave: [codec](#pyrowave-codec) · [link calibration](#pyrowave-link-calibration) ·
  [late frames](#pyrowave-late-frames) · [Hold Last Good PyroWave Frame](#hold-last-good-pyrowave-frame) ·
  [YUV 4:4:4](#yuv-444-pyrowave) · [GPU boost](#pyrowave-gpu-boost)
- Audio: [Surround sound Auto](#surround-sound-auto) · [Dolby passthrough](#dolby-audio-passthrough) · [High-quality Dolby audio](#high-quality-dolby-audio) · [AAudio output](#aaudio-low-latency-audio-output) ·
  [Adaptive audio buffer](#adaptive-audio-buffer)
- Video: [Video bitrate range](#video-bitrate-range) · [Metered network bitrate](#metered-network-bitrate) · [Ultra Low Latency](#ultra-low-latency-decoder-options) ·
  [Vulkan renderer, host frame timing and dithering](#vulkan-renderer-host-frame-timing-and-dithering) ·
  [Fractional V-Sync](#fractional-v-sync) · [TV display keepalive](#tv-display-keepalive)
- Controllers: [Steam Controller (2026)](#steam-controller-2026) ·
  [DualSense haptics over USB](#dualsense-haptics-over-usb) ·
  [rumble feel and intensity](#rumble-feel-and-intensity) ·
  [stick outer dead zone and trigger dead zone](#stick-outer-dead-zone-and-trigger-dead-zone)
- [Other Wake Addresses](#other-wake-addresses)
- [moonlight:// links](#moonlight-links)
- [Export Games for Frontends](#export-games-for-frontends)
- [Debug logging and log export](#debug-logging-and-log-export)

---

## Virtual display and host display scale

*Needs a host with virtual display support (Vibeshine or Apollo). Other hosts ignore both settings.*

A virtual display is a display the host creates just for your stream, at your stream's resolution
and frame rate, instead of capturing its real monitor.

**Setting.** Settings > Host Settings > **Use a virtual display on the host**. Choose one of:

- **Automatic (host decides)** (the default): Moonlight sends nothing and the host decides which
  display to use.
- **Always**: Moonlight always asks the host for a virtual display.
- **Never**: Moonlight always asks the host to use its existing display.

**For one launch only.** Open the app menu:

- With nothing running on the host and the setting on **Automatic (host decides)** or **Never**,
  the menu has **Start in Virtual Display**.
- With nothing running on the host and the setting on **Always**, the menu has **Start in Primary
  Display**.
- If another app is already running on the host, the entries are **Quit Current Game and Start in
  Virtual Display** or **Quit Current Game and Start in Primary Display**.

**Host display scale.** Settings > Host Settings > **Host display scale**: 50% to 300% in steps of
25%, default "100% (Default)". The host multiplies the size of its virtual display by this factor;
the stream resolution stays the same. For example, 125% turns a 2000x1000 display into 2500x1250,
which can make some games look sharper.

If you set these in an earlier version, your choices are carried over: a checked virtual display
box becomes **Always**, an unchecked one **Automatic (host decides)**, and the scale is rounded to
the nearest step (values below 50% become 50%).

**What to expect.** If you ask for a virtual display on a host that does not report support, or
whose virtual display driver is not ready, Moonlight shows a message with **Proceed** and
**Cancel**. Proceed starts the stream on the host's default display.

## Request VRR from host

*Vibeshine hosts only. Other hosts ignore it.*

Settings > Host Settings > **Request VRR from host** (off by default).

When on, Moonlight asks the host to capture its virtual display with variable-refresh timing, which
can lower latency. It works best when your device's display supports adaptive refresh.

## Client name

*Shown by Vibeshine and Apollo hosts.*

Settings > Host Settings > **Client name**. Type the name this device should report to the host.
The host shows it for sessions and virtual displays. Leave it empty to use the device's own name.

## Sleep Host

*Vibeshine hosts only, and only if the host allows this device to do it.*

1. On the host, allow sleeping for this device in the host's paired device settings.
2. In Moonlight, open the PC menu of an online, paired PC and choose **Sleep Host**.
3. Confirm the question "Put this PC to sleep?".

If an app is still running on the host (for example the game you just streamed, kept open for Resume),
the entry is called **Quit App and Sleep Host** instead. It quits that app first (unsaved progress in it
is lost) and asks the host to sleep only if quitting worked; otherwise Moonlight shows "Quitting the
running app failed, so the host was not put to sleep" with the reason.

The entry is missing from the PC menu when the host does not offer sleeping to this device.

**What to expect.** Moonlight shows "The host accepted the sleep request". The host refuses while an
app or stream session is still running on it; Moonlight then shows "The host is busy". End the
session and try again.

## Stream menu and runtime bitrate

*Vibeshine hosts only (hosts that support runtime bitrate changes). On other hosts the Back button
disconnects as usual and the shortcut keys are passed to the host.*

**Opening the menu.** While streaming, press the system **Back** button. A menu titled
"Stream menu (bitrate: N Mbps)" opens instead of disconnecting. Its entries are:

| Entry | What it does |
|---|---|
| **Increase Bitrate** / **Decrease Bitrate** | Changes the video bitrate by about 10% (at least 1 Mbps). |
| **Set Bitrate…** | Lets you pick a bitrate from a list (5 to 500 Mbps; 800 to 2000 Mbps appear once the host has accepted more than 500 Mbps: use **Increase Bitrate** at 500 Mbps to try). |
| **Resolution…** / **Frame Rate…** | See [below](#changing-resolution-or-frame-rate-during-a-stream). |
| **Toggle keyboard** | Shows or hides the on-screen keyboard. |
| **Disconnect** | Ends the stream (what Back does on other hosts). |
| **Cancel** | Closes the menu. |

**Keyboard shortcut.** With a physical keyboard, press **Ctrl+Alt+Shift+Up** to raise the bitrate
and **Ctrl+Alt+Shift+Down** to lower it, by the same step as the menu entries. The change happens
when you release the keys.

**What to expect.** A short message shows the new bitrate, for example "Bitrate: 55.0 Mbps". If the
host limited your request, it says "(host limit)". Bitrates above 500 Mbps are offered only on hosts
that accept them. The change applies to the running stream only; your **Video bitrate** setting is
not changed.

**Turning the menu off.** Settings > Input Settings > **Back opens the stream menu** (on by
default). When off, Back disconnects on every host. The keyboard shortcut keeps working.

### Changing resolution or frame rate during a stream

In the stream menu, choose **Resolution…** or **Frame Rate…** and pick a value.

- Resolution offers 1280x720, 1920x1080, 2560x1440, 3840x2160 and your display's native size.
- Frame Rate offers 30, 60, 90 and 120 FPS, up to your display's highest refresh rate (60 FPS is
  always offered).

The stream reconnects with the new values ("Applying new stream settings. Reconnecting (attempt 1 of 5)…") and the
game keeps running on the host. The change is for this stream only: your **Video resolution** and
**Video frame rate** settings are not changed. These two entries are not shown in streams started
from the host's remote-session tiles (Join *app*, Resume session, Join as extra monitor, Join as
input only). They work even when [auto-reconnect](#auto-reconnect) is turned off.

## Auto-reconnect

*Any host.*

Settings > Host Settings > **Reconnect automatically if the connection drops** (on by default).

If the network connection to the host is lost in the middle of a stream, Moonlight tries to resume
the running game instead of ending the stream. You do not have to do anything.

**What to expect.** A "Reconnecting" message shows "Connection lost. Reconnecting (attempt 1 of
5)…" and, between attempts, "Connection lost. Retrying in N s (attempt 2 of 5)…". Moonlight makes up
to 5 attempts within about a minute, then gives up and ends the stream as before. Press **Back** or
controller **B** to cancel.

It only reconnects after a network failure on a stream that was already showing video. It never
reconnects when you quit the stream or when the host ends it. Turn the setting off to have a lost
connection end the stream immediately, as in upstream Moonlight.

If the connection drops because the game exited on the host (for example you quit it from inside the game),
Moonlight asks the host whether a game is still running. If none is, the stream ends like a normal game exit,
without reconnecting and without an error message.

## Wait through network dropouts

*Any host, but it only helps when the host also waits longer (see below).*

Settings > Host Settings > **Wait through network dropouts**: Off (10 seconds), 15, 20, 30 or 60
seconds. Off by default.

Normally a stream ends (or, with [auto-reconnect](#auto-reconnect), starts reconnecting) after 10
seconds without any contact with the host. With a longer wait, Moonlight keeps the stream open
through a short network outage, for example while Wi-Fi roams between access points or a VPN moves
between Wi-Fi and mobile data. The picture freezes and input does not reach the host until the
network returns; then the stream continues where it was, without a reconnect.

**The host must wait too.** The host has its own timeouts and ends the session when they run out first; with their
defaults it drops a silent client after about 5 to 10 seconds, so without raising them this setting changes nothing.
Set them (in milliseconds) at least as long as the wait you choose here:

- **Vibeshine:** **Ping Timeout** (`ping_timeout`, 10000 by default) *and* **Control Peer Timeout**
  (`control_peer_timeout`, 0 by default) in the Web UI under **Configuration > Network**, or e.g.
  `ping_timeout = 30000` and `control_peer_timeout = 30000` in its config file. With Control Peer Timeout left at 0
  the host's control connection gives up after about 5 seconds of silence.
- **Sunshine v2026.1214 or newer:** **Ping Timeout** (`ping_timeout`, Configuration > Network) is enough.
  Older Sunshine releases drop a silent client after about 5 seconds whatever Ping Timeout says.

Otherwise Moonlight waits for nothing (with auto-reconnect on, a longer wait then only delays the reconnect).

If the wait runs out, the error says "The connection stayed silent for longer than the N-second
wait set in "Wait through network dropouts", or the host ended the session". With [debug
logging](#debug-logging-and-log-export) on, the log shows `Wait through network dropouts: N s` at
the start of each connection.

## Performance overlay: host metrics and latency

Settings > Advanced Settings > **Show performance stats while streaming** (off by default). Turn it
on before starting the stream.

Besides the usual statistics, the overlay then shows these extra lines when the host provides the
data:

| Line | Shown when |
|---|---|
| **Host CPU usage** and **Host GPU** (load, encoder load, temperature, video memory) | Vibeshine hosts that report hardware metrics. |
| **Host frame limiter** | Hosts that report their frame-limiter setting. The same information is in the PC menu > **View Details** as "Host Frame Limiter". |
| **Glass to Glass Latency (estimate): median / 95th percentile / ± bound** in milliseconds, "(to display submit)" | Hosts that send capture timestamps (Vibeshine). It estimates the time from capture on the host to the frame being handed to your display. It shows "N/A" until enough frames have been measured. |
| **Frame pacing** | Streams using the [Vulkan renderer](#vulkan-renderer-host-frame-timing-and-dithering). |
| **Bitrate: N Mbps** | Always (any host). The video data actually received, which is usually below your **Video bitrate** setting. |
| **PyroWave frames with missing packets: n/m** | [PyroWave](#pyrowave-codec) streams. Of the last m frames received, n arrived with packets missing and were shown with less detail. |

Apart from **Bitrate**, these lines are simply absent on other hosts.

## Remote Monitor and Remote Input tiles

*Vibeshine hosts only.*

When a Vibeshine host offers remote-session controls, they appear as extra tiles after the regular
apps in the PC's app list. Tap a tile to use it:

| Tile | What it does |
|---|---|
| **Join *app name*** | Joins the app that is already running on the host. |
| **Resume session** | Resumes your session. |
| **Join as extra monitor** | Streams an extra monitor next to the running session. |
| **Join as input only** | Sends your keyboard, mouse and controllers to the host. No video is streamed. |
| **Disconnect monitor** / **Disconnect input** | Asks the host to disconnect that remote client. |
| **Terminate stream** | Closes the active stream and its app on the host, after a Yes/No confirmation. Remote Monitor and Remote Input clients stay connected. |

Join tiles never ask to quit the running game. The last three tiles do not start a stream; the host
answers with a short message.

## PyroWave codec

*Vibeshine hosts only. Needs a wired LAN and a 64-bit device with Android 10 or later and Vulkan 1.1.*

PyroWave is a very low latency video codec that trades bandwidth for speed: it needs hundreds of
megabits per second, so it is meant for a wired (Ethernet) connection between host and device. The
[PyroWave user guide](https://github.com/alantian/moonlight-pyrowave/blob/vibe/docs/USER-GUIDE.md)
covers it in depth for all clients; this section lists the Android settings.

1. Settings > Advanced Settings > **Change codec settings** > **PyroWave (wired LAN, experimental)**.
2. Settings > Basic Settings > **Video bitrate**. There is one bitrate setting for every codec.
   While PyroWave is the chosen codec the slider goes from 5 to 3000 Mbps, in steps that grow with
   the bitrate (one step per D-pad or key press: see [Video bitrate range](#video-bitrate-range)).
   For PyroWave the bitrate is the **total network bandwidth** of the stream: the picture plus error
   correction, packet headers, audio and control. Choosing PyroWave raises the bitrate to at least the
   PyroWave default for your resolution, frame rate, **YUV 4:4:4 (PyroWave)** and HDR settings (the
   PyroWave author's picture-quality recommendation plus that overhead, for example 285 Mbps for 1080p
   at 60 FPS, 360 Mbps for 1440p60, 365 Mbps for 4K60) and never below 200 Mbps; a higher bitrate is
   kept. Changing the resolution or frame rate later doesn't change a PyroWave bitrate.
   Choosing another codec again sets it back to the default for your resolution and frame rate.
3. Run [Calibrate PyroWave Link](#pyrowave-link-calibration) once for the host.
4. Start a stream.

You do not have to change **Video renderer**: PyroWave streams use the Vulkan renderer on their own.

PyroWave needs at least 200 Mbps. With a lower **Video bitrate**, the setting shows "PyroWave needs
at least 200 Mbps; below that the picture loses detail." and each PyroWave stream starts with the
message "PyroWave is set to N Mbps. It needs at least 200 Mbps; below that the picture loses
detail."

If you used PyroWave in an earlier version, its separate **PyroWave bitrate** setting is gone: your
value was moved into **Video bitrate** (the old 150 Mbps default became 200 Mbps, or your
Video bitrate if that was already higher).

**What to expect.**

- On a host without PyroWave, Moonlight shows "Your host PC doesn't support PyroWave (it needs
  Vibeshine). The stream will use another codec."
- On a device that cannot decode PyroWave, Moonlight shows "This device can't decode PyroWave…" and
  streams with another codec.
- With **Enable HDR (Experimental)** on, on a device whose GPU cannot decode 10-bit PyroWave,
  Moonlight shows "This device can't decode 10-bit PyroWave, so PyroWave streams will be SDR." and
  streams 8-bit PyroWave.
- Whenever a stream uses another codec while PyroWave is chosen, it runs at the default bitrate for
  its resolution and frame rate, not at the (much higher) **Video bitrate** you set for PyroWave.
- To check that PyroWave is in use, turn on **Show performance stats while streaming**: the
  "Decoder" line then reads "PyroWave".
- If many packets are lost, a warning ending in "Reduce bitrate to prevent shimmering" appears.
  Lower **Video bitrate**, or run the calibration again.
- If the device cannot allocate the GPU images it decodes into (usually because it is out of GPU
  memory, most likely with [YUV 4:4:4](#yuv-444-pyrowave) at a high resolution), the stream stops
  with "This device couldn't allocate the GPU images it decodes PyroWave video into (usually because
  it's out of GPU memory), so the picture stopped updating." Lower **Video resolution**, turn off
  **YUV 4:4:4 (PyroWave)**, or close other apps, and start it again.

### PyroWave link calibration

*Only on Vibeshine hosts that advertise PyroWave. The entry is absent on other hosts.*

The calibration measures how much data the network between the host and this device can carry
without losing packets, and how fast the host should send each frame. The result is remembered
for that host and used by every later PyroWave stream to it.

1. Choose PyroWave as the codec and set **Video frame rate** and **Video bitrate** to the values you
   want to stream with. The test uses both. If PyroWave is not the chosen codec, the test runs at
   200 Mbps instead; the explanation in the dialog says which bitrate is used.
2. End any stream on the host.
3. Open the PC menu and choose **Calibrate PyroWave Link**.
4. Read the explanation and press **Start**. The test takes about a minute and briefly uses the
   full link. **Stop** cancels it.

**What to expect.** A dialog titled "PyroWave Link Calibrated" reports the confirmed speed and the
frame pacing that was saved. If your **Video bitrate** is above what the link can carry, the
result tells you which value to lower it to. If no speed met all loss limits, the result is saved as
"best available" with a warning that visible damage may remain.

The calibration needs to know the wired link speed. If the host does not report it and this device
is not on Ethernet, the test stops with a message saying so.

To see or remove a saved result, choose **Calibrate PyroWave Link** again: the saved result is shown
under the explanation, and **Forget Calibration** removes it.

If the host is too old for the test, the dialog asks you to update the host. If the host is
streaming, it says "The host is busy. Finish the active stream before calibrating."

### PyroWave late frames

Settings > Advanced Settings > **PyroWave late frames**. It is used only with PyroWave and with
**Video frame pacing** set to **Sync to host frame timing**
(see [below](#vulkan-renderer-host-frame-timing-and-dithering)).

A frame that is still arriving when it should be shown is cut short and displayed with what has
arrived, a little blurred, instead of being shown one refresh late.

| Choice | Effect |
|---|---|
| **Off (show late frames late)** | Never cuts frames. |
| **Sharper (cut fewer frames)** | Less blur, more stutter on a busy network. |
| **Balanced (Recommended)** | The default. |
| **Smoother (cut more frames, more blur)** | Fewest stutters, most blur. |

### Hold Last Good PyroWave Frame

Settings > Advanced Settings > **Hold Last Good PyroWave Frame** (off by default).

When packets are missing, Moonlight briefly keeps showing the most recent complete frame instead of
a damaged one. If the loss continues, it goes back to showing partial frames after about 100 ms.
Frames cut short by **PyroWave late frames** are not held.

### YUV 4:4:4 (PyroWave)

*Only with PyroWave, on Vibeshine hosts that offer PyroWave 4:4:4.*

Settings > Advanced Settings > **YUV 4:4:4 (PyroWave)** (off by default).

It streams color at full resolution instead of 4:2:0, which makes small text and colored edges
sharper. 4:4:4 needs more data for the same quality: raise **Video bitrate** if the picture gets
softer.
The setting does nothing with H.264, HEVC or AV1.

**What to expect.**

- To check that it is in use, turn on **Show performance stats while streaming**: the "Decoder" line
  then reads "PyroWave 4:4:4". If it reads "PyroWave", the stream is 4:2:0.
- On a host without PyroWave 4:4:4, Moonlight shows "Your host PC doesn't support YUV 4:4:4
  streaming." and streams 4:2:0.
- On a device that cannot decode it, Moonlight shows "This device can't decode PyroWave 4:4:4. The
  stream will use 4:2:0."
- With HDR on, a host that has 10-bit PyroWave but not 10-bit 4:4:4 streams 10-bit 4:2:0, without a
  message.

### PyroWave GPU boost

Settings > Advanced Settings > **PyroWave GPU boost** (off by default).

Some phones slow their GPU down between frames, which makes PyroWave decoding slower and uneven.
This option gives the GPU a little work between frames so it stays fast. It uses more power, runs
warmer and drains the battery faster. Try it if the decoding time in the performance overlay is
high or jumpy with PyroWave.

## Surround sound Auto

*Any host. Uses the standard 5.1 / 7.1 audio every host already supports; nothing changes unless you
choose Auto.*

Settings > Audio Settings > **Surround sound configuration**: choose **Auto** (Stereo stays the
default).

At each stream start Auto asks the host for:

| Your audio output right now | Auto asks for |
|---|---|
| An output with 8 or more channels (HDMI to a TV or receiver, a USB audio interface) | 7.1 |
| Android 13+ spatial audio is on and can render 7.1 (supported headphones or built-in speakers) | 7.1, spatialized by Android |
| An output with 6 channels, or spatial audio that only renders 5.1 | 5.1 |
| Anything else (phone speaker, normal headphones, Bluetooth without spatial audio) | Stereo |

While the settings screen is open, the Auto choice shows what it would give now, for example
**Auto (7.1 · spatial audio)**, **Auto (5.1)** or **Auto (stereo)**, and the summary line under the
setting says **Now: …** while Auto is selected. It updates when you plug in or remove an output or
turn spatial audio on or off. On Android 12 and older there is no spatial audio and no per-app
routing query, so Auto looks only at whether an HDMI, USB or digital output is connected.

Notes:

- With [Dolby audio passthrough](#dolby-audio-passthrough) on, Auto asks for 5.1 instead of 7.1
  when your output accepts Dolby at 5.1, so passthrough can still be used (hosts only encode Dolby
  for stereo and 5.1).
- Spatial audio is applied by Android to the default **AudioTrack** output. With
  [AAudio](#aaudio-low-latency-audio-output) the system may play the surround stream downmixed to
  stereo instead of spatialized.
- The choice is made once per stream; plugging in another output during a stream does not change
  it. The chosen layout is logged ("Auto surround: …") in the [debug log](#debug-logging-and-log-export).

## Dolby audio passthrough

*Vibeshine hosts only. Needs Android 10 or later and an audio output that accepts Dolby bitstreams,
such as an AV receiver or soundbar connected over HDMI.*

1. Settings > Audio Settings > **Surround sound configuration**: choose **Stereo**,
   **5.1 Surround Sound** or **Auto** ([Auto](#surround-sound-auto) then asks for 5.1 rather than
   7.1 when the output takes Dolby). Passthrough is not used with 7.1.
2. Settings > Audio Settings > **Dolby audio passthrough (AC-3/E-AC-3)** (off by default): turn it on.
3. Make sure the receiver is the current audio output of your device, then start a stream.

**What to expect.** When the host offers AC-3 or E-AC-3 and your audio output accepts it, the audio
is sent to the receiver undecoded and the receiver shows a Dolby Digital or Dolby Digital Plus
indicator. In every other case (other host, other output, 7.1) the stream uses normal Opus audio as
before; nothing breaks. On Android 9 and older the option is greyed out with "Requires Android 10
or later".

## High-quality Dolby audio

*Vibeshine hosts only, together with [Dolby audio passthrough](#dolby-audio-passthrough).*

Newer Vibeshine versions no longer have a host-side "high quality audio" setting; the client picks
the Dolby bitrate for each stream instead.

Settings > Audio Settings > **High-quality Dolby audio** (off by default, directly below **Dolby
audio passthrough (AC-3/E-AC-3)** and greyed out until that is on): turn it on.

| Stream | Off (standard) | On (high) |
|---|---:|---:|
| AC-3 or E-AC-3 stereo | 128 kbit/s | 192 kbit/s |
| AC-3 5.1 | 384 kbit/s | 640 kbit/s |
| E-AC-3 5.1 | 192 kbit/s | 384 kbit/s |

With 5.1 audio and a video bitrate of 15 Mbps or more the client already asks for high-quality
surround audio, so a 5.1 Dolby stream gets the high bitrate then even with this option off.

**What to expect.** Nothing changes audibly on most receivers except slightly better detail; the
stream uses a little more network bandwidth. It only applies while Dolby passthrough is actually in
use; Opus audio (other hosts, other outputs, 7.1) is not affected. If you used
`high_quality_audio = enabled` on the host before, turn this option on to keep that quality.

## AAudio low-latency audio output

*Any host. Needs Android 8.0 or later (the option is greyed out on older versions).*

Settings > Audio Settings > **Audio output**:

| Choice | Effect |
|---|---|
| **AudioTrack (default)** | The standard audio output, as in upstream Moonlight. |
| **AAudio (low latency)** | Uses Android's AAudio output, which can lower audio latency but is less tested. |
| **Auto (AAudio unless system equalizer is enabled)** | Uses AAudio, except when **Enable system equalizer support** is on. |

If AAudio cannot be opened, Moonlight falls back to AudioTrack without any message.
[Dolby passthrough](#dolby-audio-passthrough) always uses AudioTrack. With **AAudio (low latency)**
selected, the system equalizer does not affect the stream.

## Adaptive audio buffer

*Any host. For audio that crackles or drops out on Wi-Fi.*

Settings > Audio Settings > **Adaptive audio buffer** (off by default): turn it on, then start a
stream. It works with both **Audio output** choices (AudioTrack and AAudio).

Some Wi-Fi links stall for about a tenth of a second and then deliver the missed audio all at
once. Without this option the audio runs dry during the stall (a crackle or short dropout) and
most of the late audio is thrown away. With it on:

- Audio starts about 20 ms after the stream instead of immediately.
- After a stall, audio pauses briefly and refills a larger buffer sized to the stall (up to
  180 ms), so the next stall of that size is ridden out without a crackle.
- The cost is audio latency: after a stall, sound can lag the picture by up to about 0.2 s.
  The refill target stays in place for this stream. If extra audio stays queued at least
  10 ms above that target for two seconds, playback blends out 2–5 ms at a time to catch up.
  Repeated stalls slow and eventually disable catch-up. Dolby passthrough is unchanged.
- Leaving the stream (Home, switching apps) ends it as before, or keeps audio playing in
  Picture-in-Picture, so coming back never counts as a stall.

On a good wired or stable Wi-Fi link nothing changes except the 20 ms start. If lip sync matters
more to you than the occasional crackle, leave it off. With Settings > Debug logging > **Enable debug
logging** on, each refill is logged ("Adaptive audio buffer (AudioTrack|AAudio): refill after a N ms gap, target
M ms"). Dolby passthrough audio is not affected.

## Video bitrate range

*Any host. The host may apply less than you choose.*

Settings > Basic Settings > **Video bitrate** goes from 0.5 to 2000 Mbps for H.264, HEVC and AV1,
and from 5 to 3000 Mbps with PyroWave. The default for your resolution and frame rate is unchanged.

The slider moves in steps that grow with the bitrate, so it stays precise where most streams are:
0.5 Mbps up to 3 Mbps, 1 Mbps up to 10 Mbps, then 12, 15, 18, 20, 25, 30 Mbps, 10 Mbps up to 80 Mbps,
then 100, 120, 150 Mbps, 50 Mbps up to 500 Mbps, 100 Mbps up to 1000 Mbps and 250 Mbps up to
2000 Mbps (2500 and 3000 Mbps with PyroWave). Moonlight Qt and iOS use the same steps. With a D-pad,
keyboard (arrows, + and -) or TalkBack each press or swipe moves one step. A bitrate between two
steps (for example the default) is shown and kept exactly unless you move the slider before OK.

Why 2000 Mbps: above about 2100 Mbps, Sunshine and Vibeshine hosts can't set up an H.264, HEVC or
AV1 encoder, so the stream may fail to start. PyroWave has no such limit on the host.

Only choose a high bitrate on a wired network that can carry it. GeForce Experience hosts never
stream above 100 Mbps. A Sunshine or Vibeshine host can apply a lower limit that is set on the host.

## Metered network bitrate

*Any host. Off by default.*

To stream at a lower bitrate on mobile data without changing your normal Video bitrate:

1. Settings > Basic Settings: turn on **Separate bitrate on metered networks** (just below
   **Video bitrate**).
2. Set **Metered network bitrate** (0.5 to 2000 Mbps, same steps as Video bitrate; 5 Mbps until
   you change it).

When a stream starts while Android reports the active network as metered (mobile data, or a
Wi-Fi network marked as metered in Android's Wi-Fi settings), it asks the host for the Metered
network bitrate instead of the Video bitrate. A message "Your active network connection is metered:
streaming at the Metered network bitrate (N Mbps)." confirms it (unless **Disable warning messages** is on). The choice is made once when the
stream starts: changing networks mid-stream, or an auto-reconnect, does not switch it. On a
Vibeshine host with runtime bitrate, the [stream menu](#stream-menu-and-runtime-bitrate) starts
from this bitrate and changes it for the current stream only.

A VPN (Tailscale, WireGuard and others) counts as metered only when it runs over a metered network:
over unmetered Wi-Fi or Ethernet it gets the Video bitrate, although Android 10 and newer report
most VPNs as metered. When Moonlight can't tell which network the VPN uses (mobile data, several
networks at once), it treats it as metered.

PyroWave streams keep the Video bitrate (PyroWave needs a wired LAN anyway); if a stream with
PyroWave chosen ends up on H.264, HEVC or AV1 on a metered network, it uses the Metered network
bitrate.

## Ultra Low Latency decoder options

*Any host. Mainly for Qualcomm Snapdragon 8 Gen 2 and newer, MediaTek devices and Xiaomi XRing decoders on Android 11 or later.*

Settings > Basic Settings > **Ultra Low Latency (experimental)** (off by default).

It turns on extra low-latency options of the device's video decoder, and applies the vendor options
even on decoders that already report standard low-latency support. To judge the effect, compare
"Average decoding time" in the performance overlay with the option on and off.

On XRing decoders Moonlight first tries Xiaomi’s boost and immediate output options with video
postprocessing disabled. If configuration fails it retries without those vendor options.

Turn it off again if the video freezes or stays black.

## Vulkan renderer, host frame timing and dithering

*Any host. The Vulkan renderer needs Android 10 or later and a device with suitable Vulkan support.*

These settings work together:

- Settings > Advanced Settings > **Video renderer**: **Automatic (Recommended)**,
  **Direct Surface (Legacy)** or **Vulkan (Experimental)**. Automatic uses the direct renderer.
  Vulkan adds dithering and its own frame pacing. If the device cannot run it, the direct renderer
  is used.
- Settings > Basic Settings > **Video frame pacing** > **Sync to host frame timing (best with the
  Vulkan renderer)**: shows frames with the timing the host produced them.
- Settings > Basic Settings > **Jitter buffer** (used with host frame timing pacing): how much delay
  to add so frames delayed by the network still arrive in time. **Low latency**, **Balanced
  (Recommended)** (default) or **Smooth (adds about 10 ms)**.
- Settings > Advanced Settings > **Spatial Dithering** (Vulkan renderer only): **Off** (default),
  **Low** or **High**. Adds fine moving noise that hides colour banding, most visible in HDR
  gradients.

**What to expect.** With **Show performance stats while streaming** on, the "Decoder" line also
describes the Vulkan renderer, and a "Frame pacing" line shows the buffer in use.

## Fractional V-Sync

*Any host. For a screen that refreshes at 2, 3 or 4 times the stream's frame rate, such as a
60 FPS stream on a 120 Hz screen.*

Settings > Basic Settings > **Fractional V-Sync** (off by default). It is used with **Video frame
pacing** set to **Prefer lowest latency** (the default) and the direct renderer.

Without it, a frame that arrives a little early can replace the previous one after a single
refresh, so frames alternate between 1 and 3 refreshes and motion judders slightly. With it, each
frame stays on screen for the same number of refreshes (two for 60 FPS on 120 Hz); frames that
arrive early wait for their turn, which adds a few milliseconds of delay. **Balanced** pacing
already shows frames this way, so the setting changes nothing there, and it does nothing when the
screen's refresh is not such a multiple (60 FPS on 90 Hz). To check it is active, turn on debug
logging (see [Debug logging and log export](#debug-logging-and-log-export)): the log contains
"Fractional V-Sync: holding each frame for 2 refreshes".

## TV display keepalive

*Any host. Mainly for Android TV devices and TV boxes.*

Settings > Advanced Settings > **TV display keepalive**: **Automatic (when the display stalls)**,
**Always** or **Off**. The default is Automatic on TVs and TV boxes and Off on phones and tablets.

Some TV firmware composites the screen differently when the video is the only thing on it. The
picture then stutters, freezes, flashes, or the TV even restarts, and it all goes away while
**Show performance stats while streaming** is on. This setting adds an invisible layer over the
video instead (Android 10+: a transparent 1x1 layer that is redrawn once a second; older Android: a
nearly transparent dot in the top-left corner), so the display keeps compositing as it does with the
overlay.

- **Automatic** watches the display's frame reports while streaming and adds the layer only when they
  stop arriving, or when the picture judders although frames come out of the decoder evenly. A short
  0.5 s burst comes first, then a few seconds of trial. If the layer helps, it stays on for the rest of
  the stream. Healthy streams never get it.
- **Always** keeps the layer on for the whole stream. Choose it if the TV misbehaves right from the
  start, or if Automatic doesn't catch it.
- **Off** behaves like upstream Moonlight.

Automatic does not watch PyroWave streams or streams in the Vulkan renderer, because the decoder
doesn't see those frames reach the screen. Use **Always** there if needed. Automatic also waits
while the performance stats are shown.

**How to tell it works.** With [debug logging](#debug-logging-and-log-export) on, the log says
"TV display keepalive: auto" or "always" at stream start, "Compositor keepalive started" each time the
layer is added, and "CompositorWatch: …" lines when Automatic acts or locks on.

## Steam Controller (2026)

*Any host. This is the 2026 Steam Controller; the 2015 model is not supported.*

Android does not see this controller as a gamepad on its own (it behaves like a keyboard and mouse).
Moonlight talks to it directly while a stream is running, turns its keyboard and mouse emulation
off, and reports it to the host with both trackpads, grips, gyro and battery. All its settings are
under Settings > Gamepad Settings.

**USB cable or wireless puck.**

1. For the puck, pair the controller to the puck with Steam on a PC first.
2. Keep Settings > Gamepad Settings > **Xbox 360/One USB gamepad driver** on (it is on by default).
3. Plug the cable or the puck into the Android device and start a stream. Allow the USB access
   prompt from Android.

**Bluetooth.**

1. Pair the controller in Android's Bluetooth settings.
2. Turn on Settings > Gamepad Settings > **Steam Controller (2026) over Bluetooth** (off by
   default) and allow the Bluetooth permission prompt.
3. Start a stream.

Do not connect the same controller by USB and Bluetooth at the same time.

**Settings for both connections** (Gamepad Settings):

| Setting | Default | Use |
|---|---|---|
| **Steam Controller gyro and accelerometer** | on | Sends motion to the host for gyro aiming. Turn off if motion misbehaves. |
| **Trackpads as DualShock touchpad halves** | on | For hosts that emulate a DualShock 4 (one touchpad): the left pad drives its left half, the right pad its right half. Turn off for hosts with Steam Controller support, which take two separate touchpads. |
| **Grip buttons (L4 L5 R4 R5)** | Paddles 1–4 (Xbox Elite style) | What the four back grips send. A DualShock host drops paddles; choose **DualShock extras: L4 Share, R4 touchpad click, L5 L3, R5 R3** there, or **Off**. |
| **Rumble hold limit** | 0.5 s | If long rumbles are cut short, choose **Until the host says stop**. Game rumble then lasts up to 60 s after the last command. Native Steam haptics stop after 0.5 s without a refresh. A shorter explicit limit applies to both. |
| **Stretch sticks to a full circle** | off | Turn on only if a stick cannot reach the edge in some direction. |

**Bluetooth-only settings** (available once **Steam Controller (2026) over Bluetooth** is on):
**Bluetooth rumble method**, **Bluetooth pad click boost**, **Bluetooth pad slide pulse length**,
**Bluetooth haptic master gain (experimental)** and **Bluetooth haptic self-test at connect**. Leave
them at their defaults unless rumble or pad clicks feel weak or missing over Bluetooth; each
setting's description in the app explains what it changes.

**Trackpad as a mouse feels accelerated over Bluetooth?** Turn on Settings > Gamepad Settings >
**Even out Bluetooth trackpad motion** (off by default; Bluetooth only). Over Bluetooth the
controller reports its pads about every 15 ms instead of every 4 ms on a cable, and Steam on the
host reads each sample as one big jump, so a pad used as a mouse runs too fast and in Steam's
trackball mode the pointer is thrown when you lift your finger. With the setting on, pad motion is
sent in even steps about 2.5 ms apart. Cost: pad motion reaches the host about one Bluetooth
interval (around 15 ms) later, and while a pad moves buttons and sticks can wait up to 3.3 ms.
To tell it works: with the right pad as a mouse and trackball mode on in Steam, flick and lift;
the pointer should coast about as far as with the controller on a cable. Turn it off again if it
makes no difference for you. USB cable and puck are unaffected.

**What to expect.** The controller shows up on the host as a gamepad as soon as the stream starts.
Sunshine-family hosts usually present it as a DualShock 4, which is why the Steam button acts as
the PS button. When the stream ends, the controller goes back to its keyboard and mouse behaviour.

**Never start a controller firmware update from Steam on the host while streaming.** The update
would target the virtual controller on the host, not the real one. Update the firmware with the
controller connected directly to a PC running Steam.

## DualSense haptics over USB

*Vibeshine hosts only. Needs a DualSense or DualSense Edge connected to the Android device with a
USB cable.*

Settings > Gamepad Settings > **Native DualSense haptics and speaker audio (Vibeshine hosts)** (off
by default). Turn it on first. It used to be on by default: updating from such a version turns it
off once, and your choice is kept from then on.

1. Connect exactly one DualSense by USB before starting the stream. With two DualSense controllers
   on USB the feature is not used.
2. Start a stream of a game that supports DualSense haptics.

**What to expect.** The game's detailed haptics play on the controller's voice-coil actuators and
its speaker audio plays on the controller. Over Bluetooth, on other hosts, or when Android does not
offer the controller's 4-channel audio output, you get normal rumble instead.

## Rumble feel and intensity

*Any host.*

- Settings > Gamepad Settings > **Rumble feel**: **Original** (default) plays rumble exactly as the
  host sends it. **Haptic** lifts quiet detail and keeps short pulses crisp, for a DualSense-like
  feel.
- With **Haptic** and a DualSense or DualSense Edge connected by USB cable, that controller plays
  ordinary game rumble on its haptic actuators instead of its motors: the strong motor as an 80 Hz
  vibration on the left, the weak motor as 160 Hz on the right, at the same strength the motors
  would have. Connect exactly one DualSense by USB; other controllers keep motor rumble. When a
  Vibeshine host sends native DualSense haptics (**Native DualSense haptics and speaker audio**
  on), those take the actuators over and rumble goes back to the motors for the rest of the stream.
  Over Bluetooth, or when Android does not offer the controller's 4-channel audio output, the
  motors rumble as usual.
- Settings > Gamepad Settings > **Controller rumble intensity**: 0% to 200% in steps of 5% (default
  100%). It scales controller and trigger rumble after **Rumble feel**. 0% turns rumble off. It does
  not change the vibration of the device itself.

## Stick outer dead zone and trigger dead zone

*Any host.* Both are in Settings > Gamepad Settings, below **Adjust analog stick deadzone**, and take
effect at the next stream. They apply to every physical controller (Android's own and the built-in USB
drivers), not to the on-screen controls.

- **Adjust analog stick deadzone** now goes down to 0% (default 7%). Choose 0% to send small movements near the center. If the stick drifts, raise it again.
- **Stick outer dead zone**: 0% to 50% (default 0%, off). A stick pushed to (100% − the setting) of
  its travel already sends full deflection, and the travel between the (inner) stick deadzone and there
  is stretched to match; the direction is kept. Raise it if a worn stick never reaches full speed or a
  full diagonal (example: at 10%, a stick that only gets to 90% still reaches full). Leave it at 0%
  otherwise: it leaves less room for fine aim near the edge.
- **Trigger dead zone**: **Automatic** (default) keeps the controller's own dead zone, as before (the
  controller's reported flat zone, or 13%; 30% on the ASUS Gamepad and ADT-1, whose triggers press by
  themselves). A percentage from 0% to 30% replaces it: presses up to it read as released and the rest
  of the pull is stretched so a full pull still sends full. The ASUS Gamepad and ADT-1 never go below
  30%. Choose a higher value if a resting trigger presses by itself, 0% to send even the lightest press.

To check it, open a gamepad tester on the host (for example the controller page in Steam's settings).

## Other Wake Addresses

*Any host; this happens only on your device.*

**Wake PC** sends a Wake-on-LAN packet to the MAC address the host reported while it was online. If
the PC has another network adapter that can wake it while the one used for streaming cannot (for
example a wired port next to the Wi-Fi card that you stream over), add that adapter's MAC address
and **Wake PC** wakes the PC through both. Home-screen shortcuts to an offline PC use them too.

1. Open the PC menu and choose **Other Wake Addresses**.
2. Type the MAC addresses, one per line (commas or spaces work too): `00:11:22:33:44:55`,
   `00-11-22-33-44-55` and `001122334455` all work, up to 8.
3. Tap **OK**. Leave the field empty to remove them.

A MAC address that is not valid is marked in the field and nothing is saved until you fix it. The
addresses are listed in the PC menu's **View Details** and are removed with the PC. On Windows, the
MAC address of an adapter is the "Physical address" in `ipconfig /all`; the adapter must have
Wake-on-LAN turned on.

## moonlight links

*Any host that is already paired.*

A link of this form starts a stream from a web page, a note or another app:

```
moonlight://stream?host=<name, UUID or address>&app=<app name>
```

For example `moonlight://stream?host=GamingPC&app=Desktop`. In the app name, spaces and
special characters must be percent-encoded (a space is `%20`; `+` is not a space). A PC name may
have up to 64 characters, including spaces and accented or other letters, but no control or
formatting characters (such as line breaks or invisible text-direction marks) and none of
`/ \ ? # @`, and it can't be only spaces. It must match the name of a paired PC exactly (apart from upper/lower case).
Encode it the same way, for example `host=Gaming%20PC`, or `host=B%C3%BCro` for "Büro". A host that
breaks this rule gives "Invalid moonlight:// link", followed by the rule. If two paired PCs share the
name, use the PC's UUID (PC menu > **View Details**, line "UUID") or its address instead.

**Before it works.** The host must already be paired in Moonlight, and you must have opened its app
list at least once so Moonlight knows the app. Deep links check for a saved certificate pin
before making any network request. For a host using a publicly trusted certificate without a saved pin,
open the PC directly in Moonlight. Names are matched without regard to upper and lower
case.

**What happens.** Moonlight asks "A link wants to start streaming "app" from host "host". Start
streaming?" with **Yes** and **No**. Nothing is started until you choose Yes. If another app is
running on the host, you are asked before it is quit.

**What links cannot do.** Only `stream` links exist. A link cannot pair a host or quit a game, and a
host that is not paired is never contacted. Such links show "Cannot Open Link" with the reason, for
example that the computer has not been paired, that more than one paired computer matches the name
(use the computer's UUID instead), that the app was not found, or that a stream is already running.

## Export Games for Frontends

*Any paired host. Needs a device with a folder picker (most phones and handhelds; often missing on Android TV).*

Frontends such as ES-DE, Daijisho and Pegasus can list your PC's games next to your other systems
and start a stream with one tap. Moonlight writes one small `.art` file per game; the frontend opens
that file with Moonlight, which wakes the PC if needed, connects and starts the game (asking first
if another game is running). When the stream ends you are back in the frontend.

**ES-DE**

1. Open the PC's app list once in Moonlight, so it knows the games. Hide games you don't want
   exported (long-press a game > **Hide App**); hidden games and the Vibeshine Remote Monitor /
   Remote Input tiles are skipped.
2. Long-press the PC > **Export Games for Frontends**.
3. **Pick your ROMs folder** (the one ES-DE uses, e.g. `ROMs` on internal storage or the SD card).
   Moonlight creates `ROMs/moonlight_vibe/` with one `.art` file per game.
4. **Pick your ES-DE folder** (usually `ES-DE` on internal storage). Moonlight adds a Moonlight system
   to `ES-DE/custom_systems/es_systems.xml` and `es_find_rules.xml` (your other custom systems are
   kept) and copies the covers it has into `ES-DE/downloaded_media/moonlight_vibe/covers/`.
5. Restart ES-DE. A **Moonlight** system appears (Windows theme art; it scrapes as PC games).

On Android 11 and later the picker can't select the root of internal storage or `Download`;
pick the `ROMs` and `ES-DE` folders themselves.

**Daijisho, Pegasus and others.** Choose **Skip** at step 4, then point the frontend at
`ROMs/moonlight_vibe` and have it open `.art` files with Moonlight's
`com.limelight.ShortcutTrampoline` activity (package `com.limelight`, root build `com.limelight.root`)
with action `android.intent.action.VIEW` and the file's content URI. Daijisho player:
`-n com.limelight/com.limelight.ShortcutTrampoline -a android.intent.action.VIEW -d {file.uri}`
(accepted files `^(.*)\.(?:art)$`). Pegasus:
`launch: am start -n com.limelight/com.limelight.ShortcutTrampoline -a android.intent.action.VIEW -d {file.documenturi}`
(Pegasus' `{file.uri}` is a plain `file://` path, which Moonlight does not open).

**Keeping it current.** Export again after adding or removing games on the host. Entries are updated
in place, and entries an earlier export wrote for this PC whose game is gone or hidden are removed.
Files Moonlight didn't write (or wrote for another PC) are never changed: if two PCs have a game with
the same name, the second gets the PC name in brackets.

**How a file is matched.** An entry names the PC by UUID (or name) and the game by app UUID (Vibeshine/
Apollo hosts), app id and name; Moonlight looks the game up in the PC's app list in that order, so
renaming a game on a Vibeshine host doesn't break it. The PC must already be paired here. `.art`
files made for Artemis (e.g. by ApolloLauncherExport) work the same way.

**If it doesn't work.** "This game file can't be opened": the file is not a game entry, or the
frontend did not pass it as a content URI (ES-DE: the command must use `%ROMPROVIDER%`). "PC not
found": the entry was made on another device or the PC was removed; pair it here and export again.
"Provided App is not valid": the game is gone from the PC; export again. No Moonlight system in
ES-DE: restart ES-DE and check that `ES-DE/custom_systems/` has both XML files. If Moonlight can't
read your existing `es_systems.xml` or `es_find_rules.xml` it leaves them alone and the export
reports a failure; fix or move the file and export again.

## Debug logging and log export

*Any host.*

1. Settings > Debug logging > **Enable debug logging** (off by default). It takes effect
   immediately; no restart is needed.
2. Reproduce the problem.
3. Settings > Debug logging > **Export logs (ZIP)**. Android's share sheet opens; send the ZIP to
   yourself or attach it to an issue report.

The ZIP contains system information, the newest debug logs and the app's log output from this run.
Host IP and MAC addresses, pairing data, session keys, the client's unique id and tokens are
removed, and typed keys are never logged. **Export logs (ZIP)** also works with debug logging off,
but the ZIP then has less detail.

While debug logging is on, the log gets a line every 5 seconds during a stream with the frames
received, decoded and rendered since the last line and a status (`ok`, `no video from host`,
`decoder produces no frames` or `renderer presents no frames`), as in Moonlight Qt. With a black or
frozen picture, that status says where the frames stop. Turned on during a stream, these lines start
with the next stream; turned off during a stream, they stop at once.

Turn **Enable debug logging** off again when you are done.

## Open last PC on startup

In Settings > UI Settings, turn on **Open last PC on startup** (off by default).
Opening Moonlight from the launcher then opens the app list of the last PC you browsed or streamed
from if it is paired and online within six seconds. Press Back to return to the PC list.
Moonlight never wakes a PC or starts a game for this option. Shortcuts, links and your own
navigation take priority. With a controller the running app is selected first when available.
