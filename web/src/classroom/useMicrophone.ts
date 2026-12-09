import { useRef, useState } from 'react';
import { AUDIO } from './types';
import { rmsFloat } from './speaking';
import type { Controls, CounterRef, SocketRef } from './types';

type Options = {
  socket: SocketRef;
  permissions: { current: Controls | null };
  owned: boolean;
  listen: () => Promise<void>;
  setStatus: (status: string) => void;
  /** Called with the RMS (0..1) of every captured 20 ms frame, for the level meter. Stays on the client. */
  onLevel?: (rms: number) => void;
};

/** User-facing reason for a failed microphone start (permission, missing or busy device). */
export function micErrorMessage(error: unknown): string {
  const name = (error as { name?: string } | null)?.name;
  if (name === 'NotAllowedError' || name === 'SecurityError') {
    return 'Trình duyệt đã chặn quyền dùng mic. Hãy cho phép mic trong thanh địa chỉ rồi bật lại.';
  }
  if (name === 'NotFoundError' || name === 'OverconstrainedError') {
    return 'Không tìm thấy micro. Hãy cắm tai nghe/micro rồi thử lại.';
  }
  if (name === 'NotReadableError' || name === 'AbortError') {
    return 'Micro đang được ứng dụng khác sử dụng hoặc bị lỗi. Hãy đóng ứng dụng đó rồi thử lại.';
  }
  return 'Không bật được mic. Kiểm tra quyền và thiết bị âm thanh.';
}

/**
 * Microphone side: getUserMedia -> compressor -> AudioWorklet (320-sample frames, 20 ms at 16 kHz)
 * -> 645-byte packets [type(1) | sequence(4) | 320 x int16 little-endian]. `version` cancels a
 * start that is superseded (stop pressed, permission revoked) while it awaits the browser.
 */
export function useMicrophone({ socket, permissions, owned, listen, setStatus, onLevel }: Options) {
  const microphone = useRef<MediaStream | null>(null);
  const capture = useRef<AudioContext | null>(null);
  const sequence = useRef(0);
  const sentAudio: CounterRef = useRef(0);
  const version = useRef(0);
  const [micOn, setMicOn] = useState(false);
  const [micBusy, setMicBusy] = useState(false);

  function stopMic() {
    ++version.current;
    microphone.current?.getTracks().forEach(track => track.stop());
    microphone.current = null;
    const old = capture.current;
    capture.current = null;
    if (old && old.state !== 'closed') void old.close();
    setMicOn(false);
    setMicBusy(false);
  }

  async function startMic(connected: boolean, canSpeak: boolean) {
    if (!connected || !canSpeak || micBusy) return;
    const mine = ++version.current;
    setMicBusy(true);
    let stream: MediaStream | undefined;
    let context: AudioContext | undefined;
    try {
      // Resume playback during the user's click; microphone permission is independent.
      await listen();
      stream = await navigator.mediaDevices.getUserMedia({
        audio: { channelCount: { ideal: 1 }, echoCancellation: true, noiseSuppression: true, autoGainControl: true },
        video: false,
      });
      if (mine !== version.current) {
        stream.getTracks().forEach(t => t.stop());
        return;
      }
      try {
        context = new AudioContext({ sampleRate: 16_000, latencyHint: 'interactive' });
      } catch {
        context = new AudioContext({ latencyHint: 'interactive' });
      }
      await context.audioWorklet.addModule('/audio-capture.js');
      if (mine !== version.current) {
        stream.getTracks().forEach(t => t.stop());
        await context.close();
        return;
      }
      microphone.current = stream;
      capture.current = context;
      const node = new AudioWorkletNode(context, 'classroom-capture');
      node.port.onmessage = event => {
        if (mine === version.current && event.data instanceof Float32Array) onLevel?.(rmsFloat(event.data));
        const rights = permissions.current;
        if (!owned && !rights?.participants.find(p => p.peerId === rights.peerId)?.micAllowed) return;
        const ws = socket.current;
        if (mine !== version.current || ws?.readyState !== WebSocket.OPEN || ws.bufferedAmount > 64_000) return;
        const samples = event.data as Float32Array;
        if (samples.length !== 320) return;
        const packet = new ArrayBuffer(645);
        const view = new DataView(packet);
        view.setUint8(0, AUDIO);
        view.setUint32(1, sequence.current++);
        for (let i = 0; i < 320; i++) {
          view.setInt16(5 + 2 * i, Math.round(Math.max(-1, Math.min(1, samples[i])) * 32767), true);
        }
        ws.send(packet);
        ++sentAudio.current;
      };
      const mute = context.createGain();
      mute.gain.value = 0;
      const compressor = context.createDynamicsCompressor();
      compressor.threshold.value = -18;
      compressor.knee.value = 12;
      compressor.ratio.value = 3;
      compressor.attack.value = 0.003;
      compressor.release.value = 0.25;
      const makeup = context.createGain();
      makeup.gain.value = 1.35;
      context.createMediaStreamSource(stream).connect(compressor);
      compressor.connect(makeup);
      makeup.connect(node);
      node.connect(mute);
      mute.connect(context.destination);
      await context.resume();
      if (mine !== version.current) {
        stream.getTracks().forEach(t => t.stop());
        await context.close();
        return;
      }
      context.onstatechange = () => {
        if (capture.current === context && context?.state !== 'running') {
          stopMic();
          setStatus('Mic bị trình duyệt tạm dừng. Bật mic lại để phục hồi.');
        }
      };
      stream.getAudioTracks()[0].onended = stopMic;
      setMicOn(true);
      setStatus('Mic đang bật. Dùng tai nghe để tránh vọng âm.');
    } catch (error) {
      stream?.getTracks().forEach(t => t.stop());
      if (context && context.state !== 'closed') void context.close();
      if (mine === version.current) {
        stopMic();
        setStatus(micErrorMessage(error));
      }
    } finally {
      if (mine === version.current) setMicBusy(false);
    }
  }

  return { micOn, micBusy, startMic, stopMic, sentAudio, capture };
}
