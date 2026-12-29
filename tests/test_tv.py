"""The TV's whole path: pair, pick entities, follow changes, act."""

import asyncio

import pytest
from homeassistant.config_entries import SOURCE_USER
from homeassistant.setup import async_setup_component
from pytest_homeassistant_custom_component.common import async_mock_service

SECRET = "ab" * 32
AUTH = {"Authorization": f"NamaiTV {SECRET}"}
BODY = {"id": "cd" * 16, "secret": SECRET, "code": "123456", "name": "Svetainė"}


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


class FakeJellyfin:
    """Answers like Jellyfin; the app on the TV shows up only after it was opened."""

    def __init__(self):
        self.now = None
        self.played = []
        self.active = 0
        self.ip = "127.0.0.1"
        self.extra = []

    def get_users(self):
        return [{"Id": "u1", "Name": "Nojus"}]

    def _get(self, path, params):
        if path == "Users/u1/Items":
            return {
                "Items": [
                    {"Id": "a" * 32, "Type": "Movie", "Name": "Filmas", "RunTimeTicks": 72_000_000_000,
                     "BackdropImageTags": ["x"], "UserData": {"PlaybackPositionTicks": 36_000_000_000}},
                    {"Id": "b" * 32, "Type": "Episode", "Name": "Pilot", "SeriesName": "Serialas", "SeriesId": "s1",
                     "ParentIndexNumber": 1, "IndexNumber": 2, "ImageTags": {}, "UserData": {}},
                ]
            }
        assert path == "Shows/NextUp"
        return {"Items": [
            {"Id": "c" * 32, "Type": "Episode", "Name": "x", "SeriesId": "s1", "SeriesName": "Serialas"},
            {"Id": "d" * 32, "Type": "Episode", "Name": "x", "SeriesId": "s2", "SeriesName": "Kitas"},
        ]}

    def artwork(self, item, kind, width):
        return f"http://jelly.test/{item}/{kind}"

    def sessions(self, handler="", action="GET", params=None):
        if action == "POST":
            self.played.append((handler, params))
            if len(self.played) > 1:  # The first command comes before the app listens.
                self.now = {"Id": params["itemIds"]}
            return None
        self.active += 1
        return [
            {"Id": "other", "Client": "Jellyfin Android TV", "RemoteEndPoint": "192.168.0.62"},
            {"Id": "tv", "Client": "Jellyfin Android TV", "RemoteEndPoint": self.ip,
             "LastActivityDate": str(self.active), "NowPlayingItem": self.now},
            *self.extra,
        ]


@pytest.fixture
async def jelly(hass, monkeypatch):
    from types import SimpleNamespace

    from custom_components.namai_tv import watch

    fake = FakeJellyfin()
    coordinator = SimpleNamespace(user_id="u1", api_client=SimpleNamespace(jellyfin=fake))
    monkeypatch.setattr(watch, "_coordinator", lambda hass: coordinator)
    real = asyncio.sleep
    monkeypatch.setattr(watch.asyncio, "sleep", lambda s: real(0))
    return fake


async def test_watch(hass, jelly, tv, aioclient_mock):
    client, entry = tv
    snap = await (await client.get("/api/namai_tv/live?rev=0", headers=AUTH)).json()
    for _ in range(3):
        if snap["watch"]:
            break
        snap = await (await client.get(f"/api/namai_tv/live?rev={snap['rev']}", headers=AUTH)).json()
    film, part, following = snap["watch"]
    assert film["title"] == "Filmas" and film["progress"] == 0.5 and film["minutes"] == 60 and film["image"]
    assert (part["title"], part["season"], part["episode"], part["image"]) == ("Serialas", 1, 2, False)
    assert following["title"] == "Kitas"  # The series being watched is not repeated.

    aioclient_mock.get(f"http://jelly.test/{'a' * 32}/Backdrop", content=b"img", headers={"Content-Type": "image/jpeg"})
    r = await client.get(f"/api/namai_tv/poster/{'a' * 32}", headers=AUTH)
    assert r.status == 200 and await r.read() == b"img"
    assert (await client.get(f"/api/namai_tv/poster/{'e' * 32}", headers=AUTH)).status == 404
    assert (await client.get(f"/api/namai_tv/poster/{'a' * 32}")).status == 401

    assert (await client.post("/api/namai_tv/watch", json={"id": "a" * 32}, headers=AUTH)).status == 200
    await hass.async_block_till_done(wait_background_tasks=True)
    # Only this TV is told, from where it was stopped, and again if it did not listen yet.
    assert jelly.played == [("/tv/Playing", {"playCommand": "PlayNow", "itemIds": "a" * 32,
                                             "startPositionTicks": 36_000_000_000})] * 2
    assert (await client.post("/api/namai_tv/watch", json={"id": "e" * 32}, headers=AUTH)).status == 404

    await _options(hass, entry, "watch", {"jellyfin_user": "u1"})


async def test_watch_unknown_tv(hass, jelly, tv, monkeypatch):
    """Nothing is played if the TV cannot be told apart from others."""
    from custom_components.namai_tv import watch

    client, entry = tv
    monkeypatch.setattr(watch, "_START_TIMEOUT", 0.2)
    await entry.runtime_data.watch.async_refresh()
    jelly.extra = [{"Id": "x", "Client": "Jellyfin Android TV", "RemoteEndPoint": jelly.ip}]
    await client.post("/api/namai_tv/watch", json={"id": "a" * 32}, headers=AUTH)
    await hass.async_block_till_done(wait_background_tasks=True)
    assert jelly.played == []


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
                               "camera": "camera.a", "duration": 20}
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
        domain="namai_tv", version=1, minor_version=1, data={"device_id": "x", "secret_hash": "y"},
        options={"rows": ["scenes", "apps", "cameras"]})
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    assert entry.options["rows"] == ["scenes", "apps", "watch", "cameras"] and entry.minor_version == 2
