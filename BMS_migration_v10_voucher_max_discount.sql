-- Run against the selected BMS database before starting the updated backend.
-- Existing discounts, usages, budgets and booking snapshots are preserved.
-- Owners must explicitly configure a cap for old percentage campaigns.
SET XACT_ABORT ON;
BEGIN TRANSACTION;
IF COL_LENGTH('dbo.voucher', 'max_discount_amount') IS NULL
    ALTER TABLE dbo.voucher ADD max_discount_amount DECIMAL(12,0) NULL;
COMMIT TRANSACTION;
GO
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'ck_voucher_max_discount')
    ALTER TABLE dbo.voucher WITH CHECK ADD CONSTRAINT ck_voucher_max_discount
        CHECK (max_discount_amount IS NULL OR max_discount_amount > 0);
GO
