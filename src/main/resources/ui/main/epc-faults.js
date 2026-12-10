(()=>{
  const $=id=>document.getElementById(id), esc=s=>String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  const form=$('fault-form'); if(!form)return;
  const status=$('fault-status'), results=$('fault-results'), moduleSelect=$('fault-module'), materialSelect=$('fault-materials');
  let productOptions=[], currentModel=null, requestSeq=0;
  let batchPayload=null,batchVersion=0;
  function showTab(name){
    for(const button of document.querySelectorAll('[data-fault-tab]')){const active=button.dataset.faultTab===name;button.classList.toggle('selected',active);button.setAttribute('aria-selected',String(active));button.tabIndex=active?0:-1;}
    $('fault-index-panel').hidden=name!=='index';$('fault-new-panel').hidden=name!=='new';$('fault-edit-panel').hidden=name!=='edit';
  }
  document.querySelectorAll('[data-fault-tab]').forEach(button=>button.addEventListener('click',()=>{
    if(button.dataset.faultTab==='new'&&$('fault-id').value){reset();$('fault-entry-host').append(document.querySelector('.fault-editor'));$('fault-edit-host').hidden=true;}
    showTab(button.dataset.faultTab);
  }));
  document.querySelector('.fault-tabs').addEventListener('keydown',event=>{
    if(!['ArrowLeft','ArrowRight','Home','End'].includes(event.key))return;
    event.preventDefault();const tabs=[$('fault-index-tab'),$('fault-new-tab'),$('fault-edit-tab')],current=tabs.indexOf(document.activeElement);
    const next=event.key==='Home'?0:event.key==='End'?2:(current+(event.key==='ArrowRight'?1:2))%3;
    tabs[next].focus();showTab(tabs[next].dataset.faultTab);
  });
  $('fault-index-tab').tabIndex=0;$('fault-new-tab').tabIndex=-1;$('fault-edit-tab').tabIndex=-1;
  async function request(url,options){const r=await fetch(url,options);const data=await r.json();if(!r.ok)throw new Error(data.error||'请求失败');return data;}
  function selected(select){return [...select.selectedOptions].map(option=>option.value).filter(Boolean);}
  function setOptions(select,items,chosen,placeholder){
    const options=items.map(item=>`<option value="${esc(item.value)}">${esc(item.label)}</option>`);
    for(const value of chosen)if(!items.some(item=>item.value===value))options.push(`<option value="${esc(value)}">${esc(value)}（不在当前 SBOM 明细中）</option>`);
    select.innerHTML=options.join('')||`<option value="">${esc(placeholder)}</option>`;
    select.disabled=!items.length&&!chosen.length;
    for(const option of select.options)option.selected=chosen.includes(option.value);
  }
  function materialItems(modules){
    return (currentModel?.materials||[]).filter(item=>!modules.length||item.modules.some(module=>modules.includes(module)))
      .map(item=>({value:item.sku,label:item.name?`${item.sku} — ${item.name}`:item.sku}));
  }
  function updateMaterials(chosen=[]){setOptions(materialSelect,materialItems(selected(moduleSelect)),chosen,'当前模块没有对应物料');}
  async function loadModelData(product,chosenModules=[],chosenMaterials=[]){
    const seq=++requestSeq;
    currentModel=null;moduleSelect.disabled=true;materialSelect.disabled=true;
    moduleSelect.innerHTML='<option>正在读取模块…</option>';materialSelect.innerHTML='<option>正在读取物料…</option>';
    if(!product){moduleSelect.innerHTML='<option>请先选择机型</option>';materialSelect.innerHTML='<option>请先选择机型</option>';return;}
    try{
      if(!productOptions.length)await models();
      if(seq!==requestSeq)return;
      currentModel=productOptions.find(item=>item.product===product)||null;
      if(!currentModel){moduleSelect.innerHTML='<option>未找到该机型的当前 SBOM</option>';materialSelect.innerHTML='<option>未找到该机型的当前 SBOM</option>';return;}
      const moduleItems=currentModel.modules.map(value=>({value,label:value}));
      setOptions(moduleSelect,moduleItems,chosenModules,'该机型暂无已命名模块');
      updateMaterials(chosenMaterials);
    }catch(error){if(seq===requestSeq){moduleSelect.innerHTML='<option>模块读取失败</option>';materialSelect.innerHTML='<option>物料读取失败</option>';status.textContent=error.message;}}
  }
  function splitModules(value){return String(value||'').split(/[、,，;；]/).map(x=>x.trim()).filter(Boolean);}
  function reset(){form.reset();$('fault-id').value='';$('fault-form-title').textContent='新增故障记录';$('fault-delete-current').hidden=true;loadModelData('');}
  function card(row,canDelete=false){return `<article class="fault-record"><div class="fault-record-head"><div><h3>${esc(row.symptom)}</h3><p>${row.codes?`<b>故障代码：</b>${esc(row.codes)}　`:''}${row.product?`<b>机型：</b>${esc(row.product)}　`:''}${row.module?`<b>模块：</b>${esc(row.module)}`:'<b>模块：</b>未指定'}</p></div><div class="actions"><button type="button" data-edit="${row.id}">编辑</button>${canDelete?`<button type="button" class="danger" data-delete="${row.id}">删除</button>`:''}</div></div>${row.cause?`<p><b>可能原因：</b>${esc(row.cause)}</p>`:''}${row.checks?`<p><b>检查与处理：</b><br>${esc(row.checks).replace(/\n/g,'<br>')}</p>`:''}${row.materials.length?`<p><b>相关物料：</b>${row.materials.map(esc).join('、')}</p>`:''}</article>`;}
  async function load(query,target,canDelete=false){
    const term=String(query||'').trim();
    target.hidden=true;target.innerHTML='';target._rows=[];
    if(!term){status.textContent='请输入故障代码或现象描述后查询。';return;}
    try{const data=await request('/api/epc/faults/state?q='+encodeURIComponent(term));target.innerHTML=data.rows.length?data.rows.map(row=>card(row,canDelete)).join(''):'<p class="muted">没有找到匹配的故障记录。</p>';target._rows=data.rows;target.hidden=false;}
    catch(e){status.textContent=e.message;}
  }
  async function models(){try{const d=await request('/api/epc/faults/options');productOptions=d.products||[];const select=$('fault-product'),current=select.value;select.innerHTML='<option value="">请选择机型（留空表示通用记录）</option>'+productOptions.map(item=>`<option value="${esc(item.product)}">${esc(item.product)}</option>`).join('');if(productOptions.some(item=>item.product===current))select.value=current;return productOptions;}catch(error){status.textContent='读取 SBOM 机型失败：'+error.message;return [];}}
  $('fault-product').addEventListener('change',()=>loadModelData($('fault-product').value.trim()));
  moduleSelect.addEventListener('change',()=>{const eligible=new Set(materialItems(selected(moduleSelect)).map(item=>item.value));updateMaterials(selected(materialSelect).filter(sku=>eligible.has(sku)));});
  form.addEventListener('submit',async e=>{
    e.preventDefault();status.textContent='正在保存…';
    const wasEditing=Boolean($('fault-id').value);
    const data={id:$('fault-id').value||null,product:$('fault-product').value,module:selected(moduleSelect).join('、'),codes:$('fault-codes').value,symptom:$('fault-symptom').value,cause:$('fault-cause').value,checks:$('fault-checks').value,materials:selected(materialSelect)};
    try{
      await request('/api/epc/faults/save',{method:'POST',headers:{'Content-Type':'application/json','X-Tool-Token':document.querySelector('meta[name="tool-token"]').content},body:JSON.stringify(data)});
      status.textContent=wasEditing?'故障记录已更新。':'故障记录已保存。';reset();
      if(wasEditing){$('fault-edit-host').hidden=true;$('fault-entry-host').append(document.querySelector('.fault-editor'));if($('fault-edit-query').value.trim())await load($('fault-edit-query').value,$('fault-edit-results'),true);}
      else{if($('fault-query').value.trim())await load($('fault-query').value,results,false);showTab('index');}
    }catch(err){status.textContent=err.message;}
  });
  $('fault-search-form').addEventListener('submit',e=>{e.preventDefault();load($('fault-query').value,results,false);});
  $('fault-edit-search-form').addEventListener('submit',e=>{e.preventDefault();load($('fault-edit-query').value,$('fault-edit-results'),true);});
  $('fault-reset').addEventListener('click',reset);
  async function deleteFault(id){
    if(!confirm('确定删除这条故障记录吗？'))return;
    try{
      await request('/api/epc/faults/delete',{method:'POST',headers:{'Content-Type':'application/json','X-Tool-Token':document.querySelector('meta[name="tool-token"]').content},body:JSON.stringify({id})});status.textContent='故障记录已删除。';
      if(Number($('fault-id').value)===Number(id)){reset();$('fault-edit-host').hidden=true;$('fault-entry-host').append(document.querySelector('.fault-editor'));}
      if($('fault-edit-query').value.trim())await load($('fault-edit-query').value,$('fault-edit-results'),true);else $('fault-edit-results').hidden=true;
    }
    catch(err){status.textContent=err.message;}
  }
  async function openEditor(row){
    $('fault-id').value=row.id;$('fault-form-title').textContent='修改故障记录';$('fault-product').value=row.product;
    await loadModelData(row.product,splitModules(row.module),row.materials);
    $('fault-codes').value=row.codes;$('fault-symptom').value=row.symptom;$('fault-cause').value=row.cause;$('fault-checks').value=row.checks;
    $('fault-delete-current').hidden=false;
    if(!$('fault-edit-query').value.trim())$('fault-edit-query').value=$('fault-query').value.trim()||row.codes||row.symptom;
    $('fault-edit-host').append(document.querySelector('.fault-editor'));$('fault-edit-host').hidden=false;showTab('edit');
  }
  function handleResultClick(container){return async e=>{
    const edit=e.target.closest('[data-edit]'),del=e.target.closest('[data-delete]');
    if(edit){
      const row=container._rows.find(x=>x.id===Number(edit.dataset.edit));if(row)await openEditor(row);
    }
    if(del)await deleteFault(del.dataset.delete);
  };}
  results.addEventListener('click',handleResultClick(results));$('fault-edit-results').addEventListener('click',handleResultClick($('fault-edit-results')));
  $('fault-delete-current').addEventListener('click',()=>deleteFault($('fault-id').value));
  function batchRequest(path,payload){return request(path,{method:'POST',headers:{'Content-Type':'application/json','X-Tool-Token':document.querySelector('meta[name="tool-token"]').content},body:JSON.stringify(payload)});}
  $('fault-file').addEventListener('change',()=>{batchVersion++;batchPayload=null;$('fault-import').disabled=true;$('fault-batch-results').innerHTML='';$('fault-batch-status').textContent='';});
  $('fault-preview').addEventListener('click',async()=>{
    const version=++batchVersion;
    const file=$('fault-file').files[0],message=$('fault-batch-status'),preview=$('fault-batch-results');
    batchPayload=null;$('fault-import').disabled=true;preview.innerHTML='';
    if(!file){message.textContent='请先选择 XLSX Excel 工作簿。';return;}
    if(file.size>15_000_000){message.textContent='文件不能超过 15 MB。';return;}
    message.textContent='正在读取并校验文件…';
    try{
      const content=await new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(String(reader.result).split(',')[1]);reader.onerror=()=>reject(new Error('文件读取失败'));reader.readAsDataURL(file);});
      const payload={filename:file.name,content};
      const data=await batchRequest('/api/epc/faults/preview',payload);
      if(version!==batchVersion)return;
      batchPayload=payload;
      message.textContent=`共 ${data.total} 行，有效 ${data.valid} 行，错误 ${data.invalid} 行。${data.duplicate?'该文件已导入，请勿重复上传。':''}`;
      $('fault-import').disabled=Boolean(data.invalid||data.duplicate);
      const displayed=[...data.rows.filter(row=>row.errors.length),...data.rows.filter(row=>!row.errors.length)].slice(0,100);
      preview.innerHTML=`<div class="table-wrap"><table class="table"><thead><tr><th>行号</th><th>机型</th><th>故障代码</th><th>故障现象</th><th>校验结果</th></tr></thead><tbody>${displayed.map(row=>`<tr><td>${row.line}</td><td>${esc(row.product)}</td><td>${esc(row.codes)}</td><td>${esc(row.symptom)}</td><td class="${row.errors.length?'fault-invalid':'fault-valid'}">${row.errors.length?row.errors.map(esc).join('；'):'通过'}</td></tr>`).join('')}</tbody></table></div>${data.rows.length>100?'<p class="field-hint">优先显示错误行，最多显示 100 行；导入时仍会校验全部记录。</p>':''}`;
    }catch(error){if(version===batchVersion)message.textContent=error.message;}
  });
  $('fault-import').addEventListener('click',async()=>{
    if(!batchPayload)return;
    const message=$('fault-batch-status');$('fault-import').disabled=true;message.textContent='正在导入…';
    try{const result=await batchRequest('/api/epc/faults/import',batchPayload);message.textContent=`已导入 ${result.imported} 条故障记录。`;status.textContent=message.textContent;batchPayload=null;$('fault-file').value='';$('fault-batch-results').innerHTML='';$('fault-query').value='';await load();showTab('index');}
    catch(error){message.textContent=error.message;}
  });
  window.refreshEpcFaults=()=>{models();results.hidden=true;$('fault-edit-results').hidden=true;};window.refreshEpcFaults();
})();
