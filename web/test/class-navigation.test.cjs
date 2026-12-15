const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

test('class list navigation keeps the active meeting mounted', () => {
  const source = fs.readFileSync(path.join(__dirname, '../src/Classes.tsx'), 'utf8');

  assert.match(source, /showingClasses/);
  assert.match(source, /hidden=\{showingClasses\}/);
  assert.match(source, /minimized=\{!meetingVisible\}/);
  assert.doesNotMatch(source, /Rời buổi học hiện tại bằng nút/);
  assert.doesNotMatch(source, /Quay về danh sách lớp sẽ rời buổi học hiện tại/);
  assert.match(source, /onClick=\{showClassList\}/);
});

test('session expiry, logout, and interactive login reset stale class/meeting hashes', () => {
  const mainSource = fs.readFileSync(path.join(__dirname, '../src/main.tsx'), 'utf8');
  const mediaSource = fs.readFileSync(path.join(__dirname, '../src/ClassroomMedia.tsx'), 'utf8');

  assert.match(mainSource, /pbl4-session-expired[\s\S]*?navigate\(\{ name: 'classes' \}, true\)/);
  assert.match(mainSource, /\/auth\/logout[\s\S]*?navigate\(\{ name: 'classes' \}, true\)/);
  assert.match(mainSource, /response\.user\.role === 'ADMIN' \? \{ name: 'admin' \} : \{ name: 'classes' \}/);
  assert.match(mediaSource, /event\.code === 1008[\s\S]*?props\.onCheckMeeting\(\)/);
});
