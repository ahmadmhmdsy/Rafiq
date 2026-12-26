import hashlib
import importlib.util
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("release_script", ROOT / "scripts/release.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)

CHANGELOG = """# Changelog

## Next version (not released yet)
- Later

## 1.2.0 (2027-01-05)

### Added
- Something new

## 1.1.0 (2026-12-30)
- Older
"""


def project(tmp_path, version="1.2.0", changelog=CHANGELOG):
    (tmp_path / "server").mkdir()
    (tmp_path / "server/pyproject.toml").write_text(
        f'[project]\nname = "rafiqsham"\nversion = "{version}"\n', encoding="utf-8"
    )
    (tmp_path / "CHANGELOG.md").write_text(changelog, encoding="utf-8")
    apk = tmp_path / f"rafiqsham-{version}.apk"
    apk.write_bytes(b"apk")
    return tmp_path, apk


def test_only_this_versions_changes_are_used():
    assert release.changelog_section(CHANGELOG, "1.2.0") == "### Added\n- Something new"
    assert release.changelog_section(CHANGELOG, "1.1.0") == "- Older"


@pytest.mark.parametrize(
    ("changelog", "message"),
    [
        ("# Changelog\n", "no section"),
        ("## 1.2.0 (not released yet)\n- x\n", "release date"),
        ("## 1.2.0 (2027-01-05)\n\n## 1.1.0 (2026-12-30)\n- x\n", "empty"),
        ("## 1.2.01 (2027-01-05)\n- x\n", "no section"),
    ],
)
def test_an_unfinished_changelog_stops_the_release(changelog, message):
    with pytest.raises(release.ReleaseError, match=message):
        release.changelog_section(changelog, "1.2.0")


@pytest.mark.parametrize("tag", ["v1.2.1", "1.2.0", "v1.2.0-rc1"])
def test_the_tag_must_match_the_version(tmp_path, tag):
    root, _ = project(tmp_path)
    with pytest.raises(release.ReleaseError, match="Expected v1.2.0"):
        release.check(tag, root)


def test_notes_carry_the_checksum_and_certificate(tmp_path):
    root, apk = project(tmp_path)
    text = release.notes("v1.2.0", apk, "ab12", False, root)

    assert hashlib.sha256(b"apk").hexdigest() in text
    assert "ab12" in text and "Something new" in text and "/blob/v1.2.0/docs/SETUP.md" in text
    assert "Preview" not in text and "temporary key" not in text


def test_a_temporary_key_is_explained_and_only_allowed_before_1_0(tmp_path):
    root, apk = project(tmp_path)
    with pytest.raises(release.ReleaseError, match="permanent key"):
        release.notes("v1.2.0", apk, "ab12", True, root)

    (tmp_path / "early").mkdir()
    root, apk = project(tmp_path / "early", "0.9.0", "## 0.9.0 (2026-12-23)\n- First\n")
    text = release.notes("v0.9.0", apk, "ab12", True, root)
    assert "Preview" in text and "temporary key" in text and "uninstall" in text


def test_the_changelog_covers_the_current_version():
    version = release.project_version()
    text = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    assert f"## {version} (" in text
