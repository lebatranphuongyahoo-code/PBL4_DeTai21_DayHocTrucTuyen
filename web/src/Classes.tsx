import React, { useEffect, useRef, useState } from 'react';
import { api, ApiError, Detail, JoinRequest, JoinStatus, Member, Room, User } from './api';
import { ClassList } from './ClassList';
import { ClassManagement } from './ClassManagement';
import { ClassOverview } from './ClassOverview';
import { ClassroomMedia } from './ClassroomMedia';
import { useConfirm } from './ConfirmDialog';
import { Icon, RailBrand } from './Icons';
import { PasswordDialog } from './PasswordDialog';
import { RoomEntryDialog } from './RoomEntryDialog';
import { currentRoute, formatHash, navigate, Route } from './router';
import { showToast } from './Toast';

type Props = {
  user: User;
  token: string;
  initial: Room[];
  onLogout: () => void;
  logoutBusy: boolean;
  logoutError: string;
};
type EntryMode = 'create' | 'join';

export function Classes({ user, token, initial, onLogout, logoutBusy, logoutError }: Props) {
  const confirm = useConfirm();
  const canCreateClass = user.role === 'TEACHER';
  const [rooms, setRooms] = useState(initial);
  const [passwordOpen, setPasswordOpen] = useState(false);
  const [entryOpen, setEntryOpen] = useState(false);
  const [entryMode, setEntryMode] = useState<EntryMode>('create');
  // Race guards for polling: `mutation` blocks polls while a user action runs, and `revision`
  // is bumped by every action so a poll that started before the action discards its result.
  const mutation = useRef(false);
  const revision = useRef(0);
  const [managementOpen, setManagementOpen] = useState(false);
  const [room, setRoom] = useState<Detail | null>(null);
  const [showingClasses, setShowingClasses] = useState(true);
  const [joinedMeeting, setJoinedMeeting] = useState<number | null>(null);
  const [showingMeeting, setShowingMeeting] = useState(false);
  const inMeeting = !!room && joinedMeeting !== null && room.meetingOpen && room.meetingId === joinedMeeting;
  const [requests, setRequests] = useState<JoinRequest[]>([]);
  const [joinStatuses, setJoinStatuses] = useState<JoinStatus[]>([]);
  const [message, setMessage] = useState('');
  const [listError, setListError] = useState('');
  const [statusesLoaded, setStatusesLoaded] = useState(false);
  // Becomes true once the route from the URL (F5 / shared link) has been applied; until then the hash is left alone.
  const [routeReady, setRouteReady] = useState(false);
  const [busy, setBusy] = useState(false);

  async function refresh() {
    const list = await api('/rooms', 'GET', undefined, token);
    setRooms(list.rooms ?? []);
    const statuses = await api('/rooms/join-requests', 'GET', undefined, token);
    setJoinStatuses(statuses.joinStatuses ?? []);
    setStatusesLoaded(true);
    setListError('');
  }

  useEffect(() => {
    let active = true;
    let inFlight = false;
    async function poll() {
      if (inFlight || document.hidden || mutation.current) return;
      inFlight = true;
      const startedAt = revision.current;
      const valid = () => active && !mutation.current && startedAt === revision.current;
      try {
        if (showingClasses) {
          const [list, statuses] = await Promise.all([
            api('/rooms', 'GET', undefined, token),
            api('/rooms/join-requests', 'GET', undefined, token),
          ]);
          if (valid()) {
            setRooms(list.rooms ?? []);
            setJoinStatuses(statuses.joinStatuses ?? []);
            setStatusesLoaded(true);
            setListError('');
          }
        }
        if (room) {
          const reply = await api('/rooms/' + room.id, 'GET', undefined, token);
          if (valid()) setRoom(previous => (previous?.id === reply.room?.id ? reply.room! : previous));
        }
        if (room?.owned && managementOpen) {
          const reply = await api('/rooms/' + room.id + '/requests', 'GET', undefined, token);
          if (valid()) setRequests(reply.requests ?? []);
        }
      } catch (error) {
        const text = error instanceof Error ? error.message : 'Không cập nhật được lớp. Hãy thử Làm mới.';
        if (valid()) {
          if (showingClasses) setListError(text);
          else setMessage(text);
        }
      } finally {
        inFlight = false;
      }
    }
    void poll();
    const timer = window.setInterval(() => void poll(), 5000);
    return () => {
      active = false;
      window.clearInterval(timer);
    };
  }, [token, room?.id, managementOpen, showingClasses]);

  /** Runs one user action at a time; polling pauses meanwhile and stale polls are discarded. */
  async function action(work: () => Promise<unknown>) {
    if (mutation.current) return;
    ++revision.current;
    mutation.current = true;
    setBusy(true);
    setMessage('');
    try {
      await work();
    } catch (error) {
      setMessage(error instanceof Error ? error.message : 'Thao tác thất bại.');
    } finally {
      mutation.current = false;
      setBusy(false);
    }
  }

  async function submitEntry(value: string) {
    if (entryMode === 'create' && !canCreateClass) return;
    await action(async () => {
      if (entryMode === 'create') {
        await api('/rooms', 'POST', { name: value }, token);
        await refresh();
        showToast('Đã tạo lớp. Bấm Vào lớp để bắt đầu.');
      } else {
        await api('/rooms/join-requests', 'POST', { code: value }, token);
        await refresh();
        showToast('Đã gửi yêu cầu. Kết quả sẽ tự cập nhật sau khi chủ lớp duyệt.');
      }
      setEntryOpen(false);
    });
  }

  async function open(id: number, navigate = false) {
    if (inMeeting && room.id !== id) {
      setMessage('Rời buổi học hiện tại bằng nút điện thoại đỏ trước khi vào lớp khác.');
      return;
    }
    const reply = await api('/rooms/' + id, 'GET', undefined, token);
    if (reply.room?.owned) {
      const pending = await api('/rooms/' + id + '/requests', 'GET', undefined, token);
      setRequests(pending.requests ?? []);
    } else {
      setRequests([]);
    }
    if (room?.id !== id) setJoinedMeeting(null);
    setRoom(reply.room!);
    if (navigate) {
      setShowingClasses(false);
      setShowingMeeting(false);
      setManagementOpen(false);
    }
    return reply.room;
  }

  function showClassList() {
    setManagementOpen(false);
    setShowingClasses(true);
    void action(refresh);
  }

  function showClassHome() {
    setManagementOpen(false);
    setShowingClasses(false);
    setShowingMeeting(false);
  }

  function showMeeting() {
    setManagementOpen(false);
    setShowingClasses(false);
    setShowingMeeting(true);
  }

  function leaveMeeting() {
    ++revision.current;
    setJoinedMeeting(null);
    setShowingMeeting(false);
    setManagementOpen(false);
  }

  async function joinMeeting() {
    if (!room) return;
    const next = await open(room.id);
    if (!next?.meetingOpen || next.meetingId === null) {
      setMessage('Buổi học đã kết thúc hoặc chưa mở. Chờ chủ lớp bắt đầu.');
      return;
    }
    setJoinedMeeting(next.meetingId);
    showMeeting();
  }

  async function changeMeeting(openMeeting: boolean) {
    if (!room) return;
    await api('/rooms/' + room.id + '/meeting/' + (openMeeting ? 'start' : 'end'), 'POST', undefined, token);
    const next = await open(room.id);
    setJoinedMeeting(openMeeting && next?.meetingOpen ? next.meetingId : null);
    setShowingMeeting(openMeeting);
    setShowingClasses(false);
    setManagementOpen(false);
  }

  function openEntry(mode: EntryMode) {
    setMessage('');
    setEntryMode(mode);
    setEntryOpen(true);
  }

  function openManagement(current: Detail) {
    setManagementOpen(true);
    setShowingClasses(false);
    void action(() => open(current.id));
  }

  async function removeMember(current: Detail, member: Member) {
    const accepted = await confirm({
      title: 'Xóa thành viên',
      message:
        'Xóa ' + member.displayName + ' khỏi lớp? Người này sẽ mất quyền truy cập và cần được thêm hoặc duyệt lại.',
      confirmLabel: 'Xóa khỏi lớp',
      danger: true,
    });
    if (!accepted) return;
    await action(async () => {
      await api('/rooms/' + current.id + '/members/' + member.id, 'DELETE', undefined, token);
      await open(current.id);
      setMessage('Đã xóa ' + member.displayName + ' khỏi lớp.');
    });
  }

  async function archiveRoom(current: Detail) {
    const accepted = await confirm({
      title: 'Lưu trữ lớp',
      message:
        'Lưu trữ lớp sẽ dừng quyền truy cập của mọi thành viên. ' +
        'Chỉ quản trị viên mới có thể khôi phục lớp đã lưu trữ. Tiếp tục?',
      confirmLabel: 'Lưu trữ lớp',
      danger: true,
    });
    if (!accepted) return;
    await action(async () => {
      await api('/rooms/' + current.id + '/archive', 'POST', undefined, token);
      setManagementOpen(false);
      setRoom(null);
      await refresh();
      showToast('Đã lưu trữ lớp.');
    });
  }

  async function leaveRoom(current: Detail) {
    const accepted = await confirm({
      title: 'Rút khỏi lớp',
      message: 'Rút khỏi danh sách lớp? Bạn sẽ cần được duyệt lại để vào lớp.',
      confirmLabel: 'Rút khỏi lớp',
      danger: true,
    });
    if (!accepted) return;
    await action(async () => {
      await api('/rooms/' + current.id + '/leave', 'POST', undefined, token);
      setManagementOpen(false);
      setRoom(null);
      await refresh();
      showToast('Đã rút khỏi lớp.');
    });
  }

  function addMember(current: Detail, username: string) {
    void action(async () => {
      if (current.members.some(member => member.username === username)) {
        setMessage('Tài khoản này đã là thành viên lớp.');
        return;
      }
      await api('/rooms/' + current.id + '/members', 'POST', { username }, token);
      await open(current.id);
      showToast('Đã thêm học viên vào lớp.');
    });
  }

  function reviewRequest(current: Detail, account: number, approve: boolean) {
    void action(async () => {
      await api('/rooms/' + current.id + '/requests/' + account, 'POST', { approve }, token);
      await open(current.id);
      showToast(approve ? 'Đã duyệt học viên vào lớp.' : 'Đã từ chối yêu cầu tham gia.');
    });
  }

  function onMeetingEnded(current: Detail) {
    leaveMeeting();
    setRoom(previous => (previous?.id === current.id ? { ...previous, meetingOpen: false } : previous));
  }

  const route: Route =
    !room || showingClasses
      ? { name: 'classes' }
      : inMeeting && showingMeeting
        ? { name: 'meeting', id: room.id }
        : { name: 'class', id: room.id };
  const routeHash = formatHash(route);
  // Always-current view of the state for the hashchange listener (registered once).
  const latest = useRef({ room, inMeeting, showingMeeting, routeHash, routeReady });
  latest.current = { room, inMeeting, showingMeeting, routeHash, routeReady };

  async function enterRoute(target: Extract<Route, { id: number }>) {
    try {
      const next = await open(target.id, true);
      if (target.name === 'meeting') {
        if (next?.meetingOpen && next.meetingId !== null) {
          setJoinedMeeting(next.meetingId);
          showMeeting();
        } else {
          setMessage('Buổi học đã kết thúc hoặc chưa mở. Chờ chủ lớp bắt đầu.');
        }
      }
    } catch (error) {
      setShowingClasses(true);
      navigate({ name: 'classes' }, true);
      const denied = error instanceof ApiError && (error.status === 403 || error.status === 404);
      setMessage(
        denied
          ? 'Bạn không còn quyền vào lớp này hoặc lớp không tồn tại.'
          : error instanceof Error
            ? error.message
            : 'Không mở được lớp.',
      );
    }
  }

  // F5 / shared link: apply the route from the URL once, after the session is restored.
  useEffect(() => {
    const target = currentRoute();
    if (target.name === 'class' || target.name === 'meeting') void action(() => enterRoute(target));
    setRouteReady(true);
  }, []);

  // State -> URL: push a history entry whenever the visible screen changes.
  useEffect(() => {
    if (routeReady) navigate(route);
  }, [routeHash, routeReady]);

  // URL -> state: Back/Forward. Leaving the meeting screen goes through the same leaveMeeting() flow.
  useEffect(() => {
    function onHashChange() {
      const now = latest.current;
      const target = currentRoute();
      if (!now.routeReady || formatHash(target) === now.routeHash) return;
      if (now.inMeeting && now.showingMeeting && target.name !== 'meeting') leaveMeeting();
      if (target.name === 'class' || target.name === 'meeting') {
        if (now.room?.id === target.id && (target.name === 'class' || now.inMeeting)) {
          if (target.name === 'meeting') showMeeting();
          else showClassHome();
        } else void action(() => enterRoute(target));
      } else if (now.room) {
        setManagementOpen(false);
        setShowingClasses(true);
      }
    }
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  const showingClassPage = !!room && !showingClasses;
  let dashboardClass = 'dashboard';
  if (inMeeting && showingMeeting && !showingClasses) dashboardClass = 'dashboard meeting-dashboard';
  else if (showingClassPage) dashboardClass = 'dashboard class-dashboard';

  function renderRailLinks() {
    return (
      <div className="rail-links">
        <button
          className={showingClasses ? 'active' : ''}
          aria-label="Danh sách lớp"
          title="Danh sách lớp"
          onClick={showClassList}
        >
          <Icon name="home" />
          <span>Lớp học</span>
        </button>
        {room && (
          <button className={!showingClasses && !(inMeeting && showingMeeting) ? 'active' : ''} onClick={showClassHome}>
            <Icon name="book" />
            <span>Trang lớp</span>
          </button>
        )}
        {inMeeting && (
          <button className={!showingClasses && showingMeeting ? 'active' : ''} onClick={showMeeting}>
            <Icon name="screen" />
            <span>Phòng học</span>
          </button>
        )}
        {room ? (
          <button onClick={() => openManagement(room)}>
            <Icon name="users" />
            <span>Quản lý lớp</span>
          </button>
        ) : (
          canCreateClass && (
            <button onClick={() => openEntry('create')}>
              <Icon name="users" />
              <span>Tạo lớp</span>
            </button>
          )
        )}
        {!room && (
          <button onClick={() => openEntry('join')}>
            <Icon name="users" />
            <span>Tham gia</span>
          </button>
        )}
        <button aria-label="Đổi mật khẩu" onClick={() => setPasswordOpen(true)}>
          <Icon name="settings" />
          <span>Tài khoản</span>
        </button>
      </div>
    );
  }

  function renderRoom(current: Detail) {
    return (
      <div hidden={showingClasses}>
        <ClassOverview
          room={current}
          token={token}
          inMeeting={inMeeting}
          showingMeeting={showingMeeting}
          busy={busy}
          onJoinMeeting={() => void action(joinMeeting)}
          onStartMeeting={() => void action(() => changeMeeting(true))}
        />
        {inMeeting && (
          <div hidden={!showingMeeting}>
            <ClassroomMedia
              roomId={current.id}
              roomName={current.name}
              ownerName={current.owner}
              owned={current.owned}
              token={token}
              user={user}
              meetingId={current.meetingId}
              meetingOpen={current.meetingOpen}
              meetingBusy={busy}
              onCheckMeeting={() => void action(() => open(current.id))}
              onMeetingEnded={() => onMeetingEnded(current)}
              onMeetingChange={openMeeting => void action(() => changeMeeting(openMeeting))}
              onExit={leaveMeeting}
              onManage={() => {
                setManagementOpen(true);
                void action(() => open(current.id));
              }}
            />
          </div>
        )}
        {managementOpen && (
          <ClassManagement
            room={current}
            token={token}
            requests={requests}
            busy={busy}
            message={message}
            onClose={() => setManagementOpen(false)}
            onRefresh={() => void action(() => open(current.id))}
            onAdd={username => addMember(current, username)}
            onRemove={member => void removeMember(current, member)}
            onReview={(account, approve) => reviewRequest(current, account, approve)}
            onArchive={() => void archiveRoom(current)}
            onLeave={() => void leaveRoom(current)}
          />
        )}
      </div>
    );
  }

  return (
    <section className={dashboardClass}>
      <nav className="classroom-rail" aria-label="Điều hướng">
        <RailBrand />
        {renderRailLinks()}
        <button className="rail-logout" aria-label="Đăng xuất" disabled={logoutBusy} onClick={onLogout}>
          <Icon name="leave" />
        </button>
      </nav>
      <div className="dashboard-heading">
        <div>
          <p className="eyebrow">KHÔNG GIAN CỦA BẠN</p>
          <h1>
            {showingClassPage ? (
              room.name
            ) : (
              <>
                Xin chào,
                <br />
                <span>{user.displayName}</span>
              </>
            )}
          </h1>
          <p>{showingClassPage ? 'Giáo viên: ' + room.owner : 'Quản lý và tham gia lớp học của bạn.'}</p>
        </div>
      </div>
      <p className="form-message" role="alert">
        {logoutError || message}
      </p>
      {(!room || showingClasses) && (
        <ClassList
          rooms={rooms}
          openRoom={room}
          canCreateClass={canCreateClass}
          busy={busy}
          inMeeting={inMeeting}
          joinStatuses={joinStatuses}
          statusesLoaded={statusesLoaded}
          loadError={listError}
          onRefresh={() => void action(refresh)}
          onOpen={id => void action(() => open(id, true))}
          onCreate={() => openEntry('create')}
          onJoin={() => openEntry('join')}
        />
      )}
      {room && renderRoom(room)}
      {passwordOpen && (
        <PasswordDialog
          token={token}
          onClose={() => setPasswordOpen(false)}
          onChanged={() => window.dispatchEvent(new Event('pbl4-session-expired'))}
        />
      )}
      {entryOpen && (entryMode === 'join' || canCreateClass) && (
        <RoomEntryDialog
          teacher={entryMode === 'create'}
          busy={busy}
          message={message}
          onClose={() => setEntryOpen(false)}
          onSubmit={value => void submitEntry(value)}
        />
      )}
    </section>
  );
}
