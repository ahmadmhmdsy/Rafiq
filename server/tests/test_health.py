from fastapi.testclient import TestClient

from rafiq import __version__
from rafiq.app import create_app
from rafiq.config import Settings


def test_health_and_stable_server_id(isolated_data_dir):
    body = TestClient(create_app(Settings(server_name="test-pc"))).get("/v1/health").json()
    assert body["status"] == "ok"
    assert body["version"] == __version__
    assert body["server_name"] == "test-pc"
    assert body["server_id"].startswith("srv_")
    assert (isolated_data_dir / "server_id").read_text(encoding="utf-8").strip() == body["server_id"]

    again = TestClient(create_app(Settings())).get("/v1/health").json()
    assert again["server_id"] == body["server_id"]
