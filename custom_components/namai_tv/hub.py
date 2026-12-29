"""State shared between the options and one TV."""

from __future__ import annotations

import asyncio
from collections import deque
from collections.abc import Callable, Mapping
from datetime import datetime
from io import BytesIO
import logging
from pathlib import Path
import random
import re
import time
from typing import TYPE_CHECKING, Any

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
from homeassistant.exceptions import HomeAssistantError, ServiceValidationError
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.event import async_track_state_change_event
from homeassistant.helpers.sun import get_astral_event_date, get_astral_location
from homeassistant.helpers.translation import async_translate_state
from homeassistant.util import dt as dt_util

from .const import (
    APP_SEEN,
    APP_TIMEOUT,
    BACKGROUNDS,
    CONF_APP_VERSION,
    CONF_INSTALLED,
    CORNERS,
    DEFAULT_ACCENT,
    DOMAIN,
    NOTICE_TTL,
    OPT_ACCENT,
    OPT_APPS,
    OPT_BACKGROUND,
    OPT_CAMERAS,
    OPT_DASHBOARD,
    OPT_DASHBOARD_NAME,
    OPT_LIGHTS,
    OPT_OUTDOOR,
    OPT_PIP_CAMERA,
    OPT_PIP_CORNER,
    OPT_PIP_SIZE,
    OPT_ROWS,
    OPT_SCENES,
    OPT_STATUS,
    OPT_WEATHER,
    PHOTO_FOLDER,
    ROWS,
    SIZES,
    TV_PACKAGE,
)

_LOGGER = logging.getLogger(__name__)

if TYPE_CHECKING:
    from .releases import Releases

# "Svetainė - Filmų vakaras" is shown on the TV as "Filmų vakaras".
_PREFIX = re.compile(r"^.+?\s[-–—]\s+(?=\S)")
_ACTIVE_OFF = {"off", "docked", "disarmed", "not_home", "idle", "closed", "locked", "standby"}


_SUN = "sun.sun"
_HOURS = 7 * 24
_KMH = {"km/h": 1, "m/s": 3.6, "mph": 1.609, "kn": 1.852, "ft/s": 1.097}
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


def _phase(elevation: float, rising: bool) -> str:
    if elevation > 6:
        return "day"
    if elevation < -8:
        return "night"
    return "dawn" if rising else "dusk"


def _air(speed: Any, unit: str | None) -> int:
    """Wind for the picture: calm, windy or strong."""
    kmh = (speed if isinstance(speed, (int, float)) else 0) * _KMH.get(unit or "", 1)
    return 0 if kmh < 18 else 1 if kmh < 36 else 2


def _degrees(value: Any) -> str | None:
    # "+ 0" turns -0 into 0.
    return f"{round(float(value)) + 0}°" if isinstance(value, (int, float)) else None


def _with_unit(value: Any, unit: str | None, digits: int = 0) -> str | None:
    if not isinstance(value, (int, float)):
        return None
    return f"{round(value, digits):g} {unit or ''}".strip()


def _speed(value: Any, unit: str | None) -> str | None:
    """Wind in metres per second, whatever the weather service uses."""
    if unit in _KMH and isinstance(value, (int, float)):
        return _with_unit(value * _KMH[unit] / 3.6, "m/s")
    return _with_unit(value, unit)


class TvHub:
    """Builds what the TV shows and wakes waiting requests when it changes."""

    def __init__(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        self.hass = hass
        self.entry = entry
        # Time based, so a restarted Home Assistant never reuses a revision the TV has.
        self.rev = int(time.time() * 1000)
        self._changed = asyncio.Event()
        self._unsub = None
        self._phase = self._sun_phase()
        self._notices: deque[dict[str, Any]] = deque(maxlen=10)
        self.last_notice = self.rev
        self._noticed = asyncio.Event()
        self._answers: dict[int, asyncio.Future[int | None]] = {}
        self.foreground: str | None = None
        self.foreground_listeners: list[Callable[[], None]] = []
        self._last_photo: str | None = None
        # The app that came with the integration, and the one being given to the TV now.
        self.bundled: tuple[str, bytes] | None = None
        self.app: bytes | None = None
        self.releases: Releases
        self._seen = float("-inf")
        self._updated = asyncio.Event()

    def _ids(self, key: str) -> list[str]:
        return list(self.entry.options.get(key) or [])

    @property
    def entity_ids(self) -> set[str]:
        ids = {
            i for key in (OPT_SCENES, OPT_LIGHTS, OPT_CAMERAS, OPT_STATUS) for i in self._ids(key)
        }
        for key in (OPT_WEATHER, OPT_OUTDOOR):
            if entity_id := self.entry.options.get(key):
                ids.add(entity_id)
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
        return _phase(elevation, bool(sun.attributes.get("rising")))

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
    def async_notify(self, notice: dict[str, Any]) -> int:
        """Show a message over whatever the TV is playing. Returns its number."""
        self.last_notice = max(self.last_notice + 1, int(time.time() * 1000))
        self._notices.append({**notice, "id": self.last_notice, "at": time.monotonic()})
        if notice.get("buttons"):
            self._answers[self.last_notice] = self.hass.loop.create_future()
        self.async_poke()
        return self.last_notice

    @callback
    def async_answered(self, notice_id: int, index: int) -> bool:
        """Somebody pressed a button, or the message went away without one (-1)."""
        future = self._answers.get(notice_id)
        if future is None or future.done():
            return False
        future.set_result(index if index >= 0 else None)
        return True

    @callback
    def async_forget(self, notice_id: int) -> None:
        """Nobody waits for this answer."""
        self._answers.pop(notice_id, None)

    async def async_answer(self, notice_id: int, timeout: float) -> int | None:
        future = self._answers[notice_id]
        try:
            if time.monotonic() - self._seen > APP_SEEN:
                return None  # The TV is off or away.
            return await asyncio.wait_for(asyncio.shield(future), timeout)
        except TimeoutError:
            return None
        finally:
            self._answers.pop(notice_id, None)

    @callback
    def async_open(self, app: str) -> None:
        """Open an app by the name the TV shows, or by its package."""
        installed: dict[str, str] = self.entry.data.get(CONF_INSTALLED) or {}
        wanted = app.strip().casefold()
        for package, name in installed.items():
            if wanted in (package.casefold(), name.casefold()):
                self.async_notify({"open": package})
                return
        raise ServiceValidationError(
            translation_domain=DOMAIN, translation_key="no_app", translation_placeholders={"app": app}
        )

    @callback
    def async_foreground(self, package: str | None) -> None:
        """The app on the screen: a package, "" while the screen is off, None if not known."""
        if package == self.foreground:
            return
        self.foreground = package
        for update in list(self.foreground_listeners):
            update()

    @property
    def foreground_name(self) -> str | None:
        if not self.foreground:
            return None
        if self.foreground == TV_PACKAGE:
            return "Namai TV"
        installed: dict[str, str] = self.entry.data.get(CONF_INSTALLED) or {}
        return installed.get(self.foreground, self.foreground)

    @property
    def app_version(self) -> str | None:
        """The app's version as the TV last told it."""
        return self.entry.data.get(CONF_APP_VERSION)

    @callback
    def async_seen(self, version: str | None) -> None:
        """The TV asked for messages, so it is reachable."""
        self._seen = time.monotonic()
        if version and version != self.app_version:
            self.hass.config_entries.async_update_entry(
                self.entry, data={**self.entry.data, CONF_APP_VERSION: version}
            )
            self._updated.set()

    def check_reachable(self) -> None:
        if time.monotonic() - self._seen > APP_SEEN:
            raise HomeAssistantError(translation_domain=DOMAIN, translation_key="tv_away")

    async def async_update_app(self, version: str, app: bytes) -> None:
        """Have the TV fetch and install this app."""
        self.check_reachable()
        self.app = app
        self._updated.clear()
        self.async_notify({"update": True})
        try:
            async with asyncio.timeout(APP_TIMEOUT):
                while self.app_version != version:
                    await self._updated.wait()
                    self._updated.clear()
        except TimeoutError as err:
            raise HomeAssistantError(
                translation_domain=DOMAIN, translation_key="tv_not_updated"
            ) from err
        finally:
            self.app = None

    @callback
    def async_poke(self) -> None:
        """Answer the waiting message request, which also carries the camera button's settings."""
        self._noticed.set()
        self._noticed = asyncio.Event()

    @property
    def pip(self) -> dict[str, Any] | None:
        """The camera a button on the remote opens in a corner."""
        options = self.entry.options
        if not (camera := options.get(OPT_PIP_CAMERA)):
            return None
        state = self.hass.states.get(camera)
        return {
            "camera": camera,
            "name": self._name(state) if state else camera,
            "corner": options.get(OPT_PIP_CORNER) or CORNERS[0],
            "size": options.get(OPT_PIP_SIZE) or SIZES[0],
        }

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
        """Cameras picked in the options or sent with a recent message."""
        now = time.monotonic()
        return (
            entity_id in self._ids(OPT_CAMERAS)
            or entity_id == self.entry.options.get(OPT_PIP_CAMERA)
            or any(
                n.get("camera") == entity_id and now - n["at"] < NOTICE_TTL + n["duration"]
                for n in self._notices
            )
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

    def _outdoor(self) -> str | None:
        """The owner's own thermometer."""
        entity_id = self.entry.options.get(OPT_OUTDOOR)
        if not entity_id or (state := self.hass.states.get(entity_id)) is None:
            return None
        try:
            return f"{round(float(state.state), 1):g}°"
        except ValueError:
            return None

    def _weather(self) -> dict[str, Any] | None:
        entity_id = self.entry.options.get(OPT_WEATHER)
        if not entity_id or (state := self.hass.states.get(entity_id)) is None:
            return None
        temperature = _degrees(state.attributes.get(ATTR_TEMPERATURE))
        sun = self.hass.states.get(_SUN)
        return {
            "condition": state.state,
            "text": self._text(state),
            "temperature": self._outdoor() or temperature,
            "forecast": temperature,
            "wind": _air(
                state.attributes.get("wind_speed"), state.attributes.get("wind_speed_unit")
            ),
            "azimuth": round(sun.attributes.get("azimuth", 180)) if sun else 180,
        }

    async def async_weather(self) -> dict[str, Any] | None:
        """Today in detail and the coming days."""
        if (now := self._weather()) is None:
            return None
        entity_id = self.entry.options[OPT_WEATHER]
        state = self.hass.states.get(entity_id)
        a = state.attributes

        async def forecast(kind: str) -> list[dict[str, Any]]:
            try:
                async with asyncio.timeout(10):
                    answer = await self.hass.services.async_call(
                        "weather",
                        "get_forecasts",
                        {"entity_id": entity_id, "type": kind},
                        blocking=True,
                        return_response=True,
                    )
                return answer[entity_id]["forecast"] or []
            except (HomeAssistantError, KeyError, TypeError, TimeoutError):
                return []  # This weather service has no such forecast.

        def moment(value: Any) -> datetime | None:
            parsed = dt_util.parse_datetime(str(value)) if value else None
            return dt_util.as_utc(parsed) if parsed else None

        def stamp(value: datetime | None) -> int | None:
            return int(value.timestamp() * 1000) if value else None

        def facts(o: Mapping[str, Any]) -> dict[str, Any]:
            """What is known, whether for now, an hour or a day."""
            bearing = o.get("wind_bearing")
            return {
                "feels": _degrees(o.get("apparent_temperature")),
                "humidity": _with_unit(o.get("humidity"), "%"),
                "wind_speed": _speed(o.get("wind_speed"), a.get("wind_speed_unit")),
                "gust": _speed(o.get("wind_gust_speed"), a.get("wind_speed_unit")),
                "bearing": bearing if isinstance(bearing, (int, float)) else None,
                "pressure": _with_unit(o.get("pressure"), a.get("pressure_unit")),
                "clouds": _with_unit(o.get("cloud_coverage"), "%"),
                "uv": _with_unit(o.get("uv_index"), None, 1),
            }

        location = get_astral_location(self.hass)[0]

        def part(item: dict[str, Any], day: bool) -> dict[str, Any] | None:
            if (at := moment(item.get("datetime"))) is None:
                return None
            condition = item.get("condition") or ""
            sky: dict[str, Any] = {"phase": "day", "azimuth": 180}
            if day:
                date = dt_util.as_local(at).date()
                for key in ("sunrise", "sunset"):
                    sky[key] = stamp(get_astral_event_date(self.hass, key, date))
            else:
                azimuth = location.solar_azimuth(at)
                sky = {
                    "phase": _phase(location.solar_elevation(at), azimuth < 180),
                    "azimuth": round(azimuth),
                }
            return {
                **facts(item),
                **sky,
                "at": stamp(at),
                "condition": condition,
                "text": self._condition(state, condition),
                "wind": _air(item.get("wind_speed"), a.get("wind_speed_unit")),
                "temperature": _degrees(item.get("temperature")),
                "low": _degrees(item.get("templow")),
                "rain": _with_unit(item.get("precipitation"), a.get("precipitation_unit"), 1)
                if item.get("precipitation")
                else None,
                "chance": item.get("precipitation_probability"),
            }

        hourly, daily = await asyncio.gather(forecast("hourly"), forecast("daily"))
        start = dt_util.utcnow().timestamp() * 1000 - 3_600_000
        sun = self.hass.states.get(_SUN)
        return {
            **now,
            **facts(a),
            "outdoor": self._outdoor(),
            "phase": self._sun_phase(),
            "sunrise": stamp(moment(sun.attributes.get("next_rising"))) if sun else None,
            "sunset": stamp(moment(sun.attributes.get("next_setting"))) if sun else None,
            "hourly": [h for i in hourly if (h := part(i, False)) and h["at"] > start][:_HOURS],
            "daily": [d for i in daily if (d := part(i, True))][:7],
        }

    def _condition(self, state: State, condition: str) -> str:
        entity = er.async_get(self.hass).async_get(state.entity_id)
        return async_translate_state(
            self.hass,
            condition,
            "weather",
            entity.platform if entity else None,
            entity.translation_key if entity else None,
            None,
        )

    def snapshot(self) -> dict[str, Any]:
        """Everything the TV draws."""
        options = self.entry.options
        return {
            "rev": self.rev,
            "accent": options.get(OPT_ACCENT) or DEFAULT_ACCENT,
            "rows": self._rows,
            "background": self.background,
            "phase": self._sun_phase(),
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
