// The texts of messages, the switches, Apple, the numbers, the funnel, fal.ai, and times on phones.
import test, { beforeEach } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { buttonOf, dialogNow, fieldOf, newRoot, press, problemOf, settle, startServer, turn, type } from './b-page.mjs'
import { FAL, FUNNEL, NUMBERS, desk, startDesk } from './c-server.mjs'

const { kept, onPhones, appleWords } = await import('../../main/resources/static/admin/js/notice-parts.js')
const notices = await import('../../main/resources/static/admin/js/notices.js')
const numbers = await import('../../main/resources/static/admin/js/numbers.js')
const funnel = await import('../../main/resources/static/admin/js/funnel.js')
const fal = await import('../../main/resources/static/admin/js/fal.js')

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

// ---- the funnel ----

const rowsOf = root => root.querySelectorAll('table').map(one => one.querySelectorAll('tr').map(row => row.textContent))
/** Something else than usual from the server, for one look */
async function withOther (screen, answer, other, look) {
  const usual = { ...answer }
  Object.assign(answer, other)
  try { await look(await open(screen)) } finally { Object.assign(answer, usual) }
}
const withFunnel = (other, look) => withOther(funnel, FUNNEL, other, look)
const withFal = (other, look) => withOther(fal, FAL, other, look)

test('the funnel says how many were lost at each step, and names the largest loss in words', async () => {
  const root = await open(funnel)
  assert.deepEqual(desk.asked, ['/funnel?days=30'])
  const [result, pay, blockers] = rowsOf(root)
  assert.deepEqual(result.slice(1), ['Opened the app1,200100%', 'Opened an effect or the page for an own idea90075%300 (25%)', 'Added a photo or wrote words60050%300 (33%)', 'Tapped Create54045%60 (10%)',
    'Saw the OK sheet50042%40 (7%)', 'Agreed on the OK sheet20017%300 (60%) ', 'The making started19016%10 (5%)', 'Saw the finished result18015%10 (5%)'].map((row, i) => (i === 1 ? row + ' Largest loss' : row.trim())))
  assert.deepEqual(pay.slice(1), ['Opened the app1,200100%', 'Saw the credits page24020%960 (80%) Largest loss', 'Tapped a price403%200 (83%)', 'Got the credits303%10 (25%)'])
  assert.deepEqual(blockers.slice(1), ['Closed the OK sheet without agreeing1,310', 'Too few credits, so the credits page came44', 'brand_new1'])
  assert.match(root.textContent, /The phones of today are not finished yet\. Phones with our own test builds count too, and somebody who installs the app again counts again\./)
  assert.match(root.textContent, /30 Nov 2026 to .*29 Dec 2026/)
  assert.doesNotMatch(root.textContent, /NaN|undefined|null|Infinity|More phones started/)
})

test('with the sheet switched off its rows are no loss', async () => {
  await withFunnel({ okIsOff: true }, root => {
    const [result] = rowsOf(root)
    assert.deepEqual(result.slice(5, 8), ['Saw the OK sheetswitched off', 'Agreed on the OK sheetswitched off', 'The making started19016%350 (65%) Largest loss'])
    assert.equal(root.querySelectorAll('table')[0].querySelectorAll('.badge').length, 1)
  })
  assert.deepEqual(funnel.losses(FUNNEL.result, true).map(one => one.lost), [null, 300, 300, 60, null, null, 350, 10])
  assert.deepEqual(funnel.losses([{ name: 'open', phones: 5 }, { name: 'ok_yes', phones: 1 }, { name: 'started', phones: 4 }], false).map(one => one.lost), [null, 4, 0], 'nobody is lost when more go on')
})

test('more phones started than agreed: the page says why', async () => {
  await withFunnel({ result: FUNNEL.result.map(one => (one.name === 'ok_yes' ? { ...one, phones: 100 } : one)) }, root => {
    assert.match(root.textContent, /More phones started than agreed/)
    assert.doesNotMatch(rowsOf(root)[0].join(), /-\d/)
  })
})

test('a funnel of nobody, an empty answer and another time', async () => {
  const none = steps => steps.map(({ name }) => ({ name, phones: 0 }))
  for (const other of [{ result: none(FUNNEL.result), pay: none(FUNNEL.pay), blockers: [] }, { from: null, to: null, okIsOff: null, result: null, pay: null, blockers: null }]) {
    await withFunnel(other, root => {
      assert.match(root.textContent, /No phone was counted in these days.*Nothing was counted in these days/)
      assert.doesNotMatch(root.textContent, /NaN|undefined|null|Infinity|Largest loss/)
    })
  }
  const root = await open(funnel)
  await press(root, '90 days')
  assert.equal(desk.asked.at(-1), '/funnel?days=90')
  desk.fails = () => true
  await press(root, '7 days')
  assert.match(root.textContent, /No connection/)
  desk.fails = null
  await press(root, 'Try again')
  assert.match(root.textContent, /The way to the first payment/)
})

test('special offers stand between the way to the first payment and what got in the way', async () => {
  await withFunnel({ offer: { on: true, given: 1040, seen: 936, bought: 90, normal: 3 } }, root => {
    assert.match(root.textContent, /The way to the first payment.*Special offer.*What got in the way/)
    assert.deepEqual(rowsOf(root)[2].slice(1), ['Offers given1,040', 'Seen in the app93690%', 'Bought909%', 'Bought the normal pack while the offer was there30%'])
    assert.match(root.textContent, /Each offer counts once, on the day it happened, in UTC\./)
    assert.doesNotMatch(root.textContent, /Many offers were not seen/)
  })
})

test('the funnel without offers, with too few of them seen, and right after switching on', async () => {
  for (const offer of [undefined, null, { on: false, given: 0, seen: 0, bought: 0, normal: 0 }]) {
    await withFunnel({ offer }, root => {
      assert.doesNotMatch(root.textContent, /Special offer|null|undefined/)
      assert.equal(root.querySelectorAll('table').length, 3)
    })
  }
  for (const [offer, isWarned] of [[{ on: false, given: 0, seen: 0, bought: 1, normal: 0 }, false], [{ on: true, given: 0, seen: 0, bought: 0, normal: 0 }, false],
    [{ on: true, given: 9, seen: 0, bought: 0, normal: 0 }, false], [{ on: true, given: 10, seen: 5, bought: 0, normal: 0 }, false], [{ on: true, given: 10, seen: 4, bought: 0, normal: 0 }, true]]) {
    await withFunnel({ offer }, root => {
      assert.match(root.textContent, /Special offer/)
      assert.equal(/Many offers were not seen/.test(root.textContent), isWarned, JSON.stringify(offer))
      assert.doesNotMatch(root.textContent, /NaN|undefined|null|Infinity/)
    })
  }
})

test('the page has words for every step the server counts', () => {
  const java = readFileSync(new URL('../../main/java/com/av/pixel/numbers/Steps.java', import.meta.url), 'utf8')
  const page = readFileSync(new URL('../../main/resources/static/admin/js/funnel.js', import.meta.url), 'utf8')
  const names = java.slice(java.indexOf('OPEN ='), java.indexOf('NAMES =')).match(/"[a-z_]+"/g).map(name => name.slice(1, -1))
  assert.equal(new Set(names).size, 21)
  for (const name of names) assert.match(page, new RegExp(`\\b${name}: '`), name)
})

// ---- fal.ai ----

test('the bill of fal.ai stands beside what we counted', async () => {
  const root = await open(fal)
  assert.deepEqual(desk.asked, ['/fal?days=30'])
  const [sums, models, days] = rowsOf(root)
  assert.deepEqual(sums.slice(1), ['Billed by fal.ai$6.20', 'Counted by us$5.00', 'Difference+$1.20 (+24%)'])
  assert.deepEqual(models.slice(1), ['H3 Turbo20 video$5.60$0.28', 'fal-ai/new100 image$0.60$0.0060', 'Improve my words9,000 token$0.01under $0.0001', 'Without a name0$0.00'])
  assert.deepEqual(days.slice(1), ['Tue 29 Dec$4.20$2.00+$2.20', 'Mon 28 Dec$2.00$3.00−$1.00', 'Sun 27 Dec$0.00$0.00$0.00'])
  assert.match(root.textContent, /Credit left\$1,240\.50Asked on /)
  assert.doesNotMatch(root.textContent, /NaN|undefined|null|Infinity|The credit is low|too low\. Choose/)
})

test('look again asks fal.ai anew, for the days that were chosen', async () => {
  const root = await open(fal)
  await press(root, 'Today')
  await press(root, 'Look again')
  await press(root, '90 days')
  assert.deepEqual(desk.asked, ['/fal?days=30', '/fal?days=1', '/fal?days=1&again=true', '/fal?days=90'])
  desk.fails = () => true
  await press(root, 'Look again')
  assert.match(root.textContent, /No connection/)
  desk.fails = null
  await press(root, 'Try again')
  assert.equal(desk.asked.at(-1), '/fal?days=90')
  assert.match(root.textContent, /What was used/)
})

test('without a key the page says how to make one, and shows our own numbers', async () => {
  const days = FAL.days.map(one => ({ ...one, fal: null }))
  await withFal({ state: 'no_key', at: null, credit: null, fal: null, models: [], days }, root => {
    assert.match(root.textContent, /fal\.ai\/dashboard\/keys.*“BILLING”.*cannot make videos.*fal_billing_key/)
    const [sums, byDay] = rowsOf(root)
    assert.deepEqual(sums.slice(1), ['Billed by fal.ainot known', 'Counted by us$5.00'])
    assert.equal(byDay[1], 'Tue 29 Decnot known$2.00')
    assert.throws(() => buttonOf(root, 'Look again'))
    assert.doesNotMatch(root.textContent, /NaN|undefined|null|Difference[+−$]/)
  })
})

test('every trouble of fal.ai has its own words, and the last credit stays', async () => {
  const java = readFileSync(new URL('../../main/java/com/av/pixel/engines/FalAccount.java', import.meta.url), 'utf8')
  const states = /enum State \{ ([^}]+) \}/.exec(java)[1].split(', ')
  assert.equal(states.length, 7)
  const seen = new Set()
  for (const state of states.filter(one => !['ok', 'no_key'].includes(one))) {
    await withFal({ state, at: '2026-12-29T13:00:00.000+00:00', fal: null, models: [], days: [] }, root => {
      const words = root.querySelector('.notice.is-bad').textContent
      assert.match(words, /^fal\.ai /)
      seen.add(words)
      assert.match(root.textContent, /\$1,240\.50This credit is from 29 Dec 2026/)
      assert.ok(buttonOf(root, 'Look again'))
    })
  }
  assert.equal(seen.size, 5)
  await withFal({ state: 'down', credit: null, fal: null, own: null, models: null, days: null }, root => assert.doesNotMatch(root.textContent, /NaN|undefined|null/))
})

test('low credit and a cut list are said', async () => {
  await withFal({ credit: { ...FAL.credit, usd: 8.1, warnBelow: 12.345, low: true }, cut: true }, root => {
    assert.match(root.textContent, /\$8\.10The credit is low.*below \$12\.3[45]/)
    assert.match(root.textContent, /its sums on this page are too low/)
  })
  assert.deepEqual([[1, 1.001], [0, 2], [1234.5, 0]].map(([one, other]) => fal.difference(one, other)), ['$0.00', '−$2.00', '+$1,234.50'])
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
  for (const name of ['ideas', 'notices', 'offer', 'numbers', 'funnel', 'fal', 'notice-parts']) {
    const used = [...read(`js/${name}.js`).matchAll(/class: '([^']+)'/g)].flatMap(match => match[1].split(' '))
    assert.deepEqual([...new Set(used)].filter(one => !rules.has(one)), [], name)
  }
})
