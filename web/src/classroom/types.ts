import type { MutableRefObject } from 'react';

/** First byte of a binary media packet. */
export const SCREEN = 1;
export const AUDIO = 2;

/** Binary audio packets: client -> server is 645 bytes, server -> client adds a 64-bit sender id (653 bytes). */
export const AUDIO_PACKET_OUT = 645;
export const AUDIO_PACKET_IN = 653;
export const AUDIO_SAMPLES = 320;

export type Participant = {
  peerId: string;
  sourceId: string;
  username: string;
  /** Contract C1; absent on older servers, use nameOf(). */
  displayName?: string;
  owner: boolean;
  micAllowed: boolean;
  screenRequested: boolean;
  micRequested: boolean;
  micBlocked: boolean;
};

export type Controls = {
  peerId: string;
  presenter: string;
  microphonesLocked: boolean;
  participants: Participant[];
};

export type SocketRef = MutableRefObject<WebSocket | null>;
export type CounterRef = MutableRefObject<number>;

export type MediaProps = {
  meetingBusy?: boolean;
  onMeetingEnded: () => void;
  meetingId: number | null;
  meetingOpen: boolean;
  onMeetingChange: (open: boolean) => void;
  onCheckMeeting: () => void;
  roomId: number;
  roomName: string;
  ownerName: string;
  owned: boolean;
  token: string;
  user: import('../api').User;
  onManage: () => void;
  onExit: () => void;
  /** Contract BG1: true while the meeting screen is not visible; the session keeps running and a compact bar is shown. */
  minimized?: boolean;
  /** Contract BG1: show the full meeting screen again (from the compact bar). */
  onRestore?: () => void;
};

/** One clear connection state for the status bar. `retryAt` (epoch ms) drives the retry countdown. */
export type ConnState = {
  kind: 'connecting' | 'connected' | 'reconnecting' | 'ended' | 'full' | 'lost';
  message: string;
  retryAt?: number;
};
