# Backup and restore

Settings → **Backup & updates** in the app keeps the tablet's settings in Home Assistant and puts them back.

- **Back up now** sends the settings to the faceplate integration, which keeps them in
  `config/faceplate/backups/<device id>/` (the newest 20 of each tablet). **Back up automatically** (on by default)
  does the same once a day, and only when a setting changed.
- **Restore** lists what Home Assistant keeps, newest first; tap *Restore* twice on one and the settings apply at
  once. A new or reset tablet only needs the Home Assistant address and an access token typed in, then it can
  restore the old tablet's backup, and with it that tablet's name and entities in Home Assistant.
- **No secrets in a backup.** The access token, the MQTT password, the settings PIN and any other password stay on
  the tablet and are never sent; a restore leaves the ones the tablet has untouched.
- **Nothing is public.** Like the update files, the backups lie outside `www`, and the integration only answers a
  caller with the access token (`/api/faceplate/backups`). They are part of Home Assistant's own backups.
- **On a fresh install** the welcome page has **Restore a backup from Home Assistant**: enter the address, an
  access token and the MQTT password (a backup holds neither), and pick a backup from the list.
- **Coming from Home Kiosk.** The first time the faceplate integration starts it copies the backups in
  `config/homekiosk/backups` into its own folder, so they show up in the app's restore list. The old files are
  left where they are.
- **Delete** next to a backup in the app's list (tap twice) removes it from Home Assistant. In Home Assistant
  itself, pick one in the integration's **Settings backup** select and press **Delete selected backup**, or call
  the `faceplate.delete_backup` action with the `device_id` and `name` (the file name) of a backup. Both need
  integration 0.4.4.
- **In Home Assistant** the integration shows a **Last settings backup** sensor (the time, with the tablet's name,
  app version and whether it was automatic) and a **Settings backups** sensor (how many are kept, per tablet).
  They follow each backup as it arrives (integration 0.4.2).
- Needs the faceplate integration 0.4.0 or newer in Home Assistant; with an older one the app says so.

---

[Back to the overview](../README.md)
