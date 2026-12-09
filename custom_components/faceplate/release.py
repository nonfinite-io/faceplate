"""GitHub releases and the folder the tablets are served from: no Home Assistant imports, so it is easy to test."""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import os
import re
from typing import Any

import aiohttp

from .const import MANIFEST_NAME

API = "https://api.github.com"
APK_NAME = re.compile(r"^faceplate-(\d+\.\d+\.\d+)\.apk$")
REPOSITORY = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
USER_AGENT = "faceplate-homeassistant"
CHUNK = 1 << 20


class ReleaseError(Exception):
    """A release could not be read or downloaded."""


class AuthError(ReleaseError):
    """GitHub refused the token, or wants one."""


class NotFoundError(ReleaseError):
    """No such repository or release (GitHub also says this for a private repository without a token)."""


class NoApkError(ReleaseError):
    """The release has no faceplate-X.Y.Z.apk."""


@dataclass(frozen=True)
class Release:
    """The newest release and its APK."""

    tag: str
    version: str
    apk_name: str
    asset_url: str
    size: int
    sha256: str | None
    notes: str


def parse_release(data: dict[str, Any]) -> Release:
    """Pick the APK out of GitHub's description of a release."""
    for asset in data.get("assets") or []:
        match = APK_NAME.match(asset.get("name") or "")
        if match:
            digest = asset.get("digest") or ""
            return Release(
                tag=data.get("tag_name") or "",
                version=match.group(1),
                apk_name=match.group(0),
                asset_url=asset["url"],
                size=int(asset.get("size") or 0),
                sha256=digest[7:].lower() if digest.startswith("sha256:") else None,
                notes=(data.get("body") or "").strip() or data.get("name") or "",
            )
    raise NoApkError(f"Release {data.get('tag_name')} has no faceplate-X.Y.Z.apk")


def _headers(token: str, accept: str) -> dict[str, str]:
    headers = {"Accept": accept, "User-Agent": USER_AGENT, "X-GitHub-Api-Version": "2022-11-28"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    return headers


def _check(response: aiohttp.ClientResponse, token: str) -> None:
    status = response.status
    if status < 400:
        return
    if status == 401:
        raise AuthError("GitHub did not accept the token")
    if status == 403:
        if response.headers.get("X-RateLimit-Remaining") == "0":
            raise ReleaseError("GitHub's hourly request limit is used up; a token raises it")
        raise AuthError("GitHub refused the request (does the token allow reading this repository?)")
    if status == 404:
        raise NotFoundError(
            "No release found" + ("" if token else "; a private repository needs a token")
        )
    raise ReleaseError(f"GitHub answered {status}")


async def fetch_latest(session: aiohttp.ClientSession, repository: str, token: str) -> Release:
    """Ask GitHub for the newest release."""
    url = f"{API}/repos/{repository}/releases/latest"
    timeout = aiohttp.ClientTimeout(total=30)
    async with session.get(url, headers=_headers(token, "application/vnd.github+json"), timeout=timeout) as response:
        _check(response, token)
        return parse_release(await response.json())


async def download(session: aiohttp.ClientSession, release: Release, token: str, path: str, run) -> str:
    """Download the APK to path and return its SHA-256. `run(func, *args)` does the blocking file work."""
    timeout = aiohttp.ClientTimeout(total=900)
    headers = _headers(token, "application/octet-stream")
    # GitHub answers with a redirect to its file store, which must not be sent the token.
    async with session.get(release.asset_url, headers=headers, timeout=timeout, allow_redirects=False) as response:
        if response.status in (301, 302, 303, 307, 308) and response.headers.get("Location"):
            location = response.headers["Location"]
            async with session.get(location, headers={"User-Agent": USER_AGENT}, timeout=timeout) as redirected:
                _check(redirected, token)
                digest = await _save(redirected, path, run)
        else:
            _check(response, token)
            digest = await _save(response, path, run)
    size = await run(os.path.getsize, path)
    if (release.size and size != release.size) or (release.sha256 and digest != release.sha256):
        await run(os.remove, path)
        raise ReleaseError(f"The download of {release.apk_name} was cut short or damaged")
    return digest


async def _save(response: aiohttp.ClientResponse, path: str, run) -> str:
    digest = hashlib.sha256()

    def write(file, chunk: bytes) -> None:
        digest.update(chunk)
        file.write(chunk)

    file = await run(open, path, "wb")
    try:
        async for chunk in response.content.iter_chunked(CHUNK):
            await run(write, file, chunk)
    finally:
        await run(file.close)
    return digest.hexdigest()


def read_manifest(folder: str) -> dict[str, Any]:
    """What the folder offers the tablet now: latest.json, or {} when there is none or its APK is gone."""
    try:
        with open(os.path.join(folder, MANIFEST_NAME), encoding="utf-8") as file:
            manifest = json.load(file)
    except (OSError, ValueError):
        return {}
    if not isinstance(manifest, dict) or not APK_NAME.match(str(manifest.get("apk"))):
        return {}
    if not os.path.exists(os.path.join(folder, manifest["apk"])):
        return {}
    return manifest


def publish(folder: str, downloaded: str, release: Release, sha256: str) -> dict[str, Any]:
    """Move the APK in first and write latest.json last, so the tablet never sees half an update."""
    os.replace(downloaded, os.path.join(folder, release.apk_name))
    manifest = {"version": release.version, "apk": release.apk_name, "sha256": sha256, "notes": release.notes}
    part = os.path.join(folder, MANIFEST_NAME + ".part")
    with open(part, "w", encoding="utf-8") as file:
        json.dump(manifest, file, indent=2)
        file.write("\n")
    os.replace(part, os.path.join(folder, MANIFEST_NAME))
    for name in os.listdir(folder):  # older versions aren't needed any more
        if APK_NAME.match(name) and name != release.apk_name:
            os.remove(os.path.join(folder, name))
    return manifest


def version_tuple(version: Any) -> tuple[int, int, int] | None:
    """`1.2.3` as numbers, None for anything else."""
    match = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)", str(version).strip())
    return (int(match[1]), int(match[2]), int(match[3])) if match else None


def remove_public_copy(folder: str) -> bool:
    """Delete what earlier versions put in www (latest.json, APKs, half downloads) and the folder if that empties it."""
    if not os.path.isdir(folder):
        return False
    removed = False
    for name in os.listdir(folder):
        if name == MANIFEST_NAME or APK_NAME.match(name) or name.endswith(".part"):
            os.remove(os.path.join(folder, name))
            removed = True
    try:
        os.rmdir(folder)
    except OSError:  # something else lives there; not ours to delete
        pass
    return removed
