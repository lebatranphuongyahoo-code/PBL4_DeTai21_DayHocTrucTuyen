const {test}=require('node:test');
const assert=require('node:assert/strict');
const {loadSource}=require('./helpers/load.cjs');
const React=require('react');

class ApiError extends Error{constructor(m,status=0){super(m);this.status=status;}}
function harness({owned=true,open=true,role='STUDENT',answer=true}={}){
  const slots=[],effects=[];let cursor=0,tree,delayedDetail;
  const detail={id:1,name:'QA class',owner:'Owner',owned,members:[],meetingOpen:open,meetingId:open?10:null};
  const initial=[{id:1,name:'QA class',owned,members:1},{id:2,name:'Other class',owned,members:1}];
  const calls=[],toasts=[],confirms=[],denied=new Set();
  const hooks={...React,
    useState(initial){const i=cursor++;if(!(i in slots))slots[i]=typeof initial==='function'?initial():initial;return[slots[i],value=>{slots[i]=typeof value==='function'?value(slots[i]):value;}];},
    useRef(initial){const i=cursor++;return slots[i]??(slots[i]={current:initial});},useEffect(effect){effects.push(effect);},
  };
  const Media=()=>null,History=()=>null;
  const stub=()=>null;
  const mocks={
    ClassroomMedia:{ClassroomMedia:Media},MeetingHistory:{MeetingHistoryPanel:History},
    PasswordDialog:{PasswordDialog:stub},RoomEntryDialog:{RoomEntryDialog:stub},ClassManagement:{ClassManagement:stub},Activities:{Activities:stub},
    ConfirmDialog:{useConfirm:()=>async options=>{confirms.push(options);return answer;}},Toast:{showToast:m=>toasts.push(m)},
    api:{ApiError,api:async(url)=>{
      const denyId=Number(url.match(/^\/rooms\/(\d+)$/)?.[1]);if(denied.has(denyId))throw new ApiError('denied',403);
      if(delayedDetail&&/^\/rooms\/\d+$/.test(url)){const pending=delayedDetail;delayedDetail=null;return pending.promise;}
      calls.push(url);if(url.endsWith('/meeting/start')){detail.meetingOpen=true;detail.meetingId=(detail.meetingId??10)+1;}
      if(url.endsWith('/meeting/end'))detail.meetingOpen=false;
      const id=Number(url.match(/^\/rooms\/(\d+)$/)?.[1]);
      return{room:structuredClone(id===2?{...detail,id:2,name:'Other class'}:detail),rooms:initial,requests:[],joinStatuses:[]};
    }},
  };
  const compiled=loadSource('Classes',{react:hooks,mocks});
  const mockTypes=new Set([Media,History,stub]);
  function render(){cursor=0;tree=compiled.Classes({user:{username:'qa',displayName:'QA',role},token:'qa',initial,onLogout(){},logoutBusy:false,logoutError:''});return tree;}
  function children(node){return typeof node.type==='function'&&!mockTypes.has(node.type)?node.type(node.props):node.props?.children;}
  function nodes(node,parents=[]){if(Array.isArray(node))return node.flatMap(x=>nodes(x,parents));if(!node||typeof node!=='object')return[];return[{node,parents},...nodes(children(node),[...parents,node])];}
  function text(node){if(Array.isArray(node))return node.map(text).join('');if(node==null||typeof node==='boolean')return'';return typeof node==='object'?text(children(node)):String(node);}
  const component=type=>nodes(tree).find(x=>x.node.type===type);
  async function settle(){await new Promise(setImmediate);await new Promise(setImmediate);render();}
  async function click(label,index=0){const node=nodes(tree).filter(x=>x.node.type==='button'&&(x.node.props['aria-label']||text(x.node))===label)[index]?.node;assert.ok(node,'Button '+label+' exists');node.props.onClick();await settle();}
  async function join(){const panel=component(History);assert.ok(panel,'Class overview exists');panel.node.props.onJoin();await settle();}
  function delayNextDetail(){const snapshot=structuredClone(detail);let resolve;const promise=new Promise(done=>{resolve=()=>done({room:snapshot});});delayedDetail={promise};return resolve;}
  render();return{render,settle,click,join,detail,calls,delayNextDetail,startPolling:()=>effects[effects.length-4](),toasts,confirms,denied,effects,media:()=>component(Media),history:()=>component(History),text:()=>text(tree)};
}

test('opening a class shows its meetings without connecting media, and leaving keeps the class selected',async()=>{
  const h=harness();await h.click('Mở lớp');assert.ok(h.history());assert.equal(h.media(),undefined);
  await h.join();assert.ok(h.media());h.media().node.props.onExit();await h.settle();assert.equal(h.media(),undefined);assert.ok(h.history());assert.match(h.text(),/QA class/);
});
test('class list and class overview navigation keep the joined meeting mounted',async()=>{
  const h=harness();await h.click('Mở lớp');await h.join();await h.click('Danh sách lớp');assert.equal(h.media().node.props.minimized,true);
  await h.click('Trang lớp');assert.equal(h.media().node.props.minimized,true);await h.click('Phòng học');assert.equal(h.media().node.props.minimized,false);
});
test('ending or receiving meeting-ended returns to the class feed',async()=>{
  for(const remote of [false,true]){const h=harness();await h.click('Mở lớp');await h.join();const props=h.media().node.props;if(remote)props.onMeetingEnded();else props.onMeetingChange(false);await h.settle();assert.equal(h.media(),undefined);assert.ok(h.history());assert.equal(h.history().node.props.meetingOpen,false);}
});
test('starting a meeting joins its new identity; stale or closed meetings do not auto-connect',async()=>{
  const h=harness({open:false});await h.click('Mở lớp');await h.click('Bắt đầu buổi học');assert.ok(h.media());assert.equal(h.media().node.props.meetingId,h.detail.meetingId);
  h.detail.meetingId++;h.media().node.props.onCheckMeeting();await h.settle();assert.equal(h.media(),undefined,'polling a different meeting must not reconnect the old view');
  h.detail.meetingOpen=false;await h.join();assert.equal(h.media(),undefined);
});
test('browsing another class is allowed before joining and while connected (background session)',async()=>{
  const h=harness();await h.click('Mở lớp');await h.click('Danh sách lớp');await h.click('Mở lớp',1);assert.equal(h.history().node.props.roomId,2);
  await h.join();await h.click('Danh sách lớp');await h.click('Mở lớp',0);assert.equal(h.media().node.props.roomId,2);assert.equal(h.media().node.props.minimized,true);assert.doesNotMatch(h.text(),/Rời buổi học hiện tại/);
});
test('after leaving a meeting, a teacher can still create and join other classes',async()=>{
  const h=harness({role:'TEACHER'});await h.click('Mở lớp');await h.join();h.media().node.props.onExit();await h.settle();await h.click('Danh sách lớp');
  assert.match(h.text(),/Tạo lớp mới/);assert.match(h.text(),/Nhập mã lớp/);assert.match(h.text(),/Yêu cầu của bạn/);
});
test('a student can join classes but sees no class-creation controls',async()=>{
  const h=harness({role:'STUDENT'});
  assert.doesNotMatch(h.text(),/Tạo lớp/);
  assert.match(h.text(),/Nhập mã lớp/);
  await h.click('Mở lớp');
  assert.doesNotMatch(h.text(),/Tạo lớp/);
});
test('a closed-room poll delayed across Start cannot replace the newly joined meeting',async()=>{
  const previous={document:global.document,window:global.window};global.document={hidden:false};global.window={setInterval(){return 1;},clearInterval(){},addEventListener(){},removeEventListener(){},location:{hash:""},history:{replaceState(){}}};
  let cleanup;
  try{
    const h=harness({open:false});await h.click('Mở lớp');const resolve=h.delayNextDetail();cleanup=h.startPolling();await h.click('Bắt đầu buổi học');assert.ok(h.media());const id=h.media().node.props.meetingId;
    resolve();await h.settle();assert.ok(h.media(),'the stale closed snapshot must not unmount live media');assert.equal(h.media().node.props.meetingId,id);
  }finally{cleanup?.();Object.assign(global,previous);}
});

async function joinedThenOpenOther(h){await h.click('Mở lớp');await h.join();await h.click('Danh sách lớp');await h.click('Mở lớp',1);}
test('opening another class keeps the session: same media instance props, minimized, no leave',async()=>{
  const h=harness();await joinedThenOpenOther(h);
  assert.equal(h.history().node.props.roomId,2);assert.equal(h.media().node.props.roomId,1);assert.equal(h.media().node.props.minimized,true);
  assert.match(h.text(),/Bạn đang tham gia buổi học lớp “QA class” \(chạy nền\)\./);assert.doesNotMatch(h.text(),/Xem lại các buổi/);
  assert.ok(!h.calls.some(u=>u.includes('/leave')));
  h.media().node.props.onRestore();await h.settle();assert.equal(h.media().node.props.minimized,false);assert.equal(h.history().node.props.roomId,1);
});
test('class list keeps the create and join panel while a meeting is running',async()=>{
  const h=harness({role:'TEACHER'});await h.click('Mở lớp');await h.join();await h.click('Danh sách lớp');
  assert.match(h.text(),/Tạo lớp mới/);assert.match(h.text(),/Nhập mã lớp/);
});
test('joining another class meeting asks first: cancel keeps the session, accept switches',async()=>{
  for(const answer of [false,true]){
    const h=harness({answer});await joinedThenOpenOther(h);h.history().node.props.onJoin();await h.settle();
    assert.equal(h.confirms.length,1);assert.match(h.confirms[0].message,/lớp “QA class”.*lớp “Other class”/);
    if(answer){assert.equal(h.media().node.props.roomId,2);assert.equal(h.media().node.props.minimized,false);}
    else{assert.equal(h.media().node.props.roomId,1);assert.equal(h.media().node.props.minimized,true);}
  }
  const h=harness();await h.click('Mở lớp');await h.join();h.history().node.props.onJoin();await h.settle();assert.equal(h.confirms.length,0,'same class does not ask');
});
test('a background session poll that is denied leaves the session with exactly one toast',async()=>{
  const previous={document:global.document,window:global.window};global.document={hidden:false};global.window={setInterval(){return 1;},clearInterval(){},addEventListener(){},removeEventListener(){},location:{hash:''},history:{replaceState(){}}};
  let cleanup;
  try{
    const h=harness();await joinedThenOpenOther(h);h.denied.add(1);
    cleanup=h.startPolling();await h.settle();await h.settle();
    assert.equal(h.media(),undefined);assert.deepEqual(h.toasts,['Bạn không còn quyền vào lớp “QA class”; đã rời buổi học.']);
    h.startPolling();await h.settle();assert.equal(h.toasts.length,1);
  }finally{cleanup?.();Object.assign(global,previous);}
});
test('a meeting that ends while minimized toasts once; ending while visible does not',async()=>{
  // Same order as ClassroomMedia on close code 4000: onMeetingEnded, then onCheckMeeting.
  const h=harness();await joinedThenOpenOther(h);const props=h.media().node.props;props.onMeetingEnded();props.onCheckMeeting();props.onMeetingEnded();await h.settle();
  assert.equal(h.media(),undefined);assert.deepEqual(h.toasts,['Buổi học lớp “QA class” đã kết thúc.']);
  assert.equal(h.history().node.props.roomId,2,'the check after a background meeting ends must not switch the class being viewed');
  const v=harness();await v.click('Mở lớp');await v.join();v.media().node.props.onMeetingEnded();await v.settle();assert.equal(v.toasts.length,0);
});
test('Back from the meeting screen only minimizes; Forward restores it',async()=>{
  const previous={document:global.document,window:global.window};let handler;
  global.document={hidden:false};global.window={setInterval(){return 1;},clearInterval(){},addEventListener(name,fn){handler=fn;},removeEventListener(){},location:{hash:'#/classes'},history:{replaceState(){},pushState(){}}};
  try{
    const h=harness();h.effects[h.effects.length-3]();await h.settle();h.effects[h.effects.length-1]();
    await h.click('Mở lớp');await h.join();assert.equal(h.media().node.props.minimized,false);
    window.location.hash='#/classes/1';handler();await h.settle();
    assert.ok(h.media(),'Back must not leave the meeting');assert.equal(h.media().node.props.minimized,true);assert.equal(h.toasts.length,0);
    window.location.hash='#/classes/1/meeting';handler();await h.settle();assert.equal(h.media().node.props.minimized,false);
  }finally{Object.assign(global,previous);}
});
