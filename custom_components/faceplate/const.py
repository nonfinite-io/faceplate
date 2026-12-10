"""Constants for the faceplate integration."""

DOMAIN = "faceplate"

CONF_REPOSITORY = "repository"
CONF_TOKEN = "token"
CONF_INTERVAL_HOURS = "interval_hours"

DEFAULT_REPOSITORY = "nonfinite-io/faceplate"
DEFAULT_INTERVAL_HOURS = 6

# In Home Assistant's config folder, outside www: only the view in http.py hands these files out, to a logged-in caller.
STORE_FOLDER = "faceplate"
API_PATH = "/api/faceplate"

# Up to 0.3.1 the files lay in www/faceplate, readable without a login. Tablets from this version on don't need them.
LEGACY_WWW_FOLDER = "faceplate"
FIRST_VERSION_WITH_LOGIN = (0, 3, 2)
MANIFEST_NAME = "latest.json"

# Settings backups the tablets send: <config>/faceplate/backups/<device id>/<time>.json, the newest BACKUPS_KEPT each.
BACKUP_FOLDER = "backups"
BACKUPS_KEPT = 20
MAX_BACKUP_BYTES = 256 * 1024
# Sent when a tablet stored a backup, so the backup sensors read the folder again.
SIGNAL_BACKUPS = "faceplate_backups_changed"

# While the app was called Home Kiosk its integration kept everything in <config>/homekiosk.
LEGACY_STORE_FOLDER = "homekiosk"

SERVICE_DELETE_BACKUP = "delete_backup"
ATTR_DEVICE_ID = "device_id"
ATTR_NAME = "name"
