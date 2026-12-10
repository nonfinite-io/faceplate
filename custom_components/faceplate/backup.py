"""Keeps the tablets' settings backups in <config>/faceplate/backups/<device>/, for a caller with an access token only.

A tablet sends its settings as JSON (without its token, passwords or PIN: it leaves those out), lists what is kept
and reads one back to restore it. Nothing here is in www; like the update files, every request needs a login.
"""

from __future__ import annotations

from datetime import datetime, timezone
import json
import os
import re
import shutil
from typing import Any

from aiohttp import web

from homeassistant.components.http import HomeAssistantView
from homeassistant.helpers.dispatcher import async_dispatcher_send

from .const import API_PATH, BACKUP_FOLDER, BACKUPS_KEPT, DOMAIN, MAX_BACKUP_BYTES, SIGNAL_BACKUPS

DEVICE = re.compile(r"[a-z0-9_-]{1,64}")
NAME = re.compile(r"\d{8}-\d{6}(-\d+)?\.json")
APP = "faceplate"
# What backups were marked with while the app was called Home Kiosk.
LEGACY_APP = "homekiosk"


def _parse(body: bytes) -> dict[str, Any]:
    """The backup as a dict; ValueError when it isn't one of ours."""
    data = json.loads(body.decode("utf-8"))
    if not isinstance(data, dict) or data.get("app") not in (APP, LEGACY_APP) or not isinstance(data.get("settings"), dict):
        raise ValueError("not a faceplate settings backup")
    return data


def _save(folder: str, device: str, body: bytes, now: datetime) -> str:
    """Writes the backup under a name made of the time (UTC), then drops all but the newest BACKUPS_KEPT."""
    target = os.path.join(folder, device)
    os.makedirs(target, exist_ok=True)
    stamp = now.strftime("%Y%m%d-%H%M%S")
    name, n = f"{stamp}.json", 1
    while os.path.exists(os.path.join(target, name)):  # two in one second
        n += 1
        name = f"{stamp}-{n}.json"
    temp = os.path.join(target, name + ".part")
    with open(temp, "wb") as file:
        file.write(body)
    os.replace(temp, os.path.join(target, name))
    for old in sorted(f for f in os.listdir(target) if NAME.fullmatch(f))[:-BACKUPS_KEPT]:
        os.remove(os.path.join(target, old))
    return name


def adopt_legacy_backups(legacy_folder: str, folder: str) -> int:
    """Copies the backups the Home Kiosk integration kept, once: only while this one has none of its own.

    The old files are read, never moved or removed, so the old integration and a tablet still on it carry on.
    Returns how many backups were copied.
    """
    source, target = os.path.join(legacy_folder, BACKUP_FOLDER), os.path.join(folder, BACKUP_FOLDER)
    if not os.path.isdir(source) or os.path.exists(target):
        return 0
    copied = 0
    for device in sorted(os.listdir(source)):
        if not DEVICE.fullmatch(device) or not os.path.isdir(os.path.join(source, device)):
            continue
        names = [name for name in os.listdir(os.path.join(source, device)) if NAME.fullmatch(name)]
        if not names:
            continue
        os.makedirs(os.path.join(target, device), exist_ok=True)
        for name in names:
            shutil.copy2(os.path.join(source, device, name), os.path.join(target, device, name))
            copied += 1
    return copied


def delete_backup(folder: str, device: str, name: str) -> bool:
    """Removes one backup, and the tablet's folder with its last one. False when there is no such backup."""
    if not DEVICE.fullmatch(device) or not NAME.fullmatch(name):
        return False
    target = os.path.join(folder, device)
    try:
        os.remove(os.path.join(target, name))
    except FileNotFoundError:
        return False
    try:
        os.rmdir(target)  # only succeeds when nothing is left in it
    except OSError:
        pass
    return True


def _text(value: Any) -> str:
    return value[:100] if isinstance(value, str) else ""


def list_backups(folder: str) -> list[dict[str, Any]]:
    """Every kept backup of every tablet, newest first."""
    found: list[dict[str, Any]] = []
    if not os.path.isdir(folder):
        return found
    for device in os.listdir(folder):
        target = os.path.join(folder, device)
        if not DEVICE.fullmatch(device) or not os.path.isdir(target):
            continue
        for name in os.listdir(target):
            if not NAME.fullmatch(name):
                continue
            path = os.path.join(target, name)
            try:
                with open(path, "rb") as file:
                    data = _parse(file.read(MAX_BACKUP_BYTES + 1))
            except (OSError, ValueError):
                continue
            created = datetime.strptime(name[:15], "%Y%m%d-%H%M%S").replace(tzinfo=timezone.utc)
            found.append(
                {
                    "device": device,
                    "name": name,
                    "created": created.isoformat(),
                    "device_name": _text(data.get("device_name")),
                    "app_version": _text(data.get("app_version")),
                    "automatic": data.get("automatic") is True,
                }
            )
    found.sort(key=lambda b: (b["created"], b["name"]), reverse=True)
    return found


class BackupListView(HomeAssistantView):
    """GET /api/faceplate/backups: what is kept, of every tablet (a replacement tablet restores its predecessor's)."""

    url = API_PATH + "/backups"
    name = f"api:{DOMAIN}:backups"
    requires_auth = True

    def __init__(self, folder: str) -> None:
        self._folder = os.path.join(folder, BACKUP_FOLDER)

    async def get(self, request: web.Request) -> web.Response:
        hass = request.app["hass"]
        return self.json({"backups": await hass.async_add_executor_job(list_backups, self._folder)})


class BackupSaveView(HomeAssistantView):
    """POST /api/faceplate/backups/<device>: keep this tablet's settings."""

    url = API_PATH + "/backups/{device}"
    name = f"api:{DOMAIN}:backup_save"
    requires_auth = True

    def __init__(self, folder: str) -> None:
        self._folder = os.path.join(folder, BACKUP_FOLDER)

    async def post(self, request: web.Request, device: str) -> web.Response:
        if not DEVICE.fullmatch(device):
            raise web.HTTPNotFound
        if (request.content_length or 0) > MAX_BACKUP_BYTES:
            raise web.HTTPRequestEntityTooLarge(max_size=MAX_BACKUP_BYTES, actual_size=request.content_length or 0)
        body = await request.content.read(MAX_BACKUP_BYTES + 1)
        if len(body) > MAX_BACKUP_BYTES:
            raise web.HTTPRequestEntityTooLarge(max_size=MAX_BACKUP_BYTES, actual_size=len(body))
        try:
            _parse(body)
        except (ValueError, UnicodeDecodeError):
            return self.json_message("Not a faceplate settings backup", 400)
        hass = request.app["hass"]
        name = await hass.async_add_executor_job(_save, self._folder, device, body, datetime.now(timezone.utc))
        async_dispatcher_send(hass, SIGNAL_BACKUPS)
        return self.json({"name": name})


class BackupFileView(HomeAssistantView):
    """/api/faceplate/backups/<device>/<name>: GET one backup to restore it, DELETE to remove it."""

    url = API_PATH + "/backups/{device}/{name}"
    name = f"api:{DOMAIN}:backup_file"
    requires_auth = True

    def __init__(self, folder: str) -> None:
        self._folder = os.path.join(folder, BACKUP_FOLDER)

    async def get(self, request: web.Request, device: str, name: str) -> web.StreamResponse:
        """Only names this integration gives out, so neither part can lead anywhere else."""
        if not DEVICE.fullmatch(device) or not NAME.fullmatch(name):
            raise web.HTTPNotFound
        path = os.path.join(self._folder, device, name)
        hass = request.app["hass"]
        if not await hass.async_add_executor_job(os.path.isfile, path):
            raise web.HTTPNotFound
        return web.FileResponse(path, headers={"Cache-Control": "no-store"})

    async def delete(self, request: web.Request, device: str, name: str) -> web.Response:
        hass = request.app["hass"]
        if not await hass.async_add_executor_job(delete_backup, self._folder, device, name):
            raise web.HTTPNotFound
        async_dispatcher_send(hass, SIGNAL_BACKUPS)
        return self.json({"deleted": name})
