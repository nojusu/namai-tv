"""Updates the app on the TV: from GitHub, or with the one that came with the integration."""

from __future__ import annotations

from typing import Any

from awesomeversion import AwesomeVersion

from homeassistant.components.update import (
    UpdateDeviceClass,
    UpdateEntity,
    UpdateEntityFeature,
)
from homeassistant.core import HomeAssistant
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.helpers.update_coordinator import CoordinatorEntity

from . import NamaiTvConfigEntry
from .const import DOMAIN
from .releases import App, Releases


async def async_setup_entry(
    hass: HomeAssistant,
    entry: NamaiTvConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    async_add_entities([AppUpdate(entry)])


class AppUpdate(CoordinatorEntity[Releases], UpdateEntity):
    _attr_has_entity_name = True
    _attr_translation_key = "app"
    _attr_title = "Namai TV"
    _attr_device_class = UpdateDeviceClass.FIRMWARE
    _attr_supported_features = UpdateEntityFeature.INSTALL | UpdateEntityFeature.PROGRESS

    def __init__(self, entry: NamaiTvConfigEntry) -> None:
        super().__init__(entry.runtime_data.releases)
        self._entry = entry
        self._hub = entry.runtime_data
        self._attr_unique_id = f"{entry.entry_id}_app"
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, entry.entry_id)}, name=entry.title, manufacturer="Namai TV"
        )

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()

        async def changed(*_: Any) -> None:
            self.async_write_ha_state()

        self.async_on_remove(self._entry.add_update_listener(changed))

    @property
    def available(self) -> bool:
        """Also without GitHub: the integration has an app of its own."""
        return True

    @property
    def _online(self) -> App | None:
        """GitHub's app, if it is newer than the bundled one."""
        app = self.coordinator.data
        bundled = self._hub.bundled
        if app and bundled and AwesomeVersion(app.version) <= AwesomeVersion(bundled[0]):
            return None
        return app

    @property
    def installed_version(self) -> str | None:
        return self._hub.app_version

    @property
    def latest_version(self) -> str | None:
        if app := self._online:
            return app.version
        return self._hub.bundled[0] if self._hub.bundled else self._hub.app_version

    @property
    def release_url(self) -> str | None:
        app = self.coordinator.data
        return app.page if app and app.version == self.latest_version else None

    async def async_install(self, version: str | None, backup: bool, **kwargs: Any) -> None:
        self._attr_in_progress = True
        self.async_write_ha_state()
        try:
            self._hub.check_reachable()
            if app := self._online:
                await self._hub.async_update_app(
                    app.version, await self.coordinator.async_download(app)
                )
            elif self._hub.bundled:
                await self._hub.async_update_app(*self._hub.bundled)
        finally:
            self._attr_in_progress = False
            self.async_write_ha_state()
