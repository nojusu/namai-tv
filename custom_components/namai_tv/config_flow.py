"""Pairing and options."""

from __future__ import annotations

from typing import Any

from homeassistant.config_entries import (
    ConfigEntry,
    ConfigFlow,
    ConfigFlowResult,
    OptionsFlow,
)
from homeassistant.core import callback
from homeassistant.helpers import selector as sel

from .const import (
    BACKGROUNDS,
    CONF_DEVICE_ID,
    CONF_INSTALLED,
    CONF_SECRET_HASH,
    CORNERS,
    DEFAULT_ACCENT,
    DOMAIN,
    OPT_ACCENT,
    OPT_APPS,
    OPT_BACKGROUND,
    OPT_CAMERAS,
    OPT_DASHBOARD,
    OPT_DASHBOARD_NAME,
    OPT_DASHBOARD_USER,
    OPT_LIGHTS,
    OPT_OUTDOOR,
    OPT_PIP_CAMERA,
    OPT_PIP_CORNER,
    OPT_PIP_SIZE,
    OPT_ROWS,
    OPT_SCENES,
    OPT_STATUS,
    OPT_WEATHER,
    ROWS,
    SIZES,
    vol,
)
from .http import async_register, async_take_pending


class NamaiTvConfigFlow(ConfigFlow, domain=DOMAIN):
    """The TV shows a code, the user types it here."""

    VERSION = 1
    MINOR_VERSION = 3

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        async_register(self.hass)
        errors: dict[str, str] = {}
        if user_input is not None:
            code = user_input["code"].replace(" ", "")
            if tv := async_take_pending(self.hass, code):
                await self.async_set_unique_id(tv["id"])
                data = {CONF_DEVICE_ID: tv["id"], CONF_SECRET_HASH: tv["secret_hash"]}
                self.hass.data[DOMAIN]["pending"].pop(tv["id"], None)
                # The same TV after a reinstall keeps its options.
                self._abort_if_unique_id_configured(updates=data)
                return self.async_create_entry(title=tv["name"], data=data)
            errors["base"] = "wrong_code"
        return self.async_show_form(
            step_id="user", data_schema=vol.Schema({vol.Required("code"): str}), errors=errors
        )

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return NamaiTvOptionsFlow()


def _entities(*domains: str, multiple: bool = True) -> sel.EntitySelector:
    config = sel.EntitySelectorConfig(domain=list(domains), multiple=multiple)
    if multiple:
        config["reorder"] = True
    return sel.EntitySelector(config)


class _OrderedSelect(sel.SelectSelector):
    """The frontend can reorder the choices by dragging, but the backend has no option for it."""

    def serialize(self) -> dict[str, Any]:
        return {"selector": {self.selector_type: {**self.config, "reorder": True}}}


def _choice(options: list[str], translation_key: str) -> sel.SelectSelector:
    return sel.SelectSelector(
        sel.SelectSelectorConfig(
            options=options, mode=sel.SelectSelectorMode.DROPDOWN, translation_key=translation_key
        )
    )


class NamaiTvOptionsFlow(OptionsFlow):
    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        return self.async_show_menu(step_id="init", menu_options=["apps", "home", "pip", "look"])

    def _step(
        self,
        step: str,
        schema: dict[Any, Any],
        user_input: dict[str, Any] | None,
        drop: str | None = None,
    ) -> ConfigFlowResult:
        options = {k: v for k, v in self.config_entry.options.items() if k != drop}
        if user_input is not None:
            keys = {str(k) for k in schema}
            kept = {k: v for k, v in options.items() if k not in keys}
            return self.async_create_entry(data={**kept, **user_input})
        return self.async_show_form(
            step_id=step,
            data_schema=self.add_suggested_values_to_schema(vol.Schema(schema), options),
        )

    async def async_step_apps(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        installed: dict[str, str] = self.config_entry.data.get(CONF_INSTALLED) or {}
        # A chosen app that was removed from the TV stays selectable, or the form could not be saved.
        for package in self.config_entry.options.get(OPT_APPS) or []:
            installed = {package: package, **installed}
        choices = [
            sel.SelectOptionDict(value=k, label=v)
            for k, v in sorted(installed.items(), key=lambda i: i[1].casefold())
        ]
        schema = {
            vol.Optional(OPT_APPS): _OrderedSelect(
                sel.SelectSelectorConfig(
                    options=choices, multiple=True, mode=sel.SelectSelectorMode.DROPDOWN
                )
            )
        }
        return self._step("apps", schema, user_input)

    async def async_step_home(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        schema = {
            vol.Optional(OPT_WEATHER): _entities("weather", multiple=False),
            vol.Optional(OPT_OUTDOOR): sel.EntitySelector(
                sel.EntitySelectorConfig(domain="sensor", device_class="temperature")
            ),
            vol.Optional(OPT_STATUS): _entities(
                "alarm_control_panel",
                "binary_sensor",
                "climate",
                "cover",
                "lock",
                "person",
                "sensor",
                "vacuum",
            ),
            vol.Optional(OPT_SCENES): _entities("scene", "script"),
            vol.Optional(OPT_LIGHTS): _entities("light", "switch"),
            vol.Optional(OPT_CAMERAS): _entities("camera"),
        }
        return self._step("home", schema, user_input)

    async def async_step_pip(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        chosen = self.config_entry.options.get(OPT_PIP_CAMERA)
        if user_input is not None and user_input.pop("learn", False):
            if user_input.get(OPT_PIP_CAMERA):
                self.config_entry.runtime_data.async_notify({"learn": True})
        schema = {
            vol.Optional(OPT_PIP_CAMERA): _entities("camera", multiple=False),
            vol.Optional(OPT_PIP_CORNER, default=CORNERS[0]): _choice(CORNERS, "corner"),
            vol.Optional(OPT_PIP_SIZE, default=SIZES[0]): _choice(SIZES, "size"),
            vol.Optional("learn", default=not chosen): sel.BooleanSelector(),
        }
        return self._step("pip", schema, user_input)

    async def async_step_look(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        users = [
            sel.SelectOptionDict(value=u.id, label=u.name or u.id)
            for u in await self.hass.auth.async_get_users()
            if u.is_active and not u.system_generated and not u.is_admin
        ]
        # A user who was removed or became an administrator is dropped, or the form could not be saved.
        chosen = self.config_entry.options.get(OPT_DASHBOARD_USER)
        known = any(u["value"] == chosen for u in users)
        schema = {
            vol.Optional(OPT_ACCENT, default=DEFAULT_ACCENT): sel.ColorRGBSelector(),
            vol.Optional(OPT_BACKGROUND, default=BACKGROUNDS[0]): _choice(BACKGROUNDS, "background"),
            vol.Optional(OPT_ROWS, default=ROWS): _OrderedSelect(
                sel.SelectSelectorConfig(
                    options=ROWS,
                    multiple=True,
                    mode=sel.SelectSelectorMode.DROPDOWN,
                    translation_key="rows",
                )
            ),
            vol.Optional(OPT_DASHBOARD): sel.TextSelector(),
            vol.Optional(OPT_DASHBOARD_NAME): sel.TextSelector(),
            vol.Optional(OPT_DASHBOARD_USER): sel.SelectSelector(
                sel.SelectSelectorConfig(options=users, mode=sel.SelectSelectorMode.DROPDOWN)
            ),
        }
        return self._step("look", schema, user_input, drop=None if known else OPT_DASHBOARD_USER)
