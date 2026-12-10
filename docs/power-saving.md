# Power saving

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

---

[Back to the overview](../README.md)
