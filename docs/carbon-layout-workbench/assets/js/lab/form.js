const $=i=>document.getElementById(i);
let schema,data,hints,touched=false;
/* ---------- random sales order ---------- */
function generate(seed){
 let a=seed>>>0;
 const R=()=>{a=a+0x6D2B79F5|0;let t=Math.imul(a^a>>>15,1|a);t=t+Math.imul(t^t>>>7,61|t)^t;return((t^t>>>14)>>>0)/4294967296};
 const int=(l,h)=>l+Math.floor(R()*(h-l+1)),pick=x=>x[int(0,x.length-1)],some=(x,p)=>x.filter(()=>R()<p);
 const S=(title,maxLength,ex)=>({s:{type:'string',title,maxLength},v:()=>pick(ex).slice(0,maxLength)});
 const D=title=>({s:{type:'string',format:'date',title},v:()=>`2026-${pick(['11','12'])}-${String(int(1,28)).padStart(2,'0')}`});
 const E=(title,o)=>({s:{type:'string',enum:o,title},v:()=>pick(o)});
 const I=(title,l,h,type='integer')=>({s:{type,title,minimum:l,maximum:h},v:()=>int(l,h)});
 const B=title=>({s:{type:'boolean',title},v:()=>R()<.5});
 const RO=f=>({s:{...f.s,readOnly:true},v:f.v});
 function obj(title,core,opt,p){
  const all={...core,...Object.fromEntries(some(Object.entries(opt),p))},props={},val={};
  for(const[k,f]of Object.entries(all)){props[k]=f.s;val[k]=f.v()}
  return{s:{type:'object',title,properties:props,required:Object.keys(core).filter(k=>!props[k].readOnly&&props[k].type!=='boolean')},v:val};
 }
 const order=obj('Order',{orderNumber:RO(S('Order number',16,['SO-2026-'+int(1000,9999)])),orderDate:D('Order date'),status:E('Status',['Draft','Confirmed','Shipped','Cancelled'])},
  {deliveryDate:D('Delivery date'),salesPerson:S('Sales person',40,['Rina Wulandari','Budi Santoso','Dewi Lestari']),paymentTerms:E('Payment terms',['Cash','Net 14','Net 30','Net 60']),channel:E('Sales channel',['Direct','Distributor','Marketplace']),poReference:S('Customer PO',24,['PO/11/'+int(100,999)]),priority:B('Priority order'),notes:S('Notes',300,['Deliver during office hours.','Call the warehouse before arrival.'])},.6);
 const customer=obj('Customer',{name:S('Customer name',60,['PT Sinar Nusantara Abadi','CV Maju Bersama','UD Karya Mandiri'])},
  {code:S('Customer code',10,['C-00'+int(100,999)]),contact:S('Contact person',40,['Agus Pratama','Siti Rahayu']),city:S('City',30,['Yogyakarta','Sleman','Solo','Magelang']),creditHold:B('Credit hold'),tier:E('Tier',['Standard','Silver','Gold'])},.6);
 const shipping=obj('Shipping',{address:S('Delivery address',200,['Jalan Contoh No. '+int(1,200)+', Sleman'])},
  {method:E('Method',['Pickup','Own fleet','Courier']),instructions:S('Instructions',250,['Use the side gate.']),insured:B('Insured')},.7);
 const item=obj('Item',{product:S('Product',60,['Hydraulic seal kit','Bearing 6204','Conveyor belt 2 m','Air filter']),quantity:I('Qty',1,50),unitPrice:I('Unit price',10000,2000000,'number'),lineTotal:RO(I('Line total',0,1e12,'number'))},
  {sku:S('SKU',12,['SKU-'+int(1000,9999)]),unit:E('Unit',['pcs','box','set']),discountPct:I('Disc %',0,15),warehouse:E('Warehouse',['Bantul','Sleman','Solo'])},.35);
 const make=()=>{const o={};for(const[k,s]of Object.entries(item.s.properties)){
  o[k]=s.enum?pick(s.enum):s.type==='string'?pick({product:['Hydraulic seal kit','Bearing 6204','Conveyor belt 2 m','Air filter'],sku:['SKU-'+int(1000,9999)]}[k]):int(s.minimum,k==='unitPrice'?2000000:s.maximum)}return o};
 const items=Array.from({length:int(1,5)},make);
 const totals=obj('Totals',{subtotal:RO(I('Subtotal',0,1e12,'number')),tax:RO(I('Tax (demo 11%)',0,1e12,'number')),grandTotal:RO(I('Grand total',0,1e12,'number'))},{},0);
 const parts={order,customer,...(R()<.7?{shipping}:{})};
 const schema={$schema:'https://json-schema.org/draft/2020-12/schema',type:'object',title:'Sales order',properties:{},required:['order','customer','items']};
 const data={};
 for(const[k,p]of Object.entries(parts)){schema.properties[k]=p.s;data[k]=p.v}
 schema.properties.items={type:'array',title:'Line items',minItems:1,items:item.s};data.items=items;
 schema.properties.totals=totals.s;data.totals=totals.v;
 const hints={order:{'':['order','customer','shipping','items','totals'],order:['orderNumber','orderDate','status','deliveryDate','paymentTerms','salesPerson','channel','poReference','priority','notes'],customer:['name','code','tier','contact','city','creditHold'],shipping:['address','method','insured','instructions'],items:['sku','product','quantity','unit','unitPrice','discountPct','warehouse','lineTotal'],totals:['subtotal','tax','grandTotal']},
  width:{'items.product':240,'items.quantity':96,'items.discountPct':96,'items.unitPrice':128,'items.lineTotal':128,'items.unit':112,'items.sku':128},computeSalesTotals:true,
  weights:{'order.orderNumber':100,'order.orderDate':95,'order.status':90,'order.deliveryDate':85,'order.paymentTerms':70,'order.notes':20,'customer.name':98,'customer.code':80,'customer.tier':60,'customer.creditHold':75,'shipping.address':65,'shipping.method':55,'shipping.instructions':25,'items.product':94,'items.quantity':92,'items.unitPrice':88,'items.lineTotal':86,'items.unit':70,'items.sku':60,'items.discountPct':55,'items.warehouse':30,'totals.grandTotal':50,'totals.subtotal':45,'totals.tax':44},
  defaultWeight:50,tolerance:5,pinLast:['totals']};
 return{schema,data,hints};
}
/* ---------- engine ---------- */
let overrides={},open=new Set();
const weight=k=>overrides[k]??(hints.weights||{})[k]??hints.defaultWeight??50;
const tolerance=()=>Math.max(0,+(hints.tolerance??5)||0);
const byWeight=(a,b)=>b.w-a.w||a.path.localeCompare(b.path);
function rank(p,path){const props=p.type==='array'?(p.items||{}).properties:p.properties;if(!props)return weight(path);
 return Math.max(-Infinity,...Object.entries(props).map(([k,v])=>rank(v||{},path?path+'.'+k:k)))}
const BP=[[320,4,0],[672,8,16],[1056,16,16],[1312,16,16],[1584,16,24]];
const TYPES=['string','number','integer','boolean'];
const isObj=x=>x&&typeof x==='object'&&!Array.isArray(x);
function ordered(path,props){const o=(hints.order||{})[path]||[];const keys=Object.keys(props);return[...o.filter(k=>keys.includes(k)),...keys.filter(k=>!o.includes(k)).sort()]}
function control(s){
 if(s.enum)return'select';if(s.type==='boolean')return'checkbox';if(s.type==='number'||s.type==='integer')return'number';
 if(s.format==='date')return'date';return s.maxLength>120?'textarea':'text';
}
function minW(s,hk,label){
 const o=(hints.width||{})[hk];if(o)return[o,'UI hint'];
 const c=control(s);let m=c==='select'?Math.max(...s.enum.map(v=>String(v).length))*7.5+64:c==='checkbox'?32:c==='number'||c==='date'?160:c==='textarea'?Infinity:s.maxLength?Math.min(s.maxLength*7.5+32,480):240;
 return[Math.ceil(Math.max(m,label.length*6.5)),'schema + width rule'];
}
const unsupported=s=>!isObj(s)||s.$ref||s.oneOf||s.anyOf||s.allOf||!TYPES.includes(s.type)||(s.enum&&!Array.isArray(s.enum));
function check(s,v,req){
 if(v===undefined||v===null||v==='')return req?'Required':'';
 if(s.type==='string'&&typeof v!=='string')return'Must be text';
 if((s.type==='number'||s.type==='integer')&&(typeof v!=='number'||!isFinite(v)))return'Must be a number';
 if(s.type==='integer'&&!Number.isInteger(v))return'Must be a whole number';
 if(s.type==='boolean'&&typeof v!=='boolean')return'Must be true or false';
 if(s.enum&&!s.enum.includes(v))return'Not an allowed value';
 if(s.maxLength!==undefined&&[...String(v)].length>s.maxLength)return`Max ${s.maxLength} characters`;
 if(s.minLength!==undefined&&[...String(v)].length<s.minLength)return`Min ${s.minLength} characters`;
 if(s.minimum!==undefined&&v<s.minimum)return`Minimum ${s.minimum}`;
 if(s.maximum!==undefined&&v>s.maximum)return`Maximum ${s.maximum}`;
 if(s.format==='date'&&!/^\d{4}-\d{2}-\d{2}$/.test(v))return'Use YYYY-MM-DD';
 return'';
}
function compute(){
 if(!hints.computeSalesTotals||!Array.isArray(data.items)||!isObj(data.totals))return;
 let sub=0;for(const it of data.items){const t=Math.round((+it.quantity||0)*(+it.unitPrice||0)*(1-(+it.discountPct||0)/100));it.lineTotal=t;sub+=t}
 Object.assign(data.totals,{subtotal:sub,tax:Math.round(sub*.11),grandTotal:sub+Math.round(sub*.11)});
}
let bound=[],errors=[],warns=[];
function validateAll(){
 errors=[];
 for(const b of bound){const msg=check(b.s,b.o[b.k],b.req);b.box.classList.toggle('bad',!!msg&&touched);b.err.textContent=touched?msg:'';b.input.setAttribute('aria-invalid',!!msg&&touched);if(msg)errors.push(`${b.path}: ${msg}`)}
 const a=schema.properties&&schema.properties.items;
 if(a&&a.minItems&&(!Array.isArray(data.items)||data.items.length<a.minItems))errors.push(`items: add at least ${a.minItems}`);
}
function el(tag,cls,box,text){const e=document.createElement(tag);if(cls)e.className=cls;if(text!==undefined)e.textContent=text;if(box)Object.assign(e.style,{left:box[0]+'px',top:box[1]+'px',width:box[2]+'px'});$('stage').append(e);return e}
let uid=0;
function field(f,x,y,w){
 const{s,o,k,path,req,ctl}=f,box=el('div','f',[x,y,w]),id='in'+uid++;
 const lab=document.createElement('label');lab.htmlFor=id;lab.textContent=f.label+(req?' *':'');lab.title=f.label;
 const inp=document.createElement(ctl==='select'?'select':ctl==='textarea'?'textarea':'input');inp.id=id;inp.dataset.path=path;
 const v=o[k];
 if(ctl==='select'){const opts=['',...s.enum];if(v!==undefined&&!opts.includes(v))opts.push(v);opts.forEach((t,i)=>inp.add(new Option(String(t),i)));inp.selectedIndex=Math.max(0,opts.indexOf(v));inp.disabled=!!s.readOnly;inp.onchange=()=>set(inp.selectedIndex?opts[inp.selectedIndex]:undefined)}
 else{
  if(ctl!=='textarea')inp.type=ctl;
  if(ctl==='checkbox'){inp.checked=v===true;inp.disabled=!!s.readOnly;inp.onchange=()=>set(inp.checked)}
  else{if(s.readOnly&&ctl==='number'){inp.type='text';inp.value=typeof v==='number'?v.toLocaleString('id-ID'):v??''}else inp.value=v??'';
   inp.readOnly=!!s.readOnly;if(ctl==='number')inp.step=s.type==='integer'?1:'any';
   inp.oninput=()=>set(inp.value===''?undefined:ctl==='number'?+inp.value:inp.value)}
 }
 function set(val){if(val===undefined)delete o[k];else o[k]=val;compute();
  for(const b of bound)if(b.s.readOnly&&b.input.type!=='checkbox'){const n=b.o[b.k];b.input.value=typeof n==='number'?n.toLocaleString('id-ID'):n??''}
  validateAll();$('out').hidden=true;$('jdata').value=JSON.stringify(data,null,2)}
 const err=document.createElement('small');box.append(lab,inp,err);
 bound.push({s,o,k,path,req,box,err,input:inp});
}
function render(){
 const avail=Math.max(320,$('wrap').clientWidth);
 const V=$('auto').checked?Math.min(1920,avail):+$('V').value;$('V').value=V;$('Vo').textContent=V;
 const[,N,M]=BP.filter(b=>b[0]<=V).pop(),G=Math.min(V,1584),c=(G-2*M)/N,left=(V-G)/2+M;
 const st=$('stage');st.textContent='';bound=[];warns=[];uid=0;
 const dec=[];let y=16,mode='none';
 const span=m=>m===Infinity?N:Math.min(N,Math.max(1,Math.ceil((m+32)/c)));
 const heading=t=>{el('div','s',[left+16,y,N*c-32],t);y+=40};
 const H=f=>f.ctl==='textarea'?124:84;
 function spec(s,o,k,path,hk,req){
  if(unsupported(s)){warns.push(`${path}: unsupported schema, not rendered`);return null}
  const label=String(s.title||k),[m,src]=minW(s,hk,label);
  return{s,o,k,path,req,label,m,src,ctl:control(s),k0:span(m),w:weight(hk),hk};
 }
 function pack(list){const rows=weightedRows([...list].sort(byWeight),N,f=>f.k0,f=>f.w,tolerance());for(const r of rows){let u=0;for(const f of r){f.col=u;u+=f.k0}}return rows}
 function flow(list){for(const row of pack(list)){for(const f of row){field(f,left+f.col*c+16,y,f.k0*c-32);dec.push([f.path,f.ctl,f.src,f.m,f.k0,f.w,'shown'])}y+=Math.max(...row.map(H))+8}}
 function group(s,o,path,title){
  if(!isObj(o)){warns.push(`${path||'root'}: data is not an object`);return}
  const props=s.properties||{},req=s.required||[];
  Object.keys(o).filter(k=>!(k in props)).forEach(k=>warns.push(`${path?path+'.':''}${k}: in data but not in schema (kept, not shown)`));
  if(title){heading(title)}
  const run=[],sections=[];
  for(const k of ordered(path,props)){
   const p=props[k],pp=path?path+'.'+k:k;
   if(p&&((p.type==='object'&&p.properties)||(p.type==='array'&&p.items&&p.items.properties)))sections.push({k,p,pp});
   else{const f=spec(p,o,k,pp,pp,req.includes(k));if(f)run.push(f)}
  }
  flow(run);
  const last=x=>(hints.pinLast||[]).includes(x.pp)?1:0;
  sections.sort((a,b)=>last(a)-last(b)||rank(b.p,b.pp)-rank(a.p,a.pp)||a.pp.localeCompare(b.pp));
  for(const{k,p,pp}of sections){
   if(p.type==='object'){if(o[k]===undefined)o[k]={};group(p,o[k],pp,p.title||k)}
   else{if(o[k]===undefined)o[k]=[];lines(p,o[k],pp)}
   y+=16;
  }
 }
 function lines(s,arr,path){
  if(!Array.isArray(arr)){warns.push(`${path}: data is not an array`);return}
  heading(s.title||path);
  const props=s.items.properties,req=s.items.required||[],keys=ordered(path,props),editable=!s.readOnly;
  const cols=i=>keys.map(k=>spec(props[k],arr[i]||{},k,`${path}[${i}].${k}`,`${path}.${k}`,req.includes(k))).filter(Boolean);
  const proto=cols(0).sort(byWeight),act=Math.ceil((80+32)/c),btn=editable?act:0;
  let keep=proto,moreK=0,table=proto.reduce((a,f)=>a+f.k0,0)+btn<=N;
  if(!table){moreK=act;const must=proto.filter(f=>f.req);let used=btn+moreK+must.reduce((a,f)=>a+f.k0,0);
   if(used<=N){const set=new Set(must);let rest=proto.filter(f=>!f.req);
    while(rest.length){const top=rest[0],j=rest.findIndex(f=>used+f.k0<=N&&top.w-f.w<=tolerance());if(j<0)break;const f=rest.splice(j,1)[0];set.add(f);used+=f.k0}
    keep=proto.filter(f=>set.has(f));table=keep.length>0}
   if(!table){keep=proto;moreK=0}}
  mode=table?(moreK?'table with row details':'table'):'cards';
  const ks=keep.map(f=>f.k0);
  if(table){let spare=N-btn-moreK-ks.reduce((a,b)=>a+b,0);const grow=keep.map((f,i)=>i).filter(i=>keep[i].ctl==='text');while(spare>0&&grow.length){const i=grow.reduce((a,b)=>keep[b].m/(ks[b]*c-32)>keep[a].m/(ks[a]*c-32)?b:a);ks[i]++;spare--}}
  const keys2=keep.map(f=>f.k);
  proto.forEach(f=>{const i=keys2.indexOf(f.k);dec.push([`${path}[].${f.k}`,f.ctl,f.src,f.m,i>=0&&table?ks[i]:f.k0,f.w,!table?'card':i>=0?'column':'row details'])});
  const remove=(i,x,yy,w)=>{if(!editable)return;const b=el('button','act',[x,yy,w],'Remove');b.setAttribute('aria-label','Remove item '+(i+1));b.disabled=arr.length<=(s.minItems||0);if(b.disabled)b.style.color='#8d8d8d';b.onclick=()=>{arr.splice(i,1);open=new Set();compute();render()}};
  const put=list=>{for(const row of pack(list)){row.forEach(f=>field(f,left+f.col*c+16,y,f.k0*c-32));y+=Math.max(...row.map(H))+8}};
  arr.forEach((_,i)=>{
   if(!isObj(arr[i])){warns.push(`${path}[${i}]: not an object`);return}
   const all=cols(i),by=Object.fromEntries(all.map(f=>[f.k,f]));
   if(table){const fs=keys2.map(k=>by[k]),hidden=all.filter(f=>!keys2.includes(f.k));let col=0;fs.forEach((f,j)=>{field(f,left+col*c+16,y,ks[j]*c-32);col+=ks[j]});
    const key=path+i,bad=touched&&hidden.some(f=>check(f.s,f.o[f.k],f.req));if(bad)open.add(key);
    if(moreK){const b=el('button','act',[left+col*c,y+24,moreK*c],(open.has(key)?'Less':'More')+` (${hidden.length})`);b.setAttribute('aria-expanded',open.has(key));b.setAttribute('aria-label',`Details for item ${i+1}`);b.dataset.more=i;b.onclick=()=>{open.has(key)?open.delete(key):open.add(key);render();const n=$('stage').querySelector(`[data-more="${i}"]`);if(n)n.focus()};col+=moreK}
    remove(i,left+col*c,y+24,btn*c);y+=Math.max(...fs.map(H))+8;
    if(moreK&&open.has(key))put(hidden);
    el('div','line',[left+16,y,N*c-32]);y+=8}
   else{el('div','s',[left+16,y,N*c-32],'Item '+(i+1)).style.fontSize='14px';remove(i,left+(N-btn)*c,y-6,btn*c);y+=40;put(all);el('div','line',[left+16,y,N*c-32]);y+=16}
  });
  if(editable){const b=el('button','btn g',[left+16,y,160],'Add item');b.style.position='absolute';b.disabled=s.maxItems!==undefined&&arr.length>=s.maxItems;
   b.onclick=()=>{arr.push({});compute();render()};y+=48}
 }
 try{compute();group(schema,data,'',null)}catch(e){warns.push('Could not build the form: '+e.message)}
 const h=y+16;
 if($('grid').checked)for(let i=0;i<N;i++){const g=el('div','col',[left+i*c,0,c]);st.prepend(g);g.style.height=h+'px'}
 st.className=$('grid').checked?'dbg':'';
 const sc=Math.min(1,avail/V);Object.assign(st.style,{width:V+'px',height:h+'px',transform:`scale(${sc})`});
 Object.assign($('size').style,{width:V*sc+'px',height:h*sc+'px'});
 validateAll();
 $('warn').textContent=warns.join(' · ');
 $('info').textContent=`N = ${N}, M = ${M}, c = ${+c.toFixed(2)} · line items: ${mode} · ${bound.length} inputs · scale ${Math.round(sc*100)}%`;
 const t=$('dec');t.textContent='';[['Field','Control','Width from','m','k','Weight','Placement'],...dec].forEach((r,i)=>{const tr=t.insertRow();r.forEach(v=>{const cell=document.createElement(i?'td':'th');cell.textContent=v===Infinity?'full row':v;tr.append(cell)})});
}
function weightPanel(){
 const box=$('wlist');box.textContent='';const keys=[];
 (function walk(s,p){for(const[k,v]of Object.entries(s.properties||{})){const q=p?p+'.'+k:k;if(v&&v.properties)walk(v,q);else if(v&&v.items&&v.items.properties)walk(v.items,q);else keys.push(q)}})(schema,'');
 keys.sort((a,b)=>weight(b)-weight(a)||a.localeCompare(b));
 for(const k of keys){const l=document.createElement('label');l.className='w';const t=document.createElement('span');t.textContent=k;const i=document.createElement('input');i.type='number';i.className='num';i.value=weight(k);i.dataset.w=k;i.onchange=()=>{if(i.value==='')delete overrides[k];else overrides[k]=+i.value;i.value=weight(k);render()};l.append(t,i);box.append(l)}
 $('tol').value=tolerance();$('tolo').textContent=tolerance();
}
function show(){weightPanel();$('jschema').value=JSON.stringify(schema,null,2);$('jdata').value=JSON.stringify(data,null,2);$('jhints').value=JSON.stringify(hints,null,2)}
function load(seed){({schema,data,hints}=generate(seed));open=new Set();touched=false;$('seed').value=seed;$('out').hidden=true;compute();show();render()}
$('rand').onclick=()=>load(Math.floor(Math.random()*1e6));
$('seed').onchange=()=>load(+$('seed').value||0);
$('check').onclick=()=>{touched=true;render();const o=$('out');o.hidden=false;
 const all=[...errors,...warns.filter(w=>!w.includes('kept, not shown'))];
 o.textContent=all.length?`${all.length} problem(s):\n${all.join('\n')}`:'No problems found by the browser checks. A server must still validate.\n\n'+JSON.stringify(data,null,2);o.scrollIntoView({block:'nearest'})};
$('apply').onclick=()=>{try{const s=JSON.parse($('jschema').value),d=JSON.parse($('jdata').value),h=JSON.parse($('jhints').value);if(!isObj(s)||!isObj(d)||!isObj(h))throw Error('each box must hold a JSON object');schema=s;data=d;hints=h;overrides={};open=new Set();touched=false;$('out').hidden=true;render();show()}catch(e){$('warn').textContent='JSON not applied: '+e.message}};
$('tol').oninput=e=>{hints.tolerance=+e.target.value;$('tolo').textContent=hints.tolerance;$('jhints').value=JSON.stringify(hints,null,2);render()};
$('wreset').onclick=()=>{overrides={};({hints:{weights:hints.weights}}=generate(+$('seed').value||0));hints.tolerance=5;show();render()};
$('V').oninput=()=>{$('auto').checked=false;render()};$('auto').onchange=render;$('grid').onchange=render;
let lastW=0;new ResizeObserver(()=>{const w=$('wrap').clientWidth;if(w&&w!==lastW){lastW=w;if(schema)render()}}).observe($('wrap'));
load(Math.floor(Math.random()*1e6));
