"""Constants for the Home Kiosk integration."""

DOMAIN = "homekiosk"

CONF_REPOSITORY = "repository"
CONF_TOKEN = "token"
CONF_INTERVAL_HOURS = "interval_hours"

DEFAULT_REPOSITORY = "ryanpie86/fire-10-hd-kiosk"
DEFAULT_INTERVAL_HOURS = 6

# Served by Home Assistant as /local/homekiosk/, which is where the tablet looks for latest.json.
WWW_FOLDER = "homekiosk"
MANIFEST_NAME = "latest.json"
