/* EPC presentation directories; never writes to Service BOM. */
(()=>{
 'use strict';
 const esc=value=>String(value??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
 const sort=(a,b)=>a.order-b.order||a.name.localeCompare(b.name);
 window.epcDirectoryTree=(nodes,modules,render,filtered,renderPart,expand=false,collapsed=false,renderSummary=null)=>{
  const used=new Set(),placed=new Set(nodes.flatMap(n=>n.parts||[])),all=new Map();
  for(const parts of modules.values())for(const part of (parts instanceof Map?parts.values():parts))all.set(part.sku,part);
  const visible=new Map([...modules].map(([m,parts])=>[m,parts instanceof Map?new Map([...parts].filter(([sku])=>!placed.has(sku))):parts.filter(p=>!placed.has(p.sku))]));
  const visit=parent=>nodes.filter(n=>n.parent===parent).sort(sort).map(n=>{
   let direct='';
   const own=(n.modules||[]).filter(m=>visible.has(m)).map(m=>{used.add(m);const parts=visible.get(m);if(parts.size===0||parts.length===0)return '';if(n.name===m&&renderPart){direct+=[...parts.values()].map(renderPart).join('');return '';}return render(m,parts);}).join('');
   const singles=(n.parts||[]).filter(sku=>all.has(sku)).map(sku=>renderPart?renderPart(all.get(sku)):render('独立挂接',new Map([[sku,all.get(sku)]]))).join('');
   const children=visit(n.id);
   return filtered&&!own&&!children&&!singles&&!direct?'':`<details class="manual-module" ${!collapsed&&(filtered||expand)?'open':''}>${renderSummary?renderSummary(n):`<summary>${esc(n.name)}</summary>`}<div class="manual-parts">${own}${children}${direct}${singles}</div></details>`;
  }).join('');
  const tree=visit(''),rest=[...visible].filter(([m,parts])=>!used.has(m)&&(parts instanceof Map?parts.size:parts.length)).map(([m,parts])=>render(m,parts)).join('');
  return tree+rest;
 };
 const container=document.getElementById('directory-editor-host');if(!container)return;
 container.innerHTML=`<p id="directory-status" role="status">输入机器型号或名称查询，再选择机型。</p><div data-candidates class="directory-actions"></div><section data-editor hidden>
 <h2 data-title></h2><p class="sub">左侧维护目录，右侧查看结构。目录和模块独立维护，物料继续由 SBOM 自动读取。未保存的草稿在本次页面内切换机型时保留。</p>
 <div class="directory-actions"><button type="button" data-action="add" class="outline">新增根目录</button><button type="button" data-action="preview" class="outline">校验并预览</button><button type="button" data-action="save" class="primary" disabled>确认保存</button><span data-dirty></span></div><div data-pending-move class="directory-pending-move" hidden><span data-pending-label></span><button type="button" class="primary" data-action="apply-drop">确认移动</button><button type="button" class="outline" data-action="cancel-drop">取消</button></div>
 <div class="directory-tabs" role="tablist" aria-label="结构维护模式"><button type="button" id="directory-tab-visual" role="tab" aria-selected="true" aria-controls="directory-panel-visual" data-directory-tab="visual">可视化调整</button><button type="button" id="directory-tab-batch" role="tab" aria-selected="false" aria-controls="directory-panel-batch" tabindex="-1" data-directory-tab="batch">批量操作</button><button type="button" id="directory-tab-excel" role="tab" aria-selected="false" aria-controls="directory-panel-excel" tabindex="-1" data-directory-tab="excel">批量上传维护</button></div>
 <div class="directory-layout"><section><section id="directory-panel-visual" role="tabpanel" aria-labelledby="directory-tab-visual" data-directory-panel="visual"><h3>可视化目录</h3><p class="sub">上移、下移调整同级顺序。仅通过⠿手柄拖动，放入高亮投放框后须确认移动；也可用移动按钮选择目标。目录名称可直接修改。</p><div data-visual></div><p data-empty>尚未维护目录，可新增根目录或使用 Excel 批量导入。</p></section><section id="directory-panel-batch" role="tabpanel" aria-labelledby="directory-tab-batch" data-directory-panel="batch" hidden><h3>目录属性与批量选择</h3><div class="table-wrap"><table class="table directory-node-table"><thead><tr><th>选择</th><th>目录名称</th><th>上级目录</th><th>排序</th><th>关联的 SBOM 模块</th><th>操作</th></tr></thead><tbody data-node-rows></tbody></table></div>

 <div class="directory-batch"><h3>批量操作</h3><label class="field">目标上级<select data-move-target></select></label><button type="button" data-action="move" class="outline">移动选中目录</button>
 <label class="field">SBOM 模块（可多选）<select data-batch-modules multiple size="5"></select></label><label class="field">挂接目录<select data-bind-target></select></label><button type="button" data-action="bind" class="outline">批量挂接</button><button type="button" data-action="unbind" class="outline">解除所选模块挂接</button></div>
 </section><section id="directory-panel-excel" role="tabpanel" aria-labelledby="directory-tab-excel" data-directory-panel="excel" hidden><div class="directory-batch"><h3>Excel 批量维护</h3><a data-export class="outline">下载模板／现有目录</a><label class="field">选择 Excel<input data-file type="file" accept=".xlsx"></label><button type="button" data-action="import" class="outline">上传并预览</button><p class="sub">填写层级标识和目录名称：. 为整机下第一层，.. 为第二层，最多五层；下级紧接上级填写，同级按文件行序排列，无需填写排序号和目录标识。Excel 支持层级筛选，上传读取全部行（含筛选隐藏行）。同一路径复用已有节点；新路径自动创建。挂接目标可填唯一名称或完整路径，留空表示解除挂接。文件未出现的内容保留。导入将替换当前机型的未保存草稿，请先保存需要保留的修改。</p></div></section></section>
 <section><h3>目录树预览</h3><div data-tree></div><h3>本次变更</h3><div data-changes>尚未校验。</div></section></div>
 </section>`;
 const $=selector=>container.querySelector(selector),input=document.getElementById('directory-model'),form=document.getElementById('directory-query-form');
 function switchMode(mode){
  container.querySelectorAll('[data-directory-tab]').forEach(tab=>{const active=tab.dataset.directoryTab===mode;tab.setAttribute('aria-selected',String(active));tab.tabIndex=active?0:-1;});
  container.querySelectorAll('[data-directory-panel]').forEach(panel=>panel.hidden=panel.dataset.directoryPanel!==mode);
 }
 container.querySelectorAll('[data-directory-tab]').forEach(tab=>tab.addEventListener('click',()=>switchMode(tab.dataset.directoryTab)));
 container.querySelector('.directory-tabs').addEventListener('keydown',event=>{
  if(!['ArrowLeft','ArrowRight','Home','End'].includes(event.key))return;
  event.preventDefault();const tabs=[...container.querySelectorAll('[data-directory-tab]')],index=tabs.indexOf(event.target);if(index<0)return;
  const next=event.key==='Home'?0:event.key==='End'?tabs.length-1:(index+(event.key==='ArrowRight'?1:tabs.length-1))%tabs.length;
  switchMode(tabs[next].dataset.directoryTab);tabs[next].focus();
 });
 const status=document.getElementById('directory-status');
 let dragging=null,pendingMove=null;
 let product='',revision=0,nodes=[],original=[],modules=new Map(),seq=0,timer,busy=false,dirty=false,validated=null,selected=new Set();
 const drafts=new Map();
 const clone=x=>JSON.parse(JSON.stringify(x));
 async function api(url,data){const response=await fetch(url,data?{method:'POST',headers:{'Content-Type':'application/json','X-Tool-Token':document.querySelector('meta[name="tool-token"]').content},body:JSON.stringify(data)}:{cache:'no-store'});const result=await response.json();if(!response.ok)throw Error(result.error||'目录请求失败');return result;}
 function changed(){cancelDrop();dirty=true;validated=null;$('[data-action="save"]').disabled=false;$('[data-dirty]').textContent='有未保存修改';$('[data-changes]').textContent='可先预览；确认保存时会自动校验。';}
 function descendants(id){const result=new Set([id]);let added=true;while(added){added=false;for(const n of nodes)if(result.has(n.parent)&&!result.has(n.id)){result.add(n.id);added=true;}}return result;}
 function path(id){const names=[],seen=new Set();while(id&&!seen.has(id)){seen.add(id);const n=nodes.find(x=>x.id===id);if(!n)break;names.unshift(n.name);id=n.parent;}return names.join(' / ');}
 function options(value='',excluded=new Set(),root=true){return (root?'<option value="">机型根目录</option>':'<option value="">请选择目录</option>')+nodes.filter(n=>!excluded.has(n.id)).map(n=>`<option value="${esc(n.id)}" ${n.id===value?'selected':''}>${esc(path(n.id))}</option>`).join('');}
 function moveOptions(kind,key){
  const excluded=kind==='node'?descendants(key):new Set();
  const source=kind==='module'?nodes.find(n=>n.name===key&&n.modules.includes(key)):null;
  if(source)for(const id of descendants(source.id))excluded.add(id);
  const choices=options('',excluded);
  return choices+[...modules.keys()].filter(m=>!(kind==='module'&&m===key)&&!nodes.some(n=>n.name===m&&n.modules.includes(m))&&!nodes.some(n=>excluded.has(n.id)&&n.modules.includes(m))).map(m=>`<option value="@module:${esc(encodeURIComponent(m))}">现有模块 / ${esc(m)}</option>`).join('');
 }
 function resolveTarget(target){
  if(!target.startsWith('@module:'))return target;
  const module=decodeURIComponent(target.slice(8));
  if(!modules.has(module))throw Error('目标模块已不存在，请重新加载');
  const existing=nodes.find(n=>n.name===module&&n.modules.includes(module));
  if(existing)return existing.id;
  const owner=nodes.find(n=>n.modules.includes(module));
  if(owner)owner.modules=owner.modules.filter(m=>m!==module);
  const node={id:requestId(),name:module,parent:owner?.id||'',order:nodes.length,modules:[module],parts:[]};
  nodes.push(node);return node.id;
 }
 function moduleOptions(chosen=[]){const all=new Set([...modules.keys(),...chosen]);return [...all].sort().map(m=>`<option value="${esc(m)}" ${chosen.includes(m)?'selected':''}>${esc(m)}${modules.has(m)?'':'（SBOM已不存在）'}</option>`).join('');}
 function drawTree(refreshVisual=true){
  const material=(m,parts)=>`<details><summary>${esc(m)}（${parts.length} 条物料）</summary><ul>${parts.map(p=>`<li>${esc(p.sku)} ${esc(p.description||p.name||'')}</li>`).join('')}</ul></details>`;
  $('[data-tree]').innerHTML=window.epcDirectoryTree(nodes,modules,material,false,p=>`<div>${esc(p.sku)} ${esc(p.description||p.name||'')}</div>`)||'<p>当前无目录和模块。</p>';
  if(refreshVisual)drawVisual();
 }
 function drawVisual(){
  const placed=new Set(nodes.flatMap(n=>n.parts||[])),used=new Set(),all=new Map();for(const parts of modules.values())for(const p of parts)all.set(p.sku,p);
  const part=(p,module='')=>`<div class="directory-drag-part"><span role="button" tabindex="0" class="directory-drag-handle" draggable="false" data-drag-kind="part" data-drag-key="${esc(p.sku)}" aria-label="拖动物料 ${esc(p.sku)}">⠿</span> <b>${esc(p.sku)}</b> ${esc(p.description||p.name||'')}<button type="button" data-action="part-move" data-sku="${esc(p.sku)}" title="选择目标目录移动物料">移动</button></div>`;
  const group=m=>{used.add(m);const parts=(modules.get(m)||[]).filter(p=>!placed.has(p.sku));return `<details class="directory-drag-module"><summary><span role="button" tabindex="0" class="directory-drag-handle" draggable="false" data-drag-kind="module" data-drag-key="${esc(m)}" aria-label="拖动模块 ${esc(m)}">⠿</span> ${esc(m)}（${parts.length}）<button type="button" data-action="module-move" data-module="${esc(m)}">移动模块</button><button type="button" data-action="module-up" data-module="${esc(m)}">上移</button><button type="button" data-action="module-down" data-module="${esc(m)}">下移</button></summary>${parts.map(p=>part(p,m)).join('')}<div class="directory-drop-hint" data-drop="@module:${esc(encodeURIComponent(m))}">放入模块 ${esc(m)}</div></details>`;};
  const visit=parent=>nodes.filter(n=>n.parent===parent).sort(sort).map(n=>`<details open class="directory-drop-node"><summary><span role="button" tabindex="0" class="directory-drag-handle" draggable="false" data-drag-kind="node" data-drag-key="${esc(n.id)}" aria-label="拖动目录 ${esc(n.name)}">⠿</span> <input data-visual-name="${esc(n.id)}" aria-label="目录名称 ${esc(n.name)}" value="${esc(n.name)}"><button type="button" data-action="child" data-node-id="${esc(n.id)}">新增下级</button><button type="button" data-action="node-move" data-node-id="${esc(n.id)}">移动组</button><button type="button" data-action="up" data-node-id="${esc(n.id)}">上移</button><button type="button" data-action="down" data-node-id="${esc(n.id)}">下移</button><button type="button" data-action="delete" data-node-id="${esc(n.id)}">删除</button></summary><div class="directory-drop-content">${n.modules.filter(m=>m!==n.name).map(group).join('')}${visit(n.id)}${n.modules.filter(m=>m===n.name).map(m=>(used.add(m),(modules.get(m)||[]).filter(p=>!placed.has(p.sku)).map(p=>part(p,m)).join(''))).join('')}${(n.parts||[]).filter(sku=>all.has(sku)).map(sku=>part(all.get(sku))).join('')}<p class="directory-drop-hint" data-drop="${esc(n.id)}">放入目录 ${esc(n.name)}</p></div></details>`).join('');
  const tree=visit('');
  $('[data-visual]').innerHTML=`<div data-drop="" class="directory-root-drop">${esc(product)} · 根目录（拖到此处解除挂接／移到顶层）</div>${tree}${[...modules.keys()].filter(m=>!used.has(m)).map(group).join('')}`;
 }
 function levelEntries(parent){
  const children=nodes.filter(n=>n.parent===parent).sort(sort).map(n=>({kind:'node',key:n.id}));
  const owner=nodes.find(n=>n.id===parent);
  return [...(owner?.modules||[]).filter(m=>m!==owner.name).map(m=>({kind:'module',key:m})),...children];
 }
 function siblingsAt(parent){
  if(parent)return levelEntries(parent);
  const attached=new Set(nodes.flatMap(n=>n.modules));
  return [...nodes.filter(n=>!n.parent).sort(sort).map(n=>({kind:'node',key:n.id})),...[...modules.keys()].filter(m=>!attached.has(m)).map(m=>({kind:'module',key:m}))];
 }
 function reorder(kind,key,direction){
  const owner=kind==='module'?nodes.find(n=>n.modules.includes(key)):null;
  const node=kind==='node'?nodes.find(n=>n.id===key):null;
  const parent=node?.parent||owner?.id||'',entries=siblingsAt(parent);
  const index=entries.findIndex(e=>e.kind===kind&&e.key===key),next=index+direction;
  if(index<0||next<0||next>=entries.length){status.textContent=direction<0?'已经是同级第一项。':'已经是同级最后一项。';return;}
  const ordered=entries.map(e=>{const id=e.kind==='node'?e.key:resolveTarget('@module:'+encodeURIComponent(e.key));return nodes.find(n=>n.id===id);});
  [ordered[index],ordered[next]]=[ordered[next],ordered[index]];
  ordered.forEach((n,i)=>{n.parent=parent;n.order=i;});changed();draw();
  status.textContent='已调整同级顺序，保存后同步至电子手册。';
 }
 function cancelDrop(){pendingMove=null;const panel=$('[data-pending-move]');if(panel)panel.hidden=true;container.querySelectorAll('.directory-drop-active').forEach(el=>el.classList.remove('directory-drop-active'));}
 function stageDrop(item,target){
  const sourceId=item.kind==='node'?item.key:item.kind==='module'?nodes.find(n=>n.name===item.key&&n.modules.includes(item.key))?.id:null;
  const targetModule=target.startsWith('@module:')?decodeURIComponent(target.slice(8)):null;
  const owner=targetModule?nodes.find(n=>n.modules.includes(targetModule)):null;
  if(item.kind==='module'&&item.key===targetModule)throw Error('不能移动到自身。');
  if(sourceId&&(descendants(sourceId).has(target)||(owner&&descendants(sourceId).has(owner.id))))throw Error('不能移入自身或下级。');
  pendingMove={...item,target,product};
  const label=item.kind==='node'?path(item.key):item.key,destination=targetModule||path(target)||'机型根目录';
  $('[data-pending-label]').textContent=`将“${label}”移动到“${destination}”，请确认目标。`;
  $('[data-pending-move]').hidden=false;status.textContent='已选择投放位置，尚未移动。请在上方确认或取消。';
 }
 function moveItem(kind,key,target){
  if(kind==='module'&&target==='@module:'+encodeURIComponent(key))return;
  if(target.startsWith('@module:')){const m=decodeURIComponent(target.slice(8));const sourceId=kind==='node'?key:kind==='module'?nodes.find(n=>n.name===key&&n.modules.includes(key))?.id:null;if(sourceId&&nodes.some(n=>descendants(sourceId).has(n.id)&&n.modules.includes(m)))throw Error('不能移入自身或下级模块');}
  target=resolveTarget(target);
  if(target&&!nodes.some(n=>n.id===target))throw Error('目标目录不存在');
  if(kind==='node'){if(descendants(key).has(target))throw Error('不能把目录移入自身或下级');const n=nodes.find(n=>n.id===key);n.parent=target;n.order=Math.max(-1,...nodes.filter(x=>x.parent===target&&x.id!==key).map(x=>x.order))+1;}
  if(kind==='module'){const group=nodes.find(n=>n.name===key&&n.modules.includes(key));if(group){if(descendants(group.id).has(target))throw Error('不能移入自身或下级目录');group.parent=target;}else{for(const n of nodes)n.modules=n.modules.filter(m=>m!==key);if(target)nodes.find(n=>n.id===target).modules.push(key);}}
  if(kind==='part'){for(const n of nodes)n.parts=(n.parts||[]).filter(sku=>sku!==key);if(target)nodes.find(n=>n.id===target).parts.push(key);}
  changed();draw();status.textContent='已调整展示位置，可直接确认保存或先预览。';
 }
 let pointerDrag=null;
 function resetPointer(){pointerDrag=null;dragging=null;container.classList.remove('directory-dragging');container.querySelectorAll('.directory-drop-active').forEach(el=>el.classList.remove('directory-drop-active'));}
 container.addEventListener('pointerdown',event=>{
  const handle=event.target.closest('.directory-drag-handle');if(!handle||busy||event.button!==0)return;
  event.preventDefault();cancelDrop();pointerDrag={pointerId:event.pointerId,x:event.clientX,y:event.clientY,handle,active:false,kind:handle.dataset.dragKind,key:handle.dataset.dragKey};
  handle.setPointerCapture(event.pointerId);
 });
 container.addEventListener('pointermove',event=>{
  if(!pointerDrag||event.pointerId!==pointerDrag.pointerId)return;
  if(!pointerDrag.active&&Math.hypot(event.clientX-pointerDrag.x,event.clientY-pointerDrag.y)<9)return;
  event.preventDefault();pointerDrag.active=true;dragging={kind:pointerDrag.kind,key:pointerDrag.key};container.classList.add('directory-dragging');
  container.querySelectorAll('.directory-drop-active').forEach(el=>el.classList.remove('directory-drop-active'));
  const target=document.elementFromPoint(event.clientX,event.clientY)?.closest('[data-drop]');if(target&&container.contains(target))target.classList.add('directory-drop-active');
 });
 container.addEventListener('pointerup',event=>{
  if(!pointerDrag||event.pointerId!==pointerDrag.pointerId)return;
  const current=pointerDrag;const target=document.elementFromPoint(event.clientX,event.clientY)?.closest('[data-drop]');
  if(current.handle.hasPointerCapture(event.pointerId))current.handle.releasePointerCapture(event.pointerId);
  resetPointer();if(!current.active)return;
  event.preventDefault();if(!target||!container.contains(target)){status.textContent='未放入投放框，移动已取消。';return;}
  try{stageDrop(current,target.dataset.drop);}catch(error){status.textContent=error.message;}
 });
 container.addEventListener('pointercancel',resetPointer);
 container.addEventListener('dragstart',event=>{if(event.target.closest('[data-visual]'))event.preventDefault();});
 container.addEventListener('click',event=>{if(event.target.closest('.directory-drag-handle'))event.preventDefault();});
 container.addEventListener('keydown',event=>{if(event.key==='Escape'){resetPointer();cancelDrop();}});
 function draw(){
  $('[data-node-rows]').innerHTML=nodes.map(n=>`<tr data-node="${esc(n.id)}"><td><input type="checkbox" data-field="select" aria-label="选择 ${esc(n.name)}" ${selected.has(n.id)?'checked':''}></td><td><input data-field="name" aria-label="目录名称" value="${esc(n.name)}"><small class="sub">${esc(n.id)}</small></td><td><select data-field="parent" aria-label="上级目录">${options(n.parent,descendants(n.id))}</select></td><td><input type="number" step="1" data-field="order" aria-label="排序号" value="${n.order}"></td><td><select data-field="modules" aria-label="关联模块" multiple size="4">${moduleOptions(n.modules)}</select></td><td><div class="directory-row-actions"><button type="button" data-action="child">新增下级</button><button type="button" data-action="up">上移</button><button type="button" data-action="down">下移</button><button type="button" data-action="delete">删除</button></div></td></tr>`).join('');
  $('[data-empty]').hidden=nodes.length>0;
  $('[data-move-target]').innerHTML=moveOptions('batch','');$('[data-bind-target]').innerHTML=moveOptions('batch','');$('[data-batch-modules]').innerHTML=moduleOptions();
  drawTree();
 }
 function stash(){if(product&&dirty)drafts.set(product,{nodes:clone(nodes),revision});}
 function clear(){cancelDrop();product='';nodes=[];modules=new Map();selected.clear();validated=null;$('[data-editor]').hidden=true;$('[data-candidates]').replaceChildren();}
 function buildModules(records){const map=new Map();for(const r of records){for(const name of r.module_catalog||[])if(!map.has(name))map.set(name,[]);for(const l of r.lines||[]){if(['停用','已移出'].includes(l.status))continue;const name=String(l.module||'').trim()||'未分类';if(!map.has(name))map.set(name,[]);if(!map.get(name).some(p=>p.sku===l.sku))map.get(name).push(l);}}return map;}
 async function load(chosen){if(busy)return;const version=++seq;stash();clear();const query=chosen||input.value.trim();if(!query){status.textContent='请输入机器型号或名称。';return;}status.textContent='正在查询…';try{
  const bom=await api('/api/epc/sbom/state');if(version!==seq)return;
  const candidates=[...new Map((bom.rows||[]).filter(r=>r.current&&(chosen?r.product===chosen:[r.product,r.product_name].some(v=>String(v||'').toLocaleLowerCase().includes(query.toLocaleLowerCase())))).map(r=>[r.product,r])).values()];
  const exact=candidates.find(r=>r.product.toLocaleLowerCase()===query.toLocaleLowerCase());
  if(!exact&&candidates.length>1){$('[data-candidates]').innerHTML=candidates.map(r=>`<button type="button" class="outline" data-product="${esc(r.product)}">${esc(r.product)} · ${esc(r.product_name||'')}</button>`).join('');status.textContent=`找到 ${candidates.length} 个机型，请选择。`;return;}
  const match=exact||candidates[0];if(!match){status.textContent='没有匹配机型。';return;}
  const current=await api('/api/epc/directory?'+new URLSearchParams({product:match.product}));if(version!==seq)return;
  product=match.product;revision=current.revision;original=clone(current.nodes);const draft=drafts.get(product);nodes=clone(draft?.nodes||current.nodes).map(n=>({...n,parts:n.parts||[]}));dirty=Boolean(draft);modules=buildModules((bom.rows||[]).filter(r=>r.current&&r.product===product));
  $('[data-title]').textContent=product+' · 结构维护';$('[data-editor]').hidden=false;$('[data-dirty]').textContent=dirty?'已恢复未保存草稿':'';$('[data-action="save"]').disabled=true;$('[data-changes]').textContent=draft&&draft.revision!==revision?'保存版本已改变，请先核对恢复的草稿。':'尚未校验。';
  $('[data-export]').href='/api/epc/directory/workbook?'+new URLSearchParams({product});draw();
  status.textContent='已加载 '+product+(dirty?'，已恢复草稿。':'。');
 }catch(error){if(version===seq){clear();status.textContent=error.message;}}}
 function changes(){const result=[];const before=new Map(original.map(n=>[n.id,n]));for(const n of nodes){const old=before.get(n.id);if(!old)result.push('新增：'+path(n.id)+'；模块：'+(n.modules.join('、')||'无')+'；单独编码：'+((n.parts||[]).join('、')||'无'));else{if(old.name!==n.name)result.push('改名：'+old.name+' → '+n.name);if(old.parent!==n.parent)result.push('移动：'+n.name+' → '+(path(n.parent)||'机型根目录'));if(old.order!==n.order)result.push('排序：'+n.name+' '+old.order+' → '+n.order);if(JSON.stringify(old.modules)!==JSON.stringify(n.modules))result.push('模块挂接：'+n.name+' ['+old.modules.join('、')+'] → ['+n.modules.join('、')+']');}if(old&&JSON.stringify(old.parts||[])!==JSON.stringify(n.parts||[]))result.push('编码挂接：'+n.name+' ['+(old.parts||[]).join('、')+'] → ['+(n.parts||[]).join('、')+']');before.delete(n.id);}for(const n of before.values())result.push('删除：'+n.name);return result;}
 function showPreview(result){if(result.errors?.length){$('[data-changes]').innerHTML='<ul>'+result.errors.map(e=>`<li>${esc(e.sheet||'')} ${e.row?'第'+e.row+'行：':''}${esc(e.reason)}</li>`).join('')+'</ul>';status.textContent='校验未通过，未保存任何数据。';return false;}const list=changes();$('[data-changes]').innerHTML=list.length?'<ul>'+list.map(x=>'<li>'+esc(x)+'</li>').join('')+'</ul>':'没有变化。';drawTree();validated=JSON.stringify(nodes);$('[data-action="save"]').disabled=!list.length;status.textContent='校验通过，请核对目录树与变更后确认保存。';return true;}
 function setBusy(value){busy=value;input.disabled=value;document.getElementById('directory-edit').disabled=value;container.querySelectorAll('button,select,input').forEach(x=>{x.disabled=value;});if(!value)$('[data-action="save"]').disabled=!dirty||!changes().length;}
 form.addEventListener('submit',e=>{e.preventDefault();clearTimeout(timer);load();});
 input.addEventListener('input',()=>{++seq;clearTimeout(timer);stash();clear();status.textContent='正在更新查询…';timer=setTimeout(()=>load(),450);});
 container.addEventListener('input',e=>{if(e.target.hasAttribute('data-visual-name')){nodes.find(n=>n.id===e.target.dataset.visualName).name=e.target.value.trim();changed();drawTree(false);return;}if(e.target.dataset.field==='name'||e.target.dataset.field==='order'){const n=nodes.find(x=>x.id===e.target.closest('[data-node]').dataset.node);n[e.target.dataset.field]=e.target.dataset.field==='order'?Number(e.target.value):e.target.value.trim();changed();drawTree(false);}});
 container.addEventListener('change',e=>{const field=e.target.dataset.field;if(!field)return;const id=e.target.closest('[data-node]').dataset.node,n=nodes.find(x=>x.id===id);if(field==='select'){e.target.checked?selected.add(id):selected.delete(id);return;}if(field==='parent'){n.parent=e.target.value;changed();draw();}if(field==='modules'){const chosen=[...e.target.selectedOptions].map(o=>o.value);const conflicts=nodes.filter(x=>x.id!==id&&x.modules.some(m=>chosen.includes(m)));if(conflicts.length){status.textContent='模块已有挂接，请通过批量挂接明确移动至目标目录。';draw();return;}n.modules=chosen;changed();drawTree();}});
 container.addEventListener('click',async e=>{const choice=e.target.closest('[data-product]');if(choice){input.value=choice.dataset.product;load(choice.dataset.product);return;}const button=e.target.closest('[data-action]');if(!button||busy)return;const action=button.dataset.action;try{
  if(!product)throw Error('请先查询并选择机型。');
  const row=button.closest('[data-node]'),id=button.dataset.nodeId||row?.dataset.node,node=id?nodes.find(n=>n.id===id):null;
  if(['node-move','module-move','part-move'].includes(action)){const kind=action.split('-')[0],key=kind==='node'?node.id:kind==='module'?button.dataset.module:button.dataset.sku;const dialog=document.createElement('dialog');dialog.className='directory-move-dialog';dialog.innerHTML='<form method="dialog"><h3>选择目标目录</h3><select aria-label="移动目标">'+moveOptions(kind,key)+'</select><div class="directory-actions"><button value="cancel">取消</button><button value="move">移动</button></div></form>';document.body.append(dialog);dialog.addEventListener('close',()=>{try{if(dialog.returnValue==='move')moveItem(kind,key,dialog.querySelector('select').value);}catch(error){status.textContent=error.message;}dialog.remove();});dialog.showModal();return;}
  if(action==='add'||action==='child'){const parent=node?.id||'';nodes.push({id:requestId(),name:'新目录'+(nodes.length+1),parent,order:Math.max(-1,...nodes.filter(n=>n.parent===parent).map(n=>n.order))+1,modules:[],parts:[]});changed();draw();}
  if(action==='delete'){if(node.modules.length||node.parts.length||nodes.some(n=>n.parent===node.id))throw Error('请先迁移子目录并解除模块关联，再删除空目录。');nodes=nodes.filter(n=>n.id!==node.id);selected.delete(node.id);changed();draw();}
  if(action==='up'||action==='down')reorder('node',node.id,action==='up'?-1:1);
  if(action==='module-up'||action==='module-down')reorder('module',button.dataset.module,action==='module-up'?-1:1);
  if(action==='cancel-drop'){cancelDrop();status.textContent='已取消移动，结构未改变。';}
  if(action==='apply-drop'){if(!pendingMove||pendingMove.product!==product)throw Error('投放操作已过期，请重新选择目标。');const item={...pendingMove};moveItem(item.kind,item.key,item.target);}

  if(action==='move'){if(!selected.size)throw Error('请勾选需要移动的目录。');const rawTarget=$('[data-move-target]').value;if(rawTarget.startsWith('@module:')&&nodes.some(n=>[...selected].some(id=>descendants(id).has(n.id))&&n.modules.includes(decodeURIComponent(rawTarget.slice(8)))))throw Error('不能移入自身模块');const target=resolveTarget(rawTarget);for(const id of selected)if(descendants(id).has(target))throw Error('不能移入自身或下级目录。');const before=clone(nodes),parents=new Map(before.map(n=>[n.id,n.parent]));for(const n of nodes){let p=parents.get(n.id),nested=false;while(p){if(selected.has(p)){nested=true;break;}p=parents.get(p);}if(selected.has(n.id)&&!nested)n.parent=target;}changed();draw();}
  if(action==='bind'||action==='unbind'){const chosen=[...$('[data-batch-modules]').selectedOptions].map(o=>o.value),rawTarget=$('[data-bind-target]').value;if(!chosen.length)throw Error('请选择模块。');if(action==='bind'&&!rawTarget)throw Error('请选择挂接目录。');if(action==='bind'&&rawTarget.startsWith('@module:')&&chosen.includes(decodeURIComponent(rawTarget.slice(8))))throw Error('模块不能挂接到自身');const target=action==='bind'?resolveTarget(rawTarget):'';for(const n of nodes)n.modules=n.modules.filter(m=>!chosen.includes(m));if(action==='bind')nodes.find(n=>n.id===target).modules.push(...chosen);changed();draw();}
  if(action==='preview'||action==='save'||action==='import'){
   if(action==='save'&&!changes().length)throw Error('没有需要保存的变化。');
   let payload={product,revision,nodes:clone(nodes),preview:action!=='save'},url='/api/epc/directory/save';
   if(action==='import'){const file=$('[data-file]').files[0];if(!file||file.size>5000000)throw Error('请选择不超过5MB的Excel文件。');setBusy(true);const content=await new Promise((resolve,reject)=>{const r=new FileReader();r.onload=()=>resolve(r.result.split(',')[1]);r.onerror=()=>reject(Error('文件读取失败'));r.readAsDataURL(file);});payload={product,revision,content};url='/api/epc/directory/preview-file';}
   setBusy(true);if(action==='save'){await api(url,{...payload,preview:true});}const result=await api(url,payload);
   if(action==='save'){revision=result.revision;nodes=clone(result.nodes);original=clone(nodes);drafts.delete(product);dirty=false;validated=null;selected.clear();draw();$('[data-dirty]').textContent='';$('[data-changes]').textContent='已保存。';status.textContent='已保存 '+product+' 的结构，正在更新电子手册…';
    try{
      const updated=await window.refreshEpcManual?.({product,revision,nodes:clone(nodes)});
      status.textContent=updated===false?'结构已保存，电子手册刷新失败；进入手册后将自动重试。':'结构已保存，电子手册已自动更新。';
    }catch(error){status.textContent='结构已保存，电子手册刷新失败：'+error.message;}
    if(typeof BroadcastChannel==='function'){const channel=new BroadcastChannel('epc-structure-updated');channel.postMessage({product,revision});channel.close();}
}
   else{if(action==='import'&&!result.errors?.length){nodes=clone(result.nodes).map(n=>({...n,parts:n.parts||[]}));selected.clear();changed();draw();}showPreview(result);}
  }
 }catch(error){validated=null;$('[data-action="save"]').disabled=!dirty;status.textContent=error.message;}finally{if(busy)setBusy(false);}});
})();
