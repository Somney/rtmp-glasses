# Glasses Live

An Android app that streams the camera (and mic) of Meta AI glasses to your own RTMP, SRT or RTSP
server. It's built for a **glasses → phone → MediaMTX → OBS** setup.

> **Unofficial.** This is a hobby project, not affiliated with or endorsed by Meta. It uses Meta's
> Wearables Device Access Toolkit. Until it's approved by Meta, it only works with **Developer Mode**,
> and Meta may change or break it at any time.
> Only stream people who know they're being recorded, and follow your local laws and
> [Meta's Acceptable Use Policy](https://wearables.developer.meta.com/acceptable-use-policy).

It is Meta's official *CameraAccess* sample (Wearables Device Access Toolkit 1.2.0) with a live
streaming pipeline added. Two stream modes:

```
Compatible (default):        glasses H.265 ─ smoothing buffer ─ decode → H.264 + AAC (constant fps) → RTMP/SRT/RTSP
Original quality:            glasses H.265 ─ smoothing buffer ─ Enhanced RTMP (H.265 + AAC) → MediaMTX → OBS
```

*Compatible* (recommended) re-encodes on the phone at a steady frame rate and works with any server or player.
*Original quality* (experimental) forwards the glasses' own video untouched; its frame rate follows whatever the glasses deliver.

## 1. Install

**Requirements:** an Android 12+ phone and Meta AI glasses paired in the Meta AI app, plus
**Developer Mode** in the Meta AI app.

> **Developer Mode changed on December 9, 2026.** Meta now only lets you turn it on if you have a
> *verified* developer account in the [Wearables Developer Center](https://wearables.developer.meta.com/)
> and your Meta AI account is designated as its test account. It's free for individuals:
> 1. Sign in to the Wearables Developer Center and register as a developer (accept the Acceptable Use Policy).
> 2. Complete **identity verification** (IDV) for your organization.
> 3. Go to **Team → Members**, select **Connect** on your row, enter the email of the Meta account
>    you use in the Meta AI app, select **Get link**, and accept it while signed in to that account.
> 4. In the Meta AI app (signed in with that account): **Settings → App Info**, tap the version
>    number five times, and turn on **Developer Mode**.
>
> You must be 18+. See Meta's [verification guide](https://wearables.developer.meta.com/docs/develop/verification/).

1. On your phone, download the latest APK:
   **[GlassesLive.apk](../../releases/latest/download/GlassesLive.apk)** (or pick a build on the
   [Releases](../../releases) page).
2. Open it and allow your browser/files app to "install unknown apps". Play Protect may warn that
   the developer is unknown, because the app isn't from the Play Store; tap *More details → Install anyway*.
3. Open **Glasses Live HQ**, allow *Nearby devices*, tap **Connect**, and approve it in the Meta AI app.

The app asks for Nearby devices (to talk to the glasses) and Microphone (only if you stream
audio). It only sends video to the server URL you enter, and it
opts out of the Meta SDK's analytics and crash reporting.

Each release lists a SHA-256 checksum (`GlassesLive.apk.sha256`) if you want to verify the download.

## 2. MediaMTX + OBS

MediaMTX's default config already accepts RTMP publishing on port 1935 to any path, so no config
change is needed.

1. On the PC running MediaMTX, find its LAN IP (e.g. `192.168.1.50`). Allow ports 1935 (RTMP)
   and 8554 (RTSP) through the PC firewall.
2. In the app, tap the ⚙ next to **Go Live** and enter:
   `rtmp://192.168.1.50:1935/live/glasses`
3. In OBS add a **Media Source**, untick *Local File*, and set *Input* to either
   - `rtsp://192.168.1.50:8554/live/glasses` (recommended, required for H.265 on older OBS), or
   - `rtmp://192.168.1.50:1935/live/glasses` (needs OBS 30+ for H.265)

   Turn on *Restart playback when source becomes active* and consider unticking
   *Use hardware decoding when available* if you see glitches. Lower *Network buffering* for less delay.

## 3. Using the app

1. **Connect** (first launch only) → approve in the Meta AI app.
2. **Start Session** → **Preview** (the glasses camera turns on).
3. **Go Live**. The top-left chips show what the glasses are sending (`glasses: 504×896 · 24 fps · 1.8 Mbps`)
   and what's going out (`live: live · 24 fps · 3900 kbps`). The `glasses` number swings because
   frames arrive in bursts; the `live` fps should stay steady. If the picture gets blocky while the
   `glasses` numbers drop, the glasses↔phone link is the bottleneck (see Troubleshooting).
4. Tap **LIVE** again to stop. Ending the preview/session also ends the stream.

Settings (⚙):

| Setting | Notes |
|---|---|
| Server URL | `rtmp://` or `rtmps://` (both modes); `srt://` or `rtsp://` (Compatible only). MediaMTX SRT: `srt://IP:8890?streamid=publish:live/glasses` |
| Stream mode | Compatible (H.264, recommended) or Original quality (H.265 passthrough, experimental) |
| Smoothing buffer | Off / 0.5 / 1 / 2 s (default 1 s). Holds frames and releases them evenly, fixing stutter-then-fast-forward. Adds that much delay. |
| Glasses camera quality | Low 360×640, Medium 504×896, High 720×1280. Preview restarts automatically to apply. Medium is usually steadier. |
| Frame rate | 15 / 24 / 30 fps. Preview restarts automatically to apply. In Compatible mode the output is held at exactly this rate. |
| Video bitrate | Compatible mode only |
| Lower bitrate on weak networks | Compatible mode only; leave off on home Wi-Fi |
| Audio | **Glasses mic (synced)**: carried inside the camera stream, in sync with the video, without a Bluetooth call link competing with the video (recommended; asks for the glasses' microphone permission in Meta AI). Also: Glasses mic (Bluetooth), phone mic, or none. |
| Show preview while live | Off by default: the phone then decodes the video once instead of twice, which keeps long streams cooler and steadier. |
| Auto-reconnect | Retries every 3 s if the connection to the server drops |

If the glasses drop the camera while you're live (overheating, Bluetooth hiccup), the app restarts it automatically and keeps the connection to your server; viewers see a brief freeze instead of the stream ending.

In Compatible mode the output is a fixed portrait size for the whole stream (Low 432×768, Medium 576×1024, High 720×1280), even when the glasses briefly lower their resolution. In OBS, rotate or crop the
source if you want it landscape.

Streaming continues with the screen off (foreground service + Wi-Fi lock). If Android kills it
anyway, set the app's battery usage to *Unrestricted*.

## Troubleshooting

- **"Waiting for video from the glasses"** — wait until the preview shows an image, then tap Go Live.
- **Stuck on "connecting"** — the phone can't reach the PC: same Wi-Fi network? firewall port 1935
  open? correct IP? Test the URL by streaming to it from another app/OBS first.
- **Black video in OBS for a few seconds** — the stream starts on the glasses' next keyframe; it fills in shortly.
- **OBS shows nothing in Original quality mode** — play it via the `rtsp://` URL, update MediaMTX
  (H.265-over-RTMP needs v1.4+), or switch the app to Compatible mode.
- **Still stuttery** — raise the smoothing buffer to 2 s. In OBS, Media Source → *Network buffering* 2 MB.
- **Blocky / drops to low resolution** — the glasses lower their own quality when their wireless link
  to the phone gets congested. Keep the phone close, turn off other Bluetooth devices, put the phone's
  Wi-Fi on a **5 GHz** network (2.4 GHz Wi-Fi shares the radio with Bluetooth), and use Medium quality at 24 fps.
  The `glasses:` chip shows when this is happening.
- **Audio slightly out of sync** — use OBS → Advanced Audio Properties → *Sync Offset* on the source.
- **No audio from the glasses mic** — the glasses must be connected to the phone as a Bluetooth
  audio device. The app tells you if it falls back to no audio. Try *Phone mic* to confirm audio works at all.
- **Local recording is disabled while live** — the glasses mic can only feed one consumer.

## Building it yourself

The project needs internet access to Google Maven, Maven Central and JitPack.

- **Android Studio:** open the folder (JDK 17+, Android SDK 36), sync Gradle, then
  `./gradlew assembleRelease`. Without a signing key the APK is signed with your local debug key.
- **Your own fork on GitHub:** the *Build APK* workflow builds on every push to `main`. To publish
  installable releases, add these repository secrets (*Settings → Secrets and variables → Actions*):
  `KEYSTORE_BASE64` (your keystore, base64-encoded), `KEYSTORE_PASSWORD`, `KEY_ALIAS`.
  Without them the workflow still builds, but skips the release.

Signing keys never go in the repo (`.gitignore` blocks `*.jks`, `*.keystore`, `*.p12`).

## Credits / licences

- Base app: Meta's CameraAccess sample, under the Meta Wearables Developer Terms (`LICENSE-meta-sample`).
- Streaming: [RootEncoder](https://github.com/pedroSG94/RootEncoder) 2.8.1, Apache-2.0.

New code is in `stream/LivePublisher.kt`, `stream/FramePacer.kt`, `stream/LiveSettings.kt`, `ui/LiveControls.kt`, plus
small hooks in `camera/CameraViewModel.kt`, `camera/CameraUiState.kt`, `ui/CameraScreen.kt` and
`stream/StreamingService.kt`.
