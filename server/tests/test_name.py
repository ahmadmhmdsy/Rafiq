"""The app was first called Rafiq. People see the new name; what existing setups rely on keeps the old one."""

import re
import tomllib
from pathlib import Path

from typer.testing import CliRunner

from rafiq.auth.pairing import pairing_link
from rafiq.cli import app
from rafiq.config import Settings, default_data_dir

ROOT = Path(__file__).resolve().parents[2]


def test_the_old_and_new_commands_run_the_same_program():
    project = tomllib.loads((ROOT / "server/pyproject.toml").read_text(encoding="utf-8"))["project"]
    assert project["scripts"] == {"rafiqsham": "rafiq.cli:app", "rafiq": "rafiq.cli:app"}


def test_an_existing_setup_keeps_its_folder_settings_and_database(monkeypatch, tmp_path):
    monkeypatch.delenv("RAFIQ_DATA_DIR", raising=False)
    monkeypatch.setattr(Path, "home", lambda: tmp_path)
    assert default_data_dir() == tmp_path / ".rafiq"
    monkeypatch.setenv("RAFIQ_PORT", "9999")
    settings = Settings()
    assert settings.port == 9999
    assert settings.database_url.endswith("/.rafiq/rafiq.db")


def test_pairing_links_keep_the_scheme_in_the_contract():
    assert pairing_link("https://pc.example", "CODE", "srv_1").startswith("rafiq://pair?v=1&")


def test_people_see_the_new_name():
    shown = CliRunner().invoke(app, ["--help"]).output
    assert "RafiqSham" in shown
    gradle = (ROOT / "android/app/build.gradle.kts").read_text(encoding="utf-8")
    assert 'applicationId = "app.rafiqsham"' in gradle
    for folder, name in (("values", "RafiqSham"), ("values-ar", "رفيق الشام")):
        files = sorted((ROOT / f"android/app/src/main/res/{folder}").glob("strings*.xml"))
        strings = "\n".join(file.read_text(encoding="utf-8") for file in files)
        assert f'<string name="app_name">{name}</string>' in strings
        text = " ".join(re.findall(r"<(?:string|item) [^>]*>(.*?)</", strings, re.DOTALL))
        assert not re.search(r"(?<!/)Rafiq(?!Sham)|رفيق(?! الشام)", text)
