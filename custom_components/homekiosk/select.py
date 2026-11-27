"""Pick one of the kept settings backups; the Delete button next to it removes the one picked."""

from __future__ import annotations

from datetime import datetime
import os
from typing import Any

from homeassistant.components.select import SelectEntity
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.util import dt as dt_util

from .backup import list_backups
from .const import BACKUP_FOLDER, SIGNAL_BACKUPS
from .coordinator import HomeKioskConfigEntry, HomeKioskCoordinator
from .entity import HomeKioskEntity


async def async_setup_entry(
    hass: HomeAssistant, entry: HomeKioskConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    """Add the select."""
    async_add_entities([BackupChoice(entry.runtime_data, "backup_choice")])


def label(backup: dict[str, Any]) -> str:
    """Time in Home Assistant's time zone and the tablet: 2026-11-26 22:15:00 · Kitchen tablet (· automatic)."""
    when = dt_util.as_local(datetime.fromisoformat(backup["created"])).strftime("%Y-%m-%d %H:%M:%S")
    text = f"{when} · {backup['device_name'] or backup['device']}"
    return text + " · automatic" if backup["automatic"] else text


class BackupChoice(HomeKioskEntity, SelectEntity):
    """The kept backups, newest first. Nothing is picked until someone picks, so Delete can't hit one by accident."""

    def __init__(self, coordinator: HomeKioskCoordinator, key: str) -> None:
        super().__init__(coordinator, key)
        self._folder = os.path.join(coordinator.folder, BACKUP_FOLDER)
        self._by_label: dict[str, tuple[str, str]] = {}
        self._attr_options = []
        self._attr_current_option = None

    @property
    def available(self) -> bool:
        return True  # the backups don't depend on GitHub answering

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        chosen = self.coordinator.chosen_backup
        return {"device_id": chosen[0], "file": chosen[1]} if chosen else {}

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_BACKUPS, self._changed))
        await self._read()

    @callback
    def _changed(self) -> None:
        self.hass.async_create_task(self._read())

    async def _read(self) -> None:
        by_label: dict[str, tuple[str, str]] = {}
        for backup in await self.hass.async_add_executor_job(list_backups, self._folder):
            text = label(backup)
            if text in by_label:  # two in one second
                text = f"{text} · {backup['name']}"
            by_label[text] = (backup["device"], backup["name"])
        self._by_label = by_label
        self._attr_options = list(by_label)
        # The pick stays while that backup exists, also when the list around it changes.
        chosen = self.coordinator.chosen_backup
        self._attr_current_option = next((text for text, key in by_label.items() if key == chosen), None)
        if self._attr_current_option is None:
            self.coordinator.chosen_backup = None
        self.async_write_ha_state()

    async def async_select_option(self, option: str) -> None:
        self.coordinator.chosen_backup = self._by_label[option]
        self._attr_current_option = option
        self.async_write_ha_state()

    @callback
    def _handle_coordinator_update(self) -> None:
        """A release check changes nothing here."""
