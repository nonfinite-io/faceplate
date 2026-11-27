"""The Home Kiosk integration against a fake GitHub."""

import hashlib
import json
import os

import pytest
from pytest_homeassistant_custom_component.common import MockConfigEntry

from custom_components.homekiosk.const import DOMAIN
from custom_components.homekiosk.release import NoApkError, parse_release
from homeassistant.config_entries import SOURCE_USER
from homeassistant.data_entry_flow import FlowResultType
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import entity_registry as er

from .conftest import APK, ASSET, LATEST, REPO, STORE, release_json

DATA = {"repository": REPO, "token": "", "interval_hours": 6}


@pytest.fixture
def www(hass, tmp_path):
    """A config folder of our own, without www yet."""
    hass.config.config_dir = str(tmp_path)
    return tmp_path / "www" / "homekiosk"


async def _setup(hass, data=DATA):
    entry = MockConfigEntry(domain=DOMAIN, data=data, title="Home Kiosk updates")
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    return entry


def test_parse_release():
    release = parse_release(release_json())
    assert (release.tag, release.version, release.apk_name) == ("v1.2.3", "1.2.3", "homekiosk-1.2.3.apk")
    assert release.sha256 == hashlib.sha256(APK).hexdigest()
    assert release.notes == "What changed"
    assert parse_release(release_json(digest=False)).sha256 is None
    with pytest.raises(NoApkError):
        parse_release({"tag_name": "v1", "assets": [{"name": "SHA256SUMS", "url": "x"}]})


async def test_downloads_the_release(hass, www, github):
    (www).mkdir(parents=True)
    (www / "homekiosk-1.0.0.apk").write_bytes(b"old")
    await _setup(hass)

    assert (www / "homekiosk-1.2.3.apk").read_bytes() == APK
    assert json.loads((www / "latest.json").read_text()) == {
        "version": "1.2.3",
        "apk": "homekiosk-1.2.3.apk",
        "sha256": hashlib.sha256(APK).hexdigest(),
        "notes": "What changed",
    }
    assert sorted(os.listdir(www)) == ["homekiosk-1.2.3.apk", "latest.json"]
    assert hass.states.get("sensor.home_kiosk_updates_downloaded_version").state == "1.2.3"


async def test_token_goes_to_github_only(hass, www, github):
    await _setup(hass, {**DATA, "token": "secret"})
    sent = {str(url): headers for _method, url, _data, headers in github.mock_calls}
    assert sent[LATEST]["Authorization"] == "Bearer secret"
    assert sent[ASSET]["Authorization"] == "Bearer secret"
    assert "Authorization" not in sent[STORE]


async def test_no_second_download_and_check_now(hass, www, github):
    await _setup(hass)
    calls = github.call_count
    button = "button.home_kiosk_updates_check_for_new_release"

    await hass.services.async_call("button", "press", {"entity_id": button}, blocking=True)
    assert github.call_count == calls + 1  # only asked for the newest release

    github.clear_requests()
    new = b"a newer apk"
    github.get(LATEST, json=release_json("1.3.0", new))
    github.get(ASSET, content=new)  # no redirect: GitHub may also answer directly
    await hass.services.async_call("button", "press", {"entity_id": button}, blocking=True)
    assert (www / "homekiosk-1.3.0.apk").read_bytes() == new
    assert not (www / "homekiosk-1.2.3.apk").exists()
    assert hass.states.get("sensor.home_kiosk_updates_downloaded_version").state == "1.3.0"


async def test_a_damaged_download_is_not_offered(hass, www, github):
    await _setup(hass)
    github.clear_requests()
    github.get(LATEST, json=release_json("1.3.0", b"the real one"))
    github.get(ASSET, content=b"the wrong one")
    with pytest.raises(HomeAssistantError):
        await hass.services.async_call(
            "button", "press", {"entity_id": "button.home_kiosk_updates_check_for_new_release"}, blocking=True
        )
    assert json.loads((www / "latest.json").read_text())["version"] == "1.2.3"
    assert sorted(os.listdir(www)) == ["homekiosk-1.2.3.apk", "latest.json"]


async def test_tablets_are_told(hass, www, github):
    registry = er.async_get(hass)
    registry.async_get_or_create("button", "mqtt", "homekiosk_abc123_check_update", suggested_object_id="tablet_check")
    registry.async_get_or_create("button", "mqtt", "homekiosk_abc123_reload", suggested_object_id="tablet_reload")
    pressed = []

    async def press(call):
        pressed.append(call.data["entity_id"])

    hass.services.async_register("button", "press", press)
    await _setup(hass)
    assert pressed == [["button.tablet_check"]]


async def test_config_flow(hass, www, aioclient_mock):
    result = await hass.config_entries.flow.async_init(DOMAIN, context={"source": SOURCE_USER})
    assert result["type"] is FlowResultType.FORM

    aioclient_mock.get(LATEST, status=404)
    result = await hass.config_entries.flow.async_configure(
        result["flow_id"], {"repository": REPO, "interval_hours": 6}
    )
    assert result["errors"] == {"base": "not_found"}

    aioclient_mock.clear_requests()
    aioclient_mock.get(LATEST, status=401)
    result = await hass.config_entries.flow.async_configure(
        result["flow_id"], {"repository": REPO, "token": "bad", "interval_hours": 6}
    )
    assert result["errors"] == {"base": "invalid_auth"}

    result = await hass.config_entries.flow.async_configure(
        result["flow_id"], {"repository": "not a repository", "interval_hours": 6}
    )
    assert result["errors"] == {"base": "invalid_repository"}

    aioclient_mock.clear_requests()
    aioclient_mock.get(LATEST, json=release_json())
    aioclient_mock.get(ASSET, content=APK)
    result = await hass.config_entries.flow.async_configure(
        result["flow_id"], {"repository": f"https://github.com/{REPO}/", "token": " tok ", "interval_hours": 12}
    )
    assert result["type"] is FlowResultType.CREATE_ENTRY
    assert result["data"] == {"repository": REPO, "token": "tok", "interval_hours": 12}
    await hass.async_block_till_done()


async def test_options_change_the_settings(hass, www, github):
    entry = await _setup(hass)
    result = await hass.config_entries.options.async_init(entry.entry_id)
    assert result["type"] is FlowResultType.FORM
    result = await hass.config_entries.options.async_configure(
        result["flow_id"], {"repository": REPO, "token": "tok", "interval_hours": 24}
    )
    assert result["type"] is FlowResultType.CREATE_ENTRY
    await hass.async_block_till_done()
    assert entry.data == {"repository": REPO, "token": "tok", "interval_hours": 24}
    assert entry.runtime_data.update_interval.total_seconds() == 24 * 3600


async def test_local_is_served_without_a_restart(hass, www, github, hass_client):
    """www did not exist when Home Assistant started, so the integration has to serve /local/ itself."""
    await _setup(hass)
    client = await hass_client()
    response = await client.get("/local/homekiosk/latest.json")
    assert response.status == 200
    assert (await response.json())["version"] == "1.2.3"
    response = await client.get("/local/homekiosk/homekiosk-1.2.3.apk")
    assert await response.read() == APK
