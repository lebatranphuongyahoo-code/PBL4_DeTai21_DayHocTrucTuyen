import { useRef, useState } from 'react';
import { adjustScreenRate } from '../mediaPacing';
import { SCREEN } from './types';
import type { SocketRef } from './types';

type Options = {
  socket: SocketRef;
  setStatus: (status: string) => void;
  command: (type: string, extra?: Record<string, unknown>) => void;
};

const MAX_FRAME_BYTES = 256_000;
const MAX_BUFFERED_BYTES = 24_000;

/**
 * Screen side. Sharing: getDisplayMedia -> hidden <video> -> canvas -> JPEG (<= 256 KB) sent as
 * [type(1) | jpeg]; `adjustScreenRate` lowers/raises fps from the socket's backlog. Viewing: the
 * latest received frame is exposed as an object URL in `image`. `version` cancels stale loops.
 */
export function useScreenShare({ socket, setStatus, command }: Options) {
  const screen = useRef<MediaStream | null>(null);
  const frameTimer = useRef<number | undefined>(undefined);
  const frameUrl = useRef('');
  const version = useRef(0);
  const screenFps = useRef(8);
  const clearScreenSince = useRef<number | null>(null);
  const [sharing, setSharing] = useState(false);
  const [shareBusy, setShareBusy] = useState(false);
  const [image, setImage] = useState('');

  function replaceImage(url: string) {
    if (frameUrl.current) URL.revokeObjectURL(frameUrl.current);
    frameUrl.current = url;
    setImage(url);
  }

  /** Show a JPEG frame received from the presenter. */
  function showFrame(bytes: ArrayBuffer) {
    replaceImage(URL.createObjectURL(new Blob([bytes.slice(1)], { type: 'image/jpeg' })));
  }

  function stopScreen(notify = true) {
    ++version.current;
    window.clearTimeout(frameTimer.current);
    frameTimer.current = undefined;
    const previous = screen.current;
    screen.current = null;
    previous?.getTracks().forEach(track => track.stop());
    setSharing(false);
    setShareBusy(false);
    if (notify && socket.current?.readyState === WebSocket.OPEN) {
      socket.current.send(JSON.stringify({ type: 'screen-stop' }));
    }
  }

  async function startScreen(canShare: boolean, connected: boolean) {
    if (!canShare || !connected || shareBusy) return;
    const mine = ++version.current;
    setShareBusy(true);
    screenFps.current = 8;
    clearScreenSince.current = null;
    let stream: MediaStream | undefined;
    try {
      const options = {
        video: { displaySurface: 'window', frameRate: { ideal: 8 }, width: { ideal: 1280 }, height: { ideal: 720 } },
        audio: false,
        selfBrowserSurface: 'exclude',
        monitorTypeSurfaces: 'exclude',
        surfaceSwitching: 'exclude',
      } as DisplayMediaStreamOptions;
      stream = await navigator.mediaDevices.getDisplayMedia(options);
      if (mine !== version.current || socket.current?.readyState !== WebSocket.OPEN) {
        stream.getTracks().forEach(t => t.stop());
        return;
      }
      const track = stream.getVideoTracks()[0];
      if (track.getSettings().displaySurface === 'monitor') {
        stream.getTracks().forEach(t => t.stop());
        setStatus('Hãy chọn một cửa sổ hoặc tab bài giảng. Chia sẻ toàn desktop có thể tạo phản chiếu.');
        return;
      }
      screen.current = stream;
      track.onended = () => stopScreen();
      command('screen-start');
      const video = document.createElement('video');
      video.srcObject = stream;
      video.muted = true;
      await video.play();
      const canvas = document.createElement('canvas');
      const ctx = canvas.getContext('2d');
      const nextFrame = async () => {
        if (mine !== version.current || screen.current !== stream || !ctx) return;
        const frameStarted = performance.now();
        const ws = socket.current;
        if (ws?.readyState === WebSocket.OPEN) {
          const pacing = adjustScreenRate(screenFps.current, ws.bufferedAmount, clearScreenSince.current, performance.now());
          screenFps.current = pacing.fps;
          clearScreenSince.current = pacing.clearSince;
        }
        if (ws?.readyState === WebSocket.OPEN && ws.bufferedAmount < MAX_BUFFERED_BYTES && video.videoWidth) {
          const scale = Math.min(1, 1280 / video.videoWidth, 720 / video.videoHeight);
          canvas.width = Math.round(video.videoWidth * scale);
          canvas.height = Math.round(video.videoHeight * scale);
          ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
          let blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.66));
          if (blob && blob.size > MAX_FRAME_BYTES) {
            blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.45));
          }
          if (blob && blob.size <= MAX_FRAME_BYTES && mine === version.current) {
            const bytes = await blob.arrayBuffer();
            const packet = new Uint8Array(bytes.byteLength + 1);
            packet[0] = SCREEN;
            packet.set(new Uint8Array(bytes), 1);
            if (ws.readyState === WebSocket.OPEN && ws.bufferedAmount < MAX_BUFFERED_BYTES && mine === version.current) {
              ws.send(packet);
            }
          }
        }
        if (mine === version.current) {
          const delay = Math.max(0, 1000 / screenFps.current - (performance.now() - frameStarted));
          frameTimer.current = window.setTimeout(() => void nextFrame(), delay);
        }
      };
      setSharing(true);
      setStatus('Đang chia sẻ bài giảng.');
      void nextFrame();
    } catch (error) {
      stream?.getTracks().forEach(t => t.stop());
      if (mine === version.current) {
        stopScreen();
        setStatus(
          error instanceof DOMException && error.name === 'NotAllowedError'
            ? 'Bạn đã hủy hoặc chưa cho phép chia sẻ.'
            : 'Không chia sẻ được. Hãy dùng Chrome/Edge trên HTTPS hoặc localhost.',
        );
      }
    } finally {
      if (mine === version.current) setShareBusy(false);
    }
  }

  return { sharing, shareBusy, image, replaceImage, showFrame, startScreen, stopScreen };
}
