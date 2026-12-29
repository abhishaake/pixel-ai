// Health, messages, credits and the record.
import test, { beforeEach, mock } from 'node:test'
import assert from 'node:assert/strict'
import { readdirSync, readFileSync } from 'node:fs'
import { buttonOf, dialogNow, fieldOf, newRoot, no, press, problemOf, server, settle, startServer, turn, type, watching } from './b-page.mjs'

const { drafts } = await import('../../main/resources/static/admin/js/api.js')
const health = await import('../../main/resources/static/admin/js/health.js')
const messages = await import('../../main/resources/static/admin/js/messages.js')
const record = await import('../../main/resources/static/admin/js/record.js')
const { hasWords, reasonWords } = await import('../../main/resources/static/admin/js/reasons.js')

const JAVA = new URL('../../main/java/com/av/pixel/', import.meta.url)
const HEALTH = {
  at: '2026-12-28T17:40:00.000+00:00', running: 3, waiting: 1, late: 0, day: { made: 40, failed: 3, refused: 2, share: 89 }, week: { made: 300, failed: 9, refused: 11, share: null },
  reasons: [{ code: 'content_policy_violation', day: 1, week: 4 }, { code: 'brand_new_code', day: 0, week: 1 }],
  effects: [{ id: 'family-hug', title: 'Family Hug', day: { made: 4, failed: 1, refused: 0 }, week: { made: 30, failed: 2, refused: 1 }, usual: 95 },
    { id: 'model:h3-max-turbo', title: null, day: { made: 0, failed: 0, refused: 0 }, week: { made: 7, failed: 0, refused: 0 }, usual: null }],
  cost: { limitUsd: 20, days: [{ day: '2026-12-28', usd: 4.2137 }, { day: '2026-12-27', usd: 0 }] }, held: { credits: 640, people: 1 }, messages: 2,
  notes: [{ id: 'c0ffee', text: '[CRITICAL] <b>The key</b> is gone', count: 4, last: '2026-12-28T17:00:00.000+00:00' }],
  switches: [{ id: 'making', label: 'Making new pictures and videos', line: 'When off, the app says: please try again later', on: true }, { id: 'weekly', label: 'Weekly free picture', line: '', on: false }],
  offEffects: ['pet-dance'], extra: [{ title: 'Coming back', rows: [['After 1 day', '12%']] }]
}
let close = null
beforeEach(async () => {
  close?.()
  close = null
  mock.timers.reset()
  document.hidden = false
  await drafts.flush()
  startServer()
  await drafts.load(true)
  location.hash = ''
  server.answers['GET /health'] = HEALTH
})
async function open (screen, ...path) {
  const root = newRoot()
  close = await screen.open(root, path)
  await settle()
  return root
}
const isOn = (root, label) => fieldOf(root, label).querySelector('input').checked

// ---- health ----

test('health shows numbers, notes, reasons, cost, and what the server adds later', async () => {
  const { textContent: text } = await open(health)
  for (const words of ['3being made now', '640credits held, of 1 person', '<b>The key</b> is gone (4 times', 'The AI company refused it', 'brand_new_code', '$4.21 today of at most $20.00', '89%', 'Coming back', '12%']) assert.ok(text.includes(words), words)
  assert.doesNotMatch(text, /\[CRITICAL\]|null|undefined|NaN/)
})

test('what the server itself found wrong with a result has words too', async () => {
  const codes = ['file-broken', 'file-type', 'file-address', 'too-large', 'empty', 'no-answer', 'time-limit', 'result', 'later']
  server.answers['GET /health'] = { ...HEALTH, reasons: codes.map(code => ({ code, day: 1, week: 1 })) }
  assert.equal((await open(health)).querySelectorAll('.b-reason').length, codes.length)
  for (const code of codes) assert.notEqual(reasonWords(code), code.replace('-', ' '), code)
})

test('health with an almost empty answer', async () => {
  server.answers['GET /health'] = { at: '2026-12-28T17:40:00.000+00:00', running: 0 }
  assert.doesNotMatch((await open(health)).textContent, /null|undefined|NaN/)
})

test('effects in 24 hours or 7 days. An own idea is named by its model', async () => {
  const root = await open(health)
  assert.doesNotMatch(root.textContent, /Own idea/)
  assert.match(root.textContent, /1 min 35 s/)
  await press(root, '7 days')
  assert.match(root.textContent, /Own idea with H3 Max Turbo/)
})

test('switching off asks first, switching on does not', async () => {
  server.answers['POST /switches/making'] = ({ on }) => HEALTH.switches.map(one => (one.id === 'making' ? { ...one, on: on === 'true' } : one))
  const root = await open(health)
  await turn(root, 'Making new pictures and videos', false)
  assert.equal(server.sent.length, 0)
  assert.equal(isOn(root, 'Making new pictures and videos'), true, 'it stays on until somebody is sure')
  await press(dialogNow(), 'Cancel')
  assert.equal(isOn(root, 'Making new pictures and videos'), true)
  await turn(root, 'Making new pictures and videos', false)
  await press(dialogNow(), 'Switch off')
  assert.deepEqual(server.sent.map(one => one.values), [{ on: 'false' }])
  assert.equal(isOn(root, 'Making new pictures and videos'), false)
  await turn(root, 'Making new pictures and videos', true)
  assert.equal(dialogNow(), null)
  assert.equal(server.sent.length, 2)
})

test('a switch with a warning says it before it is off, and not in the list', async () => {
  const sheet = { id: 'consent', label: 'The OK sheet before the first photo', line: 'When off, nobody sees it.', warning: 'Apple wants apps to ask (rule 5.1.2).', on: true }
  server.answers['GET /health'] = { ...HEALTH, switches: [sheet, { ...HEALTH.switches[0], warning: null }] }
  server.answers['POST /switches/consent'] = ({ on }) => [{ ...sheet, on: on === 'true' }]
  const root = await open(health)
  assert.doesNotMatch(root.textContent, /rule 5\.1\.2/)
  await turn(root, sheet.label, false)
  assert.match(dialogNow().textContent, /nobody sees it\. It works at once\.Apple wants apps to ask \(rule 5\.1\.2\)\./)
  await press(dialogNow(), 'Cancel')
  assert.equal(server.sent.length, 0)
  assert.equal(isOn(root, sheet.label), true)
  await turn(root, HEALTH.switches[0].label, false)
  assert.equal(dialogNow().querySelector('.notice'), null, 'the others have none')
  await press(dialogNow(), 'Cancel')
  await turn(root, sheet.label, false)
  await press(dialogNow(), 'Switch off')
  assert.deepEqual(server.sent.map(one => [one.name, one.values.on]), [['POST /switches/consent', 'false']])
  assert.equal(isOn(root, sheet.label), false)
  await turn(root, sheet.label, true)
  assert.equal(dialogNow(), null, 'switching it on needs no question')
})

test('the credit at fal.ai stands beside the cost, and only when it is known', async () => {
  assert.doesNotMatch((await open(health)).textContent, /left at fal\.ai/)
  const credit = { usd: 42.5, at: '2026-12-28T12:00:00.000+00:00', warnBelow: 10, low: false }
  server.answers['GET /health'] = { ...HEALTH, credit }
  close()
  let root = await open(health)
  assert.match(root.textContent, /\$42\.50 left at fal\.ai, read on 28 Dec 2026/)
  assert.doesNotMatch(root.textContent, /That is low/)
  server.answers['GET /health'] = { ...HEALTH, credit: { ...credit, usd: 4, low: true } }
  close()
  root = await open(health)
  assert.match(root.textContent, /\$4\.00 left at fal\.ai.*That is low\.Look at fal\.ai/)
})

test('a line with a full stop gets no second one', async () => {
  server.answers['GET /health'] = { ...HEALTH, switches: [{ id: 'ads', label: 'Ads', line: 'When off, nobody sees one.', on: true }] }
  const root = await open(health)
  await turn(root, 'Ads', false)
  assert.match(dialogNow().textContent, /nobody sees one\. It works at once\./)
  await press(dialogNow(), 'Cancel')
})

test('what is live without a draft can be switched off, by its name', async () => {
  server.answers['POST /content/effects/old-one/switch'] = { onPhones: true }
  server.answers['GET /health'] = { ...HEALTH, offEffects: [], offModels: ['old-model'] }
  server.overview = { effects: { 'family-hug': { live: true, off: false } }, models: {}, withoutDraft: { effects: { 'old-one': 'Old One' }, models: { 'old-model': 'Old Model' } } }
  const root = await open(health)
  assert.match(root.textContent, /OffOld Model/)
  await press(root, 'Switch off an effect')
  assert.deepEqual(dialogNow().querySelectorAll('option').map(one => one.textContent), ['Please choose', 'Family Hug', 'Old One'])
  type(dialogNow(), 'Effect', 'old-one')
  await press(dialogNow(), 'Switch off')
  assert.match(root.textContent, /OffOld One/)
  await press(root, 'Switch off an effect')
  assert.doesNotMatch(dialogNow().textContent, /Old One/, 'it is off already')
  await press(dialogNow(), 'Cancel')
})

test('health says what the numbers mean', async () => {
  const { textContent } = await open(health)
  assert.match(textContent, /Tests count here too, and a day begins at midnight UTC/)
})

test('a switch that did not work goes back', async () => {
  server.answers['POST /switches/weekly'] = () => { throw no(503, 'No storage.') }
  const root = await open(health)
  await turn(root, 'Weekly free picture', true)
  assert.equal(isOn(root, 'Weekly free picture'), false)
  assert.match(document.body.textContent, /No storage\./)
})

test('an effect can be switched on, and another one off', async () => {
  server.answers['POST /content/effects/pet-dance/switch'] = { onPhones: true }
  server.answers['POST /content/effects/family-hug/switch'] = { onPhones: false }
  server.overview = { effects: { 'family-hug': { live: true, off: false }, 'pet-dance': { live: true, off: true }, draft: { live: false, off: false } } }
  const root = await open(health)
  assert.match(root.textContent, /OffPet Dance/)
  await press(root, 'Switch on')
  assert.match(root.textContent, /All of them are on/)
  await press(root, 'Switch off an effect')
  assert.deepEqual(dialogNow().querySelectorAll('option').map(one => one.textContent), ['Please choose', 'Family Hug'])
  await press(dialogNow(), 'Switch off')
  assert.equal(server.sent.length, 1, 'nothing chosen, nothing sent')
  await press(root, 'Switch off an effect')
  type(dialogNow(), 'Effect', 'family-hug')
  await press(dialogNow(), 'Switch off')
  assert.deepEqual(server.sent[1], { name: 'POST /content/effects/family-hug/switch', values: { on: 'false' }, body: undefined })
  assert.match(root.textContent, /OffFamily Hug/)
  assert.match(document.body.textContent, /Phones do not see it yet/)
})

test('an answer that was asked for before a click does not undo it, and a later one is right', async () => {
  let letGo = null
  server.answers['POST /notes/c0ffee/done'] = true
  mock.timers.enable({ apis: ['setInterval', 'Date'], now: Date.now() })
  const root = await open(health)
  const real = globalThis.fetch
  globalThis.fetch = async (address, options) => {
    if (address.endsWith('/health')) await new Promise(resolve => { letGo = resolve })
    return real(address, options)
  }
  try {
    mock.timers.tick(30000)
    await settle()
    await press(root, 'Done')
    letGo()
    await settle()
    assert.doesNotMatch(root.textContent, /The key/, 'the slow answer still has the note')
  } finally {
    globalThis.fetch = real
  }
  // The server always reads notes and switches anew, so what comes later was done by somebody else or is new
  mock.timers.tick(30000)
  await settle()
  assert.match(root.textContent, /The key/)
})

test('health looks again every 30 s, only while it can be seen', async () => {
  let asked = 0
  let now = HEALTH
  server.answers['GET /health'] = () => { asked++; return now }
  server.answers['POST /notes/c0ffee/done'] = true
  mock.timers.enable({ apis: ['setInterval', 'Date'], now: Date.now() })
  const root = await open(health)
  const button = buttonOf(root, 'Switch off an effect')
  await press(root, 'Done')
  assert.doesNotMatch(root.textContent, /The key/)
  now = { ...HEALTH, running: 7, notes: [] }
  mock.timers.tick(30000)
  await settle()
  assert.equal(asked, 2)
  assert.match(root.textContent, /7being made now/)
  assert.doesNotMatch(root.textContent, /The key/)
  assert.equal(buttonOf(root, 'Switch off an effect'), button, 'what did not change is not drawn again')
  now = HEALTH
  mock.timers.tick(30000)
  await settle()
  assert.match(root.textContent, /The key/, 'it happened again')

  document.hidden = true
  mock.timers.tick(90000)
  await settle()
  assert.equal(asked, 3)
  document.hidden = false
  watching('visibilitychange').forEach(fn => fn())
  await settle()
  assert.equal(asked, 4)

  server.answers['GET /health'] = () => { throw new Error('cut') }
  mock.timers.tick(30000)
  await settle()
  assert.match(root.textContent, /These numbers may be old/)
  close()
  close = null
  assert.equal(watching('visibilitychange').length, 0)
})

// ---- messages ----

const MESSAGE = {
  id: 'm1', userCode: 'P1042', kind: 'report', topic: 'quality', text: 'The face\nis <i>wrong</i>', job: '0b8f', at: '2026-12-28T17:00:00.000+00:00', state: 'open',
  about: { title: 'Family Hug', effect: 'family-hug', outcome: 'REFUSED', reason: 'result', credits: 240, at: '2026-12-28T16:00:00.000+00:00' }
}

test('messages are shown as text, with what they are about', async () => {
  server.answers['GET /help'] = [MESSAGE, { id: 'm2', userCode: 'P7', kind: 'help', topic: 'something-new', text: 'Hi', at: MESSAGE.at, about: null }, { id: 'm3', userCode: 'P8', kind: 'report', topic: 'other', at: MESSAGE.at, about: { credits: 0 } }]
  const root = await open(messages)
  for (const words of ['Report', 'Poor quality', 'The face\nis <i>wrong</i>', 'Refused', 'The result was not allowed', '240 credits', 'something-new', 'No words were written.', 'An own idea', 'You cannot answer from here']) assert.ok(root.textContent.includes(words), words)
  assert.doesNotMatch(root.textContent, /null|undefined/)
})

test('a message that is done stays to be read until the page is left', async () => {
  server.answers['GET /help'] = [MESSAGE]
  server.answers['POST /help/m1/done'] = { done: true }
  const root = await open(messages)
  await press(root, 'Done')
  assert.equal(server.sent.length, 1)
  assert.match(root.textContent, /The face/)
  assert.equal(root.querySelectorAll('button').some(one => one.textContent === 'Done'), false)
  await press(root.querySelector('.b-message'), 'Give credits')
  assert.equal(location.hash, '#/messages/credits/P1042')
})

test('no messages', async () => {
  server.answers['GET /help'] = null
  assert.match((await open(messages)).textContent, /No open messages/)
})

// ---- credits ----

const PERSON = { code: 'P1042', guest: false, credits: 120, held: 0, who: 'paid', since: '2026-11-02T10:00:00.000+00:00' }
async function give (root, credits, reason) {
  type(root, 'Credits', credits)
  type(root, 'Reason', reason)
  await press(root.querySelectorAll('.card').at(-1), 'Give credits')
}

test('credits need a person, a number, a reason and a second click', async () => {
  server.answers['GET /users/P1042'] = PERSON
  server.answers['POST /users/P1042/credits'] = { credits: 165, held: 0 }
  const root = await open(messages, 'credits', 'P1042')
  assert.match(root.textContent, /120 credits.*has bought credits/)
  await give(root, '45', '')
  assert.equal(problemOf(root, 'Reason'), 'Write a reason.')
  await give(root, '4.5', 'Wrong face')
  assert.equal(dialogNow(), null)
  await give(root, '6000', 'Wrong face')
  assert.equal(dialogNow(), null)
  await give(root, '45', 'Wrong face')
  assert.match(dialogNow().textContent, /Give 45 credits to P1042\?/)
  assert.equal(server.sent.length, 0)
  await press(dialogNow(), 'Give them')
  const { id, ...body } = server.sent[0].body
  assert.deepEqual(body, { credits: 45, reason: 'Wrong face' })
  assert.match(id, /^[0-9a-f-]{36}$/)
  assert.match(document.body.textContent, /P1042 has 165 now/)
  await give(root, '10', 'More')
  await press(dialogNow(), 'Give them')
  assert.notEqual(server.sent[1].body.id, id, 'a new gift has a new id')
})

test('after a lost answer the same id is sent again, so credits are given once', async () => {
  server.answers['GET /users/P1'] = { ...PERSON, code: 'P1' }
  server.answers['POST /users/P1/credits'] = () => { throw new Error('cut') }
  const root = await open(messages, 'credits', 'P1')
  await give(root, '45', 'Wrong face')
  await press(dialogNow(), 'Give them')
  assert.match(root.textContent, /It is not sure that the credits arrived/)
  await press(root, 'Look up')
  await give(root, '45', 'Wrong face')
  await press(dialogNow(), 'Give them')
  assert.equal(server.sent[0].body.id, server.sent[1].body.id)
  // Another number under the same id: the first try had arrived
  server.answers['POST /users/P1/credits'] = () => { throw no(409, 'This id was already used for another gift', 'different') }
  await give(root, '50', 'Wrong face')
  await press(dialogNow(), 'Give them')
  assert.match(document.body.textContent, /An earlier try already gave credits/)
  await give(root, '5', 'Rest')
  await press(dialogNow(), 'Give them')
  assert.notEqual(server.sent[3].body.id, server.sent[0].body.id)
})

test('the old code of a guest leads to the account', async () => {
  server.answers['GET /users/P7'] = PERSON
  server.answers['POST /users/P1042/credits'] = { credits: 165, held: 0 }
  const root = await open(messages, 'credits', 'P7')
  assert.match(root.textContent, /P7 was a guest and signed in since\. This is the account P1042/)
  await give(root, '45', 'Wrong face')
  assert.match(dialogNow().textContent, /Give 45 credits to P1042\?/)
  await press(dialogNow(), 'Give them')
  assert.equal(server.sent[0].name, 'POST /users/P1042/credits')
})

test('a code that nobody has. Another code takes the form away', async () => {
  server.answers['GET /users/P1042'] = PERSON
  server.answers['GET /users/P9'] = () => { throw no(404, 'There is no such user') }
  const root = await open(messages, 'credits')
  await press(root, 'Look up')
  assert.equal(problemOf(root, 'Code of the person'), 'Write the code first.')
  type(root, 'Code of the person', ' P1042 ')
  await press(root, 'Look up')
  assert.ok(fieldOf(root, 'Reason'))
  type(root, 'Code of the person', 'P9')
  assert.throws(() => fieldOf(root, 'Reason'), 'credits can never go to the person before')
  await press(root, 'Look up')
  assert.equal(problemOf(root, 'Code of the person'), 'There is nobody with this code.')
})

test('a code with a small letter is the same code', async () => {
  server.answers['GET /users/P1042'] = PERSON
  const root = await open(messages, 'credits')
  type(root, 'Code of the person', ' p1042 ')
  await press(root, 'Look up')
  assert.match(root.textContent, /120 credits/)
})

test('somebody is stopped with a reason, and allowed again', async () => {
  let stopped = null
  server.answers['GET /users/P1042'] = () => ({ ...PERSON, stopped })
  server.answers['POST /users/P1042/stop'] = ({ on }, body) => { stopped = on === 'true' ? { reason: body.reason, at: '2026-12-28T10:00:00.000+00:00' } : null; return {} }
  const root = await open(messages, 'credits', 'P1042')
  assert.doesNotMatch(root.textContent, /Stopped since/)
  await press(root, 'Stop this person')
  await press(dialogNow(), 'Stop')
  assert.equal(problemOf(dialogNow(), 'Reason'), 'Please write something.')
  assert.equal(server.sent.length, 0)
  type(dialogNow(), 'Reason', 'Photos of & others')
  await press(dialogNow(), 'Stop')
  assert.match(root.textContent, /Stopped since.*cannot make anything new\. Reason: Photos of & others/)
  assert.deepEqual(server.sent[0].values, { on: 'true' }, 'the reason is in no address')
  assert.throws(() => buttonOf(root, 'Stop this person'))
  await press(root, 'Allow again')
  await press(dialogNow(), 'Allow')
  assert.doesNotMatch(root.textContent, /Stopped since/)
  assert.ok(buttonOf(root, 'Stop this person'))
})

// ---- record ----

test('the record by day, with older ones on a click', async () => {
  server.answers['GET /log'] = ({ before }) => (before
    ? { items: [{ at: '2026-12-26T09:00:00', action: 'gift', detail: 'P1 +45' }] }
    : { items: [{ at: '2026-12-28T17:40:00', who: 'owner@gmail.com', action: 'publish', detail: 'test-13: <b>New</b>' }, { at: '2026-12-28T09:05:00', who: 'key', action: 'switch weekly', detail: '' }], next: '1798479165403' })
  const root = await open(record)
  assert.deepEqual(root.querySelectorAll('h2').map(one => one.textContent), ['28 Dec 2026'])
  assert.match(root.textContent, /17:40Published owner@gmail\.comtest-13: <b>New<\/b>09:05Switch weekly A script/)
  await press(root, 'Show older ones')
  assert.deepEqual(root.querySelectorAll('h2').map(one => one.textContent), ['28 Dec 2026', '26 Dec 2026'])
  assert.match(root.textContent, /Gave credits Not known/)
  assert.throws(() => buttonOf(root, 'Show older ones'))
})

test('times and costs in the record are written for people', async () => {
  server.answers['GET /log'] = { items: [{ at: '2026-12-28T17:40:00', who: 'a@gmail.com', action: 'sign in', detail: 'until 2026-12-29T07:00:38.194Z' }, { at: '2026-12-28T17:41:00', who: 'a@gmail.com', action: 'start test', detail: 'hug normal 145000 micros' }] }
  const { textContent } = await open(record)
  assert.doesNotMatch(textContent, /T07|194Z|micros/)
  assert.match(textContent, /until \d+ Dec 2026, \d\d:\d\d/)
  assert.match(textContent, /hug normal \$0\.145/)
})

test('every action that the server writes has words in the record', () => {
  const source = readdirSync(JAVA, { recursive: true }).filter(name => name.endsWith('.java')).map(name => readFileSync(new URL(name, JAVA), 'utf8')).join('\n')
  const actions = [...source.matchAll(/adminLog\.write\(([^;]+?),/g)].flatMap(([, first]) => [...first.matchAll(/"([^"]+)"/g)].map(([, action]) => action))
  assert.ok(actions.includes('publish') && actions.includes('switch off') && actions.length > 15)
  for (const action of new Set([...actions, 'save drafts', 'gift'])) assert.notEqual(record.sayAction(action), action.replace(/^./, letter => letter.toUpperCase()), action)
})

const javaFile = name => readFileSync(new URL(name, JAVA), 'utf8')
const words = (text, pattern) => [...text.matchAll(pattern)].flatMap(([, found]) => [...found.matchAll(/"([^"]+)"/g)].map(([, word]) => word))

test('every reason that the server gives has words', () => {
  const engine = javaFile('engines/FalEngine.java'), steps = javaFile('jobs/JobSteps.java'), clips = javaFile('photos/ClipCheck.java'), rules = javaFile('jobs/JobRules.java')
  const lists = {
    company: words(engine, /CODES = Set\.of\(([^;]+)\);/g), sent: words(engine, /new NotSent\(Why\.\w+, ([^)]+)\)/g), looked: words(engine, /new Look\(State\.\w+, null, ("[^"]+")/g),
    fetched: words(engine, /new DownloadFailed\(("[\w-]+"),/g), steps: [...words(steps, /(?:attempt|finished\(job\)), ("[\w-]+"), (?:true|false)\)/g), ...words(steps, /State\.BROKEN, null, ("[^"]+")/g)],
    own: words(steps, /(?:LATER|RESULT) = ("[^"]+")/g), clip: words(clips, /static final String (UNREADABLE = [^;]+);/g),
    photo: [...words(rules, /return ("[a-z]+");/g), ...words(rules, /: ("adult");/g)], words: words(rules, /with\("reason", ("[^"]+")\)/g), must: words(rules, /UNPROCESSABLE_ENTITY, ("agree")/g)
  }
  for (const [name, codes] of Object.entries(lists)) {
    assert.ok(codes.length, name)
    for (const code of codes) assert.ok(hasWords(code), `${name}: ${code}`)
  }
  assert.ok(lists.company.length > 35 && lists.steps.length >= 3 && lists.clip.length === 8 && lists.photo.length >= 5)
  assert.equal(reasonWords('http-502'), 'The AI company answered with the error 502')
  assert.ok(!hasWords('http-') && !hasWords('constructor') && !hasWords(null))
})

test('an empty record', async () => {
  server.answers['GET /log'] = { items: null, next: null }
  assert.match((await open(record)).textContent, /Nothing yet/)
})
