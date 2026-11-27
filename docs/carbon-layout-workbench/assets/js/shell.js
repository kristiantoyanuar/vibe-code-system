/* App shell shared by every page: header, side nav, previous/next links and the overview cards.
   To add or move a page, edit NAV below. */
(()=>{
const NAV=[
  {group:'Layout',pages:[
    ['layout/grid.html','Grid and box placement','Breakpoints, column width and where a box lands.'],
    ['layout/cards.html','Repeated cards','Cards per row from the smallest usable content width.'],
    ['layout/aspect-ratio.html','Aspect ratio','A fluid box that keeps its ratio as the grid changes.']]},
  {group:'Foundations',pages:[
    ['foundations/spacing-type.html','Spacing and type','Spacing tokens, text block height and the type scale.']]},
  {group:'Components',pages:[
    ['components/controls-table.html','Controls and table fit','Text inset, button width and rows that fit the viewport.']]},
  {group:'Patterns',pages:[
    ['patterns/sales-order-form.html','Sales order form','A form built at runtime from a schema, data and weights.'],
    ['patterns/record-list.html','Record list','A table or stacked cards, positioned by the equations.']]},
  {group:'Checks',pages:[
    ['checks/validation.html','Validation','The spec checks, run against your saved values.']]}
];
const root=document.body.dataset.root||'',cur=document.body.dataset.page;
const link=([href,title])=>`<a href="${root}${href}"${href===cur?' aria-current="page"':''}>${title}</a>`;

const header=document.createElement('header');header.className='sh-header';
header.innerHTML=`<button type="button" class="sh-toggle" aria-controls="sh-nav" aria-label="Menu">&#9776;</button><a class="sh-brand" href="${root}index.html">Carbon Layout <b>Workbench</b></a>`;
const nav=document.createElement('nav');nav.className='sh-nav';nav.id='sh-nav';nav.setAttribute('aria-label','Main');
nav.innerHTML=link(['index.html','Overview'])+NAV.map(g=>`<div class="sh-group"><div class="sh-label">${g.group}</div>${g.pages.map(link).join('')}</div>`).join('');
const skip=document.createElement('a');skip.className='sh-skip';skip.href='#main';skip.textContent='Skip to content';
document.body.prepend(skip,header,nav);

/* side nav: fixed from 1056 up and can be hidden; below that it opens over the page */
const toggle=header.querySelector('button'),wide=matchMedia('(min-width:1056px)'),cls=document.body.classList;
const sync=()=>toggle.setAttribute('aria-expanded',wide.matches?!cls.contains('sh-closed'):cls.contains('sh-open'));
toggle.onclick=()=>{cls.toggle(wide.matches?'sh-closed':'sh-open');sync();dispatchEvent(new Event('resize'))};
addEventListener('keydown',e=>{if(e.key==='Escape'){cls.remove('sh-open');sync()}});
wide.addEventListener('change',()=>{cls.remove('sh-open');sync()});
sync();

const flat=[['index.html','Overview'],...NAV.flatMap(g=>g.pages)];
const pager=document.getElementById('sh-pager'),i=flat.findIndex(p=>p[0]===cur);
if(pager&&i>0)pager.innerHTML=`<a href="${root}${flat[i-1][0]}">&larr; ${flat[i-1][1]}</a>`+(flat[i+1]?`<a href="${root}${flat[i+1][0]}">${flat[i+1][1]} &rarr;</a>`:'');

const over=document.getElementById('sh-overview');
if(over)over.innerHTML=NAV.map(g=>`<section class="sh-section"><h2>${g.group}</h2><ul class="sh-cards">${g.pages.map(([h,t,d])=>`<li><a href="${root}${h}"><b>${t}</b><span>${d}</span></a></li>`).join('')}</ul></section>`).join('');
})();
