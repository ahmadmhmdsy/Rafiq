"""SQLAlchemy 2 typed ORM models. Private to rafiq.db."""

from __future__ import annotations

from sqlalchemy import Float, ForeignKey, Index, Integer, String, Text
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    pass


class DeviceRow(Base):
    __tablename__ = "devices"
    id: Mapped[str] = mapped_column(String, primary_key=True)
    name: Mapped[str] = mapped_column(String)
    platform: Mapped[str] = mapped_column(String)
    token_hash: Mapped[str] = mapped_column(String, unique=True)
    created_at: Mapped[str] = mapped_column(String)
    last_seen_at: Mapped[str | None] = mapped_column(String)
    revoked_at: Mapped[str | None] = mapped_column(String)
    push_mode: Mapped[str] = mapped_column(String, default="none")
    push_endpoint: Mapped[str | None] = mapped_column(Text)
    push_p256dh: Mapped[str | None] = mapped_column(String)
    push_auth: Mapped[str | None] = mapped_column(String)


class PairingCodeRow(Base):
    __tablename__ = "pairing_codes"
    code_hash: Mapped[str] = mapped_column(String, primary_key=True)
    created_at: Mapped[str] = mapped_column(String)
    expires_at: Mapped[str] = mapped_column(String)
    used_at: Mapped[str | None] = mapped_column(String)
    failed_attempts: Mapped[int] = mapped_column(Integer, default=0)


class TaskRow(Base):
    __tablename__ = "tasks"
    __table_args__ = (Index("ix_tasks_state", "state"),)
    id: Mapped[str] = mapped_column(String, primary_key=True)
    title: Mapped[str] = mapped_column(Text)
    state: Mapped[str] = mapped_column(String)
    agent: Mapped[str] = mapped_column(String)
    repo: Mapped[str | None] = mapped_column(String)
    branch: Mapped[str | None] = mapped_column(String)
    worktree_path: Mapped[str | None] = mapped_column(Text)
    acp_session_id: Mapped[str | None] = mapped_column(String)
    base_commit: Mapped[str | None] = mapped_column(String)
    needs_you_reason: Mapped[str | None] = mapped_column(String)
    summary: Mapped[str | None] = mapped_column(Text)
    cost_usd: Mapped[float] = mapped_column(Float, default=0.0)
    created_at: Mapped[str] = mapped_column(String)
    updated_at: Mapped[str] = mapped_column(String)


class ApprovalRow(Base):
    __tablename__ = "approvals"
    __table_args__ = (
        Index("ix_approvals_state", "state"),
        Index("ix_approvals_task_id", "task_id"),
        Index("ux_approvals_client_decision_id", "client_decision_id", unique=True),
    )
    id: Mapped[str] = mapped_column(String, primary_key=True)
    task_id: Mapped[str] = mapped_column(String, ForeignKey("tasks.id"))
    agent: Mapped[str] = mapped_column(String)
    tool_call_id: Mapped[str | None] = mapped_column(String)
    title: Mapped[str] = mapped_column(Text)
    kind: Mapped[str] = mapped_column(String, default="other")
    raw_input: Mapped[str | None] = mapped_column(Text)
    locations_json: Mapped[str] = mapped_column(Text, default="[]")
    state: Mapped[str] = mapped_column(String)
    options_json: Mapped[str] = mapped_column(Text, default="[]")
    created_at: Mapped[str] = mapped_column(String)
    expires_at: Mapped[str] = mapped_column(String)
    decided_at: Mapped[str | None] = mapped_column(String)
    decided_by: Mapped[str | None] = mapped_column(String)
    client_decision_id: Mapped[str | None] = mapped_column(String)


class ChatMessageRow(Base):
    __tablename__ = "chat_messages"
    __table_args__ = (
        Index("ix_chat_messages_created_at", "created_at"),
        Index("ix_chat_messages_client_msg_id", "client_msg_id", unique=True),
    )
    id: Mapped[str] = mapped_column(String, primary_key=True)
    role: Mapped[str] = mapped_column(String)
    text: Mapped[str] = mapped_column(Text)
    task_id: Mapped[str | None] = mapped_column(String)
    created_at: Mapped[str] = mapped_column(String)
    client_msg_id: Mapped[str | None] = mapped_column(String)


class EventRow(Base):
    __tablename__ = "events"
    __table_args__ = (Index("ix_events_task_id", "task_id"), {"sqlite_autoincrement": True})
    seq: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    id: Mapped[str] = mapped_column(String, unique=True)
    ts: Mapped[str] = mapped_column(String)
    kind: Mapped[str] = mapped_column(String)
    task_id: Mapped[str | None] = mapped_column(String)
    data_json: Mapped[str] = mapped_column(Text)


class CostRow(Base):
    __tablename__ = "costs"
    __table_args__ = (Index("ix_costs_ts", "ts"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    ts: Mapped[str] = mapped_column(String)
    task_id: Mapped[str | None] = mapped_column(String)
    source: Mapped[str] = mapped_column(String)
    model: Mapped[str | None] = mapped_column(String)
    input_tokens: Mapped[int] = mapped_column(Integer, default=0)
    output_tokens: Mapped[int] = mapped_column(Integer, default=0)
    usd: Mapped[float] = mapped_column(Float, default=0.0)
    seconds: Mapped[float] = mapped_column(Float, default=0.0, server_default="0")  # agent turn run time
