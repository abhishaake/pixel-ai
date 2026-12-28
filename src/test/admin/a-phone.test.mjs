import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { all, press, texts } from './a-dom.mjs'
import { averageColour, effectPhone, findEffects, fromDrafts, fromPreview, homePhone, look, visible } from '../../main/resources/static/admin/js/phone.js'

const media = (id, more = {}) => ({ id, key: `media/${id}-0011223344556677.webp`, type: 'image/webp', width: 450, height: 800, blur: 'cFHLYf?cXVMtxuE2EMjYw]9$%L-no~%MD%', focus: 22, ...more })
const effect = (id, title, more = {}) => ({
  id, ready: true, order: 10, title, line: title + ' line', group: 'Family', kind: 'video', credits: 240, seconds: 5, sound: 'sound', adultsOnly: false, sameFrame: false, free: false, search: [],
  form: [{ type: 'photo', v: 1, key: 'photo', label: 'Your photo', hint: '1 photo with a clear face', subject: 'person', frame: 'face', options: null, max: null }],
  recipe: { steps: [{ model: 'secret-model', prompt: 'SECRET' }] }, testedRecipe: 'SECRET', ...more
})

function drafts () {
  const effects = {
    hug: effect('hug', 'Family Hug'), late: effect('late', 'Late One', { order: 5 }), dance: effect('dance', 'Happy Dance', { group: 'Dance' }),
    card: effect('card', 'Valentine Card', { ready: false, kind: 'image', seconds: null, sound: null, free: true, sameFrame: true }), empty: effect('empty', '', { ready: false }),
    sizes: effect('sizes', 'Two Sizes', {
      order: 30, form: [{ type: 'quality', v: 1, key: 'size', label: 'Quality', options: [{ id: 'small', label: 'Small', credits: 140, picture: null }, { id: 'standard', label: 'Standard', credits: 240, picture: null }] },
        { type: 'styles', v: 1, key: 'style', label: 'Style', options: [{ id: 'oil', label: 'Oil', picture: 'pic/oil' }, { id: 'ink', label: 'Ink', picture: 'pic/gone' }] },
        { type: 'words', v: 1, key: 'name', label: 'A name', hint: 'Anna', max: 20 }]
    })
  }
  return {
    effects,
    models: { turbo: { id: 'turbo', name: 'Turbo', shown: true, endpoint: 'secret', textEndpoint: null, photoField: 'image_url', maxPhotos: null, order: 1, shapes: [{ id: 'tall', label: 'Tall', settings: { secret: 1 } }], tiers: [{ id: 'a', label: 'A', credits: 200, costMicros: 230000 }, { id: 'b', label: 'B', credits: null }] }, inside: { id: 'inside', shown: false } },
    home: {
      id: 'home', groups: ['Dance', 'Family', 'Nothing'], searches: ['hug'], sections: [
        { id: 'hero', type: 'hero', v: 1, data: { items: ['hug', 'card'] }, show: null }, { id: 'groups', type: 'chips', v: 1, data: {} },
        { id: 'row-family', type: 'row', v: 1, data: { title: 'Family', card: 'tall', items: ['hug', 'late', 'gone'], seeAll: 'Family' }, show: { from: null, to: null, who: ['new'], minApp: null } },
        { id: 'offer', type: 'credits', v: 1, data: { title: 'Videos from {price}' } }, { id: 'future', type: 'globe', v: 1, data: {} },
        { id: 'sale', type: 'banner', v: 1, data: { title: 'Look', picture: 'pic/oil', button: 'Open it', link: 'group:Family' }, show: { from: '2027-01-01T00:00', to: '2027-01-02T00:00' } },
        { id: 'dead', type: 'banner', v: 1, data: { title: 'Dead', picture: 'pic/oil', button: 'Open', link: 'effect:gone' } }]
    },
    campaigns: {
      valentine: { id: 'valentine', ready: false, name: 'Valentine', from: '2027-02-07T00:00', to: '2027-02-15T00:00', after: 'hero', sections: [{ id: 'valentine-row', type: 'row', v: 1, data: { title: 'Valentine', card: 'normal', items: ['card', 'hug'] } }], look: { background: '#2a0a1c', accent: '#ff7a9a', second: '#ffd3a8', header: 'pic/oil', animation: 'hearts' } }
    },
    store: { id: 'store', title: 'Get credits', packs: [{ productId: 'p', credits: 285, usdCents: 199, badge: null, line: '1 video' }], links: { terms: 'https://a', help: null, app: 'https://b' }, ads: { home: true, afterResult: false } },
    media: Object.fromEntries([...['hug', 'late', 'dance', 'card'].map(id => media(`fx/${id}/poster`)), media('fx/hug/loop', { type: 'video/mp4' }), media('fx/card/before'), media('pic/oil', { width: 900, height: 600 })].map(one => [one.id, one]))
  }
}

test('files from the drafts have the shape of ContentBuilder', () => {
  const files = fromDrafts(drafts())
  assert.deepEqual(Object.keys(files.catalog.effects), ['dance', 'late', 'card', 'hug', 'sizes'])
  assert.deepEqual(files.catalog.effects.hug, {
    v: 1, title: 'Family Hug', line: 'Family Hug line', group: 'Family', kind: 'video', credits: 240, seconds: 5, sound: 'sound',
    media: { poster: 'media/fx/hug/poster-0011223344556677.webp', blur: 'cFHLYf?cXVMtxuE2EMjYw]9$%L-no~%MD%', ratio: .563, focus: 22, loop: 'media/fx/hug/loop-0011223344556677.webp' },
    form: [{ type: 'photo', v: 1, key: 'photo', label: 'Your photo', hint: '1 photo with a clear face', subject: 'person', frame: 'face' }]
  })
  assert.equal(files.catalog.effects.card.unready, true)
  assert.equal(files.catalog.effects.card.media.same, true)
  assert.equal(files.catalog.effects.sizes.from, 140)
  assert.deepEqual(files.catalog.effects.sizes.form[1].options[0].picture, { url: 'media/pic/oil-0011223344556677.webp', blur: 'cFHLYf?cXVMtxuE2EMjYw]9$%L-no~%MD%', ratio: 1.5, focus: 22 })
  assert.deepEqual(files.store, {
    contract: 1, locale: 'en', title: 'Get credits', packs: [{ productId: 'p', credits: 285, line: '1 video' }], links: { terms: 'https://a', app: 'https://b' }, ads: { home: true, afterResult: false },
    models: [{ id: 'turbo', name: 'Turbo', photo: 'required', maxPhotos: 1, shapes: [{ id: 'tall', label: 'Tall' }], tiers: [{ id: 'a', label: 'A', credits: 200 }] }]
  })
  assert.doesNotMatch(JSON.stringify(files), /SECRET|secret/)
  assert.deepEqual(files.home.looks, [])
})

test('a festival that is not ready is there only when it is asked for', () => {
  const content = drafts()
  assert.ok(!fromDrafts(content).home.sections.some(section => section.id === 'valentine-row'))
  const { home } = fromDrafts(content, { also: ['valentine'] })
  assert.deepEqual(home.sections.slice(0, 3).map(section => section.id), ['hero', 'valentine-row', 'groups'])
  assert.deepEqual(home.sections[1].show, { from: '2027-02-07T00:00', to: '2027-02-15T00:00' })
  assert.equal(home.looks[0].header.ratio, 1.5)
  content.campaigns.valentine.after = 'gone'
  assert.equal(fromDrafts(content, { also: ['valentine'] }).home.sections.at(-1).id, 'valentine-row')
})

test('a festival that is over is left out', () => {
  const content = drafts()
  Object.assign(content.campaigns.valentine, { ready: true, from: '2020-02-07T00:00', to: '2020-02-15T00:00' })
  assert.deepEqual(fromDrafts(content).home.looks, [])
})

test('nothing stops the files', () => {
  for (const content of [null, {}, { home: null, store: null, effects: { a: { id: 'a', title: 'A', form: null, search: null } } }, { campaigns: { x: { id: 'x', ready: true } } }]) {
    const files = fromDrafts(content, { also: ['x'] })
    assert.ok(files.home && files.catalog && files.store)
    assert.ok(homePhone({ files }).textContent)
  }
})

test('files from the preview', () => {
  assert.equal(fromPreview({ files: {} }), null)
  assert.equal(fromPreview(null), null)
  assert.deepEqual(fromPreview({ files: { home: '{"a":1}', catalog: '{}', store: '{}' } }), { home: { a: 1 }, catalog: {}, store: {} })
})

test('what is shown when, and to whom', () => {
  const files = fromDrafts(drafts(), { also: ['valentine'] })
  const ids = (at, who) => visible(files, at, who).map(section => section.id)
  assert.deepEqual(ids('2027-02-08T09:00', 'new'), ['hero', 'valentine-row', 'groups', 'row-family', 'offer'])
  assert.deepEqual(ids('2027-02-08T09:00', 'paid'), ['hero', 'valentine-row', 'groups', 'offer'])
  assert.ok(ids('2027-01-01T00:00', 'paid').includes('sale'))
  assert.ok(!ids('2027-01-02T00:00', 'paid').includes('sale'))
  assert.equal(look(files, '2027-02-06T23:59'), null)
  assert.equal(look(files, '2027-02-07T00:00').id, 'valentine')
  assert.equal(look(files, '2027-02-14T23:59').id, 'valentine')
  assert.equal(look(files, '2027-02-15T00:00'), null)
  files.home.looks[0].accent = '#ff'
  assert.equal(look(files, '2027-02-08T00:00'), null)
  files.home.sections[0].show = { minApp: '8.0.1' }
  assert.ok(!ids('2027-02-08T09:00', 'new').includes('hero'))
})

// The same cases as search_test.dart of the app
const filesOf = effects => ({ catalog: { effects: Object.fromEntries(Object.entries(effects).map(([title, search]) => [title, { title, line: '', group: '', kind: 'image', search }])) } })
const find = (effects, text) => findEffects(filesOf(effects), text)

test('search', () => {
  const birthday = { 'Birthday Wish': ['cake'], 'Family Portrait': [], 'New Hair Colour': [], 'Instant Film': ['polaroid'] }
  assert.deepEqual(find(birthday, 'birthday'), ['Birthday Wish'])
  assert.deepEqual(find(birthday, 'polaroid'), ['Instant Film'])
  assert.deepEqual(find(birthday, '  BIRTHDAY, wish! '), ['Birthday Wish'])
  assert.deepEqual(find(birthday, 'birt'), ['Birthday Wish'])
  assert.deepEqual(find(birthday, 'family portrait'), ['Family Portrait'])
  assert.deepEqual(find(birthday, 'hair col'), ['New Hair Colour'])
  for (const text of ['birthdey', 'birtday', 'birthhday', 'brithday']) assert.deepEqual(find(birthday, text), ['Birthday Wish'], text)
  for (const text of ['brthdey', 'dxg', 'spreadsheet', '', '  ?! ']) assert.deepEqual(find(birthday, text), [], text)
  for (const text of ['color', 'colour']) assert.equal(find({ 'Color Splash': [], 'Colour Pop': [] }, text).length, 2)
  assert.deepEqual(find({ Cake: [], Lake: [] }, 'cake'), ['Cake'])
  assert.deepEqual(find({ Catwalk: [], 'Cat Friend': [] }, 'cat'), ['Cat Friend', 'Catwalk'])
  assert.deepEqual(find({ Catwalk: [], 'Pet Dance': ['cat'] }, 'cat'), ['Pet Dance', 'Catwalk'])
  assert.deepEqual(find({ 'Pet Dance': ['cat'], 'Cat Friend': [] }, 'cat'), ['Cat Friend', 'Pet Dance'])
  assert.equal(find({ Anything: [] }, 'picture').length, 1)
  assert.equal(find({ Anything: [] }, 'constructor').length, 0)
})

test('Home is drawn in order, and a click tells the section', () => {
  let clicked = null
  const phone = homePhone({ files: fromDrafts(drafts(), { also: ['valentine'] }), at: '2027-02-08T09:00', who: 'new', onSection: id => { clicked = id } })
  assert.deepEqual(all(phone, '.p-section').map(one => one.dataset.id), ['hero', 'valentine-row', 'groups', 'row-family', 'offer'])
  assert.deepEqual(texts(phone, '.p-chips span'), ['All', 'Dance', 'Family'])
  assert.match(phone.textContent, /Videos from your price/)
  assert.match(phone.textContent, /Close to the app, not exact\. 1 section is not shown/)
  assert.deepEqual(texts(phone, '.p-card.is-tall .p-card-words b'), ['Family Hug', 'Late One'])
  assert.deepEqual(texts(phone, '.p-card.is-normal .p-price'), ['Free, just one', '240 credits'])
  assert.equal(phone.querySelector('.p-screen').style['--p-back'], '#2a0a1c')
  all(phone, '.p-card')[0].click()
  assert.equal(clicked, 'valentine-row')
  clicked = null
  press(phone, 'Show Valentine Card')
  assert.equal(clicked, null)
  assert.equal(texts(phone, '.p-hero-words > b')[0], 'Valentine Card')
})

test('Home is drawn again without touching what is the same', () => {
  const content = drafts()
  const phone = homePhone({ files: fromDrafts(content), at: '2027-02-08T09:00', who: 'new' })
  const page = phone.querySelector('.p-page')
  const [first, chips, row] = all(phone, '.p-section')
  page.scrollTop = 300
  row.querySelector('.p-slides').scrollLeft = 90
  phone.mark('row-family')
  assert.ok(row.classList.contains('is-marked'))
  page.scrollTop = 300
  content.home.sections[2].data.title = 'All of us'
  phone.set({ files: fromDrafts(content) })
  const [firstNow, chipsNow, rowNow] = all(phone, '.p-section')
  assert.equal(firstNow, first)
  assert.equal(chipsNow, chips)
  assert.notEqual(rowNow, row)
  assert.match(rowNow.textContent, /All of us/)
  assert.equal(rowNow.querySelector('.p-slides').scrollLeft, 90)
  assert.ok(rowNow.classList.contains('is-marked'))
  assert.equal(page.scrollTop, 300)
  phone.set({ off: ['hug', 'late'] })
  assert.ok(!all(phone, '.p-section').some(one => one.dataset.id === 'row-family'))
  phone.set({ who: 'paid', off: [] })
  assert.equal(phone.querySelector('.p-ad'), null)
})

test('two sections with the same id are both drawn', () => {
  const content = drafts()
  content.home.sections = [1, 2].map(i => ({ id: 'same', type: 'heading', v: 1, data: { title: `Number ${i}` } }))
  const phone = homePhone({ files: fromDrafts(content) })
  phone.set({ who: 'paid' })
  assert.deepEqual(texts(phone, '.p-row-title b'), ['Number 1', 'Number 2'])
})

test('every kind of section can be drawn, also when it is hardly begun', () => {
  const content = drafts()
  const types = ['hero', 'chips', 'row', 'grid', 'banner', 'spotlight', 'compare', 'collection', 'latest', 'credits', 'notice', 'heading']
  content.home.sections = types.map(type => ({ id: type, type, v: 1, data: {} }))
  for (const who of ['new', 'unpaid', 'paid']) assert.ok(homePhone({ files: fromDrafts(content), who }))
  const data = { title: '<img src=x onerror=alert(1)>', line: 'Line', items: ['hug', 'late'], effect: 'card', picture: 'pic/oil', button: 'A rather long button', link: 'page:credits', text: 'Text', tone: 'warning' }
  content.home.sections = types.map(type => ({ id: type, type, v: 1, data }))
  const phone = homePhone({ files: fromDrafts(content), who: 'unpaid' })
  assert.deepEqual(all(phone, '.p-section').map(one => one.dataset.id), types)
  assert.match(phone.textContent, /<img src=x onerror=alert\(1\)>/)
  assert.equal(all(phone, 'img').filter(one => one.src === 'x').length, 0)
})

test('the page of an effect', () => {
  const files = fromDrafts(drafts())
  const phone = effectPhone({ files, id: 'hug' })
  assert.match(phone.textContent, /Family Hug.*5 sec.*With sound.*240 credits/s)
  assert.equal(phone.querySelector('.p-foot').textContent, 'Add your photo')
  assert.deepEqual(texts(phone, '.p-more > div > span'), ['Family Hug', 'Late One', 'Valentine Card', 'Two Sizes'])
  phone.set({ files, id: 'card' })
  assert.match(phone.textContent, /Free, then 240 credits/)
  phone.set({ who: 'paid' })
  assert.doesNotMatch(phone.textContent, /Free, then/)
  phone.set({ id: 'gone' })
  assert.match(phone.textContent, /Write a name/)
})

test('choosing in the form changes the price', () => {
  const content = drafts()
  content.effects.sizes.form[2].optional = true
  const phone = effectPhone({ files: fromDrafts(content), id: 'sizes', who: 'paid' })
  assert.equal(phone.querySelector('.p-foot').textContent, 'Create video, 240 credits')
  press(phone, 'Small, 140')
  assert.equal(phone.querySelector('.p-foot').textContent, 'Create video, 140 credits')
  assert.match(phone.querySelector('.p-facts').textContent, /140 credits/)
  content.effects.sizes.form[2].optional = null
  phone.set({ files: fromDrafts(content) })
  assert.equal(phone.querySelector('.p-foot').textContent, 'First write: A name')
})

test('a form with something unknown can still be drawn', () => {
  const content = drafts()
  content.effects.hug.form.push({ type: 'clip', v: 1, key: 'clip', label: 'Your clip', somethingNew: 5 }, { type: 'choice', v: 1, key: 'a', label: 'A', options: null }, { type: 'choice', v: 2, key: 'b', label: 'B', options: [{ id: 'x' }] })
  assert.ok(effectPhone({ files: fromDrafts(content), id: 'hug' }).textContent)
})

test('the average colour', () => {
  assert.equal(averageColour(null), '#1a1526')
  assert.equal(averageColour('c<<<<<<'), '#1a1526')
  assert.match(averageColour('cFHLYf?cXVMtxuE2EMjYw]9$%L-no~%MD%'), /^#[0-9a-f]{6}$/)
})

test('seasons, lengths, countries and stills have the shape of ContentBuilder', () => {
  const content = drafts()
  content.home.seasons = [{ id: 'love', name: 'Love', windows: [{ from: '2027-02-01T00:00', to: '2027-02-15T00:00', countries: null }, { from: '2027-01-20T00:00', to: '2027-02-01T00:00', countries: ['GB'] }] }]
  Object.assign(content.effects.card, { season: 'love', still: true, checks: ['one-face'] })
  content.effects.hug.season = 'gone'
  content.effects.sizes.form[0].options.forEach((option, i) => { option.seconds = [5, 10][i] })
  content.effects.sizes.form.push({ type: 'switch', v: 1, key: 'agreed', label: 'Agreed', optional: false })
  Object.assign(content.campaigns.valentine, { notIn: ['GB'] })
  content.campaigns.valentine.sections.push({ id: 'valentine-us', type: 'heading', v: 1, data: { title: 'US' }, show: { countries: ['US'], notIn: null } })
  const { home, catalog } = fromDrafts(content, { also: ['valentine'] })
  assert.deepEqual(Object.keys(catalog.effects.card).slice(-5), ['still', 'season', 'media', 'form', 'unready'])
  assert.deepEqual(catalog.effects.card.season, [{ from: '2027-02-01T00:00', to: '2027-02-15T00:00' }, { from: '2027-01-20T00:00', to: '2027-02-01T00:00', countries: ['GB'] }])
  assert.ok(!('season' in catalog.effects.hug) && !('still' in catalog.effects.hug))
  assert.deepEqual(catalog.effects.sizes.form[0].options[1], { id: 'standard', label: 'Standard', credits: 240, seconds: 10 })
  assert.equal(catalog.effects.sizes.form.at(-1).optional, false)
  assert.doesNotMatch(JSON.stringify(catalog), /one-face/)
  assert.deepEqual(home.looks[0].notIn, ['GB'])
  assert.deepEqual(home.sections.filter(section => section.id.startsWith('valentine')).map(({ show }) => [show.countries, show.notIn]), [[undefined, ['GB']], [['US'], undefined]])
})

test('a phone sees what is for its country, and effects that are in season', () => {
  const content = drafts()
  content.home.seasons = [{ id: 'love', name: 'Love', windows: [{ from: '2027-02-01T00:00', to: '2027-02-15T00:00' }, { from: '2027-01-20T00:00', to: '2027-02-01T00:00', countries: ['GB'] }] }]
  Object.assign(content.effects.dance, { season: 'love' })
  content.campaigns.valentine.notIn = ['GB']
  content.home.sections.push({ id: 'us', type: 'heading', v: 1, data: { title: 'US' }, show: { countries: ['US'] } }, { id: 'dances', type: 'row', v: 1, data: { title: 'Dances', items: ['dance'] } })
  const files = fromDrafts(content, { also: ['valentine'] })
  const has = (id, at, country) => visible(files, at, 'new', country).some(section => section.id === id)
  assert.deepEqual([undefined, null, 'US', 'GB'].map(country => has('valentine-row', '2027-02-08T09:00', country)), [true, true, true, false])
  assert.deepEqual([undefined, 'US', 'GB'].map(country => has('us', '2027-02-08T09:00', country)), [false, true, false])
  assert.equal(look(files, '2027-02-08T09:00', 'GB'), null)
  assert.equal(look(files, '2027-02-08T09:00').id, 'valentine')
  // The first minute counts, the last does not. Britain has dates of its own, so the others are not for it
  assert.deepEqual(['2027-01-31T23:59', '2027-02-01T00:00', '2027-02-14T23:59', '2027-02-15T00:00'].map(at => has('dances', at, 'US')), [false, true, true, false])
  assert.deepEqual(['2027-01-19T23:59', '2027-01-20T00:00', '2027-02-08T09:00'].map(at => has('dances', at, 'GB')), [false, true, false])
  const groups = country => texts(homePhone({ files, at: '2027-02-08T09:00', country }), '.p-chips span')
  assert.deepEqual([groups('US'), groups('GB')], [['All', 'Dance', 'Family'], ['All', 'Family']])
  // Its own page can be opened at any time
  assert.match(effectPhone({ files, id: 'dance' }).textContent, /Happy Dance/)
})

test('a clip, a switch that must be on and lengths on the page of an effect', () => {
  const content = drafts()
  const { hug, sizes } = content.effects
  const button = phone => phone.querySelector('.p-foot').textContent
  hug.form.push({ type: 'clip', v: 1, key: 'clip', label: 'Your dance clip', subject: 'person', frame: 'full', max: 10 }, { type: 'switch', v: 1, key: 'agreed', label: 'This person agreed', optional: false })
  const phone = effectPhone({ files: fromDrafts(content), id: 'hug' })
  assert.equal(button(phone), 'Add your photo and video')
  assert.match(phone.textContent, /Your dance clipAdd a video/)
  hug.form.shift()
  phone.set({ files: fromDrafts(content) })
  assert.equal(button(phone), 'Add your video')
  hug.form.shift()
  phone.set({ files: fromDrafts(content) })
  assert.equal(button(phone), 'Please confirm first')
  hug.form[0].optional = null
  phone.set({ files: fromDrafts(content) })
  assert.equal(button(phone), 'Create video, 240 credits')
  sizes.form = [sizes.form[0]]
  sizes.form[0].options.forEach((option, i) => { option.seconds = [10, 5][i] })
  phone.set({ files: fromDrafts(content), id: 'sizes' })
  assert.match(phone.querySelector('.p-facts').textContent, /^5 sec/)
  press(phone, 'Small, 140')
  assert.match(phone.querySelector('.p-facts').textContent, /^10 sec/)
})

test('the search finds what the app and the server find', () => {
  const { sets, cases } = JSON.parse(readFileSync(new URL('../resources/content/search-cases.json', import.meta.url), 'utf8'))
  assert.ok(cases.length > 80)
  for (const { set, text, found } of cases) assert.deepEqual(findEffects({ catalog: { effects: sets[set] } }, text), found, `${set}: ${text}`)
})

test('the phone goes to the marked section as soon as it is there', () => {
  const content = drafts(), [first, ...others] = content.home.sections
  const phone = homePhone({ files: fromDrafts({ ...content, home: { ...content.home, sections: others } }), at: '2027-02-08T09:00' })
  const page = phone.querySelector('.p-page'), went = []
  page.scrollTo = ({ top }) => went.push(top)
  phone.mark(first.id)
  assert.equal(went.length, 0)
  phone.set({ files: fromDrafts(content) })
  assert.equal(went.length, 1)
  phone.set({ files: fromDrafts(content), who: 'paid' })
  assert.equal(went.length, 1, 'but it does not move while somebody goes on writing')
})

test('the size of the phone is not changed while the browser measures', () => {
  const before = globalThis.ResizeObserver, later = []
  let measured = null
  globalThis.ResizeObserver = class { constructor (fn) { measured = fn } observe () {} }
  globalThis.requestAnimationFrame = fn => later.push(fn)
  try {
    const box = homePhone({ files: fromDrafts(drafts()) }), phone = box.querySelector('.p-phone')
    const size = phone.style['--p-scale']
    box.clientWidth = 218
    measured()
    assert.equal(phone.style['--p-scale'], size)
    later.forEach(fn => fn())
    assert.notEqual(phone.style['--p-scale'], size)
  } finally {
    globalThis.ResizeObserver = before
    delete globalThis.requestAnimationFrame
  }
})
