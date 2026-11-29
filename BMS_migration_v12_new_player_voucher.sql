-- Welcome vouchers stay available without campaign dates, budget or a total-use cap.
-- Keep IDs, values, statuses, counters, existing usage history and booking snapshots.
SET XACT_ABORT ON;
SET QUOTED_IDENTIFIER ON;
SET ANSI_NULLS ON;
SET ANSI_PADDING ON;
SET ANSI_WARNINGS ON;
SET ARITHABORT ON;
SET CONCAT_NULL_YIELDS_NULL ON;
SET NUMERIC_ROUNDABORT OFF;
BEGIN TRANSACTION;
UPDATE dbo.voucher
SET valid_from=NULL,valid_to=NULL,grant_valid_days=NULL,max_uses_per_player=1,
    max_total_uses=NULL,budget=NULL,version=version+1
WHERE source='CAMPAIGN' AND target_group='NEW_PLAYERS'
  AND (valid_from IS NOT NULL OR valid_to IS NOT NULL OR grant_valid_days IS NOT NULL
       OR max_uses_per_player IS NULL OR max_uses_per_player<>1 OR max_total_uses IS NOT NULL OR budget IS NOT NULL);
COMMIT TRANSACTION;
