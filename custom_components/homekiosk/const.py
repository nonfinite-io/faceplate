"""Constants for the Home Kiosk integration."""

DOMAIN = "homekiosk"

CONF_REPOSITORY = "repository"
CONF_TOKEN = "token"
CONF_INTERVAL_HOURS = "interval_hours"

DEFAULT_REPOSITORY = "ryanpie86/Android-Home-Kiosk"
DEFAULT_INTERVAL_HOURS = 6

# In Home Assistant's config folder, outside www: only the view in http.py hands these files out, to a logged-in caller.
STORE_FOLDER = "homekiosk"
API_PATH = "/api/homekiosk"

# Up to 0.3.1 the files lay in www/homekiosk, readable without a login. Tablets from this version on don't need them.
LEGACY_WWW_FOLDER = "homekiosk"
FIRST_VERSION_WITH_LOGIN = (0, 3, 2)
MANIFEST_NAME = "latest.json"

# Settings backups the tablets send: <config>/homekiosk/backups/<device id>/<time>.json, the newest BACKUPS_KEPT each.
BACKUP_FOLDER = "backups"
BACKUPS_KEPT = 20
MAX_BACKUP_BYTES = 256 * 1024
# Sent when a tablet stored a backup, so the backup sensors read the folder again.
SIGNAL_BACKUPS = "homekiosk_backups_changed"

SERVICE_DELETE_BACKUP = "delete_backup"
ATTR_DEVICE_ID = "device_id"
ATTR_NAME = "name"
