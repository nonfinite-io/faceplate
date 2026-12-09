"""What the faceplate entities share."""

from __future__ import annotations

from homeassistant.helpers.device_registry import DeviceEntryType, DeviceInfo
from homeassistant.helpers.update_coordinator import CoordinatorEntity

from .const import CONF_REPOSITORY, DOMAIN
from .coordinator import FaceplateCoordinator


class FaceplateEntity(CoordinatorEntity[FaceplateCoordinator]):
    """An entity of the faceplate updates service."""

    _attr_has_entity_name = True

    def __init__(self, coordinator: FaceplateCoordinator, key: str) -> None:
        super().__init__(coordinator)
        entry = coordinator.config_entry
        self._attr_translation_key = key
        self._attr_unique_id = f"{entry.entry_id}_{key}"
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, entry.entry_id)},
            name="faceplate updates",
            manufacturer="faceplate",
            entry_type=DeviceEntryType.SERVICE,
            configuration_url=f"https://github.com/{entry.data[CONF_REPOSITORY]}/releases",
        )
