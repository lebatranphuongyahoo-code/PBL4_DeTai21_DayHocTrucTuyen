import { useEffect, useRef, useState } from 'react';
import { api, ChatMessage } from '../api';
import { mergeChat } from '../chat';

const PAGE_SIZE = 50;

/**
 * Chat of the current meeting: live messages arrive from the socket (appendChat / applyHistory);
 * a closed meeting loads its history over REST. `version` discards replies of an older meeting
 * or an older request when the user switches while a page is still loading.
 */
export function useMeetingChat(roomId: number, token: string, meetingId: number | null, meetingOpen: boolean) {
  const [chat, setChat] = useState<ChatMessage[]>([]);
  const [draft, setDraft] = useState('');
  const [chatMore, setChatMore] = useState(false);
  const [chatBusy, setChatBusy] = useState(false);
  const [chatError, setChatError] = useState('');
  const version = useRef(0);

  useEffect(() => {
    let active = true;
    ++version.current;
    setChat([]);
    setChatMore(false);
    setChatError('');
    setChatBusy(false);
    if (meetingOpen || !meetingId) return;
    api('/rooms/' + roomId + '/messages?meeting=' + meetingId, 'GET', undefined, token)
      .then(reply => {
        if (!active) return;
        setChat(items => mergeChat(items, reply.messages ?? []));
        setChatMore((reply.messages?.length ?? 0) === PAGE_SIZE);
      })
      .catch(error => {
        if (active) setChatError(error instanceof Error ? error.message : 'Không tải được lịch sử chat.');
      });
    return () => {
      active = false;
      ++version.current;
    };
  }, [roomId, token, meetingOpen, meetingId]);

  async function olderMessages() {
    if (chatBusy || !chat.length) return;
    setChatBusy(true);
    setChatError('');
    const mine = version.current;
    try {
      const path = '/rooms/' + roomId + '/messages?meeting=' + meetingId + '&before=' + chat[0].id;
      const reply = await api(path, 'GET', undefined, token);
      if (mine === version.current) {
        setChat(items => mergeChat(items, reply.messages ?? []));
        setChatMore((reply.messages?.length ?? 0) === PAGE_SIZE);
      }
    } catch (error) {
      if (mine === version.current) setChatError(error instanceof Error ? error.message : 'Không tải được tin cũ.');
    } finally {
      if (mine === version.current) setChatBusy(false);
    }
  }

  /** A live message for this meeting. */
  function appendChat(message: ChatMessage) {
    setChat(items => mergeChat(items, [message]));
  }

  /**
   * A fresh contiguous page sent after (re)joining. It replaces the list so that older-message
   * pagination stays valid after a long disconnect.
   */
  function applyHistory(messages: ChatMessage[]) {
    ++version.current;
    setChat(messages);
    setChatMore(messages.length === PAGE_SIZE);
    setChatBusy(false);
    setChatError('');
  }

  return { chat, draft, setDraft, chatMore, chatBusy, chatError, olderMessages, appendChat, applyHistory };
}
