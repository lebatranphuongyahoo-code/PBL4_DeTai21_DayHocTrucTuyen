import React from 'react';
import { Detail, JoinStatus, Room } from './api';

type Props = {
  rooms: Room[];
  openRoom: Detail | null;
  canCreateClass: boolean;
  busy: boolean;
  inMeeting: boolean;
  joinStatuses: JoinStatus[];
  statusesLoaded: boolean;
  loadError: string;
  onRefresh: () => void;
  onOpen: (roomId: number) => void;
  onCreate: () => void;
  onJoin: () => void;
};

const JOIN_STATUS_TEXT: Record<string, string> = {
  PENDING: 'Đang chờ duyệt',
  REJECTED: 'Đã bị từ chối',
};

function RoomCard({ room, busy, onOpen }: { room: Room; busy: boolean; onOpen: () => void }) {
  return (
    <article className="room-card">
      <div>
        <h3>{room.name}</h3>
        <p>
          {room.owned ? 'Chủ lớp' : 'Thành viên'} · {room.members} người học
        </p>
      </div>
      <button className="ghost-button" disabled={busy} onClick={onOpen}>
        Mở lớp
      </button>
    </article>
  );
}

function EmptyRooms({ canCreateClass }: { canCreateClass: boolean }) {
  return (
    <div className="room-card">
      <div>
        <h3>Bạn chưa tham gia lớp nào</h3>
        <p>
          {canCreateClass
            ? 'Tạo lớp của bạn hoặc nhập mã để tham gia lớp khác.'
            : 'Nhập mã lớp do chủ lớp gửi để gửi yêu cầu tham gia.'}
        </p>
      </div>
    </div>
  );
}

function JoinStatuses({ statuses, loaded }: { statuses: JoinStatus[]; loaded: boolean }) {
  return (
    <section className="join-statuses">
      <h4>Yêu cầu của bạn</h4>
      <p className="password-hint">
        Kết quả tự cập nhật mỗi 5 giây khi trang đang mở. Đây là kết quả yêu cầu; danh sách lớp ở bên trái thể hiện
        quyền tham gia hiện tại.
      </p>
      {!loaded ? (
        <p role="status">Đang tải…</p>
      ) : statuses.length === 0 ? (
        <p>Chưa gửi yêu cầu nào.</p>
      ) : (
        statuses.map(item => (
          <div className="member-row" key={item.roomId}>
            <span>
              {item.roomName}
              <small>{JOIN_STATUS_TEXT[item.status] ?? 'Yêu cầu đã được duyệt'}</small>
            </span>
          </div>
        ))
      )}
    </section>
  );
}

/** The "Lớp học của tôi" screen: the user's classes plus the create/join side card. */
export function ClassList(props: Props) {
  const { rooms, openRoom, canCreateClass, busy, inMeeting, joinStatuses } = props;
  return (
    <div className="dashboard-grid">
      <div>
        <div className="section-heading">
          <h2>Lớp học của tôi</h2>
          <span className="count-badge">{rooms.length} lớp</span>
          <button className="ghost-button" disabled={busy} onClick={props.onRefresh}>
            Làm mới
          </button>
        </div>
        {openRoom && <p role="status">Bạn đang mở lớp “{openRoom.name}”. Bấm “Trang lớp” để quay lại.</p>}
        {props.loadError && (
          <p className="list-error" role="alert">
            {props.loadError}{' '}
            <button type="button" className="ghost-button" disabled={busy} onClick={props.onRefresh}>
              Thử lại
            </button>
          </p>
        )}
        <div className="rooms-list">
          {rooms.length === 0 ? (
            <EmptyRooms canCreateClass={canCreateClass} />
          ) : (
            rooms.map(room => <RoomCard key={room.id} room={room} busy={busy} onOpen={() => props.onOpen(room.id)} />)
          )}
        </div>
      </div>
      {!inMeeting && (
        <aside className="auth-card">
          <h3>{canCreateClass ? 'Tạo hoặc tham gia lớp' : 'Tham gia lớp'}</h3>
          <p>
            {canCreateClass
              ? 'Quyền của bạn được xác định riêng trong mỗi lớp. Người tạo là chủ lớp; người tham gia là thành viên.'
              : 'Nhập mã do chủ lớp gửi để yêu cầu tham gia lớp học.'}
          </p>
          <div className="toolbar">
            {canCreateClass && (
              <button className="primary-button" onClick={props.onCreate}>
                Tạo lớp mới
              </button>
            )}
            <button className="ghost-button" onClick={props.onJoin}>
              Nhập mã lớp
            </button>
          </div>
          <JoinStatuses statuses={joinStatuses} loaded={props.statusesLoaded} />
        </aside>
      )}
    </div>
  );
}
