(function () {
  if (window.__alasaosInlineMenuReady) return;
  window.__alasaosInlineMenuReady = true;

  var installedMenu = null;
  var pendingWrap = null;
  var finalizeTimer = null;
  var observer = null;
  var pendingGuard = null;

  function getMenu() { return document.getElementById('pywebio-scope-menu'); }
  function getContent() { return document.getElementById('pywebio-scope-content'); }
  function getRoot() { return document.getElementById('pywebio-scope-contents'); }

  function closeAll(menu, except) {
    if (!menu) return;
    Array.prototype.forEach.call(menu.querySelectorAll('.alasaos-subitem.open'), function (el) {
      if (el !== except) el.classList.remove('open');
    });
  }

  function resetLoaded(menu) {
    if (!menu) return;
    Array.prototype.forEach.call(menu.querySelectorAll('.alasaos-subitem'), function (el) {
      el.__alasaosLoaded = false;
    });
  }

  function stopObserving() {
    if (observer) {
      observer.disconnect();
      observer = null;
    }
    if (finalizeTimer) {
      clearTimeout(finalizeTimer);
      finalizeTimer = null;
    }
    if (pendingGuard) {
      clearTimeout(pendingGuard);
      pendingGuard = null;
    }
  }

  function restoreContent() {
    var menu = getMenu();
    var content = getContent();
    var root = getRoot();
    if (!menu || !content || !root) return;
    pendingWrap = null;
    stopObserving();
    if (content.parentElement !== root) root.appendChild(content);
    menu.classList.remove('alasaos-keep-open');
    root.classList.remove('alasaos-inline-pending');
    closeAll(menu);
    resetLoaded(menu);
  }

  function observeContent(content) {
    stopObserving();
    observer = new MutationObserver(function () {
      if (!pendingWrap) return;
      if (!content.children.length) return;
      if (finalizeTimer) clearTimeout(finalizeTimer);
      finalizeTimer = setTimeout(finalize, 90);
    });
    observer.observe(content, { childList: true, subtree: true });
    // 服务端异常时退回普通状态，避免菜单卡在过渡态
    pendingGuard = setTimeout(function () {
      var menu = getMenu();
      var root = getRoot();
      if (!pendingWrap || !menu || !root) return;
      pendingWrap = null;
      stopObserving();
      menu.classList.remove('alasaos-keep-open');
      root.classList.remove('alasaos-inline-pending');
    }, 5000);
  }

  function finalize() {
    finalizeTimer = null;
    var menu = getMenu();
    var content = getContent();
    var root = getRoot();
    var wrap = pendingWrap;
    if (!menu || !content || !root || !wrap) return;
    if (!content.children.length) return;
    pendingWrap = null;
    stopObserving();

    menu.classList.remove('container-menu-collapsed');
    menu.classList.remove('alasaos-keep-open');
    root.classList.remove('alasaos-inline-pending');
    content.classList.remove('container-content-collapsed');

    Array.prototype.forEach.call(menu.querySelectorAll('.alasaos-subitem'), function (el) {
      if (el !== wrap) {
        el.classList.remove('open');
        el.__alasaosLoaded = false;
      }
    });

    var panel = wrap.querySelector('.alasaos-subitem-panel');
    if (!panel) {
      panel = document.createElement('div');
      panel.className = 'alasaos-subitem-panel';
      wrap.appendChild(panel);
    }
    panel.appendChild(content);
    wrap.classList.add('alasaos-subitem', 'open');
    wrap.__alasaosLoaded = true;

    var menuTop = menu.getBoundingClientRect().top;
    var wrapTop = wrap.getBoundingClientRect().top;
    menu.scrollTop = Math.max(0, menu.scrollTop + (wrapTop - menuTop) - 6);
  }

  function onCaptureClick(e) {
    var menu = getMenu();
    var content = getContent();
    var root = getRoot();
    if (!menu || !content || !root) return;

    var target = e.target;
    if (!target || !target.closest) return;

    var asideBtn = target.closest('#pywebio-scope-aside button');
    if (asideBtn) {
      restoreContent();
      return;
    }

    var btn = target.closest('button.btn-menu');
    if (!btn || !menu.contains(btn)) return;

    var wrap = btn.closest('div[style*="--menu-"]');
    var inDetails = !!btn.closest('details');
    if (!wrap || !inDetails) {
      // 总览等顶层菜单仍按原逻辑切换页面；提前把内容节点归位，避免被藏在菜单内
      if (content.parentElement !== root) restoreContent();
      return;
    }

    wrap.classList.add('alasaos-subitem');
    var panel = wrap.querySelector('.alasaos-subitem-panel');
    if (wrap.__alasaosLoaded && panel && panel.parentElement === wrap && content.parentElement === panel) {
      // 已加载过：本地展开/收起，不再请求页面
      e.preventDefault();
      e.stopImmediatePropagation();
      var willOpen = !wrap.classList.contains('open');
      closeAll(menu);
      if (willOpen) wrap.classList.add('open');
      return;
    }

    if (pendingWrap === wrap) {
      e.preventDefault();
      e.stopImmediatePropagation();
      return;
    }

    // 允许 PyWebIO 的按钮点击事件继续执行，等设置渲染到 content 后移到当前子项下面
    pendingWrap = wrap;
    closeAll(menu);
    menu.classList.add('alasaos-keep-open');
    root.classList.add('alasaos-inline-pending');
    observeContent(content);
  }

  function ensureInstalled() {
    var menu = getMenu();
    var content = getContent();
    var root = getRoot();
    if (!menu || !content || !root) return;
    if (installedMenu === menu) return;
    installedMenu = menu;
    pendingWrap = null;
    stopObserving();
    if (!window.__alasaosInlineMenuClick) {
      window.__alasaosInlineMenuClick = true;
      document.addEventListener('click', onCaptureClick, true);
    }
    Array.prototype.forEach.call(menu.querySelectorAll('details div[style*="--menu-"]'), function (el) {
      el.classList.add('alasaos-subitem');
    });
  }

  ensureInstalled();
  setInterval(ensureInstalled, 700);
})();