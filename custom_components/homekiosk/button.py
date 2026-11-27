"""Check GitHub now instead of at the next interval."""

from __future__ import annotations

from homeassistant.components.button import ButtonEntity
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import HomeKioskConfigEntry
from .entity import HomeKioskEntity


async def async_setup_entry(
    hass: HomeAssistant, entry: HomeKioskConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    """Add the button."""
    async_add_entities([CheckNow(entry.runtime_data, "check_now")])


class CheckNow(HomeKioskEntity, ButtonEntity):
    """Looks for a new release and downloads it."""

    @property
    def available(self) -> bool:
        return True  # the button is how a failed check gets retried

    async def async_press(self) -> None:
        await self.coordinator.async_refresh()
        if not self.coordinator.last_update_success:
            raise HomeAssistantError(str(self.coordinator.last_exception or "The check failed"))
