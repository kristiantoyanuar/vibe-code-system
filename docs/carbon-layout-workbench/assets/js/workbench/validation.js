/* §5 Validation: runs the checks against the values saved from the other pages. */
start(x=>{
  const{p,N,c}=x,chk=[];
  const gi=int('gi',1),gk=int('gk',1),inGrid=gi+gk-1<=N;
  chk.push([inGrid,'Box stays in the grid',`i ≥ 1 and i + k − 1 = ${gi+gk-1} ≤ N = ${N}`]);
  const m=int('cm',1),f=fitCards(m,p,N,c),cw=f.k*c-2*p;
  chk.push([!f.narrow&&cw>=m,'Cards content fits',f.narrow?`k_min = ${f.kmin} exceeds N = ${N}; use the narrow-screen design`:`w = ${n2(cw)} ≥ m = ${m}`]);
  const d=num('sd'),sd=snap(d);
  chk.push([sd!==null&&sd===d,'Spacing is a token',sd===null?`d = ${d} is above 160; make an explicit layout decision`:sd===d?`d = ${d} is in T`:`d = ${d} is not in T; round up to ${sd}`,sd!==null&&sd!==d]);
  const tk=TYPE[+S.tt],step=Array.from({length:14},(_,i)=>i+1).find(n=>Frec(n)===tk[1]);
  chk.push([!!step,'Type size is on the scale',`${tk[0]} uses F = ${tk[1]}, which is step ${step||'none'}`]);
  const h=+S.ch,ct=TYPE[+S.ct],hName=HEIGHTS.find(v=>v[1]===h)[0];
  chk.push([h>=ct[2],'Text fits its control',`h = ${h} (${hName}) ${h>=ct[2]?'≥':'<'} L = ${ct[2]} for ${ct[0]}`]);
  chk.push([true,'Column widths stay fractional',`c = ${n2(c)}; do not round each column to 8 or the total drifts`,true]);
  $('checks').innerHTML=chk.map(([ok,t,d,soft])=>`<li><span class="pill ${ok?'ok':soft?'info':'bad'}">${ok?'pass':soft?'note':'fail'}</span><div>${t}<span class="d">${d}</span></div></li>`).join('');
});
