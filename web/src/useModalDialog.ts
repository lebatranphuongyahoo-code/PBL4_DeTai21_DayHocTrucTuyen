import { RefObject, useEffect } from 'react';

/**
 * Opens a <dialog> modally, moves focus to the first field (or the first button), and returns focus
 * to the element that opened it when the dialog unmounts. Esc is handled by the dialog's onCancel.
 */
export function useModalDialog(ref: RefObject<HTMLDialogElement | null>) {
  useEffect(() => {
    const node = ref.current;
    const opener = typeof document === 'undefined' ? null : (document.activeElement as HTMLElement | null);
    node?.showModal();
    const first = node?.querySelector<HTMLElement>('input:not([disabled]), textarea, select');
    first?.focus?.();
    return () => {
      node?.close();
      if (opener && typeof opener.focus === 'function' && opener.isConnected) opener.focus();
    };
  }, []);
}
