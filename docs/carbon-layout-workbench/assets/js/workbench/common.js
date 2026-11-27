/* Shared by every page: constants, layout math, saved inputs and the control bar. */
const $=id=>document.getElementById(id);
const n2=v=>+(+v).toFixed(2);
const BP=[['sm',320,4,0],['md',672,8,16],['lg',1056,16,16],['xlg',1312,16,16],['max',1584,16,24]];
const T=[2,4,8,12,16,24,32,40,48,64,80,96,160];
const TYPE=[['label-01',12,16],['body-compact-01',14,18],['body-01',14,20],['heading-03',20,28],['heading-04',28,36],['heading-05',32,40],['heading-06',42,50],['heading-07',54,64]];
const RATIOS=[[1,1],[2,1],[2,3],[3,2],[4,3],[16,9]];
const HEIGHTS=[['xs',24],['sm',32],['md',40],['lg',48],['xl',64],['2xl',80]];
const ROWS=[['xs',24],['sm',32],['md',40],['lg',48],['xl',64]];
const SPEC_EX=[[375,0,4,93.75,1,375,343],[768,0,8,92,2,368,336],[1056,0,16,64,2,512,480],[1440,256,16,72,4,288,256],[1920,256,16,96,4,384,352]];

/* ---- pure math ---- */
function lay(V,S){const[name,,N,M]=BP.filter(b=>b[1]<=V).pop();
  const G=Math.min(V-S,1584),c=(G-2*M)/N,x0=S+Math.max(0,(V-S-1584)/2);
  return{name,N,M,G,c,x0,left:x0+M}}
function fitCards(m,p,N,c){
  const kmin=Math.ceil((m+2*p)/c-1e-9);let r,k,narrow=false;
  if(kmin>N){r=1;k=N;narrow=true}else{for(let d=N;d>=1;d--)if(N%d===0&&N/d>=kmin){r=d;break}k=N/r}
  return{kmin,r,k,narrow}}
const snap=d=>T.find(t=>t>=d)??null;
const Frec=n=>{let f=12;for(let i=2;i<=n;i++)f+=2*(Math.floor((i-2)/4)+1);return f};
const Fdir=n=>{const j=n-1,q=Math.floor(j/4),r=j%4;return 12+2*(q+1)*(2*q+r)};
const SCALE=Array.from({length:14},(_,i)=>i+1);
const ctx=document.createElement('canvas').getContext('2d');
function tw(s){if(S.meas){ctx.font="14px 'IBM Plex Sans',sans-serif";return Math.ceil(ctx.measureText(s).width)}return Math.ceil([...s].length*7.5)}
const int=(id,min)=>{const v=Math.floor(+S[id]);return Number.isFinite(v)?Math.max(min,v):min};

/* ---- svg ---- */
function svg(V,S,L,H,inner,disp,label){
  const k=V/disp,fs=11*k;
  let s=`<svg viewBox="0 0 ${V} ${H}" style="width:${disp}px;max-width:100%" role="img" aria-label="${label}">`;
  s+=`<rect class="s-bg" x="0" y="0" width="${V}" height="${H}"/>`;
  s+=`<rect class="s-mar" x="${S}" y="48" width="${Math.max(0,L.x0-S)}" height="${H-48}"/>`;
  s+=`<rect class="s-mar" x="${L.x0+L.M+L.N*L.c}" y="48" width="${Math.max(0,V-(L.x0+L.M+L.N*L.c))}" height="${H-48}"/>`;
  for(let i=0;i<L.N;i++)s+=`<rect class="s-col" x="${L.left+i*L.c}" y="48" width="${L.c}" height="${H-48}"/>`;
  if(S)s+=`<rect class="s-nav" x="0" y="48" width="${S}" height="${H-48}"/><text class="t-m" x="${12*k}" y="${48+22*k}" font-size="${fs}">Side nav ${S}</text>`;
  s+=`<rect class="s-shell" x="0" y="0" width="${V}" height="48"/><text class="t-w" x="${12*k}" y="${24+fs*.35}" font-size="${fs}">App header 48</text>`;
  return s+inner+`</svg>`}
const dispW=(el,V)=>Math.max(120,Math.min(V,(el.clientWidth||V)-18));

/* ---- saved inputs, shared between pages ---- */
const KEY='carbon-layout-workbench';
const DEFAULTS={V:innerWidth<600?375:1440,Vh:900,nav:true,gut:true,gi:2,gk:4,cm:240,cn:8,ar:5,ak:4,sd:20,tt:2,tl:3,tpt:16,tpb:16,
  ch:40,ct:1,btxt:'Create order',meas:true,tH:0,tT:48,tC:40,tP:48,tG:0,tR:40,tN:30};
function load(){try{return{...DEFAULTS,...JSON.parse(localStorage.getItem(KEY))}}catch(e){return{...DEFAULTS}}}
const S=load();
function save(){try{localStorage.setItem(KEY,JSON.stringify(S))}catch(e){}}
const num=id=>Math.max(0,+S[id]||0);

/* values derived from the control bar */
function ctxNow(){
  const V=+S.V,Vh=+S.Vh,side=S.nav&&V>=1056?256:0,p=S.gut?16:0,L=lay(V,side);
  return{V,Vh,side,p,L,N:L.N,M:L.M,c:L.c,G:L.G,x0:L.x0,left:L.left}}

/* ---- page start: each section script calls start(itsRenderFunction) ---- */
let pageRender=null;
function renderAll(){
  const x=ctxNow();
  $('Vo').textContent=x.V;$('Vho').textContent=x.Vh;
  document.querySelectorAll('#presets button').forEach(b=>b.setAttribute('aria-pressed',+b.dataset.v===x.V));
  $('status').textContent=`breakpoint ${x.L.name} · N ${x.N} · M ${x.M} · S ${x.side} · p ${x.p} · c ${n2(x.c)}`+(S.nav&&x.V<1056?' · side nav only pushes content from 1056 up':'');
  if(pageRender)pageRender(x);
}
function bind(){
  document.querySelectorAll('input,select').forEach(e=>{
    if(e.type==='checkbox')e.checked=!!S[e.id];else e.value=S[e.id];
    e.addEventListener('input',()=>{S[e.id]=e.type==='checkbox'?e.checked:e.value;save();renderAll()})});
}
function start(render,setup){
  pageRender=render;if(setup)setup();
  bind();renderAll();
  document.fonts&&document.fonts.ready.then(renderAll);
}
[375,768,1056,1440,1920].forEach(v=>{const b=document.createElement('button');b.type='button';b.textContent=v;b.dataset.v=v;b.onclick=()=>{$('V').value=v;S.V=v;save();renderAll()};$('presets').append(b)});
addEventListener('resize',renderAll);
/* pick up changes made on another page (back button, other tab) */
addEventListener('pageshow',e=>{if(e.persisted)location.reload()});
