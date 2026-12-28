// The credits page and the AI models.
import test, { beforeEach } from 'node:test'
import assert from 'node:assert/strict'
import { CONTENT, buttonOf, dialogNow, fieldOf, newRoot, press, problemOf, server, settle, startServer, turn, type } from './b-page.mjs'

const { drafts } = await import('../../main/resources/static/admin/js/api.js')
const prices = await import('../../main/resources/static/admin/js/prices.js')

let close = null
beforeEach(async () => {
  close?.()
  await drafts.flush()
  startServer()
  await drafts.load(true)
  location.hash = ''
})

async function open (...path) {
  const root = newRoot()
  close = await prices.open(root, path)
  await settle()
  return root
}
async function saved (part) {
  await drafts.flush()
  const body = server.saved.at(-1)
  return Array.isArray(body[part]) ? body[part][0] : body[part]
}
const packs = root => root.querySelectorAll('.b-pack')
const overview = (hug, dance) => ({ effects: { 'family-hug': { prices: [{ option: null, percent: 80 }, { option: 'long', percent: hug }] }, 'pet-dance': { prices: [{ option: null, percent: dance }] }, 'not-done': { prices: [] } }, models: {} })

test('effects that leave too little, the worst first, with what it was', () => {
  assert.deepEqual(prices.tooLittle(overview(55, 40), overview(63, 40), 60), [{ id: 'pet-dance', now: 40, before: 40 }, { id: 'family-hug', now: 55, before: 63 }])
  assert.deepEqual(prices.tooLittle(overview(60, 90), {}, 60), [])
  assert.deepEqual(prices.tooLittle({}, {}, 60), [])
})

test('names of packs, and the credits of a new one', () => {
  assert.equal(prices.packProblem('pixel_v8.credits_10', []), null)
  assert.ok(prices.packProblem('pixel credits', []))
  assert.ok(prices.packProblem('a', [{ productId: 'a' }]))
  assert.equal(prices.newPack('pixel_v8_credits_600', {}).credits, 600)
  assert.equal(prices.newPack('pixel_v8_credits_600', { pixel_v8_credits_600: 500 }).credits, 500, 'what was for sale counts more')
  assert.equal(prices.newPack('starter', {}).credits, 0)
})

test('packs in a new order lose nothing', () => {
  const a = { productId: 'a', credits: 1 }, b = { productId: 'b', credits: 2 }, twice = { productId: 'a', credits: 3 }
  assert.deepEqual(prices.inNewOrder([a, b], [{ productId: 'b' }, { productId: 'a', credits: 0 }]), [b, a])
  assert.deepEqual(prices.inNewOrder([a, b, twice], [{ productId: 'b' }, { productId: 'a' }, { productId: 'a' }]), [b, a, twice])
})

test('the credits of a pack that was for sale are fixed', async () => {
  const [sold, fresh] = packs(await open())
  assert.equal(fieldOf(sold, 'Credits').querySelector('input').disabled, true)
  assert.equal(fieldOf(fresh, 'Credits').querySelector('input').disabled, false)
  type(sold, 'Price in App Store Connect', '2.99')
  type(fresh, 'Credits', '1100')
  const store = await saved('store')
  assert.deepEqual(store.packs[0], { ...CONTENT.store.packs[0], usdCents: 299 })
  assert.equal(store.packs[1].credits, 1100)
  assert.deepEqual(store.links, CONTENT.store.links)
  assert.match(sold.textContent, /285 credits for \$2\.99/)
})

test('wrong credits of a sold pack can be put right', async () => {
  drafts.change('store', null, store => { store.packs[0].credits = 300 })
  const [sold] = packs(await open())
  await press(sold, 'Use 285')
  assert.equal((await saved('store')).packs[0].credits, 285)
})

test('a half-written price is not saved', async () => {
  const [, fresh] = packs(await open())
  type(fresh, 'Price in App Store Connect', '6.')
  type(fresh, 'Price in App Store Connect', '')
  assert.equal(drafts.now().store.packs[1].usdCents, 600)
  assert.equal(problemOf(fresh, 'Price in App Store Connect'), 'Please write a number.')
})

test('a new pack, moved up, and removed', async () => {
  const root = await open()
  await press(root, 'New pack')
  assert.match(dialogNow().textContent, /First make it in App Store Connect/)
  type(dialogNow(), 'Product name', 'pixel_v8_credits_600')
  await press(dialogNow(), 'Add')
  assert.equal(packs(root).length, 3)
  assert.equal(packs(root)[2].open, true)
  await press(root, 'Move 600 credits up')
  assert.deepEqual((await saved('store')).packs.map(pack => pack.credits), [285, 600, 1050])
  await press(root, 'Remove 600 credits')
  await press(dialogNow(), 'Remove')
  assert.deepEqual((await saved('store')).packs.map(pack => pack.credits), [285, 1050])
})

test('problems of the credits page stand where they belong', async () => {
  server.problems = [
    { error: true, where: 'Pack pixel_v8_credits_1050', what: 'it is worse value than the smaller pixel_v8_credits_285' },
    { error: false, where: 'Links', what: 'the address of the page privacy is missing' }, { error: true, where: 'Links', what: 'the address of the page terms must begin with https:// and a name' },
    { error: true, where: 'Credits page', what: 'the title is missing' }, { error: true, where: 'Credits page', what: 'a pack is there twice' }]
  const root = await open()
  assert.match(packs(root)[1].textContent, /1 problem.*It is worse value/)
  assert.equal(problemOf(root, 'Privacy'), 'The address is missing')
  assert.equal(problemOf(root, 'Terms'), 'The address must begin with https:// and a name')
  assert.equal(problemOf(root, 'Title'), 'Write a title')
  // Publish only warns about an empty address, so it is not red here
  assert.ok(fieldOf(root, 'Privacy').classList.contains('is-warned'))
  assert.ok(!fieldOf(root, 'Privacy').classList.contains('has-problem'))
  assert.ok(fieldOf(root, 'Terms').classList.contains('has-problem') && !fieldOf(root, 'Terms').classList.contains('is-warned'))
  assert.match(root.textContent, /A pack is there twice/)
})

test('links and ads that were never there', async () => {
  const root = await open()
  type(root, 'Help', 'https://example.com/help')
  await turn(root, 'On Home', true)
  const store = await saved('store')
  assert.deepEqual(store.links, { terms: 'https://example.com/terms', help: 'https://example.com/help' })
  assert.deepEqual(store.ads, { home: true, afterResult: false })
})

test('the page of the app in the App Store', async () => {
  server.problems = [{ error: true, where: 'Links', what: 'the address of the page app must begin with https:// and a name' }]
  const root = await open()
  assert.equal(problemOf(root, 'The app in the App Store'), 'The address must begin with https:// and a name')
  assert.doesNotMatch(root.textContent, /More links/)
  type(root, 'The app in the App Store', ' https://apps.apple.com/app/id1 ')
  assert.deepEqual((await saved('store')).links, { ...CONTENT.store.links, app: 'https://apps.apple.com/app/id1' })
})

test('after a change of a pack the page shows which effects leave too little', async () => {
  server.overview = overview(63, 80)
  const root = await open()
  assert.equal(root.querySelectorAll('.b-low-line').length, 0)
  server.overview = overview(52, 80)
  type(packs(root)[1], 'Price in App Store Connect', '4.99')
  await drafts.flush()
  await settle()
  assert.match(root.textContent, /1 effect leaves us less than 60%/)
  assert.match(root.querySelector('.b-low-line').textContent, /Family Hug.*52% left.*was 63%/)
})

test('the list of models: shown, order and marks', async () => {
  server.overview = { effects: {}, models: { 'h3-max-turbo': { live: true, changed: true, off: true } } }
  const root = await open('models')
  assert.match(root.textContent, /H3 Max Turbo.*Switched off.*Changed.*Small 140 credits, Standard 200 credits/)
  assert.match(root.textContent, /SeedVR2.*Not ready.*Only for effects/)
  await turn(root, 'Shown', false)
  assert.equal((await saved('models')).shown, false)
  await press(root, 'Move SeedVR2 up')
  await drafts.flush()
  assert.deepEqual(prices.sortModels(drafts.now().models).map(model => [model.id, model.order]), [['seedvr-2', 10], ['h3-max-turbo', 20]])
})

test('a model: only what may be changed, and the rest stays', async () => {
  server.prices = [{ option: '480p', credits: 140, costMicros: 145000, percent: 65 }, { option: '768p', credits: 200, costMicros: 230000, percent: 58 }]
  server.problems = [{ error: true, where: 'Model h3-max-turbo, 768p', what: 'only 58% is left at 200 credits, the lowest is 60%' }, { error: true, where: 'Model h3-max-turbo', what: 'maxWords must be 100 to 4000' }]
  const root = await open('model', 'h3-max-turbo')
  const [, tier] = root.querySelectorAll('.b-tier')
  assert.match(problemOf(tier, 'Price'), /Only 58% is left/)
  assert.equal(problemOf(root, 'Longest idea'), 'The longest idea must be 100 to 4000')
  assert.match(root.textContent, /Standard200 credits\$0\.2358%, too little/)
  assert.match(root.textContent, /Address with a photoa\/b/)
  assert.throws(() => fieldOf(root, 'Address with a photo'))
  type(tier, 'What it costs us', '0.2505')
  type(tier, 'Price', '')
  const model = await saved('models')
  const old = CONTENT.models['h3-max-turbo']
  assert.deepEqual(model, { ...old, tiers: [old.tiers[0], { ...old.tiers[1], costMicros: 250500, credits: null }] })
  assert.match(root.textContent, /"somethingNew": 5/)
})

test('a model or tab that is not there', async () => {
  assert.match((await open('model', 'gone')).textContent, /not there any more/)
  assert.ok(buttonOf(await open('something'), 'New pack'))
})
