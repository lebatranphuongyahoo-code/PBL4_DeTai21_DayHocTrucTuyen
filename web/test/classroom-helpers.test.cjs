const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const ts=require('typescript');

function load(name){
  const file=path.join(__dirname,'..','src','classroom',name+'.ts');
  const out=ts.transpileModule(fs.readFileSync(file,'utf8'),{compilerOptions:{module:'commonjs',target:'es2022'}}).outputText;
  const mod={exports:{}};
  new Function('module','exports','require',out)(mod,mod.exports,require);
  return mod.exports;
}
const names=load('names'),speaking=load('speaking'),tabs=load('tabs');

test('display name falls back to username and initials use the last two words',()=>{
  assert.equal(names.nameOf({username:'an',displayName:'Nguyễn Văn An'}),'Nguyễn Văn An');
  assert.equal(names.nameOf({username:'an',displayName:'  '}),'an');
  assert.equal(names.nameOf({username:'an'}),'an');
  assert.equal(names.initials('Nguyễn Văn An'),'VA');
  assert.equal(names.initials('an'),'AN');
});

test('speaking tracker marks a source for 300 ms after the last loud packet',()=>{
  const t=speaking.createSpeakingTracker();
  t.update('1',0.2,1000);t.update('2',0.001,1000);
  assert.deepEqual(t.speakingIds(1100),['1']);
  t.update('1',0.001,1200);
  assert.equal(t.isSpeaking('1',1299),true);
  assert.equal(t.isSpeaking('1',1301),false);
});

test('rms of int16 and float samples',()=>{
  const view=new DataView(new ArrayBuffer(4));view.setInt16(0,16384,true);view.setInt16(2,-16384,true);
  assert.ok(Math.abs(speaking.rmsInt16(view,0,2)-0.5)<1e-6);
  assert.equal(speaking.rmsFloat([]),0);
  assert.ok(speaking.meterPercent(0)===0&&speaking.meterPercent(1)===100);
});

test('tab keyboard navigation wraps and supports Home/End',()=>{
  assert.equal(tabs.nextTabIndex('ArrowRight',1,2),0);
  assert.equal(tabs.nextTabIndex('ArrowLeft',0,2),1);
  assert.equal(tabs.nextTabIndex('Home',1,2),0);
  assert.equal(tabs.nextTabIndex('End',0,2),1);
  assert.equal(tabs.nextTabIndex('x',0,2),null);
});

test('unread counts only newer messages from others',()=>{
  const m=[{id:1,username:'a'},{id:2,username:'me'},{id:3,username:'b'}];
  assert.equal(tabs.unreadCount(m,1,'me'),1);
  assert.equal(tabs.unreadCount(m,3,'me'),0);
});
