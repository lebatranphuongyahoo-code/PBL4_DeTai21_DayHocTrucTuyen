import { useEffect, useState } from 'react';

export type Route =
  | { name: 'classes' }
  | { name: 'class'; id: number }
  | { name: 'meeting'; id: number }
  | { name: 'admin' };

/** Parses a location hash such as "#/classes/12/meeting"; unknown or empty hashes fall back to the class list. */
export function parseHash(hash: string): Route {
  const parts = hash.replace(/^#\/?/, '').split('/').filter(Boolean);
  if (parts[0] === 'admin' && parts.length === 1) return { name: 'admin' };
  if (parts[0] === 'classes' && parts.length >= 2 && /^\d+$/.test(parts[1])) {
    const id = Number(parts[1]);
    if (parts.length === 2) return { name: 'class', id };
    if (parts.length === 3 && parts[2] === 'meeting') return { name: 'meeting', id };
  }
  return { name: 'classes' };
}

export function formatHash(route: Route): string {
  switch (route.name) {
    case 'admin':
      return '#/admin';
    case 'class':
      return '#/classes/' + route.id;
    case 'meeting':
      return '#/classes/' + route.id + '/meeting';
    default:
      return '#/classes';
  }
}

export function currentRoute(): Route {
  return parseHash(window.location.hash);
}

/** Pushes a history entry only when the hash really changes (so Back keeps working). */
export function navigate(route: Route, replace = false) {
  const hash = formatHash(route);
  if (window.location.hash === hash) return;
  if (replace) window.history.replaceState(null, '', hash);
  else window.location.hash = hash;
}

/** Re-renders on every hashchange (Back/Forward/manual edits) and returns the parsed route. */
export function useHashRoute(): Route {
  const [route, setRoute] = useState<Route>(currentRoute);
  useEffect(() => {
    const onChange = () => setRoute(currentRoute());
    window.addEventListener('hashchange', onChange);
    return () => window.removeEventListener('hashchange', onChange);
  }, []);
  return route;
}
