'use strict';
// NewLive folding pattern: stable itemId -> one bubble, textContent only. No mic/network/bridge/storage.
(() => {
  const root = document.getElementById('log'), jump = document.getElementById('jump');
  const rows = new Map();
  const atBottom = () => root.scrollHeight - root.scrollTop - root.clientHeight < 60;
  const follow = () => { root.scrollTop = root.scrollHeight; jump.hidden = true; };
  jump.addEventListener('click', follow);
  window.LiveCallTX = { render(state) {
    const stick = atBottom();
    document.getElementById('message').textContent = state.message;
    const turns = state.turns.slice(-200), ids = new Set(turns.map(t => t.itemId));
    for (const [id, entry] of rows) if (!ids.has(id)) { entry.row.remove(); rows.delete(id); }
    const empty = document.getElementById('empty');
    if (turns.length && empty) empty.remove();
    for (const t of turns) {
      let e = rows.get(t.itemId);
      if (!e) {
        const row = document.createElement('article'), who = document.createElement('span'), words = document.createElement('span');
        const caret = document.createElement('span'), time = document.createElement('span');
        who.className = 'who'; words.className = 'words'; caret.className = 'caret'; caret.setAttribute('aria-hidden', 'true'); time.className = 'time';
        time.textContent = new Date().toLocaleTimeString('he-IL', { hour: '2-digit', minute: '2-digit' });
        row.append(who, words, caret, time); root.append(row); e = {row, who, words}; rows.set(t.itemId, e);
      }
      const side = ['me', 'them'].includes(t.speaker) ? t.speaker : 'unknown';
      e.row.className = 'bubble ' + side + (t.final ? ' final' : '');
      e.who.textContent = t.label + (t.heuristic ? ' · משוער, לא ודאי' : '');
      if (e.words.textContent !== t.text) e.words.textContent = t.text;
    }
    if (stick) follow(); else if (turns.length) jump.hidden = false;
  }};
})();
