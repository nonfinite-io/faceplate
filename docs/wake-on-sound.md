# Wake on sound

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

---

[Back to the overview](../README.md)
