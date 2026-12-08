import { useRef, useState } from 'react';
import { AUDIO } from './types';
import type { CounterRef } from './types';

type Playback = { context: AudioContext; times: Map<string, number>; sequences: Map<string, number> };

/**
 * Speaker side: one AudioContext, and for every remote sender the time at which its next 20 ms
 * packet should start (`times`) plus the last sequence number seen (`sequences`, de-duplication).
 * `generation` lets an async `listen()` notice that the meeting session changed while it awaited.
 */
export function useAudioPlayback(generation: CounterRef) {
  const playback = useRef<Playback | null>(null);
  const receivedAudio = useRef(0);
  const [listening, setListening] = useState(false);

  function stopListening() {
    const old = playback.current;
    playback.current = null;
    if (old && old.context.state !== 'closed') void old.context.close();
    setListening(false);
  }

  async function listen() {
    const current = generation.current;
    if (playback.current?.context.state === 'running') return;
    if (playback.current && playback.current.context.state !== 'closed') {
      const existing = playback.current;
      await existing.context.resume();
      if (current === generation.current && playback.current === existing) {
        setListening(existing.context.state === 'running');
      }
      return;
    }
    const context = new AudioContext();
    await context.resume();
    if (current !== generation.current) {
      await context.close();
      return;
    }
    playback.current = { context, times: new Map(), sequences: new Map() };
    setListening(true);
    context.onstatechange = () => {
      if (playback.current?.context === context) setListening(context.state === 'running');
    };
  }

  function playPacket(data: ArrayBuffer) {
    if (data.byteLength !== 653 || !playback.current) return;
    const view = new DataView(data);
    if (view.getUint8(0) !== AUDIO) return;
    ++receivedAudio.current;
    const { context, times, sequences } = playback.current;
    if (context.state !== 'running') return;
    const sender = view.getBigUint64(1).toString();
    const seq = view.getUint32(9);
    const oldSeq = sequences.get(sender);
    if (oldSeq !== undefined && seq <= oldSeq && oldSeq - seq < 0x80000000) return;
    sequences.set(sender, seq);
    const buffer = context.createBuffer(1, 320, 16000);
    const samples = buffer.getChannelData(0);
    for (let i = 0; i < 320; i++) samples[i] = view.getInt16(13 + i * 2, true) / 32768;
    const now = context.currentTime;
    const start = Math.max(times.get(sender) ?? now + 0.04, now + 0.01);
    // Drop new packets rather than overlap audio already scheduled for playback.
    if (start > now + 0.16) return;
    const source = context.createBufferSource();
    source.buffer = buffer;
    source.connect(context.destination);
    source.onended = () => source.disconnect();
    source.start(start);
    times.set(sender, start + 0.02);
  }

  /** Forget scheduling state of senders that left the room. */
  function pruneSources(active: Set<string>) {
    const current = playback.current;
    current?.times.forEach((_, id) => {
      if (!active.has(id)) {
        current.times.delete(id);
        current.sequences.delete(id);
      }
    });
  }

  return { playback, receivedAudio, listening, listen, stopListening, playPacket, pruneSources };
}
