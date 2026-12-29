"""Continue watching, through Home Assistant's own Jellyfin integration."""

from __future__ import annotations

import asyncio
import logging
import time
from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.helpers.aiohttp_client import async_get_clientsession

from .const import OPT_JELLYFIN_USER, WATCH_EVERY

_LOGGER = logging.getLogger(__name__)

_LIMIT = 12
_TICKS_PER_MINUTE = 600_000_000
_START_TIMEOUT = 30
_PLAY_TIMEOUT = 10


def _coordinator(hass: HomeAssistant) -> Any | None:
    for entry in hass.config_entries.async_loaded_entries("jellyfin"):
        return entry.runtime_data
    return None


async def async_users(hass: HomeAssistant) -> dict[str, str] | None:
    """Jellyfin users by id. None without the integration, empty if its user may not list them."""
    if (jelly := _coordinator(hass)) is None:
        return None
    try:
        users = await hass.async_add_executor_job(jelly.api_client.jellyfin.get_users)
        return {u["Id"]: u["Name"] for u in users}
    except Exception:  # noqa: BLE001  (the client raises its own types, which change)
        return {}


def _image(item: dict[str, Any]) -> tuple[str, str] | None:
    """The item's best wide picture."""
    tags = item.get("ImageTags") or {}
    if item.get("Type") == "Episode" and "Primary" in tags:
        return item["Id"], "Primary"
    if item.get("BackdropImageTags"):
        return item["Id"], "Backdrop"
    if "Thumb" in tags:
        return item["Id"], "Thumb"
    if parent := item.get("ParentBackdropItemId"):
        return parent, "Backdrop"
    if "Primary" in tags:
        return item["Id"], "Primary"
    return None


class Watch:
    """The row's items for one TV."""

    def __init__(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        self.hass = hass
        self.entry = entry
        self.items: list[dict[str, Any]] = []
        self._images: dict[str, tuple[str, str]] = {}
        self._start: dict[str, int] = {}
        self._next = 0.0

    def expire(self) -> None:
        self._next = 0.0

    def _load(self, api: Any, user: str) -> list[dict[str, Any]]:
        common = {"EnableImageTypes": "Primary,Backdrop,Thumb", "ImageTypeLimit": 1}
        resume = api._get(
            f"Users/{user}/Items",
            {
                **common,
                "Recursive": True,
                "Filters": "IsResumable",
                "MediaTypes": "Video",
                "SortBy": "DatePlayed",
                "SortOrder": "Descending",
                "Limit": _LIMIT,
            },
        )["Items"]
        following = api._get(
            "Shows/NextUp", {**common, "UserId": user, "Limit": _LIMIT, "EnableResumable": False}
        )["Items"]
        series = {i.get("SeriesId") for i in resume if i.get("SeriesId")}
        return (resume + [i for i in following if i.get("SeriesId") not in series])[:_LIMIT]

    async def async_refresh(self) -> bool:
        """Read the list again if it is old. True if it changed."""
        now = time.monotonic()
        if now < self._next:
            return False
        self._next = now + WATCH_EVERY
        found: list[dict[str, Any]] = []
        images: dict[str, tuple[str, str]] = {}
        start: dict[str, int] = {}
        if (jelly := _coordinator(self.hass)) is not None:
            user = self.entry.options.get(OPT_JELLYFIN_USER) or jelly.user_id
            try:
                raw = await self.hass.async_add_executor_job(
                    self._load, jelly.api_client.jellyfin, user
                )
                for item in raw:
                    data = item.get("UserData") or {}
                    ticks = data.get("PlaybackPositionTicks") or 0
                    total = item.get("RunTimeTicks") or 0
                    episode = item.get("Type") == "Episode"
                    start[item["Id"]] = ticks
                    if image := _image(item):
                        images[item["Id"]] = image
                    found.append(
                        {
                            "id": item["Id"],
                            "title": (episode and item.get("SeriesName")) or item.get("Name") or "",
                            "season": item.get("ParentIndexNumber") if episode else None,
                            "episode": item.get("IndexNumber") if episode else None,
                            "minutes": round(max(total - ticks, 0) / _TICKS_PER_MINUTE),
                            "progress": round(ticks / total, 3) if total else 0,
                            "image": item["Id"] in images,
                        }
                    )
            except Exception as err:  # noqa: BLE001
                # Jellyfin is off or answered something unexpected: the last list stays.
                _LOGGER.debug("Jellyfin: %s", type(err).__name__)
                return False
        self._images, self._start = images, start
        if found == self.items:
            return False
        self.items = found
        return True

    async def async_image(self, item_id: str) -> tuple[bytes, str] | None:
        """A picture of an item in the row."""
        jelly = _coordinator(self.hass)
        if jelly is None or (image := self._images.get(item_id)) is None:
            return None
        url = jelly.api_client.jellyfin.artwork(image[0], image[1], 640)
        try:
            async with asyncio.timeout(10):
                async with async_get_clientsession(self.hass).get(url) as r:
                    if r.status != 200 or not r.content_type.startswith("image/"):
                        return None
                    return await r.read(), r.content_type
        except (OSError, TimeoutError):
            # The address holds Jellyfin's key, so it is never logged.
            return None

    async def _async_session(self, api: Any, ip: str) -> dict[str, Any] | None:
        """Jellyfin's app on the TV with this address, and only if there is exactly one."""
        sessions = await self.hass.async_add_executor_job(api.sessions) or []
        found = [
            s
            for s in sessions
            if s.get("RemoteEndPoint") == ip and "Android TV" in (s.get("Client") or "")
        ]
        return found[0] if len(found) == 1 else None

    async def async_play(self, item_id: str, ip: str) -> bool:
        """Start the item once the TV has opened Jellyfin.

        The app can only be told to open an item, not to play it, so the play command goes
        through the server as from Jellyfin's own remote control. If the app cannot be told
        apart, the item's page simply stays open on the TV.
        """
        jelly = _coordinator(self.hass)
        if jelly is None or item_id not in self._start:
            return False
        api = jelly.api_client.jellyfin
        try:
            async with asyncio.timeout(2):
                before = await self._async_session(api, ip)
        except Exception:  # noqa: BLE001
            before = None
        self.entry.async_create_background_task(
            self.hass,
            self._async_start(api, item_id, ip, (before or {}).get("LastActivityDate")),
            "namai_tv play",
        )
        return True

    async def _async_start(self, api: Any, item_id: str, ip: str, before: str | None) -> None:
        try:
            for _attempt in range(2):
                async with asyncio.timeout(_START_TIMEOUT):
                    while True:
                        await asyncio.sleep(1)
                        session = await self._async_session(api, ip)
                        if session and session.get("LastActivityDate") != before:
                            break
                # The app starts listening a moment after it signs in.
                await asyncio.sleep(1.5)
                await self.hass.async_add_executor_job(
                    lambda sid=session["Id"]: api.sessions(
                        f"/{sid}/Playing",
                        "POST",
                        {
                            "playCommand": "PlayNow",
                            "itemIds": item_id,
                            "startPositionTicks": self._start.get(item_id, 0),
                        },
                    )
                )
                for _ in range(_PLAY_TIMEOUT):
                    await asyncio.sleep(1)
                    session = await self._async_session(api, ip)
                    if session and (session.get("NowPlayingItem") or {}).get("Id") == item_id:
                        self.expire()
                        return
                before = None
        except Exception as err:  # noqa: BLE001
            _LOGGER.debug("Jellyfin did not start: %s", type(err).__name__)
