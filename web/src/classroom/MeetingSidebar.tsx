import React, { useEffect, useRef, useState } from 'react';
import type { FormEvent, KeyboardEvent } from 'react';
import type { ChatMessage, User } from '../api';
import { Icon } from '../Icons';
import { initials, nameOf } from './names';
import { speakingKey } from './speaking';
import { nearBottom, nextTabIndex } from './tabs';
import type { Controls, Participant } from './types';

export type SidebarTab = 'chat' | 'people';

const TABS: SidebarTab[] = ['chat', 'people'];
const CHAT_LIMIT = 500;
const COUNTER_FROM = 400;

type Props = {
  tab: SidebarTab;
  onTab: (tab: SidebarTab) => void;
  owned: boolean;
  connected: boolean;
  user: User;
  controls: Controls | null;
  pendingCount: number;
  /** Messages from others that arrived while the chat tab was not visible. */
  unread: number;
  /** Tracker keys of everyone speaking right now (see speakingKey). */
  speaking: string[];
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

function ChatList({ props, visible }: { props: Props; visible: boolean }) {
  const { chat, user } = props;
  const box = useRef<HTMLDivElement | null>(null);
  const stick = useRef(true);
  const lastId = chat.length ? chat[chat.length - 1].id : 0;
  const lastMine = chat.length > 0 && chat[chat.length - 1].username === user.username;
  const [hasNew, setHasNew] = useState(false);

  function toBottom() {
    const el = box.current;
    if (el) el.scrollTop = el.scrollHeight;
    stick.current = true;
    setHasNew(false);
  }

  // Back on this tab: the hidden list lost its scroll position.
  useEffect(() => {
    if (visible) toBottom();
  }, [visible]);

  // A new last message: follow it when the user is at the bottom (or wrote it), otherwise offer a button.
  useEffect(() => {
    if (!visible || !lastId) return;
    if (stick.current || lastMine) toBottom();
    else setHasNew(true);
  }, [lastId]);

  return (
    <div
      className="chat-messages"
      aria-live="polite"
      ref={box}
      onScroll={event => {
        const el = event.currentTarget;
        stick.current = nearBottom(el.scrollHeight, el.scrollTop, el.clientHeight);
        if (stick.current) setHasNew(false);
      }}
    >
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
          <span className="avatar">{initials(nameOf(message))}</span>
          <div>
            <strong>{message.username === user.username ? 'Bạn' : nameOf(message)}</strong>
            <p>{message.text}</p>
            <small>{new Date(message.sentAt).toLocaleString('vi-VN')}</small>
          </div>
        </div>
      ))}
      {hasNew && (
        <button type="button" className="new-messages-button" onClick={toBottom}>
          Có tin mới ↓
        </button>
      )}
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
      <strong>{nameOf(p)}</strong>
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

function RoomMembers({ controls, speaking }: { controls: Controls | null; speaking: string[] }) {
  return (
    <section className="room-members">
      <h3>Đang kết nối ({controls?.participants.length ?? 0})</h3>
      <p>Một tài khoản có thể có nhiều kết nối.</p>
      {controls?.participants.map(p => {
        const talking = speaking.includes(speakingKey(p, controls.peerId));
        return (
          <div className={`permission-row ${talking ? 'speaking' : ''}`} key={p.peerId}>
            <strong>
              {nameOf(p)}
              {p.peerId === controls.peerId ? ' (bạn)' : ''}
              {talking && <span className="speaking-badge"> · đang nói</span>}
            </strong>
            <small>
              {p.owner ? 'Chủ lớp' : 'Học viên'} ·{' '}
              {controls.presenter === p.peerId ? 'Đang trình bày' : p.micAllowed ? 'Được bật mic' : 'Mic bị khóa'}
            </small>
          </div>
        );
      })}
    </section>
  );
}

/** Right-hand panel: chat tab and "people in the room" tab (with moderation for the owner). */
export function MeetingSidebar(props: Props) {
  const { tab, controls, connected, owned, pendingCount, unread } = props;

  function onTabKey(event: KeyboardEvent<HTMLDivElement>) {
    const next = nextTabIndex(event.key, TABS.indexOf(tab), TABS.length);
    if (next === null) return;
    event.preventDefault();
    props.onTab(TABS[next]);
    event.currentTarget.querySelectorAll<HTMLElement>('[role="tab"]')[next]?.focus();
  }

  return (
    <section className="media-panel chat-panel">
      <h2>Trao đổi trong buổi học</h2>
      <div className="sidebar-tabs" role="tablist" aria-label="Trao đổi và thành viên" onKeyDown={onTabKey}>
        <button
          role="tab"
          id="meeting-tab-chat"
          aria-selected={tab === 'chat'}
          aria-controls="meeting-panel-chat"
          tabIndex={tab === 'chat' ? 0 : -1}
          onClick={() => props.onTab('chat')}
        >
          Tin nhắn
          {tab !== 'chat' && unread > 0 && (
            <b className="unread-badge" aria-label={`${unread} tin chưa đọc`}>
              {unread > 99 ? '99+' : unread}
            </b>
          )}
        </button>
        <button
          role="tab"
          id="meeting-tab-people"
          aria-selected={tab === 'people'}
          aria-controls="meeting-panel-people"
          tabIndex={tab === 'people' ? 0 : -1}
          onClick={() => props.onTab('people')}
        >
          Trong phòng <span>{controls?.participants.length ?? 0}</span>
          {owned && pendingCount > 0 && <b className="pending-count">{pendingCount} chờ duyệt</b>}
        </button>
      </div>
      <div
        className="chat-content"
        role="tabpanel"
        id="meeting-panel-chat"
        aria-labelledby="meeting-tab-chat"
        hidden={tab !== 'chat'}
      >
        <ChatList props={props} visible={tab === 'chat'} />
        <form onSubmit={props.onSend}>
          <input
            aria-label="Tin nhắn lớp học"
            value={props.draft}
            onChange={event => props.onDraft(event.target.value)}
            maxLength={CHAT_LIMIT}
            placeholder="Nhập tin nhắn…"
          />
          {props.draft.length > COUNTER_FROM && (
            <small className={`char-count ${props.draft.length >= CHAT_LIMIT ? 'limit' : ''}`} aria-live="polite">
              {props.draft.length}/{CHAT_LIMIT}
            </small>
          )}
          <button className="ghost-button" title="Gửi" aria-label="Gửi" disabled={!connected || !props.draft.trim()}>
            <Icon name="send" />
          </button>
        </form>
      </div>
      <aside
        className="meeting-sidebar"
        role="tabpanel"
        id="meeting-panel-people"
        aria-labelledby="meeting-tab-people"
        hidden={tab !== 'people'}
      >
        {owned && <Moderation controls={controls} connected={connected} onCommand={props.onCommand} />}
        <RoomMembers controls={controls} speaking={props.speaking} />
        <button type="button" className="ghost-button open-management" onClick={props.onManage}>
          Danh sách & quản lý lớp
        </button>
      </aside>
    </section>
  );
}
