/* §2 Fluid box with an aspect ratio */
start(x=>{
  const{V,Vh,side,p,L,N,M,c,G,x0,left}=x;

  /* aspect */
  const ak=int('ak',1),[aa,ab]=RATIOS[+S.ar],aW=ak*c,aH=aW*ab/aa,aOk=ak<=N;
  $('acalc').textContent=
`W = k c = ${ak} × ${n2(c)} = ${n2(aW)}
H = W × b / a = ${n2(aW)} × ${ab} / ${aa} = ${n2(aH)}`+(aOk?'':`\nk = ${ak} is larger than N = ${N}`);
  $('adraw').innerHTML=`<svg viewBox="0 0 ${aW} ${aH}" style="width:${Math.min(aW,Math.max(120,($('adraw').clientWidth||aW)-18))}px;max-width:100%;max-height:300px" role="img" aria-label="Box ${aa}:${ab}"><rect class="${aOk?'s-box':'s-bad'}" x="0" y="0" width="${aW}" height="${aH}"/><line x1="0" y1="0" x2="${aW}" y2="${aH}" stroke="var(--accent)" stroke-opacity=".35" vector-effect="non-scaling-stroke"/><line x1="${aW}" y1="0" x2="0" y2="${aH}" stroke="var(--accent)" stroke-opacity=".35" vector-effect="non-scaling-stroke"/></svg>`;
},()=>{
  RATIOS.forEach(([a,b],i)=>$('ar').add(new Option(`${a}:${b}`,i)));
});
