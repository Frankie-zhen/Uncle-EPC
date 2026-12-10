(() => {
  const product = document.getElementById('tn-product');
  if (!product) return;
  const form = document.getElementById('tn-form');
  const list = document.getElementById('tn-records');
  const status = document.getElementById('tn-status');
  const queryButton = document.getElementById('tn-query');
  const deleteButton = document.getElementById('tn-delete');
  let busy = false;

  async function request(action, query, payload) {
    const url = '/api/epc/tn/' + action + (query ? '?' + new URLSearchParams(query) : '');
    const response = await fetch(url, payload ? {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Tool-Token': document.querySelector('meta[name="tool-token"]').content,
      },
      body: JSON.stringify(payload),
    } : {cache: 'no-store'});
    const result = await response.json();
    if (!response.ok) throw new Error(result.error || '操作失败');
    return result;
  }

  async function refresh() {
    const {rows} = await request('manage', {product: product.value.trim()});
    list.replaceChildren();
    for (const {code, title} of rows) {
      const item = document.createElement('li');
      const link = document.createElement('a');
      link.href = '/api/epc/tn/manage-pdf?' + new URLSearchParams({product: product.value.trim(), code});
      link.target = '_blank';
      link.rel = 'noopener';
      link.textContent = title ? code + ' · ' + title : code;
      const select = document.createElement('button');
      select.type = 'button';
      select.textContent = '选中';
      select.onclick = () => {
        form.elements.code.value = code;
        form.elements.title.value = title;
        form.elements.pdf.value = '';
      };
      item.append(link, ' ', select);
      list.append(item);
    }
    return rows.length ? '共 ' + rows.length + ' 条技术通告' : '该机型暂无技术通告';
  }

  async function run(operation) {
    if (busy || !product.reportValidity()) return;
    busy = true;
    product.readOnly = true;
    status.textContent = '处理中…';
    try {
      status.textContent = await operation();
    } catch (error) {
      status.textContent = error.message;
    } finally {
      product.readOnly = false;
      busy = false;
    }
  }

  product.oninput = () => {
    list.replaceChildren();
    form.reset();
    status.textContent = '';
  };
  queryButton.onclick = () => run(refresh);
  form.onsubmit = event => {
    event.preventDefault();
    const action = event.submitter?.value;
    if (!action) return;
    void run(async () => {
      const file = form.elements.pdf.files[0];
      if (!file || file.size > 10 * 1024 * 1024) throw new Error('请选择不超过 10 MiB 的 PDF');
      const payload = {product: product.value, code: form.elements.code.value, title: form.elements.title.value};
      payload.content = await new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(reader.result.split(',', 2)[1]);
        reader.onerror = () => reject(new Error('无法读取 PDF'));
        reader.readAsDataURL(file);
      });
      await request(action, null, payload);
      form.reset();
      return '已保存。' + await refresh();
    });
  };
  deleteButton.onclick = () => {
    if (busy || !product.reportValidity() || !form.elements.code.reportValidity()) return;
    const code = form.elements.code.value.trim();
    if (!confirm('删除 ' + product.value.trim() + ' 的技术通告 ' + code + '？')) return;
    void run(async () => {
      await request('delete', null, {product: product.value, code});
      form.reset();
      return '已删除。' + await refresh();
    });
  };
})();
