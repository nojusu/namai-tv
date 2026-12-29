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
