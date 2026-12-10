# nonfinite faceplate

faceplate is a native Android kiosk app for the Fire HD 10. It shows one Home Assistant dashboard, full screen, all
day, and does the handful of things a wall tablet needs: it stays awake, dims and switches off on a timer, wakes when
someone walks up or makes a sound, speaks what Home Assistant tells it to, and shows up in Home Assistant as a device
with switches, numbers, sensors, a camera and notify entities.

It is built for an older, LAN-only Fire HD 10 that never sees an Amazon update. Fire OS 7 (Android 9) is the floor,
and the tablet only ever talks to Home Assistant and the MQTT broker. No third-party kiosk browser and no cloud.

```
 Home Assistant                                       Fire HD 10 (faceplate)
┌────────────────────────────┐   MQTT (Mosquitto)    ┌───────────────────────────────────┐
│ MQTT integration           │◄─────────────────────►│ discovery, state, commands        │
│  switch.<tablet>_screen    │                       │ ┌───────────────────────────────┐ │
│  number.<tablet>_brightness│                       │ │ WebView: your dashboard       │ │
│  text.<tablet>_page        │                       │ │  (login kept, auto-retry)     │ │
│  notify.<tablet>_speak ────┼──┐                    │ └───────────────────────────────┘ │
│  camera / image / sensors  │  │ POST /api/tts_get_url   screen: awake → screensaver →   │
│ TTS engines (Google…) ◄────┼──┘ GET /api/tts_proxy/… │   off; wake on touch, movement, │
└────────────────────────────┘                       │   sound, lights, Home Assistant  │
                                                     └───────────────────────────────────┘
```

![faceplate on a Fire HD 10, showing a Home Assistant kitchen dashboard](docs/images/dashboard.png)

<sub>A kitchen dashboard as faceplate shows it on a Fire HD 10. This is a rendering of a real dashboard's layout, with
illustrations in place of the camera pictures.</sub>

## Get started

1. Install the newest release:
   [faceplate.apk](https://github.com/nonfinite-io/faceplate/releases/latest/download/faceplate.apk)
   (`adb install faceplate.apk`).
2. Open faceplate and enter your dashboard address, a Home Assistant access token and the MQTT login.
3. Five quick taps in the top-left corner open the settings.

The full walk-through, including kiosk mode and tablets that aren't a Fire, is in [Install](docs/install.md).

## What it does

| | |
|---|---|
| **Dashboard** | One start page in a full-screen WebView. The Home Assistant login survives reboots, and the page retries by itself when Home Assistant is away. |
| **Screen and wake** | Brightness, a screensaver and screen-off timers. Wakes on touch, movement, [a sound in the room](docs/wake-on-sound.md), the room lights changing, or Home Assistant. |
| **Speech** | Home Assistant sends a line and the tablet speaks it, with a Google voice while the tablet stays offline. See [Speech](docs/speech.md). |
| **Home Assistant device** | Switches, numbers, sensors, buttons, a camera and a screenshot over MQTT discovery, plus every setting as an entity. See [Home Assistant](docs/home-assistant.md). |
| **Camera stream** | Optional: the tablet as an RTSP, Motion JPEG and ONVIF camera for Blue Iris or another recorder. See [Camera stream](docs/camera-stream.md). |
| **Power saving** | Turns the screen, stream and sensors down on a switch, a schedule or a low battery. See [Power saving](docs/power-saving.md). |
| **Kiosk** | The tablet always comes back to the app, with a full lock where the tablet allows it. See [Install](docs/install.md). |
| **Updates** | New versions install from Home Assistant, no cable. See [Updates](docs/updates.md). |
| **Backup and restore** | Settings are kept in Home Assistant and can be put back on a new or reset tablet. See [Backup and restore](docs/backup-restore.md). |

Every feature in detail: [What it does](docs/features.md).

## Documentation

| Page | What is in it |
|---|---|
| [Install](docs/install.md) | First install, setup, kiosk mode, full lock, tablets that aren't a Fire |
| [What it does](docs/features.md) | The complete feature list |
| [Home Assistant](docs/home-assistant.md) | Sensors, settings as entities, automation examples |
| [Speech](docs/speech.md) | Home Assistant engines, the tablet engine, `notify.send_message` |
| [Wake on sound](docs/wake-on-sound.md) | What the microphone is used for and how the threshold works |
| [Camera stream](docs/camera-stream.md) | RTSP, Motion JPEG, ONVIF, Blue Iris setup |
| [Power saving](docs/power-saving.md) | What switches it on and what it turns down |
| [Updates](docs/updates.md) | The faceplate integration (HACS), how releases reach the tablet |
| [Backup and restore](docs/backup-restore.md) | Keeping settings in Home Assistant |
| [How it works](docs/how-it-works.md) | A tour of the code |
| [Build and release](docs/building.md) | Building the APK, CI, signing, releases |

## Not included on purpose

Tabs, URL whitelists, a web admin page, installing other apps remotely, barcode scanning, video playback, recording
on the tablet, two-way audio, and the hundreds of options of a general-purpose kiosk browser. If Home Assistant can't
do it with the tablet's entities, it's probably not needed on a wall tablet.

## License

[MIT](LICENSE). Use it, change it, ship your own version.
