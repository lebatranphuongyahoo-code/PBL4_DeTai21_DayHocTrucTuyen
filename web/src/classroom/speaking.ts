/** Pure helpers for the "is speaking" indicator and the microphone level meter. */

/** RMS (0..1) above which a sender counts as speaking. */
export const SPEAKING_THRESHOLD = 0.02;
/** A sender keeps the speaking mark this long after the last loud packet. */
export const SPEAKING_WINDOW_MS = 300;
/** Key used for the local microphone in the tracker. */
export const SELF_KEY = 'self';

/** RMS of `count` little-endian int16 samples starting at byte `offset`. */
export function rmsInt16(view: DataView, offset: number, count: number): number {
  if (count <= 0) return 0;
  let sum = 0;
  for (let i = 0; i < count; i++) {
    const value = view.getInt16(offset + i * 2, true) / 32768;
    sum += value * value;
  }
  return Math.sqrt(sum / count);
}

/** RMS of float samples in -1..1. */
export function rmsFloat(samples: ArrayLike<number>): number {
  if (!samples.length) return 0;
  let sum = 0;
  for (let i = 0; i < samples.length; i++) sum += samples[i] * samples[i];
  return Math.sqrt(sum / samples.length);
}

type Entry = { loudAt: number; seenAt: number; rms: number };

/** Remembers when each source was last loud. No data is sent to the server. */
export function createSpeakingTracker() {
  const entries = new Map<string, Entry>();
  return {
    update(id: string, rms: number, now: number) {
      const entry = entries.get(id) ?? { loudAt: -Infinity, seenAt: now, rms: 0 };
      entry.rms = rms;
      entry.seenAt = now;
      if (rms >= SPEAKING_THRESHOLD) entry.loudAt = now;
      entries.set(id, entry);
    },
    isSpeaking(id: string, now: number): boolean {
      const entry = entries.get(id);
      return !!entry && now - entry.loudAt <= SPEAKING_WINDOW_MS;
    },
    /** Latest RMS of a source, 0 when nothing arrived in the window. */
    level(id: string, now: number): number {
      const entry = entries.get(id);
      return entry && now - entry.seenAt <= SPEAKING_WINDOW_MS ? entry.rms : 0;
    },
    /** Ids that are speaking right now, sorted so snapshots can be compared cheaply. */
    speakingIds(now: number): string[] {
      const ids: string[] = [];
      entries.forEach((_, id) => {
        if (this.isSpeaking(id, now)) ids.push(id);
      });
      return ids.sort();
    },
    forget(id: string) {
      entries.delete(id);
    },
    clear() {
      entries.clear();
    },
  };
}

/** Maps an RMS value to a 0..100 meter width (speech is usually 0.02..0.3). */
export function meterPercent(rms: number): number {
  return Math.round(Math.min(1, Math.sqrt(rms) * 1.6) * 100);
}

/** Tracker key of a participant: our own microphone is tracked under SELF_KEY, others by media source id. */
export function speakingKey(p: { peerId: string; sourceId: string }, selfPeerId: string): string {
  return p.peerId === selfPeerId ? SELF_KEY : p.sourceId;
}
