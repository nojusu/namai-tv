"""HTTP endpoints used by the launcher.

They do not use Home Assistant users: each TV has its own random key, which only opens the
endpoints below and only for the entities chosen in the options.
"""

from __future__ import annotations

import asyncio
import hashlib
import hmac
from http import HTTPStatus
import ipaddress
import re
import time
from typing import Any

from aiohttp import web

from homeassistant.auth.models import User
from homeassistant.components.camera import async_get_image, async_request_stream
from homeassistant.components.http import HomeAssistantView
from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.http import KEY_HASS

from .const import (
    CONF_INSTALLED,
    CONF_SECRET_HASH,
    DOMAIN,
    LIVE_TIMEOUT,
    OPT_DASHBOARD_USER,
    PAIR_MAX,
    PAIR_TTL,
)
from .hub import TvHub

_HEX64 = re.compile(r"^[0-9a-f]{64}$")
_ID = re.compile(r"^[0-9a-f]{16,64}$")
_CODE = re.compile(r"^[0-9]{6}$")
_VERSION = re.compile(r"^[0-9.]{1,20}$")
_PACKAGE = re.compile(r"^[A-Za-z0-9_.]{1,200}$")
_PROXY_HEADERS = ("X-Forwarded-For", "Forwarded", "Tailscale-Funnel-Request")


def secret_hash(secret: str) -> str:
    return hashlib.sha256(secret.encode()).hexdigest()


@callback
def async_register(hass: HomeAssistant) -> dict[str, Any]:
    """Register the endpoints once and return the shared data."""
    data = hass.data.setdefault(DOMAIN, {"pending": {}, "registered": False})
    if not data["registered"]:
        data["registered"] = True
        for view in (
            PairView,
            LiveView,
            ActionView,
            AppsView,
            CameraView,
            StreamView,
            AnswerView,
            ForegroundView,
            SessionView,
            NoticesView,
            WeatherView,
            PhotoView,
            AppView,
        ):
            hass.http.register_view(view())
    return data


@callback
def async_take_pending(hass: HomeAssistant, code: str) -> dict[str, Any] | None:
    """Return the TV that shows this code."""
    now = time.monotonic()
    for item in hass.data[DOMAIN]["pending"].values():
        if item["expires"] > now and hmac.compare_digest(item["code"], code):
            return item
    return None


def _hub(request: web.Request) -> TvHub | None:
    """Find the TV by its key."""
    scheme, _, secret = request.headers.get("Authorization", "").partition(" ")
    if scheme != "NamaiTV" or not _HEX64.match(secret):
        return None
    wanted = secret_hash(secret)
    for entry in request.app[KEY_HASS].config_entries.async_loaded_entries(DOMAIN):
        if hmac.compare_digest(entry.data[CONF_SECRET_HASH], wanted):
            return entry.runtime_data
    return None


def _is_local(request: web.Request) -> bool:
    """True for a device in the home network that did not come through a proxy or tunnel."""
    try:
        local = ipaddress.ip_address(request.remote or "").is_private
    except ValueError:
        return False
    return local and not any(h in request.headers for h in _PROXY_HEADERS)


class _View(HomeAssistantView):
    requires_auth = False


class PairView(_View):
    """The TV announces the code on its screen, local network only."""

    url = "/api/namai_tv/pair"
    name = "api:namai_tv:pair"

    async def post(self, request: web.Request) -> web.Response:
        if not _is_local(request):
            return self.json({}, HTTPStatus.FORBIDDEN)
        try:
            body = await request.json()
            device_id, secret, code = body["id"], body["secret"], body["code"]
            name = str(body.get("name") or "TV")[:60]
            valid = _ID.match(device_id) and _HEX64.match(secret) and _CODE.match(code)
        except (ValueError, KeyError, TypeError):
            valid = False
        if not valid:
            return self.json({}, HTTPStatus.BAD_REQUEST)

        hass: HomeAssistant = request.app[KEY_HASS]
        for entry in hass.config_entries.async_loaded_entries(DOMAIN):
            if hmac.compare_digest(entry.data[CONF_SECRET_HASH], secret_hash(secret)):
                return self.json({"paired": True})

        pending: dict[str, Any] = hass.data[DOMAIN]["pending"]
        now = time.monotonic()
        for key in [k for k, v in pending.items() if v["expires"] <= now]:
            del pending[key]
        if device_id not in pending and len(pending) >= PAIR_MAX:
            return self.json({}, HTTPStatus.TOO_MANY_REQUESTS)
        pending[device_id] = {
            "id": device_id,
            "name": name,
            "code": code,
            "secret_hash": secret_hash(secret),
            "expires": now + PAIR_TTL,
        }
        return self.json({"paired": False})


class LiveView(_View):
    """Long poll: answers at once if the TV is behind, otherwise when something changes."""

    url = "/api/namai_tv/live"
    name = "api:namai_tv:live"

    async def get(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        try:
            rev = int(request.query.get("rev", "0"))
        except ValueError:
            rev = 0
        if not await hub.async_wait(rev, LIVE_TIMEOUT):
            return web.Response(status=HTTPStatus.NO_CONTENT)
        return self.json(hub.snapshot())


class ActionView(_View):
    url = "/api/namai_tv/action"
    name = "api:namai_tv:action"

    async def post(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        try:
            entity_id = str((await request.json())["id"])
        except (ValueError, KeyError, TypeError):
            return self.json({}, HTTPStatus.BAD_REQUEST)
        try:
            done = await hub.async_action(entity_id)
        except HomeAssistantError:
            return self.json({}, HTTPStatus.BAD_GATEWAY)
        return self.json({}, HTTPStatus.OK if done else HTTPStatus.FORBIDDEN)


class AppsView(_View):
    """The TV reports its apps, so they can be picked by name in the options."""

    url = "/api/namai_tv/apps"
    name = "api:namai_tv:apps"

    async def post(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        try:
            apps = {
                str(a["id"]): str(a["name"])[:80]
                for a in (await request.json())["apps"][:300]
                if _PACKAGE.match(str(a["id"]))
            }
        except (ValueError, KeyError, TypeError):
            return self.json({}, HTTPStatus.BAD_REQUEST)
        entry = hub.entry
        if apps != entry.data.get(CONF_INSTALLED):
            hub.hass.config_entries.async_update_entry(
                entry, data={**entry.data, CONF_INSTALLED: apps}
            )
        return self.json({})


class CameraView(_View):
    url = "/api/namai_tv/camera/{entity_id}"
    name = "api:namai_tv:camera"

    async def get(self, request: web.Request, entity_id: str) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        if not hub.may_see_camera(entity_id):
            return self.json({}, HTTPStatus.FORBIDDEN)
        try:
            width = min(max(int(request.query.get("width", "640")), 160), 1920)
        except ValueError:
            width = 640
        try:
            image = await async_get_image(
                hub.hass, entity_id, timeout=8, width=width, height=width * 9 // 16
            )
        except HomeAssistantError:
            return self.json({}, HTTPStatus.BAD_GATEWAY)
        return web.Response(
            body=image.content,
            content_type=image.content_type,
            headers={"Cache-Control": "no-store"},
        )


class StreamView(_View):
    """Starts the camera's live video. The address has its own random key and ends when unused."""

    url = "/api/namai_tv/stream/{entity_id}"
    name = "api:namai_tv:stream"

    async def get(self, request: web.Request, entity_id: str) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        if not hub.may_see_camera(entity_id):
            return self.json({}, HTTPStatus.FORBIDDEN)
        try:
            async with asyncio.timeout(30):
                url = await async_request_stream(hub.hass, entity_id, "hls")
        except (HomeAssistantError, TimeoutError):
            return self.json({}, HTTPStatus.BAD_GATEWAY)
        return self.json({"url": url})


class NoticesView(_View):
    """Long poll for messages, open also while another app is on the screen."""

    url = "/api/namai_tv/notices"
    name = "api:namai_tv:notices"

    async def get(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        try:
            after = int(request.query["after"])
        except (KeyError, ValueError):
            after = None
        version = request.query.get("version", "")
        hub.async_seen(version if _VERSION.match(version) else None)
        # Told every time, so a restarted Home Assistant knows it too.
        if (app := request.query.get("app")) is not None and _known(app):
            hub.async_foreground(app)
        items = await hub.async_notices(after, LIVE_TIMEOUT)
        last = items[-1]["id"] if items else hub.last_notice if after is None else after
        return self.json({"last": last, "items": items, "pip": hub.pip})


def _known(app: Any) -> bool:
    return app == "" or (isinstance(app, str) and bool(_PACKAGE.match(app)))


class ForegroundView(_View):
    url = "/api/namai_tv/foreground"
    name = "api:namai_tv:foreground"

    async def post(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        try:
            app = (await request.json())["app"]
        except (ValueError, KeyError, TypeError):
            app = None
        if not _known(app):
            return self.json({}, HTTPStatus.BAD_REQUEST)
        hub.async_foreground(app)
        return self.json({})


class AnswerView(_View):
    url = "/api/namai_tv/answer"
    name = "api:namai_tv:answer"

    async def post(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        try:
            body = await request.json()
            notice_id, index = int(body["id"]), int(body["button"])
        except (ValueError, KeyError, TypeError):
            return self.json({}, HTTPStatus.BAD_REQUEST)
        return self.json({"taken": hub.async_answered(notice_id, index)})


class WeatherView(_View):
    url = "/api/namai_tv/weather"
    name = "api:namai_tv:weather"

    async def get(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        if (weather := await hub.async_weather()) is None:
            return self.json({}, HTTPStatus.NOT_FOUND)
        return self.json(weather)


class PhotoView(_View):
    url = "/api/namai_tv/photo"
    name = "api:namai_tv:photo"

    async def get(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        photo = await hub.async_photo() if hub.background == "photo" else None
        if photo is None:
            return self.json({}, HTTPStatus.NOT_FOUND)
        return web.Response(
            body=photo, content_type="image/jpeg", headers={"Cache-Control": "no-store"}
        )


class AppView(_View):
    """The app itself. Android refuses it unless it is signed with the same key as the installed one."""

    url = "/api/namai_tv/app"
    name = "api:namai_tv:app"

    async def get(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        if hub.app is None:
            return self.json({}, HTTPStatus.NOT_FOUND)
        return web.Response(
            body=hub.app, content_type="application/vnd.android.package-archive"
        )


class SessionView(_View):
    """Signs the dashboard in as the user picked in the options, so nothing is typed on the TV.

    Administrators are refused: whoever holds the remote would get their rights.
    """

    url = "/api/namai_tv/session"
    name = "api:namai_tv:session"

    async def post(self, request: web.Request) -> web.Response:
        if (hub := _hub(request)) is None:
            return self.json({}, HTTPStatus.UNAUTHORIZED)
        if not _is_local(request):
            return self.json({}, HTTPStatus.FORBIDDEN)
        auth = hub.hass.auth
        user_id = hub.entry.options.get(OPT_DASHBOARD_USER)
        user = await auth.async_get_user(user_id) if user_id else None
        if user is None or not user.is_active or user.system_generated or user.is_admin:
            return self.json({}, HTTPStatus.CONFLICT)

        async_forget_sessions(hub.hass, user, hub.entry.entry_id)
        origin = str(request.url.origin())
        token = await auth.async_create_refresh_token(
            user, client_id=f"{origin}/", client_name=session_name(hub.entry.entry_id)
        )
        # The same record Home Assistant's own login page leaves in the browser.
        return self.json(
            {
                "access_token": auth.async_create_access_token(token, request.remote),
                "token_type": "Bearer",
                "refresh_token": token.token,
                "expires_in": int(token.access_token_expiration.total_seconds()),
                "expires": int(
                    (time.time() + token.access_token_expiration.total_seconds()) * 1000
                ),
                "hassUrl": origin,
                "clientId": f"{origin}/",
            }
        )


def session_name(entry_id: str) -> str:
    return f"Namai TV {entry_id}"


@callback
def async_forget_sessions(hass: HomeAssistant, user: User, entry_id: str) -> None:
    """End this TV's earlier sign-ins."""
    for token in list(user.refresh_tokens.values()):
        if token.client_name == session_name(entry_id):
            hass.auth.async_remove_refresh_token(token)
