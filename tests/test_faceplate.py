"""The faceplate integration against a fake GitHub."""

import hashlib
import json
import os

import pytest
from pytest_homeassistant_custom_component.common import MockConfigEntry

from custom_components.faceplate.const import DOMAIN
from custom_components.faceplate.release import NoApkError, parse_release
from homeassistant.config_entries import SOURCE_USER
from homeassistant.data_entry_flow import FlowResultType
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import entity_registry as er

from .conftest import APK, ASSET, LATEST, REPO, STORE, release_json

DATA = {"repository": REPO, "token": "", "interval_hours": 6}


@pytest.fixture
def www(hass, tmp_path):
    """A config folder of our own; the files go in <config>/faceplate, not in www."""
    hass.config.config_dir = str(tmp_path)
    return tmp_path / "faceplate"


async def _setup(hass, data=DATA):
    entry = MockConfigEntry(domain=DOMAIN, data=data, title="faceplate updates")
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    return entry


def test_parse_release():
    release = parse_release(release_json())
    assert (release.tag, release.version, release.apk_name) == ("v1.2.3", "1.2.3", "faceplate-1.2.3.apk")
    assert release.sha256 == hashlib.sha256(APK).hexdigest()
    assert release.notes == "What changed"
    assert parse_release(release_json(digest=False)).sha256 is None
    with pytest.raises(NoApkError):
        parse_release({"tag_name": "v1", "assets": [{"name": "SHA256SUMS", "url": "x"}]})


async def test_downloads_the_release(hass, www, github):
    (www).mkdir(parents=True)
    (www / "faceplate-1.0.0.apk").write_bytes(b"old")
    await _setup(hass)

    assert (www / "faceplate-1.2.3.apk").read_bytes() == APK
    assert json.loads((www / "latest.json").read_text()) == {
        "version": "1.2.3",
        "apk": "faceplate-1.2.3.apk",
        "sha256": hashlib.sha256(APK).hexdigest(),
        "notes": "What changed",
    }
    assert sorted(os.listdir(www)) == ["faceplate-1.2.3.apk", "latest.json"]
    assert hass.states.get("sensor.faceplate_updates_downloaded_version").state == "1.2.3"


async def test_token_goes_to_github_only(hass, www, github):
    await _setup(hass, {**DATA, "token": "secret"})
    sent = {str(url): headers for _method, url, _data, headers in github.mock_calls}
    assert sent[LATEST]["Authorization"] == "Bearer secret"
    assert sent[ASSET]["Authorization"] == "Bearer secret"
    assert "Authorization" not in sent[STORE]


async def test_no_second_download_and_check_now(hass, www, github):
    await _setup(hass)
    calls = github.call_count
    button = "button.faceplate_updates_check_for_new_release"

    await hass.services.async_call("button", "press", {"entity_id": button}, blocking=True)
    assert github.call_count == calls + 1  # only asked for the newest release

    github.clear_requests()
    new = b"a newer apk"
    github.get(LATEST, json=release_json("1.3.0", new))
    github.get(ASSET, content=new)  # no redirect: GitHub may also answer directly
    await hass.services.async_call("button", "press", {"entity_id": button}, blocking=True)
    assert (www / "faceplate-1.3.0.apk").read_bytes() == new
    assert not (www / "faceplate-1.2.3.apk").exists()
    assert hass.states.get("sensor.faceplate_updates_downloaded_version").state == "1.3.0"


async def test_a_damaged_download_is_not_offered(hass, www, github):
    await _setup(hass)
    github.clear_requests()
    github.get(LATEST, json=release_json("1.3.0", b"the real one"))
    github.get(ASSET, content=b"the wrong one")
    with pytest.raises(HomeAssistantError):
        await hass.services.async_call(
            "button", "press", {"entity_id": "button.faceplate_updates_check_for_new_release"}, blocking=True
        )
    assert json.loads((www / "latest.json").read_text())["version"] == "1.2.3"
    assert sorted(os.listdir(www)) == ["faceplate-1.2.3.apk", "latest.json"]


async def test_tablets_are_told(hass, www, github):
    registry = er.async_get(hass)
    registry.async_get_or_create("button", "mqtt", "faceplate_abc123_check_update", suggested_object_id="tablet_check")
    registry.async_get_or_create("button", "mqtt", "faceplate_abc123_reload", suggested_object_id="tablet_reload")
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
    """Nothing goes into www, and /api/faceplate/ answers a caller with an access token only."""
    await _setup(hass)
    assert not (tmp_path / "www").exists()

    anyone = await hass_client_no_auth()
    for name in ("latest.json", "faceplate-1.2.3.apk"):
        assert (await anyone.get(f"/api/faceplate/{name}")).status == 401
        assert (await anyone.get(f"/local/faceplate/{name}")).status == 404

    client = await hass_client()
    response = await client.get("/api/faceplate/latest.json")
    assert response.status == 200
    assert (await response.json())["version"] == "1.2.3"
    response = await client.get("/api/faceplate/faceplate-1.2.3.apk")
    assert await response.read() == APK
    # Only the files the integration writes: no other name, no way out of the folder.
    (www / "notes.txt").write_text("private")
    for name in ("notes.txt", "faceplate-9.9.9.apk", "latest.json.part", "faceplate-1.2.3.apk.part"):
        assert (await client.get(f"/api/faceplate/{name}")).status == 404
    assert (await client.get("/api/faceplate/..%2Fsecrets.yaml")).status in (400, 404)


def _tablet(hass, name, version):
    entry = er.async_get(hass).async_get_or_create("update", "mqtt", f"faceplate_{name}_update", suggested_object_id=name)
    if version is not None:
        hass.states.async_set(entry.entity_id, "off", {"installed_version": version})


def _old_public_files(tmp_path):
    public = tmp_path / "www" / "faceplate"
    public.mkdir(parents=True)
    (public / "faceplate-0.3.1.apk").write_bytes(b"old")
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
    assert (www / "faceplate-1.2.3.apk").exists()


@pytest.mark.parametrize("versions", [[], ["0.3.1"], ["0.3.2", "0.3.1"], ["0.3.2", None], ["0.3.2", "unknown"]])
async def test_old_public_files_stay_while_a_tablet_needs_them(hass, www, github, tmp_path, versions):
    public = _old_public_files(tmp_path)
    for number, version in enumerate(versions):
        _tablet(hass, f"tablet{number}", version)
    await _setup(hass)
    assert sorted(os.listdir(public)) == ["faceplate-0.3.1.apk", "latest.json"]


BACKUP = {
    "app": "faceplate",
    "format": 1,
    "device_id": "kitchen",
    "device_name": "Kitchen tablet",
    "app_version": "0.4.0",
    "settings": {"strings": {"startUrl": "http://ha:8123/kitchen"}, "ints": {"mqttPort": 1883}, "booleans": {}, "floats": {}},
}


async def test_backups_need_a_login_and_stay_out_of_www(hass, www, github, hass_client, hass_client_no_auth, tmp_path):
    await _setup(hass)

    anyone = await hass_client_no_auth()
    assert (await anyone.get("/api/faceplate/backups")).status == 401
    assert (await anyone.post("/api/faceplate/backups/kitchen", json=BACKUP)).status == 401
    assert (await anyone.get("/api/faceplate/backups/kitchen/20260101-000000.json")).status == 401
    assert not (www / "backups").exists()

    last, count = "sensor.faceplate_updates_last_settings_backup", "sensor.faceplate_updates_settings_backups"
    assert hass.states.get(last).state == "unknown"
    assert hass.states.get(count).state == "0"

    client = await hass_client()
    assert await (await client.get("/api/faceplate/backups")).json() == {"backups": []}

    response = await client.post("/api/faceplate/backups/kitchen", json=BACKUP)
    assert response.status == 200
    name = (await response.json())["name"]
    assert json.loads((www / "backups" / "kitchen" / name).read_text()) == BACKUP
    assert not (tmp_path / "www").exists()

    listed = (await (await client.get("/api/faceplate/backups")).json())["backups"]
    assert len(listed) == 1
    assert (listed[0]["device"], listed[0]["name"], listed[0]["device_name"], listed[0]["app_version"]) == ("kitchen", name, "Kitchen tablet", "0.4.0")
    assert listed[0]["created"].endswith("+00:00")
    assert listed[0]["automatic"] is False

    await hass.async_block_till_done()
    state = hass.states.get(last)
    assert state.state == listed[0]["created"]
    assert (state.attributes["tablet"], state.attributes["device_id"], state.attributes["app_version"], state.attributes["automatic"]) == (
        "Kitchen tablet", "kitchen", "0.4.0", False,
    )
    assert hass.states.get(count).state == "1"
    assert hass.states.get(count).attributes["tablets"] == {"kitchen": 1}

    response = await client.get(f"/api/faceplate/backups/kitchen/{name}")
    assert response.status == 200
    assert response.headers["Cache-Control"] == "no-store"
    assert await response.json(content_type=None) == BACKUP


async def test_a_backup_from_before_the_rename_is_kept(hass, www, github, hass_client):
    await _setup(hass)
    client = await hass_client()

    response = await client.post("/api/faceplate/backups/kitchen", json={**BACKUP, "app": "homekiosk"})
    assert response.status == 200
    assert len(list((www / "backups" / "kitchen").iterdir())) == 1


async def test_home_kiosk_backups_are_copied_once_and_left_in_place(hass, www, github, hass_client, tmp_path):
    old = tmp_path / "homekiosk" / "backups" / "kitchen"
    old.mkdir(parents=True)
    body = json.dumps({**BACKUP, "app": "homekiosk"})
    (old / "20261127-031500.json").write_text(body)
    (old / "20261127-050633.json").write_text(body)
    (old / "notes.txt").write_text("not a backup")
    (tmp_path / "homekiosk" / "homekiosk-0.5.0.apk").write_bytes(b"apk")

    entry = await _setup(hass)
    client = await hass_client()

    listed = (await (await client.get("/api/faceplate/backups")).json())["backups"]
    assert [b["name"] for b in listed] == ["20261127-050633.json", "20261127-031500.json"]
    assert sorted(f.name for f in (www / "backups" / "kitchen").iterdir()) == ["20261127-031500.json", "20261127-050633.json"]
    assert sorted(f.name for f in old.iterdir()) == ["20261127-031500.json", "20261127-050633.json", "notes.txt"]
    assert not (www / "homekiosk-0.5.0.apk").exists()

    # A backup deleted here stays deleted: the copy happens only while faceplate has no backups of its own.
    (www / "backups" / "kitchen" / "20261127-031500.json").unlink()
    await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert [f.name for f in (www / "backups" / "kitchen").iterdir()] == ["20261127-050633.json"]
    assert len(list(old.iterdir())) == 3


async def test_backups_refuse_what_is_not_a_backup(hass, www, github, hass_client, tmp_path):
    await _setup(hass)
    (tmp_path / "secrets.yaml").write_text("x: y")
    client = await hass_client()

    assert (await client.post("/api/faceplate/backups/kitchen", data=b"not json")).status == 400
    assert (await client.post("/api/faceplate/backups/kitchen", json={"app": "other", "settings": {}})).status == 400
    assert (await client.post("/api/faceplate/backups/kitchen", json=[1, 2])).status == 400
    assert (await client.post("/api/faceplate/backups/Kitchen%20Tablet", json=BACKUP)).status == 404
    assert (await client.post("/api/faceplate/backups/kitchen", data=json.dumps({**BACKUP, "pad": "x" * 300_000}))).status == 413
    assert not (www / "backups").exists()

    assert (await client.get("/api/faceplate/backups/kitchen/20260101-000000.json")).status == 404
    assert (await client.get("/api/faceplate/backups/kitchen/..%2F..%2F..%2Fsecrets.yaml")).status in (400, 404)
    assert (await client.get("/api/faceplate/backups/..%2F../secrets.yaml")).status in (400, 404)
    assert (await client.get("/api/faceplate/backups/kitchen/latest.json")).status == 404


async def test_only_the_newest_backups_are_kept(hass, www, github, hass_client):
    await _setup(hass)
    folder = www / "backups" / "kitchen"
    folder.mkdir(parents=True)
    for day in range(1, 26):
        (folder / f"202601{day:02d}-120000.json").write_text(json.dumps(BACKUP))
    (folder / "notes.txt").write_text("left alone")
    (www / "backups" / "hall").mkdir()
    (www / "backups" / "hall" / "20260301-120000.json").write_text(json.dumps({**BACKUP, "device_name": "Hall", "automatic": True}))
    (www / "backups" / "hall" / "20260302-120000.json").write_text("broken")

    client = await hass_client()
    first = (await (await client.post("/api/faceplate/backups/kitchen", json=BACKUP)).json())["name"]
    second = (await (await client.post("/api/faceplate/backups/kitchen", json=BACKUP)).json())["name"]
    assert first != second

    kept = sorted(f for f in os.listdir(folder) if f.endswith(".json"))
    assert len(kept) == 20
    assert kept[0] == "20260108-120000.json"
    assert {first, second} <= set(kept)
    assert (folder / "notes.txt").exists()

    listed = (await (await client.get("/api/faceplate/backups")).json())["backups"]
    assert len(listed) == 21  # the broken file is skipped
    assert listed[0]["name"] == max(first, second, key=lambda n: (n[:15], n))
    await hass.async_block_till_done()
    assert hass.states.get("sensor.faceplate_updates_settings_backups").state == "21"
    assert hass.states.get("sensor.faceplate_updates_settings_backups").attributes["tablets"] == {"kitchen": 20, "hall": 1}
    assert [b for b in listed if b["device"] == "hall"] == [
        {"device": "hall", "name": "20260301-120000.json", "created": "2026-03-01T12:00:00+00:00", "device_name": "Hall", "app_version": "0.4.0", "automatic": True}
    ]


async def test_backups_can_be_deleted(hass, www, github, hass_client, hass_client_no_auth, tmp_path):
    await _setup(hass)
    (tmp_path / "secrets.yaml").write_text("x: y")
    folder = www / "backups"
    (folder / "kitchen").mkdir(parents=True)
    (folder / "hall").mkdir()
    for name in ("20260101-120000.json", "20260102-120000.json", "20260103-120000.json"):
        (folder / "kitchen" / name).write_text(json.dumps(BACKUP))
    (folder / "hall" / "20260104-120000.json").write_text(json.dumps({**BACKUP, "device_name": "", "automatic": True}))
    count, choice = "sensor.faceplate_updates_settings_backups", "select.faceplate_updates_settings_backup"
    delete = "button.faceplate_updates_delete_selected_backup"

    # The app's way: DELETE, with a login.
    anyone = await hass_client_no_auth()
    assert (await anyone.delete("/api/faceplate/backups/kitchen/20260101-120000.json")).status == 401
    client = await hass_client()
    for path in ("kitchen/20260109-120000.json", "kitchen/latest.json", "nobody/20260101-120000.json"):
        assert (await client.delete(f"/api/faceplate/backups/{path}")).status == 404
    assert (await client.delete("/api/faceplate/backups/kitchen/..%2F..%2F..%2Fsecrets.yaml")).status in (400, 404)
    assert (tmp_path / "secrets.yaml").exists()
    response = await client.delete("/api/faceplate/backups/kitchen/20260101-120000.json")
    assert response.status == 200
    assert await response.json() == {"deleted": "20260101-120000.json"}
    assert not (folder / "kitchen" / "20260101-120000.json").exists()
    await hass.async_block_till_done()
    assert hass.states.get(count).state == "3"

    # Home Assistant's own way: pick one in the select, press Delete.
    state = hass.states.get(choice)
    assert state.state == "unknown"
    options = state.attributes["options"]
    assert len(options) == 3
    assert options[0].endswith(" · hall · automatic")
    assert options[1].endswith(" · Kitchen tablet")
    with pytest.raises(HomeAssistantError):  # nothing picked, nothing deleted
        await hass.services.async_call("button", "press", {"entity_id": delete}, blocking=True)
    assert hass.states.get(count).state == "3"
    await hass.services.async_call("select", "select_option", {"entity_id": choice, "option": options[1]}, blocking=True)
    state = hass.states.get(choice)
    assert (state.state, state.attributes["device_id"], state.attributes["file"]) == (options[1], "kitchen", "20260103-120000.json")
    await hass.services.async_call("button", "press", {"entity_id": delete}, blocking=True)
    await hass.async_block_till_done()
    assert not (folder / "kitchen" / "20260103-120000.json").exists()
    assert hass.states.get(count).state == "2"
    state = hass.states.get(choice)
    assert state.state == "unknown"
    assert state.attributes["options"] == [options[0], options[2]]

    # And the action, for automations.
    with pytest.raises(HomeAssistantError):
        await hass.services.async_call("faceplate", "delete_backup", {"device_id": "kitchen", "name": "../../secrets.yaml"}, blocking=True)
    with pytest.raises(HomeAssistantError):
        await hass.services.async_call("faceplate", "delete_backup", {"device_id": "kitchen", "name": "20260109-120000.json"}, blocking=True)
    await hass.services.async_call("faceplate", "delete_backup", {"device_id": "hall", "name": "20260104-120000.json"}, blocking=True)
    await hass.async_block_till_done()
    assert not (folder / "hall").exists()  # the last one takes the tablet's folder with it
    assert (tmp_path / "secrets.yaml").exists()
    assert hass.states.get(count).state == "1"
    assert hass.states.get("sensor.faceplate_updates_last_settings_backup").attributes["file"] == "20260102-120000.json"
