// node tools/mailer.test.js
const assert = require('assert'), crypto = require('crypto'), fs = require('fs'), vm = require('vm')
const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048, privateKeyEncoding: { type: 'pkcs8', format: 'pem' } })
const props = { PRIVATE_KEY: privateKey }
const mail = (id, text, dkim) => ({
  getId: () => id, getFrom: () => 'FamApp <no-reply@famapp.in>', getSubject: () => 'You received ₹29.0 in your FamX account',
  getPlainBody: () => text, getRawContent: () => `Authentication-Results: mx.google.com; dkim=${dkim} header.i=@famapp.in\r\n\r\n`,
})
const inbox = [mail('real', 'UTR 412345678901', 'pass'), mail('forged', 'UTR 499999999999', 'fail')]
const g = vm.createContext({
  console,
  PropertiesService: { getScriptProperties: () => ({ getProperty: k => props[k] || null, setProperty: (k, v) => { props[k] = v } }) },
  LockService: { getScriptLock: () => ({ waitLock() {}, releaseLock() {} }) },
  GmailApp: { search: () => [{ getMessages: () => inbox }] },
  Utilities: {
    computeRsaSha256Signature: (t, pem) => crypto.sign('sha256', Buffer.from(t), pem),
    base64EncodeWebSafe: b => b.toString('base64url'),
  },
})
vm.runInContext(fs.readFileSync(__dirname + '/mailer.gs', 'utf8'), g)
const ok = g.check('ABCDEF012345', '412345678901')
assert.equal(ok.status, 'ok')
assert(crypto.verify('sha256', Buffer.from('skillshelf-premium-v1:ABCDEF012345'), publicKey, Buffer.from(ok.key, 'base64url')))
assert.equal(g.check('BBBBBBBBBBBB', '412345678901').status, 'error') // one payment, one phone
assert.equal(g.check('BBBBBBBBBBBB', '499999999999').status, 'pending') // forged email
assert.equal(g.check('BBBBBBBBBBBB', '400000000001').status, 'pending') // never paid
console.log('mailer ok')
