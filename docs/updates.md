# Updates

The tablet updates itself from Home Assistant, so after the first install it never needs adb or a cable again.

```
 GitHub release ──(faceplate integration)─► Home Assistant  config/faceplate/
 faceplate-1.2.3.apk                        faceplate-1.2.3.apk + latest.json
                                                   │  http://<ha>:8123/api/faceplate/latest.json  (access token)
                                                   ▼
                                            tablet: update.<tablet>_app  ──Install──► downloads, checks, installs
```

- **The tablet** asks Home Assistant for `/api/faceplate/latest.json` every hour (and when *Check for update* is
  pressed), and reports the installed and newest version as the **App** update entity. It appears under
  Settings → Updates in Home Assistant like any other update. *Install* (or the `update.install` action, from an
  automation if you want updates to apply by themselves at night) makes the tablet download the APK over the LAN,
  check its SHA-256 against `latest.json` and that it is a newer faceplate, and install it. The app restarts on the
  new version with its settings and its Home Assistant login intact.
  The **Update status** sensor says in words what the updater last did or is waiting for.
- **Nothing is public.** The files lie in `config/faceplate/`, outside `www`, and the integration hands them out
  only to a caller that is logged in to Home Assistant. The tablet uses its **long-lived access token** (Settings →
  Home Assistant in the app; the same one speech through Home Assistant uses). Without a token the tablet cannot
  update, and says so in *Update status*. The token is sent to Home Assistant's own address and nowhere else.
- **Device owner** tablets install silently, and so do tablets on **Android 12 or later**, where an app may update
  itself without a prompt (allow faceplate under *Install unknown apps* once: Settings → Backup & updates → Allow in the
  app). On Android 9 to 11 without device owner (Fire OS 7 and 8), Android shows its own "update this app?" prompt
  on the tablet and someone has to tap *Update*; the first time it also asks to allow faceplate under *Install
  unknown apps*.
- **Signing**: Android refuses an update signed with a different key. Releases built by
  `.github/workflows/release.yml` all use the one key from `scripts/create-release-key.sh`. A tablet running a debug
  build (CI artifact, Android Studio) has to be moved to a release build once, by hand: uninstall, `adb install` the
  release APK, set it up again. From then on every release installs over the last.
- The checksum catches a broken download, and the signature is what stops a foreign APK.

## Getting a release into Home Assistant

The **faceplate integration** in this repository (`custom_components/faceplate`) downloads each release and serves
it to the tablets. It is needed: Home Assistant has no other place that hands out a file only after a login.

### Installing the integration

**With HACS**: ⋮ → *Custom repositories*, add
`https://github.com/nonfinite-io/faceplate` with type *Integration*, download **faceplate** and restart Home
Assistant. HACS installs from the newest release tag.

**Without HACS**, `scripts/faceplate_fetch.py` installs it from the newest release:

1. Copy `scripts/faceplate_fetch.py` to Home Assistant's config folder (`/config/faceplate_fetch.py`).
2. Only for a private copy of the repository: add a GitHub token to `secrets.yaml`,
   `faceplate_github_token: github_pat_…` (a fine-grained personal access token limited to that repository with
   *Contents: Read-only*).
3. Add to `configuration.yaml`, then reload *Shell commands* (Developer tools → YAML) or restart:
   ```yaml
   shell_command:
     faceplate_fetch: "python3 /config/faceplate_fetch.py {{ args | default('') }}"
   ```
4. Run the `shell_command.faceplate_fetch` action with `args: "--integration"` and restart Home Assistant. Run it
   again the same way to update the integration after a release that changed it.

Copying `custom_components/faceplate/` into `/config/custom_components/` by hand does the same.

### Setting it up

Settings → Devices & services → *Add integration* → **faceplate**. The repository is filled in; give it the GitHub
token for a private repository (leave it empty for a public one) and pick how often to look (every 6 hours by
default).

Home Assistant then asks GitHub for the newest release, downloads `faceplate-X.Y.Z.apk` into `config/faceplate/`
(checking its size and GitHub's SHA-256), writes `latest.json`, removes the older APK and presses every tablet's
*Check for update* button, so the new version shows up on the tablets' **App** update entities straight away. The
tablets stay offline; only Home Assistant talks to GitHub.

The integration adds a **faceplate updates** service with two entities:

- *Check for new release* (button): look now instead of at the next interval, e.g. right after publishing a release.
- *Downloaded version* (sensor): the version waiting in Home Assistant for the tablets.

*Configure* on the integration changes the repository, token or interval later. `hacs.json` and
`custom_components/faceplate/manifest.json` are checked by Home Assistant's hassfest in CI; raise `version` in
`manifest.json` when the integration itself changes.

### An APK you built yourself

```bash
python3 scripts/faceplate_fetch.py --apk faceplate-1.2.3.apk --dest /Volumes/config/faceplate
```

writes the APK and `latest.json` into the folder the integration serves (here over the Samba add-on's share). The
integration replaces it with the newest GitHub release when that has another version.

`latest.json` is `{"version": "1.2.3", "apk": "faceplate-1.2.3.apk", "sha256": "…", "notes": "…"}`; `apk` is a file
name beside it or a full URL. A server of your own works too: set its address under Settings → Backup & updates → *Update
file* in the app. The access token only ever goes to Home Assistant's own address.

---

[Back to the overview](../README.md)
