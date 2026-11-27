/* §4 Controls, buttons and table fit */
start(x=>{
  const{V,Vh,side,p,L,N,M,c,G,x0,left}=x;

  /* §4 control inset */
  const h=+S.ch,ct=TYPE[+S.ct],inset=(h-ct[2])/2,hName=HEIGHTS.find(x=>x[1]===h)[0];
  $('ycalc').textContent=`y_inset = (h − L) / 2 = (${h} − ${ct[2]}) / 2 = ${n2(inset)}${h<ct[2]?'\nh < L: the text does not fit this control':''}`;
  const t=tw(S.btxt||''),bw=t+80;
  $('bwcalc').textContent=`t = ${t}  (${S.meas?'measured':'7.5 px per character'})\nW_button = t + 80 = ${bw}`;
  $('bdraw').innerHTML=`<div class="demo-btn" style="width:${bw}px;height:${h}px"><span class="l">${(S.btxt||'').replace(/[&<>]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;'}[c]))}</span><span class="r" style="width:64px"></span></div>`;

  /* table fit */
  const th=num('tH'),tb=num('tT'),tc=num('tC'),tp=num('tP'),tg=num('tG'),rh=+S.tR,tn=int('tN',0);
  const Hf=48+th+tb+tc+tp+tg,fit=Math.max(0,Math.floor((Vh-Hf)/rh)),shown=Math.min(tn,fit);
  $('tfcalc').textContent=
`H_f = 48 + ${th} + ${tb} + ${tc} + ${tp} + ${tg} = ${Hf}
R_fit = max(0, floor((V_h − H_f) / h)) = floor((${Vh} − ${Hf}) / ${rh}) = ${fit}
R_shown = min(n, R_fit) = min(${tn}, ${fit}) = ${shown}`+(fit===0?'\nR_fit is 0: let the page scroll.':'');
  const seg=(label,v,cls)=>v>0?`<div class="${cls}" style="height:${Math.max(16,Math.min(v,64))}px"><span>${label}</span><span>${v}</span></div>`:'';
  $('budget').innerHTML=seg('App header',48,'fx')+seg('Page title',th,'fx')+seg('Toolbar',tb,'fx')+seg('Column header',tc,'fx')+seg('Gaps',tg,'fx')+
    `<div class="rows" style="height:${Math.max(24,Math.min(Math.max(0,Vh-Hf),160))}px"><span>${shown} of ${tn} rows × ${rh}</span><span>${Math.max(0,Vh-Hf-tp)}</span></div>`+seg('Pagination',tp,'fx');
},()=>{
  TYPE.forEach((t,i)=>$('ct').add(new Option(`${t[0]} (${t[1]}/${t[2]})`,i)));
  HEIGHTS.forEach(([n,v])=>$('ch').add(new Option(`${n} · ${v}`,v)));
  ROWS.forEach(([n,v])=>$('tR').add(new Option(`${n} · ${v}`,v)));
});
