"""The newest TV app on GitHub, so it can be updated without touching the integration."""

from __future__ import annotations

import asyncio
from dataclasses import dataclass
from datetime import timedelta
import logging
import re
from typing import Any

from aiohttp import ClientError
from awesomeversion import AwesomeVersion

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.update_coordinator import DataUpdateCoordinator, UpdateFailed

from .const import APP_MAX_BYTES, DOMAIN, DOWNLOAD_URL, RELEASES_URL

_LOGGER = logging.getLogger(__name__)
_ASSET = re.compile(r"^namai-tv-([0-9.]+)-needs-([0-9.]+)\.apk$")


@dataclass(frozen=True)
class App:
    version: str
    url: str
    page: str


def newest(releases: list[dict[str, Any]], integration: str) -> App | None:
    """The newest app that works with this version of the integration."""
    found: App | None = None
    for release in releases:
        if release.get("draft"):
            continue
        for asset in release.get("assets") or []:
            if (match := _ASSET.match(asset["name"])) is None:
                continue
            version, needs = match.groups()
            url = asset["browser_download_url"]
            if AwesomeVersion(needs) > AwesomeVersion(integration) or not url.startswith(DOWNLOAD_URL):
                continue
            if found is None or AwesomeVersion(version) > AwesomeVersion(found.version):
                found = App(version, url, release["html_url"])
    return found


class Releases(DataUpdateCoordinator[App | None]):
    def __init__(self, hass: HomeAssistant, entry: ConfigEntry, integration: str) -> None:
        super().__init__(
            hass,
            _LOGGER,
            config_entry=entry,
            name=f"{DOMAIN} releases",
            update_interval=timedelta(hours=3),
        )
        self._integration = integration

    async def _async_update_data(self) -> App | None:
        try:
            async with asyncio.timeout(20):
                async with async_get_clientsession(self.hass).get(RELEASES_URL) as r:
                    r.raise_for_status()
                    return newest(await r.json(), self._integration)
        except (ClientError, TimeoutError, KeyError, TypeError, ValueError) as err:
            raise UpdateFailed(f"GitHub: {type(err).__name__}") from err

    async def async_download(self, app: App) -> bytes:
        try:
            async with asyncio.timeout(120):
                async with async_get_clientsession(self.hass).get(app.url) as r:
                    r.raise_for_status()
                    data = bytearray()
                    async for part in r.content.iter_chunked(65536):
                        data += part
                        if len(data) > APP_MAX_BYTES:
                            raise ValueError("too large")
                    return bytes(data)
        except (ClientError, TimeoutError, ValueError) as err:
            raise HomeAssistantError(
                translation_domain=DOMAIN, translation_key="no_download"
            ) from err
