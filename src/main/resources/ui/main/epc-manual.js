(()=>{
const manualForm=document.getElementById('manual-preview-form');
if(manualForm){
  window.epcCart.mount(document.getElementById('epc-manual-page'));
  const manualEsc=value=>String(value??'').replace(/[&<>"']/g,char=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
  const manualStatus=document.getElementById('manual-status');
  const manualPreview=document.getElementById('manual-preview');
  const manualTree=document.getElementById('manual-tree');
  const manualPhoto=document.getElementById('manual-photo');
  const manualIntro=document.getElementById('manual-intro');
  const manualNotes=document.getElementById('manual-notes');
  const manualFaults=document.getElementById('manual-faults');
  let manualModel='',manualFaultCode='',manualDescription='',manualRecords=[],manualMatchedCodes=new Set(),manualRequestSeq=0,manualFaultSeq=0,manualRelationSeq=0,manualRelationRows=null;
  async function moduleImages(module){
    const response=await fetch('/api/epc/images/gallery?'+new URLSearchParams({product:manualModel,module}));
    if(!response.ok)throw new Error('模块图片读取失败');
    return (await response.json()).images||[];
  }
  const matchesDescription=line=>!manualDescription||String(line.description||line.name||'').toLocaleLowerCase().includes(manualDescription.toLocaleLowerCase());
  async function loadManualRelations(sku){
    const requestSeq=++manualRelationSeq;
    const relations=document.createElement('details');relations.className='manual-relations';relations.open=true;
    const heading=document.createElement('summary');heading.textContent='替换关系';
    const content=document.createElement('div');content.className='manual-relation-list';
    relations.append(heading,content);
    try{
      if(!manualRelationRows){
        const response=await fetch('/api/epc/relations',{cache:'no-store'});
        const data=await response.json();if(!response.ok)throw new Error(data.error||'读取替换关系失败');
        manualRelationRows=Array.isArray(data.relations)?data.relations:[];
      }
      if(requestSeq!==manualRelationSeq)return;
      const rows=manualRelationRows.filter(row=>String(row.a||'').trim()===sku||String(row.b||'').trim()===sku);
      if(!rows.length)return;
      const names=new Map(manualRecords.flatMap(record=>record.lines||[]).map(line=>[line.sku,line.description||line.name||'']));
      const nameFor=code=>names.get(code);
      content.innerHTML=rows.map(row=>{
        const type={one:'单向',both:'双向',conditional:'条件',bundle:'配套替换'}[row.type]||row.type||'未注明';
        const direction=row.type==='both'?'↔':row.type==='conditional'?'⇢':'→';
        const state=row.effective_status&&row.effective_status!=='active'?' · 未生效':'';
        return `<span class="manual-relation"><span>${manualEsc(row.a)} ${direction} ${manualEsc(row.b)} ${window.epcCart.replacementButton(row,sku,manualModel,nameFor)}（${manualEsc(type)}${state}）</span>${row.condition?`<small>条件：${manualEsc(row.condition)}</small>`:''}${row.note?`<small>备注：${manualEsc(row.note)}</small>`:''}${row.companions?.map(item=>`<small>配套物料：${manualEsc(item.sku)} ${window.epcCart.replacementButton(row,sku,manualModel,nameFor,item)} × ${manualEsc(item.quantity)}</small>`).join('')||''}</span>`;
      }).join('');
      manualIntro.append(relations);
    }catch(error){if(requestSeq===manualRelationSeq){content.textContent=error.message||'替换关系读取失败';relations.open=true;manualIntro.append(relations);}}
  }
  function showManualSelection(kind,label,key,module=''){
    const imageKind=kind==='directory'?'module':kind;
    manualPhoto.replaceChildren();
    manualPhoto.setAttribute('aria-label',`${label}照片预览`);
    const image=document.createElement('img');
    image.alt=`${label}照片`;
    image.src='/api/epc/images/photo?kind='+encodeURIComponent(imageKind)+'&key='+encodeURIComponent(key||'')+'&t='+Date.now();
    image.onerror=()=>{if(!manualPhoto.contains(image))return;manualPhoto.replaceChildren();const empty=document.createElement('span');empty.textContent='暂无对应照片';manualPhoto.append(empty);};
    manualPhoto.append(image);
    if(kind==='module'||kind==='directory'){
      moduleImages(kind==='directory'?JSON.parse(key)[1]:label).then(figures=>{
        if(manualPhoto.dataset.selection!==key||!figures.length)return;
        manualPhoto.replaceChildren();
        for(const figure of figures){
          const img=document.createElement('img');img.alt=label+'图'+figure.number;
          img.src='/api/epc/images/photo?'+new URLSearchParams({kind:'module',key:figure.key});
          manualPhoto.append(img);
        }
      }).catch(()=>{});
    }
    manualPhoto.dataset.selection=key;
    manualRelationSeq++;
    manualIntro.replaceChildren();
    if(kind==='part'){
      const identity=document.createElement('div');identity.className='manual-part-identity';
      const code=document.createElement('b');code.textContent=String(key||'');
      const description=document.createElement('span');description.textContent=label.slice(String(key||'').length).trim();
      identity.append(code,description);
      identity.insertAdjacentHTML('beforeend',window.epcCart.button(String(key||''),description.textContent));manualIntro.append(identity);
      loadManualRelations(String(key||'').trim());
    }
    manualNotes.hidden=kind==='model';
    if(kind==='model'){manualFaultSeq++;manualFaults.replaceChildren();void loadManualNotices(manualModel,manualRelationSeq).catch(()=>{});}
    else if(kind==='directory'){manualFaultSeq++;manualFaults.textContent='选择模块或备件后查看相关故障。';}
    else if(kind==='module')loadManualFaults(manualModel,label);
    else if(kind==='part')loadManualFaults(manualModel,module,key);
  }
  async function loadManualNotices(product, sequence) {
    const query = new URLSearchParams({product});
    const response = await fetch('/api/epc/tn/manual?' + query, {cache: 'no-store'});
    if (!response.ok || sequence !== manualRelationSeq) return;
    const {rows} = await response.json();
    if (sequence !== manualRelationSeq || !rows.length) return;
    const section = document.createElement('section');
    const heading = document.createElement('h3');
    heading.textContent = '技术通告（TN）';
    section.append(heading);
    for (const {code, title} of rows) {
      const line = document.createElement('p');
      const link = document.createElement('a');
      link.href = '/api/epc/tn/pdf?' + new URLSearchParams({product, code});
      link.target = '_blank';
      link.rel = 'noopener';
      link.textContent = title ? code + ' · ' + title : code;
      line.append(link);
      section.append(line);
    }
    manualIntro.append(section);
  }
  const usageModules=value=>String(value||'').trim()?[String(value).trim()]:[];
  let directoryNodes=[],directoryRevision=-1,contentRevision='';
  const manualCandidates=document.createElement('div');manualCandidates.className='directory-actions';manualStatus.after(manualCandidates);
  manualCandidates.addEventListener('click',event=>{const choice=event.target.closest('[data-manual-product]');if(!choice)return;document.getElementById('manual-model').value=choice.dataset.manualProduct;updateManualPreview();});
  function drawManualTree(){
    const modules=new Map();
    manualRecords.forEach(record=>(record.module_catalog||[]).forEach(name=>modules.set(name,new Map())));
    manualRecords.forEach(record=>(record.lines||[]).forEach(line=>{
      const names=usageModules(line.module),memberships=names.length?names:['未分类'];
      const sku=String(line.sku||'');
      if(manualFaultCode&&!manualMatchedCodes.has(sku))return;
      if(!matchesDescription(line))return;
      if(['停用','已移出'].includes(line.status))return;
      for(const module of memberships){
        if(!modules.has(module))modules.set(module,new Map());
        const parts=modules.get(module);
        if(!parts.has(sku))parts.set(sku,{sku,description:line.description||line.name||'',lines:[]});
        parts.get(sku).lines.push(line);
      }
    }));
    const renderPart=(part,module='')=>`<div class="epc-cart-card"><button class="manual-part ${manualFaultCode||manualDescription?'manual-match':''}" type="button" data-manual-kind="part" data-manual-module="${manualEsc(module)}" data-manual-sku="${manualEsc(part.sku)}"><b>${manualEsc(part.sku)}</b><span>${manualEsc(part.description)}</span></button>${window.epcCart.button(part.sku,part.description)}</div>`;
    const renderModule=(module,parts)=>`<details class="manual-module" ${manualDescription?'open':''}><summary><button type="button" data-manual-kind="module" data-manual-label="${manualEsc(module)}">${manualEsc(module)}</button></summary><div class="manual-parts">${[...parts.values()].map(part=>renderPart(part,module)).join('')}</div></details>`;
    // Same-name directory/module nodes replace the module row, including its photo selection.
    const renderSummary=node=>(node.modules||[]).includes(node.name)
      ?`<summary data-manual-kind="module" data-manual-node-id="${manualEsc(node.id)}" data-manual-label="${manualEsc(node.name)}">${manualEsc(node.name)}</summary>`
      :`<summary><button type="button" data-manual-kind="directory" data-manual-node-id="${manualEsc(node.id)}" data-manual-label="${manualEsc(node.name)}">${manualEsc(node.name)}</button></summary>`;
    const moduleHtml=window.epcDirectoryTree(directoryNodes,modules,renderModule,Boolean(manualFaultCode||manualDescription),part=>renderPart(part),false,!manualDescription,renderSummary);
    manualTree.innerHTML=`<button class="manual-model-node" type="button" data-manual-kind="model" data-manual-label="${manualEsc(manualModel)}">${manualEsc(manualModel)}</button>${moduleHtml}${moduleHtml?'':`<p class="muted">${manualFaultCode||manualDescription?'当前机型下没有符合查询条件的物料。':'该机型的 SBOM 暂无所属模块及物料。'}</p>`}`;
    manualTree.querySelectorAll('[data-manual-kind]').forEach(button=>button.addEventListener('click',()=>{
      const kind=button.dataset.manualKind;
      const label=kind==='part'?`${button.dataset.manualSku} ${button.querySelector('span')?.textContent||''}`:button.dataset.manualLabel;
      const key=kind==='model'?manualModel:kind==='module'?JSON.stringify([manualModel,button.dataset.manualLabel]):kind==='directory'?JSON.stringify([manualModel,'@node:'+button.dataset.manualNodeId]):button.dataset.manualSku;
      showManualSelection(kind,label,key,kind==='module'?button.dataset.manualLabel:button.dataset.manualModule||'');
      if(kind==='module'&&button.dataset.manualNodeId){
        const nodeKey=JSON.stringify([manualModel,'@node:'+button.dataset.manualNodeId]);
        moduleImages('@node:'+button.dataset.manualNodeId).then(figures=>{
          if(manualPhoto.dataset.selection!==key||!figures.length)return;
          manualPhoto.dataset.selection=nodeKey;manualPhoto.replaceChildren();
          for(const figure of figures){const img=document.createElement('img');img.alt=label+'图'+figure.number;img.src='/api/epc/images/photo?'+new URLSearchParams({kind:'module',key:figure.key});manualPhoto.append(img);}
        }).catch(()=>{});
      }
    }));
  }
  async function loadManualFaults(product,module='',sku=''){
    const requestSeq=++manualFaultSeq;
    try{
      const query=new URLSearchParams({product,module,sku,code:manualFaultCode});
      const response=await fetch('/api/epc/faults/manual?'+query.toString());
      const data=await response.json(); if(!response.ok)throw new Error(data.error||'读取故障信息失败');
      if(requestSeq!==manualFaultSeq)return;
      const rows=data.rows||[];
      const manualRows=rows.filter(row=>[row.codes,row.cause,row.checks].some(value=>String(value||'').trim()));
      manualFaults.innerHTML=manualRows.length?manualRows.map(row=>`<article class="manual-fault">${row.codes?`<p><b>故障代码：</b>${manualEsc(row.codes)}</p>`:''}${row.cause?`<p><b>可能原因：</b>${manualEsc(row.cause)}</p>`:''}${row.checks?`<p><b>检查与处理：</b><br>${manualEsc(row.checks).replace(/\n/g,'<br>')}</p>`:''}</article>`).join(''):'<p>该机型暂无已维护的故障代码、可能原因或检查与处理信息。</p>';
    }catch(error){if(requestSeq===manualFaultSeq)manualFaults.textContent=error.message||'故障信息读取失败';}
  }
  async function updateManualPreview(showLoading=true, savedProduct=''){
    manualRelationRows=null;
    const inputModel=document.getElementById('manual-model').value.trim();
    const model=(savedProduct||(showLoading?inputModel:(manualModel||inputModel))).trim();
    const inputCode=document.getElementById('manual-code').value.trim();
    const faultCode=savedProduct&&savedProduct!==manualModel?'':showLoading?inputCode:manualFaultCode;
    const description=savedProduct&&savedProduct!==manualModel?'':showLoading?document.getElementById('manual-description').value.trim():manualDescription;
    if(!model){if(showLoading)manualStatus.textContent='请输入机型信息。';return;}
    const requestSeq=++manualRequestSeq;
    manualCandidates.replaceChildren();
    if(showLoading)manualStatus.textContent='正在读取 SBOM…';
    if(showLoading)manualPreview.hidden=true;
    try{
      const response=await fetch('/api/epc/sbom/state?q='+encodeURIComponent(model),{cache:'no-store'});
      const state=await response.json();
      if(!response.ok)throw new Error(state.error||'读取 SBOM 失败');
      if(requestSeq!==manualRequestSeq)return;
      const matches=(state.rows||[]).filter(record=>record.current&&[record.product,record.product_name].some(value=>String(value||'').toLocaleLowerCase().includes(model.toLocaleLowerCase())));
      if(!matches.length){directoryNodes=[];directoryRevision=-1;manualModel=model;manualFaultCode=faultCode;manualDescription=description;manualMatchedCodes=new Set();manualRecords=[];manualPreview.hidden=false;drawManualTree();showManualSelection('model',model,model);manualStatus.textContent=`没有找到包含“${model}”的机型 SBOM。`;return;}
      const products=[...new Map(matches.map(record=>[record.product,record])).values()];
      const exact=products.find(record=>record.product.toLocaleLowerCase()===model.toLocaleLowerCase());
      if(!exact&&products.length>1){
        manualPreview.hidden=true;manualModel='';directoryRevision=-1;
        manualCandidates.innerHTML=products.map(record=>`<button type="button" class="outline" data-manual-product="${manualEsc(record.product)}">${manualEsc(record.product)} · ${manualEsc(record.product_name||'')}</button>`).join('');
        manualStatus.textContent=`找到 ${products.length} 个机型，请选择；结构按具体机型独立维护。`;return;
      }
      const product=(exact||products[0]).product;
      let related=[];
      if(faultCode){
        const faultResponse=await fetch('/api/epc/faults/manual-materials?'+new URLSearchParams({product,code:faultCode}));
        const faultData=await faultResponse.json();
        if(!faultResponse.ok)throw new Error(faultData.error||'读取故障关联物料失败');
        related=faultData.materials||[];
      }
      if(requestSeq!==manualRequestSeq)return;
      const directoryResponse=await fetch('/api/epc/directory?'+new URLSearchParams({product}),{cache:'no-store'});
      const directoryData=await directoryResponse.json();
      if(!directoryResponse.ok)throw Error(directoryData.error||'目录读取失败');
      if(requestSeq!==manualRequestSeq)return;
      directoryNodes=directoryData.nodes||[];directoryRevision=directoryData.revision;contentRevision=directoryData.content_revision||'';
      if(savedProduct){document.getElementById('manual-model').value=product;document.getElementById('manual-code').value=faultCode;document.getElementById('manual-description').value=description;}
      manualModel=product;
      manualFaultCode=faultCode;
      manualDescription=description;
      manualMatchedCodes=new Set(related);
      manualRecords=matches.filter(record=>record.product===product);
      manualPreview.hidden=false;
      drawManualTree();
      showManualSelection('model',manualModel,manualModel);
      const visibleCodes=new Set(manualRecords.flatMap(record=>record.lines||[]).map(line=>String(line.sku||'')).filter(sku=>manualMatchedCodes.has(sku)));
      manualStatus.textContent=faultCode?`当前机型：${product} · 结构修订 ${directoryRevision} · 故障代码“${faultCode}”关联 ${visibleCodes.size} 个备件编码；命中编码以红色显示。`:`当前机型：${product} · 结构修订 ${directoryRevision} · ${manualRecords.length} 条 SBOM；已应用保存的结构。`;
      if(description){
        const matchedParts=new Set(manualRecords.flatMap(record=>record.lines||[]).filter(line=>!['停用','已移出'].includes(line.status)&&matchesDescription(line)&&(!faultCode||manualMatchedCodes.has(String(line.sku||'')))).map(line=>String(line.sku||'')));
        manualStatus.textContent=`当前机型：${product} · 描述包含“${description}”${faultCode?`且关联故障代码“${faultCode}”`:''}的物料共 ${matchedParts.size} 个；已展开匹配目录，点击编码查看照片及详情。`;
      }
      return true;
    }catch(error){if(requestSeq===manualRequestSeq){manualStatus.textContent=error.message||'预览失败，请稍后重试。';}return false;}
  }
  manualForm.addEventListener('submit',event=>{event.preventDefault();updateManualPreview();});
  window.refreshEpcManual=(saved={})=>{
    if(saved.product)return updateManualPreview(false,saved.product);
    if(manualModel||document.getElementById('manual-model').value.trim())return updateManualPreview(false);
    return Promise.resolve(true);
  };
  const channel=typeof BroadcastChannel==='function'?new BroadcastChannel('epc-structure-updated'):null;
  if(channel)channel.onmessage=event=>{if(event.data?.product===manualModel)window.refreshEpcManual();};
  let checkingDirectory=false;
  window.checkEpcManualStructure=async()=>{
    if(checkingDirectory||!manualModel||document.getElementById('epc-manual-page').hidden)return;
    checkingDirectory=true;
    try{const response=await fetch('/api/epc/directory?'+new URLSearchParams({product:manualModel}),{cache:'no-store'});if(!response.ok)return;const data=await response.json();if(data.product===manualModel&&(data.revision!==directoryRevision||(data.content_revision||'')!==contentRevision))await window.refreshEpcManual();}
    finally{checkingDirectory=false;}
  };
}

})();

async function refreshEpcSyncLabel(){
 try{const response=await fetch('/api/epc/sync-state',{cache:'no-store'});const data=await response.json();if(!response.ok)throw Error(data.error||'EPC同步状态读取失败');document.querySelectorAll('.epc-snapshot-label').forEach(label=>{label.textContent=data?(data.sync_error||`来源已同步 · ${data.synced_at} · ${data.sbom_count} 条 SBOM · ${data.material_count} 个物料`):'等待来源同步';});}
 catch(error){document.querySelectorAll('.epc-snapshot-label').forEach(label=>label.textContent=error.message);}
}
refreshEpcSyncLabel();
setInterval(refreshEpcSyncLabel,10000);

// Structure revisions are independent of the standard edition source snapshot.
setInterval(()=>window.checkEpcManualStructure?.().catch(()=>{}),2000);
