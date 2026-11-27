"""Shared fixtures: the integration under test and a fake GitHub."""

import hashlib

import pytest

REPO = "ryanpie86/Android-Home-Kiosk"
LATEST = f"https://api.github.com/repos/{REPO}/releases/latest"
ASSET = f"https://api.github.com/repos/{REPO}/releases/assets/1"
STORE = "https://release-assets.example/homekiosk.apk"
APK = b"not really an apk" * 1000


def release_json(version="1.2.3", apk=APK, digest=True):
    asset = {"name": f"homekiosk-{version}.apk", "url": ASSET, "size": len(apk)}
    if digest:
        asset["digest"] = "sha256:" + hashlib.sha256(apk).hexdigest()
    return {
        "tag_name": f"v{version}",
        "name": f"Home Kiosk {version}",
        "body": "What changed",
        "assets": [{"name": "SHA256SUMS", "url": "x", "size": 80}, asset],
    }


@pytest.fixture(autouse=True)
def _enable_custom_integrations(enable_custom_integrations):
    return


@pytest.fixture
def github(aioclient_mock):
    """GitHub with release 1.2.3: the asset address redirects to the file store, as the real one does."""
    aioclient_mock.get(LATEST, json=release_json())
    aioclient_mock.get(ASSET, status=302, headers={"Location": STORE})
    aioclient_mock.get(STORE, content=APK)
    return aioclient_mock
