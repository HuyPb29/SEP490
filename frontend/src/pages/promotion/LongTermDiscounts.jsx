import { useState } from 'react'
import { InformationPanel } from '../../components/ui'
import { ActionForm, EmptyState, Feedback, Field, Section } from '../WorkspaceLayout'
import { money } from '../workspaceSupport'
import { useLongTermDiscounts } from '../../hooks/useLongTermDiscounts'

function DiscountForm({ current, save, after }) {
  return <ActionForm label={current ? 'Lưu mốc giảm' : 'Thêm mốc giảm'} after={after} successMessage={false}
    errorSummaryLabels={{ name: 'Tên ưu đãi', minPackageAmount: 'Giá trị gói tối thiểu', discountAmount: 'Tiền giảm trực tiếp', discountValid: 'Tiền giảm trực tiếp', active: 'Trạng thái' }}
    action={form => save(current, { name: form.name.trim(), minPackageAmount: Number(form.minPackageAmount), discountAmount: Number(form.discountAmount) }, form.active === 'true')}>
    {errors => <>
      <Field label="Tên ưu đãi" name="name" defaultValue={current?.name} maxLength={100} required error={errors.name} />
      <Field label="Giá trị gói tối thiểu (đồng)" name="minPackageAmount" type="number" min={2} max={999999999999} step={1}
        defaultValue={current?.minPackageAmount} required error={errors.minPackageAmount} />
      <Field label="Tiền giảm trực tiếp (đồng)" name="discountAmount" type="number" min={1} max={999999999998} step={1}
        defaultValue={current?.discountAmount} required error={errors.discountAmount || errors.discountValid}
        hint="Phải nhỏ hơn giá trị gói tối thiểu." />
      {current && <Field label="Trạng thái ưu đãi" name="active" defaultValue={String(current.active)} error={errors.active}
        options={[[ 'true', 'Đang áp dụng' ], [ 'false', 'Ngừng áp dụng' ]]} />}
      <InformationPanel>Đây là tiền giảm ngay trên một gói, không phải voucher tặng cho lần sau.</InformationPanel>
    </>}
  </ActionForm>
}

export default function LongTermDiscounts({ locationId }) {
  const { discounts, save } = useLongTermDiscounts(locationId)
  const [saved, setSaved] = useState(false)
  const after = () => { setSaved(true); discounts.reload() }
  return <Section title="Ưu đãi giảm trực tiếp cho gói dài hạn" resource={discounts}>
    <p>Tự áp dụng khi giá niêm yết của một gói nhiều buổi đạt mốc. Không có ngày hết hạn; chủ sân có thể ngừng áp dụng.
      Nếu đạt nhiều mốc, chỉ dùng mức giảm cao nhất. Không cộng dồn với voucher khác.</p>
    {saved && <Feedback tone="success">Đã lưu ưu đãi giảm trực tiếp.</Feedback>}
    <details><summary>Thêm mốc giảm trực tiếp</summary><DiscountForm save={save} after={after} /></details>
    {discounts.data?.length === 0 && <EmptyState>Chưa có mốc giảm trực tiếp.</EmptyState>}
    {discounts.data?.map(item => <details key={item.id} className="space-y-2 border-t py-3">
      <summary>{item.name} · Gói từ {money(item.minPackageAmount)} giảm {money(item.discountAmount)} · {item.active ? 'Đang áp dụng' : 'Ngừng áp dụng'}</summary>
      <DiscountForm key={item.version} current={item} save={save} after={after} />
    </details>)}
  </Section>
}
