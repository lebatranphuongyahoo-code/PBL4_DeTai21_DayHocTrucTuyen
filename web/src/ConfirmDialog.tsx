import React, { useEffect, useRef, useState } from 'react';

export type ConfirmOptions = {
  title: string;
  message: string;
  confirmLabel?: string;
  cancelLabel?: string;
  danger?: boolean;
  infoOnly?: boolean;
};

type Pending = ConfirmOptions & { resolve: (accepted: boolean) => void };

// The single <ConfirmHost/> mounted in the app registers itself here so that any component can ask
// for a confirmation through useConfirm() without prop drilling or a context provider.
// Element focused before the dialog opened; focus returns there once the dialog closes.
let opener: HTMLElement | null = null;
let showRequest: ((request: Pending) => void) | null = null;

function askConfirmation(options: ConfirmOptions): Promise<boolean> {
  return new Promise<boolean>(resolve => {
    if (!showRequest) {
      console.warn('ConfirmHost is not mounted; the action is cancelled.');
      resolve(false);
      return;
    }
    showRequest({ ...options, resolve });
  });
}

/** Returns confirm(options) -> Promise<boolean>; true only when the user pressed the confirm button. */
export function useConfirm(): (options: ConfirmOptions) => Promise<boolean> {
  return askConfirmation;
}

/** Renders the shared confirmation dialog. Mount it once, near the root of the app. */
export function ConfirmHost() {
  const [request, setRequest] = useState<Pending | null>(null);
  const dialog = useRef<HTMLDialogElement>(null);
  const cancelButton = useRef<HTMLButtonElement>(null);
  const current = useRef<Pending | null>(null);

  useEffect(() => {
    showRequest = next => {
      current.current?.resolve(false);
      current.current = next;
      setRequest(next);
    };
    return () => {
      showRequest = null;
      current.current?.resolve(false);
      current.current = null;
    };
  }, []);

  useEffect(() => {
    if (!request) return;
    if (typeof document !== 'undefined') opener = document.activeElement as HTMLElement | null;
    dialog.current?.showModal();
    cancelButton.current?.focus();
  }, [request]);

  function finish(accepted: boolean) {
    const pending = current.current;
    if (!pending) return;
    current.current = null;
    setRequest(null);
    pending.resolve(accepted);
    const target = opener;
    opener = null;
    if (target && target.isConnected && typeof target.focus === 'function') setTimeout(() => target.focus(), 0);
  }

  if (!request) return null;
  return (
    <dialog
      ref={dialog}
      className="room-entry-dialog confirm-dialog"
      aria-labelledby="confirm-title"
      aria-describedby="confirm-message"
      onCancel={event => {
        event.preventDefault();
        finish(false);
      }}
    >
      <h2 id="confirm-title">{request.title}</h2>
      <p id="confirm-message">{request.message}</p>
      <div className="toolbar confirm-actions">
        <button type="button" className="ghost-button" ref={cancelButton} onClick={() => finish(false)}>
          {request.cancelLabel ?? 'Hủy'}
        </button>
        {!request.infoOnly && (
          <button
            type="button"
            className={request.danger ? 'ghost-button danger' : 'primary-button'}
            onClick={() => finish(true)}
          >
            {request.confirmLabel ?? 'Đồng ý'}
          </button>
        )}
      </div>
    </dialog>
  );
}
