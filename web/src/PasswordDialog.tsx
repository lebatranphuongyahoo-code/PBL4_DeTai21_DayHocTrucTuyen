import React, { useEffect, useRef, useState } from 'react';
import { api } from './api';

type Props = { token: string; onClose: () => void; onChanged: () => void };

export function PasswordDialog({ token, onClose, onChanged }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');

  useEffect(() => {
    const node = dialog.current;
    node?.showModal();
    return () => node?.close();
  }, []);

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    if (data.get('newPassword') !== data.get('confirmPassword')) {
      setMessage('Mật khẩu nhập lại chưa khớp.');
      return;
    }
    setBusy(true);
    try {
      const body = { currentPassword: data.get('currentPassword'), newPassword: data.get('newPassword') };
      await api('/auth/password', 'POST', body, token);
      onChanged();
    } catch (error) {
      setMessage(error instanceof Error ? error.message : 'Không đổi được mật khẩu.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <dialog className="room-entry-dialog" ref={dialog} aria-labelledby="password-title" onCancel={onClose}>
      <div className="section-heading">
        <h2 id="password-title">Đổi mật khẩu</h2>
        <button className="ghost-button" onClick={onClose}>
          Đóng
        </button>
      </div>
      <p>Đổi mật khẩu sẽ đăng xuất tất cả phiên của tài khoản, kể cả phiên hiện tại.</p>
      <form onSubmit={submit}>
        <fieldset disabled={busy}>
          <label>
            Mật khẩu hiện tại
            <input name="currentPassword" type="password" autoComplete="current-password" required />
          </label>
          <label>
            Mật khẩu mới
            <input name="newPassword" type="password" autoComplete="new-password" required minLength={8} />
          </label>
          <label>
            Nhập lại mật khẩu mới
            <input name="confirmPassword" type="password" autoComplete="new-password" required />
          </label>
          <p>Tối thiểu 8 ký tự gồm chữ hoa, chữ thường, số và ký tự đặc biệt.</p>
          <button className="primary-button" type="submit">
            {busy ? 'Đang xử lý…' : 'Lưu mật khẩu mới'}
          </button>
        </fieldset>
      </form>
      <p role="alert">{message}</p>
    </dialog>
  );
}
