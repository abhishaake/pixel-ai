import { beforeEach, test } from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, api, fileUrl, makeDrafts, mediaUrl, newId, onSignedOut, query, session } from '../../main/resources/static/admin/js/api.js'

let asked = []
let answers = []
const ok = data => ({ ok: true, status: 200, json: async () => ({ success: true, statusCode: 200, data }) })
const no = (status, code, data, displayMessage) => ({ ok: false, status, json: async () => ({ success: false, statusCode: status, displayMessage, data: { code, ...data } }) })
const sleep = time => new Promise(resolve => setTimeout(resolve, time))

/** The next answers, in this order. A function gets the request. */
function will (...next) { answers = next }

globalThis.fetch = async (url, options) => {
  const request = { url, ...options, json: typeof options.body === 'string' ? JSON.parse(options.body) : null }
  asked.push(request)
  const next = answers.length ? answers.shift() : ok(null)
  const answer = await (typeof next === 'function' ? next(request) : next)
  if (answer instanceof Error) throw answer
  return answer
}

const content = () => ({
  effects: { hug: { id: 'hug', title: 'Hug', odd: { new: 5 }, updated: 't1' }, dance: { id: 'dance', title: 'Dance', updated: 't1' } },
  home: { id: 'home', groups: [], searches: [], sections: [], updated: 't1' }, media: { 'fx/hug/poster': { id: 'fx/hug/poster' } }
})

async function loaded (options = { wait: 5, retry: 5 }) {
  const drafts = makeDrafts(options)
  const seen = []
  will(ok(content()))
  await drafts.load()
  drafts.on(event => seen.push(event))
  asked = []
  return { drafts, seen, types: () => seen.map(event => event.type) }
}

beforeEach(() => { asked = []; answers = [] })

test('a request has the header of the page, and gives only the data', async () => {
  will(ok({ a: 1 }), ok(undefined), ok(true))
  assert.deepEqual(await api.get('/x'), { a: 1 })
  assert.equal(await api.post('/y', { b: 2 }), null)
  assert.equal(await api.del('/z'), true)
  assert.deepEqual(asked.map(({ url, method }) => [url, method]), [['/api/v2/admin/x', 'GET'], ['/api/v2/admin/y', 'POST'], ['/api/v2/admin/z', 'DELETE']])
  assert.ok(asked.every(({ headers }) => headers['X-Admin'] === '1'))
  assert.equal(asked[0].headers['Content-Type'], undefined)
  assert.deepEqual(asked[1].json, { b: 2 })
})

test('a refusal has the words, status and code', async () => {
  will(no(409, 'busy', { more: 1 }, 'A test is running.'), new TypeError('offline'), { ok: false, status: 502, json: async () => { throw new Error('html') } })
  const busy = await api.get('/x').catch(error => error)
  assert.ok(busy instanceof ApiError)
  assert.deepEqual([busy.status, busy.code, busy.text, busy.data.more], [409, 'busy', 'A test is running.', 1])
  const offline = await api.get('/x').catch(error => error)
  assert.equal(offline.status, 0)
  assert.match(offline.text, /internet/)
  const broken = await api.get('/x').catch(error => error)
  assert.equal(broken.status, 502)
  assert.ok(broken.text)
})

test('after 401 the request waits for the sign-in and goes on', async () => {
  let told = 0
  onSignedOut(() => told++)
  will(no(401), no(401))
  let answer = null
  const both = Promise.all([api.post('/one', { text: 'mine' }), api.get('/two')]).then(all => { answer = all })
  await sleep(5)
  assert.equal(told, 1)
  assert.equal(answer, null)
  will(ok({ signedIn: false }))
  await session(true)
  await sleep(5)
  assert.equal(answer, null)
  will(ok({ signedIn: true, email: 'local' }), ok(1), ok(2))
  await session(true)
  await both
  assert.deepEqual(answer, [1, 2])
  assert.deepEqual(asked.at(-2).json, { text: 'mine' })
})

test('session is asked once', async () => {
  will(ok({ signedIn: true, email: 'a' }), ok({ signedIn: true, email: 'b' }))
  assert.equal((await session(true)).email, 'a')
  assert.equal((await session()).email, 'a')
  assert.equal((await session(true)).email, 'b')
})

test('addresses', () => {
  assert.equal(query({ a: 1, b: null, c: 'x y/ä', d: undefined, e: false }), '?a=1&c=x%20y%2F%C3%A4&e=false')
  assert.equal(query({ a: null }), '')
  assert.equal(mediaUrl(null), null)
  assert.equal(mediaUrl('media/a.webp'), '/api/v2/admin/content/media/file?key=media%2Fa.webp')
  assert.equal(fileUrl('/tests/x/file?what=result'), '/api/v2/admin/tests/x/file?what=result')
  assert.match(newId(), /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
})

test('changes are saved together after a moment, with the time and unknown fields', async () => {
  const { drafts, types } = await loaded()
  drafts.change('effects', 'hug', effect => { effect.title = 'H' })
  drafts.change('effects', 'hug', effect => { effect.title = 'Hugs' })
  drafts.change('home', null, home => { home.groups.push('Family') })
  assert.equal(drafts.isSaved(), false)
  assert.equal(asked.length, 0)
  will(ok({ updated: 't2' }))
  await sleep(20)
  assert.equal(asked.length, 1)
  assert.deepEqual(asked[0].json.effects, [{ id: 'hug', title: 'Hugs', odd: { new: 5 }, updated: 't1' }])
  assert.deepEqual(asked[0].json.home.groups, ['Family'])
  assert.equal(drafts.find('effects', 'hug').updated, 't2')
  assert.equal(drafts.find('home').updated, 't2')
  assert.equal(drafts.isSaved(), true)
  assert.deepEqual(types(), ['changed', 'changed', 'changed', 'saving', 'saving', 'saved', 'saved'])
})

test('a change that changes nothing is not sent, and the old record stays as it was', async () => {
  const { drafts } = await loaded()
  const old = drafts.find('effects', 'hug')
  drafts.change('effects', 'hug', effect => { effect.title = 'Hug' })
  assert.equal(drafts.isSaved(), true)
  drafts.change('effects', 'hug', effect => { effect.title = 'New' })
  assert.equal(old.title, 'Hug')
  await drafts.flush()
})

test('what is typed while a save is on its way goes with the next one and the new time', async () => {
  const { drafts } = await loaded()
  let let1
  will(() => new Promise(resolve => { let1 = () => resolve(ok({ updated: 't2' })) }), ok({ updated: 't3' }))
  drafts.change('effects', 'hug', effect => { effect.title = 'One' })
  await sleep(20)
  drafts.change('effects', 'hug', effect => { effect.title = 'Two' })
  await sleep(20)
  assert.equal(asked.length, 1)
  let1()
  await drafts.flush()
  assert.equal(asked.length, 2)
  assert.deepEqual(asked[1].json.effects[0], { id: 'hug', title: 'Two', odd: { new: 5 }, updated: 't2' })
  assert.equal(drafts.find('effects', 'hug').updated, 't3')
})

test('without internet it tries again and loses nothing', async () => {
  const { drafts, types } = await loaded()
  will(new TypeError('offline'), new TypeError('offline'), ok({ updated: 't2' }))
  drafts.change('effects', 'hug', effect => { effect.title = 'One' })
  await sleep(60)
  assert.deepEqual(types(), ['changed', 'saving', 'failed', 'saving', 'failed', 'saving', 'saved'])
  assert.equal(asked.at(-1).json.effects[0].title, 'One')
})

test('flush saves now, and throws when that does not work', async () => {
  const { drafts } = await loaded({ wait: 10000, retry: 5 })
  drafts.change('effects', 'hug', effect => { effect.title = 'One' })
  will(new TypeError('offline'), ok({ updated: 't2' }))
  await assert.rejects(drafts.flush(), { status: 0 })
  await drafts.flush()
  assert.equal(drafts.isSaved(), true)
})

test('a conflict writes over nothing, the others are saved, and a new load shows the new one', async () => {
  const { drafts, seen } = await loaded()
  drafts.change('effects', 'hug', effect => { effect.title = 'Mine' })
  drafts.change('effects', 'dance', effect => { effect.title = 'Dance 2' })
  will(no(409, 'changed', { part: 'effects', id: 'hug', updated: 't9' }), ok({ updated: 't2' }))
  await sleep(30)
  const conflict = seen.find(event => event.type === 'conflict')
  assert.deepEqual([conflict.part, conflict.id], ['effects', 'hug'])
  assert.deepEqual(asked[1].json, { effects: [{ id: 'dance', title: 'Dance 2', updated: 't1' }] })
  assert.equal(drafts.isSaved(), false)
  drafts.change('effects', 'hug', effect => { effect.title = 'Mine 2' })
  await sleep(20)
  assert.equal(asked.length, 2)
  assert.equal(drafts.find('effects', 'hug').title, 'Mine 2')
  const fresh = content()
  fresh.effects.hug = { id: 'hug', title: 'Theirs', updated: 't9' }
  will(ok(fresh))
  await drafts.takeNew('effects', 'hug')
  assert.equal(drafts.find('effects', 'hug').title, 'Theirs')
  assert.equal(drafts.isSaved(), true)
  assert.equal(drafts.isStuck('effects', 'hug'), false)
})

test('a new load keeps the words of every conflict, and only the chosen record gives way', async () => {
  const { drafts } = await loaded({ wait: 10000 })
  drafts.change('effects', 'hug', effect => { effect.title = 'Mine' })
  drafts.change('effects', 'dance', effect => { effect.title = 'Mine too' })
  will(no(409, 'changed', { part: 'effects', id: 'hug' }), no(409, 'changed', { part: 'effects', id: 'dance' }))
  await drafts.flush().catch(() => {})
  const fresh = content()
  fresh.effects.hug = { id: 'hug', title: 'Theirs', updated: 't9' }
  fresh.effects.dance = { id: 'dance', title: 'Theirs too', updated: 't9' }
  will(ok(structuredClone(fresh)))
  await drafts.load(true) // After an approval, a copy and so on. Nobody has chosen to lose anything
  assert.deepEqual(['hug', 'dance'].map(id => drafts.find('effects', id).title), ['Mine', 'Mine too'])
  assert.equal(drafts.isSaved(), false)
  assert.equal(drafts.isStuck('effects', 'hug'), true)
  will(ok(fresh))
  await drafts.takeNew('effects', 'hug')
  assert.deepEqual(['hug', 'dance'].map(id => drafts.find('effects', id).title), ['Theirs', 'Mine too'])
  assert.equal(drafts.isStuck('effects', 'dance'), true)
})

test('a save whose answer got lost is not taken for somebody else', async () => {
  const { drafts, types } = await loaded({ wait: 10000, retry: 100000 })
  drafts.change('effects', 'hug', effect => { effect.title = 'One' })
  will(new TypeError('offline'))
  await drafts.flush().catch(() => {})
  drafts.change('effects', 'hug', effect => { effect.title = 'Two' }) // Typing goes on
  const fresh = content()
  // The server has the first try. It leaves out nothing and adds what it knows
  fresh.effects.hug = { odd: { new: 5 }, title: 'One', id: 'hug', ready: false, credits: 0, free: null, form: [], testedRecipe: 'x', updated: 't5' }
  will(no(409, 'changed', { part: 'effects', id: 'hug', updated: 't5' }), ok(fresh), ok({ updated: 't6' }))
  await drafts.flush()
  assert.ok(!types().includes('conflict'))
  assert.deepEqual(asked.at(-1).json.effects[0], { id: 'hug', title: 'Two', odd: { new: 5 }, updated: 't5' })
  assert.equal(drafts.find('effects', 'hug').updated, 't6')
  assert.equal(drafts.isSaved(), true)
})

test('after a lost answer another one can still be somebody else', async () => {
  const { drafts, types } = await loaded({ wait: 10000, retry: 100000 })
  drafts.change('effects', 'hug', effect => { effect.title = 'One' })
  will(new TypeError('offline'))
  await drafts.flush().catch(() => {})
  const fresh = content()
  fresh.effects.hug = { id: 'hug', title: 'Theirs', odd: { new: 5 }, updated: 't5' }
  will(no(409, 'changed', { part: 'effects', id: 'hug', updated: 't5' }), ok(fresh))
  await assert.rejects(drafts.flush(), { code: 'changed' })
  assert.ok(types().includes('conflict'))
  assert.equal(drafts.find('effects', 'hug').title, 'One')
})

test('a new record whose answer got lost is found again', async () => {
  const { drafts } = await loaded()
  will(new TypeError('offline'))
  await assert.rejects(drafts.add('effects', { id: 'new', title: 'New' }), { status: 0 })
  const fresh = { ...content(), effects: { new: { id: 'new', title: 'New', order: 0, updated: 't5' } } }
  will(no(409, 'there', { part: 'effects', id: 'new', updated: 't5' }), ok(fresh), ok({ updated: 't6' }))
  await drafts.add('effects', { id: 'new', title: 'New name' })
  assert.deepEqual(asked.at(-1).json, { effects: [{ id: 'new', title: 'New name', updated: 't5' }] })
  assert.equal(drafts.find('effects', 'new').updated, 't6')
  will(no(409, 'there', { part: 'effects', id: 'other', updated: 't5' }))
  await assert.rejects(drafts.add('effects', { id: 'other', title: 'Other' }), { code: 'there' })
})

test('a refused record does not stop the others, and is sent again after the next change', async () => {
  const { drafts, seen } = await loaded()
  drafts.change('effects', 'hug', effect => { effect.title = '' })
  drafts.change('effects', 'dance', effect => { effect.title = 'Dance 2' })
  will(no(400, null, {}, 'The title is missing.'), no(400, null, {}, 'The title is missing.'), ok({ updated: 't2' }))
  await sleep(30)
  assert.deepEqual(seen.filter(event => event.type === 'refused').map(({ id, text }) => [id, text]), [['hug', 'The title is missing.']])
  assert.deepEqual(seen.filter(event => event.type === 'saved').map(({ id }) => id), ['dance'])
  assert.equal(drafts.isSaved(), false)
  will(ok({ updated: 't3' }))
  drafts.change('effects', 'hug', effect => { effect.title = 'Hug' })
  await drafts.flush()
  assert.equal(drafts.isSaved(), true)
})

test('a new load keeps what is not saved yet', async () => {
  const { drafts } = await loaded({ wait: 10000 })
  drafts.change('effects', 'hug', effect => { effect.title = 'Mine' })
  will(ok(content()), ok({ updated: 't2' }))
  await drafts.load(true)
  assert.equal(drafts.find('effects', 'hug').title, 'Mine')
  await drafts.flush()
  assert.equal(asked.at(-1).json.effects[0].title, 'Mine')
})

test('a record from the server wins over an answer that is on its way', async () => {
  const { drafts } = await loaded()
  let let1
  will(() => new Promise(resolve => { let1 = () => resolve(ok({ updated: 't2' })) }))
  drafts.change('effects', 'hug', effect => { effect.title = 'One' })
  await sleep(20)
  drafts.put('effects', { id: 'hug', title: 'Server', updated: 't5' })
  let1()
  await drafts.flush()
  assert.equal(drafts.find('effects', 'hug').updated, 't5')
})

test('add sends no time, and refuses a name that is used', async () => {
  const { drafts } = await loaded()
  will(ok({ updated: 't2' }))
  await drafts.add('effects', { id: 'new', title: 'New', updated: 'old' })
  assert.deepEqual(asked[0].json, { effects: [{ id: 'new', title: 'New' }] })
  assert.equal(drafts.find('effects', 'new').updated, 't2')
  await assert.rejects(drafts.add('effects', { id: 'hug' }), { code: 'there' })
})

test('home and store can be made from nothing', async () => {
  const drafts = makeDrafts({ wait: 5 })
  will(ok({}))
  await drafts.load()
  drafts.change('home', null, home => { home.groups.push('A') })
  drafts.change('store', null, store => { store.title = 'Credits' })
  will(ok({ updated: 't1' }))
  await drafts.flush()
  assert.deepEqual(asked.at(-1).json, { home: { groups: ['A'], searches: [], sections: [] }, store: { packs: [], title: 'Credits' } })
})

test('remove and media', async () => {
  const { drafts, seen } = await loaded()
  will(ok(true))
  await drafts.remove('effects', 'hug')
  assert.equal(asked[0].url, '/api/v2/admin/content/drafts/effects/hug')
  assert.equal(drafts.find('effects', 'hug'), null)
  drafts.putMedia({ 'fx/hug/poster': null, 'fx/hug/large': { id: 'fx/hug/large' } })
  assert.equal(drafts.find('media', 'fx/hug/poster'), null)
  assert.ok(drafts.find('media', 'fx/hug/large'))
  assert.deepEqual(seen.at(-1), { type: 'changed', part: 'media', id: 'fx/hug/large' })
})
