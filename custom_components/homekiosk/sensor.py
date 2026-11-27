"""The version waiting in Home Assistant for the tablets."""

from __future__ import annotations

from typing import Any

from homeassistant.components.sensor import SensorEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import HomeKioskConfigEntry
from .entity import HomeKioskEntity


async def async_setup_entry(
    hass: HomeAssistant, entry: HomeKioskConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    """Add the sensor."""
    async_add_entities([DownloadedVersion(entry.runtime_data, "downloaded_version")])


class DownloadedVersion(HomeKioskEntity, SensorEntity):
    """The newest release, as offered to the tablets."""

    @property
    def native_value(self) -> str | None:
        return self.coordinator.data.get("version")

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        data = self.coordinator.data
        return {"file": data.get("apk"), "sha256": data.get("sha256")}
