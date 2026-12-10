(()=>{
  const page=document.getElementById('epc-images-page');
  if(!page)return;
  const $=id=>document.getElementById('image-'+id);
  const token=()=>document.querySelector('meta[name="tool-token"]').content;
  const staged=new Map();
  let excelPayload=null,excelSeq=0;
  let querySku='',queryStage=null,queryObjectUrl='';
  const identity=(kind,key)=>JSON.stringify([kind,key]);
  const photoUrl=(kind,key)=>'/api/epc/images/photo?kind='+encodeURIComponent(kind)+'&key='+encodeURIComponent(key)+'&t='+Date.now();
  function message(value,error=false){$('message').textContent=value;$('message').className=error?'image-error':'image-success';}
  async function json(response){const value=await response.json();if(!response.ok)throw Error(value.error||'操作失败');return value;}
  function save(items){return fetch('/api/epc/images/save',{method:'POST',headers:{'Content-Type':'application/json','X-Tool-Token':token()},body:JSON.stringify({items})}).then(json);}
  function preview(container,status,kind,key,url=''){
    container.replaceChildren();
    if(status==='none'){container.textContent='暂无照片';return;}
    if(status!=='photo'){container.textContent='待维护照片';return;}
    const img=document.createElement('img');img.alt='照片预览';img.src=url||photoUrl(kind,key);
    img.onerror=()=>{container.textContent='照片读取失败';};
    container.append(img);
  }
  function setStage(kind,key,stage,previewNode,statusNode){
    const id=identity(kind,key),old=staged.get(id);
    if(old?.url)URL.revokeObjectURL(old.url);
    if(!staged.has(id)&&staged.size>=200){if(stage.url)URL.revokeObjectURL(stage.url);message('待提交总数最多200项，请先提交。',true);return;}
    staged.set(id,stage);stagedCount();
    preview(previewNode,stage.status,kind,key,stage.url);
    statusNode.textContent=stage.status==='none'?'已处理（待提交）':'待确认提交';
    statusNode.className='image-state pending';
  }
  function buildRow(row){
    const wrapper=document.createElement('div');wrapper.className='image-row';
    const info=document.createElement('div');info.className='image-row-info';
    const category=document.createElement('small');category.textContent={model:'机型信息',module:'所属模块',part:'物料编码'}[row.kind];
    const label=document.createElement('strong');label.textContent=row.label;
    info.append(category,label);
    if(row.name){const name=document.createElement('span');name.textContent=row.name;info.append(name);}
    const controls=document.createElement('div');controls.className='image-row-controls';
    const file=document.createElement('input');file.type='file';file.accept='image/jpeg,image/png,image/webp,.jpg,.jpeg,.png,.webp';file.setAttribute('aria-label',row.label+' 图片上传路径');
    const none=document.createElement('button');none.type='button';none.className='outline';none.textContent='暂无照片';
    controls.append(file,none);
    const view=document.createElement('div');view.className='image-preview';
    const state=document.createElement('span');state.className='image-state';
    state.textContent=row.status==='pending'?'待维护':row.status==='none'?'已处理 · 暂无照片':'已处理 · 已有照片';
    const stagedRow=staged.get(identity(row.kind,row.key));
    if(stagedRow){preview(view,stagedRow.status,row.kind,row.key,stagedRow.url);state.textContent=stagedRow.status==='none'?'已处理（待提交）':'待确认提交';}
    else preview(view,row.status,row.kind,row.key);
    file.onchange=()=>{
      const chosen=file.files[0];if(!chosen)return;
      if(chosen.size>5_000_000){message('每张照片须小于 5 MB',true);file.value='';return;}
      const url=URL.createObjectURL(chosen);
      setStage(row.kind,row.key,{kind:row.kind,key:row.key,status:'photo',file:chosen,url},view,state);
    };
    none.onclick=()=>{file.value='';setStage(row.kind,row.key,{kind:row.kind,key:row.key,status:'none'},view,state);};
    wrapper.append(info,controls,view,state);
    return wrapper;
  }
  let pendingRows=[],filteredRows=[],pageNumber=1;
  function stagedCount(){$('staged-count').textContent=`已选择 ${staged.size} 项待提交（翻页、搜索后保留）`;}
  function renderPending(){
    const model=$('pending-model').value.trim().toLowerCase(),sku=$('pending-sku').value.trim().toLowerCase();
    filteredRows=pendingRows.filter(row=>row.product.toLowerCase().includes(model)&&(!sku||(row.kind==='part'&&row.sku.toLowerCase().includes(sku))));
    const pages=Math.max(1,Math.ceil(filteredRows.length/10));pageNumber=Math.min(pageNumber,pages);
    const list=$('new-list');list.replaceChildren();
    for(const row of filteredRows.slice((pageNumber-1)*10,pageNumber*10)){
      const node=buildRow(row),model=document.createElement('small');model.textContent='机型：'+row.product;node.firstChild.prepend(model);list.append(node);
    }
    if(!filteredRows.length)list.textContent='没有符合条件的待维护项。';
    $('pending-page').textContent=`第 ${pageNumber} / ${pages} 页 · 查询到 ${filteredRows.length} 行 · 每页最多10行`;
    $('pending-prev').disabled=pageNumber===1;$('pending-next').disabled=pageNumber===pages;
    stagedCount();
  }
  async function refresh(){
    try{
      const data=await json(await fetch('/api/epc/images/state',{cache:'no-store'}));
      const options=$('excel-models');if(options){options.replaceChildren();for(const group of data.groups){if(group.product==='单独新增物料编码')continue;const option=document.createElement('option');option.value=group.product;options.append(option);}}
      $('pending-count').textContent=`当前新增 ${data.pending_codes} 个物料编码，待维护照片`;
      pendingRows=data.groups.flatMap(group=>group.rows.filter(row=>row.status==='pending').map(row=>({...row,product:group.product})));
      renderPending();
    }catch(error){message(error.message,true);}
  }
  $('pending-form').onsubmit=event=>{event.preventDefault();pageNumber=1;renderPending();};
  $('pending-reset').onclick=()=>{$('pending-model').value='';$('pending-sku').value='';pageNumber=1;renderPending();};
  $('pending-prev').onclick=()=>{pageNumber--;renderPending();};
  $('pending-next').onclick=()=>{pageNumber++;renderPending();};
  $('export').onclick=()=>{
    if(!filteredRows.length){message('没有可下载的查询结果。',true);return;}
    const cell=value=>'"'+String(value??'').replace(/^[=+@\-\t\r]/,"'$&").replaceAll('"','""')+'"';
    const rows=[['机型','类型','物料编码','名称或模块','状态'],...filteredRows.map(row=>[row.product,{model:'整机',module:'模块',part:'物料'}[row.kind],row.sku,row.name||row.label,'待维护'])];
    const url=URL.createObjectURL(new Blob(['\ufeff'+rows.map(row=>row.map(cell).join(',')).join('\r\n')],{type:'text/csv;charset=utf-8'}));
    const link=document.createElement('a');link.href=url;link.download='EPC待维护照片查询清单.csv';link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
  };
  $('batch-import').onclick=()=>{
    const files=Array.from($('batch-files').files),errors=[],items=[],seen=new Set();
    const allowed=new Set(filteredRows.filter(row=>row.kind==='part').map(row=>row.sku));
    if(!files.length||files.length>200){message('请选择1至200张图片。',true);return;}
    for(const file of files){
      const sku=file.name.replace(/\.(jpg|jpeg|png|webp)$/i,'');
      if(!/\.(jpg|jpeg|png|webp)$/i.test(file.name)||!file.size||file.size>5_000_000)errors.push(file.name+'：格式或大小无效');
      else if(!allowed.has(sku))errors.push(file.name+'：不在当前待维护查询结果中');
      else if(seen.has(sku)||staged.has(identity('part',sku)))errors.push(file.name+'：重复选择');
      else {seen.add(sku);items.push({kind:'part',key:sku,status:'photo',file});}
    }
    if(staged.size+items.length>200){message('待提交总数最多200项，请先提交已有选择。',true);return;}
    if(errors.length){message('本次未导入，请修正：'+errors.join('；'),true);return;}
    for(const item of items){item.url=URL.createObjectURL(item.file);staged.set(identity(item.kind,item.key),item);}
    $('batch-files').value='';renderPending();message(`已导入 ${items.length} 张图片，请确认提交。`);
  };
  function clearExcel(){excelSeq++;excelPayload=null;$('excel-commit').disabled=true;$('excel-result').replaceChildren();$('excel-status').textContent='';}
  $('excel-model').oninput=clearExcel;$('excel-file').onchange=clearExcel;
  function excelPreviewTable(data){
    const table=document.createElement('table'),head=document.createElement('tr');
    for(const name of ['行号','类型','匹配位置','处理','现有图片','导入图片']){const th=document.createElement('th');th.textContent=name;head.append(th);}table.append(head);
    for(const row of data.rows||[]){const tr=document.createElement('tr');for(const value of [row.row,row.type,row.label+' · 图'+row.number,row.action]){const td=document.createElement('td');td.textContent=value;tr.append(td);}
      const old=document.createElement('td');if(row.action!=='新增图片'){const img=document.createElement('img');img.alt='现有图片';img.style.maxWidth='140px';img.style.maxHeight='100px';img.src=photoUrl(row.kind,row.key);old.append(img);}tr.append(old);
      const next=document.createElement('td'),img=document.createElement('img');img.alt='导入图片';img.src=row.thumbnail;img.style.maxWidth='140px';img.style.maxHeight='100px';next.append(img);tr.append(next);table.append(tr);
    }
    for(const error of data.errors||[]){const tr=document.createElement('tr'),td=document.createElement('td');td.colSpan=6;td.className='image-error';td.textContent=(error.row?'第'+error.row+'行：':'')+error.reason;tr.append(td);table.append(tr);}
    $('excel-result').replaceChildren(table);
  }
  async function excelRequest(url,payload){return json(await fetch(url,{method:'POST',headers:{'Content-Type':'application/json','X-Tool-Token':token()},body:JSON.stringify(payload)}));}
  $('excel-preview').onclick=async()=>{
    clearExcel();const seq=excelSeq,button=$('excel-preview');
    try{const file=$('excel-file').files[0],product=$('excel-model').value.trim();if(!product)throw Error('请选择准确机型');if(!file||!file.name.toLowerCase().endsWith('.xlsx')||file.size>20_000_000)throw Error('请选择不超过20 MB的XLSX文件');
      button.disabled=true;$('excel-status').textContent='正在读取图片并核对目标…';const payload={product,filename:file.name,content:await encode(file)};
      const data=await excelRequest('/api/epc/images/preview-file',payload);if(seq!==excelSeq)return;excelPreviewTable(data);
      $('excel-status').textContent=data.errors?.length?'发现 '+data.errors.length+' 项错误，请修正后重新上传。':'已核对 '+data.count+' 张图片，请检查新增或替换结果后确认。';
      if(!data.errors?.length){excelPayload={...payload,token:data.token};$('excel-commit').disabled=false;}
    }catch(error){if(seq===excelSeq)$('excel-status').textContent=error.message;}finally{button.disabled=false;}
  };
  $('excel-commit').onclick=async()=>{
    if(!excelPayload)return;const payload=excelPayload;excelPayload=null;$('excel-commit').disabled=true;$('excel-preview').disabled=true;
    try{const result=await excelRequest('/api/epc/images/import-file',payload);$('excel-status').textContent='已保存 '+result.saved+' 张图片。';await refresh();}
    catch(error){$('excel-status').textContent=error.message+'；请重新预览后再导入。';}
    finally{$('excel-preview').disabled=false;}
  };
  async function encode(file){
    const bytes=new Uint8Array(await file.arrayBuffer());let binary='';
    for(let i=0;i<bytes.length;i+=8192)binary+=String.fromCharCode(...bytes.subarray(i,i+8192));
    return btoa(binary);
  }
  $('submit').onclick=async()=>{
    if(!staged.size){message('请先上传照片或逐行选择“暂无照片”。',true);return;}
    const button=$('submit');button.disabled=true;
    try{
      const items=[];
      for(const stage of staged.values())items.push(stage.status==='none'?{kind:stage.kind,key:stage.key,status:'none'}:
        {kind:stage.kind,key:stage.key,status:'photo',content:await encode(stage.file)});
      const result=await save(items);
      for(const stage of staged.values())if(stage.url)URL.revokeObjectURL(stage.url);
      staged.clear();await refresh();message(`已保存 ${result.saved} 行照片维护结果。`);
    }catch(error){message(error.message,true);}finally{button.disabled=false;}
  };
  function queryDisplay(data){
    const result=$('query-result');result.replaceChildren();
    const info=document.createElement('div');info.className='image-query-info';
    const code=document.createElement('strong');code.textContent=data.sku;
    const name=document.createElement('span');name.textContent=data.name;
    info.append(code,name);
    const view=document.createElement('div');view.className='image-query-preview';
    preview(view,data.status,'part',data.sku);
    const edit=document.createElement('button');edit.type='button';edit.className='outline';edit.textContent='修改';
    const controls=document.createElement('div');controls.className='image-query-edit';controls.hidden=true;
    const file=document.createElement('input');file.type='file';file.accept='image/jpeg,image/png,image/webp,.jpg,.jpeg,.png,.webp';file.setAttribute('aria-label','图片上传路径');
    const confirm=document.createElement('button');confirm.type='button';confirm.className='primary';confirm.textContent='确认';
    const none=document.createElement('button');none.type='button';none.className='outline';none.textContent='暂无照片';
    controls.append(file,confirm,none);
    edit.onclick=()=>{controls.hidden=false;edit.hidden=true;};
    file.onchange=()=>{
      const chosen=file.files[0];if(!chosen)return;
      if(chosen.size>5_000_000){message('每张照片须小于 5 MB',true);file.value='';return;}
      if(queryObjectUrl)URL.revokeObjectURL(queryObjectUrl);
      queryObjectUrl=URL.createObjectURL(chosen);
      queryStage={kind:'part',key:data.sku,status:'photo',file:chosen};
      preview(view,'photo','part',data.sku,queryObjectUrl);
    };
    none.onclick=()=>{
      if(queryObjectUrl)URL.revokeObjectURL(queryObjectUrl);queryObjectUrl='';file.value='';
      queryStage={kind:'part',key:data.sku,status:'none'};preview(view,'none','part',data.sku);
    };
    confirm.onclick=async()=>{
      if(!queryStage){message('请先选择照片或点击“暂无照片”。',true);return;}
      confirm.disabled=true;
      try{
        const item=queryStage.status==='none'?queryStage:{...queryStage,content:await encode(queryStage.file)};
        delete item.file;
        await save([item]);
        if(queryObjectUrl)URL.revokeObjectURL(queryObjectUrl);queryObjectUrl='';queryStage=null;
        const fresh=await json(await fetch('/api/epc/images/lookup?sku='+encodeURIComponent(data.sku),{cache:'no-store'}));
        queryDisplay(fresh);await refresh();message('照片修改已保存。');
      }catch(error){message(error.message,true);}finally{confirm.disabled=false;}
    };
    result.append(info,view,edit,controls);
  }
  $('query-form').onsubmit=async event=>{
    event.preventDefault();const sku=$('query-sku').value.trim();
    if(queryObjectUrl)URL.revokeObjectURL(queryObjectUrl);queryObjectUrl='';queryStage=null;querySku=sku;
    $('query-result').replaceChildren();
    try{queryDisplay(await json(await fetch('/api/epc/images/lookup?sku='+encodeURIComponent(sku),{cache:'no-store'})));message('已查询物料照片。');}
    catch(error){message(error.message,true);}
  };
  $('tab-new').onclick=()=>{
    $('tab-new').classList.add('selected');$('tab-new').setAttribute('aria-selected','true');
    $('tab-query').classList.remove('selected');$('tab-query').setAttribute('aria-selected','false');
    $('panel-new').hidden=false;$('panel-query').hidden=true;refresh();
  };
  $('tab-query').onclick=()=>{
    $('tab-query').classList.add('selected');$('tab-query').setAttribute('aria-selected','true');
    $('tab-new').classList.remove('selected');$('tab-new').setAttribute('aria-selected','false');
    $('panel-query').hidden=false;$('panel-new').hidden=true;
  };
  window.refreshEpcImages=refresh;
})();
