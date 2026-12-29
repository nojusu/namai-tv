"""Namai TV: a home screen for Android TV, set up from Home Assistant."""

from __future__ import annotations

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, ServiceCall
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers.typing import ConfigType

from .const import DOMAIN, OPT_ROWS, SERVICE_SHOW, vol
from .http import async_forget_sessions, async_register
from .hub import TvHub

type NamaiTvConfigEntry = ConfigEntry[TvHub]

CONFIG_SCHEMA = cv.config_entry_only_config_schema(DOMAIN)

_SHOW = vol.Schema(
    {
        vol.Required("message"): cv.string,
        vol.Optional("title", default=""): cv.string,
        vol.Optional("icon", default=""): cv.string,
        vol.Optional("camera"): cv.entity_domain("camera"),
        vol.Optional("duration"): vol.All(vol.Coerce(int), vol.Range(min=3, max=120)),
        vol.Optional("tv"): cv.string,
    }
)


async def async_setup(hass: HomeAssistant, config: ConfigType) -> bool:
    async def show(call: ServiceCall) -> None:
        entries = [
            e
            for e in hass.config_entries.async_loaded_entries(DOMAIN)
            if call.data.get("tv") in (None, e.entry_id)
        ]
        if not entries:
            raise ServiceValidationError("No such Namai TV, or it is not loaded")
        camera = call.data.get("camera")
        for entry in entries:
            entry.runtime_data.async_notify(
                {
                    "title": call.data["title"][:120],
                    "message": call.data["message"][:400],
                    "icon": call.data["icon"][:60],
                    "camera": camera,
                    "duration": call.data.get("duration") or (20 if camera else 8),
                }
            )

    hass.services.async_register(DOMAIN, SERVICE_SHOW, show, schema=_SHOW)
    return True


async def async_migrate_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> bool:
    if entry.version == 1 and entry.minor_version < 2:
        # 0.3.0 added a row; a saved order would otherwise hide it.
        options = dict(entry.options)
        if (rows := options.get(OPT_ROWS)) and "watch" not in rows:
            at = rows.index("apps") + 1 if "apps" in rows else 0
            options[OPT_ROWS] = [*rows[:at], "watch", *rows[at:]]
        hass.config_entries.async_update_entry(entry, options=options, minor_version=2)
    return entry.version == 1


async def async_setup_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> bool:
    async_register(hass)
    hub = TvHub(hass, entry)
    entry.runtime_data = hub
    hub.async_start()
    await hub.async_make_photo_folder()
    entry.async_on_unload(hub.async_stop)
    entry.async_on_unload(entry.add_update_listener(_async_updated))
    return True


async def _async_updated(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> None:
    """New options reach the TV right away, without a reload."""
    hub = entry.runtime_data
    await hub.async_make_photo_folder()
    hub.watch.expire()
    hub.async_start()
    hub.async_bump()


async def async_unload_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> bool:
    entry.runtime_data.async_bump()
    return True


async def async_remove_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> None:
    """A removed TV is also signed out."""
    for user in await hass.auth.async_get_users():
        async_forget_sessions(hass, user, entry.entry_id)
