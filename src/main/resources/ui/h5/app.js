'use strict';
const pcRole = document.querySelector('meta[name="epc-pc-role"]');
const apiPrefix = pcRole ? '/epc-h5' : '';
const $=id=>document.getElementById(id);const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
let dataRevision='',scopeKey='',models=[],data=null,current='',tab='parts',moduleFilter='',nodeFilter=null,parts=[],limit=60,request=0,active=false;
const cart=window.epcCart.mount($('viewer'));
function closeGate(message){cart.close();active=false;request++;data=null;parts=[];models=[];$('viewer').hidden=true;$('gate').hidden=false;$('gate-message').textContent=message;$('models').replaceChildren();$('results').replaceChildren();$('tree').replaceChildren();$('detail').replaceChildren();}
async function api(path,body){const r=await fetch(apiPrefix + path,{cache:'no-store',...(body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:{})});const d=await r.json();if(!r.ok){if(r.status===401||r.status===403)closeGate(d.error);throw Error(d.error||'读取失败');}return d;}
const photo=(kind,key)=>apiPrefix+'/api/photo?'+new URLSearchParams({kind,key});
function picture(kind,key,label){const item=data?.photos.find(p=>p.kind===kind&&p.key===key);return item?`<img loading="lazy" src="${esc(photo(kind,key))}" alt="${esc(label)}">`:'';}
function listModels(){const q=$('model-search').value.toLowerCase().replace(/\s/g,'');const selected=models.filter(m=>(m.product+' '+m.name).toLowerCase().replace(/\s/g,'').includes(q));$('model-count').textContent=selected.length
  ? `${selected.length} 个机型 · 选择机型开始浏览`
  : models.length ? '没有匹配的机型' : '暂无可浏览机型。机型资料发布到 EPC 后会显示在这里。';$('models').innerHTML=selected.map(m=>`<button class="model-card" data-model="${esc(m.product)}"><span class="model-photo">${m.photo?`<img loading="lazy" src="${esc(photo('model',m.product))}" alt="${esc(m.product)}">`:'EPC'}</span><span class="info"><b>${esc(m.product)}</b><small>${esc(m.name||'电子备件图册')}</small><span class="card-end"><span>${m.versions} 个当前配置</span><span>查看图册 ↗</span></span></span></button>`).join('');if(!selected.length)$('models').innerHTML='<p class="empty">没有找到机型，请调整关键词。</p>';}
async function home(){current='';request++;data=null;$('detail').classList.remove('focus');$('product-view').hidden=true;$('models-view').hidden=false;$('home').hidden=true;try{models=await api('/api/models');if(active)listModels();}catch(e){$('model-count').textContent=e.message;}}
async function showTechnicalNotices(product, sequence) {
  if (!pcRole) return;
  const section = document.createElement('section');
  section.hidden = true;
  section.id = 'product-technical-notices';
  $('product-meta').after(section);
  try {
    const {rows} = await api('/api/tn?' + new URLSearchParams({product}));
    if (sequence !== request || !active || !rows.length) return;
    const heading = document.createElement('h3');
    heading.textContent = '技术通告（TN）';
    section.append(heading);
    for (const {code, title} of rows) {
      const line = document.createElement('p');
      const link = document.createElement('a');
      link.href = apiPrefix + '/api/tn-pdf?' + new URLSearchParams({product, code});
      link.target = '_blank';
      link.rel = 'noopener';
      link.textContent = title ? code + ' · ' + title : code;
      line.append(link);
      section.append(line);
    }
    section.hidden = false;
  } catch (error) {
    if (sequence !== request || !active) return;
    section.textContent = error.message;
    section.hidden = false;
  } finally {
    if (section.hidden) section.remove();
  }
}

async function loadProduct(product){const seq=++request;$('product-technical-notices')?.remove();current=product;$('models-view').hidden=true;$('product-view').hidden=false;$('home').hidden=false;$('product-name').textContent=product;$('product-meta').textContent='';$('product-status').textContent='正在读取图册…';$('results').replaceChildren();$('tree').replaceChildren();$('detail').replaceChildren();$('part-search').value='';moduleFilter='';nodeFilter=null;limit=60;atlasCurrent='root';atlasPositions.clear();$('detail').classList.remove('focus');
try{const d=await api('/api/product?'+new URLSearchParams({product}));if(seq!==request||!active)return;data=d;const indexed=new Map();for(const record of d.records){for(const line of record.lines){const key=line.sku+'\0'+(line.module||'未分类');if(!indexed.has(key))indexed.set(key,{...line,module:line.module||'未分类',configurations:[]});indexed.get(key).configurations.push({version:record.version,variant:record.variant,quantity:line.quantity,unit:line.unit});}}parts=[...indexed.values()];$('product-meta').textContent=`${parts.length} 条备件记录 · ${d.records.length} 个当前配置`;$('detail').innerHTML='<p class="muted">选择备件查看图片、配置用量和替换说明。</p>'+picture('model',product,product);buildAtlas();drawTree();render();void showTechnicalNotices(product,seq);}catch(e){if(seq===request)$('product-status').textContent=e.message;}}
function descendants(id){const ids=new Set([id]);let more=true;while(more){more=false;for(const n of data.nodes)if(ids.has(n.parent)&&!ids.has(n.id)){ids.add(n.id);more=true;}}return data.nodes.filter(n=>ids.has(n.id));}
function moduleNames(){
  return [...new Set([...parts.map(p=>p.module),...data.records.flatMap(r=>r.module_catalog||[])])].sort();
}
function drawTree(){if(!data)return;const nodes=data.nodes;let html='<div class="tree-title">目录导航</div><button class="tree-button" data-all="1">整机 · 全部备件</button>';const used=new Set();function children(parent,seen=new Set()){return nodes.filter(n=>n.parent===parent).sort((a,b)=>a.order-b.order).map(n=>{if(seen.has(n.id))return '';used.add(n.id);const next=new Set([...seen,n.id]);return `<details class="tree-node"><summary>${esc(n.name)}</summary><button class="tree-button" data-node="${esc(n.id)}">查看此目录</button>${children(n.id,next)}</details>`;}).join('');}html+=children('');const mapped=new Set(nodes.flatMap(n=>n.modules||[]));for(const m of moduleNames().filter(m=>!mapped.has(m)))html+=`<button class="tree-button" data-module="${esc(m)}">${esc(m)}</button>`;$('tree').innerHTML=html;}
function filteredParts(){const q=$('part-search').value.trim().toLowerCase();let selected=parts;if(moduleFilter)selected=selected.filter(p=>p.module===moduleFilter);if(nodeFilter){const nodes=descendants(nodeFilter),modules=new Set(nodes.flatMap(n=>n.modules||[])),skus=new Set(nodes.flatMap(n=>n.parts||[]));selected=selected.filter(p=>modules.has(p.module)||skus.has(p.sku));}if(q){const matchedFaults=data.faults.filter(f=>[f.codes,f.symptom,f.module].some(v=>String(v||'').toLowerCase().includes(q)));const skus=new Set(matchedFaults.flatMap(f=>f.materials||[]));selected=selected.filter(p=>[p.sku,p.description,p.name,p.module].some(v=>String(v||'').toLowerCase().includes(q))||skus.has(p.sku));}return selected;}
function renderList(){if(!data||!active)return;document.querySelectorAll('[data-tab]').forEach(b=>b.classList.toggle('selected',b.dataset.tab===tab));$('tree').hidden=tab==='faults';if(tab==='faults'){const q=$('part-search').value.trim().toLowerCase();const list=data.faults.filter(f=>!q||[f.codes,f.symptom,f.module,f.cause,f.checks,...f.materials].some(v=>String(v||'').toLowerCase().includes(q)));$('product-status').textContent=`${list.length} 条故障记录`;$('results').innerHTML=list.slice(0,limit).map(f=>faultHtml(f)).join('')||'<div class="empty">没有匹配的故障信息。</div>';if(list.length>limit)more();return;}const list=filteredParts();$('product-status').textContent=`${moduleFilter||data.nodes.find(n=>n.id===nodeFilter)?.name||'全部目录'} · ${list.length} 条备件记录`;$('results').innerHTML=list.slice(0,limit).map(p=>`<div class="epc-cart-card"><button class="part-card" data-part="${esc(p.sku)}" data-part-module="${esc(p.module)}"><b>${esc(p.sku)}</b><span>${esc(p.description||p.name||'未维护名称')}</span><small>${esc(p.module)} · ${p.configurations.length} 个配置记录 <span>查看详情 →</span></small></button>${window.epcCart.button(p.sku,p.description||p.name)}</div>`).join('')||'<div class="empty">没有符合条件的备件。</div>';if(list.length>limit)more();}
function more(){const button=document.createElement('button');button.className='secondary load-more';button.textContent='加载更多';button.onclick=()=>{limit+=60;render();};$('results').append(button);}
const faultLabels={module:'模块',symptom:'故障现象',cause:'可能原因',checks:'检查与处理'};
function faultHtml(f){return `<details class="fault-card"><summary>${esc(f.codes||'未编故障码')} · ${esc(f.symptom)}</summary>${Object.entries(faultLabels).filter(([k])=>f[k]).map(([k,l])=>`<p><b>${l}</b><br>${esc(f[k])}</p>`).join('')}${f.materials?.length?'<p>相关物料</p>'+f.materials.map(s=>`<button class="fault-material" data-fault-part="${esc(s)}">${esc(s)}</button>`).join(''):''}</details>`;}
function showPart(sku,module){const p=parts.find(p=>p.sku===sku&&(!module||p.module===module));if(!p)return;const d=$('detail');let html=`<button id="detail-close" class="secondary">关闭详情</button><span class="eyebrow">PART DETAIL</span><div class="epc-cart-heading"><h3>${esc(sku)}</h3>${window.epcCart.button(sku,p.description||p.name)}</div><p>${esc(p.description||p.name||'')}</p>${picture('part',sku,sku)}`;const figures=data.photos.filter(i=>i.kind==='module').filter(i=>{try{const k=JSON.parse(i.key);return k[0]===current&&k[1]===p.module;}catch{return false;}}).sort((a,b)=>(JSON.parse(a.key)[2]||1)-(JSON.parse(b.key)[2]||1));if(figures.length)html+='<details><summary>查看模块图片</summary>'+figures.map(i=>`<img loading="lazy" src="${esc(photo('module',i.key))}" alt="${esc(p.module)}">`).join('')+'</details>';html+='<section><h3>配置与用量</h3>'+p.configurations.map(c=>`<p><span class="tag">FRU 版本 ${esc(c.version)}</span>${esc(c.variant||'默认配置')}<br>用量：${esc(c.quantity)} ${esc(c.unit||'')}</p>`).join('')+'</section>';const relations=data.relations.filter(r=>r.a===sku||r.b===sku);if(relations.length){html+='<section><h3>替换关系</h3><p class="muted">请结合方向、机型范围与条件判断适用性。</p>';const nameFor=code=>{const part=parts.find(p=>p.sku===code);return part?.description||part?.name;};for(const r of relations){const scope=r.scope||{};const scopes=scope.products||scope.product||[];html+=`<div class="relation"><p>${esc(r.a)} ${r.type==='both'?'↔':'→'} ${esc(r.b)} ${window.epcCart.replacementButton(r,sku,current,nameFor)}</p><small>${esc({one:'单向替换',both:'双向替换',conditional:'条件替换',bundle:'配套替换'}[r.type]||r.type)}${r.effective_status&&r.effective_status!=='active'?' · 尚未生效':''}</small>${r.condition?`<small>条件：${esc(r.condition)}</small>`:''}${scopes.length?`<small>适用机型：${esc(Array.isArray(scopes)?scopes.join('、'):scopes)}</small>`:''}${scope.range?`<small>范围：${esc(scope.range)}</small>`:''}${scope.description?`<small>适用说明：${esc(scope.description)}</small>`:''}${r.companions?.map(item=>`<small>配套物料：${esc(item.sku)} ${window.epcCart.replacementButton(r,sku,current,nameFor,item)} × ${esc(item.quantity)}</small>`).join('')||''}${r.note?`<small>备注：${esc(r.note)}</small>`:''}</div>`;}html+='</section>';}const faults=data.faults.filter(f=>f.materials.includes(sku)||f.module===p.module||(!parts.some(x=>x.module===f.module)&&String(f.module||'').split(/[,，;；、]/).map(x=>x.trim()).includes(p.module)));if(faults.length)html+='<section><h3>相关故障</h3>'+faults.map(f=>faultHtml(f)).join('')+'</section>';d.innerHTML=html;d.classList.add('focus');$('detail-close').onclick=()=>d.classList.remove('focus');}
$('model-search').oninput=listModels;$('home').onclick=home;$('part-search').oninput=()=>{limit=60;$('detail').classList.remove('focus');render();};document.addEventListener('keydown',e=>{if(e.key==='Escape')$('detail').classList.remove('focus');});
$('models').onclick=e=>{const b=e.target.closest('[data-model]');if(b)loadProduct(b.dataset.model);};document.querySelectorAll('[data-tab]').forEach(b=>b.onclick=()=>{tab=b.dataset.tab;limit=60;render();});$('tree').onclick=e=>{const b=e.target.closest('button');if(!b)return;moduleFilter=b.dataset.module||'';nodeFilter=b.dataset.node||null;document.querySelectorAll('.tree-button').forEach(x=>x.classList.toggle('active',x===b));limit=60;render();};document.addEventListener('click',e=>{const b=e.target.closest('[data-part],[data-fault-part]');if(b)showPart(b.dataset.part||b.dataset.faultPart,b.dataset.partModule);});
async function check(){if(!active)return;try{const status=await api('/api/status');const key=JSON.stringify(status.products);const changed=status.revision!==dataRevision;dataRevision=status.revision;if(key!==scopeKey){scopeKey=key;request++;data=null;$('results').replaceChildren();$('tree').replaceChildren();$('detail').replaceChildren();await home();}else if(changed){const product=current;if(product)await loadProduct(product);else await home();}}catch(e){closeGate(e.message||'连接已中断，请稍后刷新图册。');}}
setInterval(check,10000);document.addEventListener('visibilitychange',()=>{if(!document.hidden)check();});
async function enterCatalog(){const status=await api('/api/status');scopeKey=JSON.stringify(status.products);dataRevision=status.revision;active=true;$('gate').hidden=true;$('viewer').hidden=false;await home();}
$('access-form').onsubmit=async e=>{e.preventDefault();$('access-submit').disabled=true;try{await api('/api/session',{code:$('access-code').value,employee:$('access-employee').value});await enterCatalog();}catch(error){closeGate(error.message||'访问登记失败，请重试。');}finally{$('access-submit').disabled=false;}};
(async()=>{if(pcRole){
  $('access-form').hidden=true;
  $('gate-message').textContent='请使用 PC 账号登录。';
  document.querySelector('footer').textContent='电子备件图册 · 只读查询';
  const badge=document.querySelector('header .pill');
  if(badge)badge.textContent='PC 账号';
  const login=document.createElement('a');
  login.href='/roles/sign-in?next=epc-h5';
  login.textContent='使用 PC 账号登录';
  $('gate-message').after(login);
  try{await enterCatalog();}catch(error){closeGate(error.message);}
  return;
}const code=new URLSearchParams(location.hash.slice(1)).get('invite');if(location.hash)history.replaceState(null,'','/');if(code){$('access-code').value=code;$('gate-message').textContent='邀请码已填入，请填写工号后进入图册。';return;}try{await enterCatalog();}catch(error){closeGate(error.message||'请填写邀请码和工号后进入图册。');}})();

// Touch-first atlas: one hierarchy level at a time, retaining source memberships.
let atlasNodes=new Map(),atlasCurrent='root',atlasPositions=new Map();
function buildAtlas(){
 atlasNodes=new Map([['root',{id:'root',name:current,kind:'model',key:current,parent:null,children:[]}]]);
 const placed=new Set(data.nodes.flatMap(n=>n.parts||[])),used=new Set();
 function add(item,parent){atlasNodes.set(item.id,item);atlasNodes.get(parent).children.push(item.id);}
 function addParts(list,parent){for(const p of list){const id=parent+'|part:'+p.sku; if(atlasNodes.has(id))continue;add({id,parent,kind:'part',key:p.sku,name:p.description||p.name||'未维护名称',module:p.module,children:[]},parent);}}
 function addModule(name,parent){const list=parts.filter(p=>p.module===name&&!placed.has(p.sku));used.add(name);if(!list.length)return;const id=parent+'|module:'+name;add({id,parent,name,kind:'module',key:JSON.stringify([current,name]),children:[]},parent);addParts(list,id);}
 function visit(parent,parentId,seen=new Set()){
  for(const n of data.nodes.filter(n=>n.parent===parent).sort((a,b)=>a.order-b.order)){
   if(seen.has(n.id))continue;const next=new Set([...seen,n.id]),id='node:'+n.id;
   if(atlasNodes.has(id))continue;
   const merged=(n.modules||[]).includes(n.name);
   add({id,parent:parentId,name:n.name,kind:merged?'module':'directory',key:JSON.stringify([current,n.name]),children:[]},parentId);
   visit(n.id,id,next);
   for(const m of n.modules||[]){if(m===n.name){used.add(m);addParts(parts.filter(p=>p.module===m&&!placed.has(p.sku)),id);}else addModule(m,id);}
   addParts(parts.filter(p=>(n.parts||[]).includes(p.sku)),id);
  }
 }
 visit('','root');for(const m of moduleNames())if(!used.has(m))addModule(m,'root');
 if(!atlasNodes.has(atlasCurrent))atlasCurrent='root';
}
function atlasImage(node){
 if(node.kind==='directory')return '';
 let image=picture(node.kind,node.key,node.name);
 if(!image&&node.kind==='module'){const item=data.photos.find(p=>{try{const k=JSON.parse(p.key);return p.kind==='module'&&k[0]===current&&k[1]===node.name;}catch{return false;}});if(item)image=`<img loading="lazy" src="${esc(photo('module',item.key))}" alt="${esc(node.name)}">`;}
 return image;
}
function atlasGo(id,remember=true){
 const node=atlasNodes.get(id);if(!node)return;
 atlasPositions.set(atlasCurrent,window.scrollY);atlasCurrent=id;
 $('detail').classList.remove('focus');$('part-search').value='';moduleFilter='';nodeFilter=null;limit=60;
 if(remember)history.pushState({atlasProduct:current,atlasId:id},'');
 render();window.scrollTo(0,atlasPositions.get(id)||0);
}
function render(){
 if(!data||!active)return;
 document.querySelectorAll('[data-tab]').forEach(b=>b.classList.toggle('selected',b.dataset.tab===tab));
 $('tree').hidden=true;
 const searching=Boolean($('part-search').value.trim());
 $('product-view').classList.toggle('atlas-searching',searching||tab==='faults');
 if(searching||tab==='faults'){
  moduleFilter='';nodeFilter=null;renderList();$('tree').hidden=true;
  if(searching&&tab==='parts')$('results').insertAdjacentHTML('afterbegin','<button class="secondary atlas-clear" data-atlas-clear>返回图册浏览</button>');
  return;
 }
 const node=atlasNodes.get(atlasCurrent)||atlasNodes.get('root');if(!node)return;
 const path=[];for(let n=node;n;n=atlasNodes.get(n.parent))path.unshift(n);
 $('product-status').textContent=node.kind==='part'?'备件详情':`${node.children.length} 个下级项目 · 点击图片逐层查看`;
 const nav=`<nav class="atlas-path" aria-label="当前位置">${path.map((n,i)=>`${i?'<span>›</span>':''}<button data-atlas="${esc(n.id)}" ${n.id===node.id?'disabled aria-current="page"':''}>${esc(n.kind==='part'?n.key:n.name)}</button>`).join('')}</nav>`;
 const back=node.parent?`<button class="secondary atlas-back" data-atlas="${esc(node.parent)}">← 返回 ${esc(atlasNodes.get(node.parent).name)}</button>`:'';
 if(node.kind==='part'){
  $('results').innerHTML=nav+back+'<div id="atlas-part-detail"></div>';
  showPart(node.key,node.module);const d=$('detail');d.classList.remove('focus');
  $('atlas-part-detail').innerHTML=d.innerHTML;d.replaceChildren();return;
 }
 const image=atlasImage(node);
 $('results').innerHTML=nav+back+`<section class="atlas-hero"><div class="atlas-hero-photo">${image||'<span>暂无独立图片，可继续浏览下一级</span>'}</div><h3>${esc(node.name)}</h3><p>${node.kind==='model'?'从模块开始认识这台机器':'选择下方模块或备件，继续确认目标'}</p></section><div class="atlas-grid">`+node.children.slice(0,limit).map(id=>{
 const child=atlasNodes.get(id);const card=`<button class="atlas-card" data-atlas="${esc(id)}"><span class="atlas-photo">${atlasImage(child)||'<span>'+ (child.kind==='directory'?'目录':'暂无图片')+'</span>'}</span><span class="atlas-card-info"><small>${{part:'备件',module:'模块',directory:'目录'}[child.kind]}</small><b>${esc(child.kind==='part'?child.key:child.name)}</b><span>${esc(child.kind==='part'?child.name:child.children.length+' 个下级项目')}</span><em>点击${child.kind==='part'?'确认备件':'进入'} →</em></span></button>`;
 return child.kind==='part'?`<div class="epc-cart-card">${card}${window.epcCart.button(child.key,child.name)}</div>`:card;
 }).join('')+'</div>'+(node.children.length?'':'<p class="empty">当前层级暂无备件资料。</p>');
 if(node.children.length>limit)more();
 $('detail').replaceChildren();
}
document.addEventListener('click',event=>{
 const card=event.target.closest('[data-atlas]');if(card){atlasGo(card.dataset.atlas);return;}
 if(event.target.closest('[data-atlas-clear]')){$('part-search').value='';render();}
});
window.addEventListener('popstate',event=>{if(!active||!data)return;const state=event.state;if(state?.atlasProduct===current&&atlasNodes.has(state.atlasId))atlasGo(state.atlasId,false);else if(atlasCurrent!=='root')atlasGo('root',false);});
const atlasZoom=document.createElement('dialog');atlasZoom.className='atlas-zoom';atlasZoom.innerHTML='<form method="dialog"><button autofocus>关闭大图</button></form><img alt="">';document.body.append(atlasZoom);
document.addEventListener('click',event=>{const img=event.target.closest('.atlas-hero img,#atlas-part-detail img,#detail img');if(!img||!img.naturalWidth)return;atlasZoom.querySelector('img').src=img.src;atlasZoom.querySelector('img').alt=img.alt;atlasZoom.showModal();});
atlasZoom.addEventListener('click',event=>{if(event.target===atlasZoom)atlasZoom.close();});

document.addEventListener('error',event=>{const img=event.target;if(img.tagName!=='IMG'||!img.closest('.atlas-photo,.atlas-hero-photo'))return;const label=document.createElement('span');label.textContent='暂无图片';img.replaceWith(label);},true);
