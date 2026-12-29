"""Constants for Namai TV."""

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

ROWS = ["apps", "scenes", "lights", "cameras"]
DEFAULT_ACCENT = [93, 213, 251]

PAIR_TTL = 600
PAIR_MAX = 5
LIVE_TIMEOUT = 25
