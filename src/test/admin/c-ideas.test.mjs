// Suggestions, from the first word to the end.
import test, { beforeEach } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { buttonOf, dialogNow, fieldOf, newRoot, press, problemOf, server, settle, startServer, type } from './b-page.mjs'
import { IDEA, OVERVIEW, desk, startDesk } from './c-server.mjs'

const closing = []
globalThis.addEventListener = (type, fn) => { if (type === 'beforeunload') closing.push(fn) }
const stored = new Map()
Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { getItem: name => stored.get(name) ?? null, setItem: (name, value) => stored.set(name, value) } })

const { drafts } = await import('../../main/resources/static/admin/js/api.js')
const { kept } = await import('../../main/resources/static/admin/js/notice-parts.js')
const ideas = await import('../../main/resources/static/admin/js/ideas.js')

const NOW = Date.now()
const soon = (more = {}) => ({ ...IDEA, from: NOW + 864e5, to: NOW + 5 * 864e5, ...more })
const asks = () => { let isAsked = false; closing.forEach(fn => fn({ preventDefault () { isAsked = true } })); return isAsked }
const valueOf = (root, label) => fieldOf(root, label).querySelector('input, textarea, select').value
const has = (root, words) => root.querySelectorAll('button').some(one => one.textContent === words)
const sentTo = part => desk.sent.filter(one => one.name.includes(part))
let close = null

beforeEach(async () => {
  close?.()
  startServer()
  startDesk()
  server.overview = OVERVIEW
  await drafts.load(true)
  stored.clear()
  for (const name of ['new idea', 'idea hug-day', 'idea family-hug-week']) kept.drop(name)
  location.hash = ''
})
async function open (...path) {
  close?.()
  const root = newRoot()
  close = await ideas.open(root, path)
  await settle()
  return root
}
function write (root, title = 'Family hug week') {
  type(root, 'Title', title)
  type(root, 'Text', 'Hug somebody you miss.')
  type(root, 'What a tap opens', 'effect')
  type(root, 'Which effect', 'family-hug')
}
async function sendTo (root, code) {
  await press(root, 'Send to my phone')
  type(dialogNow(), 'Your code', code)
  await press(dialogNow(), 'Send')
}

test('the list says in words where each one stands', async () => {
  desk.ideas = [soon(), soon({ id: 'b', state: 'tested', link: 'group:Family' }), soon({ id: 'c', state: 'on', link: 'model:h3-max-turbo' }), soon({ id: 'd', state: 'on', from: NOW - 1000, sent: 40, opened: 7, link: 'page:credits' }),
    soon({ id: 'e', state: 'done', from: 1, to: 2, sent: 1, opened: 1, link: 'search:hug' })]
  const { textContent: text } = await open()
  for (const words of ['Not tested', 'Tested, not started', 'Waits for its first day', 'Being sent', 'Over', 'Opens the effect “Family Hug”', 'Opens the group “Family”', 'Opens Create with H3 Max Turbo', 'Opens the page Credits', 'Opens a search for “hug”',
    'About 412 people would get it now', 'Sent to 40 people, opened by 7', 'Sent to 1 person, opened by 1']) assert.ok(text.includes(words), words)
  assert.doesNotMatch(text, /undefined|null|NaN|no key/)
})

test('without a key, and with the switch off, the list says that nothing is sent', async () => {
  desk.push = false
  desk.features.ideas = false
  const { textContent: text } = await open()
  assert.match(text, /no key from Apple yet/)
  assert.match(text, /switched off for everybody/)
  assert.match(text, /No suggestions yet/)
})

test('from writing to starting, stopping and deleting', async () => {
  let root = await open('new')
  write(root)
  assert.equal(has(root, 'Start'), false)
  await press(root, 'Save')
  const [{ name, body }] = desk.sent
  assert.equal(name, 'PUT /suggestions/family-hug-week')
  assert.deepEqual(Object.keys(body).sort(), ['body', 'from', 'link', 'title', 'to', 'updated'])
  assert.equal(body.updated, null)
  assert.equal(body.link, 'effect:family-hug')
  assert.equal(body.to - body.from, new Date(body.to) - new Date(body.from))
  assert.equal(location.hash, '#/ideas/one/family-hug-week')

  root = await open('one', 'family-hug-week')
  assert.match(root.textContent, /About 412 people would get it now/)
  assert.equal(has(root, 'Start'), false, 'nobody can start what was on no phone')
  await sendTo(root, 'P123')
  assert.deepEqual(sentTo('/test')[0].body, { user: 'P123' })
  assert.match(root.textContent, /Sent to 1 phone/)
  await press(root, 'Start')
  assert.equal(sentTo('/start').length, 0, 'only after a second click')
  assert.match(dialogNow().textContent, /About 412 people/)
  await press(dialogNow(), 'Start')
  assert.match(root.textContent, /It is started/)
  assert.equal(fieldOf(root, 'Title').querySelector('input').disabled, true)
  assert.equal(has(root, 'Delete'), false)
  await press(root, 'Stop')
  assert.match(root.textContent, /It is stopped/)
  assert.equal(fieldOf(root, 'Title').querySelector('input').disabled, false)
  await press(root, 'Delete')
  await press(dialogNow(), 'Delete')
  assert.equal(desk.ideas.length, 0)
  assert.equal(location.hash, '#/ideas')
})

test('only what is live and on can be chosen', async () => {
  const root = await open('new')
  const choices = label => fieldOf(root, label).querySelectorAll('option').map(one => one.textContent)
  type(root, 'What a tap opens', 'effect')
  assert.deepEqual(choices('Which effect'), ['Please choose', 'Family Hug'], 'Pet Dance is switched off')
  type(root, 'What a tap opens', 'group')
  assert.deepEqual(choices('Which group'), ['Please choose', 'Family'])
  type(root, 'What a tap opens', 'model')
  assert.deepEqual(choices('Which AI model'), ['Please choose', 'H3 Max Turbo'], 'SeedVR2 is not shown to people')
  type(root, 'What a tap opens', 'page')
  assert.deepEqual(choices('Which page'), ['Please choose', 'Credits'], 'the pages are those of the server')
  type(root, 'What a tap opens', 'search')
  type(root, 'Search for', 'pet')
  assert.match(root.textContent, /The app finds nothing for this/)
  type(root, 'Search for', 'hug')
  assert.match(root.textContent, /Finds 1 effect: Family Hug/)
  type(root, 'Title', 'A')
  type(root, 'Text', 'B')
  await press(root, 'Save')
  assert.equal(desk.sent[0].body.link, 'search:hug')
})

test('what is wrong stands beside its field, before the server is asked', async () => {
  const root = await open('new')
  type(root, 'Title', 'x'.repeat(41))
  type(root, 'Ends', '2020-01-01T00:00')
  await press(root, 'Save')
  assert.equal(desk.sent.length, 0)
  assert.equal(problemOf(root, 'Title'), 'At most 40 letters.')
  assert.equal(problemOf(root, 'Text'), 'Please write something.')
  assert.equal(problemOf(root, 'What a tap opens'), 'Choose what it opens.')
  assert.equal(problemOf(root, 'Ends'), 'It must end after it starts.')
  type(root, 'Ends', '')
  await press(root, 'Save')
  assert.equal(problemOf(root, 'Ends'), 'Please choose a day and a time.')
  assert.match(root.textContent, /Please correct what is marked below/)
  write(root)
  type(root, 'What a tap opens', 'search')
  type(root, 'Search for', 'hug')
  type(root, 'Ends', '2099-01-01T00:00')
  assert.doesNotMatch(root.textContent, /Please correct what is marked below/, 'everything marked was touched')
  const from = Date.UTC(2027, 0, 1)
  assert.deepEqual(ideas.problemsOf({ title: '😀'.repeat(40), body: 'b', link: 'page:credits', from, to: from + 30 * 864e5 }), [], 'a picture letter is one letter')
  assert.equal(ideas.problemsOf({ title: 'a', body: 'b', link: 'page:credits', from, to: from + 30 * 864e5 + 1 })[0].text, 'At most 30 days.')
})

test('nothing is live yet, and a search without a result is said once', async () => {
  server.overview = { effects: {}, models: {} }
  const root = await open('new')
  type(root, 'What a tap opens', 'effect')
  assert.match(fieldOf(root, 'Which effect').textContent, /Nothing of this kind is live yet\. Publish first/)
  desk.ideas = [soon({ link: 'effect:pet-dance' })]
  const other = await open('one', 'hug-day')
  type(other, 'What a tap opens', 'search')
  type(other, 'Search for', 'nothing')
  assert.match(other.textContent, /The app finds nothing for this/)
  assert.equal(other.querySelectorAll('.hint').filter(one => !one.hidden && one.textContent.includes('finds nothing')).length, 1)
})

test('what only the server knows stands beside its field too, and nothing is lost', async () => {
  desk.ideas = [soon({ link: 'effect:pet-dance' })]
  const root = await open('one', 'hug-day')
  type(root, 'Title', 'Other words')
  await press(root, 'Save')
  assert.equal(problemOf(root, 'Which effect'), 'This effect is not live')
  assert.equal(valueOf(root, 'Title'), 'Other words')
})

test('refusals of a test in plain words', async () => {
  desk.ideas = [soon()]
  const root = await open('one', 'hug-day')
  await sendTo(root, 'p9')
  assert.equal(sentTo('/test').at(-1).body.user, 'P9')
  assert.match(root.textContent, /No phone with this code allows messages\. Open the app/)
  desk.apple = 'BadDeviceToken'
  await sendTo(root, 'P123')
  assert.match(root.textContent, /Apple does not know this phone any more.*\(BadDeviceToken\)/)
  desk.apple = 'InvalidProviderToken'
  await sendTo(root, 'P123')
  assert.match(root.textContent, /Apple does not accept our key/)
  assert.equal(has(root, 'Start'), false)
  desk.apple = null
  desk.push = false
  await sendTo(root, 'P123')
  assert.match(root.textContent, /has no key from Apple/)
  assert.equal(buttonOf(root, 'Send to my phone').disabled, true)
  for (const [code, text, words] of [['test', 'x', /own phone first/], ['on', 'x', /Stop it first/], ['missing', 'x', /not there any more/], ['apple', 'Apple did not answer. Please try again', /^Apple did not answer\. Please try again\.$/], ['later', 'Try later.', /^Try later\.$/]]) {
    assert.match(ideas.sayRefusal({ code, text, status: 409 }), words)
  }
})

test('every refusal of the server has words of ours', () => {
  const source = readFileSync(new URL('../../main/java/com/av/pixel/notices/Suggestions.java', import.meta.url), 'utf8')
  const codes = [...source.matchAll(/\bno\("(\w+)"/g)].map(([, code]) => code).filter(code => code !== 'apple')
  assert.ok(codes.length >= 4)
  for (const code of codes) assert.notEqual(ideas.sayRefusal({ code, text: 'of the server', status: 409 }), 'of the server', code)
})

test('the own code is kept in this browser', async () => {
  desk.ideas = [soon()]
  const root = await open('one', 'hug-day')
  await sendTo(root, 'P123')
  await press(root, 'Send to my phone')
  assert.equal(valueOf(dialogNow(), 'Your code'), 'P123')
  await press(dialogNow(), 'Cancel')
  assert.equal(sentTo('/test').length, 1)
})

test('changed words must go to the own phone again, changed days need not', async () => {
  desk.ideas = [soon({ state: 'tested' })]
  const root = await open('one', 'hug-day')
  assert.ok(has(root, 'Start'))
  type(root, 'Ends', '2099-01-01T00:00')
  assert.ok(has(root, 'Start'))
  type(root, 'Title', 'Other words')
  assert.equal(has(root, 'Start'), false)
  type(root, 'Title', IDEA.title)
  assert.ok(has(root, 'Start'))
  await press(root, 'Start')
  assert.equal(problemOf(root, 'Ends'), 'At most 30 days.', 'what is not saved is saved first')
  assert.equal(desk.sent.length, 0)
})

test('a tested one whose time is over says so when it is started', async () => {
  desk.ideas = [soon({ state: 'tested', from: NOW - 864e5, to: NOW - 1000 })]
  const root = await open('one', 'hug-day')
  await press(root, 'Start')
  await press(dialogNow(), 'Start')
  assert.equal(problemOf(root, 'Ends'), 'This time is over')
})

test('somebody else changed it: both are shown, and mine can stay', async () => {
  desk.ideas = [soon()]
  const root = await open('one', 'hug-day')
  type(root, 'Title', 'Mine')
  desk.ideas = [soon({ title: 'Theirs', updated: 2000 })]
  await press(root, 'Save')
  assert.match(root.textContent, /Somebody else changed this/)
  assert.match(root.querySelector('table').textContent, /TitleMineTheirs/)
  assert.equal(valueOf(root, 'Title'), 'Mine')
  assert.equal(desk.ideas[0].title, 'Theirs', 'nothing is written over by itself')
  await press(root, 'Keep mine')
  assert.equal(desk.ideas[0].title, 'Mine')
  assert.doesNotMatch(root.textContent, /Somebody else/)
})

test('somebody else changed it: theirs can stay', async () => {
  desk.ideas = [soon()]
  const root = await open('one', 'hug-day')
  type(root, 'Title', 'Mine')
  desk.ideas = [soon({ title: 'Theirs', updated: 2000 })]
  await press(root, 'Save')
  await press(root, 'Take the saved one')
  assert.equal(valueOf(root, 'Title'), 'Theirs')
  assert.equal(asks(), false)
})

test('somebody else deleted it: my text can become a new one', async () => {
  desk.ideas = [soon()]
  const root = await open('one', 'hug-day')
  type(root, 'Title', 'Mine')
  desk.ideas = []
  await press(root, 'Save')
  assert.match(root.textContent, /Somebody deleted this/)
  await press(root, 'Save mine as a new one')
  assert.equal(desk.ideas[0].title, 'Mine')
  assert.equal(desk.ideas[0].id, 'mine')
  assert.equal(asks(), false)
})

test('somebody else started it while I wrote: my text waits until it is stopped', async () => {
  desk.ideas = [soon({ state: 'tested' })]
  const root = await open('one', 'hug-day')
  type(root, 'Title', 'Mine')
  desk.ideas[0].state = 'on'
  await press(root, 'Save')
  assert.match(root.textContent, /It is started already\. Stop it first/)
  assert.match(root.textContent, /What you wrote is kept here/)
  await press(root, 'Stop')
  assert.equal(valueOf(root, 'Title'), 'Mine')
  await press(root, 'Save')
  assert.equal(desk.ideas[0].title, 'Mine')
})

test('a lost answer is no conflict, and makes no second one', async () => {
  let root = await open('new')
  write(root)
  desk.lose = true
  await press(root, 'Save')
  assert.match(root.textContent, /No connection/)
  type(root, 'Text', 'Better words.')
  await press(root, 'Save')
  assert.equal(desk.ideas.length, 1)
  assert.equal(desk.ideas[0].body, 'Better words.')
  root = await open('one', 'family-hug-week')
  type(root, 'Text', 'Once more.')
  desk.lose = true
  await press(root, 'Save')
  assert.doesNotMatch(root.textContent, /Somebody else/)
  assert.equal(asks(), false, 'the look afterwards shows that it did arrive')
})

test('a name that somebody else took meanwhile', async () => {
  const root = await open('new')
  write(root)
  desk.ideas = [soon({ id: 'family-hug-week', title: 'Theirs' })]
  await press(root, 'Save')
  assert.deepEqual(desk.ideas.map(one => [one.id, one.title]), [['family-hug-week-2', 'Family hug week'], ['family-hug-week', 'Theirs']])
})

test('what is not saved is still there after another screen, and closing the window asks', async () => {
  let root = await open('new')
  assert.equal(asks(), false)
  type(root, 'Title', 'Half a tho')
  assert.equal(asks(), true)
  assert.match((await open()).textContent, /You began a new suggestion/)
  root = await open('new')
  assert.equal(valueOf(root, 'Title'), 'Half a tho')
  await press(root, 'Throw it away')
  assert.equal(valueOf(root, 'Title'), '')
  assert.equal(asks(), false)
  assert.doesNotMatch((await open()).textContent, /You began/)
})

test('words typed while it is being saved are not lost', async () => {
  desk.ideas = [soon()]
  const root = await open('one', 'hug-day')
  type(root, 'Title', 'First')
  desk.before = () => type(root, 'Title', 'First and more')
  await press(root, 'Save')
  assert.equal(desk.ideas[0].title, 'First')
  assert.equal(valueOf(root, 'Title'), 'First and more')
  assert.ok(has(root, 'Save'))
  await press(root, 'Save')
  assert.equal(desk.ideas[0].title, 'First and more')
})

test('days that were not touched are sent back exactly', async () => {
  desk.ideas = [soon({ from: NOW + 12345, to: NOW + 98765432 })]
  const root = await open('one', 'hug-day')
  type(root, 'Text', 'Other')
  await press(root, 'Save')
  assert.deepEqual([desk.sent[0].body.from, desk.sent[0].body.to], [NOW + 12345, NOW + 98765432])
})

test('one that is gone, and one that is over', async () => {
  assert.match((await open('one', 'nothing')).textContent, /not there any more/)
  desk.ideas = [soon({ state: 'done', from: 1, to: 2, sent: 5, opened: 2 })]
  const root = await open('one', 'hug-day')
  assert.match(root.textContent, /Sent to 5 people, opened by 2/)
  await press(root, 'Change it again')
  assert.equal(fieldOf(root, 'Title').querySelector('input').disabled, false)
})

test('text of the server is only text', async () => {
  desk.ideas = [soon({ title: '<img src=x onerror=alert(1)>' })]
  const root = await open('one', 'hug-day')
  assert.equal(root.querySelectorAll('img').some(one => one.src === 'x'), false)
  assert.ok(root.textContent.includes('<img src=x'))
})
