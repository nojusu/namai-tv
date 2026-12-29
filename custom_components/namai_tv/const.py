"""Constants for Namai TV."""

try:  # Home Assistant 2026.12 validates with probatio, older ones with voluptuous.
    import probatio as vol  # noqa: F401
except ImportError:
    import voluptuous as vol  # noqa: F401

DOMAIN = "namai_tv"

CONF_DEVICE_ID = "device_id"
CONF_SECRET_HASH = "secret_hash"
CONF_INSTALLED = "installed_apps"

OPT_APPS = "apps"
OPT_SCENES = "scenes"
OPT_LIGHTS = "lights"
OPT_CAMERAS = "cameras"
OPT_STATUS = "status"
OPT_WEATHER = "weather"
OPT_ROWS = "rows"
OPT_ACCENT = "accent"
OPT_DASHBOARD = "dashboard"
OPT_DASHBOARD_NAME = "dashboard_name"
OPT_DASHBOARD_USER = "dashboard_user"
OPT_BACKGROUND = "background"
OPT_JELLYFIN_USER = "jellyfin_user"

ROWS = ["apps", "watch", "scenes", "lights", "cameras"]
BACKGROUNDS = ["color", "weather", "photo"]
DEFAULT_ACCENT = [93, 213, 251]

PAIR_TTL = 600
PAIR_MAX = 5
LIVE_TIMEOUT = 25
NOTICE_TTL = 60
WATCH_EVERY = 30

PHOTO_FOLDER = "namai_tv"
SERVICE_SHOW = "show_notification"
