const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const React = require('react');
const { renderToStaticMarkup } = require('react-dom/server');
const ts = require('typescript');
const { loadSource } = require('./helpers/load.cjs');

const { miniBarModel } = loadSource('classroom/miniBar');
const base = { conn: { kind: 'connected', message: '' }, retryIn: 0, micOn: false, canSpeak: true, sharing: false, unread: 0 };

test('mini bar connection labels per conn.kind', () => {
  const label = (kind, retryIn = 0) => miniBarModel({ ...base, conn: { kind, message: '' }, retryIn }).connLabel;
  assert.equal(label('connecting'), 'Đang kết nối');
  assert.equal(label('connected'), 'Đã kết nối');
  assert.equal(label('reconnecting', 7), 'Đang kết nối lại sau 7 giây');
  assert.equal(label('ended'), 'Buổi học đã kết thúc');
  assert.equal(label('full'), 'Phòng đã đầy');
  assert.equal(label('lost'), 'Mất kết nối');
  assert.equal(miniBarModel({ ...base, conn: { kind: 'lost', message: '' } }).canReconnect, true);
  assert.equal(miniBarModel(base).canReconnect, false);
});

test('mini bar mic, presenting and unread', () => {
  assert.deepEqual(
    [miniBarModel(base).micLabel, miniBarModel(base).micButton],
    ['Mic đang tắt', 'Bật mic'],
  );
  const on = miniBarModel({ ...base, micOn: true });
  assert.deepEqual([on.micLabel, on.micButton], ['Mic đang bật', 'Tắt mic']);
  assert.equal(miniBarModel({ ...base, canSpeak: false }).micButton, null);
  assert.equal(miniBarModel({ ...base, sharing: true }).presenting, true);
  assert.equal(miniBarModel(base).unreadLabel, null);
  assert.equal(miniBarModel({ ...base, unread: 3 }).unreadLabel, '3 tin chưa đọc');
  assert.equal(miniBarModel({ ...base, unread: 150 }).unreadLabel, '99+ tin chưa đọc');
});

test('mini bar component renders buttons, region and live status', () => {
  require.extensions['.tsx'] ||= require.extensions['.ts'];
  const { MeetingMiniBar } = loadSource('classroom/MeetingMiniBar');
  const model = miniBarModel({ ...base, micOn: true, sharing: true, unread: 2 });
  const html = renderToStaticMarkup(React.createElement(MeetingMiniBar, { roomName: 'Lớp A', model, onToggleMic() {}, onReconnect() {}, onRestore() {}, onExit() {} }));
  for (const text of ['role="region"', 'aria-label="Buổi học đang diễn ra"', 'aria-live="polite"', 'Lớp A', 'Mic đang bật', 'Tắt mic', 'Đang trình bày', '2 tin chưa đọc', 'Quay lại phòng học', 'Rời buổi học']) assert.ok(html.includes(text), text);
  const noRestore = renderToStaticMarkup(React.createElement(MeetingMiniBar, { roomName: 'A', model, onToggleMic() {}, onReconnect() {}, onExit() {} }));
  assert.ok(!noRestore.includes('Quay lại phòng học'));
});

test('ClassroomMedia hides the full UI and shows the bar only when minimized', () => {
  const src = fs.readFileSync(path.join(__dirname, '../src/ClassroomMedia.tsx'), 'utf8');
  assert.match(src, /className="classroom-media" hidden=\{!!props\.minimized\}/);
  assert.match(src, /props\.minimized && \(\s*<MeetingMiniBar/);
  assert.match(src, /sidebarTab === 'chat' && !props\.minimized/);
});
