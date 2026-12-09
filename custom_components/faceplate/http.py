"""Hands latest.json and the APK to the tablets: /api/faceplate/<file>, for a caller with an access token only."""

from __future__ import annotations

import os

from aiohttp import web

from homeassistant.components.http import HomeAssistantView

from .const import API_PATH, DOMAIN, MANIFEST_NAME
from .release import APK_NAME


class UpdateFileView(HomeAssistantView):
    """Unlike www (/local/), this asks for a login: the tablet sends its long-lived access token."""

    url = API_PATH + "/{name}"
    name = f"api:{DOMAIN}:file"
    requires_auth = True

    def __init__(self, folder: str) -> None:
        self._folder = folder

    async def get(self, request: web.Request, name: str) -> web.StreamResponse:
        """Only the two kinds of file the integration writes, so a name can't lead anywhere else."""
        if name != MANIFEST_NAME and not APK_NAME.match(name):
            raise web.HTTPNotFound
        path = os.path.join(self._folder, name)
        hass = request.app["hass"]
        if not await hass.async_add_executor_job(os.path.isfile, path):
            raise web.HTTPNotFound
        return web.FileResponse(path, headers={"Cache-Control": "no-store"})
