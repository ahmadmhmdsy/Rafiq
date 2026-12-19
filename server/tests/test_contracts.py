import hashlib
import json
from pathlib import Path

import pytest
from pydantic import BaseModel

from rafiq.contracts import models as m

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "contracts" / "fixtures"
MODELS_PY = Path(m.__file__)
HASH_FILE = Path(__file__).parent / "contract_hash.txt"

CASES: dict[str, type[BaseModel]] = {
    "task.json": m.Task,
    "approval.json": m.Approval,
    "event_task_output.json": m.Event,
    "event_approval_requested.json": m.Event,
    "chat_message.json": m.ChatMessage,
    "pair_response.json": m.PairResponse,
    "task_diff.json": m.TaskDiff,
    "push_payload.json": m.PushPayload,
}


def load(name: str):
    return json.loads((FIXTURES / name).read_text(encoding="utf-8"))


def dump(model: BaseModel):
    return model.model_dump(mode="json", by_alias=True, exclude_none=False)


def test_every_listed_fixture_exists_and_is_tested():
    expected = set(CASES) | {"error.json"}
    assert {p.name for p in FIXTURES.glob("*.json")} == expected


@pytest.mark.parametrize("name", sorted(CASES))
def test_fixture_round_trip(name):
    data = load(name)
    assert dump(CASES[name].model_validate(data)) == data


def test_error_fixture_round_trip():
    # Error body is {"error": ApiError} (contracts.md section 1).
    data = load("error.json")
    assert set(data) == {"error"}
    assert {"error": dump(m.ApiError.model_validate(data["error"]))} == data


def test_event_payloads_parse_into_their_models():
    output = load("event_task_output.json")
    assert output["kind"] == "task.output"
    assert output["data"]["part"] in {"text", "thought", "plan"}
    requested = load("event_approval_requested.json")
    assert requested["kind"] == "approval.requested"
    approval = m.Approval.model_validate(requested["data"]["approval"])
    assert dump(approval) == load("approval.json")


def test_approval_fixture_is_an_edit_with_two_locations():
    approval = m.Approval.model_validate(load("approval.json"))
    assert approval.kind is m.ApprovalKind.EDIT
    assert len(approval.locations) == 2


def test_models_py_matches_contracts_md_section_8():
    doc = (ROOT / "docs" / "blueprint" / "contracts.md").read_text(encoding="utf-8")
    start = doc.index("```python\n", doc.index("## 8. Python models")) + len("```python\n")
    block = doc[start : doc.index("```", start)]
    assert MODELS_PY.read_text(encoding="utf-8") == block


def test_contract_hash_guard():
    """Fails when models.py changes. Ahmad updates contract_hash.txt only when he approves."""
    actual = hashlib.sha256(MODELS_PY.read_bytes()).hexdigest()
    stored = HASH_FILE.read_text(encoding="utf-8").split()[0]
    assert actual == stored, "server/rafiq/contracts/models.py changed: contract changes need approval"
