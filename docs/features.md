# What it does

| The dashboard, full screen | The screensaver with its clock |
|---|---|
| ![Dashboard](images/dashboard.png) | ![Screensaver](images/screensaver.png) |

The pictures are renderings: the dashboard follows a real kitchen dashboard's layout, with illustrations in place of
the camera pictures.

| | |
|---|---|
| **Dashboard** | One start page (your dashboard) in a full-screen WebView: JavaScript, local storage (the Home Assistant login survives reboots), camera streams autoplay, no zoom, no browser chrome. Pull down from the top of the page to reload it. If the page can't load (Home Assistant restarting, Wi-Fi down) it says so and retries every 5 s to 60 s. A crashed renderer restarts the app. |
| **Screen** | Brightness, optional auto brightness from the light sensor (or the front camera on tablets without one), a screensaver (black, optional clock, own brightness) after an idle time, screen off after an idle time. "Off" is either the display really off (device admin; the power button or Home Assistant wakes it) or a dark screen that keeps the camera watching so walking up wakes it. |
| **Wake** | Touch; movement in front of the tablet (front camera, 4 fps, a 32×24 brightness grid, frames never stored); a sound in the room (optional: the microphone measures loudness only, nothing is recorded, recognized or sent, see [Wake on sound](wake-on-sound.md)); the room lights changing; or Home Assistant. |
| **Speech** | `notify.send_message` to the tablet's *Speak* entity, and it speaks the line. By default a Home Assistant TTS engine (Google Translate, Google Cloud, Home Assistant Cloud, Piper…) renders the audio and the tablet fetches and plays it over the LAN: Google's voice, tablet offline. Alternatively the tablet's own engine speaks: Google Text-to-speech when installed (voice, speed and pitch in the app), else the system engine; it is also the fallback when Home Assistant can't render a line. |
| **Home Assistant device** | Over MQTT discovery (you already run Mosquitto): *Screen*, *Screensaver*, *Wake on movement*, *Wake on sound*, *Maintenance mode* (touch off), *Kiosk mode* switches; *Brightness*, *Screensaver brightness*, *Screensaver timer*, *Screen off timer*, *Volume*, *Sound wake threshold* numbers; *Page* (text: shows the current page, set it to navigate); *Speak*, *Message* (a card on the screen), *Play sound* (a URL) notify entities; *Reload page*, *Start page*, *Restart app*, *Take screenshot*, *Clear site data*, *Check for update*, *Reboot tablet* (device owner) buttons; an *App* update entity (installed and newest version, *Install*); *Battery*, *Battery temperature*, *Room light*, *IP address*, *Last wake* sensors; *Plugged in*, *Motion* and *Sound* binary sensors; a *Camera* (front camera, one frame every 15 s while the camera is watching; can be switched off) and a *Screenshot* image. Plus the tablet's other sensors and every setting, see [Sensors and settings in Home Assistant](home-assistant.md). Online/offline follows the tablet. |
| **Camera stream** | Optional, off by default: the tablet as a network camera for Blue Iris or any other recorder on the home network. RTSP with H.264 video and AAC sound, a still picture and Motion JPEG over HTTP, all behind a user name and password. See [Camera stream](camera-stream.md). |
| **Kiosk** | Optional: the tablet always comes back to the app (starts at boot, Home returns to it, Back is off); on Fire OS through a switch in the tablet's Accessibility settings, no adb. With device owner (one adb command on a tablet without accounts) the full lock: no status bar, home or recents, no lock screen, screen stays on while charging. |
| **Updates** | New versions install from Home Assistant, no cable: Home Assistant holds the APK and hands it to the tablet after a login, the tablet shows up there as an update entity, *Install* does the rest (see [Updates](updates.md)). |
| **Settings** | One page, opened with five quick taps in the top-left corner (optionally behind a PIN). Both the place and the number of taps can be changed: *Kiosk → Opening the settings → Choose on screen* dims the dashboard and shows the spot as a square; drag it where you want it and double-tap it to save. Ten quick taps in the top-left corner always open the settings, whatever is set. Everything above and nothing else. |

---

[Back to the overview](../README.md)
