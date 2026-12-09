import React from 'react';
import type { RefObject } from 'react';
import { Icon } from '../Icons';
import type { Controls, Participant } from './types';
import { initials, nameOf } from './names';
import { speakingKey } from './speaking';

type Props = {
  stageRef: RefObject<HTMLElement | null>;
  roomName: string;
  ownerName: string;
  speaking: string[];
  connected: boolean;
  image: string;
  sharing: boolean;
  shareBusy: boolean;
  micOn: boolean;
  micBusy: boolean;
  listening: boolean;
  canShare: boolean;
  canSpeak: boolean;
  ownerPresent: boolean;
  controls: Controls | null;
  me: Participant | undefined;
  onToggleSpeaker: () => void;
  onToggleFullscreen: () => void;
  onToggleMic: () => void;
  onToggleShare: () => void;
  onRequestShare: () => void;
  onRequestMic: () => void;
  onShowPeople: () => void;
  onExit: () => void;
};

function ParticipantStrip({ controls, speaking }: { controls: Controls | null; speaking: string[] }) {
  return (
    <div className="participant-strip" role="group" aria-label="Người đang kết nối">
      {controls?.participants.map(p => (
        <div className={`participant-tile ${controls.presenter === p.peerId ? 'presenting' : ''} ${
            speaking.includes(speakingKey(p, controls.peerId)) ? 'speaking' : ''
          }`} key={p.peerId}>
          <span className="avatar">{initials(nameOf(p))}</span>
          <strong>
            {nameOf(p)}
            {p.peerId === controls.peerId ? ' (bạn)' : ''}
          </strong>
          <small>{p.owner ? 'Chủ lớp' : 'Thành viên'}</small>
        </div>
      ))}
    </div>
  );
}

function StageScreen({ image, sharing }: { image: string; sharing: boolean }) {
  if (image && !sharing) return <img className="shared-screen" src={image} alt="Màn hình đang được chia sẻ" />;
  return (
    <div className="stage-waiting">
      <div className="whiteboard-art">
        <Icon name="screen" />
        <span>Bài giảng trực tiếp</span>
        <i />
        <i />
        <i />
      </div>
      <strong>{sharing ? 'Bạn đang trình bày' : 'Sẵn sàng vào bài học'}</strong>
      <p>
        {sharing
          ? 'Cửa sổ bài giảng đang được gửi tới lớp.'
          : 'Màn hình bài giảng sẽ xuất hiện tại đây khi bắt đầu chia sẻ.'}
      </p>
    </div>
  );
}

/** The lecture stage: shared screen, participant strip and the floating call controls. */
export function MeetingStage(props: Props) {
  const { connected, listening, micOn, micBusy, sharing, shareBusy, canShare, canSpeak, ownerPresent, me } = props;
  const micLabel = !canSpeak ? 'Mic đang bị khóa' : micBusy ? 'Đang mở mic…' : micOn ? 'Tắt mic' : 'Bật mic';
  const requestLabel = me?.screenRequested ? 'Hủy yêu cầu chia sẻ' : 'Xin chia sẻ màn hình';
  const shareLabel = shareBusy ? 'Đang chọn nguồn…' : sharing ? 'Dừng chia sẻ' : 'Chia sẻ bài giảng';
  return (
    <section className="media-panel lecture-panel" ref={props.stageRef}>
      <div className="stage-label">
        <span className={connected ? 'live-dot connected' : 'live-dot'} />
        {connected ? 'Đã kết nối' : 'Chưa kết nối'}
      </div>
      <div className="stage-course">
        <span className="avatar">{initials(props.ownerName)}</span>
        <div>
          <strong>{props.roomName}</strong>
          <small>{props.ownerName} · Chủ lớp</small>
        </div>
      </div>
      <div className="screen-placeholder">
        <StageScreen image={props.image} sharing={sharing} />
      </div>
      <ParticipantStrip controls={props.controls} speaking={props.speaking} />
      <div className="media-controls">
        <button
          className="ghost-button round-control"
          title={listening ? 'Tắt loa' : 'Bật loa'}
          aria-label={listening ? 'Tắt loa' : 'Bật loa'}
          disabled={!connected}
          aria-pressed={listening}
          onClick={props.onToggleSpeaker}
        >
          <Icon name="volume" />
          {!listening && <span className="control-slash" />}
        </button>
        <button
          className="ghost-button round-control"
          title="Phóng to bài giảng"
          aria-label="Phóng to bài giảng"
          disabled={!document.fullscreenEnabled}
          onClick={props.onToggleFullscreen}
        >
          <Icon name="expand" />
        </button>
        <button
          className="ghost-button round-control"
          disabled={!connected || micBusy || !canSpeak}
          title={micLabel}
          aria-label={micLabel}
          aria-pressed={micOn}
          onClick={props.onToggleMic}
        >
          <Icon name="mic" />
          {!micOn && <span className="control-slash" />}
        </button>
        <button
          className="round-control leave-control"
          title="Rời buổi học"
          aria-label="Rời buổi học"
          onClick={props.onExit}
        >
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M3 16c-2-2-2-4 0-6 4-4 14-4 18 0 2 2 2 4 0 6l-5-2v-3H8v3Z" fill="currentColor" />
          </svg>
        </button>
        {canShare ? (
          <button
            className="ghost-button round-control"
            title={sharing ? 'Dừng chia sẻ' : 'Chia sẻ bài giảng'}
            aria-label={shareLabel}
            aria-pressed={sharing}
            disabled={!connected || shareBusy}
            onClick={props.onToggleShare}
          >
            <Icon name="screen" />
          </button>
        ) : (
          <button
            className="ghost-button round-control"
            title={requestLabel}
            aria-label={requestLabel}
            disabled={!connected || (!ownerPresent && !me?.screenRequested)}
            onClick={props.onRequestShare}
          >
            <Icon name="screen" />
          </button>
        )}
        <button
          className="ghost-button round-control"
          title="Trong phòng & điều hành"
          aria-label="Trong phòng & điều hành"
          onClick={props.onShowPeople}
        >
          <Icon name="settings" />
        </button>
      </div>
      {!canSpeak && (
        <button
          className="speech-request ghost-button"
          disabled={!connected || !ownerPresent || me?.micRequested}
          onClick={props.onRequestMic}
        >
          {me?.micRequested ? 'Đang chờ cho phép phát biểu' : 'Xin phát biểu'}
        </button>
      )}
    </section>
  );
}
