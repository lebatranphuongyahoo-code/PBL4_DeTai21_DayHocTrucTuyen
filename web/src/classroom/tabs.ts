/** Roving-tabindex keyboard handling for a horizontal tablist. Returns the new index, or null if the key is not handled. */
export function nextTabIndex(key: string, index: number, count: number): number | null {
  if (count <= 0) return null;
  if (key === 'ArrowRight') return (index + 1) % count;
  if (key === 'ArrowLeft') return (index - 1 + count) % count;
  if (key === 'Home') return 0;
  if (key === 'End') return count - 1;
  return null;
}

/** Messages from other people newer than the last one the user has seen. */
export function unreadCount(
  messages: { id: number; username: string }[],
  seenId: number,
  me: string,
): number {
  let total = 0;
  for (const message of messages) if (message.id > seenId && message.username !== me) total++;
  return total;
}

/** True when the scroll position is within `slack` px of the bottom. */
export function nearBottom(scrollHeight: number, scrollTop: number, clientHeight: number, slack = 40): boolean {
  return scrollHeight - scrollTop - clientHeight <= slack;
}
