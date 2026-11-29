import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { ErrorState, Toast } from './States';
import { FormField, Input } from './FormField';
import { ConfirmDialog } from './Modal';

afterEach(cleanup);

describe('thông báo sản phẩm ẩn mã tham chiếu kỹ thuật', () => {
  it('hiện nội dung lỗi và toast, bỏ mã đầu/cuối câu', () => {
    render(<><ErrorState message="MSG28: Khung giờ vừa được đặt. (BR35)" />
      <Toast>Đã lưu kết quả. [PR12]</Toast></>);
    expect(screen.getByRole('alert')).toHaveTextContent('Khung giờ vừa được đặt.');
    expect(screen.getByRole('status')).toHaveTextContent('Đã lưu kết quả.');
    expect(document.body.textContent).not.toMatch(/MSG28|BR35|PR12/);
  });

  it('lỗi dưới ô nhập và hướng dẫn vẫn đọc được, giữ số tiền và liên kết lỗi', () => {
    render(<FormField label="Số tiền" error="PR12: Nhập số tiền lớn hơn 0."
      hint="Giới hạn 200.000đ (P35, DR29)"><Input /></FormField>);
    expect(screen.getByRole('alert')).toHaveTextContent('Nhập số tiền lớn hơn 0.');
    expect(screen.getByText('Giới hạn 200.000đ')).toBeInTheDocument();
    expect(screen.getByLabelText('Số tiền')).toHaveAttribute('aria-invalid', 'true');
    expect(document.body.textContent).not.toMatch(/PR12|P35|DR29/);
  });

  it('popup xác nhận không hiển thị tiền tố mã thông báo', () => {
    render(<ConfirmDialog title="Thông báo" message="MSG30: Chọn các khung giờ liền nhau." onClose={() => {}} />);
    expect(screen.getByText('Chọn các khung giờ liền nhau.')).toBeInTheDocument();
    expect(document.body.textContent).not.toContain('MSG30');
  });
});
