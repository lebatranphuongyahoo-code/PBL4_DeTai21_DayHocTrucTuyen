import { useEffect, useRef, useState } from 'react';
import { api } from '../api';
import type { MutableRefObject } from 'react';
import type { ConnState, CounterRef, SocketRef } from './types';
import { nameOf } from './names';

/** Callbacks the component supplies; kept in a ref so the socket effect never captures stale state. */
export type SocketHandlers = {
  /** A fresh connection attempt starts (meeting is open): reset per-connection state. */
  onSessionStart: () => void;
  /** The meeting is not open: nothing will connect. */
  onSessionClosed: () => void;
  /** The effect is torn down (unmount, reconnect, meeting change): stop devices and clear the stage. */
  onSessionEnd: () => void;
  /** Every 5 seconds while the effect is alive, used for diagnostics. */
  onTick: () => void;
  /** A parsed JSON message from the server (after the generic status handling below). */
  onText: (message: any) => void;
  /** A non-empty binary frame. */
  onBinary: (bytes: ArrayBuffer) => void;
  /** The socket closed; runs before the generic reconnect/status handling. */
  onClose: (event: CloseEvent) => void;
};

type Options = {
  /** Shared with the microphone/screen hooks, which send on the same socket. */
  socket: SocketRef;
  /** Incremented whenever a session ends; async work compares it to detect staleness. */
  generation: CounterRef;
  setStatus: (status: string) => void;
  roomId: number;
  meetingId: number | null;
  meetingOpen: boolean;
  token: string;
  handlers: MutableRefObject<SocketHandlers | null>;
};

const PING_INTERVAL_MS = 5000;
const SILENCE_TIMEOUT_MS = 45_000;
const MAX_RECONNECTS = 5;

/** Sends a control command, or tells the user to reconnect first. */
export function sendCommand(
  socket: SocketRef,
  setStatus: (status: string) => void,
  type: string,
  extra: Record<string, unknown> = {},
) {
  if (socket.current?.readyState === WebSocket.OPEN) socket.current.send(JSON.stringify({ type, ...extra }));
  else setStatus('Chưa kết nối media. Hãy bấm Kết nối lại trước khi điều hành.');
}

/**
 * Owns the classroom WebSocket: one-time ticket, join message, 5 s ping, 45 s silence timeout and
 * automatic reconnect (2/4/8 s backoff, at most 5 tries; close codes 4000/1008 never retry).
 * `generation` invalidates callbacks of older sockets so a late event cannot touch a newer session.
 */
export function useMediaSocket({ socket, generation, setStatus, roomId, meetingId, meetingOpen, token, handlers }: Options) {
  const reconnectTimer = useRef<number | undefined>(undefined);
  const reconnectTries = useRef(0);
  const [connected, setConnected] = useState(false);
  const [conn, setConn] = useState<ConnState>({ kind: 'connecting', message: 'Đang kết nối phòng học…' });
  const roomFull = useRef(false);
  const [attempt, setAttempt] = useState(0);

  /** Manual reconnect: cancel a pending retry, reset the backoff and start a new attempt. */
  function reconnect() {
    window.clearTimeout(reconnectTimer.current);
    reconnectTimer.current = undefined;
    reconnectTries.current = 0;
    setAttempt(value => value + 1);
  }

  useEffect(() => {
    const callbacks = () => handlers.current!;
    if (!meetingOpen) {
      setConnected(false);
      callbacks().onSessionClosed();
      setConn({ kind: 'ended', message: 'Buổi học chưa mở hoặc đã kết thúc. Chờ chủ lớp bắt đầu.' });
      return;
    }
    const current = ++generation.current;
    setConnected(false);
    roomFull.current = false;
    setConn({ kind: 'connecting', message: 'Đang kết nối phòng học…' });
    callbacks().onSessionStart();
    let lastMessage = Date.now();
    const timer = window.setInterval(() => {
      if (socket.current?.readyState === WebSocket.OPEN) socket.current.send(JSON.stringify({ type: 'ping' }));
      callbacks().onTick();
      if (socket.current?.readyState === WebSocket.OPEN && Date.now() - lastMessage > SILENCE_TIMEOUT_MS) {
        socket.current.close();
        setConn({ kind: 'lost', message: 'Media không phản hồi. Hãy bấm Kết nối lại.' });
      }
    }, PING_INTERVAL_MS);

    function handleText(raw: string) {
      try {
        const message = JSON.parse(raw);
        if (message.type === 'joined') {
          reconnectTries.current = 0;
          setConnected(true);
          setConn({ kind: 'connected', message: 'Đã kết nối lớp học.' });
        }
        if (message.type === 'presence') {
          setStatus(nameOf(message) + (message.state === 'joined' ? ' đã vào lớp.' : ' đã rời lớp.'));
        }
        if (message.type === 'error') {
          if (message.code === 'room-full') roomFull.current = true;
          setStatus(message.message);
        }
        callbacks().onText(message);
      } catch {
        setStatus('Máy chủ gửi dữ liệu không hợp lệ.');
      }
    }

    function handleClose(event: CloseEvent) {
      if (event.code === 4000) reconnectTries.current = 0;
      callbacks().onClose(event);
      setConnected(false);
      if (event.code === 4000) {
        setConn({ kind: 'ended', message: 'Buổi học đã kết thúc. Chờ chủ lớp mở buổi tiếp theo.' });
      } else if (event.code === 1008) {
        setConn({ kind: 'lost', message: 'Mất kết nối (mã 1008). Kiểm tra phiên đăng nhập và quyền thành viên.' });
      } else if (event.code !== 1000 && reconnectTries.current < MAX_RECONNECTS && typeof window.setTimeout === 'function') {
        const delayMs = Math.min(8_000, 2_000 * (1 << reconnectTries.current));
        reconnectTries.current += 1;
        const full = roomFull.current || event.reason === 'room-full';
        setConn({
          kind: full ? 'full' : 'reconnecting',
          message:
            (full ? 'Phòng đã đầy.' : `Mất kết nối (mã ${event.code}).`) +
            ` Tự thử lại (lần ${reconnectTries.current}/${MAX_RECONNECTS})`,
          retryAt: Date.now() + delayMs,
        });
        window.clearTimeout(reconnectTimer.current);
        reconnectTimer.current = window.setTimeout(() => {
          if (generation.current === current) setAttempt(value => value + 1);
        }, delayMs);
      } else {
        const full = roomFull.current || event.reason === 'room-full';
        setConn({
          kind: full ? 'full' : 'lost',
          message: full
            ? 'Phòng đã đầy. Hãy thử lại sau ít phút.'
            : `Mất kết nối (mã ${event.code}). Kiểm tra mạng/server rồi bấm Kết nối lại.`,
        });
      }
    }

    void (async () => {
      try {
        const reply = await api('/media/ticket', 'POST', undefined, token);
        if (generation.current !== current) return;
        const url = location.origin.replace(/^http/, 'ws') + '/ws/classroom?ticket=' + encodeURIComponent(reply.ticket!);
        const ws = new WebSocket(url);
        socket.current = ws;
        ws.binaryType = 'arraybuffer';
        ws.onopen = () => ws.send(JSON.stringify({ type: 'join', roomId, meetingId }));
        ws.onmessage = event => {
          if (generation.current !== current) return;
          lastMessage = Date.now();
          if (typeof event.data === 'string') {
            handleText(event.data);
          } else {
            const bytes = event.data as ArrayBuffer;
            if (bytes.byteLength) callbacks().onBinary(bytes);
          }
        };
        ws.onclose = event => {
          if (generation.current === current) handleClose(event);
        };
        ws.onerror = () => {
          if (generation.current === current) setStatus('Không thể kết nối máy chủ media.');
        };
      } catch (error) {
        if (generation.current === current) {
          setConn({ kind: 'lost', message: error instanceof Error ? error.message : 'Không kết nối được lớp.' });
        }
      }
    })();

    return () => {
      window.clearInterval(timer);
      window.clearTimeout(reconnectTimer.current);
      reconnectTimer.current = undefined;
      ++generation.current;
      callbacks().onSessionEnd();
      socket.current?.close();
      socket.current = null;
    };
  }, [roomId, token, attempt, meetingOpen, meetingId]);

  return { connected, conn, reconnect };
}
