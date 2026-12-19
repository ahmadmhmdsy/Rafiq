from enum import StrEnum
from typing import Any, Literal
from pydantic import BaseModel, Field


class TaskState(StrEnum):
    WORKING = "working"
    NEEDS_YOU = "needs_you"
    BLOCKED = "blocked"
    DONE = "done"
    FAILED = "failed"
    CANCELLED = "cancelled"


class ApprovalKind(StrEnum):  # ACP ToolKind values
    READ = "read"
    EDIT = "edit"
    DELETE = "delete"
    MOVE = "move"
    SEARCH = "search"
    EXECUTE = "execute"
    THINK = "think"
    FETCH = "fetch"
    OTHER = "other"


class ApprovalState(StrEnum):
    PENDING = "pending"
    APPROVED = "approved"
    DENIED = "denied"
    EXPIRED = "expired"


class PushMode(StrEnum):
    NTFY = "ntfy"
    TELEGRAM = "telegram"
    NONE = "none"


class Task(BaseModel):
    id: str
    title: str
    state: TaskState
    agent: str
    repo: str | None = None
    branch: str | None = None
    created_at: str
    updated_at: str
    needs_you_reason: str | None = None
    summary: str | None = None
    cost_usd: float = 0.0


class Location(BaseModel):
    path: str
    line: int | None = None


class Approval(BaseModel):
    id: str
    task_id: str
    agent: str
    title: str
    kind: ApprovalKind = ApprovalKind.OTHER
    raw_input: str | None = None
    locations: list[Location] = Field(default_factory=list)
    state: ApprovalState
    created_at: str
    expires_at: str
    decided_at: str | None = None
    decided_by: str | None = None


class DecisionRequest(BaseModel):
    decision: Literal["approve", "deny"]
    client_decision_id: str


class ChatMessage(BaseModel):
    id: str
    role: Literal["user", "assistant"]
    text: str
    created_at: str
    task_id: str | None = None


class Event(BaseModel):
    seq: int
    id: str
    ts: str
    kind: str
    task_id: str | None = None
    data: dict[str, Any]


class DiffFile(BaseModel):
    path: str
    status: Literal["added", "modified", "deleted", "renamed"]
    additions: int
    deletions: int
    patch: str


class TaskDiff(BaseModel):
    task_id: str
    files: list[DiffFile]
    truncated: bool = False


class AgentInfo(BaseModel):
    id: str
    name: str
    available: bool


class RepoInfo(BaseModel):
    id: str
    path: str


class Device(BaseModel):
    id: str
    name: str
    platform: str
    created_at: str
    last_seen_at: str | None = None
    push_mode: PushMode = PushMode.NONE


class PairRequest(BaseModel):
    code: str
    device_name: str
    platform: str = "android"


class PairResponse(BaseModel):
    device_id: str
    token: str
    server_id: str
    server_name: str


class PushRegistration(BaseModel):
    mode: PushMode
    endpoint: str | None = None
    p256dh: str | None = None
    auth: str | None = None


class PushPayload(BaseModel):
    v: int = 1
    seq: int
    kind: str
    task_id: str | None = None
    approval_id: str | None = None


class NewTaskRequest(BaseModel):
    title: str
    prompt: str
    agent: str
    repo: str


class ChatRequest(BaseModel):
    text: str
    client_msg_id: str


class TextRequest(BaseModel):
    text: str


class CostDay(BaseModel):
    day: str
    total_usd: float
    tasks: dict[str, float] = Field(default_factory=dict)


class ApiError(BaseModel):
    code: str
    message: str
