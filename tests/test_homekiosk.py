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
    """A config folder of our own; the files go in <config>/homekiosk, not in www."""
    hass.config.config_dir = str(tmp_path)
    return tmp_path / "homekiosk"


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


async def test_the_files_need_a_login(hass, www, github, hass_client, hass_client_no_auth, tmp_path):
    """Nothing goes into www, and /api/homekiosk/ answers a caller with an access token only."""
    await _setup(hass)
    assert not (tmp_path / "www").exists()

    anyone = await hass_client_no_auth()
    for name in ("latest.json", "homekiosk-1.2.3.apk"):
        assert (await anyone.get(f"/api/homekiosk/{name}")).status == 401
        assert (await anyone.get(f"/local/homekiosk/{name}")).status == 404

    client = await hass_client()
    response = await client.get("/api/homekiosk/latest.json")
    assert response.status == 200
    assert (await response.json())["version"] == "1.2.3"
    response = await client.get("/api/homekiosk/homekiosk-1.2.3.apk")
    assert await response.read() == APK
    # Only the files the integration writes: no other name, no way out of the folder.
    (www / "notes.txt").write_text("private")
    for name in ("notes.txt", "homekiosk-9.9.9.apk", "latest.json.part", "homekiosk-1.2.3.apk.part"):
        assert (await client.get(f"/api/homekiosk/{name}")).status == 404
    assert (await client.get("/api/homekiosk/..%2Fsecrets.yaml")).status in (400, 404)


def _tablet(hass, name, version):
    entry = er.async_get(hass).async_get_or_create("update", "mqtt", f"homekiosk_{name}_update", suggested_object_id=name)
    if version is not None:
        hass.states.async_set(entry.entity_id, "off", {"installed_version": version})


def _old_public_files(tmp_path):
    public = tmp_path / "www" / "homekiosk"
    public.mkdir(parents=True)
    (public / "homekiosk-0.3.1.apk").write_bytes(b"old")
    (public / "latest.json").write_text("{}")
    return public


async def test_old_public_files_go_once_the_tablets_log_in(hass, www, github, tmp_path):
    public = _old_public_files(tmp_path)
    (tmp_path / "www" / "floorplan.png").write_bytes(b"not ours")
    _tablet(hass, "kitchen", "0.3.2")
    _tablet(hass, "hall", "1.0.0")
    await _setup(hass)
    assert not public.exists()
    assert (tmp_path / "www" / "floorplan.png").exists()
    assert (www / "homekiosk-1.2.3.apk").exists()


@pytest.mark.parametrize("versions", [[], ["0.3.1"], ["0.3.2", "0.3.1"], ["0.3.2", None], ["0.3.2", "unknown"]])
async def test_old_public_files_stay_while_a_tablet_needs_them(hass, www, github, tmp_path, versions):
    public = _old_public_files(tmp_path)
    for number, version in enumerate(versions):
        _tablet(hass, f"tablet{number}", version)
    await _setup(hass)
    assert sorted(os.listdir(public)) == ["homekiosk-0.3.1.apk", "latest.json"]
