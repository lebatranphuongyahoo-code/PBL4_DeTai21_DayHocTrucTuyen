import React from 'react';
import { Activities } from './Activities';
import { Detail } from './api';
import { MeetingHistoryPanel } from './MeetingHistory';

type Props = {
  room: Detail;
  token: string;
  inMeeting: boolean;
  showingMeeting: boolean;
  /** Name of another class whose meeting is running in the background. */
  otherMeetingName?: string;
  busy: boolean;
  onJoinMeeting: () => void;
  onStartMeeting: () => void;
};

function MeetingAction({ room, inMeeting, busy, onJoinMeeting, onStartMeeting }: Omit<Props, 'token' | 'showingMeeting' | 'otherMeetingName'>) {
  if (room.meetingOpen) {
    return (
      <button className="primary-button" disabled={busy} onClick={onJoinMeeting}>
        {inMeeting ? 'Quay lại buổi học' : 'Vào buổi học'}
      </button>
    );
  }
  if (room.owned) {
    return (
      <button className="primary-button" disabled={busy} onClick={onStartMeeting}>
        Bắt đầu buổi học
      </button>
    );
  }
  return <p>Chờ chủ lớp bắt đầu buổi học.</p>;
}

/** The "Trang lớp" screen: meeting status, meeting history and activities of one class. */
export function ClassOverview(props: Props) {
  const { room, token, inMeeting, showingMeeting, busy } = props;
  return (
    <section className="class-overview" hidden={inMeeting && showingMeeting} aria-label="Trang lớp">
      <div className="class-overview-bar">
        <div>
          <span className={'class-meeting-state' + (room.meetingOpen ? ' is-open' : '')}>
            {room.meetingOpen ? 'Buổi học đang diễn ra' : 'Không có buổi học đang diễn ra'}
          </span>
          <p>
            {props.otherMeetingName
              ? 'Bạn đang tham gia buổi học lớp “' + props.otherMeetingName + '” (chạy nền).'
              : inMeeting
              ? 'Bạn đang tham gia buổi học. Xem trang lớp vẫn giữ kết nối.'
              : 'Xem lại các buổi đã học hoặc tham gia buổi đang mở.'}
          </p>
        </div>
        <MeetingAction
          room={room}
          inMeeting={inMeeting}
          busy={busy}
          onJoinMeeting={props.onJoinMeeting}
          onStartMeeting={props.onStartMeeting}
        />
      </div>
      <MeetingHistoryPanel
        key={room.id}
        roomId={room.id}
        token={token}
        owned={room.owned}
        refreshKey={String(room.meetingOpen) + ':' + room.meetingId}
        meetingOpen={room.meetingOpen}
        currentMeetingId={room.meetingId}
        onJoin={props.onJoinMeeting}
        joinBusy={busy}
      />
      <Activities key={'activities-' + room.id} roomId={room.id} token={token} teacher={room.owned} />
    </section>
  );
}
