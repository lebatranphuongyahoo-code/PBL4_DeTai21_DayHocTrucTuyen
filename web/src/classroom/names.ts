/** Contract C1: show `displayName`, fall back to `username` for older servers. */
export function nameOf(entity: { displayName?: string | null; username: string }): string {
  const name = entity.displayName?.trim();
  return name ? name : entity.username;
}

/** Initials of the last two words ("Nguyễn Văn An" -> "VA"); a single word gives its first two letters. */
export function initials(name: string): string {
  const words = name.trim().split(/\s+/).filter(Boolean);
  if (!words.length) return '?';
  if (words.length === 1) return Array.from(words[0]).slice(0, 2).join('').toLocaleUpperCase('vi-VN');
  return words
    .slice(-2)
    .map(word => Array.from(word)[0])
    .join('')
    .toLocaleUpperCase('vi-VN');
}
