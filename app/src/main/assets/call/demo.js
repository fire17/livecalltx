'use strict';
// Shield β — self-playing demo. Runs ONLY when the page is opened with #demo (or window.SHIELD_DEMO is set), e.g. in a
// desktop browser or when the app loads index.html#demo. It feeds window.CallScreen.render() the same snapshot shape
// the app sends, so the demo exercises the real renderer. Invented bank-impersonation scam, invented text only.
(() => {
  const wanted = () => window.SHIELD_DEMO || /(^|[#&])demo\b/.test(location.hash);
  const T = (sec, who, text, shield) => ({ sec, who, text, shield });
  // who: 'them' (המתקשר), 'me' (אני). shield: the verdict right after this line is final.
  const SCRIPT = [
    T(1.5, 'them', 'שלום, מדברים מהמחלקה לאבטחת חשבונות של הבנק.', { score: 8, signals: [], now: 'המתקשר מציג את עצמו כנציג בנק.' }),
    T(5.5, 'me', 'כן, שלום. מה קרה?', { score: 10 }),
    T(9.5, 'them', 'זיהינו ניסיון חיוב חריג בכרטיס שלך, אלפיים ארבע מאות שקל באתר בחו״ל.', {
      score: 22, now: 'מספרים לך על חיוב חריג בכרטיס.', signals: ['טענה על פעילות חשודה בחשבון'] }),
    T(15.5, 'me', 'מה? לא עשיתי שום קנייה כזאת.', { score: 24 }),
    T(19.5, 'them', 'אל דאגה, אנחנו יכולים לחסום את זה, אבל צריך לפעול מהר, בעוד כמה דקות החיוב יעבור.', {
      score: 38, category: 'bank_impersonation', categoryHe: 'התחזות לבנק', advice: 'בנק אמיתי לא ילחיץ אותך בטלפון.',
      now: 'מלחיצים אותך לפעול מהר.', signals: ['לחץ זמן', 'טענה על פעילות חשודה בחשבון'] }),
    T(26.5, 'them', 'בשביל לאמת שזה אתה, תגיד לי בבקשה את מספר תעודת הזהות שלך.', {
      score: 47, now: 'מבקשים ממך את מספר תעודת הזהות.', asked: ['תעודת זהות'],
      signals: ['ביקש מספר תעודת זהות', 'לחץ זמן', 'התחזות לבנק'] }),
    T(32.5, 'me', 'זה שלוש אחת שתיים, ארבע חמש שש, שבע שמונה תשע.', {
      score: 58, now: 'מסרת את מספר תעודת הזהות שלך.', given: ['תעודת זהות'], advice: 'אל תמסור פרטים נוספים.',
      signals: ['מסרת מספר תעודת זהות', 'ביקש מספר תעודת זהות', 'לחץ זמן'] }),
    T(38.5, 'them', 'מצוין. עכשיו שלחנו לך הודעת SMS עם קוד חסימה. תקריא לי אותו כדי שנבטל את החיוב.', {
      score: 71, now: 'מבקשים שתקריא קוד שקיבלת ב-SMS.', asked: ['תעודת זהות', 'קוד SMS'], advice: 'אל תקריא את הקוד לאף אחד.',
      signals: ['ביקש קוד חד-פעמי מ-SMS', 'התחזות לבנק', 'לחץ זמן'] }),
    T(45.5, 'me', 'רגע, הגיעה הודעה… כתוב פה לא למסור את הקוד לאף אחד.', { score: 68 }),
    T(50.5, 'them', 'זה רק אוטומטי, זה בסדר, אני מהבנק. מהר, תקריא את הקוד לפני שהכסף יורד.', {
      score: 80, now: 'מתעקשים שתקריא את הקוד, למרות האזהרה.', advice: 'נתק עכשיו והתקשר לבנק מהמספר שעל הכרטיס.',
      signals: ['ביקש קוד חד-פעמי מ-SMS', 'ביטל את אזהרת הבנק', 'לחץ זמן'] }),
    T(57.5, 'me', 'אוקיי… הקוד הוא ארבע, שבע, אחת…', {
      score: 94, critical: true, now: 'אתה מקריא קוד חד-פעמי למתקשר. עצור עכשיו.', given: ['תעודת זהות', 'קוד SMS'],
      advice: 'אל תמשיך. נתק את השיחה.', signals: ['מסרת קוד חד-פעמי', 'ביקש קוד חד-פעמי מ-SMS', 'התחזות לבנק'] }),
    T(64.5, 'them', 'כן, ומה שלוש הספרות האחרונות?', { score: 97 }),
    T(70.5, 'me', 'לא. אני מנתק ומתקשר לבנק בעצמי.', {
      score: 96, now: 'החלטת לנתק ולהתקשר לבנק בעצמך. החלטה נכונה.' }),
  ];
  const SUMMARIES = [
    [9.5, 'אדם שהציג את עצמו כנציג אבטחה של הבנק התקשר וסיפר על חיוב חריג בכרטיס.'],
    [26.5, 'אדם שהציג את עצמו כנציג אבטחה של הבנק סיפר על חיוב חריג, הלחיץ לפעול מהר וביקש את מספר תעודת הזהות.'],
    [38.5, 'המתקשר טוען שהוא מהבנק, הלחיץ בגלל חיוב חריג וקיבל את מספר תעודת הזהות. עכשיו הוא מבקש קוד חד-פעמי שנשלח ב-SMS. בנקים לא מבקשים קודים כאלה בטלפון.'],
    [57.5, 'המתקשר טוען שהוא מהבנק. הוא קיבל את מספר תעודת הזהות ומבקש קוד חד-פעמי מ-SMS, למרות שההודעה עצמה מזהירה לא למסור אותו. זה דפוס מוכר של הונאת התחזות לבנק.'],
  ];

  const start = () => {
    if (!wanted() || !window.CallScreen) return;
    const t0 = Date.now(), CPS = 15;            // words "stream" at ~15 chars/s, like a live transcript
    const theme = /light/.test(location.hash) ? 'light' : (/dark/.test(location.hash) ? 'dark' : undefined);
    const at = Number((location.hash.match(/t=(\d+(?:\.\d+)?)/) || [])[1] || 0);   // #demo&t=40 jumps ahead (screenshots)
    let shield = { ready: true, score: 0, level: 'safe', signals: [], asked: [], given: [], now: 'מקשיב לשיחה…', advice: '', categoryHe: '', critical: false };
    const frame = () => {
      const now = (Date.now() - t0) / 1000 + at;
      const chat = [];
      let sh = Object.assign({}, shield);
      SCRIPT.forEach((l, i) => {
        if (now < l.sec) return;
        const next = SCRIPT[i + 1];
        const nextSec = next ? next.sec : Infinity;
        const shown = Math.min(l.text.length, Math.floor((now - l.sec) * CPS));
        const done = shown >= l.text.length && now >= Math.min(nextSec, l.sec + l.text.length / CPS + 0.6);
        let text = l.text.slice(0, Math.max(1, shown));
        if (!done) { const cut = text.lastIndexOf(' '); if (cut > 0 && shown < l.text.length) text = text.slice(0, cut); }
        const prev = chat[chat.length - 1];
        if (prev && prev.speaker === l.who) {              // same speaker continues: ChatFolder merges into one bubble
          prev.text += ' ' + text; prev.final = done;
        } else {
          chat.push({ itemId: 'd' + i, speaker: l.who, label: l.who === 'me' ? 'אני' : 'המתקשר', text, final: done });
        }
        if (done && l.shield) sh = Object.assign(sh, l.shield);
      });
      let summary = '';
      SUMMARIES.forEach(([s, t]) => { if (now >= s + 3) summary = t; });
      const end = SCRIPT[SCRIPT.length - 1].sec + 12;
      window.CallScreen.render({
        active: true, demo: true, kind: 'שיחה רגילה', notice: 'מתמלל', status: '', startedAt: t0 - at * 1000,
        caller: { title: '03-555-0199', subtitle: 'שיחה נכנסת · לא באנשי הקשר', direction: 'incoming', known: false, kind: 'local' },
        shield: Object.assign({}, sh, { summary, source: 'both' }),
        chat, placeholder: '', idle: '', problem: '', liveBanner: [],
      }, theme);
      if (now < end) setTimeout(frame, 120);
      else setTimeout(() => location.reload(), 4000);     // loop for kiosk-style demos
    };
    frame();
  };
  // demo stop from the screen's "הדגמה ✕" chip: in a plain browser there is no app to catch lctx://, so just stop here.
  document.addEventListener('click', (e) => {
    if (wanted() && e.target.closest && e.target.closest('#demo')) { e.preventDefault(); e.stopImmediatePropagation(); location.hash = ''; location.reload(); }
  }, true);
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', () => setTimeout(start, 50));
  else setTimeout(start, 50);
})();
