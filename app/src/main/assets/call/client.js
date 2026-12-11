'use strict';
// v0.3.4: the app's ONE screen. Messaging-app chat (one bubble per speaker turn, from CallScreenState), live header
// timer, calm idle state, one problem line + one fix button (lctx://fix/<kind>, handled natively). textContent only.
// No network, no storage: state comes from the app's in-memory CallScreenState via render().
(() => {
  const root = document.getElementById('log'), jump = document.getElementById('jump');
  const rows = new Map();
  let startedAt = 0, timer = null, stateEl = null;
  const atBottom = () => root.scrollHeight - root.scrollTop - root.clientHeight < 80;
  const follow = () => { root.scrollTop = root.scrollHeight; jump.hidden = true; };
  jump.addEventListener('click', follow);
  document.getElementById('liveCut').addEventListener('click', () => { location.href = 'lctx://live/disconnect'; });
  document.getElementById('liveClose').addEventListener('click', () => { location.href = 'lctx://live/dismiss'; });
  root.addEventListener('scroll', () => { if (atBottom()) jump.hidden = true; });
  const pad = (n) => String(n).padStart(2, '0');
  const tick = () => {
    const s = startedAt ? Math.max(0, Math.floor((Date.now() - startedAt) / 1000)) : 0;
    document.getElementById('timer').textContent = pad(Math.floor(s / 60)) + ':' + pad(s % 60);
  };
  const icon = (problem) => {
    const ns = 'http://www.w3.org/2000/svg', svg = document.createElementNS(ns, 'svg'), p = document.createElementNS(ns, 'path');
    svg.setAttribute('viewBox', '0 0 24 24');
    p.setAttribute('d', problem ? 'M11 7h2v6h-2zm0 8h2v2h-2zM12 2a10 10 0 100 20 10 10 0 000-20z'
      : 'M4 4h11a2 2 0 012 2v6a2 2 0 01-2 2H9l-4 3v-3H4a2 2 0 01-2-2V6a2 2 0 012-2zm16 4h1a1 1 0 011 1v7a1 1 0 01-1 1h-1v2.5L17 17h-5a1 1 0 01-1-1v-1h4a3 3 0 003-3V8z');
    svg.append(p); return svg;
  };
  const showState = (title, line, fix, fixLabel) => {
    rows.forEach(e => e.row.remove()); rows.clear();
    if (!stateEl) { stateEl = document.createElement('div'); root.append(stateEl); }
    stateEl.className = 'state' + (fix ? ' problem' : '');
    stateEl.textContent = '';
    const dot = document.createElement('div'); dot.className = 'dot'; dot.append(icon(!!fix));
    const t = document.createElement('strong'); t.textContent = title;
    stateEl.append(dot, t);
    if (line) { const l = document.createElement('div'); l.textContent = line; stateEl.append(l); }
    if (fix) {
      const b = document.createElement('button'); b.className = 'fix'; b.textContent = fixLabel;
      b.addEventListener('click', () => { location.href = 'lctx://fix/' + encodeURIComponent(fix); });
      stateEl.append(b);
    }
  };
  window.CallScreen = { render(state) {
    document.body.classList.toggle('live', !!state.active);
    document.getElementById('kind').textContent = state.kind || '';
    document.getElementById('notice').textContent = state.notice;
    document.getElementById('engine').textContent = state.active ? state.engine : '';
    document.getElementById('engineLine').textContent = state.active ? state.engineLine : '';
    document.getElementById('instr').textContent = state.active ? (state.instructions || '') : '';
    // v0.3.6: the persistent Live banner: one line per side (+ one-side / failure lines), "נתק Live", and ✕.
    const banner = document.getElementById('liveBanner'), lines = document.getElementById('liveLines');
    const bl = (state.active && state.liveBanner) ? state.liveBanner : [];
    banner.hidden = bl.length === 0;
    banner.classList.toggle('problem', !!state.liveProblem);
    lines.textContent = '';
    bl.forEach(t => { const d = document.createElement('div'); d.textContent = t; lines.append(d); });
    document.getElementById('liveCut').hidden = !state.liveCanDisconnect;
    startedAt = state.startedAt || 0;
    if (state.active && !timer) { timer = setInterval(tick, 1000); }
    if (!state.active && timer) { clearInterval(timer); timer = null; }
    tick();
    const chat = state.chat.slice(-200);
    if (state.problem) { showState(state.problem, '', state.fix, state.fixLabel); return; }
    if (!state.active) { showState(state.idle, '', '', ''); return; }
    if (!chat.length) { showState(state.placeholder || 'מחכה שמישהו ידבר…', '', '', ''); return; }
    if (stateEl) { stateEl.remove(); stateEl = null; }
    const stick = atBottom();
    const ids = new Set(chat.map(t => t.itemId));
    for (const [id, e] of rows) if (!ids.has(id)) { e.row.remove(); rows.delete(id); }
    chat.forEach((t, i) => {
      let e = rows.get(t.itemId);
      if (!e) {
        const row = document.createElement('article'), who = document.createElement('span'), words = document.createElement('span'), caret = document.createElement('span');
        who.className = 'who'; words.className = 'words'; caret.className = 'caret'; caret.setAttribute('aria-hidden', 'true');
        row.append(who, words, caret); root.append(row); e = { row, who, words }; rows.set(t.itemId, e);
      }
      const side = t.speaker === 'me' ? 'me' : (t.speaker === 'live' ? 'live' : 'them');
      const first = i === 0 || chat[i - 1].speaker !== t.speaker;   // speaker label only on the first bubble of a run
      const last = i === chat.length - 1 || chat[i + 1].speaker !== t.speaker;
      e.row.className = 'bubble ' + side + (first ? ' first' : '') + (last ? ' last' : '') + (t.final ? ' final' : '');
      e.who.textContent = first ? t.label : '';
      e.who.hidden = !first;
      if (e.words.textContent !== t.text) e.words.textContent = t.text;
    });
    if (stick) follow(); else jump.hidden = false;
  }};
})();
