(() => {
  const {hidden, tabs, owners, policy, full} = window.roleContent;
  if (full) return;
  let updating = false;
  function actionAllowed(selector, action) {
    const owner = owners[selector];
    const permission = action === 'export' ? 'read' : 'write';
    return [owner, selector].every(key => (policy[key] || []).includes(permission)
      && (policy[key + '::' + action] || ['write']).includes('write'));
  }
  function hideEmptyMenus() {
    document.querySelectorAll('#app-navigation details').forEach(details => {
      const items = [...details.querySelectorAll('.subnav .nav, .subnav button.nav')];
      if (!items.length) return;
      const visible = items.some(node => !node.hasAttribute('data-role-hidden'));
      if (!visible) {
        details.setAttribute('data-role-hidden', '');
        const wrap = details.parentElement;
        if (wrap && wrap.id !== 'app-navigation') wrap.setAttribute('data-role-hidden', '');
      }
    });
  }
  function update() {
    if (updating) return;
    updating = true;
    try {
      if (hidden) {
        // 长选择器分批处理，避免一次 querySelectorAll 失败导致整菜单未打标。
        for (const part of String(hidden).split(',').map(s => s.trim()).filter(Boolean)) {
          try {
            document.querySelectorAll(part).forEach(node => {
              if (!node.hasAttribute('data-role-hidden')) node.setAttribute('data-role-hidden', '');
            });
          } catch (_) { /* ignore invalid selector fragments */ }
        }
      }
      hideEmptyMenus();
      const byPage = new Map();
      for (const [selector, visible] of Object.entries(tabs)) {
        const tab = document.querySelector(selector);
        if (!tab) continue;
        const owner = owners[selector];
        const page = document.getElementById(owner + '-page');
        const panelId = tab.getAttribute('aria-controls') ||
          (owner === 'master' ? 'master-' + tab.dataset.masterTab + '-panel' :
            owner === 'service-bom' || owner === 'ecn' ? 'sb-' + tab.dataset.tab : '');
        const panelSelector = selector.replace(/data-(customer|installation|mm)-tab/, 'data-$1-panel');
        const panel = panelId ? document.getElementById(panelId) :
          panelSelector !== selector ? document.querySelector(panelSelector) : null;
        if (!visible && panel && !panel.hasAttribute('data-role-hidden')) panel.setAttribute('data-role-hidden', '');
        if (panel && visible) {
          const canWrite = (policy[selector] || []).includes('write') && (policy[owner] || []).includes('write');
          for (const button of panel.querySelectorAll('button[type="submit"], button.danger, [data-role-action]')) {
            if (button.closest('form[id*="search"]') || button.textContent.trim() === '查询') continue;
            const action = button.getAttribute('data-role-action');
            const allowed = action ? actionAllowed(selector, action) : canWrite;
            if (!allowed) {
              if (!button.hasAttribute('data-role-hidden')) button.setAttribute('data-role-hidden', '');
            } else if (button.hasAttribute('data-role-hidden') && button.getAttribute('data-role-hidden') === '') {
              button.removeAttribute('data-role-hidden');
            }
          }
        }
        if (!page || page.hidden) continue;
        const entries = byPage.get(owner) || [];
        entries.push({tab, visible});
        byPage.set(owner, entries);
      }
      // 页面级确认/审批按钮（无 tab 面板时）
      document.querySelectorAll('[data-role-action]').forEach(button => {
        const action = button.getAttribute('data-role-action');
        const page = button.closest('main[id$="-page"]');
        if (!page || !action) return;
        const key = page.id.replace(/-page$/, '');
        const permission = action === 'export' ? 'read' : 'write';
        const allowed = (policy[key] || []).includes(permission)
          && (policy[key + '::' + action] || ['write']).includes('write');
        if (!allowed && !button.hasAttribute('data-role-hidden')) button.setAttribute('data-role-hidden', '');
      });
      for (const entries of byPage.values()) {
        const selected = entries.find(({tab}) => tab.classList.contains('selected') ||
          tab.getAttribute('aria-selected') === 'true');
        if (selected && !selected.visible) entries.find(entry => entry.visible)?.tab.click();
      }
    } finally {
      updating = false;
    }
  }
  new MutationObserver(update).observe(document.body, {childList: true, subtree: true,
    attributes: true, attributeFilter: ['hidden', 'aria-selected', 'class']});
  update();
})();

if (!window.roleContent.workbenchEnabled) {
  document.querySelector('#app-navigation button[id^="nav-"]:not(#nav-workbench):not([data-role-hidden])')?.click();
}
