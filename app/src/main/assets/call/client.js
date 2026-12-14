'use strict';
// Shield β — the in-call screen. Kotlin calls window.CallScreen.render(state[, theme]) on load and on every change.
// Pure DOM nodes + textContent only; no network, no storage. Everything new is optional: an old snapshot still renders.
(() => {
  const $ = (id) => document.getElementById(id);
  const el = {
    app: $('app'), call: $('call'), alarm: $('alarm'),
    avatar: $('avatar'), letter: $('letter'), phoneIcon: $('phoneIcon'), callerTitle: $('callerTitle'), known: $('known'),
    dir: $('dir'), dirPath: $('dirPath'), dirText: $('dirText'), sep: $('sep'), timer: $('timer'), rec: $('rec'), notice: $('notice'),
    demo: $('demo'), arc: $('arc'), knob: $('knob'), score: $('score'), levelWord: $('levelWord'),
    category: $('category'), chips: $('chips'), advice: $('advice'),
    protection: $('judgeProtection'), protectionTitle: $('judgeProtectionTitle'), protectionText: $('judgeProtectionText'), basis: $('scoreBasis'),
    warn: $('warn'), warnLines: $('warnLines'), warnCut: $('warnCut'), warnClose: $('warnClose'),
    now: $('now'), sum: $('sum'), sumText: $('sumText'), asks: $('asks'), asked: $('asked'), given: $('given'),
    log: $('log'), empty: $('empty'), emptyText: $('emptyText'),
    idle: $('idle'), idleText: $('idleText'), problem: $('problem'), problemText: $('problemText'), fixBtn: $('fixBtn'),
  };
  const jump = $('jump');
  const go = (url) => { location.href = url; };
  const show = (n, on) => { if (n.hidden === !!on) n.hidden = !on; };
  const setText = (n, t) => { t = t == null ? '' : String(t); if (n.textContent !== t) n.textContent = t; };
  const arr = (v) => (Array.isArray(v) ? v.filter((x) => x != null && String(x).trim()).map(String) : []);

  let startedAt = 0, timer = null, fixKind = '', rendered = false;
  el.fixBtn.addEventListener('click', () => { if (fixKind) go('lctx://fix/' + encodeURIComponent(fixKind)); });
  el.warnCut.addEventListener('click', () => go('lctx://live/disconnect'));
  el.warnClose.addEventListener('click', () => go('lctx://live/dismiss'));
  el.demo.addEventListener('click', () => go('lctx://demo/stop'));

  // ---------- timer ----------
  const tick = () => {
    const s = startedAt ? Math.max(0, Math.floor((Date.now() - startedAt) / 1000)) : 0;
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), ss = String(s % 60).padStart(2, '0');
    setText(el.timer, h ? h + ':' + String(m).padStart(2, '0') + ':' + ss : m + ':' + ss);
  };

  // ---------- caller ----------
  const renderCaller = (c, state) => {
    const title = c.title || c.name || c.number || state.kind || 'שיחה פעילה';
    setText(el.callerTitle, title);
    const letter = (c.known === true && /^[\p{L}]/u.test(title)) ? title.trim()[0] : '';
    setText(el.letter, letter); show(el.phoneIcon, !letter);
    const known = c.known === true ? 'yes' : (c.known === false ? 'no' : '');
    show(el.known, !!known);
    if (known) { el.known.className = 'chip ' + known; setText(el.known, known === 'yes' ? 'איש קשר' : 'לא מוכר'); }
    const d = c.direction === 'in' || c.direction === 'incoming' ? 'in' : (c.direction === 'out' || c.direction === 'outgoing' ? 'out' : '');
    show(el.dir, !!d); show(el.sep, !!d && !!startedAt);
    if (d) {
      setText(el.dirText, d === 'in' ? 'נכנסת' : 'יוצאת');
      el.dirPath.setAttribute('d', d === 'in' ? 'M17 7 7 17M7 9v8h8' : 'M7 17 17 7M9 7h8v8');
    }
    show(el.timer, !!startedAt);
    const notice = state.notice || '';
    show(el.rec, !!notice); setText(el.notice, notice);
    show(el.demo, !!state.demo);
  };

  // ---------- the shield meter ----------
  const BANDS = [
    { id: 'safe', min: 0, he: 'בטוח' }, { id: 'warn', min: 25, he: 'חשוד' },
    { id: 'danger', min: 50, he: 'סכנה' }, { id: 'stop', min: 75, he: 'עצור' },
  ];
  const LEVEL_SCORE = { safe: 8, suspicious: 37, danger: 62, stop: 85 };
  const STOP = BANDS[3].min;
  // ONE band function for number, word, colour and banner: the band is always a pure function of the number the
  // user sees, so "59" can never sit next to "עצור". Anti-flicker lives in the TARGET instead (displayTarget below).
  const bandOf = (v) => { let b = 0; while (b < 3 && Math.round(v) >= BANDS[b + 1].min) b++; return b; };
  let judgeAvailable = false;
  let band = 0, shown = 0, target = 0, raf = 0, stopped = false, sigKey = null, askKey = null, nowText = null;
  // Rules: (1) עצור is sticky for the rest of the call: once reached (score ≥ 75, critical, or the judge says stop)
  // the number never drops below 75. (2) Hysteresis: a drop of < 4 points under the current band's floor is held at
  // the floor, so a score wobbling 49↔51 doesn't flip the label.
  const displayTarget = (score, sh) => {
    if (sh.critical || sh.level === 'stop' || score >= STOP) stopped = true;
    if (stopped) return Math.max(score, STOP);
    const b = bandOf(target);
    if (b > 0 && score < BANDS[b].min && score >= BANDS[b].min - 4) return BANDS[b].min;
    return score;
  };
  // No cached partial updates: every call repaints word, colour, banner and advice from `b` and compares against the
  // DOM itself (not a remembered band), so nothing can survive a reset stale. Only the "pop" animation is change-gated.
  const applyBand = (b) => {
    band = b;
    if (el.app.dataset.band !== BANDS[b].id) el.app.dataset.band = BANDS[b].id;
    const word = b === 0 && !judgeAvailable ? 'כללים בלבד' : BANDS[b].he;
    if (!el.levelWord.dataset.hold && el.levelWord.textContent !== word) {
      setText(el.levelWord, word);
      el.levelWord.classList.remove('pop'); void el.levelWord.offsetWidth; el.levelWord.classList.add('pop');
    }
    el.alarm.classList.toggle('on', b === 3);
    el.advice.hidden = b === 0 || !el.advice.textContent;
  };
  const drawGauge = (v) => {
    el.arc.setAttribute('stroke-dasharray', Math.max(0.5, v * 0.75).toFixed(2) + ' 100');
    const a = (135 + v * 2.7) * Math.PI / 180;
    el.knob.setAttribute('cx', (60 + 52 * Math.cos(a)).toFixed(2));
    el.knob.setAttribute('cy', (60 + 52 * Math.sin(a)).toFixed(2));
    setText(el.score, Math.round(v));
    applyBand(bandOf(v));
  };
  const animate = () => {
    const d = target - shown;
    shown = Math.abs(d) < 0.3 ? target : shown + d * 0.09;
    drawGauge(shown);
    raf = shown === target ? 0 : requestAnimationFrame(animate);
  };
  let fresh = true;   // first verdict of a call (or a screen reopened mid-call) snaps instead of sweeping up from 0
  // Call over / problem: repaint EVERYTHING band-derived to safe. applyBand() early-returns when band is unchanged, so a
  // reset that only zeroed `band` left the old word ("סכנה" next to 7) — paint word, alarm, advice and gauge explicitly.
  const resetMeter = () => {
    if (raf) { cancelAnimationFrame(raf); raf = 0; }
    stopped = false; target = shown = 0; fresh = true;
    delete el.levelWord.dataset.hold;
    setText(el.advice, '');
    drawGauge(0);                                     // → applyBand(0): number 0, word בטוח, green, banner off
  };
  const setScore = (s) => {
    target = s;
    if (fresh) { fresh = false; shown = s; drawGauge(s); return; }
    if (!raf) raf = requestAnimationFrame(animate);
  };

  const renderShield = (sh) => {
    const health = sh.judgeAvailability || 'unavailable';
    judgeAvailable = health === 'available' && sh.judgeAvailable === true;
    el.app.dataset.judgeDegraded = String(!judgeAvailable);
    el.app.dataset.judgeAvailability = health;
    applyBand(bandOf(shown)); // health can change without a score change; repaint the qualification immediately
    const healthTitle = {
      loading: 'הבדיקה החכמה עדיין נטענת', disabled: 'הבדיקה החכמה כבויה', no_key: 'הבדיקה החכמה לא זמינה — חסר מפתח',
      reconnecting: 'הבדיקה החכמה מתחברת מחדש', unavailable: 'הבדיקה החכמה לא זמינה',
      gave_up: 'הבדיקה החכמה הפסיקה לפעול'
    };
    show(el.protection, !judgeAvailable);
    setText(el.protectionTitle, healthTitle[health] || healthTitle.unavailable);
    setText(el.protectionText, 'רק כללים קבועים פעילים. ציון נמוך לא אומר שהשיחה בטוחה.');
    show(el.basis, !judgeAvailable);
    let score = Number(sh.score);
    if (!isFinite(score)) score = LEVEL_SCORE[sh.level] || 0;
    score = displayTarget(Math.max(0, Math.min(100, Math.round(score))), sh);
    // text that depends on the band is set before the gauge moves; the band itself follows the animated number
    const goal = bandOf(score);
    if (sh.ready === false) { el.levelWord.dataset.hold = '1'; setText(el.levelWord, 'מתכונן'); }
    else if (el.levelWord.dataset.hold) { delete el.levelWord.dataset.hold; setText(el.levelWord, band === 0 && !judgeAvailable ? 'כללים בלבד' : BANDS[band].he); }
    setText(el.category, sh.categoryHe || (goal === 0 ? (judgeAvailable ? 'לא זוהה סיכון' : 'ציון לפי כללים בלבד') : 'סימנים חשודים בשיחה'));
    setText(el.advice, sh.advice || '');
    el.advice.hidden = band === 0 || !sh.advice;
    setScore(score);

    const signals = arr(sh.signals).slice(0, 3), key = signals.join('|');
    if (key !== sigKey) {
      sigKey = key;
      el.chips.replaceChildren(...signals.map((s) => { const n = document.createElement('span'); n.textContent = s; return n; }));
    }
    show(el.alarm, true);

    // Never reuse an earlier benign AI explanation during critical risk or degraded protection (even in old fixtures).
    const ruleStop = sh.advice || 'עצור! אל תמסור קודים או פרטים אישיים.';
    const noAiExplanation = 'הסבר הבדיקה החכמה אינו זמין.';
    const now = sh.critical || goal === 3
      ? ruleStop + (judgeAvailable ? '' : ' ' + noAiExplanation)
      : !judgeAvailable
        ? (goal > 0 ? 'הכללים זיהו סימנים חשודים בשיחה. ' : 'נבדקים כללים קבועים בלבד; ציון נמוך אינו אישור לבטיחות השיחה. ') + noAiExplanation
        : sh.now || (goal === 0 ? 'מקשיב לשיחה…' : '');
    if (now !== nowText) {
      nowText = now; setText(el.now, now);
      el.now.classList.remove('swap'); void el.now.offsetWidth; el.now.classList.add('swap');
    }
    const explanationCurrent = judgeAvailable && !sh.critical && goal !== 3;
    show(el.sum, explanationCurrent && !!sh.summary); setText(el.sumText, explanationCurrent ? sh.summary || '' : '');

    const asked = arr(sh.asked), given = arr(sh.given), k2 = asked.join('|') + '#' + given.join('|');
    if (k2 !== askKey) {
      askKey = k2;
      const both = new Set(asked.filter((a) => given.includes(a)));
      const fill = (box, items) => box.replaceChildren(...(items.length ? items.map((t) => {
        const n = document.createElement('span'); n.textContent = t; if (both.has(t)) n.className = 'both'; return n;
      }) : [Object.assign(document.createElement('span'), { className: 'none', textContent: '—' })]));
      fill(el.asked, asked); fill(el.given, given);
    }
    show(el.asks, asked.length > 0 || given.length > 0);
  };

  // ---------- Live 1.1 problems ----------
  const renderWarn = (state) => {
    const lines = (state.liveProblem && Array.isArray(state.liveBanner)) ? state.liveBanner.filter(Boolean) : [];
    show(el.warn, lines.length > 0);
    if (lines.length && el.warnLines.textContent !== lines.join('')) {
      el.warnLines.replaceChildren(...lines.map((l) => { const n = document.createElement('div'); n.textContent = l; return n; }));
    }
    show(el.warnCut, !!state.liveCanDisconnect);
  };

  // ---------- the call feed: one bubble per speaker turn, newest last ----------
  const bubbles = new Map();
  // "stuck" = the user is following the newest line. Only the USER scrolling away un-sticks it; layout changes above
  // the feed (cards growing, the banner sliding in) shrink the log, and must not, so we re-follow on resize.
  let stuck = true;
  const atBottom = () => el.log.scrollHeight - el.log.scrollTop - el.log.clientHeight < 48;
  const nearBottom = () => stuck || atBottom();
  const follow = (smooth) => { stuck = true; el.log.scrollTo({ top: el.log.scrollHeight, behavior: smooth ? 'smooth' : 'auto' }); jump.hidden = true; };
  ['touchstart', 'wheel', 'pointerdown'].forEach((ev) => el.log.addEventListener(ev, () => { el.log.dataset.user = '1'; }, { passive: true }));
  el.log.addEventListener('scroll', () => {
    if (atBottom()) { stuck = true; jump.hidden = true; } else if (el.log.dataset.user) stuck = false;
  }, { passive: true });
  ['touchend', 'pointerup'].forEach((ev) => el.log.addEventListener(ev, () => { setTimeout(() => { delete el.log.dataset.user; }, 400); }, { passive: true }));
  if (window.ResizeObserver) new ResizeObserver(() => { if (stuck) follow(); }).observe(el.log);
  jump.addEventListener('click', () => follow(true));

  const renderChat = (state) => {
    const chat = Array.isArray(state.chat) ? state.chat : [];
    show(el.empty, chat.length === 0);
    setText(el.emptyText, state.placeholder || 'ממתין לדיבור בשיחה…');
    const stick = nearBottom();
    let changed = false, prev = '';
    const seen = new Set();
    chat.forEach((t, i) => {
      const id = String(t.itemId != null ? t.itemId : 'i' + i);
      seen.add(id);
      const side = t.speaker === 'me' ? 'me' : (t.speaker === 'live' ? 'live' : 'them');
      const first = side !== prev; prev = side;
      let e = bubbles.get(id);
      if (!e) {
        const node = document.createElement('div');
        const who = document.createElement('span'); who.className = 'who';
        const txt = document.createElement('div'); txt.className = 'txt';
        node.append(who, txt);
        e = { node, who, txt };
        bubbles.set(id, e); changed = true;
      }
      const cls = 'bubble ' + side + (first ? ' first' : '') + (t.final === false ? ' pending' : '');
      if (e.node.className !== cls) e.node.className = cls;
      e.who.textContent = first ? t.label : '';
      if (e.txt.textContent !== (t.text || '')) { e.txt.textContent = t.text || ''; changed = true; }
      if (el.log.children[i] !== e.node) { el.log.insertBefore(e.node, el.log.children[i] || null); changed = true; }
    });
    for (const [id, e] of bubbles) if (!seen.has(id)) { e.node.remove(); bubbles.delete(id); changed = true; }
    if (changed) { if (stick) follow(); else jump.hidden = false; }
  };

  // ---------- render ----------
  const render = (state, theme) => {
    state = state || {};
    rendered = true;
    const t = theme || state.theme;
    document.body.className = t === 'light' ? 'light' : 'dark';
    const active = !!state.active, problem = state.problem || '';
    startedAt = active ? (Number(state.startedAt) || 0) : 0;
    if (active && startedAt && !timer) timer = setInterval(tick, 1000);
    if ((!active || !startedAt) && timer) { clearInterval(timer); timer = null; }
    tick();

    show(el.problem, !!problem);
    if (problem) {
      setText(el.problemText, problem);
      fixKind = state.fix || '';
      setText(el.fixBtn, state.fixLabel || 'תיקון');
      show(el.fixBtn, !!fixKind);
    } else fixKind = '';
    show(el.idle, !active && !problem);
    setText(el.idleText, state.idle || 'מוכן – יתחיל לבד בשיחה הבאה');

    const callOn = active && !problem;
    show(el.call, callOn);
    if (!callOn) {                                   // call over: reset the meter (and sticky עצור) for the next call
      resetMeter();
      return;
    }
    renderCaller(state.caller || {}, state);
    renderShield(state.shield || {});
    renderWarn(state);
    renderChat(state);
  };

  window.CallScreen = { render };
  // Opened without the app (or before its first render): the calm idle screen instead of a blank page.
  setTimeout(() => { if (!rendered) render({ active: false }); }, 700);
})();
