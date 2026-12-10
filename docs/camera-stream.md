# Camera stream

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

---

[Back to the overview](../README.md)
