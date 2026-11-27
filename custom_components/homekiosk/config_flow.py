"""Set up Home Kiosk updates: which repository, an optional token, how often to look."""

from __future__ import annotations

from typing import Any

import aiohttp
import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.selector import (
    NumberSelector,
    NumberSelectorConfig,
    NumberSelectorMode,
    TextSelector,
    TextSelectorConfig,
    TextSelectorType,
)

from .const import (
    CONF_INTERVAL_HOURS,
    CONF_REPOSITORY,
    CONF_TOKEN,
    DEFAULT_INTERVAL_HOURS,
    DEFAULT_REPOSITORY,
    DOMAIN,
)
from .release import REPOSITORY, AuthError, NoApkError, NotFoundError, ReleaseError, fetch_latest

SCHEMA = vol.Schema(
    {
        vol.Required(CONF_REPOSITORY): TextSelector(),
        vol.Optional(CONF_TOKEN): TextSelector(TextSelectorConfig(type=TextSelectorType.PASSWORD)),
        vol.Required(CONF_INTERVAL_HOURS): NumberSelector(
            NumberSelectorConfig(min=1, max=168, step=1, mode=NumberSelectorMode.BOX, unit_of_measurement="h")
        ),
    }
)
DEFAULTS = {CONF_REPOSITORY: DEFAULT_REPOSITORY, CONF_INTERVAL_HOURS: DEFAULT_INTERVAL_HOURS}


def _clean(user_input: dict[str, Any]) -> dict[str, Any]:
    return {
        CONF_REPOSITORY: user_input[CONF_REPOSITORY].strip().removeprefix("https://github.com/").strip("/"),
        CONF_TOKEN: (user_input.get(CONF_TOKEN) or "").strip(),
        CONF_INTERVAL_HOURS: int(user_input[CONF_INTERVAL_HOURS]),
    }


async def _problem(hass: HomeAssistant, data: dict[str, Any]) -> str | None:
    """Try the settings against GitHub; the key of the error to show, or None."""
    if not REPOSITORY.match(data[CONF_REPOSITORY]):
        return "invalid_repository"
    try:
        await fetch_latest(async_get_clientsession(hass), data[CONF_REPOSITORY], data[CONF_TOKEN])
    except AuthError:
        return "invalid_auth"
    except NotFoundError:
        return "not_found_token" if data[CONF_TOKEN] else "not_found"
    except NoApkError:
        return "no_apk"
    except (ReleaseError, aiohttp.ClientError, TimeoutError):
        return "cannot_connect"
    return None


class HomeKioskConfigFlow(ConfigFlow, domain=DOMAIN):
    """The first setup."""

    VERSION = 1

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            data = _clean(user_input)
            problem = await _problem(self.hass, data)
            if problem is None:
                return self.async_create_entry(title="Home Kiosk updates", data=data)
            errors["base"] = problem
        return self.async_show_form(
            step_id="user",
            data_schema=self.add_suggested_values_to_schema(SCHEMA, user_input or DEFAULTS),
            errors=errors,
        )

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return HomeKioskOptionsFlow()


class HomeKioskOptionsFlow(OptionsFlow):
    """Change the repository, token or interval later (Configure)."""

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            data = _clean(user_input)
            problem = await _problem(self.hass, data)
            if problem is None:
                self.hass.config_entries.async_update_entry(self.config_entry, data=data)
                return self.async_create_entry(data={})
            errors["base"] = problem
        return self.async_show_form(
            step_id="init",
            data_schema=self.add_suggested_values_to_schema(SCHEMA, user_input or self.config_entry.data),
            errors=errors,
        )
