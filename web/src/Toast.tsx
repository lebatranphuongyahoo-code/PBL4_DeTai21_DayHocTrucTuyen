import React, { useEffect, useState } from 'react';

export type ToastItem = { id: number; message: string };

const TOAST_MS = 4500;
let items: ToastItem[] = [];
let nextId = 1;
const listeners = new Set<(list: ToastItem[]) => void>();

function publish() {
  for (const listener of listeners) listener(items);
}

export function dismissToast(id: number) {
  items = items.filter(item => item.id !== id);
  publish();
}

/** Shows a short success notice (errors stay inline next to the thing that failed). Returns the toast id. */
export function showToast(message: string): number {
  const id = nextId++;
  items = [...items, { id, message }].slice(-4);
  publish();
  setTimeout(() => dismissToast(id), TOAST_MS);
  return id;
}

export function toastSnapshot(): ToastItem[] {
  return items;
}

export function resetToasts() {
  items = [];
  publish();
}

/** Mount once near the root; renders the live region that announces notices. */
export function ToastHost() {
  const [list, setList] = useState<ToastItem[]>(items);
  useEffect(() => {
    listeners.add(setList);
    setList(items);
    return () => {
      listeners.delete(setList);
    };
  }, []);
  return (
    <div className="toast-region" role="status" aria-live="polite">
      {list.map(item => (
        <div className="toast" key={item.id}>
          <span>{item.message}</span>
          <button type="button" className="toast-close" aria-label="Đóng thông báo" onClick={() => dismissToast(item.id)}>
            ×
          </button>
        </div>
      ))}
    </div>
  );
}
