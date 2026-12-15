import React, { useEffect, useState } from 'react';
import { Activity, ActivitySubmission, ReviewHistoryEntry, SubmissionHistoryEntry, api } from './api';

function formatTime(ms: number) {
  return new Date(ms).toLocaleString('vi-VN');
}

function HistoryDetails({
  submissionHistory,
  reviewHistory,
}: {
  submissionHistory?: SubmissionHistoryEntry[];
  reviewHistory?: ReviewHistoryEntry[];
}) {
  const subs = submissionHistory ?? [];
  const revs = reviewHistory ?? [];
  if (!subs.length && !revs.length) return null;
  return (
    <div className="activity-histories">
      {revs.length > 0 && (
        <details className="activity-history">
          <summary>Lịch sử điểm và phản hồi trước ({revs.length})</summary>
          <ul>
            {revs.map(entry => (
              <li key={entry.id}>
                <small>
                  Chấm lúc {formatTime(entry.reviewedAt)} · Bài nộp lúc {formatTime(entry.submissionSubmittedAt)}
                </small>
                <p>
                  {entry.score != null && <strong>{entry.score}/10</strong>}
                  {entry.score != null && entry.feedback ? ' · ' : ''}
                  {entry.feedback ?? ''}
                </p>
              </li>
            ))}
          </ul>
        </details>
      )}
      {subs.length > 0 && (
        <details className="activity-history">
          <summary>Lịch sử các lần nộp trước ({subs.length})</summary>
          <ul>
            {subs.map(entry => (
              <li key={entry.id}>
                <small>Đã nộp lúc {formatTime(entry.submittedAt)}</small>
                <p className="activity-history-answer">{entry.answer}</p>
                {(entry.score != null || entry.feedback) && (
                  <p className="activity-feedback">
                    {entry.score != null && <strong>{entry.score}/10</strong>}
                    {entry.score != null && entry.feedback ? ' · ' : ''}
                    {entry.feedback ?? ''}
                    {entry.reviewedAt != null ? ` (Chấm lúc ${formatTime(entry.reviewedAt)})` : ''}
                  </p>
                )}
              </li>
            ))}
          </ul>
        </details>
      )}
    </div>
  );
}

type SubmissionProps = { item: ActivitySubmission; teacher: boolean; onReview: (item: ActivitySubmission) => void };

function Submission({ item, teacher, onReview }: SubmissionProps) {
  const [score, setScore] = useState(item.score == null ? '' : String(item.score));
  const [feedback, setFeedback] = useState(item.feedback ?? '');

  useEffect(() => {
    setScore(item.score == null ? '' : String(item.score));
    setFeedback(item.feedback ?? '');
  }, [item.score, item.feedback, item.submittedAt]);

  return (
    <article className="activity-submission">
      <div className="activity-submission-heading">
        <strong>{item.displayName}</strong>
        <span>@{item.username}</span>
      </div>
      {item.answer ? (
        <p className="activity-answer">{item.answer}</p>
      ) : (
        <p className="activity-muted">Chưa nộp câu trả lời.</p>
      )}
      {teacher && item.answer && (
        <form
          className="activity-review"
          onSubmit={event => {
            event.preventDefault();
            onReview({ ...item, score: score === '' ? null : Number(score), feedback });
          }}
        >
          <label>
            Điểm (0–10)
            <input
              type="number"
              min="0"
              max="10"
              step="1"
              value={score}
              onChange={event => setScore(event.target.value)}
            />
          </label>
          <label>
            Phản hồi
            <textarea maxLength={2000} value={feedback} onChange={event => setFeedback(event.target.value)} />
          </label>
          <button className="ghost-button" type="submit">
            Lưu phản hồi
          </button>
        </form>
      )}
      {!teacher && (
        <p className="activity-muted">
          {item.reviewedAt != null || item.score != null
            ? 'Đã chấm' + (item.reviewedAt != null ? ' lúc ' + formatTime(item.reviewedAt) : '')
            : item.submittedAt
              ? 'Đã nộp lúc ' + formatTime(item.submittedAt)
              : ''}
        </p>
      )}
      {!teacher && (item.score != null || item.feedback) && (
        <p className="activity-feedback">
          {item.score != null && <strong>{item.score}/10</strong>}
          {item.score != null && item.feedback ? ' · ' : ''}
          {item.feedback ?? ''}
        </p>
      )}
      <HistoryDetails submissionHistory={item.submissionHistory} reviewHistory={item.reviewHistory} />
    </article>
  );
}

type Props = { roomId: number; token: string; teacher: boolean };
type SubmissionList = { submissions?: ActivitySubmission[] };

export function Activities({ roomId, token, teacher }: Props) {
  const [items, setItems] = useState<Activity[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [title, setTitle] = useState('');
  const [prompt, setPrompt] = useState('');
  const [dueAtInput, setDueAtInput] = useState('');
  const [answers, setAnswers] = useState<Record<number, string>>({});
  const [submissions, setSubmissions] = useState<Record<number, ActivitySubmission[]>>({});
  const [onlyUngraded, setOnlyUngraded] = useState(false);
  const base = '/rooms/' + roomId + '/activities';

  async function load() {
    setBusy(true);
    setError('');
    try {
      const reply = await api<{ activities?: Activity[] }>(base, 'GET', undefined, token);
      setItems(reply.activities ?? []);
      if (teacher) {
        await Promise.all(
          (reply.activities ?? []).map(async item => {
            const result = await api<SubmissionList>(base + '/' + item.id + '/submissions', 'GET', undefined, token);
            setSubmissions(current => ({ ...current, [item.id]: result.submissions ?? [] }));
          }),
        );
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Không tải được bài tập.');
    } finally {
      setBusy(false);
    }
  }

  useEffect(() => {
    void load();
  }, [roomId, token, teacher]);

  async function create(event: React.FormEvent) {
    event.preventDefault();
    const dueAt = dueAtInput ? new Date(dueAtInput).getTime() : null;
    if (dueAt !== null && (!Number.isFinite(dueAt) || dueAt <= Date.now())) {
      setError('Hạn nộp bài tập phải ở thời điểm trong tương lai.');
      return;
    }
    setBusy(true);
    setError('');
    try {
      await api(base, 'POST', dueAt !== null ? { title, prompt, dueAt } : { title, prompt }, token);
      setTitle('');
      setPrompt('');
      setDueAtInput('');
      await load();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Không tạo được bài tập.');
      setBusy(false);
    }
  }

  async function submit(item: Activity) {
    if (item.dueAt != null && Date.now() > item.dueAt) {
      setError('Bài tập đã quá hạn nộp.');
      return;
    }
    const answer = (answers[item.id] ?? '').trim();
    if (!answer) return;
    setBusy(true);
    setError('');
    try {
      const reply = await api<{ submission?: ActivitySubmission }>(
        base + '/' + item.id + '/submissions',
        'POST',
        { answer },
        token,
      );
      setItems(current =>
        current.map(value => (value.id === item.id ? { ...value, submission: reply.submission ?? null } : value)),
      );
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Không nộp được câu trả lời.');
    } finally {
      setBusy(false);
    }
  }

  async function review(item: Activity, submission: ActivitySubmission) {
    setBusy(true);
    setError('');
    try {
      const reply = await api<{ submission?: ActivitySubmission }>(
        base + '/' + item.id + '/submissions/' + submission.accountId + '/review',
        'POST',
        { score: submission.score, feedback: submission.feedback },
        token,
      );
      setSubmissions(current => ({
        ...current,
        [item.id]: (current[item.id] ?? []).map(value =>
          value.accountId === submission.accountId ? (reply.submission ?? submission) : value,
        ),
      }));
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Không lưu được phản hồi.');
    } finally {
      setBusy(false);
    }
  }

  function renderItem(item: Activity) {
    const expired = item.dueAt != null && Date.now() > item.dueAt;
    return (
      <article className="activity-card" key={item.id}>
        <div>
          <h3>{item.title}</h3>
          <p>{item.prompt}</p>
          {item.dueAt != null && (
            <p className={'activity-deadline' + (expired ? ' expired' : '')}>
              Hạn nộp: {formatTime(item.dueAt)} {expired ? '· Đã quá hạn' : ''}
            </p>
          )}
        </div>
        {teacher ? (
          <div className="activity-submissions">
            <p className="activity-muted">
              {(submissions[item.id] ?? []).filter(value => value.answer).length}/{(submissions[item.id] ?? []).length} đã nộp
            </p>
            {(submissions[item.id] ?? [])
              .filter(value => !onlyUngraded || (value.answer && value.reviewedAt == null))
              .map(submission => (
              <Submission key={submission.accountId} item={submission} teacher onReview={next => void review(item, next)} />
            ))}
          </div>
        ) : (
          <div className="activity-student">
            <textarea
              aria-label={'Câu trả lời ' + item.title}
              maxLength={5000}
              disabled={busy || expired}
              value={answers[item.id] ?? item.submission?.answer ?? ''}
              onChange={event => setAnswers(current => ({ ...current, [item.id]: event.target.value }))}
              placeholder="Viết câu trả lời của bạn…"
            />
            {expired ? (
              <p className="activity-muted">Đã quá hạn nộp bài; câu trả lời đã được khóa.</p>
            ) : (
              <>
                <button className="ghost-button" disabled={busy} onClick={() => void submit(item)}>
                  Nộp câu trả lời
                </button>
                {item.submission && (
                  <p className="activity-muted">Nộp lại trước hạn sẽ lưu bài cũ và điểm cũ vào lịch sử.</p>
                )}
              </>
            )}
            {item.submission && <Submission item={item.submission} teacher={false} onReview={() => {}} />}
          </div>
        )}
      </article>
    );
  }

  return (
    <section className="activities-panel" aria-label="Bài tập tương tác" aria-busy={busy}>
      <div className="section-heading">
        <h2>Bài tập tương tác</h2>
        {teacher && (
          <label className="activity-filter">
            <input type="checkbox" checked={onlyUngraded} onChange={event => setOnlyUngraded(event.target.checked)} /> Chưa chấm
          </label>
        )}
        <button className="ghost-button" disabled={busy} onClick={() => void load()}>
          Làm mới
        </button>
      </div>
      {busy && (
        <p className="activity-muted" role="status" aria-live="polite">
          Đang tải hoặc cập nhật bài tập…
        </p>
      )}
      {error && (
        <p className="form-message" role="alert">
          {error}
        </p>
      )}
      {teacher && (
        <form className="activity-create" onSubmit={create}>
          <label>
            Tiêu đề
            <input
              required
              minLength={2}
              maxLength={120}
              value={title}
              onChange={event => setTitle(event.target.value)}
            />
          </label>
          <label>
            Nội dung bài tập
            <textarea required maxLength={2000} value={prompt} onChange={event => setPrompt(event.target.value)} />
          </label>
          <label>
            Hạn nộp (tùy chọn)
            <input
              type="datetime-local"
              value={dueAtInput}
              onChange={event => setDueAtInput(event.target.value)}
            />
          </label>
          <button className="primary-button" type="submit" disabled={busy}>
            Đăng bài tập
          </button>
        </form>
      )}
      {!busy && !items.length && <p className="activity-muted">Chưa có bài tập nào.</p>}
      <div className="activities-list">{items.map(item => renderItem(item))}</div>
    </section>
  );
}
