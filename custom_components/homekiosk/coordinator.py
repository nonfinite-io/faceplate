"""Checks GitHub for a newer release and keeps www/homekiosk up to date."""

from __future__ import annotations

from datetime import timedelta
import logging
import os
from typing import Any

import aiohttp

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.update_coordinator import DataUpdateCoordinator, UpdateFailed

from .const import (
    CONF_INTERVAL_HOURS,
    CONF_REPOSITORY,
    CONF_TOKEN,
    DEFAULT_INTERVAL_HOURS,
    DOMAIN,
    WWW_FOLDER,
)
from .release import ReleaseError, download, fetch_latest, publish, read_manifest

_LOGGER = logging.getLogger(__name__)

type HomeKioskConfigEntry = ConfigEntry[HomeKioskCoordinator]


class HomeKioskCoordinator(DataUpdateCoordinator[dict[str, Any]]):
    """Data is latest.json as the tablet sees it: version, apk, sha256, notes."""

    config_entry: HomeKioskConfigEntry

    def __init__(self, hass: HomeAssistant, entry: HomeKioskConfigEntry) -> None:
        super().__init__(
            hass,
            _LOGGER,
            config_entry=entry,
            name=DOMAIN,
            update_interval=timedelta(hours=entry.data.get(CONF_INTERVAL_HOURS, DEFAULT_INTERVAL_HOURS)),
        )
        self.folder = hass.config.path("www", WWW_FOLDER)

    async def _async_update_data(self) -> dict[str, Any]:
        session = async_get_clientsession(self.hass)
        repository = self.config_entry.data[CONF_REPOSITORY]
        token = self.config_entry.data.get(CONF_TOKEN, "")
        run = self.hass.async_add_executor_job
        try:
            release = await fetch_latest(session, repository, token)
            manifest = await run(read_manifest, self.folder)
            if manifest.get("version") == release.version and manifest.get("apk") == release.apk_name:
                return manifest
            part = os.path.join(self.folder, release.apk_name + ".part")
            sha256 = await download(session, release, token, part, run)
            manifest = await run(publish, self.folder, part, release, sha256)
        except ReleaseError as err:
            raise UpdateFailed(str(err)) from err
        except (aiohttp.ClientError, TimeoutError, OSError) as err:
            raise UpdateFailed(f"Could not get the release from GitHub: {err}") from err
        _LOGGER.info("Home Kiosk %s is ready for the tablets in %s", release.version, self.folder)
        await self._tell_tablets()
        return manifest

    async def _tell_tablets(self) -> None:
        """Press every tablet's "Check for update" button, so they see the new version now and not within the hour."""
        registry = er.async_get(self.hass)
        buttons = [
            entity.entity_id
            for entity in registry.entities.values()
            if entity.platform == "mqtt"
            and entity.domain == "button"
            and entity.unique_id.startswith("homekiosk_")
            and entity.unique_id.endswith("_check_update")
            and not entity.disabled
        ]
        if buttons:
            try:
                await self.hass.services.async_call("button", "press", {"entity_id": buttons})
            except Exception:  # noqa: BLE001  a tablet that is switched off must not fail the download
                _LOGGER.debug("Could not press %s", buttons, exc_info=True)
