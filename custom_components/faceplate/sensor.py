"""The version waiting in Home Assistant for the tablets, and the settings backups the tablets have sent."""

from __future__ import annotations

from datetime import datetime
import os
from typing import Any

from homeassistant.components.sensor import SensorDeviceClass, SensorEntity
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .backup import list_backups
from .const import BACKUP_FOLDER, SIGNAL_BACKUPS
from .coordinator import FaceplateConfigEntry, FaceplateCoordinator
from .entity import FaceplateEntity


async def async_setup_entry(
    hass: HomeAssistant, entry: FaceplateConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    """Add the sensors."""
    coordinator = entry.runtime_data
    async_add_entities(
        [
            DownloadedVersion(coordinator, "downloaded_version"),
            LastBackup(coordinator, "last_backup"),
            BackupCount(coordinator, "backup_count"),
        ]
    )


class DownloadedVersion(FaceplateEntity, SensorEntity):
    """The newest release, as offered to the tablets."""

    @property
    def native_value(self) -> str | None:
        return self.coordinator.data.get("version")

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        data = self.coordinator.data
        return {"file": data.get("apk"), "sha256": data.get("sha256")}


class BackupSensor(FaceplateEntity, SensorEntity):
    """Reads the backup folder when Home Assistant starts and whenever a tablet stores a backup."""

    def __init__(self, coordinator: FaceplateCoordinator, key: str) -> None:
        super().__init__(coordinator, key)
        self._folder = os.path.join(coordinator.folder, BACKUP_FOLDER)
        self._backups: list[dict[str, Any]] = []

    @property
    def available(self) -> bool:
        return True  # the backups don't depend on GitHub answering

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_BACKUPS, self._changed))
        await self._read()

    @callback
    def _changed(self) -> None:
        self.hass.async_create_task(self._read())

    async def _read(self) -> None:
        self._backups = await self.hass.async_add_executor_job(list_backups, self._folder)
        self.async_write_ha_state()

    @callback
    def _handle_coordinator_update(self) -> None:
        """A release check changes nothing here."""


class LastBackup(BackupSensor):
    """When a tablet last stored its settings, and which one."""

    _attr_device_class = SensorDeviceClass.TIMESTAMP

    @property
    def native_value(self) -> datetime | None:
        return datetime.fromisoformat(self._backups[0]["created"]) if self._backups else None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        if not self._backups:
            return {}
        newest = self._backups[0]
        return {
            "tablet": newest["device_name"] or newest["device"],
            "device_id": newest["device"],
            "file": newest["name"],
            "app_version": newest["app_version"],
            "automatic": newest["automatic"],
        }


class BackupCount(BackupSensor):
    """How many backups are kept, in all and for each tablet."""

    _attr_native_unit_of_measurement = "backups"

    @property
    def native_value(self) -> int:
        return len(self._backups)

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        tablets: dict[str, int] = {}
        for backup in self._backups:
            tablets[backup["device"]] = tablets.get(backup["device"], 0) + 1
        return {"tablets": tablets}
