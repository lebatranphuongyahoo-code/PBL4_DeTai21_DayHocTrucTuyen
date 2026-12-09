const {test}=require('node:test');
const assert=require('node:assert/strict');
const React=require('react');
const {loadSource}=require('./helpers/load.cjs');

// ---- router ----
test('router parses and serializes hashes and falls back to the class list',()=>{
  const {parseHash,formatHash}=loadSource('router',{react:React});
  const cases=[['#/classes',{name:'classes'}],['#/classes/12',{name:'class',id:12}],['#/classes/12/meeting',{name:'meeting',id:12}],['#/admin',{name:'admin'}]];
  for(const [hash,route] of cases){assert.deepEqual(parseHash(hash),route);assert.equal(formatHash(route),hash);}
  for(const bad of ['','#','#/','#/nope','#/classes/abc','#/classes/1/other','#/admin/x'])assert.deepEqual(parseHash(bad),{name:'classes'});
});

test('navigate pushes only when the hash changes and replace avoids a history entry',()=>{
  const pushed=[],replaced=[];
  const win={location:{hash:'#/classes'},history:{replaceState:(a,b,hash)=>replaced.push(hash)}};
  Object.defineProperty(win.location,'hash',{get(){return this._h??'#/classes';},set(v){this._h=v;pushed.push(v);}});
  const previous=global.window;global.window=win;
  try{
    const {navigate,currentRoute}=loadSource('router',{react:React});
    navigate({name:'classes'});assert.deepEqual(pushed,[]);
    navigate({name:'class',id:3});assert.deepEqual(pushed,['#/classes/3']);
    assert.deepEqual(currentRoute(),{name:'class',id:3});
    navigate({name:'meeting',id:3},true);assert.deepEqual(replaced,['#/classes/3/meeting']);
  }finally{global.window=previous;}
});

// ---- toast ----
test('toast publishes a notice, caps the queue and can be dismissed',()=>{
  const toast=loadSource('Toast',{react:React});
  toast.resetToasts();
  const id=toast.showToast('Đã lưu.');
  assert.deepEqual(toast.toastSnapshot().map(item=>item.message),['Đã lưu.']);
  toast.dismissToast(id);assert.equal(toast.toastSnapshot().length,0);
  for(let i=0;i<6;i++)toast.showToast('n'+i);
  assert.equal(toast.toastSnapshot().length,4);
  toast.resetToasts();
});

// ---- password rules / field errors ----
test('password rules follow the server policy',()=>{
  const {passwordRules,passwordStrength}=loadSource('passwordRules',{react:React});
  assert.equal(passwordStrength('Abcdef1!').valid,true);
  assert.equal(passwordStrength('abcdef1!').valid,false);
  assert.equal(passwordStrength('Abc1!').valid,false);
  assert.equal(passwordStrength('A'.repeat(40)+'b1!'+'é'.repeat(20)).valid,false,'more than 72 UTF-8 bytes is rejected');
  assert.equal(passwordRules('').filter(rule=>rule.met).length,1,'only the byte limit holds for an empty password');
});

function nodes(node){if(Array.isArray(node))return node.flatMap(nodes);if(!node||typeof node!=='object')return[];return[node,...nodes(node.props?.children)];}
function text(node){if(Array.isArray(node))return node.map(text).join('');if(node==null||typeof node==='boolean')return'';return typeof node==='object'?text(node.props?.children):String(node);}

test('auth form shows server field errors under the field with aria wiring',()=>{
  const slots=[];let cursor=0;
  const hooks={...React,useState(initial){const i=cursor++;if(!(i in slots))slots[i]=initial;return[slots[i],v=>{slots[i]=typeof v==='function'?v(slots[i]):v;}];}};
  const {AuthForm}=loadSource('AuthForm',{react:hooks});
  const tree=AuthForm({register:true,busy:false,fieldErrors:{username:'Tên tài khoản đã tồn tại.'},message:'',success:false,onSubmit(){}});
  const all=nodes(tree);
  const input=all.find(node=>node.type==='input'&&node.props.name==='username');
  assert.equal(input.props['aria-invalid'],true);
  assert.equal(input.props['aria-describedby'],'username-error');
  assert.match(all.find(node=>node.props?.id==='username-error').props.text,/đã tồn tại/);
  const other=all.find(node=>node.type==='input'&&node.props.name==='displayName');
  assert.equal(other.props['aria-invalid'],undefined);
});

// ---- admin account flows ----
function harness(){
  const slots=[],effects=[],calls=[];let cursor=0,tree;
  const users=[{id:10,username:'teacher',displayName:'Teacher',role:'TEACHER',status:'ACTIVE'},{id:11,username:'student',displayName:'Student',role:'STUDENT',status:'ACTIVE'},{id:12,username:'admin',displayName:'Admin',role:'ADMIN',status:'ACTIVE'}];
  const rooms=[{id:1,name:'Algebra',members:2,ownerId:10,ownerUsername:'teacher',ownerDisplayName:'Teacher',status:'ACTIVE',ownerDisabled:false}];
  const hooks={...React,useState(initial){const i=cursor++;if(!(i in slots))slots[i]=typeof initial==='function'?initial():initial;return[slots[i],v=>{slots[i]=typeof v==='function'?v(slots[i]):v;}];},useEffect(effect){effects.push(effect);}};
  const stub=()=>null;
  const mocks={
    api:{api:async(url,method='GET',body)=>{
      calls.push({url,method,body});
      if(url==='/admin/rooms')return{ok:true,rooms:rooms.map(r=>({...r,ownerDisabled:users.find(u=>u.id===r.ownerId).status==='DISABLED'}))};
      if(url==='/admin/users')return{ok:true,users:structuredClone(users)};
      const m=url.match(/^\/admin\/users\/(\d+)\/(disable|enable|reset-password)$/);
      if(m){const u=users.find(x=>x.id===Number(m[1]));if(m[2]==='disable')u.status='DISABLED';if(m[2]==='enable')u.status='ACTIVE';if(m[2]==='reset-password')return{ok:true,temporaryPassword:'Tmp#Pass1xyz'};return{ok:true};}
      return{ok:true};
    }},
    ConfirmDialog:{useConfirm:()=>async()=>true},Icons:{Icon:stub,RailBrand:stub},PasswordDialog:{PasswordDialog:stub},StyledSelect:{StyledSelect:stub},TempPasswordDialog:{TempPasswordDialog:stub},
  };
  const compiled=loadSource('AdminDashboard',{react:hooks,mocks});
  function render(){cursor=0;tree=compiled.AdminDashboard({user:{username:'admin',displayName:'Admin',role:'ADMIN'},token:'t',onLogout(){},logoutBusy:false,logoutError:''});return tree;}
  async function settle(){await new Promise(setImmediate);await new Promise(setImmediate);render();}
  render();
  const button=label=>nodes(tree).find(n=>n.type==='button'&&text(n.props.children)===label);
  return{render,settle,calls,effects,button,tree:()=>tree,users};
}

test('admin disables, re-enables and resets the password of a user',async()=>{
  const h=harness();h.effects[0]();await h.settle();
  const row=()=>nodes(h.tree()).find(n=>n.type==='article'&&text(n).includes('@student'));
  assert.ok(!nodes(row()).some(n=>n.type==='button'&&text(n.props.children)==='Mở khóa'));
  nodes(row()).find(n=>n.type==='button'&&text(n.props.children)==='Khóa').props.onClick();await h.settle();
  assert.ok(h.calls.some(c=>c.url==='/admin/users/11/disable'&&c.method==='POST'));
  assert.match(text(row()),/Đã khóa/);
  nodes(row()).find(n=>n.type==='button'&&text(n.props.children)==='Mở khóa').props.onClick();await h.settle();
  assert.ok(h.calls.some(c=>c.url==='/admin/users/11/enable'&&c.method==='POST'));
  nodes(row()).find(n=>n.type==='button'&&text(n.props.children)==='Đặt lại mật khẩu').props.onClick();await h.settle();
  assert.ok(h.calls.some(c=>c.url==='/admin/users/11/reset-password'&&c.method==='POST'));
  const dialog=nodes(h.tree()).find(n=>n.props?.password==='Tmp#Pass1xyz');
  assert.ok(dialog,'temporary password dialog is shown');
  dialog.props.onClose();h.render();
  assert.ok(!nodes(h.tree()).some(n=>n.props?.password),'password is dropped after closing');
});

test('admin accounts offer no lock/reset for admins and can be filtered by status and search',async()=>{
  const h=harness();h.effects[0]();await h.settle();
  const adminRow=nodes(h.tree()).find(n=>n.type==='article'&&text(n).includes('@admin'));
  assert.ok(!nodes(adminRow).some(n=>n.type==='button'&&/Khóa|Đặt lại/.test(text(n.props.children))));
  const row=()=>nodes(h.tree()).find(n=>n.type==='article'&&text(n).includes('@student'));
  nodes(row()).find(n=>n.type==='button'&&text(n.props.children)==='Khóa').props.onClick();await h.settle();
  const filter=nodes(h.tree()).find(n=>n.props?.ariaLabel==='Lọc trạng thái tài khoản');
  filter.props.onChange('DISABLED');h.render();
  const rows=()=>nodes(h.tree()).filter(n=>n.type==='article'&&/@(student|teacher|admin)/.test(text(n))&&!text(n).includes('Algebra'));
  assert.equal(rows().length,1);assert.match(text(rows()[0]),/@student/);
  filter.props.onChange('ALL');h.render();
  const search=nodes(h.tree()).find(n=>n.type==='input'&&n.props.placeholder==='Tên hoặc tài khoản');
  search.props.onChange({target:{value:'teach'}});h.render();
  assert.equal(rows().length,1);assert.match(text(rows()[0]),/@teacher/);
});

test('admin room list flags rooms whose owner is disabled',async()=>{
  const h=harness();h.effects[0]();await h.settle();
  nodes(h.tree()).find(n=>n.type==='article'&&text(n).includes('@student'));
  const teacherRow=()=>nodes(h.tree()).find(n=>n.type==='article'&&text(n).includes('@teacher')&&text(n).includes('Giảng viên')&&n.props.className?.includes('admin-room-row'));
  nodes(teacherRow()).find(n=>n.type==='button'&&text(n.props.children)==='Khóa').props.onClick();await h.settle();
  assert.match(text(h.tree()),/Giảng viên đã bị khóa/);
});
