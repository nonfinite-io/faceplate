# How it works

- `ui/MainActivity` is one full-screen activity with a `WebView` (`web/KioskWebView`) and Compose overlays
  (`ui/KioskRoot`): screensaver, dark screen, overlay message, maintenance, the settings page. Touches on a dark or
  screensaver screen only wake it.
- `screen/ScreenPolicy` (pure, tested) turns idle time and commands into *awake / screensaver / off*;
  `screen/ScreenController` applies it: window brightness, keep-screen-on, `DevicePolicyManager.lockNow()` for
  *Display off*, a short wake lock to turn the display back on.
- `ambient/`: `PresenceDetector` (movement from a coarse luminance grid, global brightness changes cancelled out),
  `LightChangeDetector`, `LuxFlickerFilter`, `SteadyLux`, `CameraWatcher` (CameraX analysis at 320×240, 4 fps; keeps
  the last frame for the camera entity), `SoundDetector` (pure, tested: a sound is a loudness that stands out from a
  learned background) and `SoundWatcher` (`AudioRecord`, one loudness value per 100 ms, the audio itself discarded).
- `ha/Discovery` (pure, tested) builds the MQTT device-discovery payload, the retained state JSON every entity reads
  with `value_json.<key>`, and parses the commands; `ha/Topics` names the topics (`faceplate/<device id>/…`);
  `ha/MqttBridge` (Eclipse Paho) connects with a last will, re-sends discovery when Home Assistant announces itself
  on `homeassistant/status`, publishes state (debounced, retained), motion events, camera frames, and runs commands.
  `ha/SettingEntities` (pure, tested) is the table of settings Home Assistant edits: each one's entity, state and
  how a command changes the settings.
  `ha/HaClient` (OkHttp) is the REST/WebSocket side: `tts_get_url`, `tts/engine/list`, `/api/config`;
  `ha/HaJson` (pure, tested) is its JSON.
- `custom_components/faceplate` is the Home Assistant side of updates: `release.py` reads GitHub's newest release
  and writes `config/faceplate/`, `http.py` serves that folder to logged-in callers, `coordinator.py` runs it on
  the interval, `config_flow.py` is the setup form. Its
  tests (`tests/`, `pytest`) run it inside a real Home Assistant against a fake GitHub.
- `update/Updates` (pure, tested) reads `latest.json` and compares versions; `update/Updater` checks, downloads
  and installs through Android's `PackageInstaller` (a session install: silent for a device owner, a system prompt
  otherwise); `InstallResultReceiver` gets the outcome. After the install `kiosk/BootReceiver`
  (`MY_PACKAGE_REPLACED`) brings the link and the dashboard back.
- `device/SensorHub` reads the accelerometer and whichever of proximity, pressure, temperature and humidity the
  tablet has; `device/Posture` (pure, tested) turns gravity into a tilt and notices bumps; `ambient/RollingWindow`
  (pure, tested) averages the last seconds for the *Sound level* and *Movement* sensors; `device/DeviceFacts` reads
  battery, Wi-Fi, memory and storage.
- `stream/`: `RtspServer` (pure Kotlin, tested: RTSP 1.0 over plain sockets, Digest and Basic login on every
  request, RTP over interleaved TCP or UDP, sender reports, a bounded queue per viewer), `Rtp` (H.264 and AAC
  packetizing), `CameraHttpServer` (still picture and Motion JPEG), `Onvif` (pure Kotlin, tested: the read-only SOAP
  answers on the HTTP port with a WS-UsernameToken login, and the WS-Discovery listener), `StreamCamera` (Camera2: one session feeding a
  small YUV reader for the detectors and stills, plus the encoder's surface while someone watches), `VideoEncoder` and
  `AudioCapture` (MediaCodec H.264 and AAC), and `CameraStream`, which ties them together. `service/StreamService`
  is the camera-and-microphone foreground service it runs in. No streaming library: the one maintained RTSP server
  for Android checks the login on a single request only, and this one is small enough to test.
- `device/Device` is the one object the bridge, the service and the UI act on; `service/KioskService` keeps the
  bridge up as a foreground service, from boot.
- Settings are a flat `data class` in `SharedPreferences`, exposed as a `StateFlow` (`data/Settings`), edited by the
  settings page and Home Assistant alike.
- Fire OS 7 is Android 9 (API 28) and Fire OS 8 is Android 11 (API 30), so `minSdk = 28`; the 2021 Fire HD 10 shipped
  with Fire OS 7 and only reaches Fire OS 8 through Amazon's updates, which a LAN-only tablet never gets. The target SDK
  is current. Fire OS 5/6 (2017 and older Fire HD 10s) are below the floor.
- The page runs in the tablet's system WebView, which on an un-updated Fire OS 7 is a few years old. Home Assistant
  serves its ES5 build to older browsers, so the dashboard should render; if a card misbehaves, that is the first
  suspect.

---

[Back to the overview](../README.md)
