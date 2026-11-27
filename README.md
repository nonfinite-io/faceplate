# Android Home Kiosk (Home Kiosk)

A native Android kiosk app for the Fire HD 10 that shows one Home Assistant dashboard, full screen, all day, and does
the handful of things a wall tablet needs: stays awake, dims and switches off on a timer, wakes when someone walks up
or makes a sound,
speaks what Home Assistant tells it to (with a Google voice, while the tablet itself stays offline), and shows up in
Home Assistant as a device with switches, numbers, sensors, a camera and notify entities. No third-party kiosk browser,
and no custom component needed: it uses Home Assistant's own MQTT discovery and its REST API (a small optional
integration, installed through HACS, only fetches app updates). Built for an older, LAN-only Fire HD 10 that
never sees an Amazon update: Fire OS 7 (Android 9) is the floor, and the tablet only ever talks to Home Assistant and
the broker (and, when you switch the camera stream on, to the recorder that logs in to it).

```
 Home Assistant                                       Fire HD 10 (Home Kiosk)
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

## What it does

| | |
|---|---|
| **Dashboard** | One start page (your dashboard) in a full-screen WebView: JavaScript, local storage (the Home Assistant login survives reboots), camera streams autoplay, no zoom, no browser chrome. Pull down from the top of the page to reload it. If the page can't load (Home Assistant restarting, Wi-Fi down) it says so and retries every 5 s to 60 s. A crashed renderer restarts the app. |
| **Screen** | Brightness, optional auto brightness from the light sensor (or the front camera on tablets without one), a screensaver (black, optional clock, own brightness) after an idle time, screen off after an idle time. "Off" is either the display really off (device admin; the power button or Home Assistant wakes it) or a dark screen that keeps the camera watching so walking up wakes it. |
| **Wake** | Touch; movement in front of the tablet (front camera, 4 fps, a 32×24 brightness grid, frames never stored); a sound in the room (optional: the microphone measures loudness only, nothing is recorded, recognized or sent, see [Wake on sound](#wake-on-sound)); the room lights changing; or Home Assistant. |
| **Speech** | `notify.send_message` to the tablet's *Speak* entity, and it speaks the line. By default a Home Assistant TTS engine (Google Translate, Google Cloud, Home Assistant Cloud, Piper…) renders the audio and the tablet fetches and plays it over the LAN: Google's voice, tablet offline. Alternatively the tablet's own engine speaks: Google Text-to-speech when installed (voice, speed and pitch in the app), else the system engine; it is also the fallback when Home Assistant can't render a line. |
| **Home Assistant device** | Over MQTT discovery (you already run Mosquitto): *Screen*, *Screensaver*, *Wake on movement*, *Wake on sound*, *Maintenance mode* (touch off), *Kiosk mode* switches; *Brightness*, *Screensaver brightness*, *Screensaver timer*, *Screen off timer*, *Volume*, *Sound wake threshold* numbers; *Page* (text: shows the current page, set it to navigate); *Speak*, *Message* (a card on the screen), *Play sound* (a URL) notify entities; *Reload page*, *Start page*, *Restart app*, *Take screenshot*, *Clear site data*, *Check for update*, *Reboot tablet* (device owner) buttons; an *App* update entity (installed and newest version, *Install*); *Battery*, *Battery temperature*, *Room light*, *IP address*, *Last wake* sensors; *Plugged in*, *Motion* and *Sound* binary sensors; a *Camera* (front camera, one frame every 15 s while the camera is watching; can be switched off) and a *Screenshot* image. Plus the tablet's other sensors and every setting, see [Sensors and settings in Home Assistant](#sensors-and-settings-in-home-assistant). Online/offline follows the tablet. |
| **Camera stream** | Optional, off by default: the tablet as a network camera for Blue Iris or any other recorder on the home network. RTSP with H.264 video and AAC sound, a still picture and Motion JPEG over HTTP, all behind a user name and password. See [Camera stream](#camera-stream). |
| **Kiosk** | Optional: the tablet always comes back to the app (starts at boot, Home returns to it, Back is off); on Fire OS through a switch in the tablet's Accessibility settings, no adb. With device owner (one adb command on a tablet without accounts) the full lock: no status bar, home or recents, no lock screen, screen stays on while charging. |
| **Updates** | New versions install from Home Assistant, no cable: Home Assistant holds the APK and hands it to the tablet after a login, the tablet shows up there as an update entity, *Install* does the rest (see [Updates](#updates)). |
| **Settings** | One page, opened with five quick taps in the top-left corner (optionally behind a PIN). Both the place and the number of taps can be changed: *Kiosk → Opening the settings → Choose on screen* dims the dashboard and shows the spot as a square; drag it where you want it and double-tap it to save. Ten quick taps in the top-left corner always open the settings, whatever is set. Everything above and nothing else. |

## Install

1. Build the APK (below) or take one from a release (`homekiosk-X.Y.Z.apk`) and install it:
   ```bash
   adb install homekiosk-X.Y.Z.apk
   ```
   This is the only time adb is needed: later versions come through Home Assistant ([Updates](#updates)). Install
   a **release** APK, not the debug build from CI; only releases share a signing key, and Android only updates an
   app with an APK signed by the same key.
   On the Fire tablet: Settings → Device Options → Developer Options → ADB debugging on (tap the serial number
   seven times to see Developer Options).
2. Open **Home Kiosk**, allow the **Camera**. Enter:
   - the dashboard address, e.g. `http://192.168.1.10:8123/lovelace-wall/0`;
   - a Home Assistant **long-lived access token** (profile → Security → Long-lived access tokens), for speech
     through a Home Assistant engine (optional if the tablet engine will speak). It is stored on the tablet, so make
     it for a dedicated, non-administrator Home Assistant user rather than your own;
   - the **MQTT user and password**: with the Mosquitto add-on any Home Assistant user works, or a login from the
     add-on's configuration. The broker is assumed to be on the Home Assistant host.
   *Show the dashboard.*
3. Log in to Home Assistant on the page once (tick *Keep me logged in*).
4. Five taps in the top-left corner → **Settings**. The settings are grouped into tabs, listed down the left side
   (*Dashboard*, *Screen*, *Wake & sensors*, *Home Assistant*, *Speech*, *Kiosk*, *Updates*, *About*). At the foot
   of a tab, **Load defaults for this section** (tap twice) puts that tab's settings back to how the app came. It
   never touches the access token, a password, the PIN, or the tablet's connection to Home Assistant (start page,
   address, MQTT link, device name and id), so the *Dashboard* and *Home Assistant* tabs have no such button:
   - **Speech**: pick the Home Assistant engine that should speak (the list comes from Home Assistant; add Google
     Translate text-to-speech there first if you want Google's voice), *Test speech*. Or switch to the tablet engine.
   - **Screen**: brightness, screensaver and screen-off timers, what "off" means.
   - **Kiosk → Device admin → Allow**: lets the app turn the display off (the *Display off* mode and the *Screen*
     switch in Home Assistant).
   - **Kiosk → Battery → Allow**: keeps Fire OS from pausing the app. The row says *Unrestricted* once it is.
   - **Kiosk → Kiosk mode** (optional), then **Return to the kiosk → Allow**: Fire OS never lets another app be its
     home screen (no chooser, and its home settings page closes itself), so the app brings itself back instead. Allow
     opens the tablet's Accessibility settings; there, under *Services*, switch *Home Kiosk: return to the kiosk* on.
     From then on the app opens after a restart and comes back whenever the Fire home screen shows. The Fire home
     screen can show for a moment first (up to a few seconds after the Home button), and the status bar and recent
     apps still work. The service only sees which app is in front, nothing on the screen. *Exit app* in Settings lets
     you out until the app is opened again. No adb needed.
5. Full lock (optional, Fire OS allows it only with **no Amazon account** on the tablet: Settings → My Account →
   Deregister):
   ```bash
   adb shell dpm set-device-owner com.homekiosk/.kiosk.KioskAdminReceiver
   ```
   Then *Kiosk mode* on in Settings pins the app (lock task), skips the lock screen, keeps the screen on while
   charging, and *Reboot tablet* appears in Home Assistant. Undo with
   `adb shell dpm remove-active-admin com.homekiosk/.kiosk.KioskAdminReceiver` (a factory reset otherwise).

The device appears in Home Assistant under Settings → Devices & services → MQTT within seconds, named after the
tablet (change the name in Settings → MQTT link; entity ids follow it).

### On a tablet that isn't a Fire

The app runs on any Android from 9 up to the newest. A few things differ from Fire OS:

- **Android 17 and later** ask, when the app first opens, whether Home Kiosk may reach devices on the local network.
  Allow it: Home Assistant, the MQTT broker and the camera stream are all on the home network, and without it the
  dashboard doesn't load. Later: the tablet's Settings → Apps → Home Kiosk → Permissions.
- **Android 13 and later** grey out the Accessibility switch (*Return to the kiosk*) and *Display over other apps*
  for an app installed from a file: open the tablet's Settings → Apps → Home Kiosk, the ⋮ menu, *Allow restricted
  settings*, then switch them on. An app installed with `adb install` usually isn't restricted.
- **Kiosk mode** can simply be the home screen: Android asks which home app to use the first time Home is pressed
  (pick Home Kiosk, *Always*). *Return to the kiosk* is only needed where the tablet doesn't offer that.
- **Full lock** (step 5) works on a tablet without accounts (remove the Google account first, add it back after if
  you want it).
- **Updates** install without a prompt from Android 12 on, see [Updates](#updates).
- **Google's developer verification** (phones and tablets with Google Play; being introduced country by country
  from late 2026): Android may refuse to install an app whose developer hasn't registered it with Google.
  `adb install` is not affected, and Google offers a free registration for an app used on a handful of devices.
  Fire tablets are not affected.

## Speech (a Google voice, tablet offline)

Two ways, chosen in Settings → Speech:

**Home Assistant engine** (default). Home Assistant renders the audio with an engine you add there (Google Translate,
free and keyless; Google Cloud with the Neural2 / WaveNet voices; Home Assistant Cloud; Piper, entirely local) and the
tablet fetches the MP3 from Home Assistant over the LAN and plays it. The tablet never talks to Google or anything
outside the LAN; only Home Assistant needs internet, and with Piper not even that. Needs a long-lived access token in
the app (profile → Security). Without a token or engine, or if Home Assistant can't render a line, the tablet engine
speaks instead.

**Tablet engine**. The tablet's own Android text-to-speech engine speaks. On a Fire tablet with Google services, that
can be Google's *Speech Recognition & Synthesis* from the Play Store; the app prefers it automatically, lists its voices
(filtered by the language you set) and lets you set speed and pitch, and *Download voices* opens its voice-data screen.
Mind the privacy trade: the download and the voices marked *(network)* need the tablet to reach Google. Without
Google's engine the system voice (Amazon's) is used.

Either way, from Home Assistant:

```yaml
action: notify.send_message
target:
  entity_id: notify.<tablet>_speak
data:
  message: "Someone is at the front door."
```

The *Volume* number sets how loud. *Message* shows a card on the screen instead; *Play sound* plays an audio URL (a
chime).

## Wake on sound

Off by default. Switch it on in Settings → Wake & sensors (or with the *Wake on sound* switch in Home Assistant) and allow the
**Microphone** when the tablet asks; the question appears on the tablet the first time, also when the switch was
turned on from Home Assistant.

- **What the microphone is used for**: ten times a second the last tenth of a second of audio is reduced to one
  number, its loudness, and then overwritten. Nothing is recorded or stored, there is no speech recognition, and no
  audio leaves the tablet. Home Assistant only gets the *Sound* binary sensor: on for 15 s after a sound, nothing more.
- **Threshold**: how many dB a sound has to stand out from the room's usual background (3 to 40, default 12; lower
  wakes on quieter sounds). The tablet learns the background by itself: a fridge or a running dishwasher becomes the
  background within a minute and stops waking the screen, a voice, a door or a clap still does. Settings shows how
  far the room is above its background right now, which makes picking a value easy. The same value is the *Sound
  wake threshold* number in Home Assistant.
- What the tablet plays itself (speech, chimes, a camera stream in the page) is not counted as a sound.
- It listens whenever the switch is on, also with the display off, where the camera can't help. To keep the screen
  dark at night, turn the *Wake on sound* switch off from an automation along with the screen.
- Cost: the lowest sample rate the microphone offers (8 kHz where available), one background-priority thread and a
  sum of squares per window. On Android 11 and later the system only lets the microphone be heard while the app is
  on screen.

## Camera stream

Off by default. Settings → Camera stream turns the tablet into a network camera that a video recorder on the home
network (Blue Iris, Frigate, Home Assistant's own camera integrations, VLC, ffmpeg) can record from.

- **Switch it on**: give it a user name and a password, then *Stream the camera*. Nothing is served until both are
  set. Allow the **Camera**, and for sound the **Microphone**, when the tablet asks.
- **Addresses** (the tab shows them with the tablet's current address and a *Copy* button):
  - video and sound: `rtsp://<tablet>:8554/live` (H.264, AAC-LC 16 kHz mono; RTP over TCP or UDP)
  - still picture: `http://<tablet>:8999/snapshot.jpg` (640×480)
  - Motion JPEG: `http://<tablet>:8999/mjpeg` (640×480, about four pictures a second)
- **ONVIF-compatible**: the tablet answers a recorder's camera search (WS-Discovery) and the ONVIF requests a
  recorder uses to set a camera up by itself: device information, profiles, stream address, snapshot address. The
  ONVIF address is `http://<tablet>:8999/onvif/device_service`, the login is the stream's user name and password.
  It only describes the stream; nothing can be changed through it, and there is no PTZ or recording control.
- **Trigger events**: the tablet's own movement and sound detection are offered as ONVIF events (pull point), under
  the names recorders listen for: `RuleEngine/CellMotionDetector/Motion`, `VideoSource/MotionAlarm` and
  `AudioAnalytics/Audio/DetectedSound`. Movement stays on for 10 s after the last change in the picture, a sound
  for 5 s. In Blue Iris, tick *Get ONVIF trigger events* on the camera's Video tab. The sensitivity is the one on
  the Wake tab; the detectors run for the recorder also when wake and the Home Assistant sensors are off. It is not a certified ONVIF device. *Let recorders find the camera (ONVIF)* on the tab switches it off.
- **Ports**: Android keeps ports below 1024 from apps, so the usual 80 and 554 are not possible. Pictures and ONVIF
  are on 8999, the port Blue Iris tries for ONVIF by itself, and RTSP is on 8554. All of them can be changed.
- **Blue Iris**: add a camera, *Network IP*, the tablet's address, port 8554, the user name and password, *RTSP
  H.264/H.265/MJPG/MPEG4*, video path `/live`. Give the tablet a fixed address in the router.
- **Login**: every request needs it, as Digest (the password never crosses the network) or Basic. Ten wrong logins
  from one address lock that address out for five minutes. The user name and password stay on the tablet; the
  settings page never shows a saved password and Home Assistant never gets either.
- **Picture**: front or back camera, up to 640×480, 1280×720 or 1920×1080 (the camera's nearest size at or below
  it), 5 to 30 pictures a second, 250 kbit/s to 8 Mbit/s. The defaults (1280×720, 15 a second, 1.5 Mbit/s) are easy
  on a Fire HD 10; its hardware encoder does the work. The picture is as the camera sees it: for a tablet mounted
  upright, rotate it in the recorder.
- **What runs when**: while the stream is switched on the camera stays open (and with sound, the microphone), also
  with the screen dark or off, and the tablet doesn't sleep. The encoders only run while a player is connected, up
  to four at once.
- **With the other sensors**: the stream then owns the camera and the microphone. Wake on movement, wake on sound
  and the Motion, Movement, Sound and Sound level sensors keep working; they are fed from the stream instead of
  their own watchers. Home Assistant's *Camera* entity keeps getting its picture every 15 s.
- **In Home Assistant**: a *Camera stream* switch, its settings (sound, picture size, frame rate, bit rate, camera,
  ports, path, ONVIF) and two diagnostic sensors, *Camera stream status* (off, paused, needs_login, needs_camera, starting, ready,
  streaming, error) and *Camera stream viewers*.
- **Not for the internet**: neither RTSP nor the pictures are encrypted. Keep it on the home network; don't forward
  the ports on the router.
- After a restart of the tablet the stream starts with the app. Android only lets a service use the camera in the
  background once the app has been on screen, which kiosk mode takes care of.

## Power saving

Settings → Power saving. While power saving is on, the parts you choose run lower; nothing else changes and no
setting is rewritten, so the tablet is back to how it is set up the moment it ends.

**What switches it on**

- the *Power saving* switch, on the tablet or in Home Assistant (so any automation can drive it);
- a daily schedule, 23:00 to 6:00 unless you change it, by the tablet's own clock;
- the tablet running on battery (off its charger, a power cut included);
- the battery at or below a level you set (30 % by default).

Only the switch is used until you turn the others on.

**What it turns down** (each one has its own switch, all on by default)

| Part | While power saving is on |
|---|---|
| Screen | Brightness is capped (20 %) and the screen goes off after a short time without a touch (30 s). Neither ever makes the screen brighter or stay on longer than it is set. |
| Camera stream | Paused: its status reads *paused* and a recorder sees the camera as offline. This is the biggest saving, because the stream keeps the camera, the processor and Wi-Fi busy day and night. |
| Movement detection | The front camera stops watching. Walking up no longer wakes the screen (a touch does) and the *Motion* sensor rests. |
| Sound detection | The microphone stops measuring. A sound no longer wakes the screen and the *Sound* sensors rest. |
| Reporting | Readings go to Home Assistant once a minute instead of every 10 s and the camera pictures stop. Switches and commands stay instant. |

In Home Assistant every one of these is an entity under the device's *Configuration* (the two times are text
entities such as `23:00`), plus *Power saving active* (binary sensor) and *Power saving reason* (off, switch,
schedule, low_battery, on_battery).

**What an app can't do on a tablet like this**: stop the charge at a set level, switch on Android's own battery
saver, or slow the processor. To limit charging, put the charger on a smart plug and let Home Assistant switch it
from the *Battery* sensor, for example on at 40 % and off at 80 %.

## Sensors and settings in Home Assistant

Besides the entities in the table above, the tablet reports what its hardware can measure and lets Home Assistant
change every setting of the settings page. Readings are refreshed every 10 s (once a minute while [power saving](#power-saving) slows them down), events (motion, sound, a bump) at once.

**Sensors**

| Entity | What it is |
|---|---|
| *Room light* | Lux from the light sensor (or estimated from the front camera on tablets without one). |
| *Sound level* | How loud the room was over the last 10 s, in dB above digital silence (0 to about 90). It is not a calibrated sound level meter, but it is steady enough for graphs and thresholds. Unknown while the microphone is off. |
| *Sound* | On for 15 s after a sound that stands out from the background. |
| *Movement* | The largest share of the front camera's view that moved in the last 10 s, in %. Unknown while the camera is off. |
| *Motion* | On for 15 s after the front camera saw movement. |
| *Tilt*, *Tablet moved* | From the accelerometer: the angle of the screen (0° lying flat, 90° upright on the wall) and a bump or pick-up (on for 15 s), for example to notice the tablet being taken off its mount. |
| *Battery*, *Battery state*, *Power source*, *Battery health*, *Battery voltage*, *Battery temperature*, *Plugged in* | Power. |
| *Screen state*, *Current brightness*, *Orientation*, *Last wake*, *Kiosk on screen* | The screen: awake, screensaver or off; the backlight as it is right now (auto brightness and the screensaver move it); landscape or portrait. |
| *Wi-Fi signal*, *Wi-Fi link speed*, *IP address* | The network (the network's name is not read: Android would want the location permission for it). |
| *Free memory*, *Free storage*, *Uptime*, *App uptime* | The tablet itself. |
| *Camera watching*, *Microphone listening*, *Audio playing* | Whether the camera and the microphone are in use right now, and whether the tablet is making sound. |

Sensors for hardware a tablet doesn't have are not created. A Fire HD 10 has a light sensor and an accelerometer; it
has no proximity, air pressure, temperature or humidity sensor. On a tablet that has them they appear as *Something
near*, *Air pressure*, *Room temperature* and *Humidity*.

**Camera and microphone stay on the tablet.** Movement is a frame-to-frame comparison of a 32×24 brightness grid and
sound is one loudness number per tenth of a second; both are worked out on the tablet and only the resulting numbers
are sent. Three switches (in Settings → Sensors for Home Assistant, and in Home Assistant) decide what runs:

- *Motion sensing* (off by default) keeps the camera watching for *Motion* and *Movement* while *Wake on movement*
  is off. With wake on movement on, the sensors work anyway.
- *Sound sensing* (off by default) keeps the microphone measuring for *Sound* and *Sound level* while *Wake on
  sound* is off. The tablet asks for the microphone permission once, on its own screen.
- *Camera pictures* (on by default, as before) sends the small picture for the *Camera* entity every 15 s. Switch it
  off and no picture leaves the tablet; the *Camera* entity disappears from Home Assistant until it is switched on again.

The camera only runs while the kiosk page is on the tablet's screen.

**Settings.** Everything on the settings page is an entity under the device's *Configuration*: switches (*Auto
brightness*, *Screensaver clock*, *Wake on movement*, *Wake on sound*, *Wake on light change*, *Kiosk mode*, the
three above), numbers (*Brightness*, *Screensaver brightness*, the two timers, *Sound wake threshold*, *Light change
threshold*, *Tablet speech rate* and *pitch*), selects (*Screen off mode*, *Movement sensitivity*, *Speech source*) and texts (*Start page
address*, *Home Assistant address*, *Home Assistant speech engine* and *voice*, *Speech language*, *Tablet speech
engine* and *voice*, *Update file address*, *Device name*). Both sides edit the same stored settings: a change in
Home Assistant shows on the tablet's settings page at once, and a change on the tablet shows in Home Assistant.

Left out on purpose:

- the **settings PIN**, the **Home Assistant token** and the **MQTT password**: secrets are never sent over MQTT,
  neither as state nor as something to set;
- the **MQTT link itself** (its switch, broker, port, user and the device id): changing those over the link would
  cut it, and nothing in Home Assistant could bring it back.

The PIN keeps guarding the settings page on the tablet. Entities in Home Assistant are guarded by Home Assistant's
own login, as the existing ones always were.

Two more buttons: *Stop audio* (stops speech and sounds) and *Show kiosk* (brings the app back to the front).

## From Home Assistant

- Switch the tablet to a camera view when the doorbell rings, and back to the dashboard later: `text.set_value` on
  the *Page* entity with the URL (`http://192.168.1.10:8123/lovelace-wall/doorbell-camera`, or a camera recorder's page),
  then press the *Start page* button.
- Screen on when someone is home, off at night: the *Screen* switch; *Screen off timer* 0 disables the timer.
- Dim the dashboard in the evening: the *Brightness* number.
- *Motion* turns on for 15 s whenever the front camera sees movement, whether or not it wakes the screen; *Room light*
  is the lux reading the auto brightness uses. *Sound* turns on for 15 s whenever the microphone hears a sound
  (while *Wake on sound* is on).
- *Take screenshot* refreshes the *Screenshot* image (JPEG, under Mosquitto's 2 MB default packet limit).

The discovery payload and the entities it creates were checked against a live Home Assistant 2026.11 (Mosquitto
add-on): the 28 entities of the first version appear with their states, and `notify.send_message`, `text.set_value`, `number.set_value`,
the switches and the buttons publish to the tablet's command topics.

## Updates

The tablet updates itself from Home Assistant, so after the first install it never needs adb or a cable again.

```
 GitHub release ──(Home Kiosk integration)─► Home Assistant  config/homekiosk/
 homekiosk-1.2.3.apk                        homekiosk-1.2.3.apk + latest.json
                                                   │  http://<ha>:8123/api/homekiosk/latest.json  (access token)
                                                   ▼
                                            tablet: update.<tablet>_app  ──Install──► downloads, checks, installs
```

- **The tablet** asks Home Assistant for `/api/homekiosk/latest.json` every hour (and when *Check for update* is
  pressed), and reports the installed and newest version as the **App** update entity. It appears under
  Settings → Updates in Home Assistant like any other update. *Install* (or the `update.install` action, from an
  automation if you want updates to apply by themselves at night) makes the tablet download the APK over the LAN,
  check its SHA-256 against `latest.json` and that it is a newer Home Kiosk, and install it. The app restarts on the
  new version with its settings and its Home Assistant login intact.
  The **Update status** sensor says in words what the updater last did or is waiting for.
- **Nothing is public.** The files lie in `config/homekiosk/`, outside `www`, and the integration hands them out
  only to a caller that is logged in to Home Assistant. The tablet uses its **long-lived access token** (Settings →
  Home Assistant in the app; the same one speech through Home Assistant uses). Without a token the tablet cannot
  update, and says so in *Update status*. The token is sent to Home Assistant's own address and nowhere else.
- **Device owner** tablets install silently, and so do tablets on **Android 12 or later**, where an app may update
  itself without a prompt (allow Home Kiosk under *Install unknown apps* once: Settings → Backup & updates → Allow in the
  app). On Android 9 to 11 without device owner (Fire OS 7 and 8), Android shows its own "update this app?" prompt
  on the tablet and someone has to tap *Update*; the first time it also asks to allow Home Kiosk under *Install
  unknown apps*.
- **Signing**: Android refuses an update signed with a different key. Releases built by
  `.github/workflows/release.yml` all use the one key from `scripts/create-release-key.sh`. A tablet running a debug
  build (CI artifact, Android Studio) has to be moved to a release build once, by hand: uninstall, `adb install` the
  release APK, set it up again. From then on every release installs over the last.
- The checksum catches a broken download, and the signature is what stops a foreign APK.

### Getting a release into Home Assistant

The **Home Kiosk integration** in this repository (`custom_components/homekiosk`) downloads each release and serves
it to the tablets. It is needed: Home Assistant has no other place that hands out a file only after a login.

#### Installing the integration

**With HACS** (a public repository): ⋮ → *Custom repositories*, add
`https://github.com/ryanpie86/Android-Home-Kiosk` with type *Integration*, download **Home Kiosk** and restart Home
Assistant. HACS installs from the newest release tag and cannot read a private repository.

**Without HACS** (a private repository), `scripts/homekiosk_fetch.py` installs it from the newest release:

1. Copy `scripts/homekiosk_fetch.py` to Home Assistant's config folder (`/config/homekiosk_fetch.py`).
2. Add a GitHub token to `secrets.yaml`: `homekiosk_github_token: github_pat_…` (a fine-grained personal access
   token limited to this repository with *Contents: Read-only*).
3. Add to `configuration.yaml`, then reload *Shell commands* (Developer tools → YAML) or restart:
   ```yaml
   shell_command:
     homekiosk_fetch: "python3 /config/homekiosk_fetch.py {{ args | default('') }}"
   ```
4. Run the `shell_command.homekiosk_fetch` action with `args: "--integration"` and restart Home Assistant. Run it
   again the same way to update the integration after a release that changed it.

Copying `custom_components/homekiosk/` into `/config/custom_components/` by hand does the same.

#### Setting it up

Settings → Devices & services → *Add integration* → **Home Kiosk**. The repository is filled in; give it the GitHub
token for a private repository (leave it empty for a public one) and pick how often to look (every 6 hours by
default).

Home Assistant then asks GitHub for the newest release, downloads `homekiosk-X.Y.Z.apk` into `config/homekiosk/`
(checking its size and GitHub's SHA-256), writes `latest.json`, removes the older APK and presses every tablet's
*Check for update* button, so the new version shows up on the tablets' **App** update entities straight away. The
tablets stay offline; only Home Assistant talks to GitHub.

The integration adds a **Home Kiosk updates** service with two entities:

- *Check for new release* (button): look now instead of at the next interval, e.g. right after publishing a release.
- *Downloaded version* (sensor): the version waiting in Home Assistant for the tablets.

*Configure* on the integration changes the repository, token or interval later. `hacs.json` and
`custom_components/homekiosk/manifest.json` are checked by Home Assistant's hassfest in CI; raise `version` in
`manifest.json` when the integration itself changes.

#### Coming from 0.3.1 or older

Up to 0.3.1 the files lay in `www/homekiosk/`, which Home Assistant serves as `/local/homekiosk/` to anyone who can
reach it, without a login. To move over:

1. Update every tablet to 0.3.2 or newer the old way (it is the last update read from `www`), and make sure each has
   its access token set (Settings → Home Assistant in the app).
2. Install or update the integration to 0.3.2 or newer and set it up as above.

Once every tablet Home Assistant knows of reports 0.3.2 or newer, the integration deletes `latest.json` and the APK
from `www/homekiosk/` (and the folder, if nothing else is in it) the next time it checks for a release. Until then
it leaves them, so no tablet is cut off from its update. A `shell_command` that still runs an older
`homekiosk_fetch.py` would put them back: replace the script with the current one.

#### An APK you built yourself

```bash
python3 scripts/homekiosk_fetch.py --apk homekiosk-1.2.3.apk --dest /Volumes/config/homekiosk
```

writes the APK and `latest.json` into the folder the integration serves (here over the Samba add-on's share). The
integration replaces it with the newest GitHub release when that has another version.

`latest.json` is `{"version": "1.2.3", "apk": "homekiosk-1.2.3.apk", "sha256": "…", "notes": "…"}`; `apk` is a file
name beside it or a full URL. A server of your own works too: set its address under Settings → Backup & updates → *Update
file* in the app. The access token only ever goes to Home Assistant's own address.

### Example: a camera when someone is at the door, the dashboard again later

```yaml
alias: Hallway tablet views
mode: restart
triggers:
  - trigger: state
    entity_id:
      - binary_sensor.driveway_person
      - binary_sensor.front_door_person
  - trigger: state
    entity_id:
      - binary_sensor.driveway_person
      - binary_sensor.front_door_person
    to: "off"
    for: "00:06:05"
actions:
  - choose:
      - conditions: "{{ is_state('binary_sensor.driveway_person', 'on') }}"
        sequence:
          - action: text.set_value
            target:
              entity_id: text.hallway_tablet_page
            data:
              value: "http://192.168.1.20/live?cam=driveway"
      - conditions: "{{ is_state('binary_sensor.front_door_person', 'on') }}"
        sequence:
          - action: text.set_value
            target:
              entity_id: text.hallway_tablet_page
            data:
              value: "http://192.168.1.20/live?cam=door"
      - conditions:
          - condition: state
            entity_id: binary_sensor.front_door_person
            state: "off"
            for: "00:06:00"
          - condition: state
            entity_id: binary_sensor.driveway_person
            state: "off"
            for: "00:06:00"
        sequence:
          - action: button.press
            target:
              entity_id: button.hallway_tablet_start_page
```

A dashboard tile can do the same with `tap_action: perform-action: text.set_value`, `target.entity_id:
text.hallway_tablet_page` and `data.value: <url>`.

## Backup and restore

Settings → **Backup & updates** in the app keeps the tablet's settings in Home Assistant and puts them back.

- **Back up now** sends the settings to the Home Kiosk integration, which keeps them in
  `config/homekiosk/backups/<device id>/` (the newest 20 of each tablet). **Back up automatically** (on by default)
  does the same once a day, and only when a setting changed.
- **Restore** lists what Home Assistant keeps, newest first; tap *Restore* twice on one and the settings apply at
  once. A new or reset tablet only needs the Home Assistant address and an access token typed in, then it can
  restore the old tablet's backup, and with it that tablet's name and entities in Home Assistant.
- **No secrets in a backup.** The access token, the MQTT password, the settings PIN and any other password stay on
  the tablet and are never sent; a restore leaves the ones the tablet has untouched.
- **Nothing is public.** Like the update files, the backups lie outside `www`, and the integration only answers a
  caller with the access token (`/api/homekiosk/backups`). They are part of Home Assistant's own backups.
- **Delete** next to a backup in the app's list (tap twice) removes it from Home Assistant. In Home Assistant
  itself, pick one in the integration's **Settings backup** select and press **Delete selected backup**, or call
  the `homekiosk.delete_backup` action with the `device_id` and `name` (the file name) of a backup. Both need
  integration 0.4.4.
- **In Home Assistant** the integration shows a **Last settings backup** sensor (the time, with the tablet's name,
  app version and whether it was automatic) and a **Settings backups** sensor (how many are kept, per tablet).
  They follow each backup as it arrives (integration 0.4.2).
- Needs the Home Kiosk integration 0.4.0 or newer in Home Assistant; with an older one the app says so.

## How it works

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
  with `value_json.<key>`, and parses the commands; `ha/Topics` names the topics (`homekiosk/<device id>/…`);
  `ha/MqttBridge` (Eclipse Paho) connects with a last will, re-sends discovery when Home Assistant announces itself
  on `homeassistant/status`, publishes state (debounced, retained), motion events, camera frames, and runs commands.
  `ha/SettingEntities` (pure, tested) is the table of settings Home Assistant edits: each one's entity, state and
  how a command changes the settings.
  `ha/HaClient` (OkHttp) is the REST/WebSocket side: `tts_get_url`, `tts/engine/list`, `/api/config`;
  `ha/HaJson` (pure, tested) is its JSON.
- `custom_components/homekiosk` is the Home Assistant side of updates: `release.py` reads GitHub's newest release
  and writes `config/homekiosk/`, `http.py` serves that folder to logged-in callers, `coordinator.py` runs it on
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

## Build

Android Studio opens the repository as a project, or:

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug     # tests, lint (warnings are errors), app/build/outputs/apk/debug/
```

CI (`.github/workflows/ci.yml`) runs the same on every change and keeps the debug APK as an artifact. It also tests
the Home Assistant integration (`pip install -r tests/requirements.txt && pytest`) and validates it with hassfest.

### Releases

Once: `scripts/create-release-key.sh` creates the signing key and stores it as the `HOMEKIOSK_*` GitHub secrets. Then
push a tag `v1.2.3`; `.github/workflows/release.yml` builds the signed APK and publishes a GitHub release with it.
Every release is signed with the same key so the tablet installs it over the old one. Keep the `.jks` file and its
password somewhere safe: without that key no later version can update the installed app. The tablet then gets the
release through Home Assistant ([Updates](#updates)).

## Not included on purpose

Tabs, URL whitelists, a web admin page, installing other apps remotely, barcode scanning, video playback, recording on the
tablet, two-way audio, and the hundreds of
options of a general-purpose kiosk browser. If Home Assistant can't do it with the entities above, it's probably not
needed on a wall tablet.
