"""Check GitHub now instead of at the next interval, and delete the settings backup picked in the select."""

from __future__ import annotations

import os

from homeassistant.components.button import ButtonEntity
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .backup import delete_backup
from .const import BACKUP_FOLDER, SIGNAL_BACKUPS
from .coordinator import HomeKioskConfigEntry
from .entity import HomeKioskEntity


async def async_setup_entry(
    hass: HomeAssistant, entry: HomeKioskConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    """Add the buttons."""
    async_add_entities([CheckNow(entry.runtime_data, "check_now"), DeleteChosenBackup(entry.runtime_data, "delete_backup")])


class CheckNow(HomeKioskEntity, ButtonEntity):
    """Looks for a new release and downloads it."""

    @property
    def available(self) -> bool:
        return True  # the button is how a failed check gets retried

    async def async_press(self) -> None:
        await self.coordinator.async_refresh()
        if not self.coordinator.last_update_success:
            raise HomeAssistantError(str(self.coordinator.last_exception or "The check failed"))


class DeleteChosenBackup(HomeKioskEntity, ButtonEntity):
    """Removes the backup picked in the Settings backup select."""

    @property
    def available(self) -> bool:
        return True  # the backups don't depend on GitHub answering

    async def async_press(self) -> None:
        chosen = self.coordinator.chosen_backup
        if chosen is None:
            raise HomeAssistantError("Pick a backup in Settings backup first")
        folder = os.path.join(self.coordinator.folder, BACKUP_FOLDER)
        deleted = await self.hass.async_add_executor_job(delete_backup, folder, *chosen)
        self.coordinator.chosen_backup = None
        async_dispatcher_send(self.hass, SIGNAL_BACKUPS)
        if not deleted:
            raise HomeAssistantError("That backup is already gone")
