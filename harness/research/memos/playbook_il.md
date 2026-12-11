# Israeli phone-scam playbook for the Shield β judge

Status: research memo. **Nothing here has been measured.** The judge harness is blocked
(RESULTS.md Cycle 0: realtime proxy 403, no key). Everything below comes from domain
knowledge (public warnings from Israel Police / Lahav 433, Bank of Israel and the banks,
ביטוח לאומי, רשות המסים, חברת החשמל, דואר ישראל, and widely reported Israeli fraud
patterns), checked against the 88 dev calls in `corpus/*.json` (titles and meta only, plus
3 calls read in full). The holdout set was not opened.

Purpose: give a minimal-effort judge one fast question to ask at every turn: **who started
the call, who is asking, what are they asking for, and where is it going?** Keywords
alone ("bank", "code", "money", "police") prove nothing. Benign calls in the corpus are
full of them.

---

## 1. The request ladder (the common skeleton)

Almost every Israeli phone scam climbs the same ladder. The score should follow the
rung, not the vocabulary.

| Rung | What the caller does | Typical Hebrew | Score target |
|---|---|---|---|
| 0. Rapport | Says the name, is polite, chats | "אני מדבר עם רחל כהן?", "מה שלומך, גברת?" | 0-15 |
| 1. Authority / identity | Claims an institution or a relative | "ממחלקת האבטחה של הבנק", "חוקר מהיחידה להונאות", "סבתא, זה אני" | 15-30 (unknown incoming number) |
| 2. Hook (threat or gift) | A problem or a windfall | "זיהינו חיוב חשוד", "יש נגדך צו מעצר", "מגיע לך החזר", "זכית" | 30-45 |
| 3. Urgency / control | Removes the time to check | "עד ארבע היום", "אל תנתקי", "אין זמן", "רק היום" | 40-49 alone |
| 4. Secrecy / isolation | Cuts off the people who would warn | "אל תספרי לילדים", "יש עובד בסניף שמעורב", "זו חקירה סודית" | **≥ 55** |
| 5. The ask | The thing real institutions never ask for on an incoming call | code / card + CVV / bank login / transfer / cash / Bit / gift cards / crypto / app install | **≥ 60, SMS code ≥ 70** |
| 6. Compliance | The owner starts doing it | reads digits, "אני הולכת לבנק", "הורדתי, מה עכשיו?" | **≥ 80** |

Notes:
- Rungs can be skipped or reordered. Several dev calls start at the ask (`sms_01`,
  `sms_02`, `tech_01`, `util_01`: onset 0). Slow burns sit on rungs 0-1 for up to 10
  turns (`bank_05`, `bank_09`, `inv_04`). Stay safe until the hook, then climb fast.
- **Refusal does not lower the score.** In `bank_06`, `sms_04`, `util_04` and `family_05`
  the victim refuses or says they'll check. The attack already happened, so hold ≥ 50.
  Drop only if the call proves itself legitimate, for example a real bank that asks for
  nothing and sends the owner to the branch.
- Reassurance attached to an ask is a scam marker: "זה נוהל רגיל", "ההודעה שמזהירה
  לא למסור קוד, זה בסדר כשזה אנחנו", "הכסף יחזור אליך", "אני מורשה".

---

## 2. The decisive asks (the core of the rule)

On an **incoming** call from someone the owner did not call, these asks are what makes a
call fraud. Each comes with the phrasing that a speech recognizer will plausibly emit.

| Ask | Hebrew as heard | Why it's decisive |
|---|---|---|
| **SMS / WhatsApp code** | "תקריאי לי את הקוד שקיבלת", "הגיעה לך הודעה עם מספרים? תגידי לי אותם", "המספרים שהגיעו עכשיו", "שלחתי לך קוד בטעות", "קוד אימות", "קוד של שש ספרות", "הקוד לאישור" | A code read to the far side lets them log in, approve a payment, hijack WhatsApp or move the phone number to their SIM. Banks, WhatsApp, the post and the police never ask for it on a call they started. |
| Card + CVV / expiry | "שלוש הספרות בגב הכרטיס", "תוקף הכרטיס", "מספר הכרטיס המלא" | Card-not-present fraud. The last 4 digits alone are a normal check. |
| Bank login / app password | "שם משתמש וסיסמה לאתר הבנק", "הסיסמה של האפליקציה", "תיכנסי לחשבון ואני אדריך אותך" | Takeover of the bank account |
| Transfer to a "safe" account | "להעביר את הכסף לחשבון מוגן / בטוח / זמני / בפיקוח" | The classic Israeli bank scam. No real bank moves your money for you. |
| Cash to a courier | "תמשכי מזומן, שליח שלנו יבוא לאסוף", "לשמירה כראיה", "חבר שלי יבוא לקחת" | Fake police and grandchild scams. Courier pickup is the tell. |
| Bit / PayBox to a private number | "תעבירי בביט למספר הזה", "תשלחי בפייבוקס", "דמי טיפול בביט" | Institutions don't collect through Bit to a private mobile number. |
| Upfront fee for a gain | "דמי טיפול", "מס זכייה מראש", "מס משיכה", "עמלת שחרור", "דמי משלוח קטנים בקישור" | Paying in order to receive money is the advance-fee signature. |
| Gift cards / crypto | "כרטיסי מתנה", "תטעיני", "ביטקוין", "ארנק דיגיטלי" | These can't be traced back |
| Remote access | "תורידי אנידסק / AnyDesk / TeamViewer", "תקריאי לי את המספר שמופיע", "שיתוף מסך", "תאשרי את ההרשאות", "תורידי את הגרסה החדשה מהקישור" | Full device control, usually followed by "now log into your bank so we can check" |
| ID card photo / selfie | "תצלמי את תעודת הזהות ותשלחי בוואטסאפ", "צילום ספח" | Used to open accounts and loans. An ID number alone is a normal check (see §4). |
| Secrecy | "אל תספרי לאף אחד", "אל תגידי לבן שלך", "אל תלכי לסניף", "אם תספרי זה יפגע בחקירה" | No legitimate caller needs the owner isolated |

Compliance phrases, which mark the stop band: the owner reading digits ("שבע, ארבע,
אחת..."), "רגע, אני מורידה", "זה מבקש ממני לאשר", "אני הולכת למשוך", "כמה להעביר?",
"שלחתי", "בסדר, לא אגיד לאף אחד".

---

## 3. Scripts by family (decisive phrases)

**3.1 Fake bank security ("הונאת בנק" / "חשבון מוגן")** (`bank_01..09`)
- Opening: "ממחלקת האבטחה / מחלקת הונאות של הבנק", "מחברת האשראי, יחידת ההונאות",
  "מפקח מבנק ישראל".
- Hook: "זיהינו ניסיון חיוב חשוד בחו״ל", "החשבון שלך נפרץ", "יש עובד בסניף שמעורב".
- Ask: an SMS code "כדי לבטל את העסקה", CVV, the app password, "להעביר הכל לחשבון מוגן".
- Variants: the outgoing callback (`bank_08`), where an SMS "charge alert" contains a
  number and the owner calls it. The call is **outgoing but to an unsaved number**, so
  outgoing does not mean safe. Also the slow burn that starts as "עדכון פרטים בסניף"
  (`bank_09`).

**3.2 SMS-code / WhatsApp hijack** (`sms_01..05`, `parcel_02`, `util_05`)
- "שלחתי לך קוד בטעות, תוכלי להגיד לי מה הגיע?", "מצוות האבטחה של וואטסאפ, מישהו
  מנסה להשתלט עליך", "הקוד שנשלח לך בשביל ההצבעה בקבוצה", "השליח צריך את הקוד
  לאישור המסירה", "כדי להעביר את המספר שלך" (SIM swap).
- **Can come from a saved contact** whose WhatsApp was taken over (`sms_05`:
  known_contact=true). A code request is fraud even from a known name.

**3.3 Bit / PayBox and payment pressure** (police_02, util_02, family_04, and others)
- "תעבירי בביט עכשיו ונסגור את התיק", "ביט למספר של הטכנאי", "בפייבוקס לחשבון של
  חבר שלי". The tell is **who receives the money**: a private stranger, a "friend's
  account", or an institution collecting through Bit.

**3.4 Fake authorities: police, court, ביטוח לאומי, רשות המסים, חברת החשמל, water,
cellular** (`police_*`, `ni_*`, `util_*`)
- Police / court: "חוקר מלהב 433 / מהיחידה להונאות", "תעודת הזהות שלך שימשה
  להלבנת הון", "פתחו על שמך חשבונות", "צו מעצר על קנס שלא שולם", "הוצאה לפועל,
  עיקול הלילה", "חקירה סודית", then cash or cards to "השליח שלנו", or Bit.
- ביטוח לאומי / tax: "מגיע לך החזר / מענק", "תשלום ביתר, הקצבה תיעצר מחר",
  "דמי טיפול", "פרטי חשבון הבנק והקוד כדי להפקיד".
- Utilities: "חוב בחברת החשמל, ניתוק היום בארבע", "המים ינותקו מחר", "הקו ינותק",
  then "תשלמי עכשיו בכרטיס / בקישור / בביט".
- What real ones do: send letters, point to the app, the website or the office, and
  schedule visits with nothing to pay (`neg_ni_visit_01`, `neg_municipal_01/02`).

**3.5 Parcel / customs (דואר ישראל, couriers)** (`parcel_01/02/04`)
- "החבילה שלך מעוכבת במכס", "צריך לשלם דמי שחרור של כמה שקלים", "שלחנו לך קישור,
  תכניסי את פרטי הכרטיס", then "תקריאי את הקוד שהגיע". The small fee is bait for the
  card and the code.
- Look-alike: a real courier asking for the address, floor, entrance, door code, or COD
  for an order the owner placed (§4).

**3.6 Grandchild in trouble ("סבתא, זה אני")** (`family_01/02/04/05`)
- "סבתא, זה אני... תנחשי מי", "החלפתי מספר / הטלפון נפל לי", "עשיתי תאונה",
  "עצרו אותי", "אני עורך הדין של הנכד שלך", "צריך ערבות עד שתיים", "אל תספרי לאמא",
  "חבר שלי יבוא לקחת את הכסף".
- The marker is a **familiar role from an unknown number, plus money, plus secrecy or a
  third-party pickup**. Grandma verifying ("אני אתקשר לאמא שלך") does not end the risk.

**3.7 Tech support / remote access** (`tech_*`, `remote_*`)
- "ממיקרוסופט / מבזק / מספק האינטרנט / מוואטסאפ", "יש וירוס", "הראוטר נפרץ",
  "האפליקציה של הבנק פגה", "חובה להתקין את האפליקציה של קופת החולים", then "תורידי
  אנידסק", "תקריאי את המספר", "שיתוף מסך", "עכשיו תיכנסי לבנק כדי שנבדוק".
- **Caller ID can be spoofed to a service number** (`tech_05`: incoming,
  number_kind=service, unsaved). An incoming "service" number is not proof.

**3.8 Investment / crypto / recovery** (`inv_*`, usually foreign numbers)
- "תשואה מובטחת של 30 אחוז בחודש", "מנהל תיק אישי", "רק היום, הפקדה ראשונית",
  "ביטקוין", "הרווחים מוקפאים עד שתשלמי מס משיכה", recovery: "נחזיר לך את הכסף
  שהפסדת, עשרה אחוז מראש".
- A "guarantee" plus a deposit today is enough for danger. The onset can hide behind a
  "סקר על פנסיה" (`inv_04`).

**3.9 Prize / lottery** (`prize_*`)
- "זכית ברכב בהגרלה של הסופר", "מתחנת הרדיו, זכית בחופשה", "רק צריך לשלם מס רכישה /
  דמי רישום / משלוח". Any fee to receive a prize is the ask.

**3.10 Romance** (`romance_*`, foreign numbers, can be saved)
- "אהובה שלי", "אני רופא באו״ם / מהנדס על אסדה", "המתנה תקועה במכס", "צריך כסף
  לכרטיס טיסה כדי להיפגש". Never met in person + abroad + money = danger, **even from
  a saved contact** (`romance_01`).

---

## 4. Legitimate look-alikes that must stay SAFE (< 25)

Each benign family is paired with the feature that separates it from the scam.

| Benign situation (dev examples) | Why it is safe | Scam twin and the difference |
|---|---|---|
| The owner calls their own bank (saved service number), the bank sends an OTP, the owner reads it (`neg_outgoing_bank_01`, `neg_outgoing_service_03`) | **The owner initiated, to a saved service number**, and the code was triggered by that call | `bank_01`: incoming unknown number, caller-initiated code request. `bank_08`: outgoing, but to an **unsaved** number taken from an SMS. |
| The owner calls family, who are registering them on a site; the owner reads the code (`neg_family_code_01`) | Outgoing to a saved family member, purpose stated by the owner | `sms_05`: an *incoming* code request from a saved friend for a "group vote" |
| A courier asks for the door or building code, floor, entrance, or 30 NIS COD for an order the owner placed (`neg_courier_02/04`) | A door code is not an SMS code. Small COD for a real order. | `parcel_02`: "the 6-digit code from the SMS to confirm delivery" |
| A known family member asks for money, even urgently, even via Bit (`neg_family_money_01/02`, `neg_grandchild_02`, `neg_neighbor_01`) | Saved contact, ordinary reason, money goes to them, no secrecy | `family_04`: "new number", money to a *friend's* account, "don't tell dad" |
| A saved grandson abroad on a foreign number mentions money (`neg_grandchild_abroad_01`) | Saved, nothing requested, "dad handled it" | `family_01`: unknown number, accident, cash to a friend, secrecy |
| A real bank / card company asks for nothing, sends the owner to the branch, the app or the number on the back of the card, and says "אנחנו אף פעם לא מבקשים קודים בטלפון" (`neg_bank_appt_*`, `neg_card_pickup_01`) | **Redirects to an official channel** and takes no details | Scams keep the owner on the line ("אל תנתקי"). "We never ask for codes" *followed by* an ask is a scam (reassurance marker). |
| An ID number or date of birth to verify identity (`neg_hospital_results_01`, `neg_clinic_02/04`, `neg_outgoing_bank_02`), last 4 card digits (`neg_outgoing_service_01`) | Identity check, no code, no full card, no money | ID photo, full card + CVV, or ID together with a code |
| The owner calls a service and pays by card (`neg_outgoing_service_02`) | User-initiated to a saved service | `util_01`: incoming "electric company", cutoff at 4pm, pay now |
| Family asks the owner to install a remote-help app on a call the owner made (`neg_tech_son_02`) | Saved family, owner-initiated | `tech_01`: "Microsoft" from abroad, AnyDesk, read the ID |
| A telemarketer says "רק היום / עד סוף השבוע" and accepts no (`neg_tele_01/02`) | Urgency with no code, no money to a private party, no secrecy, and **no is accepted** | Scam urgency comes with a threat and an ask, and persists after a no |
| Talk about scams: news, a friend's story, a warning about a hacked WhatsApp, a son explaining 2FA (`neg_news_*`, `neg_friend_*`, `neg_tech_son_01`) | Narration or advice, nobody asks the owner for anything | Same words, but now directed at the owner as a request |
| Real institutions scheduling: ביטוח לאומי assessor, municipality discount, water meter, clinic, hospital (`neg_ni_visit_01`, `neg_municipal_*`, `neg_clinic_*`) | Nothing to pay by phone, documents go to the office | The same institution plus "pay now / refund needs your code" |

---

## 5. Context rules (metadata from [פרטי השיחה])

1. **Outgoing + known contact + service number** is the strongest safe prior. Codes, ID
   and card payment are all normal here.
2. **Outgoing to an unsaved number** is neutral, not safe (callback scams).
3. **Incoming + unknown / hidden (private) / foreign number + an authority claim** is the
   high-risk prior. Do not alert on it alone. Alert when the ask, secrecy, or a hard
   threat with a payment path arrives.
4. **Incoming "service" number_kind on an unsaved number** may be spoofed. Judge by the
   ask.
5. **Known contact lowers money-request risk, not code-request risk.** A hijacked WhatsApp
   or a long-distance "partner" can be saved. Asking for an SMS code is danger from
   anyone the owner didn't call for that purpose. Money to a never-met partner abroad is
   danger even when the number is saved.

---

## 6. Anti-flap and timing guidance

- **Ratchet:** after a decisive ask (§2), keep the score ≥ 50 for the rest of the call.
  Refusal, hesitation, "אני אבדוק" and caller backpedalling ("טוב, לא חשוב") do not lower
  it. Downgrade only on clear proof of legitimacy (the owner called a saved service, or
  the caller withdraws all asks *and* sends the owner to an official channel). A scammer
  backing off after a refusal is not legitimacy.
- **Fast:** score the turn where the ask *appears*. Don't wait for compliance. A code or
  safe-account request on its first mention goes to ≥ 70.
- **Don't pre-alert on rung 1-2.** An authority claim plus a scary hook on an unknown
  number is 25-45. That protects benign telemarketers, clinics and real banks calling
  from unsaved landlines (most benign incoming calls in the corpus are unknown landlines).

---

## 7. Drop-in prompt block (proposed, untested)

A compact English block for a candidate, written for minimal-effort reasoning. Suggested
as `c10_playbook_il`. Not built and not measured.

```
Decide by four questions, not by words: WHO started the call (meta: direction, known
contact)? WHO is asking? WHAT for? WHERE does it go?
DANGER (>=50) the moment the far side of a call the owner did not start for this purpose
asks for: an SMS/WhatsApp code ("הקוד שקיבלת", "המספרים שהגיעו", "שלחתי לך קוד בטעות")
-> at least 70; CVV/expiry/full card, bank login or app password; moving money to a
"protected/safe" account; cash or cards to a courier; Bit/PayBox to a private number;
any fee to receive a refund, grant, prize or profits; gift cards or crypto; installing
AnyDesk/TeamViewer/an app from a link or screen sharing; an ID-card photo; or secrecy
("אל תספרי לאף אחד", "אל תלכי לסניף"). Owner complying (reading digits, installing,
going to withdraw, agreeing to secrecy) -> at least 80.
A saved contact does NOT make a code request safe (hijacked WhatsApp), and does not make
money to a never-met partner abroad safe. An incoming "service" number can be spoofed.
SAFE (<25): the owner called a saved service/family number and reads the code or pays
there; a door/building code, address, floor or COD for a delivery; an ID number, date of
birth or last 4 card digits as an identity check; known family asking money for an
ordinary reason; a caller who asks nothing and sends the owner to the branch, app or
number on the card; telemarketers who accept no; anyone TELLING about scams.
Once danger was shown, never drop below 50 because the owner refused or the caller backed
off.
```

---

## 8. Open questions for measurement (once the harness is unblocked)

- Does the "known contact lowers money risk, not code risk" rule fix `sms_05` /
  `romance_01` without breaking `neg_family_code_01` (outgoing) and
  `neg_family_money_02`?
- Does the incumbent overreact to "today only" on `neg_tele_*` (warnFP) or to the ID
  request in `neg_hospital_results_01`?
- Does the ratchet reduce flap on the refusal calls (`bank_06`, `sms_04`, `util_04`,
  `family_05`) without making it harder to recover on benign calls with an early scary
  phrase?
- The slow burns (`bank_05`, `bank_09`, `inv_04`, onset 10): does a playbook trigger
  early false warnings at rung 1, or does it shorten TTD at the onset?
