-- Theo chỉ định: bỏ khách hủy; dữ liệu cũ chuyển sang sân hủy.
-- Chỉ đổi status, giữ nguyên tiền, voucher/điểm, payment và cancelled_by/cancelled_at.
SET XACT_ABORT ON;
SET ANSI_NULLS ON;
SET QUOTED_IDENTIFIER ON;
SET ANSI_PADDING ON;
SET ANSI_WARNINGS ON;
SET ARITHABORT ON;
SET CONCAT_NULL_YIELDS_NULL ON;
SET NUMERIC_ROUNDABORT OFF;
BEGIN TRANSACTION;
UPDATE dbo.booking SET status='CANCELLED_BY_FACILITY' WHERE status='CANCELLED_BY_PLAYER';
UPDATE dbo.booking_package SET status='CANCELLED_BY_FACILITY' WHERE status='CANCELLED_BY_PLAYER';
IF EXISTS (SELECT 1 FROM sys.check_constraints WHERE parent_object_id=OBJECT_ID('dbo.booking') AND name='ck_booking_status')
    ALTER TABLE dbo.booking DROP CONSTRAINT ck_booking_status;
ALTER TABLE dbo.booking WITH CHECK ADD CONSTRAINT ck_booking_status
    CHECK (status IN ('HOLDING','AWAITING_CONFIRMATION','RESUBMIT_REQUESTED','CONFIRMED',
        'IN_USE','COMPLETED','PAYMENT_REJECTED','EXPIRED','CANCELLED_BY_FACILITY'));
IF EXISTS (SELECT 1 FROM sys.check_constraints WHERE parent_object_id=OBJECT_ID('dbo.booking_package') AND name='ck_pkg_status')
    ALTER TABLE dbo.booking_package DROP CONSTRAINT ck_pkg_status;
ALTER TABLE dbo.booking_package WITH CHECK ADD CONSTRAINT ck_pkg_status
    CHECK (status IN ('HOLDING','AWAITING_CONFIRMATION','RESUBMIT_REQUESTED','CONFIRMED',
        'PAYMENT_REJECTED','EXPIRED','CANCELLED_BY_FACILITY'));
COMMIT TRANSACTION;
