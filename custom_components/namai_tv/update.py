"""Updates the app on the TV with the one that came with the integration."""

from __future__ import annotations

from typing import Any

from homeassistant.components.update import (
    UpdateDeviceClass,
    UpdateEntity,
    UpdateEntityFeature,
)
from homeassistant.core import HomeAssistant
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import NamaiTvConfigEntry
from .const import DOMAIN


async def async_setup_entry(
    hass: HomeAssistant,
    entry: NamaiTvConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    async_add_entities([AppUpdate(entry)])


class AppUpdate(UpdateEntity):
    _attr_has_entity_name = True
    _attr_should_poll = False
    _attr_translation_key = "app"
    _attr_title = "Namai TV"
    _attr_device_class = UpdateDeviceClass.FIRMWARE
    _attr_supported_features = UpdateEntityFeature.INSTALL | UpdateEntityFeature.PROGRESS

    def __init__(self, entry: NamaiTvConfigEntry) -> None:
        self._entry = entry
        self._hub = entry.runtime_data
        self._attr_unique_id = f"{entry.entry_id}_app"
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, entry.entry_id)}, name=entry.title, manufacturer="Namai TV"
        )

    async def async_added_to_hass(self) -> None:
        async def changed(*_: Any) -> None:
            self.async_write_ha_state()

        self.async_on_remove(self._entry.add_update_listener(changed))

    @property
    def installed_version(self) -> str | None:
        return self._hub.app_version

    @property
    def latest_version(self) -> str | None:
        return self._hub.app_latest or self._hub.app_version

    @property
    def release_url(self) -> str | None:
        if (version := self._hub.app_latest) is None:
            return None
        return f"https://github.com/nojusu/namai-tv/releases/tag/v{version}"

    async def async_install(self, version: str | None, backup: bool, **kwargs: Any) -> None:
        self._attr_in_progress = True
        self.async_write_ha_state()
        try:
            await self._hub.async_update_app()
        finally:
            self._attr_in_progress = False
            self.async_write_ha_state()
