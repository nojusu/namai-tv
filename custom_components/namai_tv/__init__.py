"""Namai TV: a home screen for Android TV, set up from Home Assistant."""

from __future__ import annotations

from pathlib import Path

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant, ServiceCall
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers.typing import ConfigType
from homeassistant.loader import async_get_integration

from .const import APP_FILE, APP_VERSION_FILE, DOMAIN, OPT_ROWS, SERVICE_SHOW, vol
from .http import async_forget_sessions, async_register
from .hub import TvHub
from .releases import Releases

type NamaiTvConfigEntry = ConfigEntry[TvHub]

PLATFORMS = [Platform.UPDATE]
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


def _bundled() -> tuple[str, bytes] | None:
    """The app that came with the integration, in releases only."""
    folder = Path(__file__).parent
    try:
        version = (folder / APP_VERSION_FILE).read_text().strip()
        return version, (folder / APP_FILE).read_bytes()
    except OSError:
        return None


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
    if entry.version == 1 and entry.minor_version < 3:
        # 0.3.0 had a Jellyfin row. Left in the saved order, it would make the form invalid.
        options = {k: v for k, v in entry.options.items() if k != "jellyfin_user"}
        if rows := options.get(OPT_ROWS):
            options[OPT_ROWS] = [r for r in rows if r != "watch"]
        hass.config_entries.async_update_entry(entry, options=options, minor_version=3)
    return entry.version == 1


async def async_setup_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> bool:
    async_register(hass)
    hub = TvHub(hass, entry)
    entry.runtime_data = hub
    hub.bundled = await hass.async_add_executor_job(_bundled)
    hub.releases = Releases(hass, entry, str((await async_get_integration(hass, DOMAIN)).version))
    hub.async_start()
    await hub.async_make_photo_folder()
    entry.async_on_unload(hub.async_stop)
    entry.async_on_unload(entry.add_update_listener(_async_updated))
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    # Not waited for: everything else works without the internet.
    entry.async_create_background_task(hass, hub.releases.async_refresh(), "namai_tv releases")
    return True


async def _async_updated(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> None:
    """New options reach the TV right away, without a reload."""
    hub = entry.runtime_data
    await hub.async_make_photo_folder()
    hub.async_start()
    hub.async_bump()
    hub.async_poke()


async def async_unload_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> bool:
    entry.runtime_data.async_bump()
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)


async def async_remove_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> None:
    """A removed TV is also signed out."""
    for user in await hass.auth.async_get_users():
        async_forget_sessions(hass, user, entry.entry_id)
