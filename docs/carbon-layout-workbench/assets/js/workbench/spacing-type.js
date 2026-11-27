/* §3 Spacing tokens and type scale */
start(x=>{
  const{V,Vh,side,p,L,N,M,c,G,x0,left}=x;

  /* §3 spacing */
  const d=num('sd'),sd=snap(d);
  $('scalc').textContent=sd===null?`s(d) = min{ t ∈ T : t ≥ ${d} }  →  none\nValues above 160 need an explicit layout decision.`:`s(d) = min{ t ∈ T : t ≥ ${d} } = ${sd}${sd===d?'   (already a token)':''}`;
  $('chips').innerHTML=T.map(t=>`<span class="chip ${t===sd?'on':''}">${t}</span>`).join('');
  const tk=TYPE[+S.tt],lam=int('tl',1),pt=num('tpt'),pb=num('tpb');
  $('tcalc').textContent=`${tk[0]}: F = ${tk[1]}, L = ${tk[2]}\nH_text = λL + P_top + P_bottom = ${lam}×${tk[2]} + ${pt} + ${pb} = ${lam*tk[2]+pt+pb}`;
  const tokenOf=F=>TYPE.filter(t=>t[1]===F).map(t=>t[0]).join(', ');
  $('scale').innerHTML='<tr><th class="n">n</th><th class="n">Recurrence</th><th class="n">Direct form</th><th>Agree</th><th>Tokens at this size</th></tr>'+
   SCALE.map(i=>{const a=Frec(i),b=Fdir(i);return`<tr class="${a===tk[1]?'hl':''}"><td class="n">${i}</td><td class="n">${a}</td><td class="n">${b}</td><td>${a===b?'<span class="pill ok">yes</span>':'<span class="pill bad">no</span>'}</td><td>${tokenOf(a)}</td></tr>`}).join('');
},()=>{
  TYPE.forEach((t,i)=>$('tt').add(new Option(`${t[0]} (${t[1]}/${t[2]})`,i)));
});
