"""Home Kiosk: keeps the newest app release in Home Assistant's www folder, where the tablets get their updates."""

from __future__ import annotations

import os

from homeassistant.components.http import StaticPathConfig
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant

from .coordinator import HomeKioskConfigEntry, HomeKioskCoordinator

PLATFORMS = [Platform.BUTTON, Platform.SENSOR]


async def async_setup_entry(hass: HomeAssistant, entry: HomeKioskConfigEntry) -> bool:
    """Set up from the config entry."""
    coordinator = HomeKioskCoordinator(hass, entry)
    www = hass.config.path("www")
    had_www = await hass.async_add_executor_job(os.path.isdir, www)
    await hass.async_add_executor_job(lambda: os.makedirs(coordinator.folder, exist_ok=True))
    if not had_www:
        # Home Assistant only serves /local/ when www existed as it started; do what it would have done.
        await hass.http.async_register_static_paths([StaticPathConfig("/local", www, False)])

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
