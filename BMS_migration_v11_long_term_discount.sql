-- Adds a separate source for automatic, immediate multi-session package discounts.
-- No existing campaigns, milestones, grants or booking amounts are converted.
SET XACT_ABORT ON;
BEGIN TRANSACTION;
IF EXISTS (SELECT 1 FROM sys.check_constraints WHERE parent_object_id=OBJECT_ID('dbo.voucher') AND name='ck_voucher_source')
    ALTER TABLE dbo.voucher DROP CONSTRAINT ck_voucher_source;
ALTER TABLE dbo.voucher WITH CHECK ADD CONSTRAINT ck_voucher_source
    CHECK (source IN ('CAMPAIGN','LOYALTY','BATCH_OFFER','COMPENSATION','LONG_TERM'));
COMMIT TRANSACTION;
