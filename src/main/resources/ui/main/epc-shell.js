(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const titles = {
    'epc-manual': '电子备件手册',
    'epc-tn': '技术通告维护',
    'epc-directory': '结构维护',
    'epc-images': '图片维护',
    'epc-faults': '故障代码维护',
  };
  const buttons = [...document.querySelectorAll('#app-navigation button[data-page]')];

  function permitted(button) {
    if (button.hasAttribute('data-role-hidden') || button.hidden) return false;
    const role = window.roleContent;
    if (!role || role.full) return true;
    const actions = role.policy?.[button.dataset.page];
    return Array.isArray(actions) && actions.includes('read');
  }

  function switchPage(page) {
    const target = buttons.find(b => b.dataset.page === page && permitted(b));
    if (!target) return;
    for (const btn of buttons) {
      const active = btn === target;
      btn.classList.toggle('active', active);
      const panel = $(btn.dataset.page + '-page');
      if (panel) panel.hidden = !active;
    }
    const noPages = $('no-available-pages');
    if (noPages) noPages.hidden = true;
    document.title = (titles[page] || 'EPC') + ' · 嘴欠叔叔搞备件 EPC';
    if (page === 'epc-images') window.refreshEpcImages?.();
    if (page === 'epc-faults') window.refreshEpcFaults?.();
    if (page === 'epc-manual') window.refreshEpcManual?.();
  }

  window.switchPlanningPage = switchPage;

  const toggle = $('sidebar-toggle');
  if (toggle) {
    toggle.addEventListener('click', () => {
      const collapsed = document.body.classList.toggle('sidebar-collapsed');
      toggle.setAttribute('aria-expanded', String(!collapsed));
    });
  }

  for (const btn of buttons) {
    btn.addEventListener('click', () => switchPage(btn.dataset.page));
  }

  window.addEventListener('DOMContentLoaded', () => {
    for (const btn of buttons) {
      if (!permitted(btn)) btn.hidden = true;
    }
    const first = buttons.find(permitted);
    if (first) {
      switchPage(first.dataset.page);
    } else {
      for (const btn of buttons) {
        const panel = $(btn.dataset.page + '-page');
        if (panel) panel.hidden = true;
      }
      const noPages = $('no-available-pages');
      if (noPages) noPages.hidden = false;
    }
  });
})();
