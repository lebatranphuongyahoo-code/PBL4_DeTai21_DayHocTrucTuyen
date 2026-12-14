import type { ConnState } from './types';

export type MiniBarInput = {
  conn: ConnState;
  retryIn: number;
  micOn: boolean;
  canSpeak: boolean;
  sharing: boolean;
  unread: number;
};

export type MiniBarModel = {
  connLabel: string;
  micLabel: string;
  /** Text of the mic toggle button, or null when the user may not speak. */
  micButton: string | null;
  presenting: boolean;
  unreadLabel: string | null;
  canReconnect: boolean;
};

/** Plain labels for the compact meeting bar, derived from the connection and media state. */
export function miniBarModel(input: MiniBarInput): MiniBarModel {
  const { conn, retryIn, micOn, canSpeak, sharing, unread } = input;
  let connLabel: string;
  switch (conn.kind) {
    case 'connecting': connLabel = 'Đang kết nối'; break;
    case 'connected': connLabel = 'Đã kết nối'; break;
    case 'reconnecting': connLabel = retryIn > 0 ? `Đang kết nối lại sau ${retryIn} giây` : 'Đang kết nối lại'; break;
    case 'ended': connLabel = 'Buổi học đã kết thúc'; break;
    case 'full': connLabel = 'Phòng đã đầy'; break;
    default: connLabel = 'Mất kết nối';
  }
  return {
    connLabel,
    micLabel: micOn ? 'Mic đang bật' : 'Mic đang tắt',
    micButton: canSpeak || micOn ? (micOn ? 'Tắt mic' : 'Bật mic') : null,
    presenting: sharing,
    unreadLabel: unread > 0 ? `${unread > 99 ? '99+' : unread} tin chưa đọc` : null,
    canReconnect: conn.kind !== 'connected' && conn.kind !== 'connecting',
  };
}
