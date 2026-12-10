# Home Assistant

The tablet shows up in Home Assistant as one device, over MQTT discovery. This page covers its sensors, the
settings Home Assistant can change, and what to do with them from automations.

## Sensors and settings

Besides the entities listed under [What it does](features.md), the tablet reports what its hardware can measure and lets Home Assistant
change every setting of the settings page. Readings are refreshed every 10 s (once a minute while [power saving](power-saving.md) slows them down), events (motion, sound, a bump) at once.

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

## From automations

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

---

[Back to the overview](../README.md)
