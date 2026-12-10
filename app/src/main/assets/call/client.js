'use strict';
// Two speakers, one bubble per turn (NewLive folding pattern from ../web/client.js). textContent only.
// No network, no storage: everything comes from the app's in-memory CallScreenState via render().
(() => {
  const sides = {};
  const pane = (key) => sides[key] || (sides[key] = { log: document.getElementById(key + '-log'), fill: document.getElementById(key + '-fill'), rows: new Map() });
  const draw = (key, s) => {
    const p = pane(key);
    p.fill.style.inlineSize = Math.max(0, Math.min(100, (s.levelDb + 70) / 70 * 100)) + '%';
    const turns = s.turns.slice(-100);
    if (!turns.length) {
      p.rows.clear(); p.log.textContent = '';
      if (s.placeholder) { const b = document.createElement('article'); b.className = 'bubble placeholder'; b.textContent = s.placeholder; p.log.append(b); }
      return;
    }
    const ids = new Set(turns.map(t => t.itemId));
    for (const [id, row] of p.rows) if (!ids.has(id)) { row.el.remove(); p.rows.delete(id); }
    p.log.querySelectorAll('.placeholder').forEach(e => e.remove());
    const stick = p.log.scrollHeight - p.log.scrollTop - p.log.clientHeight < 60;
    for (const t of turns) {
      let row = p.rows.get(t.itemId);
      if (!row) {
        const el = document.createElement('article'), words = document.createElement('span'), caret = document.createElement('span');
        caret.className = 'caret'; caret.setAttribute('aria-hidden', 'true'); el.append(words, caret); p.log.append(el);
        row = { el, words }; p.rows.set(t.itemId, row);
      }
      row.el.className = 'bubble' + (t.final ? ' final' : '');
      if (row.words.textContent !== t.text) row.words.textContent = t.text;
    }
    if (stick) p.log.scrollTop = p.log.scrollHeight;
  };
  window.CallScreen = { render(state) {
    document.getElementById('notice').textContent = state.notice;
    document.getElementById('kind').textContent = state.kind ? 'סוג שיחה: ' + state.kind : (state.active ? '' : 'אין שיחה פעילה');
    document.getElementById('status').textContent = state.status;
    draw('far', state.far); draw('me', state.me);
  }};
})();
