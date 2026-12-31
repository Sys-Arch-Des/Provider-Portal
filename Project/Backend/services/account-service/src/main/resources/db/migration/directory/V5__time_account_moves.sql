-- Country transfer (M2-28c). Every step of a move updates updated_at, so the recovery job can tell a move
-- that stopped part-way from one that is still running.
ALTER TABLE account_move ADD COLUMN updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE INDEX ix_account_move_open ON account_move (updated_at) WHERE state NOT IN ('CLEANED', 'ROLLED_BACK');
