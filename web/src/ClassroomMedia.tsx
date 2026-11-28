import React, { useEffect, useRef, useState } from 'react';
import { api, ChatMessage, User } from './api';
import { mergeChat } from './chat';
import { Icon } from './Icons';
import { adjustScreenRate } from './mediaPacing';

type Props = { meetingBusy?: boolean; onMeetingEnded:()=>void; meetingId: number | null; meetingOpen: boolean; onMeetingChange:(open:boolean)=>void; onCheckMeeting:()=>void; roomId: number; roomName: string; ownerName: string; owned: boolean; token: string; user: User; onManage: () => void; onExit: () => void };
type Playback = { context: AudioContext; times: Map<string, number>; sequences: Map<string, number> };
type Participant = { peerId: string; sourceId: string; username: string; owner: boolean; micAllowed: boolean; screenRequested: boolean; micRequested: boolean; micBlocked: boolean };
type Controls = { peerId: string; presenter: string; microphonesLocked: boolean; participants: Participant[] };
const SCREEN = 1, AUDIO = 2;

export function ClassroomMedia({ meetingBusy, onMeetingEnded, meetingId, meetingOpen, onMeetingChange, onCheckMeeting, roomId, roomName, ownerName, owned, token, user, onManage, onExit }: Props) {
  const [sidebarTab, setSidebarTab] = useState<'chat' | 'people'>('chat');
  const stage = useRef<HTMLElement | null>(null);
  const socket = useRef<WebSocket | null>(null), generation = useRef(0);
  const screen = useRef<MediaStream | null>(null), frameTimer = useRef<number | undefined>(undefined);
  const microphone = useRef<MediaStream | null>(null), capture = useRef<AudioContext | null>(null);
  const playback = useRef<Playback | null>(null), sequence = useRef(0), frameUrl = useRef('');
  const micVersion = useRef(0), screenVersion = useRef(0);
  const reconnectTimer = useRef<number | undefined>(undefined), reconnectTries = useRef(0);
  const screenFps = useRef(8), clearScreenSince = useRef<number | null>(null);
  const [connected, setConnected] = useState(false), [attempt, setAttempt] = useState(0);
  const [status, setStatus] = useState('Đang kết nối phòng học…');
  const [sharing, setSharing] = useState(false), [micOn, setMicOn] = useState(false);
  const [shareBusy, setShareBusy] = useState(false), [micBusy, setMicBusy] = useState(false);
  const [listening, setListening] = useState(false), [image, setImage] = useState('');
  const [chat, setChat] = useState<ChatMessage[]>([]), [draft, setDraft] = useState('');
  const [chatMore,setChatMore]=useState(false),[chatBusy,setChatBusy]=useState(false),[chatError,setChatError]=useState('');
  const chatVersion=useRef(0);
  const [controls, setControls] = useState<Controls | null>(null);
  const permissions = useRef<Controls | null>(null), receivedAudio = useRef(0), sentAudio = useRef(0);
  const [diagnostics, setDiagnostics] = useState('');
  const [meetingEnded,setMeetingEnded]=useState(!meetingOpen);
  const [decision,setDecision]=useState('');
  const ownerPresent=!!controls?.participants.some(p=>p.owner);
  const pending=controls?.participants.filter(p=>!p.owner&&(p.screenRequested||p.micRequested))??[];
  const me = controls?.participants.find(p => p.peerId === controls.peerId);
  const canShare = owned || (!!controls && controls.presenter === controls.peerId);
  const canSpeak = owned || !!me?.micAllowed;
  function command(type: string, extra: Record<string, unknown> = {}) {
    if (socket.current?.readyState === WebSocket.OPEN) socket.current.send(JSON.stringify({ type, ...extra }));
    else setStatus('Chưa kết nối media. Hãy bấm Kết nối lại trước khi điều hành.');
  }

  function replaceImage(url: string) {
    if (frameUrl.current) URL.revokeObjectURL(frameUrl.current);
    frameUrl.current = url; setImage(url);
  }
  function stopScreen(notify = true) {
    ++screenVersion.current;
    window.clearTimeout(frameTimer.current); frameTimer.current = undefined;
    const previous = screen.current; screen.current = null;
    previous?.getTracks().forEach(track => track.stop()); setSharing(false); setShareBusy(false);
    if (notify && socket.current?.readyState === WebSocket.OPEN)
      socket.current.send(JSON.stringify({ type: 'screen-stop' }));
  }
  function stopMic() {
    ++micVersion.current;
    microphone.current?.getTracks().forEach(track => track.stop()); microphone.current = null;
    const old = capture.current; capture.current = null;
    if (old && old.state !== 'closed') void old.close();
    setMicOn(false); setMicBusy(false);
  }
  function stopListening() {
    const old = playback.current; playback.current = null;
    if (old && old.context.state !== 'closed') void old.context.close();
    setListening(false);
  }
  async function listen() {
    const current = generation.current;
    if (playback.current?.context.state === 'running') return;
    if (playback.current && playback.current.context.state !== 'closed') {
      const existing = playback.current;
      await existing.context.resume();
      if (current === generation.current && playback.current === existing) setListening(existing.context.state === 'running');
      return;
    }
    const context = new AudioContext();
    await context.resume();
    if (current !== generation.current) { await context.close(); return; }
    playback.current = { context, times: new Map(), sequences: new Map() }; setListening(true);
    context.onstatechange = () => { if (playback.current?.context === context) setListening(context.state === 'running'); };
  }
  function playPacket(data: ArrayBuffer) {
    if (data.byteLength !== 653 || !playback.current) return;
    const view = new DataView(data); if (view.getUint8(0) !== AUDIO) return;
    ++receivedAudio.current;
    const { context, times, sequences } = playback.current;
    if (context.state !== 'running') return;
    const sender = view.getBigUint64(1).toString(), seq = view.getUint32(9);
    const oldSeq = sequences.get(sender);
    if (oldSeq !== undefined && seq <= oldSeq && oldSeq - seq < 0x80000000) return;
    sequences.set(sender, seq);
    const buffer = context.createBuffer(1, 320, 16000), samples = buffer.getChannelData(0);
    for (let i = 0; i < 320; i++) samples[i] = view.getInt16(13 + i * 2, true) / 32768;
    const now = context.currentTime;
    const start = Math.max(times.get(sender) ?? now + 0.04, now + 0.01);
    // Drop new packets rather than overlap audio already scheduled for playback.
    if (start > now + 0.16) return;
    const source = context.createBufferSource(); source.buffer = buffer; source.connect(context.destination);
    source.onended = () => source.disconnect(); source.start(start); times.set(sender, start + 0.02);
  }
  useEffect(()=>{
    let active=true;++chatVersion.current;setChat([]);setChatMore(false);setChatError('');setChatBusy(false);
    if(meetingOpen||!meetingId)return;
    api('/rooms/'+roomId+'/messages?meeting='+meetingId,'GET',undefined,token).then(reply=>{
      if(active){setChat(items=>mergeChat(items,reply.messages??[]));setChatMore((reply.messages?.length??0)===50);}
    }).catch(error=>{if(active)setChatError(error instanceof Error?error.message:'Không tải được lịch sử chat.');});
    return()=>{active=false;++chatVersion.current;};
  },[roomId,token,meetingOpen,meetingId]);
  async function olderMessages(){
    if(chatBusy||!chat.length)return;setChatBusy(true);setChatError('');
    const version=chatVersion.current;
    try {const reply=await api('/rooms/'+roomId+'/messages?meeting='+meetingId+'&before='+chat[0].id,'GET',undefined,token);
      if(version===chatVersion.current){setChat(items=>mergeChat(items,reply.messages??[]));setChatMore((reply.messages?.length??0)===50);}
    }catch(error){if(version===chatVersion.current)setChatError(error instanceof Error?error.message:'Không tải được tin cũ.');}
    finally{if(version===chatVersion.current)setChatBusy(false);}
  }
  useEffect(() => {
    if(!meetingOpen){setMeetingEnded(true);setConnected(false);setControls(null);permissions.current=null;setDecision('');setStatus("Buổi học chưa mở hoặc đã kết thúc. Chờ chủ lớp bắt đầu.");return;}
    setMeetingEnded(false);
    const current = ++generation.current;
    setConnected(false); replaceImage(''); setStatus('Đang kết nối phòng học…');
    setControls(null);setDecision(''); permissions.current = null; receivedAudio.current = 0; sentAudio.current = 0;
    let lastMessage = Date.now();
    const timer = window.setInterval(() => {
      if(socket.current?.readyState===WebSocket.OPEN)socket.current.send(JSON.stringify({type:'ping'}));
      setDiagnostics(`Mic: ${capture.current?.state ?? 'tắt'} · Loa: ${playback.current?.context.state ?? 'tắt'} · Gói gửi/nhận: ${sentAudio.current}/${receivedAudio.current}`);
      if (socket.current?.readyState === WebSocket.OPEN && Date.now() - lastMessage > 45_000) { socket.current.close(); setStatus('Media không phản hồi. Hãy kết nối lại.'); }
    }, 5000);
    void (async () => {
      try {
        const reply = await api('/media/ticket', 'POST', undefined, token);
        if (generation.current !== current) return;
        const ws = new WebSocket(location.origin.replace(/^http/, 'ws') + '/ws/classroom?ticket=' + encodeURIComponent(reply.ticket!));
        socket.current = ws; ws.binaryType = 'arraybuffer';
        ws.onopen = () => ws.send(JSON.stringify({ type: 'join', roomId, meetingId }));
        ws.onmessage = event => {
          if (generation.current !== current) return;
          lastMessage = Date.now();
          if (typeof event.data === 'string') {
            try {
              const message = JSON.parse(event.data);
              if (message.type === 'controls') {
                const next = message as Controls; const previous=permissions.current; const oldSelf=previous?.participants.find(p=>p.peerId===previous.peerId);const nextSelf=next.participants.find(p=>p.peerId===next.peerId);
                if(oldSelf?.screenRequested&&!nextSelf?.screenRequested)setDecision(next.presenter===next.peerId?'Đã được phép chia sẻ. Bấm Chia sẻ bài giảng để chọn nguồn.':'Yêu cầu chia sẻ đã bị từ chối hoặc hủy.');
                if(oldSelf?.micRequested&&!nextSelf?.micRequested)setDecision(nextSelf?.micAllowed?'Đã được phép phát biểu. Bạn tự bấm Bật mic.':'Yêu cầu phát biểu đã bị từ chối hoặc hủy.');
                permissions.current = next; setControls(next);
                const self = next.participants.find(p => p.peerId === next.peerId);
                if (!self?.micAllowed) stopMic();
                if (next.presenter !== next.peerId) stopScreen(false);
                const active = new Set(next.participants.map(p => p.sourceId));
                playback.current?.times.forEach((_, id) => { if (!active.has(id)) { playback.current?.times.delete(id); playback.current?.sequences.delete(id); } });
              }
              if (message.type === 'joined') { reconnectTries.current = 0; setConnected(true); setStatus('Đã kết nối lớp học.');setMeetingEnded(false); }
              if (message.type === 'chat'&&message.meetingId===meetingId) setChat(items => mergeChat(items,[message]));
              // A fresh contiguous page keeps older-message pagination valid after a long disconnect.
              if (message.type === 'chat-history'&&message.meetingId===meetingId) {++chatVersion.current;setChat(message.messages);setChatMore(message.messages.length===50);setChatBusy(false);setChatError('');}
              if (message.type === 'screen-stop') replaceImage('');
              if (message.type === 'presence') setStatus(message.username + (message.state === 'joined' ? ' đã vào lớp.' : ' đã rời lớp.'));
              if (message.type === 'error') setStatus(message.message);
              if (message.type === 'notice') setDecision(message.message);
            } catch { setStatus('Máy chủ gửi dữ liệu không hợp lệ.'); }
          } else {
            const bytes = event.data as ArrayBuffer;
            if (!bytes.byteLength) return;
            if (new DataView(bytes).getUint8(0) === SCREEN) replaceImage(URL.createObjectURL(new Blob([bytes.slice(1)], { type: 'image/jpeg' })));
            else playPacket(bytes);
          }
        };
        ws.onclose = event => {
          if (generation.current !== current) return;
          if(event.code===4000){reconnectTries.current=0;setMeetingEnded(true);onMeetingEnded();onCheckMeeting();}
          setConnected(false); setControls(null); permissions.current=null; stopScreen(false); stopMic(); stopListening(); replaceImage('');
          if (event.code === 4000) {
            setStatus('Buổi học đã đóng. Chờ chủ lớp mở buổi tiếp theo.');
          } else if (event.code === 1008) {
            setStatus('Media đã ngắt (mã 1008). Kiểm tra phiên đăng nhập và quyền thành viên.');
          } else if (event.code !== 1000 && reconnectTries.current < 5 && typeof window.setTimeout === 'function') {
            const delayMs = Math.min(8_000, 2_000 * (1 << reconnectTries.current));
            reconnectTries.current += 1;
            setStatus(`Media đã ngắt (mã ${event.code}). Tự kết nối lại sau ${Math.round(delayMs / 1000)} giây (lần ${reconnectTries.current}/5)…`);
            window.clearTimeout(reconnectTimer.current);
            reconnectTimer.current = window.setTimeout(() => { if (generation.current === current) setAttempt(x => x + 1); }, delayMs);
          } else {
            setStatus(`Media đã ngắt (mã ${event.code}). Kiểm tra mạng/server rồi bấm Kết nối lại.`);
          }
        };
        ws.onerror = () => { if (generation.current === current) setStatus('Không thể kết nối máy chủ media.'); };
      } catch (error) { if (generation.current === current) setStatus(error instanceof Error ? error.message : 'Không kết nối được lớp.'); }
    })();
    return () => {
      window.clearInterval(timer);
      window.clearTimeout(reconnectTimer.current); reconnectTimer.current = undefined;
      ++generation.current; stopScreen(false); stopMic(); stopListening(); replaceImage('');
      socket.current?.close(); socket.current = null;
    };
  }, [roomId, token, attempt, meetingOpen, meetingId]);

  async function startScreen() {
    if (!canShare || !connected || shareBusy) return;
    const version = ++screenVersion.current; setShareBusy(true);
    screenFps.current = 8; clearScreenSince.current = null;
    let stream: MediaStream | undefined;
    try {
      const options = {
        video: { displaySurface: 'window', frameRate: { ideal: 8 }, width: { ideal: 1280 }, height: { ideal: 720 } },
        audio: false, selfBrowserSurface: 'exclude', monitorTypeSurfaces: 'exclude', surfaceSwitching: 'exclude'
      } as DisplayMediaStreamOptions;
      stream = await navigator.mediaDevices.getDisplayMedia(options);
      if (version !== screenVersion.current || socket.current?.readyState !== WebSocket.OPEN) { stream.getTracks().forEach(t => t.stop()); return; }
      const track = stream.getVideoTracks()[0];
      if (track.getSettings().displaySurface === 'monitor') {
        stream.getTracks().forEach(t => t.stop());
        setStatus('Hãy chọn một cửa sổ hoặc tab bài giảng. Chia sẻ toàn desktop có thể tạo phản chiếu.'); return;
      }
      screen.current = stream; track.onended = () => stopScreen();
      command('screen-start');
      const video = document.createElement('video'); video.srcObject = stream; video.muted = true; await video.play();
      const canvas = document.createElement('canvas'), ctx = canvas.getContext('2d');
      const nextFrame = async () => {
        if (version !== screenVersion.current || screen.current !== stream || !ctx) return;
        const frameStarted = performance.now();
        const ws = socket.current;
        if (ws?.readyState === WebSocket.OPEN) {
          const pacing = adjustScreenRate(screenFps.current, ws.bufferedAmount, clearScreenSince.current, performance.now());
          screenFps.current = pacing.fps; clearScreenSince.current = pacing.clearSince;
        }
        if (ws?.readyState === WebSocket.OPEN && ws.bufferedAmount < 24_000 && video.videoWidth) {
          const scale = Math.min(1, 1280 / video.videoWidth, 720 / video.videoHeight);
          canvas.width = Math.round(video.videoWidth * scale); canvas.height = Math.round(video.videoHeight * scale);
          ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
          let blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.66));
          if (blob && blob.size > 256_000)
            blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.45));
          if (blob && blob.size <= 256_000 && version === screenVersion.current) {
            const bytes = await blob.arrayBuffer(), packet = new Uint8Array(bytes.byteLength + 1);
            packet[0] = SCREEN; packet.set(new Uint8Array(bytes), 1);
            if (ws.readyState === WebSocket.OPEN && ws.bufferedAmount < 24_000 && version === screenVersion.current) ws.send(packet);
          }
        }
        if (version === screenVersion.current) {
          const delay = Math.max(0, 1000 / screenFps.current - (performance.now() - frameStarted));
          frameTimer.current = window.setTimeout(() => void nextFrame(), delay);
        }
      };
      setSharing(true); setStatus('Đang chia sẻ bài giảng.'); void nextFrame();
    } catch (error) {
      stream?.getTracks().forEach(t => t.stop());
      if (version === screenVersion.current) {
        stopScreen();
        setStatus(error instanceof DOMException && error.name === 'NotAllowedError' ? 'Bạn đã hủy hoặc chưa cho phép chia sẻ.' : 'Không chia sẻ được. Hãy dùng Chrome/Edge trên HTTPS hoặc localhost.');
      }
    } finally { if (version === screenVersion.current) setShareBusy(false); }
  }
  async function startMic() {
    if (!connected || !canSpeak || micBusy) return;
    const version = ++micVersion.current; setMicBusy(true);
    let stream: MediaStream | undefined, context: AudioContext | undefined;
    try {
      // Resume playback during the user's click; microphone permission is independent.
      await listen();
      stream = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: { ideal: 1 }, echoCancellation: true, noiseSuppression: true, autoGainControl: true }, video: false });
      if (version !== micVersion.current) { stream.getTracks().forEach(t => t.stop()); return; }
      try { context = new AudioContext({ sampleRate: 16_000, latencyHint: 'interactive' }); }
      catch { context = new AudioContext({ latencyHint: 'interactive' }); }
      await context.audioWorklet.addModule('/audio-capture.js');
      if (version !== micVersion.current) { stream.getTracks().forEach(t => t.stop()); await context.close(); return; }
      microphone.current = stream; capture.current = context;
      const node = new AudioWorkletNode(context, 'classroom-capture');
      node.port.onmessage = event => {
        const rights = permissions.current;
        if (!owned && !rights?.participants.find(p => p.peerId === rights.peerId)?.micAllowed) return;
        const ws = socket.current; if (version !== micVersion.current || ws?.readyState !== WebSocket.OPEN || ws.bufferedAmount > 64_000) return;
        const samples = event.data as Float32Array; if (samples.length !== 320) return;
        const packet = new ArrayBuffer(645), view = new DataView(packet); view.setUint8(0, AUDIO); view.setUint32(1, sequence.current++);
        for (let i = 0; i < 320; i++) view.setInt16(5 + 2 * i, Math.round(Math.max(-1, Math.min(1, samples[i])) * 32767), true);
        ws.send(packet);
        ++sentAudio.current;
      };
      const mute = context.createGain(); mute.gain.value = 0;
      const compressor = context.createDynamicsCompressor();
      compressor.threshold.value = -18; compressor.knee.value = 12; compressor.ratio.value = 3;
      compressor.attack.value = 0.003; compressor.release.value = 0.25;
      const makeup = context.createGain(); makeup.gain.value = 1.35;
      context.createMediaStreamSource(stream).connect(compressor); compressor.connect(makeup); makeup.connect(node);
      node.connect(mute); mute.connect(context.destination);
      await context.resume();
      if (version !== micVersion.current) { stream.getTracks().forEach(t => t.stop()); await context.close(); return; }
      context.onstatechange = () => { if (capture.current === context && context?.state !== 'running') { stopMic(); setStatus('Mic bị trình duyệt tạm dừng. Bật mic lại để phục hồi.'); } };
      stream.getAudioTracks()[0].onended = stopMic;
      setMicOn(true); setStatus('Mic đang bật. Dùng tai nghe để tránh vọng âm.');
    } catch {
      stream?.getTracks().forEach(t => t.stop());
      if (context && context.state !== 'closed') void context.close();
      if (version === micVersion.current) { stopMic(); setStatus('Không bật được mic. Kiểm tra quyền và thiết bị âm thanh.'); }
    }
    finally { if (version === micVersion.current) setMicBusy(false); }
  }
  function sendChat(event: React.FormEvent) {
    event.preventDefault(); const text = draft.trim();
    if (text && connected && socket.current?.readyState === WebSocket.OPEN) { socket.current.send(JSON.stringify({ type: 'chat', text })); setDraft(''); }
  }
  return <div className="classroom-media"><h1 className="visually-hidden">{roomName}</h1>
    <div className="meeting-top">
      <header className="meeting-heading">
        <div className="meeting-status">
          <span role="status">{status}</span>
          {!connected&&!meetingEnded&&<button className="ghost-button" onClick={()=>{window.clearTimeout(reconnectTimer.current);reconnectTimer.current=undefined;reconnectTries.current=0;setAttempt(x=>x+1);}}>Kết nối lại</button>}
        </div>
        {owned&&meetingOpen&&<button className="ghost-button danger end-meeting-button" disabled={meetingBusy} onClick={()=>{if(confirm("Kết thúc buổi học sẽ ngắt media của tất cả người tham gia. Lớp và danh sách thành viên vẫn được giữ. Tiếp tục?"))onMeetingChange(false);}}>Kết thúc buổi học</button>}
      </header>
      <div className="classroom-notices">
        {meetingEnded&&<div className="request-alert"><strong>Buổi học chưa bắt đầu hoặc đã kết thúc. Lớp và danh sách thành viên vẫn được giữ.</strong>{owned?<button className="ghost-button" disabled={meetingBusy} onClick={()=>onMeetingChange(true)}>Bắt đầu buổi học</button>:<button className="ghost-button" disabled={meetingBusy} onClick={onCheckMeeting}>Kiểm tra buổi học</button>}</div>}
        {connected&&!owned&&!ownerPresent&&<p role="status" className="owner-absent">Chủ lớp đang vắng mặt. Buổi học tự kết thúc nếu chủ lớp không kết nối lại trong 10 phút; yêu cầu mới cần chờ chủ lớp.</p>}
        {decision&&<p role="status">{decision}</p>}
        {owned&&pending.length>0&&<div className="request-alert" role="status"><strong>{pending.length} người đang chờ duyệt chia sẻ hoặc phát biểu</strong><button className="ghost-button" onClick={()=>setSidebarTab('people')}>Xem yêu cầu ({pending.length})</button></div>}
      </div>
    </div>
    <section className="media-panel lecture-panel" ref={stage}>
      <div className="stage-label"><span className={connected ? 'live-dot connected' : 'live-dot'}/>{connected ? 'Đã kết nối' : 'Chưa kết nối'}</div>
      <div className="stage-course"><span className="avatar">{ownerName.slice(0,2).toUpperCase()}</span><div><strong>{roomName}</strong><small>{ownerName} · Chủ lớp</small></div></div>
      <div className="screen-placeholder">{image && !sharing ? <img className="shared-screen" src={image} alt="Màn hình đang được chia sẻ"/> : <div className="stage-waiting"><div className="whiteboard-art"><Icon name="screen"/><span>Bài giảng trực tiếp</span><i/><i/><i/></div><strong>{sharing ? 'Bạn đang trình bày' : 'Sẵn sàng vào bài học'}</strong><p>{sharing ? 'Cửa sổ bài giảng đang được gửi tới lớp.' : 'Màn hình bài giảng sẽ xuất hiện tại đây khi bắt đầu chia sẻ.'}</p></div>}</div>
      <div className="participant-strip" role="group" aria-label="Người đang kết nối">{controls?.participants.map(p=><div className={`participant-tile ${controls.presenter===p.peerId?'presenting':''}`} key={p.peerId}><span className="avatar">{p.username.slice(0,2).toUpperCase()}</span><strong>{p.username}{p.peerId===controls.peerId?' (bạn)':''}</strong><small>{p.owner?'Chủ lớp':'Thành viên'}</small></div>)}</div>
      <div className="media-controls">
        <button className="ghost-button round-control" title={listening?'Tắt loa':'Bật loa'} aria-label={listening?'Tắt loa':'Bật loa'} disabled={!connected} aria-pressed={listening} onClick={()=>listening?stopListening():void listen().catch(()=>setStatus('Không mở được loa.'))}><Icon name="volume"/>{!listening&&<span className="control-slash"/>}</button>
        <button className="ghost-button round-control" title="Phóng to bài giảng" aria-label="Phóng to bài giảng" disabled={!document.fullscreenEnabled} onClick={()=>void (document.fullscreenElement?document.exitFullscreen():stage.current?.requestFullscreen())?.catch(()=>setStatus('Trình duyệt không cho phép phóng to.'))}><Icon name="expand"/></button>
        <button className="ghost-button round-control" disabled={!connected||micBusy||!canSpeak} title={!canSpeak?'Mic đang bị khóa':micBusy?'Đang mở mic…':micOn?'Tắt mic':'Bật mic'} aria-label={!canSpeak?'Mic đang bị khóa':micBusy?'Đang mở mic…':micOn?'Tắt mic':'Bật mic'} aria-pressed={micOn} onClick={()=>micOn?stopMic():void startMic()}><Icon name="mic"/>{!micOn&&<span className="control-slash"/>}</button>
        <button className="round-control leave-control" title="Rời buổi học" aria-label="Rời buổi học" onClick={onExit}><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 16c-2-2-2-4 0-6 4-4 14-4 18 0 2 2 2 4 0 6l-5-2v-3H8v3Z" fill="currentColor"/></svg></button>
        {canShare?<button className="ghost-button round-control" title={sharing?'Dừng chia sẻ':'Chia sẻ bài giảng'} aria-label={shareBusy?'Đang chọn nguồn…':sharing?'Dừng chia sẻ':'Chia sẻ bài giảng'} aria-pressed={sharing} disabled={!connected||shareBusy} onClick={()=>sharing?stopScreen():void startScreen()}><Icon name="screen"/></button>:<button className="ghost-button round-control" title={me?.screenRequested?'Hủy yêu cầu chia sẻ':'Xin chia sẻ màn hình'} aria-label={me?.screenRequested?'Hủy yêu cầu chia sẻ':'Xin chia sẻ màn hình'} disabled={!connected||(!ownerPresent&&!me?.screenRequested)} onClick={()=>{setDecision(me?.screenRequested?'Đã hủy yêu cầu chia sẻ.':'Đã gửi yêu cầu chia sẻ. Chờ chủ lớp duyệt.');command(me?.screenRequested?'screen-cancel':'screen-request');}}><Icon name="screen"/></button>}
        <button className="ghost-button round-control" title="Trong phòng & điều hành" aria-label="Trong phòng & điều hành" onClick={()=>setSidebarTab('people')}><Icon name="settings"/></button>
      </div>
      {!canSpeak&&<button className="speech-request ghost-button" disabled={!connected||!ownerPresent||me?.micRequested} onClick={()=>{setDecision('Đã gửi yêu cầu phát biểu. Chờ chủ lớp duyệt.');command('mic-request');}}>{me?.micRequested?'Đang chờ cho phép phát biểu':'Xin phát biểu'}</button>}
    </section>
    <section className="media-panel chat-panel">
      <h2>Trao đổi trong buổi học</h2><div className="sidebar-tabs" role="tablist" aria-label="Trao đổi và thành viên"><button role="tab" aria-selected={sidebarTab==='chat'} onClick={()=>setSidebarTab('chat')}>Tin nhắn</button><button role="tab" aria-selected={sidebarTab==='people'} onClick={()=>setSidebarTab('people')}>Trong phòng <span>{controls?.participants.length??0}</span>{owned&&pending.length>0&&<b className="pending-count">{pending.length} chờ duyệt</b>}</button></div>
      <div className="chat-content" hidden={sidebarTab!=='chat'}><div className="chat-messages" aria-live="polite">{chatMore&&<button className="ghost-button" disabled={chatBusy} onClick={()=>void olderMessages()}>{chatBusy?"Đang tải…":"Tải tin nhắn cũ hơn"}</button>}{chatError&&<p role="alert">{chatError}</p>}{chat.length===0&&<div className="chat-empty"><Icon name="send"/><strong>Cùng trao đổi bài học</strong><span>Gửi câu hỏi hoặc lời nhắn cho lớp.</span></div>}{chat.map(message=><div className={`chat-entry ${message.username===user.username?'mine':''}`} key={message.id}><span className="avatar">{message.username.slice(0,2).toUpperCase()}</span><div><strong>{message.username===user.username?'Bạn':message.username}</strong><p>{message.text}</p><small>{new Date(message.sentAt).toLocaleString("vi-VN")}</small></div></div>)}</div><form onSubmit={sendChat}><input aria-label="Tin nhắn lớp học" value={draft} onChange={e=>setDraft(e.target.value)} maxLength={500} placeholder="Nhập tin nhắn…"/><button className="ghost-button" title="Gửi" aria-label="Gửi" disabled={!connected||!draft.trim()}><Icon name="send"/></button></form></div>
      <aside className="meeting-sidebar" hidden={sidebarTab!=='people'}>
        {owned&&<section className="moderation-panel"><h3>Điều hành buổi học</h3><button className="ghost-button" disabled={!connected} onClick={()=>command('mic-lock',{locked:!controls?.microphonesLocked})}>{controls?.microphonesLocked?'Mở quyền mic cả lớp':'Khóa mic học viên cả lớp'}</button>{!!controls?.presenter&&<button className="ghost-button" onClick={()=>command('screen-revoke')}>Dừng người đang chia sẻ</button>}{controls?.participants.filter(p=>!p.owner).map(p=><div className="permission-row" key={p.peerId}><strong>{p.username}</strong><small>{p.micAllowed?'Được bật mic':'Mic bị khóa'}</small><button className="ghost-button" disabled={!connected} onClick={()=>command('mic-block',{peerId:p.peerId,blocked:!p.micBlocked})}>{p.micBlocked?'Mở mic riêng':'Khóa mic riêng'}</button>{!p.screenRequested&&controls.presenter!==p.peerId&&<button className="ghost-button" disabled={!connected} onClick={()=>command('screen-grant',{peerId:p.peerId})}>Mời trình bày</button>}{p.screenRequested&&<><button className="ghost-button" onClick={()=>command('screen-review',{peerId:p.peerId,approve:true})}>Duyệt chia sẻ</button><button className="ghost-button" onClick={()=>command('screen-review',{peerId:p.peerId,approve:false})}>Từ chối chia sẻ</button></>}{controls.microphonesLocked&&<button className="ghost-button" onClick={()=>command('mic-review',{peerId:p.peerId,approve:!p.micAllowed})}>{p.micAllowed?'Thu hồi quyền mic':p.micRequested?'Duyệt phát biểu':'Cho phép bật mic'}</button>}</div>)}</section>}
        <section className="room-members"><h3>Đang kết nối ({controls?.participants.length??0})</h3><p>Một tài khoản có thể có nhiều kết nối.</p>{controls?.participants.map(p=><div className="permission-row" key={p.peerId}><strong>{p.username}{p.peerId===controls.peerId?" (bạn)":""}</strong><small>{p.owner?"Chủ lớp":"Học viên"} · {controls.presenter===p.peerId?"Đang trình bày":p.micAllowed?"Được bật mic":"Mic bị khóa"}</small></div>)}</section><button type="button" className="ghost-button open-management" onClick={onManage}>Danh sách & quản lý lớp</button>
      </aside>
    </section>
    <section className="session-information"><h2>Thông tin buổi học</h2><div className="session-info-grid"><div><Icon name="book"/><span><strong>{roomName}</strong><small>Người điều hành: {ownerName}</small></span></div><div><Icon name="users"/><span><strong>{controls?.participants.length??0} kết nối trong phòng</strong><small>{micOn?'Mic của bạn đang bật':'Mic của bạn đang tắt'} · {listening?'Loa đang bật':'Loa đang tắt'}</small></span></div></div><span className="connection-state" role="status"><i className={connected?'connected':''}/>{status}</span><details className="media-diagnostics"><summary>Thông tin kết nối âm thanh</summary><p>{diagnostics||'Thông tin sẽ cập nhật sau vài giây.'}</p></details></section>
    <div className="learning-note"><Icon name="book"/><p>Mỗi câu hỏi mở ra<br/>một điều mới để học.</p><span>CLASSROOM · PBL4</span></div>
  </div>;
}
