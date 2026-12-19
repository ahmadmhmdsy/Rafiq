import pytest

from rafiq.config import get_settings


@pytest.fixture(autouse=True)
def isolated_data_dir(tmp_path, monkeypatch):
    """Never touch the real ~/.rafiq in tests."""
    data = tmp_path / "rafiq data"  # space on purpose (Windows paths with spaces)
    monkeypatch.setenv("RAFIQ_DATA_DIR", str(data))
    get_settings.cache_clear()
    yield data
    get_settings.cache_clear()
