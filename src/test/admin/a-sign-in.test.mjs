import { test } from 'node:test'
import assert from 'node:assert/strict'
import { press } from './a-dom.mjs'

const answer = (status, data, displayMessage) => ({ ok: status === 200, status, json: async () => ({ success: status === 200, data, displayMessage }) })
let now = { signedIn: false, local: false, ready: true }, post = null, posted = []
globalThis.fetch = async (url, { method, body }) => {
  if (method === 'GET') return now.status ? now : answer(200, now)
  posted.push(JSON.parse(body))
  return post
}
const went = []
globalThis.location = { hash: '#/effects/hug', search: '', replace: address => went.push(address) }
globalThis.close = () => {}
const wait = (time = 10) => new Promise(resolve => setTimeout(resolve, time))
const root = document.createElement('main')
root.id = 'sign-in'
document.body.append(root)
await import('../../main/resources/static/admin/js/sign-in.js')
await wait()
const inputs = () => root.querySelectorAll('input')
const click = async label => { press(root, label); await wait() }

test('email and password, then the code from the mail', async () => {
  assert.deepEqual(inputs().map(input => input.type), ['email', 'password'])
  await click('Next')
  assert.equal(posted.length, 0)
  assert.match(root.textContent, /The email is missing.*The password is missing/)

  inputs()[0].write(' owner@gmail.com ')
  inputs()[1].write(' a long password ')
  post = answer(403, null, 'The email or the password is not right. 2 tries are left')
  await click('Next')
  assert.deepEqual(posted, [{ email: 'owner@gmail.com', password: ' a long password ' }], 'a space can belong to the password')
  assert.match(root.textContent, /2 tries are left/)
  assert.deepEqual(inputs().map(input => input.value), ['owner@gmail.com', ''])

  inputs()[1].write('right')
  post = answer(200, { signedIn: false, codeSent: true })
  await click('Next')
  assert.match(root.textContent, /We sent a code to owner@gmail\.com/)
  assert.equal(went.length, 0)
  inputs()[0].write('111111')
  post = answer(403, null, 'This is not the code from the mail.')
  await click('Sign in')
  assert.match(root.textContent, /This is not the code.*Begin again/)
  inputs()[0].write(' 123456 ')
  post = answer(200, { signedIn: true })
  await click('Sign in')
  assert.deepEqual(posted.at(-1), { code: '123456' })
  assert.deepEqual(went, ['./#/effects/hug'])
})

test('a code that is too old begins again, and a lock says how to open it', async () => {
  await import('../../main/resources/static/admin/js/sign-in.js?again') // As if the page was opened anew
  await wait()
  inputs()[0].write('owner@gmail.com')
  inputs()[1].write('right')
  post = answer(200, { signedIn: false, codeSent: true })
  await click('Next')
  inputs()[0].write('123456')
  post = answer(410, null, 'This code is too old. Please begin again')
  await click('Sign in')
  assert.match(root.textContent, /too old/)
  assert.deepEqual(inputs().map(input => input.value), ['owner@gmail.com', ''])

  inputs()[1].write('wrong')
  post = answer(423, null, 'The sign-in is locked. It can only be opened on the server')
  await click('Next')
  assert.match(root.textContent, /only be opened on the server/)
  assert.equal(inputs().length, 0)
  await click('Try again')
  assert.equal(inputs().length, 2)
})

test('no password yet, on this computer, and a page that is off', async () => {
  const again = async () => { inputs()[1].write('x'); post = answer(410, null, 'Again'); await click('Next') }
  now = { signedIn: false, local: false, ready: false }
  await again()
  assert.match(root.textContent, /No password has been set yet.*tools\/admin-login\.sh password/)
  now = answer(404, null)
  await click('Try again')
  assert.match(root.textContent, /switched off on this server/)
  now = { signedIn: false, local: true }
  await click('Try again')
  const before = posted.length
  await click('Sign in here')
  assert.equal(posted.length, before)
  assert.match(root.textContent, /The code is missing/)
  inputs()[0].write(' abc123 ')
  post = answer(200, { signedIn: true })
  await click('Sign in here')
  assert.deepEqual(posted.at(-1), { local: true, code: 'abc123' })
})

test('opened again while somebody looks for the mail: the code can still be typed', async () => {
  now = { signedIn: false, local: false, ready: true, codeSent: true }
  await import('../../main/resources/static/admin/js/sign-in.js?waiting')
  await wait()
  assert.match(root.textContent, /We sent a code to your email.*newest mail/)
  await click('Begin again')
  assert.equal(inputs().length, 2)
})
