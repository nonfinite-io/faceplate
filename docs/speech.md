# Speech (a Google voice, tablet offline)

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

---

[Back to the overview](../README.md)
