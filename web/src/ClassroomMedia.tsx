import React, { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useConfirm } from './ConfirmDialog';
import { Icon } from './Icons';
import { MeetingSidebar } from './classroom/MeetingSidebar';
import type { SidebarTab } from './classroom/MeetingSidebar';
import { MeetingStage } from './classroom/MeetingStage';
import { SCREEN, AUDIO } from './classroom/types';
import { SELF_KEY, createSpeakingTracker, meterPercent, rmsInt16 } from './classroom/speaking';
import { unreadCount } from './classroom/tabs';
import { MeetingMiniBar } from './classroom/MeetingMiniBar';
import { miniBarModel } from './classroom/miniBar';
import type { Controls, MediaProps } from './classroom/types';
import { useAudioPlayback } from './classroom/useAudioPlayback';
import { useMediaSocket, sendCommand } from './classroom/useMediaSocket';
import type { SocketHandlers } from './classroom/useMediaSocket';
import { useMeetingChat } from './classroom/useMeetingChat';
import { useMicrophone } from './classroom/useMicrophone';
import { useScreenShare } from './classroom/useScreenShare';

const END_MEETING_MESSAGE =
  'Kết thúc buổi học sẽ ngắt media của tất cả người tham gia. ' +
  'Lớp và danh sách thành viên vẫn được giữ. Tiếp tục?';

type SessionInfoProps = {
  roomName: string;
  ownerName: string;
  connections: number;
  micOn: boolean;
  listening: boolean;
  connected: boolean;
  status: string;
  micLevel: number;
  diagnostics: string;
};

function SessionInfo(props: SessionInfoProps) {
  return (
    <section className="session-information">
      <h2>Thông tin buổi học</h2>
      <div className="session-info-grid">
        <div>
          <Icon name="book" />
          <span>
            <strong>{props.roomName}</strong>
            <small>Người điều hành: {props.ownerName}</small>
          </span>
        </div>
        <div>
          <Icon name="users" />
          <span>
            <strong>{props.connections} kết nối trong phòng</strong>
            <small>
              {props.micOn ? 'Mic của bạn đang bật' : 'Mic của bạn đang tắt'} ·{' '}
              {props.listening ? 'Loa đang bật' : 'Loa đang tắt'}
            </small>
          </span>
        </div>
      </div>
      <span className="connection-state" role="status">
        <i className={props.connected ? 'connected' : ''} />
        {props.status}
      </span>
      {props.micOn && (
        <div className="mic-meter" aria-label="Mức âm lượng mic của bạn">
          <span>Mic của bạn</span>
          <div className="mic-meter-track">
            <i style={{ width: `${meterPercent(props.micLevel)}%` }} />
          </div>
        </div>
      )}
      <details className="media-diagnostics">
        <summary>Thông tin kết nối âm thanh</summary>
        <p>{props.diagnostics || 'Thông tin sẽ cập nhật sau vài giây.'}</p>
      </details>
    </section>
  );
}

/**
 * The live classroom. This component only wires the hooks together:
 * socket (connection), microphone (send audio), playback (hear audio), screen (share/view) and chat.
 */
export function ClassroomMedia(props: MediaProps) {
  const { meetingBusy, meetingId, meetingOpen, roomId, roomName, ownerName, owned, token, user } = props;
  const confirm = useConfirm();
  const [sidebarTab, setSidebarTab] = useState<SidebarTab>('chat');
  const stage = useRef<HTMLElement | null>(null);
  const handlers = useRef<SocketHandlers | null>(null);
  const socket = useRef<WebSocket | null>(null);
  const generation = useRef(0);
  const permissions = useRef<Controls | null>(null);
  const [status, setStatus] = useState('');
  const [controls, setControls] = useState<Controls | null>(null);
  const [diagnostics, setDiagnostics] = useState('');
  const [meetingEnded, setMeetingEnded] = useState(!meetingOpen);
  const [decision, setDecision] = useState('');
  const tracker = useRef(createSpeakingTracker());
  const [speaking, setSpeaking] = useState<string[]>([]);
  const [micLevel, setMicLevel] = useState(0);
  const [now, setNow] = useState(() => Date.now());
  const [seenId, setSeenId] = useState(0);

  const command = (type: string, extra: Record<string, unknown> = {}) => sendCommand(socket, setStatus, type, extra);
  const chat = useMeetingChat(roomId, token, meetingId, meetingOpen);
  const audio = useAudioPlayback(generation);
  const mic = useMicrophone({
    socket, permissions, owned, listen: audio.listen,
    setStatus,
    onLevel: rms => tracker.current.update(SELF_KEY, rms, Date.now()),
  });
  const screen = useScreenShare({ socket, setStatus, command });

  // Poll the client-side tracker; only re-render when the speaking set actually changes.
  useEffect(() => {
    const timer = window.setInterval(() => {
      const t = Date.now();
      const ids = tracker.current.speakingIds(t);
      setSpeaking(prev => (prev.join('|') === ids.join('|') ? prev : ids));
      setMicLevel(tracker.current.level(SELF_KEY, t));
      setNow(t);
    }, 150);
    return () => window.clearInterval(timer);
  }, []);

  const lastChatId = chat.chat.length ? chat.chat[chat.chat.length - 1].id : 0;
  useEffect(() => {
    if (sidebarTab === 'chat' && !props.minimized) setSeenId(lastChatId);
  }, [sidebarTab, lastChatId, props.minimized]);
  const unread = unreadCount(chat.chat, seenId, user.username);

  const ownerPresent = !!controls?.participants.some(p => p.owner);
  const pending = controls?.participants.filter(p => !p.owner && (p.screenRequested || p.micRequested)) ?? [];
  const me = controls?.participants.find(p => p.peerId === controls.peerId);
  const canShare = owned || (!!controls && controls.presenter === controls.peerId);
  const canSpeak = owned || !!me?.micAllowed;

  /** Apply a new permission snapshot: announce decisions on our own requests and stop what we may no longer do. */
  function applyControls(next: Controls) {
    const previous = permissions.current;
    const oldSelf = previous?.participants.find(p => p.peerId === previous.peerId);
    const nextSelf = next.participants.find(p => p.peerId === next.peerId);
    if (oldSelf?.screenRequested && !nextSelf?.screenRequested) {
      setDecision(
        next.presenter === next.peerId
          ? 'Đã được phép chia sẻ. Bấm Chia sẻ bài giảng để chọn nguồn.'
          : 'Yêu cầu chia sẻ đã bị từ chối hoặc hủy.',
      );
    }
    if (oldSelf?.micRequested && !nextSelf?.micRequested) {
      setDecision(
        nextSelf?.micAllowed
          ? 'Đã được phép phát biểu. Bạn tự bấm Bật mic.'
          : 'Yêu cầu phát biểu đã bị từ chối hoặc hủy.',
      );
    }
    permissions.current = next;
    setControls(next);
    if (!nextSelf?.micAllowed) mic.stopMic();
    if (next.presenter !== next.peerId) screen.stopScreen(false);
    audio.pruneSources(new Set(next.participants.map(p => p.sourceId)));
  }

  handlers.current = {
    onSessionStart() {
      setMeetingEnded(false);
      screen.replaceImage('');
      setControls(null);
      setDecision('');
      permissions.current = null;
      audio.receivedAudio.current = 0;
      mic.sentAudio.current = 0;
    },
    onSessionClosed() {
      setMeetingEnded(true);
      setControls(null);
      permissions.current = null;
      setDecision('');
    },
    onSessionEnd() {
      screen.stopScreen(false);
      mic.stopMic();
      audio.stopListening();
      screen.replaceImage('');
    },
    onTick() {
      setDiagnostics(
        `Mic: ${mic.capture.current?.state ?? 'tắt'} · Loa: ${audio.playback.current?.context.state ?? 'tắt'} · ` +
          `Gói gửi/nhận: ${mic.sentAudio.current}/${audio.receivedAudio.current}`,
      );
    },
    onText(message) {
      if (message.type === 'controls') applyControls(message as Controls);
      if (message.type === 'joined') setMeetingEnded(false);
      if (message.type === 'chat' && message.meetingId === meetingId) chat.appendChat(message);
      if (message.type === 'chat-history' && message.meetingId === meetingId) chat.applyHistory(message.messages);
      if (message.type === 'screen-stop') screen.replaceImage('');
      if (message.type === 'notice') setDecision(message.message);
    },
    onBinary(bytes) {
      if (new DataView(bytes).getUint8(0) === SCREEN) screen.showFrame(bytes);
      else {
        if (bytes.byteLength === 653 && new DataView(bytes).getUint8(0) === AUDIO) {
          const view = new DataView(bytes);
          tracker.current.update(view.getBigUint64(1).toString(), rmsInt16(view, 13, 320), Date.now());
        }
        audio.playPacket(bytes);
      }
    },
    onClose(event) {
      if (event.code === 4000) {
        setMeetingEnded(true);
        props.onMeetingEnded();
        props.onCheckMeeting();
      } else if (event.code === 1008) {
        props.onCheckMeeting();
      }
      setControls(null);
      permissions.current = null;
      screen.stopScreen(false);
      mic.stopMic();
      audio.stopListening();
      screen.replaceImage('');
    },
  };
  // Keep this call last: its effect owns the connection and must see the handlers above.
  const link = useMediaSocket({ socket, generation, setStatus, roomId, meetingId, meetingOpen, token, handlers });
  const connected = link.connected;
  const conn = link.conn;
  const retryIn = conn.retryAt ? Math.max(0, Math.ceil((conn.retryAt - now) / 1000)) : 0;
  const connText = conn.retryAt ? `${conn.message} sau ${retryIn} giây…` : conn.message;

  function sendChat(event: FormEvent) {
    event.preventDefault();
    const text = chat.draft.trim();
    if (text && connected && socket.current?.readyState === WebSocket.OPEN) {
      socket.current.send(JSON.stringify({ type: 'chat', text }));
      chat.setDraft('');
    }
  }

  async function endMeeting() {
    const accepted = await confirm({
      title: 'Kết thúc buổi học',
      message: END_MEETING_MESSAGE,
      confirmLabel: 'Kết thúc buổi học',
      danger: true,
    });
    if (accepted) props.onMeetingChange(false);
  }

  function toggleSpeaker() {
    if (audio.listening) audio.stopListening();
    else void audio.listen().catch(() => setStatus('Không mở được loa.'));
  }

  function toggleFullscreen() {
    const request = document.fullscreenElement ? document.exitFullscreen() : stage.current?.requestFullscreen();
    void request?.catch(() => setStatus('Trình duyệt không cho phép phóng to.'));
  }

  function toggleMic() {
    if (mic.micOn) mic.stopMic();
    else void mic.startMic(connected, canSpeak);
  }

  function toggleShare() {
    if (screen.sharing) screen.stopScreen();
    else void screen.startScreen(canShare, connected);
  }

  function requestShare() {
    setDecision(me?.screenRequested ? 'Đã hủy yêu cầu chia sẻ.' : 'Đã gửi yêu cầu chia sẻ. Chờ chủ lớp duyệt.');
    command(me?.screenRequested ? 'screen-cancel' : 'screen-request');
  }

  function requestMic() {
    setDecision('Đã gửi yêu cầu phát biểu. Chờ chủ lớp duyệt.');
    command('mic-request');
  }

  const bar = miniBarModel({ conn, retryIn, micOn: mic.micOn, canSpeak, sharing: screen.sharing, unread });

  return (
    <>
    <div className="classroom-media" hidden={!!props.minimized}>
      <h1 className="visually-hidden">{roomName}</h1>
      <div className="meeting-top">
        <header className="meeting-heading">
          <div className="meeting-status">
            <span className={`conn-bar conn-${conn.kind}`} role="status">
              <i />
              {connText}
            </span>
            <button className="ghost-button" disabled={connected || conn.kind === 'connecting'} onClick={link.reconnect}>
              Kết nối lại
            </button>
          </div>
          {status && <p className="status-line" role="status">{status}</p>}
          {owned && meetingOpen && (
            <button
              className="ghost-button danger end-meeting-button"
              disabled={meetingBusy}
              onClick={() => void endMeeting()}
            >
              Kết thúc buổi học
            </button>
          )}
        </header>
        <div className="classroom-notices">
          {meetingEnded && (
            <div className="request-alert">
              <strong>Buổi học chưa bắt đầu hoặc đã kết thúc. Lớp và danh sách thành viên vẫn được giữ.</strong>
              {owned ? (
                <button className="ghost-button" disabled={meetingBusy} onClick={() => props.onMeetingChange(true)}>
                  Bắt đầu buổi học
                </button>
              ) : (
                <button className="ghost-button" disabled={meetingBusy} onClick={props.onCheckMeeting}>
                  Kiểm tra buổi học
                </button>
              )}
            </div>
          )}
          {connected && !owned && !ownerPresent && (
            <p role="status" className="owner-absent">
              Chủ lớp đang vắng mặt. Buổi học tự kết thúc nếu chủ lớp không kết nối lại trong 10 phút; yêu cầu mới cần
              chờ chủ lớp.
            </p>
          )}
          {decision && <p role="status">{decision}</p>}
          {owned && pending.length > 0 && (
            <div className="request-alert" role="status">
              <strong>{pending.length} người đang chờ duyệt chia sẻ hoặc phát biểu</strong>
              <button className="ghost-button" onClick={() => setSidebarTab('people')}>
                Xem yêu cầu ({pending.length})
              </button>
            </div>
          )}
        </div>
      </div>
      <MeetingStage
        stageRef={stage}
        roomName={roomName}
        ownerName={ownerName}
        speaking={speaking}
        connected={connected}
        image={screen.image}
        sharing={screen.sharing}
        shareBusy={screen.shareBusy}
        micOn={mic.micOn}
        micBusy={mic.micBusy}
        listening={audio.listening}
        canShare={canShare}
        canSpeak={canSpeak}
        ownerPresent={ownerPresent}
        controls={controls}
        me={me}
        onToggleSpeaker={toggleSpeaker}
        onToggleFullscreen={toggleFullscreen}
        onToggleMic={toggleMic}
        onToggleShare={toggleShare}
        onRequestShare={requestShare}
        onRequestMic={requestMic}
        onShowPeople={() => setSidebarTab('people')}
        onExit={props.onExit}
      />
      <MeetingSidebar
        tab={sidebarTab}
        onTab={setSidebarTab}
        owned={owned}
        connected={connected}
        user={user}
        controls={controls}
        pendingCount={pending.length}
        unread={unread}
        speaking={speaking}
        chat={chat.chat}
        chatMore={chat.chatMore}
        chatBusy={chat.chatBusy}
        chatError={chat.chatError}
        draft={chat.draft}
        onDraft={chat.setDraft}
        onSend={sendChat}
        onOlder={() => void chat.olderMessages()}
        onCommand={command}
        onManage={props.onManage}
      />
      <SessionInfo
        roomName={roomName}
        ownerName={ownerName}
        connections={controls?.participants.length ?? 0}
        micOn={mic.micOn}
        listening={audio.listening}
        connected={connected}
        status={connText}
        micLevel={micLevel}
        diagnostics={diagnostics}
      />
      <div className="learning-note">
        <Icon name="book" />
        <p>
          Mỗi câu hỏi mở ra
          <br />
          một điều mới để học.
        </p>
        <span>CLASSROOM · PBL4</span>
      </div>
    </div>
    {props.minimized && (
      <MeetingMiniBar
        roomName={roomName}
        model={bar}
        micBusy={mic.micBusy}
        onToggleMic={toggleMic}
        onReconnect={link.reconnect}
        onRestore={props.onRestore}
        onExit={props.onExit}
      />
    )}
    </>
  );
}
