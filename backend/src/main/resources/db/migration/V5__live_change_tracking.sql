-- Live updates: every changed position or alert records the transaction that changed it.
--
-- Each instance's poller reads, in one snapshot, the snapshot's xmin (every transaction with a
-- lower id has finished) and the rows changed by transactions in [previous xmin, current xmin).
-- Those transactions are final, so no change can still appear in that range later: every change
-- is delivered once, even when transactions commit in a different order than they started.
-- (A version number alone cannot do this: it is taken before commit, so a slow transaction can
-- commit a lower version after the poller has moved past it.)
--
-- These tables are new and empty in this release, so the volatile default (which rewrites the
-- table) costs nothing here.

ALTER TABLE asset_position ADD COLUMN changed_xid xid8 NOT NULL DEFAULT pg_current_xact_id();
ALTER TABLE alert          ADD COLUMN changed_xid xid8 NOT NULL DEFAULT pg_current_xact_id();

CREATE INDEX asset_position_changed_xid_idx ON asset_position (changed_xid);
CREATE INDEX alert_changed_xid_idx          ON alert (changed_xid);
