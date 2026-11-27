"""Home Kiosk: keeps the newest app release in Home Assistant and hands it to the tablets, which have to log in for it."""

from __future__ import annotations

import os

from homeassistant.const import Platform
from homeassistant.core import HomeAssistant

from .const import DOMAIN
from .coordinator import HomeKioskConfigEntry, HomeKioskCoordinator
from .http import UpdateFileView

PLATFORMS = [Platform.BUTTON, Platform.SENSOR]


async def async_setup_entry(hass: HomeAssistant, entry: HomeKioskConfigEntry) -> bool:
    """Set up from the config entry."""
    coordinator = HomeKioskCoordinator(hass, entry)
    await hass.async_add_executor_job(lambda: os.makedirs(coordinator.folder, exist_ok=True))
    if DOMAIN not in hass.data:  # a view stays registered for as long as Home Assistant runs
        hass.data[DOMAIN] = True
        hass.http.register_view(UpdateFileView(coordinator.folder))

    await coordinator.async_config_entry_first_refresh()
    entry.runtime_data = coordinator
    entry.async_on_unload(entry.add_update_listener(_reload))
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    return True


async def async_unload_entry(hass: HomeAssistant, entry: HomeKioskConfigEntry) -> bool:
    """Unload the entities; the files stay so the tablets keep what they were offered."""
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)


async def _reload(hass: HomeAssistant, entry: HomeKioskConfigEntry) -> None:
    await hass.config_entries.async_reload(entry.entry_id)
