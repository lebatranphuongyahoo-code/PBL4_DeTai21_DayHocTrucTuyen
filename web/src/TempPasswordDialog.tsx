import React, { useRef, useState } from 'react';
import { useModalDialog } from './useModalDialog';

type Props = { username: string; password: string; onClose: () => void };

/** Shows a reset password exactly once; the caller drops it from state when this closes. */
export function TempPasswordDialog({ username, password, onClose }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [copied, setCopied] = useState('');
  useModalDialog(dialog);

  async function copy() {
    try {
      await navigator.clipboard.writeText(password);
      setCopied('Đã sao chép mật khẩu tạm.');
    } catch {
      setCopied('Không sao chép được. Hãy chọn và sao chép thủ công.');
    }
  }

  return (
    <dialog
      ref={dialog}
      className="room-entry-dialog temp-password-dialog"
      aria-labelledby="temp-password-title"
      onCancel={event => {
        event.preventDefault();
        onClose();
      }}
    >
      <h2 id="temp-password-title">Mật khẩu tạm của @{username}</h2>
      <p>Mật khẩu chỉ hiển thị một lần. Hãy gửi cho người dùng và nhắc họ đổi mật khẩu sau khi đăng nhập.</p>
      <output className="temp-password" aria-label="Mật khẩu tạm">
        {password}
      </output>
      <p className="form-message" role="status" aria-live="polite">
        {copied}
      </p>
      <div className="toolbar confirm-actions">
        <button type="button" className="ghost-button" onClick={() => void copy()}>
          Sao chép
        </button>
        <button type="button" className="primary-button" onClick={onClose}>
          Đã lưu, đóng
        </button>
      </div>
    </dialog>
  );
}
