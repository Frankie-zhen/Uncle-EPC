(() => {
  'use strict';
  const key = 'epc-cart-v1';
  const escape = value => String(value ?? '').replace(/[&<>"']/g,
    char => ({'&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;'}[char]));
  const validCode = code => typeof code === 'string' && code.trim() && !/[\r\n]/.test(code);
  const validQuantity = quantity => Number.isSafeInteger(quantity) && quantity > 0;
  const button = (sku, name, label = '加入购物车 ' + sku) => validCode(sku)
    ? `<button type="button" class="epc-cart-add" data-cart-sku="${escape(sku)}" data-cart-name="${escape(name)}" aria-label="${escape(label)}" title="${escape(label)}"><span aria-hidden="true">🛒</span></button>` : '';

  function replacementButton(relation, sku, product, nameFor, companion) {
    const target = companion ? companion.sku : relation.b;
    if (!['one', 'bundle'].includes(relation.type) || relation.a !== sku || target === sku ||
        (relation.effective_status ?? 'active') !== 'active') return '';
    const scope = relation.scope || {};
    const allowed = scope.products || scope.product || [];
    const products = Array.isArray(allowed) ? allowed : allowed.split('、').map(value => value.trim()).filter(Boolean);
    if (!validCode(target) || (products.length && !products.includes(product)) ||
        (scope.coverage === 'partial' && !products.length)) return '';
    return button(target, nameFor(target), (companion ? '加入配套料 ' : '加入替代料 ') + target);
  }

  function mount(root) {
    let items = new Map();
    function read() {
      try {
        const stored = localStorage.getItem(key);
        if (stored === null) return new Map();
        return new Map(JSON.parse(stored).filter(item =>
          validCode(item?.sku) && validQuantity(item.quantity)).map(item => [item.sku, item]));
      } catch {
        return items;
      }
    }
    items = read();

    const entry = root.querySelector('[data-cart-open]');
    const feedback = root.querySelector('[data-cart-feedback]');
    const dialog = document.createElement('dialog');
    dialog.className = 'epc-cart-dialog';
    dialog.setAttribute('aria-labelledby', 'epc-cart-title');
    dialog.innerHTML = `
      <header class="epc-cart-toolbar"><h2 id="epc-cart-title">购物车</h2><button type="button" data-action="close">关闭</button></header>
      <div class="epc-cart-items"></div>
      <div class="epc-cart-toolbar">
        <button type="button" data-action="clear">清空购物车</button>
        <button type="button" data-action="copy">复制全部编码</button>
      </div>
      <p role="status"></p>
      <textarea hidden readonly aria-label="待手动复制的物料编码"></textarea>`;
    root.append(dialog);
    const rows = dialog.querySelector('.epc-cart-items');
    const status = dialog.querySelector('[role="status"]');
    const manual = dialog.querySelector('textarea');
    let canReadStorage = true;

    function refresh() {
      entry.textContent = `购物车（${items.size}）`;
      if (!dialog.open) return;
      const focused = document.activeElement;
      const sku = focused.closest('[data-row-sku]')?.dataset.rowSku;
      const selector = focused.dataset.action ? `[data-action="${focused.dataset.action}"]` : '[data-quantity]';
      rows.innerHTML = [...items.values()].map(item => `
        <div class="epc-cart-row" data-row-sku="${escape(item.sku)}">
          <div><strong>${escape(item.sku)}</strong> <span>${escape(item.name)}</span></div>
          <div class="epc-cart-quantity">
            <button type="button" data-action="minus" aria-label="减少 ${escape(item.sku)} 数量" ${item.quantity===1?'disabled':''}>−</button>
            <input type="text" inputmode="numeric" value="${item.quantity}" data-quantity aria-label="${escape(item.sku)} 数量">
            <button type="button" data-action="plus" aria-label="增加 ${escape(item.sku)} 数量" ${item.quantity===Number.MAX_SAFE_INTEGER?'disabled':''}>+</button>
            <button type="button" data-action="remove" aria-label="移除 ${escape(item.sku)}">移除</button>
          </div>
        </div>`).join('') || '<p>购物车为空。</p>';
      if (sku) {
        const row = [...rows.children].find(element => element.dataset.rowSku === sku);
        const target = row?.querySelector(selector);
        (target && !target.disabled ? target : row?.querySelector('[data-quantity]') || dialog.querySelector('[data-action="close"]')).focus();
      }
      dialog.querySelector('[data-action="clear"]').disabled = !items.size;
      dialog.querySelector('[data-action="copy"]').disabled = !items.size;
      manual.hidden = true;
      manual.value = '';
    }

    function save(redraw = true) {
      try {
        localStorage.setItem(key, JSON.stringify([...items.values()]));
      } catch {
        canReadStorage = false;
      }
      if (redraw) refresh();
      return canReadStorage ? '' : ' 当前浏览器无法保存，刷新后可能丢失。';
    }
    function sync() {
      if (canReadStorage) items = read();
    }
    function close() {
      if (dialog.open) dialog.close();
      status.textContent = '';
      manual.hidden = true;
      manual.value = '';
      feedback.textContent = '';
    }

    root.addEventListener('click', event => {
      const add = event.target.closest('[data-cart-sku]');
      if (!add) return;
      sync();
      const {cartSku:sku, cartName:name} = add.dataset;
      if (!validCode(sku)) return;
      const previous = items.get(sku);
      const quantity = Math.min(Number.MAX_SAFE_INTEGER, (previous?.quantity || 0) + 1);
      items.set(sku, {sku, name:previous?.name || name, quantity});
      feedback.textContent = `已加入 ${sku}，数量 ${quantity}。${save()}`;
    });
    entry.addEventListener('click', () => {
      sync();
      status.textContent = '';
      dialog.showModal();
      refresh();
    });
    dialog.addEventListener('change', event => {
      const input = event.target;
      if (!input.matches('[data-quantity]')) return;
      sync();
      const item = items.get(input.closest('[data-row-sku]').dataset.rowSku);
      const quantity = /^\d+$/.test(input.value.trim()) ? Number(input.value) : NaN;
      if (!item || !validQuantity(quantity)) {
        input.value = item?.quantity ?? '';
        status.textContent = item ? '请输入大于 0 的整数。' : '该物料已移除。';
        return;
      }
      item.quantity = quantity;
      // Keep the row in place so blur followed by a button click still works.
      status.textContent = save(false).trim();
      input.value = quantity;
      const row = input.closest('[data-row-sku]');
      row.querySelector('[data-action="minus"]').disabled = quantity === 1;
      row.querySelector('[data-action="plus"]').disabled = quantity === Number.MAX_SAFE_INTEGER;
      manual.hidden = true;
    });
    dialog.addEventListener('click', async event => {
      const action = event.target.closest('[data-action]')?.dataset.action;
      if (!action) return;
      if (action === 'close') return close();
      sync();
      if (action === 'copy') {
        if (!items.size) return refresh();
        const codes = [...items.keys()].join('\n');
        let copied = false;
        if (navigator.clipboard?.writeText) {
          try {
            await navigator.clipboard.writeText(codes);
            copied = true;
          } catch {}
        }
        if (!dialog.open) return;
        if (!copied) {
          manual.value = codes;
          manual.hidden = false;
          manual.focus();
          manual.select();
          try { copied = document.execCommand('copy'); } catch {}
          manual.hidden = copied;
          if (copied) dialog.querySelector('[data-action="copy"]').focus();
        }
        status.textContent = copied ? '已复制全部编码，可粘贴到 CRM。' : '请手动复制文本框中的编码。';
        return;
      }
      if (action === 'clear') {
        if (!items.size || !window.confirm('清空购物车中的全部物料？')) return;
        items.clear();
      } else {
        const sku = event.target.closest('[data-row-sku]').dataset.rowSku;
        const item = items.get(sku);
        if (!item) return refresh();
        if (action === 'remove') items.delete(sku);
        if (action === 'minus') item.quantity = Math.max(1, item.quantity - 1);
        if (action === 'plus') item.quantity = Math.min(Number.MAX_SAFE_INTEGER, item.quantity + 1);
      }
      status.textContent = save().trim();
    });
    window.addEventListener('storage', event => {
      if (event.key !== key && event.key !== null) return;
      sync();
      refresh();
    });
    refresh();
    return {close};
  }
  window.epcCart = {button, replacementButton, mount};
})();
