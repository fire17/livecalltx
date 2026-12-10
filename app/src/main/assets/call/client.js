'use strict';
// v0.3.3: ONE conversation like the demo (../web/client.js folding pattern): one bubble per speaker turn, the live
// bubble grows in place, "אני" on the right, "הצד השני" on the left, newest at the bottom, auto-scroll.
// textContent only. No network, no storage: state comes from the app's in-memory CallScreenState via render().
(() => {
  const root = document.getElementById('log'), jump = document.getElementById('jump');
  const rows = new Map();
  const atBottom = () => root.scrollHeight - root.scrollTop - root.clientHeight < 60;
  const follow = () => { root.scrollTop = root.scrollHeight; jump.hidden = true; };
  jump.addEventListener('click', follow);
  const meter = (id, db) => { document.getElementById(id).style.inlineSize = Math.max(0, Math.min(100, (db + 70) / 70 * 100)) + '%'; };
  window.CallScreen = { render(state) {
    document.getElementById('notice').textContent = state.notice;
    document.getElementById('kind').textContent = state.kind || '';
    document.getElementById('status').textContent = state.status;
    meter('far-fill', state.far.levelDb); meter('me-fill', state.me.levelDb);
    const stick = atBottom();
    const chat = state.chat.slice(-200), ids = new Set(chat.map(t => t.itemId));
    for (const [id, e] of rows) if (!ids.has(id)) { e.row.remove(); rows.delete(id); }
    let empty = document.getElementById('empty');
    if (chat.length && empty) empty.remove();
    if (!chat.length) {
      if (!empty) { empty = document.createElement('div'); empty.id = 'empty'; root.append(empty); }
      empty.textContent = state.placeholder || (state.active ? 'מקשיב…' : 'אין שיחה פעילה');
      return;
    }
    for (const t of chat) {
      let e = rows.get(t.itemId);
      if (!e) {
        const row = document.createElement('article'), who = document.createElement('span'), words = document.createElement('span');
        const caret = document.createElement('span'), time = document.createElement('span');
        who.className = 'who'; words.className = 'words'; caret.className = 'caret'; caret.setAttribute('aria-hidden', 'true'); time.className = 'time';
        time.textContent = new Date().toLocaleTimeString('he-IL', { hour: '2-digit', minute: '2-digit' });
        row.append(who, words, caret, time); root.append(row); e = { row, who, words }; rows.set(t.itemId, e);
      }
      e.row.className = 'bubble ' + (t.speaker === 'me' ? 'me' : 'them') + (t.final ? ' final' : '');
      e.who.textContent = t.label;
      if (e.words.textContent !== t.text) e.words.textContent = t.text;
    }
    if (stick) follow(); else jump.hidden = false;
  }};
})();
