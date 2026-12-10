# Install

1. Build the APK ([Build](building.md)) or take one from a release (`faceplate-X.Y.Z.apk`; the newest is always at
   [releases/latest/download/faceplate.apk](https://github.com/nonfinite-io/faceplate/releases/latest/download/faceplate.apk))
   and install it:
   ```bash
   adb install faceplate-X.Y.Z.apk
   ```
   This is the only time adb is needed: later versions come through Home Assistant ([Updates](updates.md)). Install
   a **release** APK, not the debug build from CI; only releases share a signing key, and Android only updates an
   app with an APK signed by the same key.
   On the Fire tablet: Settings → Device Options → Developer Options → ADB debugging on (tap the serial number
   seven times to see Developer Options).
2. Open **faceplate**, allow the **Camera**. Enter:
   - the dashboard address, e.g. `http://192.168.1.10:8123/lovelace-wall/0`;
   - a Home Assistant **long-lived access token** (profile → Security → Long-lived access tokens), for speech
     through a Home Assistant engine (optional if the tablet engine will speak). It is stored on the tablet, so make
     it for a dedicated, non-administrator Home Assistant user rather than your own;
   - the **MQTT user and password**: with the Mosquitto add-on any Home Assistant user works, or a login from the
     add-on's configuration. The broker is assumed to be on the Home Assistant host.
   *Show the dashboard.*
3. Log in to Home Assistant on the page once (tick *Keep me logged in*).
4. Five taps in the top-left corner → **Settings**. The settings are grouped into tabs, listed down the left side
   (*Dashboard*, *Screen*, *Wake & sensors*, *Camera stream*, *Power saving*, *Home Assistant*, *Speech*, *Kiosk*,
   *Backup & updates*, *About*). At the foot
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
     opens the tablet's Accessibility settings; there, under *Services*, switch *faceplate: return to the kiosk* on.
     From then on the app opens after a restart and comes back whenever the Fire home screen shows. The Fire home
     screen can show for a moment first (up to a few seconds after the Home button), and the status bar and recent
     apps still work. The service only sees which app is in front, nothing on the screen. *Exit app* in Settings lets
     you out until the app is opened again. No adb needed.
5. Full lock (optional, Fire OS allows it only with **no Amazon account** on the tablet: Settings → My Account →
   Deregister):
   ```bash
   adb shell dpm set-device-owner io.nonfinite.faceplate/.kiosk.KioskAdminReceiver
   ```
   Then *Kiosk mode* on in Settings pins the app (lock task), skips the lock screen, keeps the screen on while
   charging, and *Reboot tablet* appears in Home Assistant. Undo with
   `adb shell dpm remove-active-admin io.nonfinite.faceplate/.kiosk.KioskAdminReceiver` (a factory reset otherwise).

The device appears in Home Assistant under Settings → Devices & services → MQTT within seconds, named after the
tablet (change the name in Settings → MQTT link; entity ids follow it).

## On a tablet that isn't a Fire

The app runs on any Android from 9 up to the newest. A few things differ from Fire OS:

- **Android 17 and later** ask, when the app first opens, whether faceplate may reach devices on the local network.
  Allow it: Home Assistant, the MQTT broker and the camera stream are all on the home network, and without it the
  dashboard doesn't load. Later: the tablet's Settings → Apps → faceplate → Permissions.
- **Android 13 and later** grey out the Accessibility switch (*Return to the kiosk*) and *Display over other apps*
  for an app installed from a file: open the tablet's Settings → Apps → faceplate, the ⋮ menu, *Allow restricted
  settings*, then switch them on. An app installed with `adb install` usually isn't restricted.
- **Kiosk mode** can simply be the home screen: Android asks which home app to use the first time Home is pressed
  (pick faceplate, *Always*). *Return to the kiosk* is only needed where the tablet doesn't offer that.
- **Full lock** (step 5) works on a tablet without accounts (remove the Google account first, add it back after if
  you want it).
- **Updates** install without a prompt from Android 12 on, see [Updates](updates.md).
- **Google's developer verification** (phones and tablets with Google Play; being introduced country by country
  from late 2026): Android may refuse to install an app whose developer hasn't registered it with Google.
  `adb install` is not affected, and Google offers a free registration for an app used on a handful of devices.
  Fire tablets are not affected.

---

[Back to the overview](../README.md)
