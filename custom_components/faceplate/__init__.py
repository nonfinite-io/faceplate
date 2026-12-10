"""faceplate: keeps the newest app release and the tablets' settings backups in Home Assistant; a tablet has to log in for either."""

from __future__ import annotations

import logging
import os

import voluptuous as vol

from homeassistant.const import Platform
from homeassistant.core import HomeAssistant, ServiceCall
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers.dispatcher import async_dispatcher_send

from .backup import DEVICE, NAME, BackupFileView, BackupListView, BackupSaveView, adopt_legacy_backups, delete_backup
from .const import ATTR_DEVICE_ID, ATTR_NAME, BACKUP_FOLDER, DOMAIN, LEGACY_STORE_FOLDER, SERVICE_DELETE_BACKUP, SIGNAL_BACKUPS
from .coordinator import FaceplateConfigEntry, FaceplateCoordinator
from .http import UpdateFileView

_LOGGER = logging.getLogger(__name__)

PLATFORMS = [Platform.BUTTON, Platform.SELECT, Platform.SENSOR]

DELETE_BACKUP_SCHEMA = vol.Schema({vol.Required(ATTR_DEVICE_ID): cv.string, vol.Required(ATTR_NAME): cv.string})


async def async_setup_entry(hass: HomeAssistant, entry: FaceplateConfigEntry) -> bool:
    """Set up from the config entry."""
    coordinator = FaceplateCoordinator(hass, entry)
    await hass.async_add_executor_job(lambda: os.makedirs(coordinator.folder, exist_ok=True))
    copied = await hass.async_add_executor_job(adopt_legacy_backups, hass.config.path(LEGACY_STORE_FOLDER), coordinator.folder)
    if copied:
        _LOGGER.info("Copied %d settings backups from the Home Kiosk integration; the originals are untouched", copied)
    if DOMAIN not in hass.data:  # a view stays registered for as long as Home Assistant runs
        hass.data[DOMAIN] = True
        # The backup list first: its address would also fit the update files' /api/faceplate/<file>.
        for view in (BackupListView, BackupSaveView, BackupFileView, UpdateFileView):
            hass.http.register_view(view(coordinator.folder))
        _register_services(hass, os.path.join(coordinator.folder, BACKUP_FOLDER))

    await coordinator.async_config_entry_first_refresh()
    entry.runtime_data = coordinator
    entry.async_on_unload(entry.add_update_listener(_reload))
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    return True


async def async_unload_entry(hass: HomeAssistant, entry: FaceplateConfigEntry) -> bool:
    """Unload the entities; the files stay so the tablets keep what they were offered."""
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)


async def _reload(hass: HomeAssistant, entry: FaceplateConfigEntry) -> None:
    await hass.config_entries.async_reload(entry.entry_id)


def _register_services(hass: HomeAssistant, folder: str) -> None:
    """faceplate.delete_backup: remove one settings backup, named as the backup list and the sensors name it."""

    async def delete(call: ServiceCall) -> None:
        device, name = call.data[ATTR_DEVICE_ID].strip(), call.data[ATTR_NAME].strip()
        if not DEVICE.fullmatch(device) or not NAME.fullmatch(name):
            raise ServiceValidationError("device_id is a tablet's device id and name a backup's file name, like 20261127-031500.json")
        if not await hass.async_add_executor_job(delete_backup, folder, device, name):
            raise ServiceValidationError(f"There is no backup {name} of {device}")
        async_dispatcher_send(hass, SIGNAL_BACKUPS)

    hass.services.async_register(DOMAIN, SERVICE_DELETE_BACKUP, delete, schema=DELETE_BACKUP_SCHEMA)
