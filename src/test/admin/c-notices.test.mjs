// The texts of messages, the switches, Apple, the numbers, and times on phones.
import test, { beforeEach } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { buttonOf, dialogNow, fieldOf, newRoot, press, problemOf, settle, startServer, turn, type } from './b-page.mjs'
import { NUMBERS, desk, startDesk } from './c-server.mjs'

const { kept, onPhones, appleWords } = await import('../../main/resources/static/admin/js/notice-parts.js')
const notices = await import('../../main/resources/static/admin/js/notices.js')
const numbers = await import('../../main/resources/static/admin/js/numbers.js')

const READY = 'Tell people when their item is ready', WEEKLY = 'A free picture each week', FRIEND = 'Bring a friend'
let close = null
beforeEach(() => {
  close?.()
  startServer()
  startDesk()
  kept.drop('texts of messages')
})
async function open (screen) {
  close?.()
  const root = newRoot()
  close = await screen.open(root, [])
  await settle()
  return root
}
const isOn = (root, label) => fieldOf(root, label).querySelector('input').checked
const valueOf = (root, label) => fieldOf(root, label).querySelector('input').value

// ---- Apple and the switches ----

test('whether the key is there, and what Apple said last', async () => {
  desk.apple = 'InvalidProviderToken'
  assert.match((await open(notices)).textContent, /Our key from Apple is on the server.*312 sent, 0 given up after an hour, 1 waiting.*Apple does not accept our key/)
  desk.push = false
  desk.apple = null
  assert.match((await open(notices)).textContent, /There is no key from Apple/)
  assert.equal(appleWords('SomethingNew'), 'Apple said: SomethingNew')
  assert.equal(appleWords('constructor'), 'Apple said: constructor')
})

test('each switch says what it costs', async () => {
  const root = await open(notices)
  assert.deepEqual([READY, 'Suggestions', WEEKLY, FRIEND].map(label => isOn(root, label)), [true, true, false, false])
  for (const [label, words] of [[READY, /costs us nothing/], ['Suggestions', /costs us nothing/], [WEEKLY, /We pay the AI company for each picture/], [FRIEND, /each friend costs us 90 credits/]]) assert.match(fieldOf(root, label).textContent, words)
})

test('what costs money is switched on only after a question', async () => {
  const root = await open(notices)
  await turn(root, WEEKLY, true)
  assert.equal(isOn(root, WEEKLY), false)
  await press(dialogNow(), 'Cancel')
  assert.equal(desk.sent.length, 0)
  await turn(root, WEEKLY, true)
  await press(dialogNow(), 'Switch on')
  assert.deepEqual(desk.sent[0], { name: 'PUT /features', body: { updated: null, ready: true, ideas: true, weekly: true, friend: false } })
  assert.equal(isOn(root, WEEKLY), true)
  await turn(root, FRIEND, true)
  assert.match(dialogNow().textContent, /its review can refuse the app/)
  await press(dialogNow(), 'Switch on')
  assert.equal(desk.sent[1].body.updated, 5001, 'with the time of the change before')
  await turn(root, WEEKLY, false)
  assert.equal(dialogNow(), null, 'what only saves money is not asked')
  assert.deepEqual([desk.features.weekly, desk.features.friend], [false, true])
})

test('somebody else switched meanwhile: nothing of theirs is written over', async () => {
  const root = await open(notices)
  desk.features = { ...desk.features, friend: true, updated: 77 }
  await turn(root, READY, false)
  await press(dialogNow(), 'Switch off')
  assert.match(root.textContent, /Somebody else changed the switches/)
  assert.deepEqual([isOn(root, READY), isOn(root, FRIEND)], [true, true])
  await turn(root, READY, false)
  await press(dialogNow(), 'Switch off')
  assert.deepEqual([desk.features.ready, desk.features.friend], [false, true])
})

test('after a lost answer the switch shows how it really is', async () => {
  const root = await open(notices)
  desk.lose = true
  await turn(root, 'Suggestions', false)
  await press(dialogNow(), 'Switch off')
  assert.equal(isOn(root, 'Suggestions'), false)
  assert.match(root.textContent, /Suggestions is off now/)
  desk.fails = method => method === 'PUT'
  await turn(root, 'Suggestions', true)
  assert.equal(isOn(root, 'Suggestions'), false)
  assert.match(root.textContent, /Suggestions was not changed/)
})

// ---- texts ----

test('texts with an example while writing, and saved with a click', async () => {
  const root = await open(notices)
  assert.match(root.textContent, /Birthday Wish is ready.*Tap to watch it.*Your 260 credits are back/)
  assert.equal(buttonOf(root, 'Save').disabled, true)
  type(root, 'Ready: title', 'Look, {effect}! ')
  assert.match(root.textContent, /Look, Birthday Wish!/)
  assert.equal(desk.sent.length, 0)
  await press(root, 'Save')
  assert.equal(desk.sent[0].body.updated, null)
  assert.equal(desk.texts.readyTitle, 'Look, {effect}!')
  assert.equal(buttonOf(root, 'Save').disabled, true)
})

test('wrong texts are not sent', async () => {
  const root = await open(notices)
  type(root, 'Ready: title', '{name} is ready')
  assert.equal(problemOf(root, 'Ready: title'), 'Only {effect} and {credits} can stand in { }.')
  type(root, 'Ready: text for a video', ' ')
  type(root, 'Did not work: title', 'x'.repeat(61))
  await press(root, 'Save')
  assert.equal(desk.sent.length, 0)
  assert.equal(problemOf(root, 'Did not work: title'), 'At most 60 letters.')
  assert.equal(problemOf(root, 'Ready: text for a video'), 'Please write something.')
  assert.ok(document.activeElement === fieldOf(root, 'Ready: title').querySelector('input'), 'the button is far below the first mistake')
  assert.equal(notices.problemOfText('readyVideo', 'x'.repeat(120)), null)
  await press(root, 'Undo my changes')
  assert.equal(valueOf(root, 'Ready: title'), '{effect} is ready')
})

test('somebody else changed the texts: both are shown, and mine can stay', async () => {
  const root = await open(notices)
  type(root, 'Ready: title', 'Mine')
  desk.texts = { readyTitle: 'Theirs', readyVideo: 'Also theirs' }
  desk.textsUpdated = 42
  await press(root, 'Save')
  assert.match(root.textContent, /Somebody else changed this/)
  assert.match(root.querySelector('table').textContent, /Ready: titleMineTheirs/)
  assert.equal(valueOf(root, 'Ready: title'), 'Mine')
  assert.equal(desk.texts.readyTitle, 'Theirs')
  await press(root, 'Keep mine')
  assert.equal(desk.texts.readyTitle, 'Mine')
  assert.doesNotMatch(root.textContent, /Somebody else/)
  type(root, 'Ready: title', 'Mine again')
  desk.texts = { readyTitle: 'Newer' }
  desk.textsUpdated = 43
  await press(root, 'Save')
  await press(root, 'Take the saved one')
  assert.equal(valueOf(root, 'Ready: title'), 'Newer')
})

test('texts that are not saved stay after another screen, and a lost answer is no conflict', async () => {
  let root = await open(notices)
  type(root, 'Ready: title', 'Half')
  root = await open(notices)
  assert.equal(valueOf(root, 'Ready: title'), 'Half')
  assert.match(root.textContent, /This is what you wrote before/)
  desk.lose = true
  await press(root, 'Save')
  assert.match(root.textContent, /It is saved\./)
  desk.fails = () => true
  type(root, 'Ready: title', 'Without internet')
  await press(root, 'Save')
  assert.match(root.textContent, /Your texts are still here, but not saved/)
  assert.equal(valueOf(root, 'Ready: title'), 'Without internet')
})

test('the usual texts again, after a question', async () => {
  desk.texts = { readyTitle: 'Other' }
  desk.textsUpdated = 9
  const root = await open(notices)
  await press(root, 'Use the usual texts')
  assert.equal(desk.sent.length, 0)
  await press(dialogNow(), 'Use them')
  assert.deepEqual(desk.sent[0].body, { updated: 9, texts: {} })
  assert.equal(valueOf(root, 'Ready: title'), '{effect} is ready')
})

// ---- numbers ----

test('numbers with who is counted, and "not yet" where nobody had the time', async () => {
  const root = await open(numbers)
  assert.deepEqual(desk.asked, ['/numbers?days=30'])
  const [back, people, messages, days] = root.querySelectorAll('table').map(one => one.querySelectorAll('tr').map(row => row.textContent))
  assert.match(root.textContent, /People who made something, bought, or signed in\. Days in UTC\./)
  assert.match(root.textContent, /Sun, 29 Nov 2026 to Mon, 28 Dec 2026|Sun 29 Nov 2026 to Mon 28 Dec 2026/)
  assert.deepEqual(back.slice(1), ['On the next day30% 246 of 820', 'After a week (day 7 to 13)16% 98 of 610', 'After a month (day 30 to 36)not yet'])
  assert.equal(people[1], 'Opened the app5,200')
  assert.equal(messages[4], 'Messages sent2,210')
  assert.equal(days.length, 1 + NUMBERS.days.length)
  assert.doesNotMatch(root.textContent, /NaN|undefined|null|Infinity/)
})

test('another time is asked for, and an empty answer is no fault', async () => {
  const root = await open(numbers)
  await press(root, '90 days')
  assert.equal(desk.asked.at(-1), '/numbers?days=90')
  desk.fails = () => true
  await press(root, '7 days')
  assert.match(root.textContent, /No connection/)
  desk.fails = null
  await press(root, 'Try again')
  assert.match(root.textContent, /Coming back/)
  const all = { ...NUMBERS }
  for (const name of Object.keys(NUMBERS)) delete NUMBERS[name]
  try {
    const { textContent: text } = await open(numbers)
    assert.match(text, /not yet.*Nobody was counted/)
    assert.doesNotMatch(text, /NaN|undefined|null|Infinity/)
  } finally {
    Object.assign(NUMBERS, all)
  }
  assert.deepEqual([0, 999, 1000, 1234567, null].map(numbers.many), ['0', '999', '1,000', '1,234,567', '0'])
})

// ---- times ----

test('times on phones, by their own clock and only in the daytime', () => {
  const at = (from, to) => Object.fromEntries(onPhones(Date.parse(from), Date.parse(to)).map(({ place, first, last }) => [place, [first, last]]))
  const week = at('2027-02-07T00:00:00+05:30', '2027-02-10T00:00:00+05:30')
  assert.deepEqual(week.India, ['Sun 7 Feb, 10:00', 'Tue 9 Feb, 20:00'])
  assert.deepEqual(week['New York'], ['Sat 6 Feb, 13:30', 'Tue 9 Feb, 13:30'], 'the same moment is another day there')
  const night = at('2027-02-07T21:00:00+05:30', '2027-02-08T09:00:00+05:30')
  assert.deepEqual(night.India, [null, null])
  assert.deepEqual(night.London, ['Sun 7 Feb, 15:30', 'Sun 7 Feb, 20:00'])
  const change = at('2027-03-28T00:00:00Z', '2027-03-29T00:00:00Z') // The clocks change in London
  assert.deepEqual(change.London, ['Sun 28 Mar, 10:00', 'Sun 28 Mar, 20:00'])
})

// ---- files ----

test('every class of these screens has a rule', () => {
  const read = name => readFileSync(new URL('../../main/resources/static/admin/' + name, import.meta.url), 'utf8')
  const rules = new Set([...(read('admin.css') + read('pages.css')).matchAll(/\.([a-z][\w-]*)/g)].map(match => match[1]))
  for (const name of ['ideas', 'notices', 'numbers', 'notice-parts']) {
    const used = [...read(`js/${name}.js`).matchAll(/class: '([^']+)'/g)].flatMap(match => match[1].split(' '))
    assert.deepEqual([...new Set(used)].filter(one => !rules.has(one)), [], name)
  }
})
