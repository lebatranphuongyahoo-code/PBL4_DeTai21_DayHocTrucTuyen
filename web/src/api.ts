export type User = { username: string; displayName: string; role: string };
export type Room = { id: number; name: string; members: number; owned: boolean };
export type Member = { id: number; username: string; displayName: string; role: string };
export type Detail = {
  id: number;
  name: string;
  owner: string;
  owned: boolean;
  inviteCode: string | null;
  members: Member[];
  meetingOpen: boolean;
  meetingId: number | null;
};
export type JoinRequest = { accountId: number; username: string; displayName: string };
export type JoinStatus = { roomId: number; roomName: string; status: string };
export type MeetingConnection = {
  id: number;
  username: string;
  displayName: string;
  joinedAt: number;
  leftAt: number | null;
  interrupted: boolean;
};
export type MeetingHistory = {
  id: number;
  startedAt: number;
  endedAt: number | null;
  startUncertain: boolean;
  endReason: string | null;
  connections: MeetingConnection[];
};
export type ChatMessage = { id: number; username: string; displayName?: string | null; text: string; sentAt: number; meetingId: number | null };
export type MeetingHistoryReply = { ok: boolean; meetings?: MeetingHistory[]; hasLegacyChat?: boolean };
export type SubmissionHistoryEntry = {
  id: number;
  answer: string;
  submittedAt: number;
  score: number | null;
  feedback: string | null;
  reviewedAt: number | null;
  archivedAt: number;
};
export type ReviewHistoryEntry = {
  id: number;
  submissionSubmittedAt: number;
  score: number | null;
  feedback: string | null;
  reviewedAt: number;
};
export type ActivitySubmission = {
  accountId: number;
  username: string;
  displayName: string;
  answer: string | null;
  submittedAt: number | null;
  score: number | null;
  feedback: string | null;
  reviewedAt: number | null;
  submissionHistory?: SubmissionHistoryEntry[];
  reviewHistory?: ReviewHistoryEntry[];
};
export type Activity = {
  id: number;
  title: string;
  prompt: string;
  createdAt: number;
  dueAt?: number | null;
  submissionCount: number;
  submission: ActivitySubmission | null;
};
export type Reply = {
  ok: boolean;
  message?: string;
  errors?: Record<string, string>;
  user?: User;
  token?: string;
  rooms?: Room[];
  room?: Detail;
  requests?: JoinRequest[];
  joinStatuses?: JoinStatus[];
  meetings?: MeetingHistory[];
  messages?: ChatMessage[];
  activities?: Activity[];
  activity?: Activity;
  submissions?: ActivitySubmission[];
  submission?: ActivitySubmission;
  ticket?: string;
};
export type AdminRoom = {
  id: number;
  name: string;
  members: number;
  ownerId: number;
  ownerUsername: string;
  ownerDisplayName: string;
  status: 'ACTIVE' | 'ARCHIVED';
  ownerDisabled?: boolean;
};
export type AccountStatus = 'ACTIVE' | 'DISABLED';
export type AdminUser = {
  id: number;
  username: string;
  displayName: string;
  role: 'STUDENT' | 'TEACHER' | 'ADMIN';
  status: AccountStatus;
  createdAt: number;
};
export type AdminUsersReply = { ok: boolean; users: AdminUser[] };
export type ResetPasswordReply = { ok: boolean; temporaryPassword: string };
export type OkReply = { ok: boolean; message?: string };
export type AdminRoomDetail = Omit<AdminRoom, 'members'> & { meetingOpen: boolean; members: Member[] };
export type AdminReply = {
  ok: boolean;
  message?: string;
  errors?: Record<string, string>;
  rooms?: AdminRoom[];
  room?: AdminRoomDetail;
  users?: AdminUser[];
  roomId?: number;
};
/** Error thrown by api(); `fields` carries the server's per-field validation messages (may be empty). */
export class ApiError extends Error {
  status: number;
  fields: Record<string, string>;
  constructor(message: string, status = 0, fields: Record<string, string> = {}) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.fields = fields;
  }
}

export const API_TIMEOUT_MS = 15000;

export async function api<T = Reply>(path: string, method = 'GET', body?: unknown, token?: string): Promise<T> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), API_TIMEOUT_MS);
  let response: Response;
  let raw: string;
  try {
    response = await fetch('/api' + path, {
      method,
      headers,
      body: body ? JSON.stringify(body) : undefined,
      signal: controller.signal,
    });
    raw = await response.text();
  } catch (error) {
    if (controller.signal.aborted) throw new ApiError('Máy chủ phản hồi quá chậm. Hãy thử lại sau.');
    throw new ApiError('Không kết nối được máy chủ. Hãy kiểm tra mạng rồi thử lại.');
  } finally {
    clearTimeout(timer);
  }
  let data: Reply;
  try {
    data = raw ? (JSON.parse(raw) as Reply) : { ok: response.ok };
  } catch {
    throw new ApiError(
      `Máy chủ tạm thời không phản hồi đúng định dạng (HTTP ${response.status}). Hãy thử lại sau.`,
      response.status
    );
  }
  if (response.status === 401 && token) window.dispatchEvent(new Event('pbl4-session-expired'));
  if (!response.ok) {
    const fields = data.errors ?? {};
    throw new ApiError(Object.values(fields).join(' ') || data.message || 'Yêu cầu thất bại.', response.status, fields);
  }
  return data as T;
}
