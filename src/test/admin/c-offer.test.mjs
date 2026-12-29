// Special offers: the switch with its questions, the times and the pairs, and what somebody else changed meanwhile.
import test, { beforeEach } from 'node:test'
import assert from 'node:assert/strict'
import { buttonOf, dialogNow, fieldOf, newRoot, press, problemOf, settle, startServer, turn, type } from './b-page.mjs'
import { BIG, SMALL, desk, startDesk } from './c-server.mjs'

const { kept } = await import('../../main/resources/static/admin/js/notice-parts.js')
const offer = await import('../../main/resources/static/admin/js/offer.js')

const NAME = 'Special offer', PRICE = 'US price', PACK = 'Normal pack', PRODUCT = 'Product id of the offer'
let close = null
beforeEach(() => {
  close?.()
  close = null
  startServer()
  startDesk()
  kept.drop('special offer')
})
async function open () {
  close?.()
  const root = newRoot()
  close = await offer.open(root)
  await settle()
  return root
}
const isOn = root => fieldOf(root, NAME).querySelector('input').checked
const valueOf = (root, label) => fieldOf(root, label).querySelector('input, select').value
const pairsOf = root => root.querySelectorAll('.b-tier')
const two = () => { desk.offer = { ...desk.offer, updated: 7, pairs: [{ instead: BIG, productId: 'pixel_v8_offer_1050', usdCents: 499 }, { instead: SMALL, productId: 'pixel_v8_offer_285', usdCents: 149 }] } }

test('before the first change: off, the usual times, and what is missing', async () => {
  const root = await open()
  assert.equal(isOn(root), false)
  assert.deepEqual(['First after', 'Lasts', 'Never again within', PRICE].map(label => valueOf(root, label)), ['1', '48', '90', ''])
  assert.match(root.textContent, /A lower price for people who almost bought\..*they get the same pack for less\..*Also not for people who bought in this time\. If you make it longer, change the privacy page too\. Offers that are already deleted do not count any more\..*Offers already given keep their end\./)
  assert.match(root.textContent, /The US price is missing/)
  assert.match(root.textContent, /People see the price from Apple, in their own money\..*How it goes stands on the page Funnel\./)
  assert.equal(root.querySelector('a').href, '#/funnel')
  assert.equal(buttonOf(root, 'Save').disabled, true)
  assert.doesNotMatch(root.textContent, /null|undefined|NaN/)
})

test('two pairs with what is left of both prices', async () => {
  two()
  const [big, small] = pairsOf(await open())
  assert.match(big.textContent, /1,050 credits\. Normal price \$6\.99, 65% is left for us\. Offer \$4\.99, 50% is left for us\./)
  assert.match(small.textContent, /285 credits\. Normal price \$1\.99, 67% is left for us\. Offer \$1\.49, 15% is left for us\./)
  assert.deepEqual([valueOf(big, PACK), valueOf(big, PRODUCT), valueOf(big, PRICE)], [BIG, 'pixel_v8_offer_1050', '4.99'])
  assert.deepEqual(fieldOf(big, PACK).querySelectorAll('option').map(one => one.textContent), ['285 credits, pixel_v8_credits_285', '1,050 credits, pixel_v8_credits_1050'])
})

test('a pack that left the credits page, and no pair at all', async () => {
  desk.offer.pairs = [{ instead: 'old', productId: 'x', usdCents: 100 }]
  let root = await open()
  assert.match(root.textContent, /This pack is not on the live credits page/)
  assert.equal(valueOf(root, PACK), 'old')
  assert.doesNotMatch(root.textContent, /null|undefined|NaN/)
  desk.offer.pairs = []
  root = await open()
  assert.match(root.textContent, /There is no pair, so nobody gets an offer/)
})

test('the switch asks both ways, and Cancel leaves it', async () => {
  two()
  desk.offer.days = 60
  const root = await open()
  await turn(root, NAME, true)
  assert.match(dialogNow().textContent, /Switch on only when the packs of all pairs are approved in the App Store and the privacy page names unfinished purchases\. Otherwise people get an offer they cannot see, and no other one for 60 days\./)
  assert.equal(isOn(root), false)
  await press(dialogNow(), 'Cancel')
  assert.deepEqual([isOn(root), desk.sent.length], [false, 0])

  await turn(root, NAME, true)
  await press(dialogNow(), 'Switch on')
  assert.deepEqual(desk.sent, [{ name: 'PUT /offer', body: { updated: 7, on: true } }])
  assert.deepEqual([isOn(root), desk.offer.on], [true, true])

  await turn(root, NAME, false)
  assert.match(dialogNow().textContent, /Nobody sees an offer any more, also those who have one now\. Whoever paid still gets the credits\./)
  await press(dialogNow(), 'Cancel')
  assert.deepEqual([isOn(root), desk.sent.length], [true, 1])
  await turn(root, NAME, false)
  await press(dialogNow(), 'Switch off')
  assert.deepEqual(desk.sent[1].body, { updated: 5001, on: false })
  assert.equal(isOn(root), false)
})

test('it is not switched on with a pair that is not ready, and it says which one', async () => {
  const root = await open()
  type(root, PRICE, '4.99')
  await turn(root, NAME, true)
  await press(dialogNow(), 'Switch on')
  assert.equal(isOn(root), false)
  assert.match(root.textContent, /It was not switched on\. pixel_v8_offer_1050: The US price is missing\. What you changed below is not saved yet\./)
  assert.equal(valueOf(root, PRICE), '4.99')
  desk.offer = { ...desk.offer, pairs: [] }
  await turn(root, NAME, true)
  await press(dialogNow(), 'Switch on')
  assert.match(root.textContent, /It was not switched on\. Add a pair first\./)
})

test('the switch after somebody else, and after a lost answer', async () => {
  two()
  const root = await open()
  desk.offer = { ...desk.offer, hours: 72, updated: 8 }
  await turn(root, NAME, true)
  await press(dialogNow(), 'Switch on')
  assert.match(root.textContent, /Somebody else changed this just now\./)
  assert.deepEqual([isOn(root), valueOf(root, 'Lasts')], [false, '72'])
  desk.lose = true
  await turn(root, NAME, true)
  await press(dialogNow(), 'Switch on')
  assert.equal(isOn(root), true)
  assert.match(root.textContent, /Special offer is on now\./)
  desk.fails = method => method === 'PUT'
  await turn(root, NAME, false)
  await press(dialogNow(), 'Switch off')
  assert.equal(isOn(root), true)
  assert.match(root.textContent, /Special offer was not changed\. No connection/)
})

test('the switch leaves what is typed', async () => {
  two()
  const root = await open()
  type(root, 'Lasts', '7')
  await turn(root, NAME, true)
  await press(dialogNow(), 'Switch on')
  assert.equal(valueOf(root, 'Lasts'), '7')
  assert.doesNotMatch(root.textContent, /Somebody else/)
  type(root, 'Lasts', '72')
  await press(root, 'Save')
  assert.deepEqual(desk.sent[1].body, { updated: 5001, hours: 72 })
  assert.equal(desk.offer.on, true)
})

test('only what was changed is sent, with dollars as cents', async () => {
  const root = await open()
  type(root, PRICE, '4,99')
  assert.match(root.textContent, /Save it to see what is left for us.*Not saved yet/)
  await press(root, 'Save')
  assert.deepEqual(desk.sent[0].body, { updated: null, pairs: [{ instead: BIG, productId: 'pixel_v8_offer_1050', usdCents: 499 }] })
  assert.match(root.textContent, /Offer \$4\.99, 50% is left for us\./)
  assert.equal(buttonOf(root, 'Save').disabled, true)
  type(root, 'First after', '2')
  await press(root, 'Save')
  assert.deepEqual(desk.sent[1].body, { updated: 5001, wait: 2 })
  for (const [text, cents] of [['1.15', 115], ['19.99', 1999], ['0.29', 29], ['5', 500]]) {
    type(root, PRICE, text)
    await press(root, 'Save')
    assert.equal(desk.sent.at(-1).body.pairs[0].usdCents, cents)
  }
  type(root, PRICE, '')
  await press(root, 'Save')
  assert.equal(desk.sent.at(-1).body.pairs[0].usdCents, null)
})

test('a new pair and one that is removed', async () => {
  const root = await open()
  await press(root, 'New pair')
  const second = pairsOf(root)[1]
  type(second, PACK, SMALL)
  type(second, PRODUCT, ' pixel_v8_offer_285 ')
  type(second, PRICE, '1.49')
  await press(root, 'Save')
  assert.deepEqual(desk.sent[0].body.pairs[1], { instead: SMALL, productId: 'pixel_v8_offer_285', usdCents: 149 })
  await press(pairsOf(root)[0], 'Remove')
  assert.match(dialogNow().textContent, /Offers already given go on\. Whoever paid still gets the credits\./)
  await press(dialogNow(), 'Cancel')
  assert.equal(pairsOf(root).length, 2)
  await press(pairsOf(root)[0], 'Remove')
  await press(dialogNow(), 'Remove')
  assert.deepEqual([pairsOf(root).length, valueOf(root, PRODUCT), desk.sent.length], [1, 'pixel_v8_offer_285', 1])
  await press(root, 'Save')
  assert.deepEqual(desk.sent[1].body.pairs, [{ instead: SMALL, productId: 'pixel_v8_offer_285', usdCents: 149 }])
})

test('what is wrong stands at its field', async () => {
  const root = await open()
  type(root, 'First after', '100')
  await press(root, 'New pair')
  await press(root, 'Save')
  assert.equal(problemOf(root, 'First after'), 'It must be 1 to 72 hours')
  assert.equal(problemOf(pairsOf(root)[1], PACK), 'This pack is not on the live credits page')
  assert.equal(problemOf(pairsOf(root)[0], PACK), null)
  assert.match(root.textContent, /Nothing is saved yet\. Please correct what is marked above\./)
  assert.ok(document.activeElement === fieldOf(root, 'First after').querySelector('input'))
  type(root, 'First after', '3')
  assert.equal(problemOf(root, 'First after'), null)
  assert.equal(valueOf(root, 'First after'), '3')
})

test('what is no number is never sent as something else', async () => {
  const root = await open()
  type(root, PRICE, 'five')
  type(root, 'Lasts', '')
  type(root, 'First after', '1.5')
  await press(root, 'Save')
  assert.equal(desk.sent.length, 0)
  assert.deepEqual([PRICE, 'Lasts', 'First after'].map(label => problemOf(root, label)), ['Please write a number.', 'Please write a number.', 'Please write a whole number.'])
  await press(root, 'Undo my changes')
  assert.deepEqual([PRICE, 'Lasts', 'First after'].map(label => valueOf(root, label)), ['', '48', '1'])
})

test('more than 10 pairs: the words stand above the button', async () => {
  desk.offer.pairs = Array.from({ length: 10 }, (_, i) => ({ instead: BIG, productId: 'p' + i, usdCents: 499 }))
  const root = await open()
  await press(root, 'New pair')
  type(pairsOf(root)[10], PACK, BIG)
  await press(root, 'Save')
  assert.match(root.textContent, /Nothing is saved yet\. There can be at most 10 pairs\./)
})

test('somebody else changed it: both are shown, and nothing that was typed is lost', async () => {
  two()
  const root = await open()
  type(root, 'Lasts', '72')
  desk.offer = { ...desk.offer, hours: 24, updated: 8 }
  await press(root, 'Save')
  assert.match(root.textContent, /Somebody else changed this just now\./)
  assert.match(root.querySelector('table').textContent, /Lasts7224/)
  assert.deepEqual([valueOf(root, 'Lasts'), desk.offer.hours], ['72', 24])
  await press(root, 'Keep mine')
  assert.deepEqual(desk.sent.at(-1).body, { updated: 8, hours: 72 })
  assert.equal(desk.offer.hours, 72)
  assert.doesNotMatch(root.textContent, /Somebody else/)

  type(root, 'Lasts', '96')
  desk.offer = { ...desk.offer, pairs: [], updated: 9 }
  await press(root, 'Save')
  assert.match(root.querySelector('table').textContent, /Packspixel_v8_credits_1050 > pixel_v8_offer_1050 \$4\.99, .*None/)
  await press(root, 'Take the saved one')
  assert.deepEqual([valueOf(root, 'Lasts'), pairsOf(root).length], ['72', 0])
})

test('typed text stays after another screen and without a connection, and a lost answer is no conflict', async () => {
  let root = await open()
  type(root, PRICE, '4.9')
  root = await open()
  assert.equal(valueOf(root, PRICE), '4.9')
  assert.match(root.textContent, /This is what you wrote before\. It is not saved yet\./)
  desk.fails = () => true
  await press(root, 'Save')
  assert.match(root.textContent, /No connection.*What you typed is still here, but not saved\./)
  assert.equal(valueOf(root, PRICE), '4.9')
  desk.fails = null
  desk.lose = true
  await press(root, 'Save')
  assert.match(root.textContent, /It is saved\./)
  assert.equal(desk.offer.pairs[0].usdCents, 490)
  assert.equal(buttonOf(root, 'Save').disabled, true)
})

// ---- messages

const person = (code, state, more) => ({ code, instead: BIG, credits: 1050, almost: Date.now() - 2 * 86400e3, until: null, state, due: null, ...more })
const rowOf = (root, code) => root.querySelectorAll('.b-person').find(one => one.getAttribute('aria-label') === code)
const canSend = node => node.querySelectorAll('button').some(one => /^Send/.test(one.textContent))
const messages = () => desk.sent.filter(one => one.name === 'POST /offer/messages').map(one => one.body)

test('the message by itself is off, has its own switch, and does not touch the offer', async () => {
  two()
  const root = await open()
  const box = () => fieldOf(root, 'Automatic message').querySelector('input').checked
  assert.equal(box(), false)
  await turn(root, 'Automatic message', true)
  assert.match(dialogNow().textContent, /people who said yes to messages about offers get one without you\./)
  await press(dialogNow(), 'Cancel')
  assert.deepEqual([box(), desk.sent.length], [false, 0])
  await turn(root, 'Automatic message', true)
  await press(dialogNow(), 'Switch on')
  assert.deepEqual(desk.sent, [{ name: 'PUT /offer', body: { updated: 7, messages: true } }])
  assert.deepEqual([box(), isOn(root)], [true, false])
  desk.lose = true
  await turn(root, 'Automatic message', false)
  await press(dialogNow(), 'Switch off')
  assert.match(root.textContent, /Automatic message is off now\./)
  assert.equal(box(), false)
})

test('each person says why there is a button or not', async () => {
  const due = new Date(2027, 0, 11, 10, 0).getTime()
  desk.people = { problem: null, more: true, others: 3, people: [person('P1', 'ready'), person('P2', 'night', { due }), person('P3', 'waiting', { almost: null, until: due, due }), person('P4', 'sent'), person('P5', 'opened'),
    person('P6', 'failed'), person('P7', 'week'), person('P8', 'tired'), person('P9', 'ends'), person('P10', 'brand-new')] }
  const root = await open()
  assert.match(rowOf(root, 'P1').textContent, /P1 1,050 credits, almost bought 2 days agoCan get a message now\.Send/)
  assert.match(rowOf(root, 'P2').textContent, /It is night there\. It would go out 11 Jan 2027, 10:00\.Send/)
  assert.match(rowOf(root, 'P3').textContent, /offer until 11 Jan 2027, 10:00Goes out 11 Jan 2027, 10:00\./)
  assert.match(rowOf(root, 'P7').textContent, /Has another message in this week\./)
  assert.match(rowOf(root, 'P10').textContent, /brand-new\./)
  assert.deepEqual(root.querySelectorAll('.b-person').filter(canSend).map(one => one.getAttribute('aria-label')), ['P1', 'P2'])
  assert.match(root.textContent, /Not everybody stands here\. After you have sent these, look again for the next ones\.3 more people almost bought something, but did not say yes/)
  assert.doesNotMatch(root.textContent, /null|undefined|NaN/)
})

test('to one person, after a question', async () => {
  desk.people.people = [person('P1', 'ready'), person('P2', 'ready')]
  const root = await open()
  await press(rowOf(root, 'P1'), 'Send')
  assert.match(dialogNow().textContent, /Send the message to P1\?It cannot be taken back, and there is only one for each offer\./)
  await press(dialogNow(), 'Cancel')
  assert.deepEqual(messages(), [])
  await press(rowOf(root, 'P1'), 'Send')
  await press(dialogNow(), 'Send')
  assert.deepEqual(messages(), [{ codes: ['P1'] }])
  assert.match(rowOf(root, 'P1').textContent, /Goes out now\./)
  assert.equal(canSend(rowOf(root, 'P1')), false)
  assert.equal(canSend(rowOf(root, 'P2')), true)
})

test('to all who can get it, and it says who could not any more', async () => {
  desk.people.people = [person('P1', 'ready'), person('P2', 'night', { due: Date.now() + 3600e3 }), person('P3', 'week'), person('P4', 'ready')]
  const root = await open()
  await press(root, 'Send to all 3')
  assert.match(dialogNow().textContent, /Send the message to 3 people\?.*For 1 of them it is night, so theirs goes out in the morning\./)
  desk.people = { ...desk.people, people: desk.people.people.map(one => (one.code === 'P4' ? { ...one, state: 'week' } : one)) }
  await press(dialogNow(), 'Send')
  assert.deepEqual(messages(), [{ codes: ['P1', 'P2', 'P4'] }])
  assert.match(root.textContent, /1 person could not get it any more\. See below why\./)
  assert.equal(root.querySelectorAll('.b-person').filter(canSend).length, 0)
})

test('a lost answer: the list shows who has it, and nothing is sent again', async () => {
  desk.people.people = [person('P1', 'ready')]
  const root = await open()
  desk.lose = true
  await press(rowOf(root, 'P1'), 'Send')
  await press(dialogNow(), 'Send')
  await settle()
  assert.match(root.textContent, /The list below shows who has it\./)
  assert.match(rowOf(root, 'P1').textContent, /Goes out now\./)
  assert.equal(messages().length, 1)
})

test('while the offer is off nobody is promised a lower price', async () => {
  desk.people = { problem: 'off', more: false, others: 2, people: [] }
  const root = await open()
  assert.match(root.textContent, /2 more people almost bought something, but did not say yes to messages about offers\./)
  assert.doesNotMatch(root.textContent, /see the lower price/)
})

test('after a new price is saved the list is read again', async () => {
  two()
  const root = await open()
  desk.people.people = [person('P1', 'ready')]
  type(root, PRICE, '4.79')
  await press(root, 'Save')
  await settle()
  assert.equal(canSend(rowOf(root, 'P1')), true)
})

test('no buttons while nobody can get one, and the rest of the page works without the list', async () => {
  desk.people = { problem: 'off', more: false, others: 0, people: [person('P1', 'ready')] }
  let root = await open()
  assert.match(root.textContent, /The special offer is off, so nobody can get a message\./)
  assert.equal(canSend(root), false)
  desk.people.problem = 'push'
  await press(root, 'Look again')
  assert.match(root.textContent, /Messages to phones are not set up on the server/)
  desk.fails = (method, path) => path === '/offer/people'
  root = await open()
  assert.match(root.textContent, /The people could not be loaded\./)
  assert.equal(valueOf(root, 'Lasts'), '48')
  desk.fails = null
  await press(root, 'Try again')
  assert.ok(rowOf(root, 'P1'))
})
