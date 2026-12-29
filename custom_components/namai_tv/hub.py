"""State shared between the options and one TV."""

from __future__ import annotations

import asyncio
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
    DEFAULT_ACCENT,
    OPT_ACCENT,
    OPT_APPS,
    OPT_CAMERAS,
    OPT_DASHBOARD,
    OPT_DASHBOARD_NAME,
    OPT_LIGHTS,
    OPT_ROWS,
    OPT_SCENES,
    OPT_STATUS,
    OPT_WEATHER,
    ROWS,
)

# "Svetainė - Filmų vakaras" is shown on the TV as "Filmų vakaras".
_PREFIX = re.compile(r"^.+?\s[-–—]\s+(?=\S)")
_ACTIVE_OFF = {"off", "docked", "disarmed", "not_home", "idle", "closed", "locked", "standby"}


class TvHub:
    """Builds what the TV shows and wakes waiting requests when it changes."""

    def __init__(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        self.hass = hass
        self.entry = entry
        # Time based, so a restarted Home Assistant never reuses a revision the TV has.
        self.rev = int(time.time() * 1000)
        self._changed = asyncio.Event()
        self._unsub = None

    def _ids(self, key: str) -> list[str]:
        return list(self.entry.options.get(key) or [])

    @property
    def entity_ids(self) -> set[str]:
        ids = {
            i for key in (OPT_SCENES, OPT_LIGHTS, OPT_CAMERAS, OPT_STATUS) for i in self._ids(key)
        }
        if weather := self.entry.options.get(OPT_WEATHER):
            ids.add(weather)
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
    def _on_state(self, _event: Any) -> None:
        self.async_bump()

    @callback
    def async_bump(self) -> None:
        self.rev += 1
        self._changed.set()
        self._changed = asyncio.Event()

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
        rows = [r for r in options.get(OPT_ROWS) or ROWS if r in ROWS]
        return {
            "rev": self.rev,
            "accent": options.get(OPT_ACCENT) or DEFAULT_ACCENT,
            "rows": rows,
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
