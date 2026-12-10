(function () {
  var root = document.documentElement;
  document.getElementById('theme').addEventListener('click', function () {
    var t = root.dataset.theme === 'light' ? 'dark' : 'light';
    root.dataset.theme = t;
    try { localStorage.setItem('ifbbb.theme', t); } catch (e) {}
  });

  function esc(s) { return String(s).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }
  function inline(s) {
    return esc(s)
      .replace(/`([^`]+)`/g, '<code>$1</code>')
      .replace(/\*\*([^*]+)\*\*/g, '<b>$1</b>')
      .replace(/\[([^\]]+)\]\((https?:\/\/[^)\s]+)\)/g, '<a href="$2" rel="noopener">$1</a>');
  }
  // markdown-lite: headings, bullets, paragraphs
  function md(text) {
    var out = [], list = false;
    String(text || '').replace(/\r/g, '').split('\n').forEach(function (line) {
      var l = line.trim();
      var b = /^[-*]\s+(.*)$/.exec(l);
      if (b) { if (!list) { out.push('<ul>'); list = true; } out.push('<li>' + inline(b[1]) + '</li>'); return; }
      if (list) { out.push('</ul>'); list = false; }
      if (!l) return;
      var h = /^#{1,6}\s+(.*)$/.exec(l);
      if (h) out.push('<h4>' + inline(h[1]) + '</h4>');
      else out.push('<p>' + inline(l) + '</p>');
    });
    if (list) out.push('</ul>');
    return out.join('');
  }
  function fmtDate(d) {
    try { return new Date(d).toLocaleDateString('he-IL', { day: 'numeric', month: 'long', year: 'numeric' }); } catch (e) { return ''; }
  }
  function setVersion(v, date) {
    var el = document.getElementById('ver');
    el.classList.add('on');
    el.querySelector('span').textContent = 'גרסה ' + String(v).replace(/^v/, '') + (date ? ' · ' + fmtDate(date) : '');
  }
  function render(list) {
    var box = document.getElementById('releases');
    if (!list.length) { box.innerHTML = '<p class="muted">עוד אין גרסאות.</p>'; return; }
    box.innerHTML = list.map(function (r, i) {
      return '<article class="rel' + (i === 0 ? ' latest' : '') + '"><div class="rh"><b>' + esc(String(r.version).replace(/^v/, '')) + '</b>' +
        (i === 0 ? '<span class="tag">אחרונה</span>' : '') + '<span class="muted">' + esc(r.date ? fmtDate(r.date) : '') + '</span></div>' +
        '<div class="rb">' + (md(r.notes) || '<p class="muted">ללא פירוט</p>') + '</div></article>';
    }).join('');
  }
  function fallback() {
    return fetch('./version.json?t=' + Date.now(), { cache: 'no-store' })
      .then(function (r) { if (!r.ok) throw 0; return r.json(); })
      .then(function (v) { setVersion(v.version, v.date); render([{ version: v.version, notes: v.notes, date: v.date }]); })
      .catch(function () { document.getElementById('releases').innerHTML = '<p class="muted">לא הצלחתי לטעון את רשימת הגרסאות. <a href="https://github.com/israelb014/ifbbb/releases">לרשימה ב־GitHub</a></p>'; });
  }
  fetch('https://api.github.com/repos/israelb014/ifbbb/releases?per_page=10', { headers: { Accept: 'application/vnd.github+json' } })
    .then(function (r) { if (!r.ok) throw 0; return r.json(); })
    .then(function (rels) {
      rels = (rels || []).filter(function (r) { return !r.draft && !r.prerelease; });
      if (!rels.length) throw 0;
      setVersion(rels[0].tag_name, rels[0].published_at);
      render(rels.map(function (r) { return { version: r.tag_name, notes: r.body, date: r.published_at }; }));
    })
    .catch(fallback);
})();
