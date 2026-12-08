import React, { useEffect, useRef, useState } from 'react';
import { Detail, JoinRequest, Member } from './api';

type Props = {
  room: Detail;
  token: string;
  requests: JoinRequest[];
  busy: boolean;
  message: string;
  onClose: () => void;
  onRefresh: () => void;
  onAdd: (username: string) => void;
  onRemove: (member: Member) => void;
  onReview: (account: number, approve: boolean) => void;
  onArchive: () => void;
  onLeave: () => void;
};

export function ClassManagement(props: Props) {
  const { room, requests, busy, message, onClose } = props;
  const dialog = useRef<HTMLDialogElement>(null);
  const [username, setUsername] = useState('');
  const [query, setQuery] = useState('');
  const [copyStatus, setCopyStatus] = useState('');

  useEffect(() => {
    const node = dialog.current;
    node?.showModal();
    return () => node?.close();
  }, []);

  const needle = query.toLocaleLowerCase('vi');
  const members = room.members.filter(m => (m.displayName + ' ' + m.username).toLocaleLowerCase('vi').includes(needle));

  async function copyCode() {
    try {
      await navigator.clipboard.writeText(room.inviteCode!);
      setCopyStatus('Đã sao chép mã lớp.');
    } catch {
      setCopyStatus('Không sao chép được. Bạn có thể chọn mã rồi nhấn Ctrl+C.');
    }
  }

  function renderMember(m: Member) {
    return (
      <div className="registered-member" key={m.id}>
        <span className="avatar">{m.displayName.slice(0, 2).toUpperCase()}</span>
        <div>
          <strong>{m.displayName}</strong>
          <small>
            @{m.username} · {m.role === 'OWNER' ? 'Chủ lớp' : 'Học viên'}
          </small>
        </div>
        {room.owned && m.role === 'MEMBER' && (
          <button type="button" className="ghost-button danger" disabled={busy} onClick={() => props.onRemove(m)}>
            Xóa khỏi lớp
          </button>
        )}
      </div>
    );
  }

  function renderRequest(q: JoinRequest) {
    return (
      <div className="join-request" key={q.accountId}>
        <strong>{q.displayName}</strong>
        <small>@{q.username}</small>
        <div>
          <button
            type="button"
            className="primary-button"
            disabled={busy}
            onClick={() => props.onReview(q.accountId, true)}
          >
            Duyệt
          </button>
          <button
            type="button"
            className="ghost-button"
            disabled={busy}
            onClick={() => props.onReview(q.accountId, false)}
          >
            Từ chối
          </button>
        </div>
      </div>
    );
  }

  function renderOwnerSections() {
    return (
      <>
        <section className="management-section">
          <h3>Mời học viên</h3>
          <p>Gửi mã này cho học viên. Học viên nhập mã rồi chờ bạn duyệt.</p>
          <div className="invite-code">
            <code>{room.inviteCode}</code>
            <button type="button" className="ghost-button" onClick={() => void copyCode()}>
              Sao chép mã
            </button>
          </div>
          <p role="status">{copyStatus}</p>
          <form
            onSubmit={event => {
              event.preventDefault();
              props.onAdd(username.trim());
            }}
          >
            <label htmlFor="add-student">Thêm trực tiếp bằng tài khoản có sẵn</label>
            <p className="field-help">
              Nhập tên tài khoản học viên đã đăng ký. Thêm trực tiếp sẽ cấp quyền vào lớp ngay.
            </p>
            <input
              id="add-student"
              name="username"
              value={username}
              onChange={event => setUsername(event.target.value)}
              required
              maxLength={32}
              placeholder="Ví dụ: nguyenvanan"
              disabled={busy}
            />
            <button className="primary-button" type="submit" disabled={busy || !username.trim()}>
              Thêm học viên
            </button>
          </form>
        </section>
        <section className="management-section">
          <h3>Yêu cầu chờ duyệt ({requests.length})</h3>
          <p>Yêu cầu tự cập nhật mỗi 5 giây khi cửa sổ này đang mở. Bạn cũng có thể bấm Làm mới.</p>
          {requests.length === 0 ? <p className="empty-management">Không có yêu cầu đang chờ.</p> : requests.map(renderRequest)}
        </section>
      </>
    );
  }

  function renderMemberSection() {
    return (
      <section className="management-section">
        <h3>Tư cách thành viên</h3>
        <p>Bạn đã được thêm vào lớp. Đóng cửa sổ này để tiếp tục buổi học.</p>
        <p>
          Rời buổi học chỉ ngắt kết nối. Rút khỏi lớp sẽ xóa tư cách thành viên và bạn cần được duyệt lại.
        </p>
      </section>
    );
  }

  return (
    <dialog className="class-management-dialog" ref={dialog} aria-labelledby="management-title" onCancel={onClose}>
      <header className="management-heading">
        <div>
          <p>QUẢN LÝ LỚP HỌC</p>
          <h2 id="management-title">{room.name}</h2>
          <span>
            Danh sách đăng ký gồm {room.members.length} người, kể cả chủ lớp. Số này khác số kết nối đang ở trong phòng.
          </span>
        </div>
        <button type="button" className="ghost-button" onClick={onClose}>
          Đóng
        </button>
      </header>
      <div className="management-body">
        <div className="management-feedback" role="status" aria-live="polite">
          {busy ? 'Đang xử lý…' : message}
        </div>
        <div className="management-columns">
          <section className="management-section">
            <div className="section-heading">
              <h3>Thành viên đã đăng ký ({room.members.length})</h3>
              <button type="button" className="ghost-button" disabled={busy} onClick={props.onRefresh}>
                Làm mới
              </button>
            </div>
            <label>
              Tìm theo tên hoặc tài khoản
              <input value={query} onChange={event => setQuery(event.target.value)} placeholder="Tìm thành viên…" />
            </label>
            <div className="registered-members">
              {members.map(renderMember)}
              {members.length === 0 && <p>Không tìm thấy thành viên phù hợp.</p>}
            </div>
          </section>
          <div className="management-actions">{room.owned ? renderOwnerSections() : renderMemberSection()}</div>
        </div>
        <section className="membership-danger-zone">
          <div>
            <h3>{room.owned ? 'Lưu trữ lớp học' : 'Rút khỏi danh sách lớp'}</h3>
            <p>
              {room.owned
                ? 'Dừng quyền truy cập của tất cả thành viên. Đây không phải nút kết thúc một buổi học. ' +
                  'Chỉ quản trị viên mới có thể khôi phục lớp đã lưu trữ.'
                : 'Xóa tư cách thành viên của bạn. Nếu chỉ muốn ngắt kết nối, hãy dùng Rời buổi học.'}
            </p>
          </div>
          <button
            type="button"
            className="ghost-button danger"
            disabled={busy}
            onClick={room.owned ? props.onArchive : props.onLeave}
          >
            {room.owned ? 'Lưu trữ lớp' : 'Rút khỏi lớp'}
          </button>
        </section>
      </div>
    </dialog>
  );
}
