(()=>{

const BP=[['sm',320,4,0],['md',672,8,16],['lg',1056,16,16],['xlg',1312,16,16],['max',1584,16,24]];
const F=[{id:'s1',n:'String 1',str:1},{id:'s2',n:'String 2',str:1},{id:'s3',n:'String 3',str:1},{id:'d',n:'Date'},{id:'o',n:'Options',opt:1}];
const data=[
['PT Sinar Nusantara Abadi','Yogyakarta warehouse','Quarterly maintenance contract, phase 2a','27 Nov 2026'],
['CV Maju Bersama','Sleman branch','Spare parts order for packing line','25 Nov 2026'],
['UD Karya Mandiri','Bantul workshop','Annual calibration visit','21 Nov 2026'],
['PT Cahaya Timur','Solo depot','Forklift inspection and report','18 Nov 2026'],
['Koperasi Tani Makmur','Magelang office','Cold storage rental renewal','12 Nov 2026'],
['CV Anugerah Teknik','Klaten plant','Compressor replacement quote','09 Nov 2026']];
const WD=[100,80,79,78,95];let W=[...WD],tol=5;
const all=Array.from({length:30},(_,i)=>data[i%data.length]);
const $=i=>document.getElementById(i),ctx=document.createElement('canvas').getContext('2d');
const esc=s=>s.replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const num=v=>+v.toFixed(2);
function minW(i,rows){if(i===4)return 40;ctx.font="14px 'IBM Plex Sans'";
 return Math.max(1,...rows.map(r=>Math.ceil($('Lmeas').checked?ctx.measureText(r[i]).width:[...r[i]].length*7.5)))}
function spread(items,N,c){let used=items.reduce((a,f)=>a+f.k,0);
 const el=items.filter(f=>f.str).length?items.filter(f=>f.str):items.filter(f=>!f.opt);
 while(used<N&&el.length){el.reduce((a,b)=>b.m/(b.k*c-32)>a.m/(a.k*c-32)?b:a).k++;used++}}
function div(cls,x,y,w,h,html='',st=''){return `<div class="${cls}" style="left:${x}px;top:${y}px;width:${w}px;height:${h}px;${st}">${html}</div>`}
function render(){
 const V=+$('LV').value,Vh=+$('LH').value,S=$('Lnav').checked&&V>=1056?256:0;
 const [bn,,N,M]=BP.filter(b=>b[1]<=V).pop();
 const G=Math.min(V-S,1584),c=(G-2*M)/N,x0=S+Math.max(0,(V-S-1584)/2),left=x0+M;
 $('LVo').textContent=V;$('LHo').textContent=Vh;
 document.querySelectorAll('#Lpresets button').forEach(b=>b.setAttribute('aria-pressed',+b.dataset.v===V));
 const f=F.map((d,i)=>{const m=minW(i,all);const need=Math.ceil((m+32)/c);return{...d,i,m,need,k:Math.min(N,need)}});
 const sum=f.reduce((a,x)=>a+x.need,0),isT=sum<=N,start=f.map(x=>x.k);
 let h='',rows=[],extra='';
 const ord=[...f].sort((a,b)=>W[b.i]-W[a.i]||a.i-b.i);
 if(isT){spread(f,N,c);let i=1;[...ord].sort((a,b)=>(a.opt||0)-(b.opt||0)).forEach(x=>{x.col=i;x.line=1;i+=x.k})}
 else{rows=weightedRows(ord,N,x=>x.k,x=>W[x.i],tol);
  rows.forEach((r,n)=>{r.sort((a,b)=>(a.opt||0)-(b.opt||0));spread(r,N,c);let i=1;r.forEach(x=>{x.col=i;x.line=n+1;i+=x.k})})}
 const X=x=>left+(x.col-1)*c;
 const cell=(x,text,y,cls='')=>x.opt?`<button class="opt" aria-label="Options" data-menu style="left:${X(x)+16}px;top:${y}px">⋮</button>`
  :`<div class="t ${cls}" style="left:${X(x)+16}px;top:${y}px;width:${x.k*c-32}px" title="${esc(text)}">${esc(text)}</div>`;
 h+=div('a',0,0,V,48,'<div class="t" style="left:16px;top:15px;width:200px;color:#fff;font-weight:600">Demo app</div>','background:#161616');
 if(S)h+=div('a',0,48,S,Vh-48,['Orders','Customers','Reports'].map((t,i)=>div('a',0,16+i*32,S,32,`<div class="t" style="left:16px;top:7px">${t}</div>`,i?'':'background:#e0e0e0;box-shadow:inset 4px 0 #0f62fe')).join(''),'border-right:1px solid #e0e0e0');
 h+=div('a',left+16,48,N*c-32,48,'<div class="t" style="top:15px;width:100%;font-weight:600">Orders</div>');
 if(isT){
  const Hf=184,fit=Math.max(0,Math.floor((Vh-Hf)/40)),shown=Math.min(all.length,fit);
  h+=div('a',left,96,N*c,40,'','background:#e0e0e0');
  f.forEach(x=>{if(!x.opt)h+=cell(x,x.n,107,'hd');h+=div('a box',X(x),96,x.k*c,40+shown*40)});
  for(let r=0;r<shown;r++){const y=136+r*40;h+=div('a',left,y,N*c,40,'','border-bottom:1px solid #e0e0e0');
   f.forEach(x=>h+=cell(x,x.opt?'':all[r][x.i],x.opt?y:y+11))}
  h+=div('a',left,136+shown*40,N*c,48,`<div class="t sec" style="left:16px;top:15px;width:${N*c-32}px">1–${shown} of ${all.length}</div>`,'border-bottom:1px solid #e0e0e0');
  extra=`rows = floor((${Vh} − 184) / 40) = ${fit}\ny_inset = (40 − 18) / 2 = 11`;
 }else{
  const hs=rows.map(r=>r.some(x=>x.opt)?40:18),Hc=32+hs.reduce((a,b)=>a+b,0)+8*(rows.length-1);
  const count=Math.max(1,Math.ceil((Vh-96)/(Hc+8)));
  for(let n=0;n<Math.min(count,all.length);n++){const top=96+n*(Hc+8);h+=div('a',left,top,N*c,Hc,'','background:#f4f4f4');let y=top+16;
   rows.forEach((r,j)=>{r.forEach(x=>{h+=div('a box',X(x),y,x.k*c,hs[j]);
    h+=cell(x,x.opt?'':all[n][x.i],x.opt?y:y+(hs[j]-18)/2,j?'sec':'')});y+=hs[j]+8})}
  extra=`H_card = 16 + (${hs.join(' + ')}) + 8×${rows.length-1} + 16 = ${Hc}`;
 }
 if($('Lgrid').checked)for(let i=0;i<N;i++)h+=div('lcol',left+i*c,48,c,Vh-48,'','border-right:1px solid rgba(15,98,254,.25)');
 const st=$('Lstage');st.innerHTML=h;st.className=$('Lgrid').checked?'dbg':'';
 st.style.width=V+'px';st.style.height=Vh+'px';
 const w=$('Lwrap'),avail=($('plist').clientWidth||innerWidth)-32,sc=$('Lreal').checked?1:Math.min(1,(avail-2)/V);
 st.style.transform=`scale(${sc})`;w.style.height=(Vh*sc+2)+'px';w.style.width=$('Lreal').checked?'100%':(V*sc+2)+'px';w.style.overflow=$('Lreal').checked?'auto':'hidden';
 $('Lmode').textContent=`${isT?'Table':'Stacked cards'} layout · shown at ${Math.round(sc*100)}%`;
 $('Lcalc').textContent=`breakpoint = ${bn}  →  N = ${N}, M = ${M}
S = ${S}
G = min(${V} − ${S}, 1584) = ${G}
c = (${G} − 2×${M}) / ${N} = ${num(c)}
x0 = ${num(x0)}
k = ceil((m + 32) / c)
Σk = ${sum} ${isT?'≤':'>'} N = ${N}  →  ${isT?'table row':'stack'}
${extra}`;
 $('Ltbl').innerHTML='<tr><th>Field</th><th>m</th><th>k start → final</th><th>Line</th><th>Box W</th><th>Content w</th><th>Box X</th><th>Fits?</th></tr>'+
 f.map((x,j)=>`<tr><td>${x.n}</td><td>${x.m}</td><td>${start[j]} → ${x.k}</td><td>${x.line}</td><td>${num(x.k*c)}</td><td>${num(x.k*c-32)}</td><td>${num(X(x))}</td><td>${x.k*c-32>=x.m?'Yes':'No, truncated'}</td></tr>`).join('');
}
$('Lstage').onclick=e=>{const o=e.target.closest('[data-menu]'),old=$('Lmenu');if(old)old.remove();if(!o)return;const m=document.createElement('div');m.id='Lmenu';m.className='a';m.style.cssText=`left:${Math.max(0,parseFloat(o.style.left)-120)}px;top:${parseFloat(o.style.top)+40}px;width:160px;background:#fff;box-shadow:0 2px 6px rgba(0,0,0,.3);z-index:2`;m.innerHTML=['View','Edit','Delete'].map(t=>`<div style="height:40px;padding:11px 16px;line-height:18px">${t}</div>`).join('');$('Lstage').append(m)};
[375,768,1056,1440,1920].forEach(v=>{const b=document.createElement('button');b.className='b';b.textContent=v;b.dataset.v=v;b.onclick=()=>{$('LV').value=v;render()};$('Lpresets').append(b)});
data[0].forEach((v,i)=>{const d=document.createElement('div');d.innerHTML=`<label for="Lf${i}">${F[i].n}</label><input type="text" id="Lf${i}" maxlength="120">`;$('Lfields').append(d);const e=$('Lf'+i);e.value=v;e.oninput=()=>{data[0][i]=e.value;render()}});
F.forEach((d,i)=>{const e=document.createElement('div');e.innerHTML=`<label for="Lw${i}">${d.n} weight</label><input class="num" type="number" id="Lw${i}" value="${W[i]}">`;$('Lweights').append(e);$('Lw'+i).oninput=ev=>{W[i]=+ev.target.value||0;render()}});
$('Ltol').oninput=e=>{tol=+e.target.value;$('Ltolo').textContent=tol;render()};
['V','H','nav','grid','meas','real'].forEach(i=>$('L'+i).addEventListener('input',render));
addEventListener('resize',render);if(innerWidth<600)$('LV').value=375;
document.fonts.ready.then(render);render();

})();
