"""The TV's whole path: pair, pick entities, follow changes, act."""

import asyncio

import pytest
from homeassistant.config_entries import SOURCE_USER
from homeassistant.setup import async_setup_component
from pytest_homeassistant_custom_component.common import async_mock_service

SECRET = "ab" * 32
AUTH = {"Authorization": f"NamaiTV {SECRET}"}
BODY = {"id": "cd" * 16, "secret": SECRET, "code": "123456", "name": "Svetainė"}


@pytest.fixture(autouse=True)
def _no_github(monkeypatch):
    """Nothing here asks the real GitHub by itself."""
    from custom_components.namai_tv import releases

    async def nothing(self):
        return None

    real = releases.Releases._async_update_data
    monkeypatch.setattr(releases.Releases, "_real", real, raising=False)
    monkeypatch.setattr(releases.Releases, "_async_update_data", nothing)


@pytest.fixture
async def tv(hass, hass_client_no_auth):
    assert await async_setup_component(hass, "http", {})
    assert await async_setup_component(hass, "auth", {})
    flow = await hass.config_entries.flow.async_init("namai_tv", context={"source": SOURCE_USER})
    client = await hass_client_no_auth()
    assert (await (await client.post("/api/namai_tv/pair", json=BODY)).json()) == {"paired": False}
    bad = await hass.config_entries.flow.async_configure(flow["flow_id"], {"code": "000000"})
    assert bad["errors"] == {"base": "wrong_code"}
    done = await hass.config_entries.flow.async_configure(flow["flow_id"], {"code": "123 456"})
    assert done["type"] == "create_entry" and done["title"] == "Svetainė"
    await hass.async_block_till_done()
    assert (await (await client.post("/api/namai_tv/pair", json=BODY)).json()) == {"paired": True}
    entry = hass.config_entries.async_entries("namai_tv")[0]
    assert SECRET not in str(dict(entry.data))
    return client, entry


async def _options(hass, entry, step, data):
    r = await hass.config_entries.options.async_init(entry.entry_id)
    r = await hass.config_entries.options.async_configure(r["flow_id"], {"next_step_id": step})
    assert r["type"] == "form"
    r = await hass.config_entries.options.async_configure(r["flow_id"], data)
    assert r["type"] == "create_entry", r
    await hass.async_block_till_done()


async def test_everything(hass, tv):
    client, entry = tv
    hass.states.async_set("light.sofa", "off", {"friendly_name": "Svetainė - Sofa"})
    hass.states.async_set("light.other", "off")
    hass.states.async_set("scene.film", "x", {"friendly_name": "Svetainė - Filmų vakaras"})
    hass.states.async_set("person.a", "home", {"friendly_name": "A"})
    hass.states.async_set("climate.h", "auto", {"current_temperature": 21.5})
    hass.states.async_set("weather.home", "rainy", {"temperature": 3.6})

    apps = [{"id": "lt.go3.android.tv", "name": "Go3"}, {"id": "bad/id", "name": "x"}]
    assert (await client.post("/api/namai_tv/apps", json={"apps": apps}, headers=AUTH)).status == 200
    assert entry.data["installed_apps"] == {"lt.go3.android.tv": "Go3"}
    await _options(hass, entry, "apps", {"apps": ["lt.go3.android.tv"]})
    await _options(
        hass,
        entry,
        "home",
        {
            "weather": "weather.home",
            "lights": ["light.sofa"],
            "scenes": ["scene.film"],
            "status": ["person.a", "climate.h"],
        },
    )
    await _options(hass, entry, "look", {"accent": [1, 2, 3], "rows": ["scenes", "apps"], "dashboard": "/tv/0"})

    snap = await (await client.get("/api/namai_tv/live?rev=0", headers=AUTH)).json()
    assert snap["apps"] == ["lt.go3.android.tv"] and snap["rows"] == ["scenes", "apps"]
    assert snap["scenes"][0]["name"] == "Filmų vakaras" and snap["weather"]["temperature"] == "4°"
    assert snap["status"][0]["on"] is True and snap["status"][1]["text"] == "21.5°"
    assert snap["dashboard"] == "/tv/0" and snap["accent"] == [1, 2, 3]

    # A waiting request ends as soon as the light changes.
    wait = asyncio.create_task(client.get(f"/api/namai_tv/live?rev={snap['rev']}", headers=AUTH))
    await asyncio.sleep(0.2)
    assert not wait.done()
    hass.states.async_set("light.sofa", "on", {"friendly_name": "Svetainė - Sofa"})
    new = await (await asyncio.wait_for(wait, 2)).json()
    assert new["lights"][0]["on"] is True and new["rev"] > snap["rev"]

    calls = async_mock_service(hass, "light", "toggle")
    scenes = async_mock_service(hass, "scene", "turn_on")
    assert (await client.post("/api/namai_tv/action", json={"id": "light.sofa"}, headers=AUTH)).status == 200
    assert (await client.post("/api/namai_tv/action", json={"id": "scene.film"}, headers=AUTH)).status == 200
    assert len(calls) == len(scenes) == 1
    assert (await client.post("/api/namai_tv/action", json={"id": "light.other"}, headers=AUTH)).status == 403
    assert (await client.post("/api/namai_tv/action", json={"id": "person.a"}, headers=AUTH)).status == 403
    assert (await client.get("/api/namai_tv/camera/camera.x", headers=AUTH)).status == 403


async def test_strangers(hass, tv):
    client, entry = tv
    for headers in ({}, {"Authorization": f"NamaiTV {'0' * 64}"}, {"Authorization": f"Bearer {SECRET}"}):
        assert (await client.get("/api/namai_tv/live?rev=0", headers=headers)).status == 401
        assert (await client.post("/api/namai_tv/action", json={"id": "x"}, headers=headers)).status == 401
    funnel = {"Tailscale-Funnel-Request": "?1"}
    assert (await client.post("/api/namai_tv/pair", json=BODY, headers=funnel)).status == 403
    assert (await client.post("/api/namai_tv/pair", json={**BODY, "code": "1"})).status == 400
    for n in range(8):
        r = await client.post("/api/namai_tv/pair", json={**BODY, "id": f"{n:032x}", "secret": f"{n:064x}"})
    assert r.status == 429
    assert await hass.config_entries.async_remove(entry.entry_id)
    assert (await client.get("/api/namai_tv/live?rev=0", headers=AUTH)).status == 401


async def test_camera(hass, tv, monkeypatch):
    client, entry = tv
    from custom_components.namai_tv import http as tv_http
    from homeassistant.components.camera import Image

    async def image(hass, entity_id, **kw):
        assert kw["width"] == 480 and kw["height"] == 270
        return Image("image/jpeg", b"jpg")

    monkeypatch.setattr(tv_http, "async_get_image", image)
    hass.states.async_set("camera.a", "idle")
    await _options(hass, entry, "home", {"cameras": ["camera.a"]})
    r = await client.get("/api/namai_tv/camera/camera.a?width=480", headers=AUTH)
    assert r.status == 200 and await r.read() == b"jpg"


async def test_stream(hass, tv, monkeypatch):
    client, entry = tv
    from custom_components.namai_tv import http as tv_http

    async def stream(hass, entity_id, fmt):
        assert (entity_id, fmt) == ("camera.a", "hls")
        return "/api/hls/ab/master_playlist.m3u8"

    monkeypatch.setattr(tv_http, "async_request_stream", stream)
    url = "/api/namai_tv/stream/camera.a"
    assert (await client.get(url)).status == 401
    assert (await client.get(url, headers=AUTH)).status == 403
    await _options(hass, entry, "home", {"cameras": ["camera.a"]})
    assert await (await client.get(url, headers=AUTH)).json() == {"url": "/api/hls/ab/master_playlist.m3u8"}


async def test_session(hass, tv):
    client, entry = tv
    post = lambda **kw: client.post("/api/namai_tv/session", json={}, headers={**AUTH, **kw})  # noqa: E731
    assert (await post()).status == 409
    admin = await hass.auth.async_create_user("Admin", group_ids=["system-admin"])
    user = await hass.auth.async_create_user("TV", group_ids=["system-users"])

    r = await hass.config_entries.options.async_init(entry.entry_id)
    r = await hass.config_entries.options.async_configure(r["flow_id"], {"next_step_id": "look"})
    choices = str(next(v for k, v in r["data_schema"].schema.items() if k == "dashboard_user").config)
    assert user.id in choices and admin.id not in choices
    r = await hass.config_entries.options.async_configure(r["flow_id"], {"dashboard_user": user.id})
    await hass.async_block_till_done()

    assert (await client.post("/api/namai_tv/session", json={})).status == 401
    assert (await post(**{"Tailscale-Funnel-Request": "?1"})).status == 403
    first = await (await post()).json()
    second = await (await post()).json()
    assert len(user.refresh_tokens) == 1
    assert hass.auth.async_validate_access_token(first["access_token"]) is None
    assert hass.auth.async_validate_access_token(second["access_token"]).user.id == user.id
    # The dashboard renews its access the usual way.
    renewed = await client.post(
        "/auth/token",
        data={"grant_type": "refresh_token", "refresh_token": second["refresh_token"], "client_id": second["clientId"]},
    )
    assert renewed.status == 200, await renewed.text()

    await hass.auth.async_update_user(user, group_ids=["system-admin"])
    assert (await post()).status == 409
    await hass.auth.async_update_user(user, group_ids=["system-users"])
    assert (await post()).status == 200
    assert await hass.config_entries.async_remove(entry.entry_id)
    await hass.async_block_till_done()
    assert not user.refresh_tokens


async def test_weather(hass, tv):
    from homeassistant.core import SupportsResponse

    client, entry = tv
    url = "/api/namai_tv/weather"
    assert (await client.get(url)).status == 401
    assert (await client.get(url, headers=AUTH)).status == 404
    hass.states.async_set("weather.home", "rainy", {
        "temperature": -0.3, "wind_speed": 6, "wind_speed_unit": "m/s", "humidity": 91, "wind_bearing": 200,
        "pressure": 1012.4, "pressure_unit": "hPa", "precipitation_unit": "mm"})
    hass.states.async_set("sensor.out", "3.24", {"device_class": "temperature"})
    await _options(hass, entry, "home", {"weather": "weather.home", "outdoor": "sensor.out"})
    # Without forecasts the current weather still comes.
    now = await (await client.get(url, headers=AUTH)).json()
    assert now["hourly"] == now["daily"] == [] and now["outdoor"] == now["temperature"] == "3.2°"
    assert now["forecast"] == "0°" and now["wind"] == 1 and now["wind_speed"] == "6 m/s"

    def forecast(call):
        days = [{"datetime": f"2099-01-0{n}T12:00:00+00:00", "condition": "snowy", "temperature": n, "templow": -n,
                 "precipitation": 1.25, "wind_speed": 3} for n in range(1, 10)]
        old = {"datetime": "2020-01-01T00:00:00+00:00", "temperature": 1}
        return {"weather.home": {"forecast": days if call.data["type"] == "daily" else [old, *days]}}

    hass.services.async_register("weather", "get_forecasts", forecast, supports_response=SupportsResponse.ONLY)
    got = await (await client.get(url, headers=AUTH)).json()
    assert len(got["daily"]) == 7 and len(got["hourly"]) == 9
    day = got["daily"][1]
    assert day["at"] == 4070952000000 + 86400000 and day["condition"] == "snowy" and day["phase"] == "day"
    assert (day["temperature"], day["low"], day["rain"], day["wind_speed"]) == ("2°", "-2°", "1.2 mm", "3 m/s")
    assert day["wind"] == 0 and day["sunrise"] < day["sunset"] and day["text"]
    assert got["hourly"][0]["phase"] in ("day", "dawn", "dusk", "night") and 0 <= got["hourly"][0]["azimuth"] <= 360
    hass.states.async_set("weather.home", "windy", {"temperature": 1, "wind_speed": 18, "wind_speed_unit": "km/h", "wind_gust_speed": 40})
    now = await (await client.get(url, headers=AUTH)).json()
    assert now["wind_speed"] == "5 m/s" and now["gust"] == "11 m/s"
    hass.states.async_set("sensor.out", "unavailable")
    assert entry.runtime_data.snapshot()["weather"]["temperature"] == "1°"


async def test_camera_button(hass, tv):
    client, entry = tv
    url = "/api/namai_tv/notices"
    first = await (await client.get(url, headers=AUTH)).json()
    assert first["pip"] is None
    wait = asyncio.create_task(client.get(f"{url}?after={first['last']}", headers=AUTH))
    await asyncio.sleep(0.1)
    hass.states.async_set("camera.a", "idle", {"friendly_name": "Kiemas - Vartai"})
    await _options(hass, entry, "pip", {"pip_camera": "camera.a", "pip_corner": "top_left", "learn": True})
    got = await (await asyncio.wait_for(wait, 2)).json()
    assert got["items"][0]["learn"] is True and "learn" not in entry.options
    got = await (await client.get(url, headers=AUTH)).json()
    assert got["pip"] == {"camera": "camera.a", "name": "Vartai", "corner": "top_left", "size": "medium"}
    assert (await client.get("/api/namai_tv/camera/camera.a", headers=AUTH)).status == 502  # Allowed, but not real.
    # New settings reach the TV without waiting for a message.
    wait = asyncio.create_task(client.get(f"{url}?after={got['last']}", headers=AUTH))
    await asyncio.sleep(0.1)
    await _options(hass, entry, "pip", {"learn": False})
    got = await (await asyncio.wait_for(wait, 2)).json()
    assert got["pip"] is None and got["items"] == []


async def test_apps_can_be_dragged(hass, tv):
    _, entry = tv
    r = await hass.config_entries.options.async_init(entry.entry_id)
    r = await hass.config_entries.options.async_configure(r["flow_id"], {"next_step_id": "apps"})
    selector = next(iter(r["data_schema"].schema.values()))
    assert selector.serialize()["selector"]["select"]["reorder"] is True


async def test_notices(hass, tv, monkeypatch):
    client, entry = tv
    url = "/api/namai_tv/notices"
    await hass.services.async_call("namai_tv", "show_notification", {"message": "sena"}, blocking=True)
    assert (await client.get(url)).status == 401
    first = await (await client.get(url, headers=AUTH)).json()
    assert first["items"] == []
    wait = asyncio.create_task(client.get(f"{url}?after={first['last']}", headers=AUTH))
    await asyncio.sleep(0.2)
    assert not wait.done()
    assert (await client.get("/api/namai_tv/camera/camera.a", headers=AUTH)).status == 403
    await hass.services.async_call(
        "namai_tv", "show_notification",
        {"title": "Priekis", "message": "Žmogus", "camera": "camera.a", "tv": entry.entry_id}, blocking=True)
    got = await (await asyncio.wait_for(wait, 2)).json()
    assert got["last"] == got["items"][0]["id"] > first["last"]
    assert got["items"][0] == {"id": got["last"], "title": "Priekis", "message": "Žmogus", "icon": "",
                               "camera": "camera.a", "duration": 20, "buttons": []}
    # Its camera is open for as long as the message lives (502: this test has no such camera).
    assert (await client.get("/api/namai_tv/camera/camera.a", headers=AUTH)).status == 502
    monkeypatch.setattr("custom_components.namai_tv.hub.NOTICE_TTL", -30)
    assert (await client.get("/api/namai_tv/camera/camera.a", headers=AUTH)).status == 403
    with pytest.raises(Exception, match="No such"):
        await hass.services.async_call("namai_tv", "show_notification", {"message": "x", "tv": "?"}, blocking=True)


async def test_background(hass, tv, tmp_path):
    from io import BytesIO

    from PIL import Image

    client, entry = tv
    hass.config.media_dirs = {"local": str(tmp_path)}
    assert (await client.get("/api/namai_tv/photo", headers=AUTH)).status == 404
    await _options(hass, entry, "look", {"background": "photo"})
    folder = tmp_path / "namai_tv"
    assert folder.is_dir()
    assert (await client.get("/api/namai_tv/photo", headers=AUTH)).status == 404
    (folder / "broken.jpg").write_bytes(b"no")
    Image.new("RGB", (3000, 4000), "red").save(folder / "a.JPG", "JPEG")
    r = await client.get("/api/namai_tv/photo", headers=AUTH)
    assert r.status == 200 and Image.open(BytesIO(await r.read())).size == (1920, 1080)

    await _options(hass, entry, "look", {"background": "weather"})
    rev = entry.runtime_data.rev
    hass.states.async_set("sun.sun", "above_horizon", {"elevation": 20, "rising": True})
    await hass.async_block_till_done()
    assert entry.runtime_data.rev == rev + 1 and entry.runtime_data.snapshot()["phase"] == "day"
    hass.states.async_set("sun.sun", "above_horizon", {"elevation": 21, "rising": True})
    await hass.async_block_till_done()
    assert entry.runtime_data.rev == rev + 1


async def test_migration(hass):
    from pytest_homeassistant_custom_component.common import MockConfigEntry

    assert await async_setup_component(hass, "http", {})
    entry = MockConfigEntry(
        domain="namai_tv", version=1, minor_version=2, data={"device_id": "x", "secret_hash": "y"},
        options={"rows": ["scenes", "apps", "watch", "cameras"], "jellyfin_user": "u"})
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    assert entry.options == {"rows": ["scenes", "apps", "cameras"]} and entry.minor_version == 3


def _release(tag, app, needs):
    name = f"namai-tv-{app}-needs-{needs}.apk"
    base = "https://github.com/nojusu/namai-tv/releases"
    return {"html_url": f"{base}/tag/{tag}", "draft": False, "prerelease": tag.startswith("tv"),
            "assets": [{"name": "namai_tv.zip", "browser_download_url": "x"},
                       {"name": name, "browser_download_url": f"{base}/download/{tag}/{name}"}]}


async def test_app_update(hass, tv, aioclient_mock):
    from custom_components.namai_tv.const import RELEASES_URL
    from custom_components.namai_tv.releases import newest
    from homeassistant.exceptions import HomeAssistantError
    from homeassistant.helpers import entity_registry as er

    client, entry = tv
    hub = entry.runtime_data
    entity_id = next(e.entity_id for e in er.async_entries_for_config_entry(er.async_get(hass), entry.entry_id) if e.domain == "update")
    assert (await client.get("/api/namai_tv/app", headers=AUTH)).status == 404

    # An app for a newer integration is not offered.
    releases = [_release("v99.0.0", "99.0.0", "99.0.0"), _release("tv-9.10.0", "9.10.0", "0.7.0"), _release("v0.7.0", "9.9.0", "0.7.0")]
    assert newest(releases, "0.7.0").version == "9.10.0" and newest(releases[:1], "0.7.0") is None
    evil = _release("v1", "50.0.0", "0.1.0")
    evil["assets"][1]["browser_download_url"] = "https://example.com/namai-tv-50.0.0-needs-0.1.0.apk"
    assert newest([evil], "0.7.0") is None

    aioclient_mock.get(RELEASES_URL, json=releases)
    aioclient_mock.get(releases[1]["assets"][1]["browser_download_url"], content=b"online")
    hub.bundled = ("9.9.0", b"bundled")
    hub.releases.async_set_updated_data(await hub.releases._real())
    install = lambda: hass.services.async_call("update", "install", {"entity_id": entity_id}, blocking=True)  # noqa: E731

    async def update(version, body):
        first = await (await client.get("/api/namai_tv/notices?version=0.5.0", headers=AUTH)).json()
        await hass.async_block_till_done()
        state = hass.states.get(entity_id)
        assert state.state == "on" and state.attributes["installed_version"] == "0.5.0"
        assert state.attributes["latest_version"] == version
        wait = asyncio.create_task(client.get(f"/api/namai_tv/notices?after={first['last']}&version=0.5.0", headers=AUTH))
        await asyncio.sleep(0.1)
        running = asyncio.create_task(install())
        assert (await (await asyncio.wait_for(wait, 2)).json())["items"][0]["update"] is True
        assert (await client.get("/api/namai_tv/app")).status == 401
        r = await client.get("/api/namai_tv/app", headers=AUTH)
        assert r.status == 200 and await r.read() == body
        assert not running.done() and hass.states.get(entity_id).attributes["in_progress"] is True
        # The new app starts and says who it is.
        await client.get(f"/api/namai_tv/notices?version={version}", headers=AUTH)
        await asyncio.wait_for(running, 2)
        await hass.async_block_till_done()
        assert hass.states.get(entity_id).state == "off" and hub.app is None

    await update("9.10.0", b"online")
    # Without GitHub the bundled one is still there.
    hub.releases.async_set_updated_data(None)
    await update("9.9.0", b"bundled")

    hub.bundled = ("9.9.1", b"x")
    hub._seen = float("-inf")
    with pytest.raises(HomeAssistantError):
        await install()
    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_question(hass, tv):
    client, entry = tv
    ask = lambda **kw: hass.async_create_task(hass.services.async_call(  # noqa: E731
        "namai_tv", "show_notification", {"message": "Keisti?", "buttons": ["Taip", "Ne"], **kw},
        blocking=True, return_response=True))
    # Nobody is asked while the TV is away.
    assert await asyncio.wait_for(ask(), 2) == {"button": None}
    last = (await (await client.get("/api/namai_tv/notices", headers=AUTH)).json())["last"]
    for index, expected in ((0, "Taip"), (1, "Ne"), (-1, None), (7, None)):
        question = ask()
        got = await (await client.get(f"/api/namai_tv/notices?after={last}", headers=AUTH)).json()
        last = got["last"]
        assert got["items"][0]["buttons"] == ["Taip", "Ne"] and got["items"][0]["duration"] == 20
        body = {"id": last, "button": index}
        assert (await client.post("/api/namai_tv/answer", json=body)).status == 401
        assert await (await client.post("/api/namai_tv/answer", json=body, headers=AUTH)).json() == {"taken": True}
        assert await asyncio.wait_for(question, 2) == {"button": expected}
        assert await (await client.post("/api/namai_tv/answer", json=body, headers=AUTH)).json() == {"taken": False}
    await hass.services.async_call("namai_tv", "show_notification", {"message": "x", "buttons": ["A"]}, blocking=True)
    assert not entry.runtime_data._answers


async def test_open_app(hass, tv):
    from homeassistant.exceptions import ServiceValidationError
    from homeassistant.helpers import entity_registry as er

    client, entry = tv
    await client.post("/api/namai_tv/apps", json={"apps": [{"id": "org.jellyfin.androidtv", "name": "Jellyfin"}]}, headers=AUTH)
    sensor = next(e.entity_id for e in er.async_entries_for_config_entry(er.async_get(hass), entry.entry_id) if e.domain == "sensor")
    assert hass.states.get(sensor).state == "unknown"
    url = "/api/namai_tv/foreground"
    assert (await client.post(url, json={"app": "org.jellyfin.androidtv"})).status == 401
    assert (await client.post(url, json={"app": "a b"}, headers=AUTH)).status == 400
    for app, state in (("org.jellyfin.androidtv", "Jellyfin"), ("lt.nojus.namai", "Namai TV"), ("x.y", "x.y"), ("", "unknown")):
        assert (await client.post(url, json={"app": app}, headers=AUTH)).status == 200
        assert hass.states.get(sensor).state == state
    first = await (await client.get("/api/namai_tv/notices?app=org.jellyfin.androidtv", headers=AUTH)).json()
    assert hass.states.get(sensor).state == "Jellyfin"

    await hass.services.async_call("namai_tv", "open_app", {"app": "jellyfin"}, blocking=True)
    got = await (await client.get(f"/api/namai_tv/notices?after={first['last']}", headers=AUTH)).json()
    assert got["items"][0]["open"] == "org.jellyfin.androidtv"
    with pytest.raises(ServiceValidationError):
        await hass.services.async_call("namai_tv", "open_app", {"app": "Netflix"}, blocking=True)
