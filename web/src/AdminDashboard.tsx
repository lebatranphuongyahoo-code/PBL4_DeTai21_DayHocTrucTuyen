import React, { useEffect, useState } from 'react';
import { AdminReply, AdminRoom, AdminRoomDetail, AdminUser, AdminUsersReply, api, ApiError, OkReply, ResetPasswordReply, User } from './api';
import { useConfirm } from './ConfirmDialog';
import { Icon, RailBrand } from './Icons';
import { PasswordDialog } from './PasswordDialog';
import { StyledSelect } from './StyledSelect';
import { TempPasswordDialog } from './TempPasswordDialog';
import { showToast } from './Toast';

type Props = { user: User; token: string; onLogout: () => void; logoutBusy: boolean; logoutError: string };
type StatusFilter = 'ALL' | 'ACTIVE' | 'ARCHIVED';
type AccountFilter = 'ALL' | 'ACTIVE' | 'DISABLED';

const ACCOUNT_STATUS_OPTIONS = [
  { value: 'ALL', label: 'Tất cả tài khoản' },
  { value: 'ACTIVE', label: 'Đang hoạt động' },
  { value: 'DISABLED', label: 'Đã khóa' },
];

const STATUS_OPTIONS = [
  { value: 'ALL', label: 'Tất cả' },
  { value: 'ACTIVE', label: 'Đang hoạt động' },
  { value: 'ARCHIVED', label: 'Đã lưu trữ' },
];

function roleLabel(role: AdminUser['role']) {
  if (role === 'ADMIN') return 'Quản trị viên';
  return role === 'TEACHER' ? 'Giảng viên' : 'Học viên';
}

export function AdminDashboard({ user, token, onLogout, logoutBusy, logoutError }: Props) {
  const confirm = useConfirm();
  const [rooms, setRooms] = useState<AdminRoom[]>([]);
  const [roomsLoading, setRoomsLoading] = useState(true);
  const [roomsError, setRoomsError] = useState('');
  const [users, setUsers] = useState<AdminUser[]>([]);
  const [usersLoading, setUsersLoading] = useState(true);
  const [usersError, setUsersError] = useState('');
  const [details, setDetails] = useState<AdminRoomDetail | null>(null);
  const [selectedRoom, setSelectedRoom] = useState<number | null>(null);
  const [ownerRoom, setOwnerRoom] = useState<number | null>(null);
  const [ownerUsername, setOwnerUsername] = useState('');
  const [createOpen, setCreateOpen] = useState(false);
  const [newRoomName, setNewRoomName] = useState('');
  const [newRoomTeacher, setNewRoomTeacher] = useState('');
  const [restoreRoomId, setRestoreRoomId] = useState<number | null>(null);
  const [restoreRoomName, setRestoreRoomName] = useState('');
  const [studentId, setStudentId] = useState('');
  const [targetRoomId, setTargetRoomId] = useState('');
  const [filter, setFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState<StatusFilter>('ALL');
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const [passwordOpen, setPasswordOpen] = useState(false);
  const [userQuery, setUserQuery] = useState('');
  const [accountFilter, setAccountFilter] = useState<AccountFilter>('ALL');
  const [tempPassword, setTempPassword] = useState<{ username: string; password: string } | null>(null);

  async function refresh() {
    setRoomsLoading(true);
    setRoomsError('');
    try {
      const response = await api<AdminReply>('/admin/rooms', 'GET', undefined, token);
      setRooms(response.rooms ?? []);
      return true;
    } catch (error) {
      setRoomsError(error instanceof Error ? error.message : 'Không tải được danh sách lớp.');
      return false;
    } finally {
      setRoomsLoading(false);
    }
  }

  async function refreshUsers() {
    setUsersLoading(true);
    setUsersError('');
    try {
      const response = await api<AdminUsersReply>('/admin/users', 'GET', undefined, token);
      setUsers(response.users ?? []);
      return true;
    } catch (error) {
      setUsersError(error instanceof Error ? error.message : 'Không tải được danh sách người dùng.');
      return false;
    } finally {
      setUsersLoading(false);
    }
  }

  useEffect(() => {
    void refresh();
    void refreshUsers();
  }, [token]);

  async function action(work: () => Promise<void>) {
    if (busy) return;
    setBusy(true);
    setMessage('');
    try {
      await work();
    } catch (error) {
      setMessage(error instanceof Error ? error.message : 'Thao tác thất bại.');
    } finally {
      setBusy(false);
    }
  }

  async function openMembers(roomId: number) {
    await action(async () => {
      const response = await api<AdminReply>('/admin/rooms/' + roomId, 'GET', undefined, token);
      if (!response.room) throw new Error('Không tải được thành viên lớp.');
      setDetails(response.room);
      setSelectedRoom(roomId);
      setStudentId('');
      setTargetRoomId('');
    });
  }

  async function archive(room: AdminRoom) {
    const accepted = await confirm({
      title: 'Lưu trữ lớp',
      message: 'Lưu trữ lớp “' + room.name + '”? Thành viên sẽ mất quyền truy cập.',
      confirmLabel: 'Lưu trữ',
      danger: true,
    });
    if (!accepted) return;
    await action(async () => {
      await api('/admin/rooms/' + room.id + '/archive', 'POST', undefined, token);
      setSelectedRoom(null);
      setDetails(null);
      await refresh();
      showToast('Đã lưu trữ lớp.');
    });
  }

  async function restore(room: AdminRoom) {
    const normalized = room.name.trim().toLocaleLowerCase('vi');
    const nameConflict = rooms.some(
      other =>
        other.status === 'ACTIVE' &&
        other.id !== room.id &&
        other.name.trim().toLocaleLowerCase('vi') === normalized,
    );
    if (nameConflict) {
      setRestoreRoomId(room.id);
      setRestoreRoomName(room.name);
      setMessage(
        'Tên lớp “' +
          room.name +
          '” đã được sử dụng bởi một lớp đang hoạt động. Vui lòng đổi tên lớp để khôi phục.',
      );
      return;
    }
    const accepted = await confirm({
      title: 'Khôi phục lớp',
      message: 'Khôi phục lớp “' + room.name + '” để thành viên có thể truy cập lại?',
      confirmLabel: 'Khôi phục',
    });
    if (!accepted) return;
    await action(async () => {
      try {
        await api('/admin/rooms/' + room.id + '/restore', 'POST', undefined, token);
      } catch (error) {
        if (typeof ApiError === 'function' && error instanceof ApiError && error.status === 409) {
          setRestoreRoomId(room.id);
          setRestoreRoomName(room.name);
        }
        throw error;
      }
      setRestoreRoomId(null);
      setRestoreRoomName('');
      await refresh();
      showToast('Đã khôi phục lớp.');
    });
  }

  async function renameAndRestore(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (restoreRoomId === null || restoreRoomName.trim().length < 2) return;
    await action(async () => {
      await api('/admin/rooms/' + restoreRoomId + '/restore', 'POST', { name: restoreRoomName.trim() }, token);
      setRestoreRoomId(null);
      setRestoreRoomName('');
      await refresh();
      showToast('Đã đổi tên và khôi phục lớp.');
    });
  }

  async function assignOwner(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (ownerRoom === null) return;
    await action(async () => {
      await api('/admin/rooms/' + ownerRoom + '/owner', 'POST', { username: ownerUsername.trim() }, token);
      setOwnerRoom(null);
      setOwnerUsername('');
      await refresh();
      showToast('Đã đổi giảng viên phụ trách.');
    });
  }

  async function createRoom(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!newRoomName.trim() || !newRoomTeacher) return;
    await action(async () => {
      await api('/admin/rooms', 'POST', { name: newRoomName.trim(), teacherUsername: newRoomTeacher }, token);
      setCreateOpen(false);
      setNewRoomName('');
      setNewRoomTeacher('');
      const loaded = await refresh();
      if (!loaded) throw new Error('Đã tạo lớp nhưng chưa tải lại được danh sách.');
      showToast('Đã tạo lớp và chỉ định giảng viên phụ trách.');
    });
  }

  async function promoteTeacher(account: AdminUser) {
    await action(async () => {
      await api('/admin/users/' + account.id + '/teacher', 'POST', undefined, token);
      const loaded = await refreshUsers();
      if (!loaded) throw new Error('Đã cấp quyền giảng viên nhưng chưa tải lại được danh sách người dùng.');
      showToast('Đã cấp quyền giảng viên cho ' + account.displayName + '.');
    });
  }

  async function revokeTeacher(account: AdminUser) {
    const ownedRooms = rooms.filter(room => room.ownerId === account.id);
    if (ownedRooms.length > 0) {
      const ownedList = ownedRooms
        .map(room => '“' + room.name + '” (' + (room.status === 'ARCHIVED' ? 'đã lưu trữ' : 'đang hoạt động') + ')')
        .join(', ');
      const hasArchived = ownedRooms.some(room => room.status === 'ARCHIVED');
      await confirm({
        title: 'Không thể thu hồi quyền giảng viên',
        message:
          account.displayName +
          ' hiện đang làm chủ ' +
          ownedRooms.length +
          ' lớp: ' +
          ownedList +
          '. ' +
          (hasArchived
            ? 'Kể cả lớp đã lưu trữ vẫn giữ chủ lớp để có thể khôi phục lại, nên chưa thể thu hồi quyền giảng viên. '
            : '') +
          'Vui lòng chuyển quyền sở hữu các lớp này sang giảng viên khác trước.',
        cancelLabel: 'Đã hiểu',
        infoOnly: true,
      });
      return;
    }
    const accepted = await confirm({
      title: 'Thu hồi quyền giảng viên',
      message:
        'Thu hồi quyền giảng viên của ' + account.displayName + '? Tài khoản sẽ trở về quyền học viên.',
      confirmLabel: 'Thu hồi',
      danger: true,
    });
    if (!accepted) return;
    await action(async () => {
      await api('/admin/users/' + account.id + '/teacher', 'DELETE', undefined, token);
      const loaded = await refreshUsers();
      if (!loaded) throw new Error('Đã thu hồi quyền nhưng chưa tải lại được danh sách người dùng.');
      showToast('Đã thu hồi quyền giảng viên của ' + account.displayName + '.');
    });
  }

  async function setAccountDisabled(account: AdminUser, disable: boolean) {
    const accepted = await confirm({
      title: disable ? 'Khóa tài khoản' : 'Mở khóa tài khoản',
      message: disable
        ? 'Khóa tài khoản @' + account.username + '? Người này sẽ bị đăng xuất và ngắt khỏi buổi học đang tham gia.'
        : 'Mở khóa tài khoản @' + account.username + ' để đăng nhập lại?',
      confirmLabel: disable ? 'Khóa' : 'Mở khóa',
      danger: disable,
    });
    if (!accepted) return;
    await action(async () => {
      await api<OkReply>('/admin/users/' + account.id + (disable ? '/disable' : '/enable'), 'POST', undefined, token);
      const loaded = await refreshUsers();
      if (!loaded) throw new Error('Đã cập nhật nhưng chưa tải lại được danh sách người dùng.');
      void refresh();
      showToast(disable ? 'Đã khóa tài khoản @' + account.username + '.' : 'Đã mở khóa tài khoản @' + account.username + '.');
    });
  }

  async function resetPassword(account: AdminUser) {
    const accepted = await confirm({
      title: 'Đặt lại mật khẩu',
      message: 'Đặt lại mật khẩu của @' + account.username + '? Người này sẽ bị đăng xuất khỏi mọi thiết bị.',
      confirmLabel: 'Đặt lại',
      danger: true,
    });
    if (!accepted) return;
    await action(async () => {
      const reply = await api<ResetPasswordReply>('/admin/users/' + account.id + '/reset-password', 'POST', undefined, token);
      setTempPassword({ username: account.username, password: reply.temporaryPassword });
    });
  }

  async function transfer(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (selectedRoom === null || !studentId || !targetRoomId) return;
    await action(async () => {
      const path = '/admin/rooms/' + selectedRoom + '/members/' + studentId + '/transfer';
      await api(path, 'POST', { targetRoomId: Number(targetRoomId) }, token);
      const response = await api<AdminReply>('/admin/rooms/' + selectedRoom, 'GET', undefined, token);
      setDetails(response.room ?? null);
      setStudentId('');
      showToast('Đã chuyển học viên sang lớp đích.');
      await refresh();
    });
  }

  const query = filter.toLocaleLowerCase('vi');
  const visibleRooms = rooms.filter(
    room =>
      (statusFilter === 'ALL' || room.status === statusFilter) &&
      (room.name + ' ' + room.ownerDisplayName + ' ' + room.ownerUsername).toLocaleLowerCase('vi').includes(query),
  );
  const teachers = users.filter(account => account.role === 'TEACHER');
  const activeTeachers = teachers.filter(account => account.status !== 'DISABLED');
  const userNeedle = userQuery.trim().toLocaleLowerCase('vi');
  const visibleUsers = users.filter(
    account =>
      (accountFilter === 'ALL' || (account.status ?? 'ACTIVE') === accountFilter) &&
      (account.displayName + ' ' + account.username).toLocaleLowerCase('vi').includes(userNeedle),
  );

  function renderOwnerForm(room: AdminRoom) {
    return (
      <form className="admin-inline-form" onSubmit={assignOwner}>
        <span className="admin-field-label">Giảng viên mới</span>
        <StyledSelect
          id={'owner-' + room.id}
          ariaLabel="Giảng viên mới"
          value={ownerUsername}
          onChange={setOwnerUsername}
          placeholder="Chọn giảng viên"
          options={activeTeachers
            .filter(teacher => teacher.username !== room.ownerUsername)
            .map(teacher => ({ value: teacher.username, label: teacher.displayName + ' (@' + teacher.username + ')' }))}
        />
        <button className="primary-button" disabled={busy || !ownerUsername.trim()}>
          Gán giảng viên
        </button>
      </form>
    );
  }

  function renderMembers(room: AdminRoom, detail: AdminRoomDetail) {
    const targets = rooms.filter(target => target.status === 'ACTIVE' && target.id !== room.id);
    const chosen = detail.members.find(member => String(member.id) === studentId);
    return (
      <section className="admin-members" aria-label={'Thành viên lớp ' + room.name}>
        <h4>Thành viên · {detail.name}</h4>
        <ul>
          {detail.members.map(member => (
            <li key={member.id}>
              <span>
                {member.displayName}
                <small>
                  @{member.username}
                  {member.id === detail.ownerId ? ' · Giảng viên' : ''}
                </small>
              </span>
              {member.id !== detail.ownerId && (
                <button
                  type="button"
                  className={'ghost-button' + (Number(studentId) === member.id ? ' selected' : '')}
                  onClick={() => setStudentId(String(member.id))}
                >
                  Chọn
                </button>
              )}
            </li>
          ))}
        </ul>
        <form className="admin-inline-form transfer-form" onSubmit={transfer}>
          <label htmlFor={'target-' + room.id}>Chuyển học viên</label>
          <StyledSelect
            id={'target-' + room.id + '-transfer'}
            ariaLabel="Lớp đích để chuyển học viên"
            value={targetRoomId}
            onChange={setTargetRoomId}
            placeholder="Chọn lớp đích"
            options={targets.map(target => ({ value: String(target.id), label: target.name }))}
          />
          <p>{chosen?.displayName ?? 'Chọn một học viên trong danh sách trên.'}</p>
          <button className="primary-button" disabled={busy || !studentId || !targetRoomId}>
            Chuyển lớp
          </button>
        </form>
      </section>
    );
  }

  function renderRestoreForm(room: AdminRoom) {
    return (
      <form className="admin-inline-form admin-restore-form" onSubmit={renameAndRestore}>
        <label htmlFor={'restore-name-' + room.id}>Tên lớp mới để khôi phục</label>
        <input
          id={'restore-name-' + room.id}
          value={restoreRoomName}
          onChange={event => setRestoreRoomName(event.target.value)}
          required
          minLength={2}
          maxLength={100}
          disabled={busy}
        />
        <div className="admin-inline-actions">
          <button className="primary-button" disabled={busy || restoreRoomName.trim().length < 2}>
            Đổi tên và khôi phục
          </button>
          <button
            type="button"
            className="ghost-button"
            disabled={busy}
            onClick={() => {
              setRestoreRoomId(null);
              setRestoreRoomName('');
              setMessage('');
            }}
          >
            Hủy
          </button>
        </div>
        <p className="admin-inline-hint">
          Tên lớp cũ đã được sử dụng bởi một lớp đang hoạt động. Vui lòng nhập tên khác để khôi phục.
        </p>
      </form>
    );
  }

  function renderRoomRow(room: AdminRoom) {
    return (
      <article className={'admin-room-row' + (room.status === 'ARCHIVED' ? ' archived' : '')} key={room.id}>
        <div className="admin-room-main">
          <h3>{room.name}</h3>
          <p>
            {room.ownerDisplayName} (@{room.ownerUsername}) · {room.members} thành viên ·{' '}
            {room.status === 'ARCHIVED' ? 'Đã lưu trữ' : 'Đang hoạt động'}
            {room.ownerDisabled && <span className="status-badge danger"> · Giảng viên đã bị khóa</span>}
          </p>
        </div>
        <div className="admin-room-actions">
          {room.status === 'ACTIVE' && (
            <>
              <button className="ghost-button" disabled={busy} onClick={() => void openMembers(room.id)}>
                Thành viên
              </button>
              <button
                className="ghost-button"
                disabled={busy}
                onClick={() => {
                  setOwnerRoom(ownerRoom === room.id ? null : room.id);
                  setOwnerUsername('');
                }}
              >
                Đổi giảng viên
              </button>
              <button className="ghost-button danger" disabled={busy} onClick={() => void archive(room)}>
                Lưu trữ
              </button>
            </>
          )}
          {room.status === 'ARCHIVED' && (
            <button className="ghost-button" disabled={busy} onClick={() => void restore(room)}>
              Khôi phục
            </button>
          )}
        </div>
        {ownerRoom === room.id && renderOwnerForm(room)}
        {restoreRoomId === room.id && room.status === 'ARCHIVED' && renderRestoreForm(room)}
        {selectedRoom === room.id && details && renderMembers(room, details)}
      </article>
    );
  }

  function renderRoomList() {
    if (roomsLoading) {
      return (
        <p className="admin-empty" role="status">
          Đang tải danh sách lớp…
        </p>
      );
    }
    if (roomsError) {
      return (
        <p className="admin-empty" role="alert">
          {roomsError}{' '}
          <button type="button" className="ghost-button" onClick={() => void refresh()}>
            Thử lại
          </button>
        </p>
      );
    }
    if (visibleRooms.length === 0) {
      return <p className="admin-empty">{rooms.length ? 'Không tìm thấy lớp phù hợp.' : 'Chưa có lớp nào.'}</p>;
    }
    return <div className="admin-room-list">{visibleRooms.map(room => renderRoomRow(room))}</div>;
  }

  function renderUserRow(account: AdminUser) {
    const ownedCount = account.role === 'TEACHER' ? rooms.filter(room => room.ownerId === account.id).length : 0;
    return (
      <article className="admin-room-row" key={account.id}>
        <div className="admin-room-main">
          <h3>{account.displayName}</h3>
          <p>
            @{account.username} · {roleLabel(account.role)}
            {ownedCount > 0 && ' · Đang làm chủ ' + ownedCount + ' lớp'}
            {account.status === 'DISABLED' && <span className="status-badge danger"> · Đã khóa</span>}
          </p>
        </div>
        {account.role !== 'ADMIN' && (
          <>
            <button
              type="button"
              className={account.status === 'DISABLED' ? 'ghost-button' : 'ghost-button danger'}
              disabled={busy}
              onClick={() => void setAccountDisabled(account, account.status !== 'DISABLED')}
            >
              {account.status === 'DISABLED' ? 'Mở khóa' : 'Khóa'}
            </button>
            <button type="button" className="ghost-button" disabled={busy} onClick={() => void resetPassword(account)}>
              Đặt lại mật khẩu
            </button>
          </>
        )}
        {account.role === 'STUDENT' && (
          <button type="button" className="ghost-button" disabled={busy} onClick={() => void promoteTeacher(account)}>
            Cấp quyền giảng viên
          </button>
        )}
        {account.role === 'TEACHER' && (
          <button
            type="button"
            className="ghost-button danger"
            disabled={busy}
            onClick={() => void revokeTeacher(account)}
          >
            Thu hồi quyền
          </button>
        )}
      </article>
    );
  }

  function renderUserList() {
    if (usersLoading) {
      return (
        <p className="admin-empty" role="status">
          Đang tải danh sách người dùng…
        </p>
      );
    }
    if (usersError) {
      return (
        <p className="admin-empty" role="alert">
          {usersError}{' '}
          <button type="button" className="ghost-button" onClick={() => void refreshUsers()}>
            Thử lại
          </button>
        </p>
      );
    }
    if (users.length === 0) return <p className="admin-empty">Chưa có tài khoản nào.</p>;
    if (visibleUsers.length === 0) return <p className="admin-empty">Không tìm thấy tài khoản phù hợp.</p>;
    return <div className="admin-room-list">{visibleUsers.map(account => renderUserRow(account))}</div>;
  }

  return (
    <section className="dashboard admin-dashboard">
      <nav className="classroom-rail" aria-label="Điều hướng quản trị">
        <RailBrand />
        <div className="rail-links">
          <span className="rail-current">
            <Icon name="home" />
            <span>Quản trị lớp</span>
          </span>
          <button aria-label="Đổi mật khẩu" title="Đổi mật khẩu" onClick={() => setPasswordOpen(true)}>
            <Icon name="settings" />
            <span>Tài khoản</span>
          </button>
        </div>
        <button className="rail-logout" aria-label="Đăng xuất" disabled={logoutBusy} onClick={onLogout}>
          <Icon name="leave" />
        </button>
      </nav>
      <header className="admin-heading">
        <div>
          <p className="eyebrow">QUẢN TRỊ HỆ THỐNG</p>
          <h1>Quản lý lớp học</h1>
          <p>{user.displayName} · Admin</p>
        </div>
        <button
          className="ghost-button"
          disabled={busy}
          onClick={() =>
            void action(async () => {
              await refresh();
              showToast('Đã cập nhật danh sách lớp.');
            })
          }
        >
          Làm mới
        </button>
      </header>
      <p className="form-message" role="status" aria-live="polite">
        {logoutError || message}
      </p>
      <section className="admin-room-section" aria-labelledby="admin-rooms-title">
        <div className="section-heading">
          <h2 id="admin-rooms-title">Quản lý tất cả lớp</h2>
          {!roomsLoading && !roomsError && <span className="count-badge">{rooms.length} lớp</span>}
          <button
            type="button"
            className="primary-button"
            disabled={busy || activeTeachers.length === 0}
            onClick={() => setCreateOpen(value => !value)}
          >
            Tạo lớp
          </button>
        </div>
        {createOpen && (
          <form className="admin-inline-form admin-create-form" onSubmit={createRoom}>
            <label htmlFor="admin-room-name">Tên lớp</label>
            <input
              id="admin-room-name"
              value={newRoomName}
              onChange={event => setNewRoomName(event.target.value)}
              required
              minLength={2}
              maxLength={100}
              disabled={busy}
            />
            <span className="admin-field-label">Giảng viên phụ trách</span>
            <StyledSelect
              id="admin-room-teacher"
              ariaLabel="Giảng viên phụ trách"
              value={newRoomTeacher}
              onChange={setNewRoomTeacher}
              disabled={busy}
              placeholder="Chọn giảng viên"
              options={activeTeachers.map(teacher => ({
                value: teacher.username,
                label: teacher.displayName + ' (@' + teacher.username + ')',
              }))}
            />
            <button className="primary-button" disabled={busy || !newRoomName.trim() || !newRoomTeacher}>
              Tạo lớp và gán giảng viên
            </button>
          </form>
        )}
        {!roomsLoading && !roomsError && (
          <div className="admin-filter-row">
            <label className="admin-filter">
              Tìm lớp hoặc giảng viên
              <input
                value={filter}
                onChange={event => setFilter(event.target.value)}
                placeholder="Tên lớp, giảng viên hoặc tài khoản"
              />
            </label>
            <div className="admin-filter admin-status-filter">
              <span className="admin-field-label">Trạng thái</span>
              <StyledSelect
                ariaLabel="Lọc trạng thái lớp"
                value={statusFilter}
                onChange={value => setStatusFilter(value as StatusFilter)}
                options={STATUS_OPTIONS}
              />
            </div>
          </div>
        )}
        {renderRoomList()}
      </section>
      <section className="admin-room-section" aria-labelledby="admin-users-title">
        <div className="section-heading">
          <h2 id="admin-users-title">Quản lý tài khoản</h2>
          {!usersLoading && !usersError && <span className="count-badge">{users.length} tài khoản</span>}
          <button type="button" className="ghost-button" disabled={busy} onClick={() => void refreshUsers()}>
            Làm mới người dùng
          </button>
        </div>
        {!usersLoading && !usersError && (
          <div className="admin-filter-row">
            <label className="admin-filter">
              Tìm tài khoản
              <input value={userQuery} onChange={event => setUserQuery(event.target.value)} placeholder="Tên hoặc tài khoản" />
            </label>
            <div className="admin-filter admin-status-filter">
              <span className="admin-field-label">Trạng thái</span>
              <StyledSelect
                ariaLabel="Lọc trạng thái tài khoản"
                value={accountFilter}
                onChange={value => setAccountFilter(value as AccountFilter)}
                options={ACCOUNT_STATUS_OPTIONS}
              />
            </div>
          </div>
        )}
        <p className="admin-note">
          Khóa, mở khóa, đặt lại mật khẩu, cấp hoặc thu hồi quyền giảng viên. Không thể thu hồi khi tài khoản vẫn đang
          làm chủ lớp (kể cả lớp đã lưu trữ); hãy chuyển quyền sở hữu các lớp đó trước.
        </p>
        {renderUserList()}
      </section>
      <p className="admin-note">
        Quyền Admin quản lý lớp không cấp quyền vào buổi học, bật mic hoặc chia sẻ màn hình.
      </p>
      {tempPassword && (
        <TempPasswordDialog
          username={tempPassword.username}
          password={tempPassword.password}
          onClose={() => setTempPassword(null)}
        />
      )}
      {passwordOpen && (
        <PasswordDialog
          token={token}
          onClose={() => setPasswordOpen(false)}
          onChanged={() => window.dispatchEvent(new Event('pbl4-session-expired'))}
        />
      )}
    </section>
  );
}
