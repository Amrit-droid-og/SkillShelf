/**
 * SkillShelf Premium key service (Google Apps Script), run in the Gmail that receives FamApp's
 * "You received ₹… in your FamX account" emails. The app calls ?code=<device code>&ref=<UTR>.
 * A payment counts only if the email passed DKIM for FamApp's domain, is at least PRICE, and was not
 * claimed by another phone. The signing key lives only in Script properties (PRIVATE_KEY).
 * Adapted from the ContextBridge Pro service.
 */
const PRICE = 29;
const SUBJECT = 'in your FamX account';
const SENDER = /(^|\.)(fam|trio)[\w-]*\.[a-z.]+$/i;

function doGet(e) {
  const p = (e && e.parameter) || {};
  const code = String(p.code || '').toUpperCase();
  const ref = String(p.ref || '').replace(/\D/g, '');
  let out = { status: 'pending' };
  if (!/^[0-9A-F]{12}$/.test(code) || !/^\d{12}$/.test(ref)) {
    out = { status: 'error', message: 'Enter the 12-digit UPI reference number from your receipt.' };
  } else if (allowed('all', 1500) && allowed('c_' + code, 60) && allowed('r_' + ref, 60)) {
    try { out = check(code, ref); } catch (err) { console.error(err); }
  }
  return ContentService.createTextOutput(JSON.stringify(out)).setMimeType(ContentService.MimeType.JSON);
}

function allowed(id, limit) {
  const cache = CacheService.getScriptCache();
  const k = 'rl_' + id + '_' + Math.floor(Date.now() / 600000);
  const n = Number(cache.get(k) || 0) + 1;
  cache.put(k, String(n), 660);
  return n <= limit;
}

function check(code, ref) {
  const props = PropertiesService.getScriptProperties();
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    const usedBy = props.getProperty('ref_' + ref);
    if (usedBy === code) return { status: 'ok', key: makeKey(code) };
    if (usedBy) return { status: 'error', message: 'That reference number was already used on another phone.' };
    const free = payments().filter(function (p) { return (props.getProperty('msg_' + p.id) || code) === code; });
    const exact = new RegExp('(^|\\D)' + ref + '(\\D|$)');
    const payment = free.find(function (p) { return exact.test(p.text); }) ||
      free.find(function (p) { return p.text.toUpperCase().indexOf(code) >= 0; }); // code is in the UPI note
    if (!payment) return { status: 'pending' };
    props.setProperty('msg_' + payment.id, code);
    props.setProperty('ref_' + ref, code);
    return { status: 'ok', key: makeKey(code) };
  } finally {
    lock.releaseLock();
  }
}

function payments() {
  const domain = famDomain();
  const out = [];
  if (!domain) return out;
  GmailApp.search('from:' + domain + ' subject:"' + SUBJECT + '" newer_than:30d', 0, 100).forEach(function (t) {
    t.getMessages().forEach(function (m) {
      if (m.getSubject().indexOf(SUBJECT) < 0 || !genuine(m, domain)) return;
      const body = m.getPlainBody();
      if (received(m.getSubject(), body) >= PRICE) out.push({ id: m.getId(), text: m.getSubject() + '\n' + body });
    });
  });
  return out;
}

/** Only the "received ₹X" amount counts, not balances or offers elsewhere in the email. */
function received(subject, body) {
  const re = /received\s*(?:₹|rs\.?|inr)\s*([\d,]+(?:\.\d{1,2})?)/i;
  const m = subject.match(re) || body.match(re);
  return m ? Number(m[1].replace(/,/g, '')) : 0;
}

function senderDomain(msg) {
  return ((msg.getFrom().match(/@([\w.-]+)/) || [])[1] || '').toLowerCase();
}

function famDomain() {
  const props = PropertiesService.getScriptProperties();
  const known = props.getProperty('FAMAPP_DOMAIN');
  if (known) return known;
  for (const t of GmailApp.search('subject:"' + SUBJECT + '"', 0, 10)) {
    for (const m of t.getMessages()) {
      const d = senderDomain(m);
      if (d && SENDER.test(d) && genuine(m, d)) {
        props.setProperty('FAMAPP_DOMAIN', d);
        return d;
      }
    }
  }
  return null;
}

/** Sent from the domain and signed by it. Only Gmail's own (topmost) verdict is trusted. */
function genuine(msg, domain) {
  const from = senderDomain(msg);
  if (from !== domain && !from.endsWith('.' + domain)) return false;
  const raw = msg.getRawContent();
  const headers = raw.slice(0, raw.search(/\r?\n\r?\n/)).replace(/\r?\n[ \t]+/g, ' ').split(/\r?\n/);
  const auth = headers.find(function (h) { return /^authentication-results:/i.test(h); }) || '';
  if (!/^authentication-results:\s*mx\.google\.com\s*;/i.test(auth)) return false;
  const d = domain.replace(/\./g, '\\.');
  return new RegExp('dkim=pass[^;]*header\\.(i|d)=@?([\\w-]+\\.)*' + d + '\\b', 'i').test(auth);
}

function makeKey(code) {
  const stored = PropertiesService.getScriptProperties().getProperty('PRIVATE_KEY');
  if (!stored) throw new Error('Add PRIVATE_KEY in Project Settings → Script properties');
  const body = stored.replace(/-----[^-]+-----/g, '').replace(/\s+/g, '');
  const pem = '-----BEGIN PRIVATE KEY-----\n' + body.match(/.{1,64}/g).join('\n') + '\n-----END PRIVATE KEY-----\n';
  const sig = Utilities.computeRsaSha256Signature('skillshelf-premium-v1:' + code, pem);
  return Utilities.base64EncodeWebSafe(sig).replace(/=+$/, '');
}

/** Run once to grant Gmail access and check the setup. */
function setup() {
  Logger.log('Signing: ' + (makeKey('000000000000').length > 300 ? 'works' : 'FAILED'));
  Logger.log('FamApp sender: ' + (famDomain() || 'NOT FOUND. Receive a payment, then run setup again.'));
  const list = payments();
  Logger.log('Payments of ₹' + PRICE + '+ in 30 days: ' + list.length);
  if (list.length) Logger.log('Latest has a 12-digit reference: ' + /\b\d{12}\b/.test(list[0].text));
}
