"""chat_messages.client_msg_id: makes POST /v1/chat idempotent (same id twice -> same message)

Revision ID: 0003
Revises: 0002
Create Date: 2026-12-19
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0003"
down_revision: str | None = "0002"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    with op.batch_alter_table("chat_messages") as batch:
        batch.add_column(sa.Column("client_msg_id", sa.String(), nullable=True))
        batch.create_index("ix_chat_messages_client_msg_id", ["client_msg_id"], unique=True)


def downgrade() -> None:
    with op.batch_alter_table("chat_messages") as batch:
        batch.drop_index("ix_chat_messages_client_msg_id")
        batch.drop_column("client_msg_id")
