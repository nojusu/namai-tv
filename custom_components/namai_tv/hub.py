"""State shared between the options and one TV."""

from __future__ import annotations

import asyncio
from collections import deque
from io import BytesIO
import logging
from pathlib import Path
import random
import re
import time
from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import (
    ATTR_FRIENDLY_NAME,
    ATTR_ICON,
    ATTR_TEMPERATURE,
    ATTR_UNIT_OF_MEASUREMENT,
    STATE_ON,
    STATE_UNAVAILABLE,
    STATE_UNKNOWN,
)
from homeassistant.core import HomeAssistant, State, callback
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.event import async_track_state_change_event
from homeassistant.helpers.translation import async_translate_state

from .const import (
    BACKGROUNDS,
    DEFAULT_ACCENT,
    NOTICE_TTL,
    OPT_ACCENT,
    OPT_APPS,
    OPT_BACKGROUND,
    OPT_CAMERAS,
    OPT_DASHBOARD,
    OPT_DASHBOARD_NAME,
    OPT_LIGHTS,
    OPT_ROWS,
    OPT_SCENES,
    OPT_STATUS,
    OPT_WEATHER,
    PHOTO_FOLDER,
    ROWS,
)
from .watch import Watch

_LOGGER = logging.getLogger(__name__)

# "Svetainė - Filmų vakaras" is shown on the TV as "Filmų vakaras".
_PREFIX = re.compile(r"^.+?\s[-–—]\s+(?=\S)")
_ACTIVE_OFF = {"off", "docked", "disarmed", "not_home", "idle", "closed", "locked", "standby"}


_SUN = "sun.sun"
_PHOTOS = {".jpg", ".jpeg", ".png", ".webp"}


def _photo(folder: Path, last: str | None) -> tuple[str, bytes] | None:
    """A random photo, made to fill the TV."""
    from PIL import Image, ImageOps  # noqa: PLC0415  (only loaded when photos are used)

    if not folder.is_dir():
        return None
    names = [p.name for p in folder.iterdir() if p.suffix.lower() in _PHOTOS and p.is_file()]
    if len(names) > 1 and last in names:
        names.remove(last)
    random.shuffle(names)
    for name in names[:5]:
        try:
            with Image.open(folder / name) as source:
                source.draft("RGB", (1920, 1080))
                image = ImageOps.exif_transpose(source).convert("RGB")
            out = BytesIO()
            ImageOps.fit(image, (1920, 1080)).save(out, "JPEG", quality=88)
            return name, out.getvalue()
        except (OSError, ValueError, Image.DecompressionBombError):
            continue  # Not a picture after all.
    return None


class TvHub:
    """Builds what the TV shows and wakes waiting requests when it changes."""

    def __init__(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        self.hass = hass
        self.entry = entry
        # Time based, so a restarted Home Assistant never reuses a revision the TV has.
        self.rev = int(time.time() * 1000)
        self._changed = asyncio.Event()
        self._unsub = None
        self.watch = Watch(hass, entry)
        self._phase = self._sun_phase()
        self._notices: deque[dict[str, Any]] = deque(maxlen=10)
        self.last_notice = self.rev
        self._noticed = asyncio.Event()
        self._last_photo: str | None = None

    def _ids(self, key: str) -> list[str]:
        return list(self.entry.options.get(key) or [])

    @property
    def entity_ids(self) -> set[str]:
        ids = {
            i for key in (OPT_SCENES, OPT_LIGHTS, OPT_CAMERAS, OPT_STATUS) for i in self._ids(key)
        }
        if weather := self.entry.options.get(OPT_WEATHER):
            ids.add(weather)
        if self.background == "weather":
            ids.add(_SUN)
        return ids

    @callback
    def async_start(self) -> None:
        """Follow the chosen entities."""
        self.async_stop()
        if ids := self.entity_ids:
            self._unsub = async_track_state_change_event(self.hass, ids, self._on_state)

    @callback
    def async_stop(self) -> None:
        if self._unsub:
            self._unsub()
            self._unsub = None

    @callback
    def _on_state(self, event: Any) -> None:
        if event.data["entity_id"] == _SUN:
            # It reports every few minutes; the TV only cares about the part of the day.
            if (phase := self._sun_phase()) == self._phase:
                return
            self._phase = phase
        self.async_bump()

    @callback
    def async_bump(self) -> None:
        self.rev += 1
        self._changed.set()
        self._changed = asyncio.Event()

    @property
    def background(self) -> str:
        chosen = self.entry.options.get(OPT_BACKGROUND)
        return chosen if chosen in BACKGROUNDS else BACKGROUNDS[0]

    def _sun_phase(self) -> str:
        if (sun := self.hass.states.get(_SUN)) is None:
            return "night"
        elevation = sun.attributes.get("elevation")
        if elevation is None:
            return "day" if sun.state == "above_horizon" else "night"
        if elevation > 6:
            return "day"
        if elevation < -8:
            return "night"
        return "dawn" if sun.attributes.get("rising") else "dusk"

    @property
    def _photo_folder(self) -> Path:
        dirs = self.hass.config.media_dirs
        root = dirs.get("local") or next(iter(dirs.values()), self.hass.config.path("media"))
        return Path(root) / PHOTO_FOLDER

    async def async_make_photo_folder(self) -> None:
        """So photos can be uploaded in the Media page right away."""
        if self.background != "photo":
            return
        try:
            await self.hass.async_add_executor_job(
                lambda: self._photo_folder.mkdir(parents=True, exist_ok=True)
            )
        except OSError:
            _LOGGER.warning("Could not make the photo folder %s", self._photo_folder)

    async def async_photo(self) -> bytes | None:
        found = await self.hass.async_add_executor_job(
            _photo, self._photo_folder, self._last_photo
        )
        if found is None:
            return None
        self._last_photo = found[0]
        return found[1]

    @callback
    def async_refresh_watch(self) -> None:
        """Look for changes in Jellyfin without keeping the TV waiting."""
        if "watch" in self._rows:
            self.entry.async_create_background_task(
                self.hass, self._async_refresh_watch(), "namai_tv watch"
            )

    async def _async_refresh_watch(self) -> None:
        if await self.watch.async_refresh():
            self.async_bump()

    @callback
    def async_notify(self, notice: dict[str, Any]) -> None:
        """Show a message over whatever the TV is playing."""
        self.last_notice = max(self.last_notice + 1, int(time.time() * 1000))
        self._notices.append({**notice, "id": self.last_notice, "at": time.monotonic()})
        self._noticed.set()
        self._noticed = asyncio.Event()

    async def async_notices(self, after: int | None, timeout: float) -> list[dict[str, Any]]:
        """Messages newer than after. A TV that just connected gets no old ones."""
        if after is None:
            return []
        for wait in (True, False):
            now = time.monotonic()
            found = [n for n in self._notices if n["id"] > after and now - n["at"] < NOTICE_TTL]
            if found or not wait:
                break
            try:
                await asyncio.wait_for(self._noticed.wait(), timeout)
            except TimeoutError:
                break
        return [{k: v for k, v in n.items() if k != "at"} for n in found]

    def may_see_camera(self, entity_id: str) -> bool:
        """Cameras picked in the options, or sent with a recent message."""
        now = time.monotonic()
        return entity_id in self._ids(OPT_CAMERAS) or any(
            n["camera"] == entity_id and now - n["at"] < NOTICE_TTL + n["duration"]
            for n in self._notices
        )

    @property
    def _rows(self) -> list[str]:
        return [r for r in self.entry.options.get(OPT_ROWS) or ROWS if r in ROWS]

    async def async_wait(self, rev: int, timeout: float) -> bool:
        """Wait until there is something newer than rev."""
        if rev != self.rev:
            return True
        try:
            await asyncio.wait_for(self._changed.wait(), timeout)
        except TimeoutError:
            return False
        return True

    def _name(self, state: State) -> str:
        name = state.attributes.get(ATTR_FRIENDLY_NAME) or state.entity_id
        return _PREFIX.sub("", name)

    def _icon(self, state: State) -> str:
        if icon := state.attributes.get(ATTR_ICON):
            return icon
        entity = er.async_get(self.hass).async_get(state.entity_id)
        return (entity and (entity.icon or entity.original_icon)) or ""

    def _text(self, state: State) -> str:
        if state.state == STATE_UNAVAILABLE:
            return "–"
        if state.domain == "climate":
            current = state.attributes.get("current_temperature")
            target = state.attributes.get(ATTR_TEMPERATURE)
            if (value := current if current is not None else target) is not None:
                return f"{value:g}°"
        entity = er.async_get(self.hass).async_get(state.entity_id)
        text = async_translate_state(
            self.hass,
            state.state,
            state.domain,
            entity.platform if entity else None,
            entity.translation_key if entity else None,
            state.attributes.get("device_class"),
        )
        if unit := state.attributes.get(ATTR_UNIT_OF_MEASUREMENT):
            text = f"{text} {unit}"
        return text

    def _items(self, key: str, *, text: bool = False) -> list[dict[str, Any]]:
        items = []
        for entity_id in self._ids(key):
            if (state := self.hass.states.get(entity_id)) is None:
                continue
            item: dict[str, Any] = {
                "id": entity_id,
                "name": self._name(state),
                "icon": self._icon(state),
                "on": state.state == STATE_ON,
            }
            if text:
                item["text"] = self._text(state)
                item["on"] = state.state not in _ACTIVE_OFF | {STATE_UNAVAILABLE, STATE_UNKNOWN}
            items.append(item)
        return items

    def _weather(self) -> dict[str, Any] | None:
        entity_id = self.entry.options.get(OPT_WEATHER)
        if not entity_id or (state := self.hass.states.get(entity_id)) is None:
            return None
        temperature = state.attributes.get(ATTR_TEMPERATURE)
        return {
            "condition": state.state,
            "text": self._text(state),
            "temperature": None if temperature is None else f"{round(float(temperature))}°",
        }

    def snapshot(self) -> dict[str, Any]:
        """Everything the TV draws."""
        options = self.entry.options
        return {
            "rev": self.rev,
            "accent": options.get(OPT_ACCENT) or DEFAULT_ACCENT,
            "rows": self._rows,
            "background": self.background,
            "phase": self._sun_phase(),
            "watch": self.watch.items,
            "apps": self._ids(OPT_APPS),
            "weather": self._weather(),
            "status": self._items(OPT_STATUS, text=True),
            "scenes": self._items(OPT_SCENES),
            "lights": self._items(OPT_LIGHTS),
            "cameras": self._items(OPT_CAMERAS),
            "dashboard": options.get(OPT_DASHBOARD) or None,
            "dashboard_name": options.get(OPT_DASHBOARD_NAME) or None,
        }

    async def async_action(self, entity_id: str) -> bool:
        """Run a tile. Only what the owner placed on the TV can be run."""
        domain = entity_id.partition(".")[0]
        if entity_id in self._ids(OPT_SCENES) and domain in ("scene", "script"):
            service = "turn_on"
        elif entity_id in self._ids(OPT_LIGHTS) and domain in ("light", "switch"):
            service = "toggle"
        else:
            return False
        await self.hass.services.async_call(domain, service, {"entity_id": entity_id})
        return True
