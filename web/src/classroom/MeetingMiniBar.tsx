import React from 'react';
import type { MiniBarModel } from './miniBar';

type Props = {
  roomName: string;
  model: MiniBarModel;
  micBusy?: boolean;
  onToggleMic: () => void;
  onReconnect: () => void;
  onRestore?: () => void;
  onExit: () => void;
};

/** Compact bar shown while the meeting keeps running in the background. */
export function MeetingMiniBar(props: Props) {
  const { model } = props;
  return (
    <section className="meeting-mini-bar" role="region" aria-label="Buổi học đang diễn ra">
      <div className="mini-bar-info">
        <strong className="mini-bar-name">{props.roomName}</strong>
        <p className="mini-bar-status" aria-live="polite">
          <span>{model.connLabel}</span>
          <span>{model.micLabel}</span>
          {model.presenting && <span>Đang trình bày</span>}
          {model.unreadLabel && <span>{model.unreadLabel}</span>}
        </p>
      </div>
      <div className="mini-bar-actions">
        {model.canReconnect && (
          <button type="button" className="ghost-button" onClick={props.onReconnect}>Kết nối lại</button>
        )}
        {model.micButton && (
          <button type="button" className="ghost-button" disabled={props.micBusy} onClick={props.onToggleMic}>
            {model.micButton}
          </button>
        )}
        {props.onRestore && (
          <button type="button" className="ghost-button" onClick={props.onRestore}>Quay lại phòng học</button>
        )}
        <button type="button" className="ghost-button danger" onClick={props.onExit}>Rời buổi học</button>
      </div>
    </section>
  );
}
