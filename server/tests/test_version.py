import re
import tomllib
from pathlib import Path

import rafiq

ROOT = Path(__file__).resolve().parents[2]


def test_server_and_app_share_one_version():
    project = tomllib.loads((ROOT / "server/pyproject.toml").read_text(encoding="utf-8"))["project"]
    gradle = (ROOT / "android/app/build.gradle.kts").read_text(encoding="utf-8")
    app_name = re.search(r'versionName = "([^"]+)"', gradle).group(1)
    app_code = int(re.search(r"versionCode = (\d+)", gradle).group(1))

    assert rafiq.__version__ == project["version"] == app_name
    major, minor, patch = (int(part) for part in app_name.split("."))
    assert app_code == major * 10000 + minor * 100 + patch
