/* §1–2 Grid and box placement */
start(x=>{
  const{V,Vh,side,p,L,N,M,c,G,x0,left}=x;

  /* §1–2 grid */
  $('gcalc').textContent=
`b = max{ i : V_i ≤ ${V} } = ${L.name}  →  N = ${N}, M = ${M}
G = min(V − S, 1584) = min(${V} − ${side}, 1584) = ${G}
c = (G − 2M) / N = (${G} − ${2*M}) / ${N} = ${n2(c)}
x0 = S + max(0, (V − S − 1584) / 2) = ${n2(x0)}`;
  const gi=int('gi',1),gk=int('gk',1),X=x0+M+(gi-1)*c,W=gk*c,w=W-2*p,inGrid=gi>=1&&gi+gk-1<=N;
  $('bcalc').textContent=
`X = x0 + M + (i − 1)c = ${n2(x0)} + ${M} + ${gi-1}×${n2(c)} = ${n2(X)}
W = k c = ${gk} × ${n2(c)} = ${n2(W)}
w = k c − 2p = ${n2(W)} − ${2*p} = ${n2(w)}
X_content = X + p = ${n2(X+p)}
i + k − 1 = ${gi+gk-1} ${inGrid?'≤':'>'} N = ${N}`;
  $('gnote').textContent=side&&V<1312?`With the side nav open the breakpoint still follows the full viewport, so c is only ${n2(c)} here.`:'';
  const gd=dispW($('gdraw'),V),kk=V/gd,fs=11*kk;
  $('gdraw').innerHTML=svg(V,side,L,132,
    `<rect class="${inGrid?'s-box':'s-bad'}" x="${X}" y="64" width="${W}" height="48"/>`+
    (w>0?`<rect class="s-cont" x="${X+p}" y="72" width="${w}" height="32"/>`:'')+
    `<text class="t-x" x="${X+p+6*kk}" y="${88+fs*.35}" font-size="${fs}">i ${gi} · k ${gk} · W ${n2(W)}</text>`,gd,`Grid with ${N} columns and a box at column ${gi} spanning ${gk}`);
});
