// The frame of the page, from the beginning to a session that ends while somebody writes.
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Event, page, press } from './a-dom.mjs'

let isIn = true, saves = [], next = []
const answer = (status, data, more) => ({ ok: status === 200, status, json: async () => ({ success: status === 200, statusCode: status, data, ...more }) })
globalThis.fetch = async (url, { method, body }) => {
  if (url.endsWith('/session')) return method === 'DELETE' ? answer(200, true) : answer(200, isIn ? { signedIn: true, email: 'owner@gmail.com', channel: 'live' } : { signedIn: false, local: true })
  if (!isIn) return answer(401, null)
  if (method === 'PUT') {
    if (next.length) return next.shift()
    saves.push(JSON.parse(body))
    return answer(200, { updated: 't' + (saves.length + 1) })
  }
  return answer(200, url.endsWith('/content/drafts') ? { effects: { hug: { id: 'hug', title: 'Family Hug', updated: 't1' }, dance: { id: 'dance', title: 'Dance', updated: 't1' } } } : null)
}
const went = [], opened = []
globalThis.location = { hash: '#/effects', search: '', replace: address => went.push(address), reload () {} }
globalThis.history = { state: null, replaceState (state) { this.state = state } }
globalThis.open = address => opened.push(address)
console.error = () => {}
const wait = time => new Promise(resolve => setTimeout(resolve, time))
const app = document.createElement('div')
app.id = 'app'
document.body.append(app)

const { drafts } = await import('../../main/resources/static/admin/js/api.js')
await import('../../main/resources/static/admin/js/main.js')
await drafts.load()
await wait(20)
const saved = () => document.querySelector('.saved').textContent
const bars = () => document.querySelector('.bars').textContent
const write = title => drafts.change('effects', 'hug', effect => { effect.title = title })

test('the frame', () => {
  assert.match(app.textContent, /Pixel AI.*LIVE.*Saved.*owner@gmail\.com.*Sign out/)
  assert.equal(document.querySelectorAll('.nav a').length, 14)
  assert.equal(document.querySelector('.nav a[aria-current=page]').textContent, 'Effects')
  assert.match(document.querySelector('.nav').textContent, /PricesOfferPublish/)
  assert.ok(document.body.classList.contains('is-live'))
})

test('a session that ends while somebody writes loses nothing', async () => {
  isIn = false
  write('Hug one')
  assert.equal(saved(), 'Saving…')
  await wait(1100)
  assert.match(bars(), /Please sign in again/)
  assert.equal(saved(), 'Not saved yet')
  write('Hug two')
  press(document.querySelector('.bars'), 'Sign in')
  assert.deepEqual(opened, ['sign-in.html?again'])
  const closing = new Event('beforeunload')
  page.dispatchEvent(closing)
  assert.ok(closing.defaultPrevented)
  page.dispatchEvent(new Event('focus'))
  await wait(10)
  assert.match(bars(), /Please sign in again/)
  isIn = true
  page.dispatchEvent(new Event('focus'))
  await wait(1200)
  assert.equal(bars(), '')
  assert.equal(saved(), 'Saved')
  assert.equal(saves.at(-1).effects[0].title, 'Hug two')
})

test('somebody else changed it', async () => {
  next = [answer(409, { code: 'changed', part: 'effects', id: 'hug', updated: 't9' }, { displayMessage: 'Somebody else changed this.' })]
  write('Mine')
  await drafts.flush().catch(() => {})
  assert.match(bars(), /Effect “Mine”: somebody else changed this/)
  assert.equal(saved(), 'Not saved')
  press(document.querySelector('.bars'), 'Show the new one')
  await wait(30)
  assert.equal(bars(), '')
  assert.equal(drafts.find('effects', 'hug').title, 'Family Hug')
})

test('showing the new one of one record keeps my words in the other', async () => {
  next = ['hug', 'dance'].map(id => answer(409, { code: 'changed', part: 'effects', id }, { displayMessage: 'Somebody else changed this.' }))
  write('Mine')
  drafts.change('effects', 'dance', effect => { effect.title = 'My dance' })
  await drafts.flush().catch(() => {})
  await drafts.load(true)
  assert.match(bars(), /Effect “Mine”.*Effect “My dance”/)
  press(document.querySelector('.bars'), 'Show the new one')
  await wait(30)
  assert.doesNotMatch(bars(), /Hug|Mine/)
  assert.match(bars(), /Effect “My dance”: somebody else changed this/)
  assert.equal(drafts.find('effects', 'dance').title, 'My dance')
  press(document.querySelector('.bars'), 'Show the new one')
  await wait(30)
  assert.equal(bars(), '')
})

test('a refused change says why, until it is changed', async () => {
  next = [answer(400, null, { displayMessage: 'The title is too long.' })]
  write('Wrong')
  await drafts.flush().catch(() => {})
  assert.match(bars(), /Effect “Wrong” is not saved\. The title is too long\./)
  write('Right')
  assert.equal(bars(), '')
  await drafts.flush()
  assert.equal(saved(), 'Saved')
})

test('signing out saves first', async () => {
  write('Last words')
  press(app, 'Sign out')
  await wait(30)
  assert.equal(saves.at(-1).effects[0].title, 'Last words')
  assert.deepEqual(went, ['sign-in.html'])
  setImmediate(() => process.exit()) // The page looks at its session for ever
})
