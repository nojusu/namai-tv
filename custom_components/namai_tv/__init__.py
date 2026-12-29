"""Namai TV: a home screen for Android TV, set up from Home Assistant."""

from __future__ import annotations

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant

from .http import async_forget_sessions, async_register
from .hub import TvHub

type NamaiTvConfigEntry = ConfigEntry[TvHub]


async def async_setup_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> bool:
    async_register(hass)
    hub = TvHub(hass, entry)
    entry.runtime_data = hub
    hub.async_start()
    entry.async_on_unload(hub.async_stop)
    entry.async_on_unload(entry.add_update_listener(_async_updated))
    return True


async def _async_updated(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> None:
    """New options reach the TV right away, without a reload."""
    entry.runtime_data.async_start()
    entry.runtime_data.async_bump()


async def async_unload_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> bool:
    entry.runtime_data.async_bump()
    return True


async def async_remove_entry(hass: HomeAssistant, entry: NamaiTvConfigEntry) -> None:
    """A removed TV is also signed out."""
    for user in await hass.auth.async_get_users():
        async_forget_sessions(hass, user, entry.entry_id)
