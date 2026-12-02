(function () {
  'use strict';

  const AN = (typeof Android !== 'undefined') ? Android : {
    getApps: () => '[]', launch() {}, appInfo() {}, uninstall() {},
    haptic() {}, widgetMenu() {}, setWidgetRect() {}, setBlur() {}
  };
  const $ = id => document.getElementById(id);
  const root = document.documentElement;
  const home = $('home'), drawer = $('drawer'), grid = $('grid'), q = $('q');
  const clearBtn = $('clear'), dockApps = $('dockApps'), widgetArea = $('widgetArea');
  const hint = $('hint'), scrim = $('scrim'), menu = $('menu');

  let apps = [], query = '', drawerOpen = false, settling = false, dock = null;
  try { dock = JSON.parse(localStorage.getItem('dock')); } catch (e) { dock = null; }
  if (!Array.isArray(dock)) dock = null;

  const key = a => a.p + '/' + a.c;
  const saveDock = () => { try { localStorage.setItem('dock', JSON.stringify(dock)); } catch (e) {} };
  const launch = a => AN.launch(a.p, a.c);

  function guessDock() {
    const pats = [/dialer|phone/i, /messag|mms|sms/i, /chrome|browser|firefox/i, /camera/i];
    const out = [];
    pats.forEach(p => {
      const a = apps.find(x => p.test(x.p) && !out.includes(key(x)));
      if (a) out.push(key(a));
    });
    return out;
  }

  /* ---------- Jam ---------- */
  function tick() {
    const d = new Date();
    $('time').textContent = String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0');
    $('date').textContent = d.toLocaleDateString('id-ID', { weekday: 'long', day: 'numeric', month: 'long' });
  }

  /* ---------- Daftar aplikasi ---------- */
  window.loadApps = function () {
    try { apps = JSON.parse(AN.getApps()); } catch (e) { apps = []; }
    if (dock === null) { dock = guessDock(); saveDock(); }
    dock = dock.filter(k => apps.some(a => key(a) === k));
    renderDock();
    renderGrid();
  };

  function appEl(a) {
    const d = document.createElement('div');
    d.className = 'app';
    const img = document.createElement('img');
    img.src = '/icons/' + a.p + '.png';
    img.alt = '';
    img.draggable = false;
    const sp = document.createElement('span');
    sp.textContent = a.n;
    d.append(img, sp);
    attachPress(d, a);
    return d;
  }

  function attachPress(el, a) {
    let timer = null, sx = 0, sy = 0, long = false, moved = false;
    const end = () => { clearTimeout(timer); el.classList.remove('pressing'); };
    el.addEventListener('touchstart', e => {
      const t = e.touches[0];
      sx = t.clientX; sy = t.clientY; long = false; moved = false;
      el.classList.add('pressing');
      el.classList.remove('liq'); void el.offsetWidth; el.classList.add('liq');
      clearTimeout(timer);
      timer = setTimeout(() => {
        long = true;
        el.classList.remove('pressing');
        AN.haptic();
        openMenu(a, sx, sy);
      }, 450);
    }, { passive: true });
    el.addEventListener('touchmove', e => {
      const t = e.touches[0];
      if (Math.abs(t.clientX - sx) > 10 || Math.abs(t.clientY - sy) > 10) { moved = true; end(); }
    }, { passive: true });
    el.addEventListener('touchend', e => {
      end();
      if (long) { e.preventDefault(); return; }
      if (!moved) launch(a);
    });
    el.addEventListener('touchcancel', end);
    el.addEventListener('animationend', () => el.classList.remove('liq'));
  }

  function renderDock() {
    dockApps.innerHTML = '';
    dock.forEach(k => {
      const a = apps.find(x => key(x) === k);
      if (a) dockApps.appendChild(appEl(a));
    });
  }

  function filtered() {
    if (!query) return apps;
    const s = x => x.n.toLowerCase().startsWith(query) ? 1 : 0;
    return apps.filter(a => a.n.toLowerCase().includes(query)).sort((x, y) => s(y) - s(x));
  }

  function renderGrid() {
    const list = filtered();
    grid.innerHTML = '';
    if (!list.length) {
      const p = document.createElement('p');
      p.className = 'empty';
      p.textContent = query ? 'Tidak ditemukan' : 'Memuat…';
      grid.appendChild(p);
      return;
    }
    const f = document.createDocumentFragment();
    list.forEach(a => f.appendChild(appEl(a)));
    grid.appendChild(f);
  }

  /* ---------- Menu tahan lama ---------- */
  function openMenu(a, x, y) {
    const k = key(a), inDock = dock.includes(k);
    menu.classList.remove('show');
    menu.innerHTML = '';
    const h = document.createElement('div');
    h.className = 'mh';
    const im = document.createElement('img');
    im.src = '/icons/' + a.p + '.png';
    const nm = document.createElement('span');
    nm.textContent = a.n;
    h.append(im, nm);
    menu.appendChild(h);

    const add = (label, cls, fn) => {
      const b = document.createElement('button');
      b.className = 'mi ' + (cls || '');
      b.textContent = label;
      b.addEventListener('click', () => { closeMenu(); fn(); });
      menu.appendChild(b);
    };
    add('Info Aplikasi', '', () => AN.appInfo(a.p));
    add(inDock ? 'Hapus dari Dock' : 'Tambah ke Dock', '', () => {
      if (inDock) dock = dock.filter(z => z !== k);
      else { dock.push(k); if (dock.length > 4) dock.shift(); }
      saveDock(); renderDock();
    });
    add('Copot Pemasangan (Uninstall)', 'danger', () => AN.uninstall(a.p));

    scrim.hidden = false;
    const w = 236, hh = menu.offsetHeight;
    const left = Math.max(12, Math.min(x - w / 2, innerWidth - w - 12));
    let top = y + 24;
    if (top + hh > innerHeight - 16) top = y - hh - 24;
    top = Math.max(12, top);
    menu.style.left = left + 'px';
    menu.style.top = top + 'px';
    menu.style.transformOrigin = (x - left) + 'px ' + (y - top) + 'px';
    requestAnimationFrame(() => menu.classList.add('show'));
  }
  function closeMenu() { menu.classList.remove('show'); scrim.hidden = true; }
  scrim.addEventListener('click', e => { if (e.target === scrim) closeMenu(); });

  /* ---------- Laci aplikasi ---------- */
  function openDrawer() {
    if (drawerOpen) return;
    drawerOpen = true;
    drawer.classList.add('open');
    home.classList.add('away');
    AN.setBlur(true);
    reportRect();
  }
  function closeDrawer() {
    if (!drawerOpen) return;
    drawerOpen = false;
    settling = true;
    q.blur(); q.value = ''; query = ''; clearBtn.hidden = true;
    renderGrid();
    grid.scrollTop = 0;
    drawer.classList.remove('open');
    home.classList.remove('away');
    AN.setBlur(false);
    setTimeout(() => { settling = false; reportRect(); }, 600);
  }
  $('drawerBtn').addEventListener('click', openDrawer);

  q.addEventListener('input', () => {
    query = q.value.trim().toLowerCase();
    clearBtn.hidden = !query;
    renderGrid();
  });
  q.addEventListener('keydown', e => {
    if (e.key === 'Enter') { const f = filtered()[0]; if (f) launch(f); }
  });
  clearBtn.addEventListener('click', () => {
    q.value = ''; query = ''; clearBtn.hidden = true; renderGrid(); q.focus();
  });

  /* ---------- Gestur geser ---------- */
  let gy = null, gx = 0;
  home.addEventListener('touchstart', e => { gy = e.touches[0].clientY; gx = e.touches[0].clientX; }, { passive: true });
  home.addEventListener('touchmove', e => {
    if (gy === null) return;
    const dy = e.touches[0].clientY - gy, dx = Math.abs(e.touches[0].clientX - gx);
    if (dy < -70 && dx < Math.abs(dy)) { gy = null; openDrawer(); }
  }, { passive: true });
  home.addEventListener('touchend', () => { gy = null; });

  let ds = null;
  drawer.addEventListener('touchstart', e => {
    ds = grid.scrollTop <= 0 ? e.touches[0].clientY : null;
  }, { passive: true });
  drawer.addEventListener('touchmove', e => {
    if (ds !== null && e.touches[0].clientY - ds > 110) { ds = null; closeDrawer(); }
  }, { passive: true });

  /* ---------- Efek sentuh Liquid Glass ---------- */
  function setGlow(g, t) {
    const r = g.getBoundingClientRect();
    g.style.setProperty('--mx', (t.clientX - r.left) + 'px');
    g.style.setProperty('--my', (t.clientY - r.top) + 'px');
  }
  document.addEventListener('touchstart', e => {
    const g = e.target.closest && e.target.closest('.glass');
    if (!g) return;
    setGlow(g, e.touches[0]);
    g.classList.add('touch');
    if (g.classList.contains('wobbly')) {
      g.classList.remove('wob'); void g.offsetWidth; g.classList.add('wob');
    }
  }, { passive: true });
  document.addEventListener('touchmove', e => {
    document.querySelectorAll('.glass.touch').forEach(g => setGlow(g, e.touches[0]));
  }, { passive: true });
  const clearTouch = () => document.querySelectorAll('.glass.touch').forEach(g => g.classList.remove('touch'));
  document.addEventListener('touchend', clearTouch);
  document.addEventListener('touchcancel', clearTouch);
  document.addEventListener('animationend', e => {
    if (e.animationName === 'wob') e.target.classList.remove('wob');
  });

  /* ---------- Widget ---------- */
  $('widgetBtn').addEventListener('click', () => AN.widgetMenu());

  function reportRect() {
    const r = widgetArea.getBoundingClientRect();
    AN.setWidgetRect(r.left, r.top, r.width, r.height, !drawerOpen && !settling);
  }
  if (window.ResizeObserver) new ResizeObserver(reportRect).observe(widgetArea);
  addEventListener('resize', () => setTimeout(reportRect, 50));

  /* ---------- Dipanggil dari Kotlin ---------- */
  window.setInsets = function (t, b) {
    root.style.setProperty('--sat', t + 'px');
    root.style.setProperty('--sab', b + 'px');
    setTimeout(reportRect, 80);
  };
  window.setWidgetCount = function (n) {
    hint.hidden = n > 0;
    widgetArea.classList.toggle('has', n > 0);
  };
  window.handleBack = function () {
    if (!scrim.hidden) closeMenu();
    else if (drawerOpen) closeDrawer();
  };
  window.goHome = function () { closeMenu(); closeDrawer(); };

  /* ---------- Mulai ---------- */
  tick();
  setInterval(tick, 1000);
  window.loadApps();
  setTimeout(reportRect, 200);
})();
