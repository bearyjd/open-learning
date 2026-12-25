# SPDX-License-Identifier: GPL-3.0-only
"""Article pick ratings, kept apart from prunable discovery rows, and removed starter feeds."""

import sqlalchemy as sa
from alembic import op

revision = "0008"
down_revision = "0007"
branch_labels = None
depends_on = None


def upgrade():
    op.create_table(
        "pick_feedback",
        sa.Column("url", sa.Text(), primary_key=True),
        sa.Column("item_id", sa.String(36), nullable=False),
        sa.Column("title", sa.Text(), nullable=False),
        sa.Column("snippet", sa.String(500), nullable=False),
        sa.Column("publisher", sa.Text(), nullable=False),
        sa.Column("matched_interests", sa.JSON(), nullable=False),
        sa.Column("rating", sa.String(16), nullable=False),
        sa.Column("rated_at", sa.DateTime(timezone=True), nullable=False),
        sa.CheckConstraint(
            "rating IN ('worthwhile', 'not_for_me')", name="ck_pick_feedback_rating"
        ),
    )
    op.create_index("ix_pick_feedback_item_id", "pick_feedback", ["item_id"])
    op.create_table(
        "removed_starter_feeds",
        sa.Column("url", sa.Text(), primary_key=True),
        sa.Column("removed_at", sa.DateTime(timezone=True), nullable=False),
    )


def downgrade():
    op.drop_table("removed_starter_feeds")
    op.drop_index("ix_pick_feedback_item_id", table_name="pick_feedback")
    op.drop_table("pick_feedback")
