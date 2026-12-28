'use strict';
const $=id=>document.getElementById(id), all=(q,f)=>document.querySelectorAll(q).forEach(f);
const touch=matchMedia('(pointer:coarse)').matches, app=window.MovieRoomApp, canShare=!!app||!!navigator.mediaDevices?.getDisplayMedia&&!touch;
let room=location.hash.slice(1), host=!/^room-[0-9a-f]{20}$/.test(room);
let phoneOn=false,moviePc,iceQueue=[];   // phoneOn: this is the Android app and its screen is being shared
const sharing=()=>!!screen_||phoneOn;
let peer,conn,inside=false,mic,screen_,screenCall,voiceCall,beat,seen=0,retry,code='',bad=0,jail=0,goFn,altFn;

// ---------- pages. Each one lists what it shows; anything left out is hidden.
function page(name,{bg='scope',title='',sub='',go,alt,parts=[]}={}){
  const b=document.body; b.dataset.page=name; if(name==='play')return counts();
  b.dataset.bg=bg; $('title').textContent=title; $('sub').textContent=sub;
  all('#card>*',e=>e.style.display='none');
  const on=(id,d)=>$(id).style.display=d;
  on('garland','block');on('title','block');if(sub)on('sub','block');if(name!=='start')on('eyebrow','block');
  const kinds={linkIn:'block',codeIn:'block',invite:'flex',codeRow:'flex',row:'flex',micNote:'flex',lapNote:'block'};
  for(const p of parts)on(p,kinds[p]);
  for(const [id,x] of [['go',go],['alt',alt]])if(x){ on(id,'inline-flex'); $(id).disabled=false; $(id).firstElementChild.className='i '+(x[2]||''); if(!x[2])$(id).firstElementChild.className='i'; $(id).lastElementChild.textContent=x[0] }
  goFn=go?.[1]; altFn=alt?.[1]; counts();
}
const laptop=canShare?[]:['lapNote'];
const pages={
  start(){ page('start',{bg:'start',title:'Movie Room',sub:'A private movie date for two.',go:['Create room',createRoom,'plus'],alt:['Join room',pages.join,'playi'],parts:['micNote',...laptop]}) },
  join(){ page('join',{bg:'invite',title:'Join your date',sub:'Paste the link from your partner, then type the code.',go:['Join room',enter,'playi'],alt:['Back',pages.start],parts:['linkIn','codeIn','micNote']}) },
  invite(sub='Type the room code to get in.'){ page('invite',{bg:'invite',title:'You’re invited to a movie date',sub,go:['Join room',enter,'playi'],parts:['codeIn','micNote']}) },
  waiting(){ page('waiting',{bg:'waiting',title:'Waiting for your partner…',sub:'Send this link, then tell them the code.',parts:['invite','codeRow','row']}) },
  together(first){ page('break',{bg:'break',title:first?'You’re both here':'Movie break',sub:canShare?(first?'Share your screen to start the movie.':'Screen sharing has stopped. You’re both still in the room.'):'The movie starts when your partner shares their screen.',go:canShare?['Share screen',share,'screeni']:null,parts:['row']}) },
  busy(sub){ page('busy',{bg:'scope',title:'One moment…',sub}) },
  lost(){ page('lost',{title:'Connection lost, trying again',sub:'Keep this page open while we reconnect.',go:['Retry now',()=>{clearTimeout(retry);join()}]}) },
  away(){ page('away',{title:'Your partner is not here yet',sub:'Keep this page open. You’ll get in when they open the room.',go:['Retry now',()=>{clearTimeout(retry);join()}]}) },
  full(){ page('full',{title:'This room already has two people',sub:'You can start a private room of your own.',go:['Create room',()=>{location.href=location.pathname},'plus'],alt:['Try again',()=>{join()}]}) },
};
function counts(){ all('.count b',e=>e.textContent=(conn?.open&&inside?2:1)+' of 2'+(document.body.dataset.page==='play'?'':' in the room')) }
$('go').onclick=()=>{ sound(); goFn?.() }; $('alt').onclick=()=>{ sound(); altFn?.() };
for(const id of ['codeIn','linkIn'])$(id).onkeydown=e=>{ if(e.key==='Enter')$('go').click() };

// ---------- entering
function createRoom(){
  sideways(); openMic();
  const id='room-'+[...crypto.getRandomValues(new Uint8Array(10))].map(b=>b.toString(16).padStart(2,'0')).join('');
  setCode(String(1000+crypto.getRandomValues(new Uint32Array(1))[0]%9000)); $('myCode').value=code;
  pages.busy('Making your room.'); peer=newPeer(id); let made=false;
  peer.once('open',()=>{ made=true; roomLink=location.href.split('#')[0]+'#'+id; all('.url',e=>e.textContent=roomLink.replace(/^https?:\/\//,'')); pages.waiting() });
  peer.on('error',()=>{ if(!made){ peer.destroy(); peer=null; pages.start(); $('sub').textContent='Could not make the room. Check your internet and try again.' } });
  peer.on('connection',c=>c.on('open',()=>{
    const full=()=>{ c.send('full'); setTimeout(()=>c.close(),1000) };
    if(conn?.open)return full();
    const late=setTimeout(()=>{ if(conn!==c)c.close() },15000);
    // Nobody is let in, heard or shown anything until the code matches.
    c.on('data',d=>{
      if(conn===c||typeof d?.code!=='string')return;
      if(conn?.open)return full();
      if(Date.now()<jail)return c.send('wait');
      if(d.code!==code){ if(++bad<5)return c.send('wrong'); bad=0; jail=Date.now()+60000; return c.send('wait') }
      bad=0; clearTimeout(late); conn=c; inside=true; c.send('ok'); wire(c); sendVoice(); if(sharing()){sendScreen();counts()} else pages.together(true);
    });
  }));
}
let roomLink='';
function setCode(v){ code=v; $('chip').lastElementChild.textContent='Code '+v }
$('myCode').oninput=()=>{ const v=$('myCode').value=$('myCode').value.replace(/\D/g,''); if(v.length>=4)setCode(v) };
$('myCode').onblur=()=>{ if($('myCode').value.length<4)$('myCode').value=code };
$('codeIn').oninput=()=>{ $('codeIn').value=$('codeIn').value.replace(/\D/g,'') };
async function enter(){
  if(document.body.dataset.page==='join'){
    const m=$('linkIn').value.match(/#(room-[0-9a-f]{20})/);
    if(!m){ $('sub').textContent='That is not a room link. Copy the whole link and paste it again.'; return $('linkIn').focus() }
    room=m[1]; host=false; history.replaceState(null,'','#'+room);
  }
  if(!/^\d{4,6}$/.test($('codeIn').value)){ $('sub').textContent='The room code has 4 to 6 numbers.'; return $('codeIn').focus() }
  code=$('codeIn').value; sideways(); pages.busy('Opening the door.'); if(!mic)await openMic(); join();
}
function join(){
  if(!peer){
    peer=newPeer(); peer.once('open',join);
    peer.on('error',e=>{ if(conn?.open)return; if(!sharing())e.type==='peer-unavailable'?pages.away():pages.lost(); again() });
    return;
  }
  if(conn?.open)return; if(!peer.open)return again();
  const c=conn=peer.connect(room); retry=setTimeout(()=>{ if(!c.open)lost(c) },15000);
  c.on('open',()=>{ clearTimeout(retry); c.send({code}) }); wire(c);
}
function again(){ clearTimeout(retry); retry=setTimeout(join,3000) }
function newPeer(id){
  const p=id?new Peer(id,window.PEER_OPTIONS||{}):new Peer(window.PEER_OPTIONS||{});
  p.on('call',incoming); p.on('disconnected',()=>setTimeout(()=>{ if(!p.destroyed&&p.disconnected)p.reconnect() },2000));
  return p;
}
function wire(c){
  seen=Date.now(); clearInterval(beat);
  beat=setInterval(()=>{ if(c.open)c.send('ping'); if(Date.now()-seen>15000)lost(c) },3000);
  c.on('data',d=>{
    seen=Date.now(); if(conn!==c)return;
    if(d==='ok'&&!host){ inside=true; sendVoice(); if(sharing()){sendScreen();counts()} else pages.together(true) }
    if(d==='wrong'||d==='wait'){ drop(c); $('codeIn').value=''; pages.invite(d==='wait'?'Too many wrong codes. Wait one minute, then try again.':'That code is not right. Check it and try again.') }
    if(d==='full'){ drop(c); pages.full() }
    if(d?.phone)phoneMessage(d.phone);
    if(d==='stopped'&&!sharing()){ closeMovie(); $('video').srcObject=null; pages.together() }
    if(Number.isInteger(d?.react))react(d.react);
  });
  c.on('close',()=>lost(c)); c.on('error',()=>lost(c));
}
function drop(c){ conn=null; inside=false; clearInterval(beat); clearTimeout(retry); c.close() }
function lost(c){
  if(conn!==c)return; drop(c);
  screenCall?.close(); voiceCall?.close(); screenCall=voiceCall=null; $('voice').srcObject=null;
  closeMovie(); if(!sharing()){ $('video').srcObject=null; host?pages.waiting():pages.lost() } counts(); if(!host)again();
}

// ---------- mic: open for both, each side sends its own voice
async function openMic(){
  try{ mic=await navigator.mediaDevices.getUserMedia({audio:{echoCancellation:true,noiseSuppression:true,autoGainControl:true}}); mic.getAudioTracks()[0].onended=()=>{mic=null;micLabel()} }catch(e){ mic=null }
  micLabel(); sendVoice();
}
function micLabel(){ const on=mic?.getAudioTracks()[0].enabled; all('.mic',b=>{ b.lastElementChild.textContent=!mic?'Turn on mic':on?'Mute mic':'Unmute mic'; b.setAttribute('aria-pressed',String(!on)) }) }
all('.mic',b=>b.onclick=()=>{ if(!mic)return openMic(); const t=mic.getAudioTracks()[0]; t.enabled=!t.enabled; micLabel() });
function sendVoice(){ if(!mic||!conn?.open||!inside)return; voiceCall?.close(); voiceCall=peer.call(conn.peer,mic,{metadata:{kind:'voice'}}) }

// ---------- screen: whoever is on a laptop can share
const stereo=sdp=>sdp.replace(/(a=fmtp:\d+ [^\r\n]*useinbandfec=1)/g,'$1;stereo=1;sprop-stereo=1;maxaveragebitrate=192000');
async function share(){
  if(app)return app.share();
  let s; try{ s=await navigator.mediaDevices.getDisplayMedia({video:{width:{max:1920},height:{max:1080},frameRate:{ideal:30,max:30}},
    audio:{echoCancellation:false,noiseSuppression:false,autoGainControl:false,restrictOwnAudio:true},systemAudio:'include',selfBrowserSurface:'exclude',surfaceSwitching:'include'}) }
  catch(e){ if(!sharing())$('sub').textContent='Nothing was shared. Pick the movie tab, turn on tab audio, then press Share.'; return }
  screen_?.getTracks().forEach(t=>{t.onended=null;t.stop()});
  screen_=s; const v=s.getVideoTracks()[0]; v.contentHint='motion'; v.onended=()=>stopShare();
  $('video').srcObject=s; $('video').muted=true; document.body.classList.add('sharing');
  $('sharingNow').textContent=s.getAudioTracks().length?'Sharing your screen':'Sharing with no movie sound. Use Change tab and turn on tab audio.';
  page('play'); sendScreen();
}
function sendScreen(){
  if(phoneOn){ if(conn?.open&&inside)app.offer(JSON.stringify(iceServers())); return }
  if(!screen_||!conn?.open||!inside)return; screenCall?.close();
  screenCall=peer.call(conn.peer,screen_,{metadata:{kind:'screen'},sdpTransform:stereo});
  const pc=screenCall.peerConnection;
  pc.addEventListener('connectionstatechange',async()=>{
    if(pc.connectionState!=='connected')return;
    const s=pc.getSenders().find(x=>x.track?.kind==='video'),p=s?.getParameters(); if(!p?.encodings?.length)return;
    p.encodings[0].maxBitrate=6e6; try{ await s.setParameters(p) }catch(e){}
  });
}
function stopShare(quiet){
  if(phoneOn){ phoneOn=false; document.body.classList.remove('phone'); app.stop() }
  screen_?.getTracks().forEach(t=>{t.onended=null;t.stop()}); screen_=null; screenCall?.close(); screenCall=null;
  $('video').srcObject=null; document.body.classList.remove('sharing'); if(quiet)return;
  if(conn?.open&&inside){ conn.send('stopped'); pages.together() } else host?pages.waiting():pages.lost();
}
function incoming(call){
  if(call.peer!==conn?.peer||!inside&&host)return call.close();
  const kind=call.metadata?.kind;
  if(kind==='voice'){ $('voice').onpause=()=>{ if($('voice').srcObject?.active)$('voice').play().catch(()=>{}) }; call.on('stream',s=>{ $('voice').srcObject=s; $('voice').play().catch(()=>{}) }); return call.answer() }
  if(kind!=='screen')return call.close();
  call.on('stream',s=>{ closeMovie(); show(s) });
  call.answer(undefined,{sdpTransform:stereo});
}
function show(s){
    const v=$('video'); if(v.srcObject===s)return; if(sharing())stopShare(true);
    v.srcObject=s; v.muted=false; v.volume=$('vol').value; page('play');
    v.play().catch(()=>page('tap',{bg:'break',title:'The movie is ready',go:['Play',()=>{page('play');v.play()},'playi']}));
}

// ---------- the Android app shares the phone's screen itself; this page only carries the set-up messages
const iceServers=()=>peer.options?.config?.iceServers||[];
window.movieRoom=e=>{
  if(e.t==='started'){
    closeMovie(); $('video').srcObject=null; phoneOn=true; document.body.classList.add('sharing','phone');
    $('sharingNow').textContent=e.sound?'Sharing your phone screen':'Sharing your phone screen, but this phone cannot share the movie’s sound';
    page('play'); sendScreen();
  }
  if(e.t==='denied'&&!phoneOn)$('sub').textContent='Nothing was shared. Tap Share screen, then allow it.';
  if(e.t==='stopped'&&phoneOn)stopShare();
  if((e.t==='offer'||e.t==='ice')&&phoneOn&&conn?.open&&inside)conn.send({phone:e});
};
function closeMovie(){ moviePc?.pc.close(); moviePc=null; iceQueue=[] }
async function phoneMessage(m){
  if(phoneOn)return app.signal(JSON.stringify(m));
  if(m.t==='offer'&&typeof m.sdp==='string'){
    closeMovie(); const n=m.n, pc=new RTCPeerConnection({iceServers:iceServers()}), me=moviePc={pc,n,set:false};
    pc.ontrack=e=>{ if(moviePc===me&&e.streams[0])show(e.streams[0]) };
    pc.onicecandidate=e=>{ if(e.candidate&&moviePc===me)conn?.send({phone:{t:'ice',n,c:e.candidate.toJSON()}}) };
    try{
      await pc.setRemoteDescription({type:'offer',sdp:m.sdp}); if(moviePc!==me)return;
      me.set=true; for(const c of iceQueue)pc.addIceCandidate(c).catch(()=>{}); iceQueue=[];
      const a=await pc.createAnswer(); a.sdp=stereo(a.sdp); await pc.setLocalDescription(a);
      if(moviePc===me)conn?.send({phone:{t:'answer',n,sdp:a.sdp}});
    }catch(e){ console.warn('Movie connection failed',e) }
  }
  if(m.t==='ice'&&moviePc?.n===m.n&&m.c)moviePc.set?moviePc.pc.addIceCandidate(m.c).catch(()=>{}):iceQueue.push(m.c);
}
$('change').onclick=share; $('stop').onclick=()=>stopShare();

// ---------- stickers and their sounds
const STICKERS=['Laugh','Cry','Scream','Love','Clap','Popcorn','Meow','Kiss','Hug','Sleepy cuddle'];
let actx,soundOn=true,lane=0;
function sound(){ actx??=new AudioContext(); actx.resume() }
function tone(c,type,t,d,f0,f1,g){
  const o=c.createOscillator(),v=c.createGain(); o.type=type;
  o.frequency.setValueAtTime(f0,t); o.frequency.exponentialRampToValueAtTime(f1,t+d);
  v.gain.setValueAtTime(.0001,t); v.gain.exponentialRampToValueAtTime(g,t+Math.min(.02,d/4)); v.gain.exponentialRampToValueAtTime(.0001,t+d);
  o.connect(v).connect(c.destination); o.start(t); o.stop(t+d+.02); return o;
}
function clap(c,t,g){
  const n=c.createBufferSource(),b=c.createBuffer(1,c.sampleRate*.09,c.sampleRate),x=b.getChannelData(0);
  for(let i=0;i<x.length;i++)x[i]=(Math.random()*2-1)*Math.exp(-i/(c.sampleRate*.016));
  const f=c.createBiquadFilter(),v=c.createGain(); f.type='bandpass';f.frequency.value=1100+Math.random()*700;f.Q.value=.9;v.gain.value=g;
  n.buffer=b; n.connect(f).connect(v).connect(c.destination); n.start(t);
}
function sfx(c,i){
  const t=c.currentTime+.02;
  if(i===0)for(let k=0;k<5;k++)tone(c,'triangle',t+k*.13,.11,620-k*45,430-k*35,.22);
  if(i===1)[[440,392],[392,330],[330,196]].forEach(([a,b],k)=>tone(c,'triangle',t+k*.28,k===2?.6:.26,a,b,.2));
  if(i===2){const o=tone(c,'sawtooth',t,.75,500,1500,.09),l=c.createOscillator(),g=c.createGain();l.frequency.value=17;g.gain.value=60;l.connect(g).connect(o.frequency);l.start(t);l.stop(t+.8)}
  if(i===3)[784,988,1319].forEach((f,k)=>tone(c,'sine',t+k*.11,.55,f,f,.16));
  if(i===4)for(let k=0;k<9;k++)clap(c,t+k*.1+Math.random()*.03,.5);
  if(i===6){tone(c,'triangle',t,.2,560,900,.2);tone(c,'triangle',t+.17,.42,900,430,.22)}
  if(i===7){tone(c,'sine',t,.12,420,300,.12);tone(c,'sine',t+.13,.07,700,2100,.26);tone(c,'sine',t+.24,.5,1319,1319,.1);tone(c,'sine',t+.32,.5,1568,1568,.1)}
  if(i===8)[392,494,587,784].forEach((f,k)=>tone(c,'triangle',t+k*.09,.9,f,f,.1));
  if(i===9)[659,587,523,392].forEach((f,k)=>tone(c,'sine',t+k*.24,.6,f,f*.985,.14));
  if(i===5)for(let k=0;k<8;k++){const f=300+Math.random()*350;tone(c,'sine',t+k*.08+Math.random()*.05,.06,f,f*2.4,.25)}
}
function react(i){
  if(!STICKERS[i]||$('float').children.length>30)return;
  const e=new Image(); e.src=`img/s${i}.webp`; e.alt=''; e.style.left=4+(lane=(lane+2)%5)*17+Math.random()*4+'%'; e.style.setProperty('--w',(Math.random()*80-40)+'px');
  $('float').append(e); setTimeout(()=>e.remove(),3400);
  const c=$('cats').firstElementChild; c.classList.remove('hop'); void c.offsetWidth; c.classList.add('hop');
  if(soundOn&&actx){ actx.resume(); sfx(actx,i) }
}
const send=i=>{ sound(); react(i); if(conn?.open&&inside)conn.send({react:i}) };
STICKERS.forEach((n,i)=>{ const b=document.createElement('button'); b.title=n; b.setAttribute('aria-label',n); b.innerHTML=`<img src="img/s${i}.webp" alt="">`; b.onclick=()=>send(i); $('bar').append(b) });
$('cats').onclick=()=>send(6);
$('snd').onclick=()=>{ soundOn=!soundOn; $('snd').textContent='Sticker sound '+(soundOn?'on':'off'); $('snd').setAttribute('aria-pressed',String(!soundOn)) };

// ---------- buttons, full screen, staying awake
const send_=!!app||touch&&navigator.share; if(send_)all('.copy b',e=>e.textContent='Send link');
all('.copy',b=>b.onclick=async()=>{
  if(app)return app.sendLink('Movie date! Open our room: '+roomLink);
  if(send_)return navigator.share({title:'Movie Room',text:'Movie date! Open our room:',url:roomLink}).catch(()=>{});
  try{ await navigator.clipboard.writeText(roomLink) }catch(e){ const t=document.createElement('textarea'); t.value=roomLink; document.body.append(t); t.select(); document.execCommand('copy'); t.remove() }
  b.lastElementChild.textContent='Copied'; setTimeout(()=>b.lastElementChild.textContent='Copy link',1500);
});
$('vol').oninput=e=>{ $('video').volume=e.target.value }; $('voiceVol').oninput=e=>{ $('voice').volume=e.target.value };
{ const v=document.createElement('video'); v.volume=.5; if(v.volume!==.5)document.body.classList.add('novol') }
const canFull=!!document.documentElement.requestFullscreen;
async function sideways(){ if(app)return app.sideways(); if(!touch||!canFull)return; try{ await document.documentElement.requestFullscreen(); await window.screen.orientation.lock('landscape') }catch(e){} }
$('full').onclick=()=>{ if(app)return app.sideways(); if(document.fullscreenElement)return document.exitFullscreen(); if(!canFull)return $('video').webkitEnterFullscreen?.(); touch?sideways():$('screen').requestFullscreen() };
document.addEventListener('fullscreenchange',()=>{ if(document.fullscreenElement===$('screen')){ $('screen').append($('bar')); wake() } else if($('bar').parentElement!==$('play'))$('tv').after($('bar')) });
let sleepT; const wake=()=>{ $('screen').classList.add('awake'); clearTimeout(sleepT); sleepT=setTimeout(()=>$('screen').classList.remove('awake'),2500) };
for(const e of ['pointermove','pointerdown'])$('screen').addEventListener(e,wake);
let awake; const stayOn=async()=>{ if(document.visibilityState==='visible'&&peer&&(!awake||awake.released))try{ awake=await navigator.wakeLock?.request('screen') }catch(e){} };
document.addEventListener('visibilitychange',stayOn); document.addEventListener('click',stayOn);
addEventListener('pagehide',()=>peer?.destroy()); addEventListener('hashchange',()=>location.reload());

{ const g='#ffd27a',heart='M0 9C-15-1-9-12-3-10Q0-9 0-5Q0-9 3-10C9-12 15-1 0 9z',star='M0-12L3.6-4.4 12-3.4 5.8 2.4 7.4 10.8 0 6.6-7.4 10.8-5.8 2.4-12-3.4-3.6-4.4z';
  const bow=x=>`<g transform="translate(${x} 16)"><path d="M0 0C-16-16-20 2 0 0C16-16 20 2 0 0M0 0Q-5 10-11 16M0 0Q5 10 10 16"/></g>`;
  $('garland').innerHTML=`<g fill="none" stroke="${g}" stroke-width="2.2" stroke-linecap="round"><path d="M20 16Q210 92 400 16"/>${bow(20)}${bow(400)}</g>`+[[70,36],[140,51],[210,55],[280,51],[350,36]].map(([x,y],i)=>`<path d="M${x} ${y-3}v10" stroke="${g}" stroke-width="2"/><path transform="translate(${x} ${y+16}) scale(1.1)" d="${i%2?star:heart}" fill="#f3c56c"/>`).join('') }
if(app)document.body.classList.add('inapp');
if(!window.isSecureContext||!navigator.mediaDevices)page('start',{bg:'start',title:'Movie Room',sub:'This page needs to be online at an https link before it can use your screen and mic.'});
else host?pages.start():pages.invite();
