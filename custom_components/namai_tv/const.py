"""Constants for Namai TV."""

try:  # Home Assistant 2026.12 validates with probatio, older ones with voluptuous.
    import probatio as vol  # noqa: F401
except ImportError:
    import voluptuous as vol  # noqa: F401

DOMAIN = "namai_tv"

CONF_DEVICE_ID = "device_id"
CONF_SECRET_HASH = "secret_hash"
CONF_INSTALLED = "installed_apps"
CONF_APP_VERSION = "app_version"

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
OPT_OUTDOOR = "outdoor"
OPT_PIP_CAMERA = "pip_camera"
OPT_PIP_CORNER = "pip_corner"
OPT_PIP_SIZE = "pip_size"

ROWS = ["apps", "scenes", "lights", "cameras"]
BACKGROUNDS = ["color", "weather", "photo"]
CORNERS = ["bottom_right", "top_right", "bottom_left", "top_left"]
SIZES = ["medium", "small", "large"]
DEFAULT_ACCENT = [93, 213, 251]

PAIR_TTL = 600
PAIR_MAX = 5
LIVE_TIMEOUT = 25
NOTICE_TTL = 60

PHOTO_FOLDER = "namai_tv"
SERVICE_SHOW = "show_notification"
SERVICE_OPEN = "open_app"
TV_PACKAGE = "lt.nojus.namai"

# Put in the release by GitHub, together with the integration.
APP_FILE = "app/namai-tv.apk"
APP_VERSION_FILE = "app/version.txt"
RELEASES_URL = "https://api.github.com/repos/nojusu/namai-tv/releases?per_page=20"
DOWNLOAD_URL = "https://github.com/nojusu/namai-tv/releases/download/"
APP_MAX_BYTES = 30 * 1024 * 1024
APP_SEEN = 90
APP_TIMEOUT = 300
