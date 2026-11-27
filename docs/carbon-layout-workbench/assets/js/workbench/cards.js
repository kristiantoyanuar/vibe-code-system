/* §2 Repeated cards */
start(x=>{
  const{V,Vh,side,p,L,N,M,c,G,x0,left}=x;

  /* §2 cards */
  const m=int('cm',1),n=int('cn',1),f=fitCards(m,p,N,c),rows=Math.ceil(n/f.r),cW=f.k*c,cw=cW-2*p;
  $('ccalc').textContent=
`k_min = ceil((m + 2p) / c) = ceil((${m} + ${2*p}) / ${n2(c)}) = ${f.kmin}
r = max{ d : d | ${N}, ${N}/d ≥ ${f.kmin} } = ${f.r}${f.narrow?'   (k_min > N, so r = 1)':''}
k = N / r = ${f.k}
rows = ceil(n / r) = ceil(${n} / ${f.r}) = ${rows}
W = k c = ${n2(cW)},  w = W − 2p = ${n2(cw)}`;
  $('cnote').innerHTML=f.narrow?`<span class="warn">k_min is larger than N. Redesign this content for narrow screens.</span>`:(cw<m?`<span class="warn">Content width ${n2(cw)} is below m = ${m}.</span>`:`Content width ${n2(cw)} is at least m = ${m}.`);
  const cd=dispW($('cdraw'),V),ck=V/cd,cfs=11*ck,rd=Math.min(rows,4),ch=88,gap=16;
  let inner='';
  for(let r=0;r<rd;r++)for(let q=0;q<f.r;q++){const idx=r*f.r+q;if(idx>=n)break;
    const x=left+q*cW,y=64+r*(ch+gap);
    inner+=`<rect class="s-box" x="${x}" y="${y}" width="${cW}" height="${ch}"/><rect class="s-cont" x="${x+p}" y="${y+16}" width="${Math.max(0,cw)}" height="${ch-32}"/>`;
    inner+=`<text class="t-x" x="${x+p+6*ck}" y="${y+16+cfs*1.5}" font-size="${cfs}">${idx===0?`W ${n2(cW)} · w ${n2(cw)}`:`card ${idx+1}`}</text>`}
  const cH=64+rd*(ch+gap)+(rows>rd?30*ck:0);
  if(rows>rd)inner+=`<text class="t-m" x="${left+16*ck}" y="${cH-10*ck}" font-size="${cfs}">+ ${rows-rd} more row${rows-rd>1?'s':''}</text>`;
  $('cdraw').innerHTML=svg(V,side,L,cH,inner,cd,`${n} cards, ${f.r} per row`);

  /* worked examples */
  $('ex').innerHTML='<tr><th class="n">V</th><th class="n">S</th><th class="n">N</th><th class="n">c</th><th class="n">Cards per row</th><th class="n">W</th><th class="n">w</th></tr>'+
   SPEC_EX.map(([v,s])=>{const l=lay(v,s),q=fitCards(m,p,l.N,l.c);return`<tr class="${v===V?'hl':''}"><td class="n">${v}</td><td class="n">${s}</td><td class="n">${l.N}</td><td class="n">${n2(l.c)}</td><td class="n">${q.r}</td><td class="n">${n2(q.k*l.c)}</td><td class="n">${n2(q.k*l.c-2*p)}</td></tr>`}).join('');
  if(m===240&&p===16){
    const ok=SPEC_EX.every(([v,s,N2,c2,r2,W2,w2])=>{const l=lay(v,s),q=fitCards(240,16,l.N,l.c);return l.N===N2&&n2(l.c)===c2&&q.r===r2&&n2(q.k*l.c)===W2&&n2(q.k*l.c-32)===w2});
    $('exnote').innerHTML=(ok?'All five rows match the spec table. ':'<span class="warn">A row differs from the spec table. </span>')+'At V = 1056, three cards could fit, but 3 does not divide 16, so the rule gives two wide cards.'}
  else $('exnote').textContent='The spec table uses m = 240 and gutters (p = 16).';
});
