package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 1.0.76 — 코드 기반 3D·영상 렌더링·물리 시뮬레이션 모듈과 AI 코딩 스튜디오 도구 (스킬 #25~#48 · #81~#90).
 *  - [modules] : 검증된 실행 HTML/JS 템플릿 (Three.js 영상 녹화 · Verlet 천 · 물리 · 파티클 · 궤도 · 파동 · 분자 ·
 *    절차적 지형 · 관절 캐릭터 · 오디오 비주얼라이저 · 셰이더 · 프랙탈 · 신디사이저 · 이미지 편집 · 슬라이드 · 뽀모도로 · 습관)
 *  - 순수 Kotlin 도구: Regex 설명기 · JSON 정리/복구 · SQL 인젝션 점검 · cURL→fetch · diff · Big-O · 대비 계산 ·
 *    색맹 변환 · HTML 번들러 · 스택트레이스 진단 · 팔레트 · 단위 변환 · 화학식 밸런싱/몰 계산 · QR · SRT/VTT · 인쇄 HTML
 */
object CodingModules {

    data class Module(val id: String, val name: String, val summary: String, val source: String)

    // ─────────────────────────── 3D · 영상 · 물리 템플릿 ───────────────────────────

    /** #25 — Three.js 3D 씬을 canvas.captureStream + MediaRecorder 로 WebM 녹화·저장 */
    val THREE_VIDEO_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>
body{margin:0;background:#05060a;color:#e5f6ff;font-family:sans-serif;overflow:hidden}
#ui{position:fixed;left:12px;bottom:12px;display:flex;gap:8px;align-items:center;z-index:5}
button{padding:10px 16px;border-radius:10px;border:1px solid #22d3ee66;background:#0e1726cc;color:#67e8f9;font-size:14px}
video{position:fixed;right:12px;bottom:12px;width:220px;border-radius:10px;border:1px solid #22d3ee55;z-index:5}
</style></head><body>
<div id="ui"><button id="rec">● 녹화 시작</button><button id="save" disabled>⬇ WebM 저장</button><span id="st">대기</span></div>
<video id="pv" muted playsinline></video>
<script type="importmap">{"imports":{"three":"https://unpkg.com/three@0.160.0/build/three.module.js"}}</script>
<script type="module">
import * as THREE from 'three';
const renderer = new THREE.WebGLRenderer({antialias:true});
renderer.setSize(innerWidth, innerHeight); renderer.setPixelRatio(1); document.body.appendChild(renderer.domElement);
const scene = new THREE.Scene(); scene.background = new THREE.Color(0x05060a); scene.fog = new THREE.FogExp2(0x05060a, 0.035);
const camera = new THREE.PerspectiveCamera(55, innerWidth/innerHeight, 0.1, 200); camera.position.set(0, 12, 26);
scene.add(new THREE.HemisphereLight(0x88ccff, 0x101018, 1.2));
const dir = new THREE.DirectionalLight(0x22d3ee, 2.2); dir.position.set(10, 20, 10); scene.add(dir);
const core = new THREE.Mesh(new THREE.TorusKnotGeometry(6, 1.8, 180, 32), new THREE.MeshStandardMaterial({color:0x22d3ee, metalness:0.7, roughness:0.2, emissive:0x0a3a44}));
scene.add(core);
const grid = new THREE.GridHelper(80, 40, 0x22d3ee, 0x143244); grid.position.y = -9; scene.add(grid);
const stars = new THREE.BufferGeometry(); const pos = new Float32Array(1500*3);
for (let i=0;i<1500;i++){ pos[i*3]=(Math.random()-0.5)*90; pos[i*3+1]=(Math.random()-0.5)*60; pos[i*3+2]=(Math.random()-0.5)*90; }
stars.setAttribute('position', new THREE.BufferAttribute(pos,3));
const pts = new THREE.Points(stars, new THREE.PointsMaterial({color:0x9be8ff, size:0.35})); scene.add(pts);
const canvas = renderer.domElement;
const stream = canvas.captureStream(60);
let recorder = null, chunks = [], lastUrl = '';
const recBtn = document.getElementById('rec'), saveBtn = document.getElementById('save'), st = document.getElementById('st'), pv = document.getElementById('pv');
recBtn.onclick = () => {
  if (recorder && recorder.state === 'recording') { recorder.stop(); recBtn.textContent='● 녹화 시작'; st.textContent='저장 중…'; return; }
  chunks = []; const mime = MediaRecorder.isTypeSupported('video/webm;codecs=vp9') ? 'video/webm;codecs=vp9' : 'video/webm';
  recorder = new MediaRecorder(stream, {mimeType:mime, videoBitsPerSecond: 8_000_000});
  recorder.ondataavailable = e => { if (e.data.size) chunks.push(e.data); };
  recorder.onstop = () => { const blob = new Blob(chunks,{type:'video/webm'}); if (lastUrl) URL.revokeObjectURL(lastUrl); lastUrl = URL.createObjectURL(blob); pv.src = lastUrl; saveBtn.disabled = false; st.textContent='완료 ' + (blob.size/1024).toFixed(0) + 'KB'; };
  recorder.start(100); recBtn.textContent='■ 정지'; st.textContent='녹화 중…';
};
saveBtn.onclick = () => { if (!lastUrl) return; const a = document.createElement('a'); a.href = lastUrl; a.download = 'nox-3d-scene.webm'; a.click(); };
let t = 0;
function loop(){ requestAnimationFrame(loop); t += 0.016; core.rotation.x = t*0.6; core.rotation.y = t*0.9; pts.rotation.y = t*0.05; camera.position.x = Math.sin(t*0.3)*4; camera.lookAt(0,0,0); renderer.render(scene, camera); }
loop();
</script></body></html>
"""

    /** #26 — Verlet Cloth: 핀 고정 · 바람 · 중력 · 마우스 드래그 · 찢어짐 */
    val CLOTH_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#0a0d16;overflow:hidden}canvas{display:block}input{position:fixed;top:12px;z-index:2}</style></head><body>
<input id="wind" type="range" min="-3" max="3" step="0.05" value="0" style="left:12px">
<input id="tear" type="range" min="0" max="1" step="1" value="0" style="left:180px;width:40px">
<canvas id="c"></canvas>
<script>
const c = document.getElementById('c'), x = c.getContext('2d'); let W = c.width = innerWidth, H = c.height = innerHeight;
const COLS = 48, ROWS = 30, SP = Math.min(W*0.75/COLS, 16), OX = (W-COLS*SP)/2, OY = 60;
const pts = [], cons = []; let tearing = false, drag = null;
for (let y=0;y<=ROWS;y++) for (let i=0;i<=COLS;i++) pts.push({x:OX+i*SP, y:OY+y*SP, px:OX+i*SP, py:OY+y*SP, pin:y===0});
function link(a,b){ cons.push({a,b,rest:Math.hypot(pts[a].x-pts[b].x, pts[a].y-pts[b].y), on:true}); }
for (let y=0;y<=ROWS;y++) for (let i=0;i<=COLS;i++){ const k=y*(COLS+1)+i; if(i<COLS) link(k,k+1); if(y<ROWS) link(k,k+COLS+1); }
let mx=-999,my=-999;
addEventListener('mousemove', e=>{ mx=e.clientX; my=e.clientY; if(drag){ pts[drag].x=e.clientX; pts[drag].y=e.clientY; pts[drag].px=e.clientX; pts[drag].py=e.clientY; } });
addEventListener('mousedown', e=>{ for(let i=0;i<pts.length;i++){ if(Math.hypot(pts[i].x-e.clientX, pts[i].y-e.clientY) < SP*1.2){ drag=i; break; } } });
addEventListener('mouseup', ()=> drag=null);
addEventListener('contextmenu', e=>{ e.preventDefault(); for(const k of cons){ const a=pts[k.a], b=pts[k.b]; if(Math.hypot((a.x+b.x)/2-e.clientX,(a.y+b.y)/2-e.clientY)<40) k.on=false; } });
function step(){
  const wind = +document.getElementById('wind').value;
  for(const p of pts){ if(p.pin || p===pts[drag]) continue; const vx=(p.x-p.px)*0.985, vy=(p.y-p.py)*0.985; p.px=p.x; p.py=p.y; p.x+=vx+wind; p.y+=vy+0.32; if(p.y>H-4){p.y=H-4;p.py=p.y;} }
  for(let it=0;it<6;it++) for(const k of cons){ if(!k.on) continue; const a=pts[k.a], b=pts[k.b]; const dx=b.x-a.x, dy=b.y-a.y, d=Math.hypot(dx,dy)||1; const diff=(d-k.rest)/d*0.5; if(!a.pin){a.x+=dx*diff;a.y+=dy*diff;} if(!b.pin){b.x-=dx*diff;b.y-=dy*diff;} }
}
function draw(){ x.fillStyle='#0a0d16'; x.fillRect(0,0,W,H); x.strokeStyle='#22d3ee'; x.lineWidth=1; x.beginPath(); for(const k of cons){ if(!k.on) continue; const a=pts[k.a], b=pts[k.b]; x.moveTo(a.x,a.y); x.lineTo(b.x,b.y); } x.stroke();
  for(const p of pts) if(Math.hypot(p.x-mx,p.y-my)<30 && !p.pin){ x.fillStyle='#f472b6'; x.fillRect(p.x-1.5,p.y-1.5,3,3); } }
function loop(){ step(); draw(); requestAnimationFrame(loop); } loop();
</script></body></html>
"""

    /** #27 — 강체·구슬 물리 (중력·충돌·반발·마찰·마우스 드래그) */
    val PHYSICS_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#080b12;overflow:hidden}</style></head><body>
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight;
const balls=[]; for(let i=0;i<28;i++) balls.push({x:Math.random()*W, y:Math.random()*H*0.6, vx:(Math.random()-0.5)*6, vy:Math.random()*2, r:10+Math.random()*22, m:0, c:'hsl('+(180+Math.random()*80)+',90%,60%)'});
for(const b of balls) b.m = b.r*b.r;
let drag=null, mouse={x:0,y:0};
addEventListener('mousedown',e=>{ mouse={x:e.clientX,y:e.clientY}; for(const b of balls) if(Math.hypot(b.x-mouse.x,b.y-mouse.y)<b.r){drag=b;break;} });
addEventListener('mousemove',e=>{ mouse={x:e.clientX,y:e.clientY}; if(drag){drag.x=mouse.x;drag.y=mouse.y;drag.vx=0;drag.vy=0;} });
addEventListener('mouseup',()=>drag=null);
function step(){ const e=0.82;
  for(const b of balls){ if(b===drag) continue; b.vy+=0.45; b.vx*=0.996; b.vy*=0.996; b.x+=b.vx; b.y+=b.vy;
    if(b.y+b.r>H){ b.y=H-b.r; b.vy*=-e; b.vx*=0.98; } if(b.x-b.r<0){b.x=b.r;b.vx*=-e;} if(b.x+b.r>W){b.x=W-b.r;b.vx*=-e;} }
  for(let i=0;i<balls.length;i++) for(let j=i+1;j<balls.length;j++){ const a=balls[i], b=balls[j]; const dx=b.x-a.x, dy=b.y-a.y, d=Math.hypot(dx,dy)||1; if(d<a.r+b.r){ const nx=dx/d, ny=dy/d, ov=(a.r+b.r-d)*0.5; a.x-=nx*ov; a.y-=ny*ov; b.x+=nx*ov; b.y+=ny*ov; const rv=(b.vx-a.vx)*nx+(b.vy-a.vy)*ny; if(rv<0){ const imp=-(1+e)*rv/(1/a.m+1/b.m); a.vx-=imp*nx/a.m; a.vy-=imp*ny/a.m; b.vx+=imp*nx/b.m; b.vy+=imp*ny/b.m; } } } }
function draw(){ g.fillStyle='#080b12'; g.fillRect(0,0,W,H); for(const b of balls){ g.beginPath(); g.arc(b.x,b.y,b.r,0,6.2832); g.fillStyle=b.c; g.fill(); g.strokeStyle='#ffffff44'; g.stroke(); } }
function loop(){ step(); draw(); requestAnimationFrame(loop); } loop();
</script></body></html>
"""

    /** #28 — 파티클 시뮬레이션 (불·연기·은하수) */
    val PARTICLES_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#04050a;overflow:hidden}input{position:fixed;top:12px;left:12px;z-index:2}</style></head><body>
<input id="mode" type="range" min="0" max="2" step="1" value="0" title="0 불 1 연기 2 은하수">
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight;
const N=4000, ps=[]; for(let i=0;i<N;i++) ps.push({x:W/2+(Math.random()-0.5)*80, y:H-40, vx:0, vy:0, life:Math.random()*100, s:1+Math.random()*3, a:Math.random()*6.28});
function step(){ const mode=+document.getElementById('mode').value; g.fillStyle = mode===1?'rgba(4,5,10,0.12)':'rgba(4,5,10,0.25)'; g.fillRect(0,0,W,H); g.globalCompositeOperation='lighter';
  for(const p of ps){ p.life++; if(mode===0){ p.vx+=(Math.random()-0.5)*0.6; p.vy-=0.15+Math.random()*0.3; p.x+=p.vx; p.y+=p.vy; if(p.life>60||p.y<0){p.x=W/2+(Math.random()-0.5)*120;p.y=H-10;p.vx=0;p.vy=-1-Math.random()*2;p.life=0;} const t=p.life/60; g.fillStyle='rgba('+(255)+','+((200*(1-t))|0)+','+((80*(1-t))|0)+','+(0.8*(1-t))+')'; g.beginPath(); g.arc(p.x,p.y,p.s*(1-t*0.6),0,6.28); g.fill(); }
    else if(mode===1){ p.x+=Math.sin(p.life*0.02+p.a)*0.5; p.y-=0.4; if(p.life>140||p.y<0){p.x=W/2+(Math.random()-0.5)*100;p.y=H;p.life=0;} g.fillStyle='rgba(180,190,210,'+(0.10*(1-p.life/140))+')'; g.beginPath(); g.arc(p.x,p.y,p.s*3,0,6.28); g.fill(); }
    else { if(p.life>200){ p.life=0; p.x=W/2+(Math.random()-0.5)*W; p.y=H/2+(Math.random()-0.5)*H; p.a=Math.atan2(p.y-H/2,p.x-W/2); } const r=Math.hypot(p.x-W/2,p.y-H/2); p.a+=0.01/(1+r/200); p.x=W/2+Math.cos(p.a)*r; p.y=H/2+Math.sin(p.a)*r*0.6; const h=(r/6)%360; g.fillStyle='hsla('+h+',90%,70%,0.35)'; g.fillRect(p.x,p.y,1.5,1.5); } }
  g.globalCompositeOperation='source-over'; requestAnimationFrame(step); } step();
</script></body></html>
"""

    /** #29 — 행성 궤도·중력 시뮬레이터 */
    val ORBIT_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#02030a;overflow:hidden}</style></head><body>
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight;
const GM=900, cx=W/2, cy=H/2; const planets=[{d:70,c:'#9ca3af',r:3},{d:120,c:'#f59e0b',r:6},{d:180,c:'#38bdf8',r:7},{d:250,c:'#ef4444',r:5},{d:340,c:'#a78bfa',r:11}];
const ps=planets.map((p,i)=>{ const r=p.d, v=Math.sqrt(GM/r); return {...p, x:cx+r, y:cy, vx:0, vy:v*(i%2?-1:1), tr:[]}; });
let t=0; function step(){ g.fillStyle='rgba(2,3,10,0.25)'; g.fillRect(0,0,W,H); t+=0.016;
  for(const p of ps){ const dx=cx-p.x, dy=cy-p.y, d2=dx*dx+dy*dy, d=Math.sqrt(d2)||1; const a=GM/d2; p.vx+=a*dx/d*0.016*8; p.vy+=a*dy/d*0.016*8; p.x+=p.vx*0.016*8; p.y+=p.vy*0.016*8; p.tr.push([p.x,p.y]); if(p.tr.length>240) p.tr.shift(); }
  g.fillStyle='#fde68a'; g.beginPath(); g.arc(cx,cy,18,0,6.28); g.fill(); g.shadowColor='#fde68a'; g.shadowBlur=30; g.fill(); g.shadowBlur=0;
  for(const p of ps){ g.strokeStyle=p.c+'66'; g.beginPath(); p.tr.forEach((q,i)=> i?g.lineTo(q[0],q[1]):g.moveTo(q[0],q[1])); g.stroke(); g.fillStyle=p.c; g.beginPath(); g.arc(p.x,p.y,p.r,0,6.28); g.fill(); }
  requestAnimationFrame(step); } step();
</script></body></html>
"""

    /** #30 — 파동·간섭·광학 시뮬레이터 (이중슬릿) */
    val WAVE_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#05060c;overflow:hidden}input{position:fixed;top:10px;z-index:2}</style></head><body>
<input id="lam" type="range" min="8" max="40" step="1" value="18" style="left:12px">
<input id="gap" type="range" min="30" max="160" step="2" value="80" style="left:180px">
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight;
function render(){ const lam=+document.getElementById('lam').value, gap=+document.getElementById('gap').value; const img=g.createImageData(W,H); const d=img.data;
  const s1={x:180,y:H/2-gap/2}, s2={x:180,y:H/2+gap/2};
  for(let y=0;y<H;y+=1) for(let x=0;x<W;x+=1){ if(x<180) continue; const r1=Math.hypot(x-s1.x,y-s1.y), r2=Math.hypot(x-s2.x,y-s2.y); const v=(Math.cos(r1/lam*6.283)+Math.cos(r2/lam*6.283))*0.25+0.5; const i=(y*W+x)*4; d[i]=v*80; d[i+1]=v*200; d[i+2]=v*255; d[i+3]=255; }
  g.putImageData(img,0,0); g.fillStyle='#0a0d18'; g.fillRect(0,0,180,H); g.fillStyle='#22d3ee'; g.fillRect(178,H/2-gap/2,4,4); g.fillRect(178,H/2+gap/2,4,4);
  requestAnimationFrame(render); } document.getElementById('lam').oninput=()=>{}; render();
</script></body></html>
"""

    /** #31 — 분자/결정 3D 뷰어 */
    val MOLECULE_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#060810;overflow:hidden}</style></head><body>
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight, ang=0, drag=false, lx=0;
const atoms=[{e:'O',x:0,y:0,z:0,r:34,c:'#ef4444'},{e:'H',x:0.95,y:0.4,z:0.2,r:20,c:'#e5e7eb'},{e:'H',x:-0.95,y:0.4,z:-0.2,r:20,c:'#e5e7eb'}];
const bonds=[[0,1],[0,2]];
addEventListener('mousedown',e=>{drag=true;lx=e.clientX;}); addEventListener('mouseup',()=>drag=false); addEventListener('mousemove',e=>{ if(drag){ang+=(e.clientX-lx)*0.01;lx=e.clientX;} });
function proj(a){ const ca=Math.cos(ang), sa=Math.sin(ang); const X=a.x*ca - a.z*sa, Z=a.x*sa + a.z*ca; const s=1/(1+Z*0.25); return {x:W/2+X*180*s, y:H/2-a.y*180*s, z:Z, s}; }
function draw(){ g.fillStyle='#060810'; g.fillRect(0,0,W,H); const list=atoms.map((a,i)=>({a,i,p:proj(a)})).sort((u,v)=>u.p.z-v.p.z);
  for(const b of bonds){ const p1=proj(atoms[b[0]]), p2=proj(atoms[b[1]]); g.strokeStyle='#94a3b8'; g.lineWidth=8; g.beginPath(); g.moveTo(p1.x,p1.y); g.lineTo(p2.x,p2.y); g.stroke(); }
  for(const {a,p} of list){ const gr=g.createRadialGradient(p.x-p.s*8,p.y-p.s*8,2,p.x,p.y,a.r*p.s); gr.addColorStop(0,'#ffffff'); gr.addColorStop(0.3,a.c); gr.addColorStop(1,'#000000'); g.fillStyle=gr; g.beginPath(); g.arc(p.x,p.y,a.r*p.s,0,6.28); g.fill(); g.fillStyle='#fff'; g.font='12px sans-serif'; g.fillText(a.e,p.x-4,p.y+4); }
  requestAnimationFrame(draw); } draw();
</script></body></html>
"""

    /** #32 — 절차적 3D 지형 (값 노이즈 높이맵 + 물 + 나무) */
    val TERRAIN_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#07101a;overflow:hidden}</style></head><body>
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight, seed=42, cam=0;
function rnd(x,y,s){ let n=Math.sin(x*127.1+y*311.7+s*74.7)*43758.5453; return n-Math.floor(n); }
function noise(x,y,s){ const xi=Math.floor(x), yi=Math.floor(y), xf=x-xi, yf=y-yi; const u=xf*xf*(3-2*xf), v=yf*yf*(3-2*yf); const a=rnd(xi,yi,s), b=rnd(xi+1,yi,s), c2=rnd(xi,yi+1,s), d=rnd(xi+1,yi+1,s); return a+(b-a)*u+(c2-a)*v+(a-b-c2+d)*u*v; }
function height(x,z){ let h=0, amp=1, fr=0.06; for(let o=0;o<4;o++){ h+=noise(x*fr,z*fr,seed+o)*amp; amp*=0.5; fr*=2.1; } return h; }
function draw(){ g.fillStyle='#7dd3fc'; g.fillRect(0,0,W,H); g.fillStyle='rgba(255,255,255,0.15)'; g.beginPath(); g.arc(W*0.8,H*0.15,40,0,6.28); g.fill();
  const N=70, step=14; for(let z=0;z<N;z++) for(let x=0;x<N;x++){ const h=height(x,z), sx=W/2+(x-N/2)*step + (z-N/2)*step*0.35, sy=H*0.62+(z-N/2)*step*0.55 - h*150; const col = h<0.32?'#1d4ed8':h<0.42?'#facc15':h<0.6?'#16a34a':'#e5e7eb'; g.fillStyle=col; g.fillRect(sx, sy, step+1, step+1); if(h>=0.42&&h<0.62&&rnd(x,z,seed)>0.93){ g.fillStyle='#14532d'; g.fillRect(sx+5,sy-12,4,12); } }
  cam+=0.002; seed += Math.sin(cam)*0.02; requestAnimationFrame(draw); }
addEventListener('click',()=>{seed=Math.floor(Math.random()*999);}); draw();
</script></body></html>
"""

    /** #33 — 관절 캐릭터/로봇 애니메이션 (키프레임 보간) */
    val CHARACTER_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#0b1020;overflow:hidden}input{position:fixed;top:12px;left:12px;z-index:2}</style></head><body>
<input id="walk" type="range" min="0" max="1" step="0.01" value="1">
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight, t=0;
const keys=[{hip:0,knee:0,arm:0},{hip:0.5,knee:-0.7,arm:0.6},{hip:0,knee:0,arm:0},{hip:-0.5,knee:-0.15,arm:-0.6},{hip:0,knee:0,arm:0}];
function sample(p){ const f=(t%1)*4, i=Math.floor(f), u=f-i, a=keys[i%4], b=keys[(i+1)%4]; const e=u*u*(3-2*u); return {hip:a.hip+(b.hip-a.hip)*e, knee:a.knee+(b.knee-a.knee)*e, arm:a.arm+(b.arm-a.arm)*e}; }
function limb(x,y,a1,a2,l1,l2){ const x1=x+Math.sin(a1)*l1, y1=y+Math.cos(a1)*l1; const x2=x1+Math.sin(a1+a2)*l2, y2=y1+Math.cos(a1+a2)*l2; g.beginPath(); g.moveTo(x,y); g.lineTo(x1,y1); g.lineTo(x2,y2); g.stroke(); }
function draw(){ g.fillStyle='#0b1020'; g.fillRect(0,0,W,H); g.strokeStyle='#22d3ee'; g.lineWidth=10; g.lineCap='round'; const k=sample(), cx=W/2, cy=H*0.42;
  limb(cx,cy,k.hip,0,90,90); limb(cx,cy,-k.hip,k.knee,90,90); limb(cx,cy+10,k.arm,0.4,70,70); limb(cx,cy+10,-k.arm,0.4,70,70);
  g.fillStyle='#22d3ee'; g.beginPath(); g.arc(cx,cy,32,0,6.28); g.fill(); g.fillStyle='#0b1020'; g.beginPath(); g.arc(cx-10,cy-4,5,0,6.28); g.arc(cx+10,cy-4,5,0,6.28); g.fill();
  t += 0.012*(+document.getElementById('walk').value); requestAnimationFrame(draw); } draw();
</script></body></html>
"""

    /** #34 — 오디오 비주얼라이저 (Web Audio FFT) */
    val AUDIO_VISUALIZER_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#04060c;overflow:hidden}button{position:fixed;top:12px;left:12px;z-index:3;padding:10px 16px}</style></head><body>
<button id="go">🎤 마이크 켜기</button><canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight, an=null;
document.getElementById('go').onclick = async () => { const st=await navigator.mediaDevices.getUserMedia({audio:true}); const ac=new (window.AudioContext||window.webkitAudioContext)(); const src=ac.createMediaStreamSource(st); an=ac.createAnalyser(); an.fftSize=2048; src.connect(an); };
function draw(){ g.fillStyle='rgba(4,6,12,0.3)'; g.fillRect(0,0,W,H); if(an){ const d=new Uint8Array(an.frequencyBinCount); an.getByteFrequencyData(d); const bw=W/d.length; g.fillStyle='#22d3ee'; for(let i=0;i<d.length;i++){ const h=d[i]/255*H*0.8; g.fillRect(i*bw, H-h, bw-1, h); } g.strokeStyle='#f472b6'; g.lineWidth=2; g.beginPath(); for(let i=0;i<d.length;i++){ const h=d[i]/255*H*0.8; const y=H-h; i?g.lineTo(i*bw,y):g.moveTo(i*bw,y); } g.stroke(); }
  requestAnimationFrame(draw); } draw();
</script></body></html>
"""

    /** #35 — 카메라 셰이더/포스트프로세싱 필터 */
    val SHADER_POST_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#000;overflow:hidden}canvas{position:absolute;left:0;top:0}</style></head><body>
<video id="v" autoplay playsinline style="display:none"></video><canvas id="c"></canvas>
<script>
const v=document.getElementById('v'), c=document.getElementById('c'), g=c.getContext('2d'); let W=c.width=innerWidth, H=c.height=innerHeight; const tmp=document.createElement('canvas'), tg=tmp.getContext('2d'); tmp.width=W; tmp.height=H;
navigator.mediaDevices.getUserMedia({video:true}).then(s=>{ v.srcObject=s; });
function draw(){ g.drawImage(v,0,0,W,H); tg.filter='blur(8px) brightness(1.4)'; tg.drawImage(v,0,0,W,H); tg.filter='none'; g.globalCompositeOperation='lighter'; g.globalAlpha=0.55; g.drawImage(tmp,0,0); g.globalAlpha=1; g.globalCompositeOperation='source-over'; requestAnimationFrame(draw); } draw();
</script></body></html>
"""

    /** #36 — WebGL 프랙탈 (만델브로트) */
    val FRACTAL_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;background:#000;overflow:hidden}canvas{display:block}</style></head><body>
<canvas id="c"></canvas>
<script>
const c=document.getElementById('c'); c.width=innerWidth; c.height=innerHeight; const gl=c.getContext('webgl'); let cx=-0.6, cy=0, zoom=2.6;
const vs='attribute vec2 p;void main(){gl_Position=vec4(p,0.,1.);}';
const fs='precision highp float;uniform vec2 r;uniform float cx,cy,zoom;void main(){vec2 z=(gl_FragCoord.xy/r-0.5)*vec2(r.x/r.y,1.)*zoom+vec2(cx,cy);vec2 k=vec2(0.);int i=0;for(int n=0;n<300;n++){if(dot(k,k)>4.)break;k=vec2(k.x*k.x-k.y*k.y,k.x*k.y*2.)+z;i=n;}float t=float(i)/300.;gl_FragColor=vec4(t*t*0.8+0.1,t*0.55,sin(t*12.0)*0.5+0.5,1.);}';
function sh(t,s){const x=gl.createShader(t);gl.shaderSource(x,s);gl.compileShader(x);return x;} const pr=gl.createProgram(); gl.attachShader(pr,sh(gl.VERTEX_SHADER,vs)); gl.attachShader(pr,sh(gl.FRAGMENT_SHADER,fs)); gl.linkProgram(pr); gl.useProgram(pr);
const b=gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER,b); gl.bufferData(gl.ARRAY_BUFFER,new Float32Array([-1,-1,1,-1,-1,1,1,1]),gl.STATIC_DRAW); const loc=gl.getAttribLocation(pr,'p'); gl.enableVertexAttribArray(loc); gl.vertexAttribPointer(loc,2,gl.FLOAT,false,0,0);
gl.uniform2f(gl.getUniformLocation(pr,'r'),c.width,c.height);
function draw(){ gl.uniform1f(gl.getUniformLocation(pr,'cx'),cx); gl.uniform1f(gl.getUniformLocation(pr,'cy'),cy); gl.uniform1f(gl.getUniformLocation(pr,'zoom'),zoom); gl.drawArrays(gl.TRIANGLE_STRIP,0,4); requestAnimationFrame(draw); }
addEventListener('wheel',e=>{ zoom*=e.deltaY>0?1.12:0.89; }); addEventListener('mousemove',e=>{ if(e.buttons){ cx+=(e.movementX/c.width)*zoom*0.5; cy-=(e.movementY/c.height)*zoom*0.5; } }); draw();
</script></body></html>
"""

    /** #81 — Web Audio 신디사이저 · 효과음 */
    val AUDIO_SYNTH_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;padding:24px;background:#0a0d16;color:#e2e8f0;font-family:sans-serif;display:flex;flex-wrap:wrap;gap:12px}button{padding:18px 22px;border-radius:12px;border:1px solid #22d3ee55;background:#111a2b;color:#67e8f9;font-size:16px}</style></head><body>
<button data-f="440">🎵 A4</button><button data-f="523">🎵 C5</button><button data-f="659">🎵 E5</button><button id="btn">🔔 버튼음</button><button id="alarm">⏰ 알림음</button><button id="bgm">🎹 BGM 토글</button>
<script>
let ac=null, bgmTimer=null; function ctx(){ if(!ac) ac=new (window.AudioContext||window.webkitAudioContext)(); return ac; }
function tone(f,dur,type,vol){ const a=ctx(), o=a.createOscillator(), g=a.createGain(); o.type=type||'sine'; o.frequency.value=f; g.gain.setValueAtTime(vol||0.2,a.currentTime); g.gain.exponentialRampToValueAtTime(0.001,a.currentTime+dur); o.connect(g); g.connect(a.destination); o.start(); o.stop(a.currentTime+dur); }
document.querySelectorAll('[data-f]').forEach(b=>b.onclick=()=>tone(+b.dataset.f,0.5,'sine',0.25));
document.getElementById('btn').onclick=()=>{tone(880,0.12,'triangle',0.2); setTimeout(()=>tone(1320,0.2,'sine',0.2),80);};
document.getElementById('alarm').onclick=()=>{ for(let i=0;i<4;i++) setTimeout(()=>tone(1046,0.18,'square',0.15),i*220); };
document.getElementById('bgm').onclick=()=>{ if(bgmTimer){clearInterval(bgmTimer);bgmTimer=null;return;} const notes=[261,329,392,523,392,329]; let i=0; bgmTimer=setInterval(()=>tone(notes[i++%notes.length],0.35,'sine',0.12),300); };
</script></body></html>
"""

    /** #83 — 이미지 비율/리사이즈/크롭 미리보기 */
    val IMAGE_EDITOR_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;padding:16px;background:#0a0d16;color:#e2e8f0;font-family:sans-serif}input,button,select{margin:4px}</style></head><body>
<input id="f" type="file" accept="image/*"><br><label>너비 <input id="w" type="number" value="512" style="width:80px"></label><label>높이 <input id="h" type="number" value="0" style="width:80px"></label>
<label>비율유지 <input id="keep" type="checkbox" checked></label><select id="type"><option>image/png</option><option>image/jpeg</option><option>image/webp</option></select>
<button id="dl">⬇ 다운로드</button><br><canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'); let img=null;
document.getElementById('f').onchange=e=>{ const r=new FileReader(); r.onload=()=>{ img=new Image(); img.onload=()=>render(); img.src=r.result; }; r.readAsDataURL(e.target.files[0]); };
['w','h','keep'].forEach(id=>document.getElementById(id).oninput=render);
function render(){ if(!img) return; let w=+document.getElementById('w').value||img.width, h=+document.getElementById('h').value||0; if(document.getElementById('keep').checked||!h) h=Math.round(w*img.height/img.width); c.width=w; c.height=h; g.drawImage(img,0,0,w,h); }
document.getElementById('dl').onclick=()=>{ c.toBlob(b=>{ const a=document.createElement('a'); a.href=URL.createObjectURL(b); a.download='edited.'+document.getElementById('type').value.split('/')[1]; a.click(); }, document.getElementById('type').value); };
</script></body></html>
"""

    /** #71 — HTML 슬라이드 프레젠테이션 */
    val SLIDES_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>
body{margin:0;background:#05060a;color:#e2e8f0;font-family:sans-serif;overflow:hidden}
.slide{position:fixed;inset:0;display:none;flex-direction:column;justify-content:center;align-items:center;text-align:center;padding:8vw;box-sizing:border-box}
.slide.on{display:flex} h1{font-size:3.4rem;margin:0 0 16px;color:#67e8f9} p{font-size:1.5rem;line-height:1.6;max-width:900px} .num{position:fixed;right:20px;bottom:16px;color:#64748b}
</style></head><body>
<div class="slide on"><h1>발표 제목</h1><p>부제목 · 발표자 · 날짜</p></div>
<div class="slide"><h1>목차</h1><p>1. 배경　2. 핵심 내용　3. 근거　4. 결론</p></div>
<div class="slide"><h1>본문 1</h1><p>핵심 내용을 여기에 작성합니다.</p></div>
<div class="slide"><h1>본문 2</h1><p>근거와 예시를 여기에 작성합니다.</p></div>
<div class="slide"><h1>결론</h1><p>정리 한 줄과 다음 행동.</p></div>
<div class="num" id="n">1 / 5</div>
<script>
const s=[...document.querySelectorAll('.slide')]; let i=0; const show=k=>{ i=(k+s.length)%s.length; s.forEach((e,j)=>e.classList.toggle('on',j===i)); document.getElementById('n').textContent=(i+1)+' / '+s.length; };
addEventListener('keydown',e=>{ if(['ArrowRight','ArrowDown',' '].includes(e.key)) show(i+1); if(['ArrowLeft','ArrowUp'].includes(e.key)) show(i-1); }); let x0=0; addEventListener('touchstart',e=>x0=e.touches[0].clientX); addEventListener('touchend',e=>{ const d=e.changedTouches[0].clientX-x0; if(Math.abs(d)>40) show(i+(d<0?1:-1)); });
</script></body></html>
"""

    /** #92 — 뽀모도로 타이머 */
    val POMODORO_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;padding:24px;background:#0a0d16;color:#e2e8f0;font-family:sans-serif;text-align:center}button{margin:6px;padding:10px 18px;border-radius:10px;border:1px solid #22d3ee66;background:#101a2c;color:#67e8f9;font-size:15px}#t{font-size:64px;font-weight:300;margin:18px 0}</style></head><body>
<div id="mode">집중 중</div><div id="t">25:00</div><button id="go">▶ 시작</button><button id="rs">↺ 리셋</button><button id="sw">☕ 휴식 전환</button>
<script>
let left=25*60, run=false, timer=null, work=true;
const T=document.getElementById('t'), M=document.getElementById('mode');
function paint(){ T.textContent=String(Math.floor(left/60)).padStart(2,'0')+':'+String(left%60).padStart(2,'0'); M.textContent=work?'집중 중':'☕ 휴식'; }
function beep(){ try{ const a=new (window.AudioContext||window.webkitAudioContext)(); const o=a.createOscillator(), g=a.createGain(); o.frequency.value=880; g.gain.value=0.2; o.connect(g); g.connect(a.destination); o.start(); o.stop(a.currentTime+0.6); }catch(e){} }
document.getElementById('go').onclick=()=>{ run=!run; document.getElementById('go').textContent=run?'⏸ 정지':'▶ 시작'; if(run){ timer=setInterval(()=>{ if(--left<=0){ clearInterval(timer); run=false; left=work?5*60:25*60; work=!work; document.getElementById('go').textContent='▶ 시작'; beep(); paint(); } paint(); },1000); } else clearInterval(timer); };
document.getElementById('rs').onclick=()=>{ clearInterval(timer); run=false; left=(work?25:5)*60; document.getElementById('go').textContent='▶ 시작'; paint(); };
document.getElementById('sw').onclick=()=>{ clearInterval(timer); run=false; work=!work; left=(work?25:5)*60; document.getElementById('go').textContent='▶ 시작'; paint(); };
paint();
</script></body></html>
"""

    /** #98 — 습관 트래커 주간 그리드 */
    val HABIT_TRACKER_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;padding:18px;background:#0a0d16;color:#e2e8f0;font-family:sans-serif}table{border-collapse:separate;border-spacing:6px}td{width:34px;height:34px;text-align:center;border-radius:8px;background:#111a2b;cursor:pointer;line-height:34px}td.on{background:#22d3ee;color:#06202a;font-weight:bold}h3{margin:0 0 10px}</style></head><body>
<h3>주간 루틴</h3><table id="tb"></table><div id="p"></div>
<script>
const days=['월','화','수','목','금','토','일'], habits=['공부','운동','독서','복습']; const st=habits.map(()=>days.map(()=>false));
function draw(){ let h='<tr><td></td>'+days.map(d=>'<td style="background:none">'+d+'</td>').join('')+'</tr>'; habits.forEach((n,r)=>{ h+='<tr><td style="background:none;width:80px">'+n+'</td>'; days.forEach((d,c)=>{ h+='<td class="'+(st[r][c]?'on':'')+'" onclick="tick('+r+','+c+')">'+(st[r][c]?'✓':'')+'</td>'; }); h+='</tr>'; }); document.getElementById('tb').innerHTML=h; const done=st.flat().filter(Boolean).length; document.getElementById('p').textContent='진행률: '+done+' / '+(habits.length*days.length); }
function tick(r,c){ st[r][c]=!st[r][c]; draw(); } draw();
</script></body></html>
"""

    /** #88 — 스프라이트 시트 생성기 */
    val SPRITE_SHEET_TEMPLATE: String = """
<!doctype html><html><head><meta charset="utf-8"><style>body{margin:0;padding:16px;background:#0a0d16;color:#e2e8f0;font-family:sans-serif}button{padding:8px 14px;margin:6px}</style></head><body>
<button id="gen">▶ 프레임 생성</button><button id="dl">⬇ PNG 저장</button><br><canvas id="c"></canvas>
<script>
const c=document.getElementById('c'), g=c.getContext('2d'), F=8, S=64; c.width=F*S; c.height=S;
function frame(i){ g.clearRect(0,0,c.width,c.height); for(let k=0;k<F;k++){ const x=k*S+S/2, y=S/2+Math.sin((k/F)*6.2832)*10; g.fillStyle='#22d3ee'; g.beginPath(); g.arc(x,y,18+(k===i?4:0),0,6.28); g.fill(); g.fillStyle='#0a0d16'; g.beginPath(); g.arc(x-6,y-4,3,0,6.28); g.arc(x+6,y-4,3,0,6.28); g.fill(); g.strokeStyle='#334155'; g.strokeRect(k*S+0.5,0.5,S-1,S-1); } }
document.getElementById('gen').onclick=()=>frame(0); document.getElementById('dl').onclick=()=>{ const a=document.createElement('a'); a.href=c.toDataURL('image/png'); a.download='spritesheet.png'; a.click(); };
frame(0);
</script></body></html>
"""

    // ─────────────────────────── 검증된 모듈 목록 ───────────────────────────

    val modules: List<Module> = listOf(
        Module("three_video", "Three.js 3D 영상 녹화(WebM)", "canvas.captureStream + MediaRecorder 로 3D 씬을 영상으로 저장", THREE_VIDEO_TEMPLATE),
        Module("verlet_cloth", "Verlet 천/옷감 물리", "핀 고정·바람·중력·마우스 드래그·찢어짐", CLOTH_TEMPLATE),
        Module("physics", "강체/구슬 물리 엔진", "중력·충돌·반발·마찰", PHYSICS_TEMPLATE),
        Module("particles", "유체/파티클 시뮬레이션", "불·연기·은하수 4000 파티클", PARTICLES_TEMPLATE),
        Module("orbit", "행성 궤도·중력 시뮬레이터", "만유인력·궤적 추적", ORBIT_TEMPLATE),
        Module("wave", "파동·간섭 시뮬레이터", "이중슬릿 간섭 무늬", WAVE_TEMPLATE),
        Module("molecule", "분자 3D 뷰어", "물 분자 3D 회전 모델", MOLECULE_TEMPLATE),
        Module("terrain", "절차적 3D 지형 생성기", "노이즈 높이맵·물·나무", TERRAIN_TEMPLATE),
        Module("character", "관절 캐릭터 애니메이션", "키프레임 보간 걷기", CHARACTER_TEMPLATE),
        Module("audio_visualizer", "오디오 비주얼라이저", "Web Audio FFT 주파수 막대", AUDIO_VISUALIZER_TEMPLATE),
        Module("shader_post", "카메라 포스트프로세싱 필터", "블룸·글로우 효과", SHADER_POST_TEMPLATE),
        Module("fractal", "WebGL 만델브로트 프랙탈", "실시간 프래그먼트 셰이더 아트", FRACTAL_TEMPLATE),
        Module("audio_synth", "Web Audio 신디사이저", "버튼음·알림음·BGM", AUDIO_SYNTH_TEMPLATE),
        Module("image_editor", "이미지 리사이즈/크롭", "Canvas 편집·다운로드", IMAGE_EDITOR_TEMPLATE),
        Module("slides", "HTML 슬라이드 프레젠테이션", "키보드·터치 넘김 발표 자료", SLIDES_TEMPLATE),
        Module("pomodoro", "뽀모도로 타이머", "집중/휴식 전환 알림음", POMODORO_TEMPLATE),
        Module("habit_tracker", "습관 트래커 주간 그리드", "요일×습관 체크 보드", HABIT_TRACKER_TEMPLATE),
        Module("sprite_sheet", "스프라이트 시트 생성기", "프레임 시퀀스 PNG", SPRITE_SHEET_TEMPLATE),
    )

    fun byId(id: String): Module? = modules.firstOrNull { it.id == id }

    // ─────────────────────────── 코딩 스튜디오 도구 (순수 함수) ───────────────────────────

    // #37 Regex ──────────────────────────────────────────────
    data class RegexHit(val text: String, val start: Int, val end: Int)

    fun regexMatches(pattern: String, text: String): List<RegexHit> {
        val re = runCatching { Regex(pattern) }.getOrNull() ?: return emptyList()
        return re.findAll(text).take(200).map { RegexHit(it.value, it.range.first, it.range.last + 1) }.toList()
    }

    /** 정규식 패턴을 토큰별로 자연어 설명 (잘못된 패턴이면 오류 메시지 반환) */
    fun explainRegex(pattern: String): List<String> {
        runCatching { Regex(pattern) }.exceptionOrNull()?.let { return listOf("잘못된 정규식: ${it.message?.take(120)}") }
        val out = mutableListOf<String>()
        var i = 0
        fun explainAtom(): String? {
            val c = pattern[i]
            var s = when (c) {
                '.' -> "아무 문자 1개"
                '\\' -> {
                    i++
                    if (i >= pattern.length) return "이스케이프 오류"
                    when (val d = pattern[i]) {
                        'd' -> "숫자(0-9)"; 'D' -> "숫자가 아닌 문자"; 'w' -> "단어 문자(영문·숫자·_)"; 'W' -> "단어 문자가 아닌 것"
                        's' -> "공백"; 'S' -> "공백이 아닌 것"; 'b' -> "단어 경계"; 'n' -> "줄바꿈"; 't' -> "탭"
                        else -> "'$d' 그대로"
                    }
                }
                '[' -> {
                    val j = pattern.indexOf(']', i + 1).let { if (it < 0) pattern.length - 1 else it }
                    val body = pattern.substring(i + 1, j)
                    i = j
                    when {
                        body.startsWith("^") -> "다음 중 하나가 아닌 문자 [$body]"
                        body.contains("0-9") -> "문자 집합 [$body] (숫자 포함)"
                        else -> "문자 집합 [$body] 중 하나"
                    }
                }
                '(' -> "그룹 시작"
                ')' -> "그룹 끝"
                '^' -> "문자열 시작"
                '$' -> "문자열 끝"
                '|' -> "또는(OR)"
                else -> "'$c'"
            }
            return s
        }
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '(' || c == ')' || c == '|' || c == '^' || c == '$') {
                explainAtom()?.let { out += it }
                i++
                continue
            }
            val atom = explainAtom() ?: break
            i++
            val q = when (pattern.getOrNull(i)) {
                '*' -> { i++; " 0회 이상 반복" }
                '+' -> { i++; " 1회 이상 반복" }
                '?' -> { i++; " 0 또는 1회(선택)" }
                '{' -> {
                    val j = pattern.indexOf('}', i)
                    if (j > i) { val body = pattern.substring(i + 1, j); i = j + 1; " ${body}회 반복" } else ""
                }
                else -> ""
            }
            out += atom + q
        }
        return out
    }

    // #38 JSON ──────────────────────────────────────────────
    private fun jsonPrettyValue(v: Any?, indent: Int): String {
        val pad = "  ".repeat(indent)
        val pad2 = "  ".repeat(indent + 1)
        return when (v) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> {
                if (v.length() == 0) "{}"
                else "{\n" + v.keys().asSequence().toList().joinToString(",\n") { k ->
                    pad2 + JSONObject.quote(k) + ": " + jsonPrettyValue(v.opt(k), indent + 1)
                } + "\n" + pad + "}"
            }
            is JSONArray -> {
                if (v.length() == 0) "[]"
                else (0 until v.length()).joinToString(",\n", prefix = "[\n", postfix = "\n" + pad + "]") { i ->
                    pad2 + jsonPrettyValue(v.opt(i), indent + 1)
                }
            }
            is String -> JSONObject.quote(v)
            is Number, is Boolean -> v.toString()
            else -> JSONObject.quote(v.toString())
        }
    }

    fun prettyJson(raw: String): String? {
        val t = raw.trim()
        return runCatching {
            when {
                t.startsWith("[") -> jsonPrettyValue(JSONArray(t), 0)
                t.startsWith("{") -> jsonPrettyValue(JSONObject(t), 0)
                else -> null
            }
        }.getOrNull()
    }

    /** 흔한 깨진 JSON 복구: 후행 쉼표·스마트 따옴표·한 줄 주석·따옴표 없는 키 */
    fun repairJson(raw: String): String {
        var t = raw.trim().replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'')
        t = t.replace(Regex("//[^\n]*"), "").replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        t = t.replace(Regex(",\\s*([}\\]])"), "$1")
        t = t.replace(Regex("([{,]\\s*)([A-Za-z_$][\\w$]*)\\s*:"), "$1\"$2\":")
        t = t.replace(Regex("'([^'\\\\]*)'"), "\"$1\"")
        return t.trim()
    }

    // #39 SQL ──────────────────────────────────────────────
    private val SQL_INJECTION = Regex("(?i)(;\\s*(drop|delete|truncate|update|insert)\\b|'\\s*or\\s+'?1'?\\s*=\\s*'?1|--|/\\*|\\bunion\\s+select\\b|\\bxp_cmdshell\\b)")

    fun sqlRisk(sql: String): List<String> = buildList {
        if (Regex("(?i);\\s*(drop|delete|truncate|update|insert)").containsMatchIn(sql)) add("스택 쿼리(;)로 추가 명령이 이어집니다")
        if (Regex("(?i)'\\s*or\\s+'?1'?\\s*=\\s*'?1").containsMatchIn(sql)) add("OR 1=1 형태의 인증 우회 패턴")
        if (sql.contains("--") || sql.contains("/*")) add("SQL 주석으로 뒷부분이 주석 처리될 수 있습니다")
        if (Regex("(?i)\\bunion\\s+select\\b").containsMatchIn(sql)) add("UNION SELECT 로 다른 테이블 열람 시도")
        if (Regex("(?i)'\\s*\\|\\|").containsMatchIn(sql)) add("문자열 연결 연산자 존재")
    }

    fun buildSql(table: String, columns: List<String> = listOf("*"), where: String = "", orderBy: String = "", limit: Int? = null): String {
        val cols = columns.joinToString(", ").ifBlank { "*" }
        val sb = StringBuilder("SELECT $cols FROM ${table.trim()}")
        if (where.isNotBlank()) sb.append(" WHERE ").append(where.trim())
        if (orderBy.isNotBlank()) sb.append(" ORDER BY ").append(orderBy.trim())
        if (limit != null) sb.append(" LIMIT ").append(limit)
        return sb.toString()
    }

    // #40 cURL → fetch ──────────────────────────────────────────────
    data class CurlCall(val method: String, val url: String, val headers: Map<String, String>, val body: String)

    private fun shellTokens(s: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder(); var quote = '\u0000'; var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                quote != '\u0000' -> if (c == quote) quote = '\u0000' else cur.append(c)
                c == '\'' || c == '"' -> quote = c
                c == '\\' && i + 1 < s.length -> { cur.append(s[i + 1]); i++ }
                c.isWhitespace() -> if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
            i++
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    fun parseCurl(curl: String): CurlCall? {
        val t = shellTokens(curl.trim().replace("\\\n", " ")).toMutableList()
        if (t.isNotEmpty() && t[0].equals("curl", true)) t.removeAt(0)
        var method = ""; var url = ""; val headers = LinkedHashMap<String, String>(); val body = StringBuilder()
        var i = 0
        while (i < t.size) {
            when (val a = t[i]) {
                "-X", "--request" -> { method = t.getOrElse(i + 1) { "" }.uppercase(); i++ }
                "-H", "--header" -> { t.getOrElse(i + 1) { "" }.let { h -> val k = h.substringBefore(':'); if (k.isNotBlank()) headers[k.trim()] = h.substringAfter(':').trim() }; i++ }
                "-d", "--data", "--data-raw", "--data-binary" -> { body.append(t.getOrElse(i + 1) { "" }); i++ }
                "-u", "--user" -> { headers["Authorization"] = "Basic " + java.util.Base64.getEncoder().encodeToString(t.getOrElse(i + 1) { "" }.toByteArray()); i++ }
                "-A", "--user-agent" -> { headers["User-Agent"] = t.getOrElse(i + 1) { "" }; i++ }
                "-b", "--cookie" -> { headers["Cookie"] = t.getOrElse(i + 1) { "" }; i++ }
                else -> if (!a.startsWith("-") && url.isBlank() && (a.startsWith("http") || a.startsWith("www"))) url = a
            }
            i++
        }
        if (url.isBlank()) return null
        if (method.isBlank()) method = if (body.isNotEmpty()) "POST" else "GET"
        return CurlCall(method, url, headers, body.toString())
    }

    fun curlToFetch(curl: String): String {
        val c = parseCurl(curl) ?: return "cURL 명령에서 URL 을 찾지 못했습니다."
        val hdr = c.headers.entries.joinToString(", ") { "\"${it.key}\": \"${it.value.replace("\"", "\\\"")}\"" }
        val sb = StringBuilder()
        sb.append("const res = await fetch(\"${c.url}\", {\n")
        sb.append("  method: \"${c.method}\",\n")
        if (c.headers.isNotEmpty()) sb.append("  headers: { $hdr },\n")
        if (c.body.isNotBlank()) sb.append("  body: `" + c.body.replace("`", "\\`") + "`,\n")
        sb.append("});\nif (!res.ok) throw new Error(\"HTTP \" + res.status);\nconst data = await res.json();\nconsole.log(data);")
        return sb.toString()
    }

    // #41 / #100 diff ──────────────────────────────────────────────
    enum class DiffKind { SAME, ADD, DEL }
    data class DiffLine(val kind: DiffKind, val text: String)

    /** 줄 단위 LCS diff */
    fun diffLines(a: String, b: String): List<DiffLine> {
        val x = a.replace("\r\n", "\n").split('\n')
        val y = b.replace("\r\n", "\n").split('\n')
        val n = x.size; val m = y.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            dp[i][j] = if (x[i] == y[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        val out = mutableListOf<DiffLine>()
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                x[i] == y[j] -> { out += DiffLine(DiffKind.SAME, x[i]); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { out += DiffLine(DiffKind.DEL, x[i]); i++ }
                else -> { out += DiffLine(DiffKind.ADD, y[j]); j++ }
            }
        }
        while (i < n) { out += DiffLine(DiffKind.DEL, x[i]); i++ }
        while (j < m) { out += DiffLine(DiffKind.ADD, y[j]); j++ }
        return out
    }

    // #42 Big-O ──────────────────────────────────────────────
    fun bigOHint(code: String): String {
        val c = code
        val loopDepth = run {
            var depth = 0; var max = 0
            Regex("\\b(for|while)\\b|\\.forEach\\b|\\.map\\b|\\.filter\\b").findAll(c).forEach { _ ->
                depth++; if (depth > max) max = depth
                // 간단 추정: 블록이 닫힐 때마다 내려간다 — 실제 들여쓰기 기반
            }
            val indents = c.lines().filter { Regex("\\b(for|while)\\b|\\.forEach\\b").containsMatchIn(it) }.map { it.takeWhile { ch -> ch == ' ' || ch == '\t' }.length }
            // 중첩 루프: 들여쓰기가 증가하는 for/while 줄 수로 추정
            var d = 0; var m = 0
            var prev = -1
            for (ind in indents) { if (prev >= 0 && ind > prev) d++ else d = 1; if (d > m) m = d; prev = ind }
            maxOf(max, m)
        }
        val nested = loopDepth >= 2
        val hasHashOrSort = Regex("HashMap|HashSet|hashMapOf|toSet\\(\\)|toHashSet|sort|sorted|groupBy|distinct").containsMatchIn(c)
        val hasBinary = Regex("while\\s*\\(\\s*left\\s*<|mid\\s*=|\\bmid\\b").containsMatchIn(c)
        return when {
            hasBinary -> "O(log n) 가능성 — 매 단계 탐색 범위를 절반으로 줄이는 이분 탐색 구조입니다. 정렬이 선행되면 전체 O(n log n)."
            nested && hasHashOrSort -> "중첩 루프가 있지만 정렬/해시 기반 최적화(O(n log n)) 흔적이 보입니다. 루프 안에서 해시 조회·투 포인터로 중첩을 제거할 수 있는지 확인하세요."
            nested -> "중첩 루프 O(n²) 추정 — 해시 맵(HashMap/HashSet)으로 조회를 O(1)로 만들거나, 정렬 + 투 포인터로 O(n log n)으로 개선하세요. (CodingModules.bigOHint)"
            loopDepth == 1 -> "단일 루프 O(n) 추정 — 입력 크기에 비례합니다."
            else -> "반복문이 없어 O(1) 또는 재귀·내장 함수에 따라 달라집니다."
        }
    }

    // #43 CSS ──────────────────────────────────────────────
    fun cssLayout(mode: String = "center", gap: Int = 16): String = when (mode.lowercase()) {
        "grid" -> ".grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: ${gap}px; }\n@media (max-width: 600px) { .grid { grid-template-columns: 1fr; } }"
        "row" -> ".row { display: flex; flex-wrap: wrap; gap: ${gap}px; justify-content: space-between; align-items: center; }"
        "sidebar" -> ".layout { display: grid; grid-template-columns: 240px 1fr; min-height: 100vh; gap: ${gap}px; }\n@media (max-width: 800px) { .layout { grid-template-columns: 1fr; } }"
        else -> ".center { display: flex; align-items: center; justify-content: center; min-height: 100vh; gap: ${gap}px; flex-direction: column; }"
    }

    // #44 · #86 명암 대비 / 색맹 ──────────────────────────────────────────────
    fun parseHex(hex: String): IntArray? {
        val h = hex.trim().removePrefix("#")
        val full = when (h.length) { 3 -> h.map { "$it$it" }.joinToString(""); 6 -> h; else -> return null }
        return runCatching { IntArray(3) { full.substring(it * 2, it * 2 + 2).toInt(16) } }.getOrNull()
    }

    private fun channel(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
    fun luminance(rgb: IntArray): Double = 0.2126 * channel(rgb[0]) + 0.7152 * channel(rgb[1]) + 0.0722 * channel(rgb[2])

    /** WCAG 명암 대비 (1~21) */
    fun contrastRatio(hex1: String, hex2: String): Double {
        val a = parseHex(hex1) ?: return 0.0
        val b = parseHex(hex2) ?: return 0.0
        val l1 = luminance(a); val l2 = luminance(b)
        val hi = maxOf(l1, l2); val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    fun a11yCheck(html: String): List<String> = buildList {
        val imgs = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).toList()
        if (imgs.any { !it.value.contains("alt=", true) }) add("alt 속성이 없는 <img> 가 있습니다 (스크린리더 접근성)")
        if (!html.contains("viewport", true) && (html.contains("<meta", true) || html.contains("<head", true) || html.contains("<html", true))) add("반응형을 위해 <meta name=\\\"viewport\\\" content=\\\"width=device-width, initial-scale=1\\\"> 를 추가하세요")
        if (Regex("overflow\\s*:\\s*scroll", RegexOption.IGNORE_CASE).containsMatchIn(html) && !html.contains("overflow-x: hidden", true)) add("가로 스크롤(overflow) 가능성이 있습니다")
        Regex("<(?:button|a)\\b[^>]*>\\s*</(?:button|a)>", RegexOption.IGNORE_CASE).findAll(html).take(1).forEach { add("텍스트 없는 버튼/링크가 있습니다 (aria-label 필요)") }
        Regex("font-size\\s*:\\s*(\\d+)px", RegexOption.IGNORE_CASE).findAll(html).forEach { m ->
            val px = m.groupValues[1].toIntOrNull() ?: 99
            if (px < 12) add("글자 크기 ${px}px 은 너무 작습니다 (모바일 14px+ 권장)")
        }
        if (Regex("<button[^>]*(width|height)\\s*:\\s*(1\\d|2\\d|3\\d)px", RegexOption.IGNORE_CASE).containsMatchIn(html)) add("터치 영역이 44px 미만일 수 있습니다")
    }

    /** 적록/청황 색맹 시뮬레이션 (Machado 행렬 근사) */
    fun colorblindSim(hex: String, type: String = "deuteranopia"): String {
        val c = parseHex(hex) ?: return hex
        val (r, g, b) = c.map { it / 255.0 }
        val (nr, ng, nb) = when (type.lowercase()) {
            "protanopia" -> Triple(0.567 * r + 0.433 * g, 0.558 * r + 0.442 * g, 0.242 * g + 0.758 * b)
            "tritanopia" -> Triple(0.95 * r + 0.05 * g, 0.433 * g + 0.567 * b, 0.475 * g + 0.525 * b)
            else -> Triple(0.625 * r + 0.375 * g, 0.7 * r + 0.3 * g, 0.3 * g + 0.7 * b)
        }
        fun hx(v: Double) = v.coerceIn(0.0, 1.0).times(255).roundToInt().toString(16).padStart(2, '0')
        return "#" + hx(nr) + hx(ng) + hx(nb)
    }

    // #45 HTML 번들러 ──────────────────────────────────────────────
    fun bundleHtml(title: String, css: String, body: String, js: String): String =
        "<!doctype html>\n<html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n<title>$title</title>\n<style>\n${css.trim()}\n</style></head>\n<body>\n${body.trim()}\n<script>\n${js.trim()}\n</script>\n</body></html>"

    // #46 테스트 케이스 ──────────────────────────────────────────────
    fun testCases(name: String, inputs: List<String>): String = buildString {
        appendLine("// $name 유닛 테스트 (정상 · 경계값 · 예외)")
        inputs.forEachIndexed { i, v -> appendLine("assertEquals(\"case ${i + 1}\", /* expected */ , $name($v))") }
        appendLine("assertThrows(IllegalArgumentException::class.java) { $name(\"\") } // 빈 입력 예외")
        appendLine("assertThrows(NullPointerException::class.java) { $name(null) } // null 방어")
    }

    // #47 스택트레이스 ──────────────────────────────────────────────
    data class StackCause(val exception: String, val message: String, val location: String, val hint: String)

    fun diagnoseStack(log: String): StackCause? {
        val lines = log.lines().map { it.trim() }.filter { it.isNotBlank() }
        val causes = lines.filter { it.startsWith("Caused by:") || Regex("^[\\w.$]+(Exception|Error)(:|$)").containsMatchIn(it) }
        val top = causes.lastOrNull() ?: lines.firstOrNull() ?: return null
        val at = Regex("at\\s+([\\w.$<>]+\\([^)]*\\))").find(log)?.groupValues?.get(1) ?: ""
        val hint = when {
            top.contains("NullPointerException") -> "null 가능성이 있는 값에 ?. / 필요하면 elvis(?:) 와 사전 null 검사를 넣으세요."
            top.contains("IndexOutOfBounds") -> "인덱스 범위 검사(indices.contains / size 대비)를 추가하세요."
            top.contains("OutOfMemory") -> "대용량 할당·재귀 깊이를 확인하고 스트리밍/청크 처리로 바꾸세요."
            top.contains("NetworkOnMainThread") -> "IO 호출을 Dispatchers.IO 코루틴으로 옮기세요."
            top.contains("JSONException") -> "JSON 문자열이 비었거나 따옴표가 깨졌는지 확인하세요."
            top.contains("ActivityNotFoundException") -> "인텐트 대상 앱/액션 존재 여부를 확인하세요."
            else -> "원인 줄 전후의 입력값과 가정을 로그로 확인하고 최소 재현 케이스를 만드세요."
        }
        return StackCause(top.substringBefore(':').trim(), top.substringAfter(':', "").trim(), at, hint)
    }

    // #48 팔레트 ──────────────────────────────────────────────
    fun paletteFrom(seedHex: String): Map<String, String> {
        val base = parseHex(seedHex) ?: intArrayOf(34, 211, 238)
        fun hx(c: IntArray) = "#" + c.joinToString("") { it.coerceIn(0, 255).toString(16).padStart(2, '0') }
        fun mix(c: IntArray, target: Int, t: Double) = IntArray(3) { (c[it] + (target - c[it]) * t).roundToInt() }
        val light = mix(base, 255, 0.55); val dark = mix(base, 10, 0.55)
        return linkedMapOf(
            "seed" to hx(base), "seedLight" to hx(light), "seedDark" to hx(dark),
            "bgDark" to "#0a0d16", "panelDark" to "#111a2b", "textDark" to "#e2e8f0",
            "bgLight" to "#f8fafc", "panelLight" to "#ffffff", "textLight" to "#0f172a",
            "accent" to hx(IntArray(3) { (255 - base[it]) }),
        )
    }

    // #68 · #95 단위 변환 ──────────────────────────────────────────────
    private val SI: Map<String, Double> = mapOf(
        "mm" to 0.001, "cm" to 0.01, "m" to 1.0, "km" to 1000.0, "in" to 0.0254, "inch" to 0.0254, "ft" to 0.3048, "mi" to 1609.344, "mile" to 1609.344,
        "mg" to 1e-6, "g" to 1e-3, "kg" to 1.0, "t" to 1000.0, "oz" to 0.0283495, "lb" to 0.453592,
        "ml" to 0.001, "l" to 1.0, "L" to 1.0, "m3" to 1000.0,
        "s" to 1.0, "min" to 60.0, "h" to 3600.0, "hr" to 3600.0,
        "m/s" to 1.0, "km/h" to 1.0 / 3.6, "mph" to 0.44704,
        "m2" to 1.0, "cm2" to 1e-4, "km2" to 1e6, "pyeong" to 3.305785, "평" to 3.305785, "ha" to 10000.0,
        "n" to 1.0, "kn" to 1000.0, "j" to 1.0, "kj" to 1000.0, "cal" to 4.184, "kwh" to 3.6e6,
    )

    fun unitConvert(value: Double, from: String, to: String): Double? {
        val f = from.trim(); val t = to.trim()
        // 온도
        if (f.lowercase() in listOf("c", "celsius", "섭씨") || t.lowercase() in listOf("c", "celsius", "섭씨") ||
            f.lowercase() in listOf("f", "fahrenheit", "화씨") || t.lowercase() in listOf("f", "fahrenheit", "화씨") ||
            f.lowercase() == "k" || t.lowercase() == "k") {
            val c = when (f.lowercase()) { "c", "celsius", "섭씨" -> value; "f", "fahrenheit", "화씨" -> (value - 32) * 5 / 9; "k" -> value - 273.15; else -> return null }
            return when (t.lowercase()) { "c", "celsius", "섭씨" -> c; "f", "fahrenheit", "화씨" -> c * 9 / 5 + 32; "k" -> c + 273.15; else -> null }
        }
        val a = SI[f] ?: SI[f.lowercase()] ?: return null
        val b = SI[t] ?: SI[t.lowercase()] ?: return null
        return value * a / b
    }

    // #67 화학식 밸런싱 · 몰 계산 ──────────────────────────────────────────────
    private val ATOMIC_MASS = mapOf(
        "H" to 1.008, "C" to 12.011, "N" to 14.007, "O" to 15.999, "Na" to 22.990, "Mg" to 24.305, "Al" to 26.982,
        "S" to 32.06, "Cl" to 35.45, "K" to 39.098, "Ca" to 40.078, "Fe" to 55.845, "Cu" to 63.546, "Zn" to 65.38,
        "P" to 30.974, "F" to 18.998, "He" to 4.0026, "Ne" to 20.18, "Ag" to 107.87, "I" to 126.90, "Br" to 79.904,
    )

    /** "H2O" → mapOf("H" to 2, "O" to 1) (괄호 그룹 지원) */
    fun parseFormula(formula: String): Map<String, Int> {
        val out = mutableMapOf<String, Int>()
        fun parseInner(s: String, start: Int, end: Int): Map<String, Int> {
            val res = mutableMapOf<String, Int>()
            var i = start
            while (i < end) {
                val c = s[i]
                if (c == '(') {
                    var depth = 1; var j = i + 1
                    while (j < end && depth > 0) { if (s[j] == '(') depth++ else if (s[j] == ')') depth--; j++ }
                    val inner = parseInner(s, i + 1, j - 1)
                    var k = j; var num = ""; while (k < end && s[k].isDigit()) { num += s[k]; k++ }
                    val mul = num.toIntOrNull() ?: 1
                    inner.forEach { (e, n) -> res[e] = (res[e] ?: 0) + n * mul }
                    i = k
                } else if (c.isUpperCase()) {
                    var j = i + 1; while (j < end && s[j].isLowerCase()) j++
                    val el = s.substring(i, j)
                    var k = j; var num = ""; while (k < end && s[k].isDigit()) { num += s[k]; k++ }
                    res[el] = (res[el] ?: 0) + (num.toIntOrNull() ?: 1)
                    i = k
                } else i++
            }
            return res
        }
        parseInner(formula, 0, formula.length).forEach { (e, n) -> out[e] = (out[e] ?: 0) + n }
        return out
    }

    /** 분자량 (g/mol) — 모르는 원소가 있으면 null */
    fun molarMass(formula: String): Double? {
        val f = parseFormula(formula)
        if (f.isEmpty()) return null
        var sum = 0.0
        for ((e, n) in f) { val m = ATOMIC_MASS[e] ?: return null; sum += m * n }
        return sum
    }

    /** "H2 + O2 = H2O" → "2H2 + O2 -> 2H2O" (계수 최소 정수 · 최대 4물질 · 계수 1..8) */
    fun balanceEquation(equation: String): String? {
        val parts = equation.replace("->", "=").replace("→", "=").split("=")
        if (parts.size != 2) return null
        val left = parts[0].split("+").map { it.trim() }.filter { it.isNotBlank() }
        val right = parts[1].split("+").map { it.trim() }.filter { it.isNotBlank() }
        val all = left + right
        if (all.isEmpty() || all.size > 5) return null
        val comps = all.map { parseFormula(it) }
        if (comps.any { it.isEmpty() }) return null
        val elements = comps.flatMap { it.keys }.distinct()
        val n = all.size
        val maxC = if (n <= 3) 8 else 6
        var best: IntArray? = null
        fun search(idx: Int, cur: IntArray, maxVal: Int) {
            if (best != null) return
            if (idx == n) {
                // gcd
                var g = cur[0]; for (v in cur) g = gcd(g, v)
                if (g != 1 && cur.any { it > 0 }) return
                for (e in elements) {
                    var l = 0; var r = 0
                    for (k in 0 until n) { val c = comps[k][e] ?: 0; if (k < left.size) l += c * cur[k] else r += c * cur[k] }
                    if (l != r) return
                }
                if (cur.all { it > 0 }) best = cur.copyOf()
                return
            }
            for (v in 1..maxVal) { cur[idx] = v; search(idx + 1, cur, maxVal); if (best != null) return }
        }
        search(0, IntArray(n), maxC)
        val c = best ?: return null
        fun side(list: List<String>, offset: Int) = list.mapIndexed { i, f -> (if (c[offset + i] == 1) "" else c[offset + i].toString()) + f }.joinToString(" + ")
        return side(left, 0) + " -> " + side(right, left.size)
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    // #63 방정식 단계 동치 검증 ──────────────────────────────────────────────
    /** 아주 작은 수식 평가기: + - * / ^ ( ) x 와 숫자 지원 */
    private class ExprParser(private val s: String, private val x: Double) {
        private var pos = 0
        private fun peek(): Char? = s.getOrNull(pos)
        fun parse(): Double? {
            val v = expr() ?: return null
            return if (pos == s.length) v else null
        }
        private fun expr(): Double? {
            var v = term() ?: return null
            while (true) {
                when (peek()) {
                    '+' -> { pos++; v += term() ?: return null }
                    '-' -> { pos++; v -= term() ?: return null }
                    else -> return v
                }
            }
        }
        private fun term(): Double? {
            var v = power() ?: return null
            while (true) {
                when (peek()) {
                    '*' -> { pos++; v *= power() ?: return null }
                    '/' -> { pos++; val d = power() ?: return null; if (d == 0.0) return null; v /= d }
                    // 2x · 3(x+1) 같은 암시적 곱셈
                    'x', 'X', '(' -> v *= power() ?: return null
                    else -> return v
                }
            }
        }
        private fun power(): Double? {
            val b = unary() ?: return null
            if (peek() == '^') { pos++; val e = power() ?: return null; return b.pow(e) }
            return b
        }
        private fun unary(): Double? {
            if (peek() == '-') { pos++; return unary()?.let { -it } }
            return atom()
        }
        private fun atom(): Double? {
            when (peek()) {
                '(' -> { pos++; val v = expr() ?: return null; if (peek() != ')') return null; pos++; return v }
                'x', 'X' -> { pos++; return x }
                else -> {
                    val start = pos
                    while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                    if (start == pos) return null
                    return s.substring(start, pos).toDoubleOrNull()
                }
            }
        }
    }

    fun evalExpr(expr: String, x: Double): Double? {
        val s = expr.replace("−", "-").replace("×", "*").replace("÷", "/").replace(" ", "")
        return ExprParser(s, x).parse()
    }

    /** 두 방정식(또는 부등식 등호식)이 동치인지 — 좌변-우변의 비가 일정한지 샘플점으로 확인 */
    fun equationsEquivalent(eq1: String, eq2: String): Boolean {
        val (l1, r1) = splitEquation(eq1) ?: return false
        val (l2, r2) = splitEquation(eq2) ?: return false
        val ratios = mutableListOf<Double>()
        for (x in listOf(-2.0, -0.5, 0.0, 0.7, 1.0, 2.5, 3.0)) {
            val a = evalExpr(l1, x)?.minus(evalExpr(r1, x) ?: return false) ?: return false
            val b = evalExpr(l2, x)?.minus(evalExpr(r2, x) ?: return false) ?: return false
            if (abs(a) < 1e-9 && abs(b) < 1e-9) continue
            if (abs(a) < 1e-9 || abs(b) < 1e-9) return false
            ratios += a / b
        }
        if (ratios.size < 3) return false
        return ratios.all { abs(it - ratios[0]) < 1e-4 * maxOf(1.0, abs(ratios[0])) }
    }

    private fun splitEquation(eq: String): Pair<String, String>? {
        val p = eq.split('='); return if (p.size == 2) p[0] to p[1] else null
    }

    // #84 QR 코드 (버전 1~5 · ECC L · 바이트 모드 · Reed-Solomon) ──────────────────────────────────────
    /** 버전별 (전체 코드워드, 데이터 코드워드, ECC 코드워드) — ECC level L */
    private val QR_L = mapOf(
        1 to Triple(26, 19, 7), 2 to Triple(44, 34, 10), 3 to Triple(70, 55, 15), 4 to Triple(100, 80, 20), 5 to Triple(134, 108, 26),
    )
    private val QR_ALIGN = mapOf(1 to emptyList(), 2 to listOf(18), 3 to listOf(22), 4 to listOf(26), 5 to listOf(30))

    /** 실제 QR 매트릭스 (0/1, 마스크 적용 전 모듈). 문자열이 너무 길면(>106바이트) null */
    fun qrMatrix(text: String): Array<IntArray>? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > 106) return null
        val version = when { bytes.size <= 17 -> 1; bytes.size <= 32 -> 2; bytes.size <= 53 -> 3; bytes.size <= 78 -> 4; else -> 5 }
        val (total, dataCw, eccCw) = QR_L[version]!!
        val size = 17 + 4 * version
        val m = Array(size) { IntArray(size) { -1 } } // -1 = 빈칸, 0/1 = 데이터
        fun setF(x: Int, y: Int, v: Int) { if (x in 0 until size && y in 0 until size) m[y][x] = v }
        // finder patterns + separators
        // 실제 finder 는 7x7 (검정 테두리, 흰 링, 검정 3x3)
        fun drawFinder(x0: Int, y0: Int) {
            for (r in 0..6) for (c in 0..6) {
                val black = r == 0 || r == 6 || c == 0 || c == 6 || (r in 2..4 && c in 2..4)
                setF(x0 + c, y0 + r, if (black) 1 else 0)
            }
        }
        drawFinder(0, 0); drawFinder(size - 7, 0); drawFinder(0, size - 7)
        // separators (흰색)
        for (i in 0..7) { setF(7, i, 0); setF(i, 7, 0); setF(size - 8, i, 0); setF(size - 1 - i, 7, 0); setF(7, size - 1 - i, 0); setF(i, size - 8, 0) }
        // timing patterns
        for (i in 8 until size - 8) { if (m[6][i] == -1) setF(i, 6, if (i % 2 == 0) 1 else 0); if (m[i][6] == -1) setF(6, i, if (i % 2 == 0) 1 else 0) }
        // alignment patterns
        val aligns = QR_ALIGN[version]!!
        for (ax in aligns) for (ay in aligns) {
            if (m[ay][ax] != -1) continue
            for (dy in -2..2) for (dx in -2..2) {
                val d = maxOf(abs(dx), abs(dy)); setF(ax + dx, ay + dy, if (d == 0 || d == 2) 1 else 0)
            }
        }
        // dark module
        setF(8, size - 8, 1)
        // format info reserve (0 초기값 → 나중에 format bits 로 덮음)
        for (i in 0..8) { if (i != 6) { if (m[8][i] == -1) setF(i, 8, 0); if (m[i][8] == -1) setF(8, i, 0) } }
        for (i in 0 until 8) { if (m[8][size - 1 - i] == -1) setF(size - 1 - i, 8, 0); if (m[size - 1 - i][8] == -1) setF(8, size - 1 - i, 0) }

        // 데이터 비트: 모드 0100 + 길이(8bit) + 바이트들 + 종료 0000 + 패딩
        val bits = StringBuilder()
        bits.append("0100")
        bits.append(bytes.size.toString(2).padStart(8, '0'))
        for (b in bytes) bits.append((b.toInt() and 0xFF).toString(2).padStart(8, '0'))
        val capBits = dataCw * 8
        if (bits.length > capBits) return null
        bits.append("0000".take(minOf(4, capBits - bits.length)))
        while (bits.length % 8 != 0) bits.append('0')
        val data = mutableListOf<Int>()
        for (i in 0 until bits.length step 8) data += bits.substring(i, i + 8).toInt(2)
        val pads = listOf(0xEC, 0x11); var pi = 0
        while (data.size < dataCw) data += pads[pi++ % 2]

        // Reed-Solomon over GF(256), generator 0x11D
        val exp = IntArray(512); val log = IntArray(256)
        var x = 1
        for (i in 0 until 255) { exp[i] = x; log[x] = i; x = x shl 1; if (x and 0x100 != 0) x = x xor 0x11D }
        for (i in 255 until 512) exp[i] = exp[i - 255]
        fun gfMul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]
        val gen = IntArray(eccCw + 1)
        gen[0] = 1
        for (i in 0 until eccCw) {
            for (j in i + 1 downTo 1) gen[j] = gen[j] xor gfMul(gen[j - 1], exp[i])
        }
        val rem = IntArray(eccCw)
        for (b in data) {
            val factor = b xor rem[0]
            for (i in 0 until eccCw - 1) rem[i] = rem[i + 1]
            rem[eccCw - 1] = 0
            for (i in 0 until eccCw) rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
        }
        val all = data + rem.toList()
        val fullBits = StringBuilder(); all.forEach { fullBits.append(it.toString(2).padStart(8, '0')) }

        // 데이터 모듈 배치 (2열씩 오른쪽 아래→위 지그재그)
        var bi = 0
        var col = size - 1
        var up = true
        while (col > 0) {
            if (col == 6) col--
            for (k in 0 until size) {
                val row = if (up) size - 1 - k else k
                for (c in listOf(col, col - 1)) {
                    if (m[row][c] == -1) {
                        val bit = if (bi < fullBits.length) fullBits[bi++] - '0' else 0
                        m[row][c] = bit
                    }
                }
            }
            col -= 2; up = !up
        }

        // 마스크 0 (i+j)%2==0 적용 + 형식 정보 (ECC L = 01, mask 000)
        val mask = 0
        for (y in 0 until size) for (cx in 0 until size) {
            if (isFunctionModule(cx, y, size, version)) continue
            if ((cx + y) % 2 == 0) m[y][cx] = m[y][cx] xor 1
        }
        // format bits 계산
        val data5 = (0b01 shl 3) or mask
        var d = data5 shl 10
        for (i in 4 downTo 0) if ((d shr (10 + i)) and 1 == 1) d = d xor (0b10100110111 shl i)
        val fmt = ((data5 shl 10) or d) xor 0b101010000010010
        // 형식 정보 배치
        for (i in 0..5) setF(8, i, (fmt shr i) and 1)
        setF(8, 7, (fmt shr 6) and 1); setF(8, 8, (fmt shr 7) and 1); setF(7, 8, (fmt shr 8) and 1)
        for (i in 9..14) setF(14 - i, 8, (fmt shr i) and 1)
        for (i in 0..7) setF(size - 1 - i, 8, (fmt shr i) and 1)
        for (i in 8..14) setF(8, size - 15 + i, (fmt shr i) and 1)
        return m
    }

    private fun isFunctionModule(x: Int, y: Int, size: Int, version: Int): Boolean {
        if (x in 0..8 && y in 0..8) return true
        if (x >= size - 8 && y in 0..8) return true
        if (x in 0..8 && y >= size - 8) return true
        if (x == 6 || y == 6) return true
        val aligns = QR_ALIGN[version]!!
        for (ax in aligns) for (ay in aligns) if (abs(x - ax) <= 2 && abs(y - ay) <= 2) return true
        if (x == 8 && y == size - 8) return true
        return false
    }

    /** QR 매트릭스 → SVG 문자열 (조용한 영역 4모듈 포함) */
    fun qrSvg(text: String, moduleSize: Int = 8): String {
        val m = qrMatrix(text) ?: return ""
        val n = m.size; val q = 4; val total = (n + q * 2) * moduleSize
        val sb = StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $total $total\" width=\"$total\" height=\"$total\"><rect width=\"100%\" height=\"100%\" fill=\"#fff\"/><path fill=\"#000\" d=\"")
        for (y in 0 until n) for (x in 0 until n) if (m[y][x] == 1) sb.append("M${(x + q) * moduleSize} ${(y + q) * moduleSize}h$moduleSize v$moduleSize h-$moduleSize Z")
        sb.append("\"/></svg>")
        return sb.toString()
    }

    // #80 문서 변환 · #86 · #89 · #90 ──────────────────────────────────────────────
    fun markdownToPrintHtml(md: String, title: String = "문서"): String {
        val sb = StringBuilder()
        sb.append("<!doctype html><html><head><meta charset=\"utf-8\"><title>$title</title><style>")
        sb.append("@page{size:A4;margin:18mm 16mm}body{font-family:'Noto Sans KR',sans-serif;line-height:1.7;color:#111;max-width:800px;margin:0 auto;padding:24px}")
        sb.append("h1,h2,h3{page-break-after:avoid}table{border-collapse:collapse;width:100%;page-break-inside:avoid}td,th{border:1px solid #999;padding:6px 10px}")
        sb.append("pre{background:#f3f4f6;padding:12px;border-radius:6px;white-space:pre-wrap;page-break-inside:avoid}hr{page-break-after:always;border:none}")
        sb.append("</style></head><body>")
        md.replace("\r\n", "\n").split("\n").forEach { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> {}
                t.startsWith("### ") -> sb.append("<h3>${inlineMd(t.removePrefix("### "))}</h3>")
                t.startsWith("## ") -> sb.append("<h2>${inlineMd(t.removePrefix("## "))}</h2>")
                t.startsWith("# ") -> sb.append("<h1>${inlineMd(t.removePrefix("# "))}</h1>")
                t == "---" || t == "***" -> sb.append("<hr>")
                t.startsWith("- ") || t.startsWith("* ") -> sb.append("<p>• ${inlineMd(t.substring(2))}</p>")
                else -> sb.append("<p>${inlineMd(t)}</p>")
            }
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    private fun inlineMd(s: String): String = s.replace(Regex("\\*\\*([^*]+)\\*\\*"), "<b>$1</b>")
        .replace(Regex("`([^`]+)`"), "<code>$1</code>")

    // #89 SRT / VTT ──────────────────────────────────────────────
    private fun srtTime(ms: Long): String {
        val h = ms / 3_600_000; val m = (ms / 60_000) % 60; val s = (ms / 1000) % 60; val r = ms % 1000
        return "%02d:%02d:%02d,%03d".format(h, m, s, r)
    }

    data class SubtitleCue(val index: Int, val startMs: Long, val endMs: Long, val text: String)

    /** 대본을 한국어 읽기 속도(초당 4.5자 ≈ 270음절/분)로 나눠 자막 큐 생성 */
    fun buildCues(script: String, charsPerSecond: Double = 4.5, maxChars: Int = 28): List<SubtitleCue> {
        val sentences = script.replace("\r\n", "\n").split(Regex("(?<=[.!?。！？])\\s+|\\n+")).map { it.trim() }.filter { it.isNotBlank() }
        val cues = mutableListOf<SubtitleCue>()
        var t = 0L
        for (s in sentences) {
            val chunks = if (s.length <= maxChars) listOf(s) else {
                val out = mutableListOf<String>(); var rest = s
                while (rest.length > maxChars) {
                    var cut = rest.lastIndexOf(' ', maxChars).let { if (it > maxChars / 2) it else maxChars }
                    out += rest.substring(0, cut).trim(); rest = rest.substring(cut).trim()
                }
                if (rest.isNotBlank()) out += rest
                out
            }
            for (c in chunks) {
                val dur = maxOf(1_200L, (c.length / charsPerSecond * 1000).toLong())
                cues += SubtitleCue(cues.size + 1, t, t + dur, c); t += dur
            }
        }
        return cues
    }

    fun buildSrt(script: String, charsPerSecond: Double = 4.5): String {
        val cues = buildCues(script, charsPerSecond)
        return cues.joinToString("\n\n") { "${it.index}\n${srtTime(it.startMs)} --> ${srtTime(it.endMs)}\n${it.text}" } + "\n"
    }

    fun buildVtt(script: String, charsPerSecond: Double = 4.5): String = "WEBVTT\n\n" + buildCues(script, charsPerSecond).joinToString("\n\n") {
        val a = srtTime(it.startMs).replace(',', '.'); val b = srtTime(it.endMs).replace(',', '.')
        "${it.index}\n$a --> $b\n${it.text}"
    }

    // #85 · #87 · #90 SVG 그래픽 ──────────────────────────────────────────────
    fun faviconSvg(letter: String, color: String = "#22d3ee"): String {
        val ch = letter.trim().take(1).ifBlank { "N" }.replace("&", "&amp;").replace("<", "&lt;")
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 64 64\"><rect width=\"64\" height=\"64\" rx=\"16\" fill=\"#0a0d16\"/><circle cx=\"32\" cy=\"32\" r=\"22\" fill=\"none\" stroke=\"$color\" stroke-width=\"4\"/><text x=\"32\" y=\"41\" text-anchor=\"middle\" font-size=\"28\" font-family=\"sans-serif\" font-weight=\"700\" fill=\"$color\">$ch</text></svg>"
    }

    fun bannerSvg(title: String, subtitle: String = "", accent: String = "#22d3ee"): String {
        val t = title.replace("&", "&amp;").replace("<", "&lt;").take(40)
        val s = subtitle.replace("&", "&amp;").replace("<", "&lt;").take(80)
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1200 400\"><defs><linearGradient id=\"g\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"><stop offset=\"0\" stop-color=\"#0a0d16\"/><stop offset=\"1\" stop-color=\"#14313c\"/></linearGradient></defs><rect width=\"1200\" height=\"400\" fill=\"url(#g)\"/><rect x=\"40\" y=\"40\" width=\"1120\" height=\"320\" rx=\"24\" fill=\"none\" stroke=\"$accent\" stroke-opacity=\"0.5\" stroke-width=\"2\"/><text x=\"80\" y=\"200\" font-family=\"sans-serif\" font-size=\"72\" font-weight=\"800\" fill=\"#f1f5f9\">$t</text><text x=\"80\" y=\"270\" font-family=\"sans-serif\" font-size=\"30\" fill=\"$accent\">$s</text></svg>"
    }

    fun waveformSvg(bars: List<Int>, color: String = "#22d3ee"): String {
        val data = bars.ifEmpty { List(48) { (20 + 70 * abs(sin(it * 0.55))).roundToInt() } }.map { it.coerceIn(4, 100) }
        val w = 12; val gap = 4; val width = data.size * (w + gap)
        val rects = data.mapIndexed { i, v -> "<rect x=\"${i * (w + gap)}\" y=\"${100 - v}\" width=\"$w\" height=\"$v\" rx=\"3\" fill=\"$color\"/>${if (i % 3 == 0) "<rect x=\"${i * (w + gap)}\" y=\"${100 - v / 2}\" width=\"$w\" height=\"${v / 2}\" rx=\"3\" fill=\"#f472b6\"/>" else ""}" }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $width 100\" width=\"$width\" height=\"100\" style=\"background:#0a0d16\">${rects.joinToString("")}</svg>"
    }

    // #97 비밀번호 ──────────────────────────────────────────────
    data class PasswordStrength(val score: Int, val entropyBits: Double, val label: String, val issues: List<String>)

    fun passwordStrength(pw: String): PasswordStrength {
        val issues = mutableListOf<String>()
        val sets = listOf(pw.any { it.isLowerCase() }, pw.any { it.isUpperCase() }, pw.any { it.isDigit() }, pw.any { !it.isLetterOrDigit() })
        val pool = (if (sets[0]) 26 else 0) + (if (sets[1]) 26 else 0) + (if (sets[2]) 10 else 0) + (if (sets[3]) 33 else 0)
        val entropy = if (pw.isEmpty()) 0.0 else pw.length * log2(pool.coerceAtLeast(1).toDouble())
        if (pw.length < 12) issues += "길이 ${pw.length}자 — 12자 이상을 권장"
        if (!sets[2] || !sets[3]) issues += "숫자·특수문자를 섞으세요"
        if (Regex("^(.)\\1+$").matches(pw)) issues += "같은 문자 반복"
        if (Regex("(?i)(123|abc|qwer|password|admin|1234)").containsMatchIn(pw)) issues += "흔한 패턴(1234, qwer 등) 포함"
        if (pw.length in 1..3) issues += "매우 짧음"
        val label = when { entropy >= 80 -> "매우 강함"; entropy >= 60 -> "강함"; entropy >= 45 -> "보통"; entropy >= 28 -> "약함"; else -> "매우 약함" }
        return PasswordStrength(minOf(100, (entropy / 100 * 100).roundToInt()), entropy, label, issues)
    }

    private fun log2(x: Double) = ln(x) / ln(2.0)

    /** 무작위 안전 비밀번호 생성 (SecureRandom) */
    fun generatePassword(length: Int = 16): String {
        val chars = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#%+=?"
        val rnd = java.security.SecureRandom()
        // 각 종류 최소 1개 보장
        val base = listOf("abcdefghijkmnopqrstuvwxyz", "ABCDEFGHJKLMNPQRSTUVWXYZ", "23456789", "!@#%+=?").map { it[rnd.nextInt(it.length)] }.toMutableList()
        while (base.size < length.coerceIn(8, 64)) base += chars[rnd.nextInt(chars.length)]
        base.shuffle(rnd)
        return base.joinToString("")
    }

    // #91 날짜 계산 · #96 정산 · #99 정제 · #82 TTS · #64 어휘 · #70 발표길이 · #108 피드백 ─────────────────────────────
    fun dday(todayEpochDay: Long, targetEpochDay: Long): Long = targetEpochDay - todayEpochDay

    fun splitDays(totalDays: Int, parts: Int): List<Int> {
        if (parts <= 0) return emptyList()
        val base = totalDays / parts; val rem = totalDays % parts
        return List(parts) { base + if (it < rem) 1 else 0 }
    }

    fun splitBill(total: Long, people: Int): Pair<Long, Long> {
        if (people <= 0) return total to 0L
        val each = total / people; return each to (total - each * people)
    }

    fun discountRate(original: Long, sale: Long): Double = if (original <= 0) 0.0 else (1 - sale.toDouble() / original) * 100

    /** 100g 당 단가 (원) */
    fun unitPrice100g(price: Long, grams: Double): Double = if (grams <= 0) 0.0 else price / grams * 100

    /** 한국 도로명주소·우편번호·좌표 형식 검증 */
    fun validateKoreanAddress(road: String, postal: String = "", lat: Double? = null, lng: Double? = null): List<String> = buildList {
        val r = road.trim()
        if (r.isBlank()) add("주소가 비어 있습니다")
        else {
            if (!Regex("(로|길|대로)\\s*\\d+(-\\d+)?").containsMatchIn(r)) add("도로명 + 건물번호 형식이 아닌 것 같습니다 (예: 화산로 874)")
            if (!Regex("(시|군|구)\\b").containsMatchIn(r) && !r.contains("특별") && !r.contains("광역")) add("시·군·구 정보가 없습니다")
        }
        if (postal.isNotBlank() && !Regex("^\\d{5}$").matches(postal.trim())) add("우편번호는 5자리 숫자입니다")
        if (lat != null && lat !in -90.0..90.0) add("위도 범위 오류 (-90~90)")
        if (lng != null && lng !in -180.0..180.0) add("경도 범위 오류 (-180~180)")
    }

    fun currencyConvert(amount: Double, rate: Double): Double = amount * rate

    fun cleanClipboard(text: String): String = text
        .replace(Regex("(?is)<script[\\s\\S]*?</script>|<style[\\s\\S]*?</style>"), "")
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("</(?:p|div|li|h[1-6]|tr)>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex(" *\\n *"), "\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    /** TTS 대본 호흡·강세 튜닝: 너무 긴 문장을 끊고 군더더기 기호를 정리 */
    fun tuneTtsScript(script: String): String = script
        .replace(Regex("\\s+"), " ")
        .replace("...", "…")
        .split(Regex("(?<=[.!?])\\s+"))
        .joinToString(" ") { s ->
            val t = s.trim()
            if (t.length <= 45) t else t.replace(Regex("(?<=,)\\s+|(?<=\\s)(그리고|그래서|하지만|그런데)\\s"), { m ->
                if (m.value.contains("그")) ", ${m.value.trim()} " else m.value
            }).split(Regex("(?<=,)\\s+")).chunked(2).joinToString(". ") { it.joinToString(", ") }.let { if (it.endsWith(".")) it else "$it." }
        }

    fun vocabCard(word: String): String {
        data class Root(val key: String, val meaning: String, val examples: List<String>)
        val roots = listOf(
            Root("spect", "보다(look)", listOf("inspect", "spectate", "perspective", "spectacle")),
            Root("port", "운반하다(carry)", listOf("transport", "export", "import", "portable")),
            Root("dict", "말하다(say)", listOf("predict", "dictate", "dictionary", "verdict")),
            Root("scrib", "쓰다(write)", listOf("describe", "subscribe", "manuscript", "prescribe")),
            Root("struct", "세우다(build)", listOf("construct", "structure", "instruct", "destruction")),
            Root("vis", "보다(see)", listOf("vision", "visible", "visit", "visual")),
            Root("aud", "듣다(hear)", listOf("audio", "audience", "auditorium", "audible")),
            Root("bio", "생명(life)", listOf("biology", "biography", "biodiversity")),
            Root("graph", "쓰다·그리다(write/draw)", listOf("graph", "photograph", "paragraph", "autograph")),
            Root("ject", "던지다(throw)", listOf("reject", "project", "inject", "object")),
        )
        val w = word.lowercase()
        val hit = roots.firstOrNull { r -> w.contains(r.key) || r.examples.any { it.contains(r.key) } }
        return if (hit != null) "**$word** — 어근 *${hit.key}-* (${hit.meaning}): 같은 어근 단어 ${hit.examples.joinToString(", ")}"
        else "**$word** — 어근 사전에 없는 단어입니다. 접두사(dis-, re-, un-, pre-)와 어근을 나눠 외워 보세요."
    }

    fun syntaxRoles(sentence: String): List<String> = buildList {
        val words = sentence.trim().trimEnd('.', '!', '?').split(Regex("\\s+"))
        val beVerbs = setOf("is", "are", "was", "were", "am", "be", "been", "being")
        val doVerbs = setOf("has", "have", "had", "do", "does", "did")
        val modals = setOf("will", "can", "could", "should", "would", "may", "might", "must", "shall")
        val prep = setOf("in", "on", "at", "for", "with", "to", "from", "by", "of", "about", "after", "before", "during", "under", "over")
        val vi = words.indexOfFirst { it.lowercase() in beVerbs || it.lowercase() in modals || (it.lowercase().endsWith("s") || it.lowercase().endsWith("ed")) && it.length > 3 }
        if (vi < 0) { add("문장 구조를 찾지 못했습니다: $sentence"); return@buildList }
        add("주어: " + words.take(vi).joinToString(" ").ifBlank { "(생략)" })
        add("동사: " + words[vi])
        val rest = words.drop(vi + 1)
        val prepAt = rest.indexOfFirst { it.lowercase() in prep }
        if (prepAt == 0) add("수식어구: " + rest.joinToString(" "))
        else if (prepAt > 0) { add("목적어·보어: " + rest.take(prepAt).joinToString(" ")); add("수식어구: " + rest.drop(prepAt).joinToString(" ")) }
        else if (rest.isNotEmpty()) add("목적어·보어: " + rest.joinToString(" "))
        add("직역: " + words.joinToString(" "))
    }

    fun textMetrics(text: String): Map<String, Int> = linkedMapOf(
        "글자수(공백 포함)" to text.length,
        "글자수(공백 제외)" to text.count { !it.isWhitespace() },
        "UTF-8 바이트" to text.toByteArray(Charsets.UTF_8).size,
        "단어수" to text.trim().split(Regex("\\s+")).count { it.isNotBlank() },
        "줄수" to if (text.isEmpty()) 0 else text.split('\n').size,
        "원고지(200자)" to ((text.count { !it.isWhitespace() } + 199) / 200),
    )

    fun speechLength(script: String): String {
        val chars = script.count { !it.isWhitespace() }
        val sec = chars / 5.0 // 한국어 약 초당 5음절
        return "약 ${chars}음절 · 예상 ${sec.roundToInt()}초 (${"%.1f".format(sec / 60)}분, 분당 300음절 기준)"
    }

    fun aiToneHits(text: String): List<String> {
        val patterns = listOf(
            "결론적으로" to "마지막에 한 줄로 자연스럽게 정리", "이러한 점에서" to "그래서·이렇게 보면", "이는 .{0,12}을 의미한다" to "곧 ~라는 뜻이다",
            "주목할 만하다" to "눈에 띈다·눈길을 끈다", "중요한 역할을 한다" to "큰 몫을 한다·힘이 된다", "다양한 측면에서" to "여러 면에서",
            "라고 할 수 있다" to "이다·같다", "것으로 나타났다" to "것으로 드러났다·보였다", "에 대해 알아보았다" to "을 살펴봤다",
            "첫째.{0,30}둘째" to "번호 나열 대신 자연스러운 연결", "요약하자면" to "한마디로·짧게 말해",
        )
        return patterns.mapNotNull { (p, alt) ->
            val m = Regex(p).find(text) ?: return@mapNotNull null
            "'${m.value}' → ${alt.replace(" ", " ")}"
        }
    }

    fun mistakeType(answer: String, solution: String): String {
        val a = answer.replace(" ", ""); val s = solution.replace(" ", "")
        return when {
            a == s -> "정답"
            Regex("\\d+").findAll(a).map { it.value }.toList() != Regex("\\d+").findAll(s).map { it.value }.toList() -> "계산 실수 — 숫자/부호 계산 차이"
            a.contains('=') != s.contains('=') || a.length > s.length * 1.6 -> "조건 누락 또는 불필요한 변형"
            else -> "개념 혼동 — 사용한 공식·정의가 다를 가능성"
        }
    }

    fun feedbackRule(feedback: String): String {
        val f = feedback.trim()
        return when {
            Regex("별로|싫|마음에 안|구려|노잼").containsMatchIn(f) -> "사용자가 '$f'라고 함 — 같은 디자인/방식을 반복하지 말고 다른 대안을 먼저 제안"
            Regex("빠르|느려|렉").containsMatchIn(f) -> "응답·동작 속도를 최우선으로 개선"
            Regex("티 나|ai").containsMatchIn(f) -> "AI 티 나는 상투어·템플릿을 피하고 자연스러운 문체 사용"
            else -> "피드백 반영: $f"
        }
    }

    // #34 payload helper for materials
    fun estimateTokenChars(text: String): Int = text.length
}
