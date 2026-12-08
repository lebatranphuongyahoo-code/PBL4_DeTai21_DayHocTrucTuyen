import React from 'react';
import type { FormEvent } from 'react';
import type { ChatMessage, User } from '../api';
import { Icon } from '../Icons';
import type { Controls, Participant } from './types';

export type SidebarTab = 'chat' | 'people';

type Props = {
  tab: SidebarTab;
  onTab: (tab: SidebarTab) => void;
  owned: boolean;
  connected: boolean;
  user: User;
  controls: Controls | null;
  pendingCount: number;
  chat: ChatMessage[];
  chatMore: boolean;
  chatBusy: boolean;
  chatError: string;
  draft: string;
  onDraft: (value: string) => void;
  onSend: (event: FormEvent) => void;
  onOlder: () => void;
  onCommand: (type: string, extra?: Record<string, unknown>) => void;
  onManage: () => void;
};

function initials(name: string) {
  return name.slice(0, 2).toUpperCase();
}

function ChatList({ props }: { props: Props }) {
  const { chat, user } = props;
  return (
    <div className="chat-messages" aria-live="polite">
      {props.chatMore && (
        <button className="ghost-button" disabled={props.chatBusy} onClick={props.onOlder}>
          {props.chatBusy ? 'Đang tải…' : 'Tải tin nhắn cũ hơn'}
        </button>
      )}
      {props.chatError && <p role="alert">{props.chatError}</p>}
      {chat.length === 0 && (
        <div className="chat-empty">
          <Icon name="send" />
          <strong>Cùng trao đổi bài học</strong>
          <span>Gửi câu hỏi hoặc lời nhắn cho lớp.</span>
        </div>
      )}
      {chat.map(message => (
        <div className={`chat-entry ${message.username === user.username ? 'mine' : ''}`} key={message.id}>
          <span className="avatar">{initials(message.username)}</span>
          <div>
            <strong>{message.username === user.username ? 'Bạn' : message.username}</strong>
            <p>{message.text}</p>
            <small>{new Date(message.sentAt).toLocaleString('vi-VN')}</small>
          </div>
        </div>
      ))}
    </div>
  );
}

function ModerationRow({ p, controls, connected, onCommand }: {
  p: Participant;
  controls: Controls;
  connected: boolean;
  onCommand: Props['onCommand'];
}) {
  return (
    <div className="permission-row">
      <strong>{p.username}</strong>
      <small>{p.micAllowed ? 'Được bật mic' : 'Mic bị khóa'}</small>
      <button
        className="ghost-button"
        disabled={!connected}
        onClick={() => onCommand('mic-block', { peerId: p.peerId, blocked: !p.micBlocked })}
      >
        {p.micBlocked ? 'Mở mic riêng' : 'Khóa mic riêng'}
      </button>
      {!p.screenRequested && controls.presenter !== p.peerId && (
        <button className="ghost-button" disabled={!connected} onClick={() => onCommand('screen-grant', { peerId: p.peerId })}>
          Mời trình bày
        </button>
      )}
      {p.screenRequested && (
        <>
          <button
            className="ghost-button"
            onClick={() => onCommand('screen-review', { peerId: p.peerId, approve: true })}
          >
            Duyệt chia sẻ
          </button>
          <button
            className="ghost-button"
            onClick={() => onCommand('screen-review', { peerId: p.peerId, approve: false })}
          >
            Từ chối chia sẻ
          </button>
        </>
      )}
      {controls.microphonesLocked && (
        <button
          className="ghost-button"
          onClick={() => onCommand('mic-review', { peerId: p.peerId, approve: !p.micAllowed })}
        >
          {p.micAllowed ? 'Thu hồi quyền mic' : p.micRequested ? 'Duyệt phát biểu' : 'Cho phép bật mic'}
        </button>
      )}
    </div>
  );
}

function Moderation({ controls, connected, onCommand }: Pick<Props, 'controls' | 'connected' | 'onCommand'>) {
  return (
    <section className="moderation-panel">
      <h3>Điều hành buổi học</h3>
      <button
        className="ghost-button"
        disabled={!connected}
        onClick={() => onCommand('mic-lock', { locked: !controls?.microphonesLocked })}
      >
        {controls?.microphonesLocked ? 'Mở quyền mic cả lớp' : 'Khóa mic học viên cả lớp'}
      </button>
      {!!controls?.presenter && (
        <button className="ghost-button" onClick={() => onCommand('screen-revoke')}>
          Dừng người đang chia sẻ
        </button>
      )}
      {controls &&
        controls.participants
          .filter(p => !p.owner)
          .map(p => (
            <ModerationRow key={p.peerId} p={p} controls={controls} connected={connected} onCommand={onCommand} />
          ))}
    </section>
  );
}

function RoomMembers({ controls }: { controls: Controls | null }) {
  return (
    <section className="room-members">
      <h3>Đang kết nối ({controls?.participants.length ?? 0})</h3>
      <p>Một tài khoản có thể có nhiều kết nối.</p>
      {controls?.participants.map(p => (
        <div className="permission-row" key={p.peerId}>
          <strong>
            {p.username}
            {p.peerId === controls.peerId ? ' (bạn)' : ''}
          </strong>
          <small>
            {p.owner ? 'Chủ lớp' : 'Học viên'} ·{' '}
            {controls.presenter === p.peerId ? 'Đang trình bày' : p.micAllowed ? 'Được bật mic' : 'Mic bị khóa'}
          </small>
        </div>
      ))}
    </section>
  );
}

/** Right-hand panel: chat tab and "people in the room" tab (with moderation for the owner). */
export function MeetingSidebar(props: Props) {
  const { tab, controls, connected, owned, pendingCount } = props;
  return (
    <section className="media-panel chat-panel">
      <h2>Trao đổi trong buổi học</h2>
      <div className="sidebar-tabs" role="tablist" aria-label="Trao đổi và thành viên">
        <button role="tab" aria-selected={tab === 'chat'} onClick={() => props.onTab('chat')}>
          Tin nhắn
        </button>
        <button role="tab" aria-selected={tab === 'people'} onClick={() => props.onTab('people')}>
          Trong phòng <span>{controls?.participants.length ?? 0}</span>
          {owned && pendingCount > 0 && <b className="pending-count">{pendingCount} chờ duyệt</b>}
        </button>
      </div>
      <div className="chat-content" hidden={tab !== 'chat'}>
        <ChatList props={props} />
        <form onSubmit={props.onSend}>
          <input
            aria-label="Tin nhắn lớp học"
            value={props.draft}
            onChange={event => props.onDraft(event.target.value)}
            maxLength={500}
            placeholder="Nhập tin nhắn…"
          />
          <button className="ghost-button" title="Gửi" aria-label="Gửi" disabled={!connected || !props.draft.trim()}>
            <Icon name="send" />
          </button>
        </form>
      </div>
      <aside className="meeting-sidebar" hidden={tab !== 'people'}>
        {owned && <Moderation controls={controls} connected={connected} onCommand={props.onCommand} />}
        <RoomMembers controls={controls} />
        <button type="button" className="ghost-button open-management" onClick={props.onManage}>
          Danh sách & quản lý lớp
        </button>
      </aside>
    </section>
  );
}
