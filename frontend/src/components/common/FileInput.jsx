import { FileInput as SharedFileInput } from '../ui/FileInput';

/** Keep the shared control and support document-picker labels from registration. */
export function FileInput({ buttonText = 'Chọn ảnh', ...props }) {
  return <SharedFileInput chooseText={buttonText} emptyText="Chưa chọn ảnh" {...props} />;
}
