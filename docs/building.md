# Build and release

Android Studio opens the repository as a project, or:

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug     # tests, lint (warnings are errors), app/build/outputs/apk/debug/
```

CI (`.github/workflows/ci.yml`) runs the same on every change and keeps the debug APK as an artifact. It also tests
the Home Assistant integration (`pip install -r tests/requirements.txt && pytest`) and validates it with hassfest.

## Releases

Once: `scripts/create-release-key.sh` creates the signing key and stores it as the `HOMEKIOSK_*` GitHub secrets. Then
push a tag `v1.2.3`; `.github/workflows/release.yml` builds the signed APK and publishes a GitHub release with it.
Every release is signed with the same key so the tablet installs it over the old one. Keep the `.jks` file and its
password somewhere safe: without that key no later version can update the installed app. The tablet then gets the
release through Home Assistant ([Updates](updates.md)).

---

[Back to the overview](../README.md)
