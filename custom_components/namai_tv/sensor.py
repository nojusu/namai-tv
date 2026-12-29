"""Which app is on the TV."""

from __future__ import annotations

from typing import Any

from homeassistant.components.sensor import SensorEntity
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import NamaiTvConfigEntry
from .const import DOMAIN


async def async_setup_entry(
    hass: HomeAssistant,
    entry: NamaiTvConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    async_add_entities([OpenApp(entry)])


class OpenApp(SensorEntity):
    """Unknown while the screen is off."""

    _attr_has_entity_name = True
    _attr_should_poll = False
    _attr_translation_key = "open_app"
    _attr_icon = "mdi:television-play"

    def __init__(self, entry: NamaiTvConfigEntry) -> None:
        self._hub = entry.runtime_data
        self._attr_unique_id = f"{entry.entry_id}_open_app"
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, entry.entry_id)}, name=entry.title, manufacturer="Namai TV"
        )

    async def async_added_to_hass(self) -> None:
        @callback
        def changed() -> None:
            self.async_write_ha_state()

        self._hub.foreground_listeners.append(changed)
        self.async_on_remove(lambda: self._hub.foreground_listeners.remove(changed))

    @property
    def native_value(self) -> str | None:
        return self._hub.foreground_name

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {"package": self._hub.foreground or None}
