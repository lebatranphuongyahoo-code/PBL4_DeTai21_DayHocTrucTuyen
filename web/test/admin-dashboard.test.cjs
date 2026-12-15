const {test}=require('node:test');
const assert=require('node:assert/strict');
const {loadSource}=require('./helpers/load.cjs');
const React=require('react');

function harness(options={}){
  const slots=[],effects=[],calls=[];let cursor=0,tree;
  const rooms=options.rooms??[{id:1,name:'Algebra',members:2,ownerId:10,ownerUsername:'teacher',ownerDisplayName:'Teacher',status:'ACTIVE'},{id:2,name:'Archived calculus',members:3,ownerId:12,ownerUsername:'oldteacher',ownerDisplayName:'Old Teacher',status:'ARCHIVED'}];
  const users=options.users??[{id:10,username:'teacher',displayName:'Teacher',role:'TEACHER'},{id:11,username:'student',displayName:'Student',role:'STUDENT'},{id:12,username:'admin',displayName:'Admin',role:'ADMIN'}];
  const detail={...rooms[0],meetingOpen:false,members:[{id:10,username:'teacher',displayName:'Teacher',role:'OWNER'},{id:11,username:'student',displayName:'Student',role:'MEMBER'}]};
  const hooks={...React,
    useState(initial){const i=cursor++;if(!(i in slots))slots[i]=typeof initial==='function'?initial():initial;return[slots[i],value=>{slots[i]=typeof value==='function'?value(slots[i]):value;}];},
    useEffect(effect){effects.push(effect);},
  };
  const stub=()=>null;
  const confirms=[];
  const mocks={api:{api:async(url,method='GET',body)=>{calls.push({url,method,body});if(url==='/admin/rooms'&&method==='GET'){if(options.roomsError)throw new Error('Không kết nối được.');return{rooms};}if(url==='/admin/users'&&method==='GET'){if(options.usersError)throw new Error('Không tải được người dùng.');return{users};}if(url==='/admin/users/11/teacher'&&method==='POST'){users.find(account=>account.id===11).role='TEACHER';return{ok:true};}if(url==='/admin/users/11/teacher'&&method==='DELETE'){users.find(account=>account.id===11).role='STUDENT';return{ok:true};}if(url.endsWith('/restore')&&method==='POST'){const r=rooms.find(room=>room.id===Number(url.match(/\/admin\/rooms\/(\d+)\/restore/)[1]));if(r){r.status='ACTIVE';if(body?.name)r.name=body.name;}return{ok:true};}return url==='/admin/rooms/1'?{room:structuredClone(detail)}:{ok:true};}},ConfirmDialog:{useConfirm:()=>async opts=>{confirms.push(opts);return true;}},Icons:{Icon:stub,RailBrand:stub},PasswordDialog:{PasswordDialog:stub},StyledSelect:{StyledSelect:stub}};
  const compiled=loadSource('AdminDashboard',{react:hooks,mocks});
  function render(){cursor=0;tree=compiled.AdminDashboard({user:{username:'admin',displayName:'Admin',role:'ADMIN'},token:'admin-token',onLogout(){},logoutBusy:false,logoutError:''});return tree;}
  function nodes(node){if(Array.isArray(node))return node.flatMap(nodes);if(!node||typeof node!=='object')return[];return[node,...nodes(node.props?.children)];}
  function text(node){if(Array.isArray(node))return node.map(text).join('');if(node==null||typeof node==='boolean')return'';return typeof node === 'object'?text(node.props?.children):String(node);}
  async function settle(){await new Promise(setImmediate);await new Promise(setImmediate);render();}
  render();return{render,nodes,text,calls,confirms,effects,settle,tree:()=>tree};
}

test('admin dashboard loads all room states and uses admin-only archive/restore routes',async()=>{
  {
    const h=harness();h.effects[0]();await h.settle();
    assert.match(h.text(h.tree()),/Algebra/);
    assert.match(h.text(h.tree()),/Archived calculus/);
    const status=h.nodes(h.tree()).find(node=>node.props.ariaLabel==='Lọc trạng thái lớp');
    assert.ok(status,'admin can filter room state');
    status.props.onChange('ACTIVE');h.render();
    assert.match(h.text(h.tree()),/Algebra/);
    assert.doesNotMatch(h.text(h.tree()),/Archived calculus/);
    status.props.onChange('ALL');h.render();
    let button=h.nodes(h.tree()).find(node=>node.type==='button'&&h.text(node.props.children)==='Thành viên');
    button.props.onClick();await h.settle();
    assert.ok(h.calls.some(call=>call.url==='/admin/rooms/1'&&call.method==='GET'));
    button=h.nodes(h.tree()).find(node=>node.type==='button'&&h.text(node.props.children)==='Lưu trữ');
    button.props.onClick();await h.settle();
    assert.ok(h.calls.some(call=>call.url==='/admin/rooms/1/archive'&&call.method==='POST'));
    button=h.nodes(h.tree()).find(node=>node.type==='button'&&h.text(node.props.children)==='Khôi phục');
    assert.ok(button,'archived room must expose restore');
    button.props.onClick();await h.settle();
    assert.ok(h.calls.some(call=>call.url==='/admin/rooms/2/restore'&&call.method==='POST'));
    assert.ok(h.calls.every(call=>!call.url.startsWith('/rooms/')),'admin operations must not use teacher/member room APIs');
  }
});

test('admin can create a class and assign an active teacher owner',async()=>{
  const h=harness();h.effects[0]();await h.settle();
  h.nodes(h.tree()).find(node=>node.type==='button'&&h.text(node.props.children)==='Tạo lớp').props.onClick();h.render();
  const name=h.nodes(h.tree()).find(node=>node.type==='input'&&node.props.id==='admin-room-name');
  name.props.onChange({target:{value:'Lớp vật lý'}});h.render();
  const teacher=h.nodes(h.tree()).find(node=>node.props.id==='admin-room-teacher');
  teacher.props.onChange('teacher');h.render();
  const form=h.nodes(h.tree()).find(node=>node.type==='form'&&node.props.onSubmit?.toString().includes('preventDefault'));
  await form.props.onSubmit({preventDefault(){}});await h.settle();
  assert.ok(h.calls.some(call=>call.url==='/admin/rooms'&&call.method==='POST'&&call.body.name==='Lớp vật lý'&&call.body.teacherUsername==='teacher'));
});

test('admin can list accounts and promote a student to teacher',async()=>{
  {
    const h=harness();h.effects[0]();await h.settle();
    assert.match(h.text(h.tree()),/Student/);
    const promote=h.nodes(h.tree()).find(node=>node.type==='button'&&h.text(node.props.children)==='Cấp quyền giảng viên');
    assert.ok(promote);promote.props.onClick();await h.settle();
    assert.ok(h.calls.some(call=>call.url==='/admin/users/11/teacher'&&call.method==='POST'));
    const studentRow=()=>h.nodes(h.tree()).find(node=>node.type==='article'&&h.text(node).includes('Student'));
    assert.match(h.text(studentRow()),/Giảng viên/);
    const revoke=h.nodes(h.tree()).filter(node=>node.type==='button'&&h.text(node.props.children)==='Thu hồi quyền').at(-1);
    assert.ok(revoke);revoke.props.onClick();await h.settle();
    assert.ok(h.calls.some(call=>call.url==='/admin/users/11/teacher'&&call.method==='DELETE'));
    assert.match(h.text(studentRow()),/Học viên/);
  }
});

test('room loading and network errors do not render a false zero-room empty state',async()=>{
  const loading=harness({rooms:[]});loading.effects[0]();
  assert.match(loading.text(loading.render()),/Đang tải danh sách lớp/);
  assert.doesNotMatch(loading.text(loading.tree()),/0 lớp|Chưa có lớp nào/);
  await loading.settle();
  assert.match(loading.text(loading.tree()),/Chưa có lớp nào/);
  const failed=harness({roomsError:true});failed.effects[0]();await failed.settle();
  assert.match(failed.text(failed.tree()),/Không kết nối được/);
  assert.doesNotMatch(failed.text(failed.tree()),/0 lớp|Chưa có lớp nào/);
});

test('revoking a teacher who owns classes explains which classes block it, including archived ones',async()=>{
  const rooms=[
    {id:1,name:'PBL4',members:2,ownerId:10,ownerUsername:'teacher',ownerDisplayName:'Teacher',status:'ACTIVE'},
    {id:2,name:'PBL3',members:1,ownerId:10,ownerUsername:'teacher',ownerDisplayName:'Teacher',status:'ARCHIVED'},
  ];
  const h=harness({rooms});h.effects[0]();await h.settle();
  const teacherRow=h.nodes(h.tree()).find(node=>node.type==='article'&&h.text(node).includes('@teacher')&&h.text(node).includes('Giảng viên'));
  assert.match(h.text(teacherRow),/Đang làm chủ 2 lớp/);
  const revoke=h.nodes(teacherRow).find(node=>node.type==='button'&&h.text(node.props.children)==='Thu hồi quyền');
  revoke.props.onClick();await h.settle();
  assert.equal(h.confirms.at(-1).infoOnly,true);
  assert.match(h.confirms.at(-1).message,/“PBL4” \(đang hoạt động\).*“PBL3” \(đã lưu trữ\)/);
  assert.equal(h.calls.some(call=>call.url==='/admin/users/10/teacher'&&call.method==='DELETE'),false);
});

test('restoring an archived class with a conflicting active name prompts for a new name and restores it',async()=>{
  const rooms=[
    {id:1,name:'PBL6',members:2,ownerId:10,ownerUsername:'teacher',ownerDisplayName:'Teacher',status:'ACTIVE'},
    {id:2,name:'pbl6',members:1,ownerId:10,ownerUsername:'teacher',ownerDisplayName:'Teacher',status:'ARCHIVED'},
  ];
  const h=harness({rooms});h.effects[0]();await h.settle();
  const restoreBtn=h.nodes(h.tree()).find(node=>node.type==='button'&&h.text(node.props.children)==='Khôi phục');
  restoreBtn.props.onClick();await h.settle();
  assert.match(h.text(h.tree()),/Tên lớp “pbl6” đã được sử dụng bởi một lớp đang hoạt động\. Vui lòng đổi tên lớp để khôi phục\./);
  const renameInput=h.nodes(h.tree()).find(node=>node.type==='input'&&node.props.id==='restore-name-2');
  assert.ok(renameInput);
  renameInput.props.onChange({target:{value:'PBL6 (khôi phục)'}});h.render();
  const form=h.nodes(h.tree()).find(node=>node.type==='form'&&String(node.props.className).includes('admin-restore-form'));
  await form.props.onSubmit({preventDefault(){}});await h.settle();
  assert.ok(h.calls.some(call=>call.url==='/admin/rooms/2/restore'&&call.method==='POST'&&call.body?.name==='PBL6 (khôi phục)'));
  assert.match(h.text(h.tree()),/PBL6 \(khôi phục\)/);
});
