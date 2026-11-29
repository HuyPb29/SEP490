-- Mỗi địa điểm chỉ có một voucher người mới, kể cả khi nháp/đã dừng/vô hiệu hóa.
-- Giữ nguyên ID, lượt dùng và mọi snapshot đặt sân; không tự xóa hay gộp dữ liệu cũ.
SET XACT_ABORT ON;
SET ANSI_NULLS ON;
SET QUOTED_IDENTIFIER ON;
SET ANSI_PADDING ON;
SET ANSI_WARNINGS ON;
SET ARITHABORT ON;
SET CONCAT_NULL_YIELDS_NULL ON;
SET NUMERIC_ROUNDABORT OFF;
BEGIN TRANSACTION;
IF EXISTS (
    SELECT location_id FROM dbo.voucher
    WHERE source = 'CAMPAIGN' AND target_group = 'NEW_PLAYERS'
    GROUP BY location_id HAVING COUNT(*) > 1
)
    THROW 51000, 'Duplicate welcome vouchers exist. Resolve existing records before applying this migration.', 1;
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE object_id=OBJECT_ID('dbo.voucher') AND name='ux_voucher_new_player_location')
    CREATE UNIQUE INDEX ux_voucher_new_player_location ON dbo.voucher (location_id)
        WHERE source = 'CAMPAIGN' AND target_group = 'NEW_PLAYERS';
COMMIT TRANSACTION;
