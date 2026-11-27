#!/usr/bin/env python3
"""Gets Home Kiosk releases into Home Assistant by hand: the app's APK, and the Home Kiosk integration itself.

The tablets get their updates from the Home Kiosk integration (custom_components/homekiosk), which keeps the newest
APK and latest.json in <config>/homekiosk and hands them out at /api/homekiosk/ to a caller with an access token.
The integration downloads each release by itself; this script is for what it cannot do. Python 3 standard library
only, so it runs inside Home Assistant as a shell_command (see README, Updates):

  install or update the integration without HACS (a private repository), then restart Home Assistant:
      python3 /config/homekiosk_fetch.py --integration

  put a release's APK where the integration serves it from (the integration does this by itself too):
      python3 /config/homekiosk_fetch.py

  publish an APK you already have (no GitHub involved):
      python3 scripts/homekiosk_fetch.py --apk homekiosk-1.2.3.apk --dest /Volumes/config/homekiosk

The GitHub token comes from GH_TOKEN, or from the line `homekiosk_github_token: ...` in /config/secrets.yaml.
While the repository is private GitHub needs one: a fine-grained personal access token limited to this one
repository with "Contents: Read-only" is enough. A public repository needs none.

Nothing is written to Home Assistant's www folder: files there can be downloaded without a login.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import sys
import tarfile
import tempfile
import urllib.error
import urllib.request

REPO = "ryanpie86/Android-Home-Kiosk"
APK_NAME = re.compile(r"^homekiosk-(\d+\.\d+\.\d+)\.apk$")
SECRET_LINE = re.compile(r"^homekiosk_github_token:\s*[\"']?([^\"'\s#]+)")


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """GitHub answers an asset download with a redirect to its file store, which must not get the token."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _open(url, token, accept):
    headers = {"Accept": accept, "User-Agent": "homekiosk-fetch", "X-GitHub-Api-Version": "2022-11-28"}
    if token:
        headers["Authorization"] = "Bearer " + token
    opener = urllib.request.build_opener(_NoRedirect)
    try:
        return opener.open(urllib.request.Request(url, headers=headers), timeout=30)
    except urllib.error.HTTPError as e:
        if e.code in (301, 302, 303, 307, 308) and e.headers.get("Location"):
            return urllib.request.urlopen(urllib.request.Request(e.headers["Location"], headers={"User-Agent": "homekiosk-fetch"}), timeout=30)
        if e.code in (401, 403, 404):
            raise SystemExit(
                "GitHub answered %d for %s. If the repository is private, check the token (README, Updates)%s"
                % (e.code, url, "" if token else "; none was given")
            )
        raise


def token_from(secrets_path):
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token:
        return token.strip()
    try:
        with open(secrets_path, encoding="utf-8") as f:
            for line in f:
                m = SECRET_LINE.match(line)
                if m:
                    return m.group(1)
    except OSError:
        pass
    return ""


def sha256_of(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def read_manifest(dest):
    try:
        with open(os.path.join(dest, "latest.json"), encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def publish(dest, apk_name, version, notes, write_apk):
    """Writes the APK first and latest.json last, each through a temporary file, so the tablet never sees half a file."""
    os.makedirs(dest, exist_ok=True)
    apk_path = os.path.join(dest, apk_name)
    tmp = apk_path + ".part"
    write_apk(tmp)
    os.replace(tmp, apk_path)
    manifest = {"version": version, "apk": apk_name, "sha256": sha256_of(apk_path), "notes": notes}
    tmp = os.path.join(dest, "latest.json.part")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)
        f.write("\n")
    os.replace(tmp, os.path.join(dest, "latest.json"))
    for name in os.listdir(dest):  # older versions aren't needed any more
        if APK_NAME.match(name) and name != apk_name:
            os.remove(os.path.join(dest, name))
    return manifest


COMPONENT = "custom_components/homekiosk/"


def install_integration(config, repo, tag, token):
    """Replaces <config>/custom_components/homekiosk with the one in the release's source."""
    api = "https://api.github.com/repos/%s/tarball/%s" % (repo, tag)
    target = os.path.join(config, "custom_components", "homekiosk")
    os.makedirs(os.path.dirname(target), exist_ok=True)
    fresh = tempfile.mkdtemp(prefix="homekiosk.", dir=os.path.dirname(target))
    try:
        count = 0
        with _open(api, token, "application/vnd.github+json") as r, tarfile.open(fileobj=r, mode="r|gz") as tar:
            for member in tar:
                # "<owner>-<repo>-<commit>/custom_components/homekiosk/<file>": plain files below that folder only.
                inside = member.name.partition("/")[2]
                if not member.isfile() or not inside.startswith(COMPONENT):
                    continue
                parts = inside[len(COMPONENT):].split("/")
                if not all(parts) or any(part in (".", "..") for part in parts):
                    continue
                path = os.path.join(fresh, *parts)
                os.makedirs(os.path.dirname(path), exist_ok=True)
                with tar.extractfile(member) as source, open(path, "wb") as f:
                    shutil.copyfileobj(source, f)
                count += 1
        if not os.path.exists(os.path.join(fresh, "manifest.json")):
            raise SystemExit("%s has no custom_components/homekiosk" % tag)
        with open(os.path.join(fresh, "manifest.json"), encoding="utf-8") as f:
            version = json.load(f).get("version")
        shutil.rmtree(target, ignore_errors=True)
        os.chmod(fresh, 0o755)
        os.replace(fresh, target)
    finally:
        shutil.rmtree(fresh, ignore_errors=True)
    print("Installed the Home Kiosk integration %s (%d files, from %s) in %s. Restart Home Assistant to load it." % (version, count, tag, target))


def main():
    parser = argparse.ArgumentParser(description="Get a Home Kiosk release into Home Assistant: the APK, or the integration.")
    parser.add_argument("--dest", default="/config/homekiosk", help="folder the integration serves the APK from (default: %(default)s)")
    parser.add_argument("--integration", action="store_true", help="install custom_components/homekiosk from the release instead of fetching the APK")
    parser.add_argument("--config", default="/config", help="Home Assistant's config folder, for --integration (default: %(default)s)")
    parser.add_argument("--repo", default=REPO, help="GitHub repository (default: %(default)s)")
    parser.add_argument("--tag", help="a release tag like v1.2.3 (default: the latest release)")
    parser.add_argument("--apk", help="publish this local homekiosk-X.Y.Z.apk instead of downloading a release")
    parser.add_argument("--notes", default="", help="release notes for --apk")
    parser.add_argument("--secrets", default="/config/secrets.yaml", help="where homekiosk_github_token is looked up (default: %(default)s)")
    args = parser.parse_args()

    if args.apk:
        m = APK_NAME.match(os.path.basename(args.apk))
        if not m:
            raise SystemExit("--apk wants a file named homekiosk-X.Y.Z.apk (the version is read from the name)")
        manifest = publish(args.dest, m.group(0), m.group(1), args.notes, lambda tmp: shutil.copyfile(args.apk, tmp))
        print("Published %s to %s" % (manifest["version"], args.dest))
        return

    token = token_from(args.secrets)
    api = "https://api.github.com/repos/%s/releases/%s" % (args.repo, "tags/" + args.tag if args.tag else "latest")
    with _open(api, token, "application/vnd.github+json") as r:
        release = json.load(r)
    if args.integration:
        install_integration(args.config, args.repo, release["tag_name"], token)
        return
    asset = next((a for a in release.get("assets", []) if APK_NAME.match(a.get("name", ""))), None)
    if asset is None:
        raise SystemExit("Release %s has no homekiosk-X.Y.Z.apk (did its build fail?)" % release.get("tag_name"))
    version = APK_NAME.match(asset["name"]).group(1)

    current = read_manifest(args.dest)
    if current.get("version") == version and os.path.exists(os.path.join(args.dest, asset["name"])):
        print("Already have %s in %s" % (version, args.dest))
        return

    def download(tmp):
        with _open(asset["url"], token, "application/octet-stream") as r, open(tmp, "wb") as f:
            shutil.copyfileobj(r, f)
        if asset.get("size") and os.path.getsize(tmp) != asset["size"]:
            os.remove(tmp)
            raise SystemExit("The download of %s was cut short" % asset["name"])

    notes = (release.get("body") or "").strip() or release.get("name") or ""
    manifest = publish(args.dest, asset["name"], version, notes, download)
    print("Published %s to %s (sha256 %s)" % (manifest["version"], args.dest, manifest["sha256"]))


if __name__ == "__main__":
    try:
        main()
    except (urllib.error.URLError, OSError) as e:
        sys.exit("homekiosk_fetch: %s" % e)
