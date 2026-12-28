import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Event, press } from './a-dom.mjs'

const answer = (status, data, displayMessage) => ({ ok: status === 200, status, json: async () => ({ success: status === 200, data, displayMessage }) })
let now = { signedIn: false, clientId: '123-abc', nonce: '9f86' }, post = answer(200, { signedIn: true }), posted = []
globalThis.fetch = async (url, { method, body }) => {
  if (method === 'GET') return now.status ? now : answer(200, now)
  posted.push(JSON.parse(body))
  return post
}
const went = []
let asked = null
globalThis.google = { accounts: { id: { initialize: options => { asked = options }, renderButton: place => place.append('Sign in with Google') } } }
globalThis.location = { hash: '#/effects/hug', search: '', replace: address => went.push(address) }
globalThis.close = () => {}
const wait = (time = 10) => new Promise(resolve => setTimeout(resolve, time))
const root = document.createElement('main')
root.id = 'sign-in'
document.body.append(root)
await import('../../main/resources/static/admin/js/sign-in.js')
await wait()

test('Google gets our id and number, and its answer goes to the server', async () => {
  const script = document.head.querySelector('script')
  assert.equal(script.src, 'https://accounts.google.com/gsi/client')
  script.dispatchEvent(new Event('load'))
  await wait()
  assert.match(root.textContent, /Sign in with Google/)
  assert.deepEqual([asked.client_id, asked.nonce], ['123-abc', '9f86'])

  post = answer(403, null, 'This account may not come in.')
  asked.callback({ credential: 'eyJ' })
  await wait()
  assert.deepEqual(posted, [{ idToken: 'eyJ' }])
  assert.match(root.textContent, /This account may not come in\..*Sign in with Google/)

  post = answer(401, null, 'Please try again.')
  asked.callback({ credential: 'eyJ' })
  await wait()
  assert.match(root.textContent, /Please try again\..*Sign in with Google/)

  post = answer(200, { signedIn: true })
  asked.callback({ credential: 'eyJ' })
  await wait()
  assert.deepEqual(went, ['./#/effects/hug'])
})

test('on this computer no Google is needed, and a page that is off says so', async () => {
  now = answer(404, null)
  asked.callback({ credential: 'x' }) // Signed in, but shown again below
  await wait()
  post = answer(403, null, 'No')
  asked.callback({ credential: 'x' })
  await wait()
  assert.match(root.textContent, /switched off on this server/)
  now = { signedIn: false, local: true }
  press(root, 'Try again')
  await wait()
  post = answer(200, { signedIn: true })
  const before = posted.length
  press(root, 'Sign in here')
  await wait()
  assert.equal(posted.length, before)
  assert.match(root.textContent, /The code is missing/)
  root.querySelector('input').write(' abc123 ')
  press(root, 'Sign in here')
  await wait()
  assert.deepEqual(posted.at(-1), { local: true, code: 'abc123' })
})
