// Home and festivals as somebody uses them, with the real api.js and ui.js. The page and the server are small ones of our own.
import test, { beforeEach } from 'node:test'
import assert from 'node:assert/strict'
import { buttonOf, dialogNow, fieldOf, newRoot, press, problemOf, server, settle, startServer, turn, type } from './b-page.mjs'

const { seen } = await import('./b-phone.mjs')
const { drafts } = await import('../../main/resources/static/admin/js/api.js')
const home = await import('../../main/resources/static/admin/js/home.js')
const festivals = await import('../../main/resources/static/admin/js/festivals.js')

let close = null
beforeEach(async () => {
  close?.()
  await drafts.flush()
  startServer()
  await drafts.load(true)
  location.hash = ''
})

async function open (screen, ...path) {
  const root = newRoot()
  close = await screen.open(root, path)
  await settle()
  return root
}
/** The last record that was sent */
async function saved (part) {
  await drafts.flush()
  const body = server.saved.at(-1)
  return Array.isArray(body[part]) ? body[part][0] : body[part]
}

test('Home lists its sections, also one the page does not know', async () => {
  const root = await open(home)
  const titles = root.querySelectorAll('.b-part-title').map(node => node.textContent)
  assert.deepEqual(titles, ['Big picture at the top', 'Family', 'Carousel'])
  assert.match(root.textContent, /Not known here/)
})

test('moving a section keeps everything in the others', async () => {
  const root = await open(home)
  const before = structuredClone(drafts.now().home.sections)
  await press(root, 'Move Carousel up')
  const record = await saved('home')
  assert.deepEqual(record.sections, [before[0], before[2], before[1]])
  assert.equal(record.updated, 'one')
})

test('a change of one field leaves the rest of the record as it was', async () => {
  const root = await open(home, 'row-family')
  assert.equal(seen.marked, 'row-family')
  type(root, 'Title', 'Loved ones')
  const { sections } = await saved('home')
  assert.deepEqual(sections[1], { id: 'row-family', type: 'row', v: 1, data: { title: 'Loved ones', card: 'normal', items: ['family-hug', 'pet-dance'], seeAll: 'Family' }, show: null })
  assert.deepEqual(sections[2], { id: 'later', type: 'carousel', v: 2, data: { speed: 3 }, show: null })
})

test('a section the page does not know is shown, and has no fields', async () => {
  const root = await open(home, 'later')
  assert.match(root.textContent, /It is kept as it is/)
  assert.match(root.textContent, /"speed": 3/)
  assert.throws(() => fieldOf(root, 'Title'))
})

test('a section may have the id of a tab', async () => {
  drafts.change('home', null, record => { record.sections.push({ id: 'groups', type: 'chips', v: 1, data: null, show: null }) })
  const root = await open(home, 'groups')
  assert.match(root.textContent, /There is nothing to fill in/)
})

test('a kind that came with a new server can be added and edited', async () => {
  const root = await open(home)
  await press(root, 'Sparkle')
  assert.equal(location.hash, '#/home/sparkle')
  const page = await open(home, 'sparkle')
  type(page, 'Glow', 'much')
  assert.deepEqual((await saved('home')).sections.at(-1), { id: 'sparkle', type: 'sparkle', v: 1, data: { glow: 'much' }, show: null })
})

test('only some people, and then everybody again', async () => {
  const root = await open(home, 'row-family')
  const [, some] = fieldOf(root, 'Who sees it').querySelectorAll('input')
  some.dispatchEvent({ type: 'change' })
  assert.deepEqual((await saved('home')).sections[1].show, { from: null, to: null, who: ['new', 'unpaid', 'paid'], minApp: null })
  const [all] = fieldOf(root, 'Who sees it').querySelectorAll('input')
  all.dispatchEvent({ type: 'change' })
  assert.equal((await saved('home')).sections[1].show, null)
})

test('problems stand beside their field', async () => {
  server.problems = [{ error: true, where: 'Section row-family', what: 'title is missing' }, { error: true, where: 'Section row-family', what: 'the id is used twice' }, { error: true, where: 'Section hero', what: 'items is missing' }]
  const root = await open(home, 'row-family')
  assert.equal(problemOf(root, 'Title'), 'Title is missing')
  assert.match(root.textContent, /The id is used twice/)
  const list = await open(home)
  assert.equal(list.querySelectorAll('.b-mark').map(mark => mark.textContent).join('|'), '1 problem|2 problems|')
})

test('a group that is used cannot be removed, an empty one can', async () => {
  const root = await open(home, 'tab', 'groups')
  await press(root, 'Remove Family')
  assert.match(dialogNow().textContent, /still used.*Family Hug.*For two/)
  assert.deepEqual(dialogNow().querySelectorAll('button').map(one => one.textContent), ['OK'])
  await press(dialogNow(), 'OK')
  assert.deepEqual(drafts.now().home.groups, ['Dance', 'Family', 'Fun'])
  await press(root, 'Remove Fun')
  await press(dialogNow(), 'Remove')
  assert.deepEqual((await saved('home')).groups, ['Dance', 'Family'])
})

test('a new name of a group is saved everywhere at once', async () => {
  const root = await open(home, 'tab', 'groups')
  buttonOf(root.querySelectorAll('.sort-row')[1], 'Rename').click()
  type(dialogNow(), 'Name', 'dance')
  await press(dialogNow(), 'Save')
  assert.equal(problemOf(dialogNow(), 'Name'), 'There is a group with this name')
  type(dialogNow(), 'Name', 'Loved ones')
  await press(dialogNow(), 'Save')
  await drafts.flush()
  const [body] = server.saved
  assert.equal(server.saved.length, 1)
  assert.deepEqual(body.home.groups, ['Dance', 'Loved ones', 'Fun'])
  assert.deepEqual(body.effects.map(effect => [effect.id, effect.group]), [['family-hug', 'Loved ones']])
  assert.equal(body.campaigns[0].sections[0].data.link, 'group:Loved ones')
  assert.equal(body.campaigns[0].somethingNew, 5)
})

test('a suggested search that finds nothing is not taken', async () => {
  const root = await open(home, 'tab', 'searches')
  type(root, 'Try searching for', 'boat')
  await press(root, 'Add')
  assert.equal(problemOf(root, 'Try searching for'), 'The app finds nothing for this')
  assert.deepEqual(drafts.now().home.searches, ['family'])
  type(root, 'Try searching for', 'dance')
  await press(root, 'Add')
  assert.deepEqual((await saved('home')).searches, ['family', 'dance'])
})

test('a section of a festival is found from the address of a section', async () => {
  await open(home, 'valentine-2027-banner')
  assert.equal(location.hash, '#/festivals/valentine-2027/valentine-2027-banner')
})

test('a new festival starts as a draft, a week long', async () => {
  const root = await open(festivals)
  await press(root, 'New festival')
  type(dialogNow(), 'Name', 'Mother’s Day')
  await press(dialogNow(), 'Make it')
  const [body] = server.saved
  const [record] = body.campaigns
  assert.match(record.id, /^mothers-day-\d{4}$/)
  assert.equal(record.ready, false)
  assert.equal(record.after, 'hero')
  assert.equal(new Date(record.to) - new Date(record.from) > 0, true)
  assert.equal(location.hash, '#/festivals/' + record.id)
})

test('the phone shows a festival that is not ready, on a day of its own', async () => {
  const root = await open(festivals, 'valentine-2027')
  assert.deepEqual(seen.also, ['valentine-2027'])
  assert.equal(seen.state.at, '2027-02-08T12:00')
  assert.match(root.querySelector('.b-says').textContent, /with its colours/)
  const slide = root.querySelector('.b-slide')
  assert.equal(slide.max, 12, 'until two days after the end')
  slide.value = 11
  slide.dispatchEvent({ type: 'input' })
  assert.equal(seen.state.at, '2027-02-16T12:00')
  assert.match(root.querySelector('.b-says').textContent, /does not show/)
})

test('dates are written as they stand, and the page says how long it lasts', async () => {
  const root = await open(festivals, 'valentine-2027')
  assert.match(root.textContent, /Lasts 8 days.*On each phone, by its own clock/)
  type(root, 'Ends', '2027-02-08T18:00')
  assert.match(root.textContent, /Lasts 1 day and 18 hours/)
  const record = await saved('campaigns')
  assert.equal(record.to, '2027-02-08T18:00')
  assert.equal(record.somethingNew, 5)
  type(root, 'Ends', '2027-02-01T00:00')
  assert.match(root.textContent, /It must end after it starts/)
})

test('a colour that is hard to read says so beside itself only', async () => {
  server.problems = [{ error: true, where: 'Festival valentine-2027', what: 'white text is hard to read on #ffffff (1.0, needs 7)' }, { error: true, where: 'Festival valentine-2027', what: 'its look overlaps with easter' }]
  const root = await open(festivals, 'valentine-2027')
  type(fieldOf(root, 'Background').parentNode, 'Background', '#2a0a1c')
  const colour = fieldOf(root, 'Background').querySelectorAll('input')[1]
  colour.value = '#ffffff'
  colour.dispatchEvent({ type: 'input' })
  await drafts.flush()
  await settle()
  assert.match(problemOf(root, 'Background'), /Make it darker/)
  assert.doesNotMatch(root.textContent, /needs 7/)
  assert.match(root.textContent, /Its look overlaps with easter/)
})

test('hearts, and no colours of its own', async () => {
  const root = await open(festivals, 'valentine-2027')
  const [none] = fieldOf(root, 'What moves over it').querySelectorAll('input')
  none.dispatchEvent({ type: 'change' })
  assert.equal((await saved('campaigns')).look.animation, 'none')
  await turn(root, 'Own colours', false)
  assert.equal(drafts.now().campaigns['valentine-2027'].look.accent, '#ff7a9a', 'not before somebody is sure')
  await press(dialogNow(), 'Cancel')
  assert.equal(fieldOf(root, 'Own colours').querySelector('input').checked, true)
  await turn(root, 'Own colours', false)
  await press(dialogNow(), 'Take them away')
  assert.equal((await saved('campaigns')).look, null)
  await turn(root, 'Own colours', true)
  assert.equal((await saved('campaigns')).look.accent, '#ff7a9a', 'the colours from before come back')
})

test('the list names the last day on which a festival shows', async () => {
  const root = await open(festivals)
  assert.match(root.textContent, /Sun, 7 Feb 2027 to Sun, 14 Feb 2027/)
})

test('a wrong end is said once', async () => {
  server.problems = [{ error: true, where: 'Festival valentine-2027', what: 'it ends before it starts' }]
  const root = await open(festivals, 'valentine-2027')
  type(root, 'Ends', '2027-02-01T00:00')
  await drafts.flush()
  await settle()
  assert.match(root.textContent, /It must end after it starts/)
  assert.doesNotMatch(root.textContent, /It ends before it starts/)
})

test('the page says when the picture at the top is hardly seen', async () => {
  const root = await open(festivals, 'valentine-2027')
  assert.match(fieldOf(root, 'Picture at the top').textContent, /Home begins with the big picture/)
  drafts.change('home', null, record => { record.sections.shift() })
  assert.doesNotMatch(fieldOf(await open(festivals, 'valentine-2027'), 'Picture at the top').textContent, /Home begins with the big picture/)
})

test('who sees a section is said in short words', async () => {
  const says = async who => {
    drafts.change('home', null, record => { record.sections[1].show = { who } })
    return (await open(home)).querySelectorAll('.b-part')[1].querySelectorAll('.badge').map(one => one.textContent).join()
  }
  assert.equal(await says(['new', 'unpaid', 'paid']), '')
  assert.equal(await says(['new', 'unpaid']), 'Not for buyers')
  assert.equal(await says(['paid']), 'Only buyers')
  assert.equal(await says([]), 'Nobody sees it')
})

test('a festival with a problem does not become ready', async () => {
  server.problems = [{ error: true, where: 'Section valentine-2027-banner', what: 'button is missing' }]
  const root = await open(festivals, 'valentine-2027')
  await turn(root, 'Ready to publish', true)
  assert.match(problemOf(root, 'Ready to publish'), /First fix 1 problem/)
  assert.equal(drafts.now().campaigns['valentine-2027'].ready, false)
  server.problems = [{ error: false, where: 'Festival valentine-2027', what: 'it is over, so it is left out' }]
  await turn(root, 'Ready to publish', true)
  assert.equal((await saved('campaigns')).ready, true)
})

test('a row gets the name of the festival in front, and Home keeps its big picture', async () => {
  const root = await open(festivals, 'valentine-2027')
  assert.throws(() => buttonOf(root, 'Big picture at the top'))
  await press(root, 'Row of effects')
  assert.equal(location.hash, '#/festivals/valentine-2027/valentine-2027-row')
  const page = await open(festivals, 'valentine-2027', 'valentine-2027-row')
  type(page, 'Title', 'For your Valentine')
  const { sections } = await saved('campaigns')
  assert.deepEqual(sections[1], { id: 'valentine-2027-row', type: 'row', v: 1, data: { card: 'normal', items: [], title: 'For your Valentine' }, show: null })
})

test('a copy for next year, and removing a festival', async () => {
  const root = await open(festivals, 'valentine-2027')
  await press(root, 'Copy to next year')
  assert.equal(location.hash, '#/festivals/valentine-2028')
  assert.equal(server.saved.at(-1).campaigns[0].from, '2028-02-07T00:00')
  const page = await open(festivals, 'valentine-2028')
  await press(page, 'Remove')
  await press(dialogNow(), 'Remove')
  assert.deepEqual(server.removed, ['/content/drafts/campaigns/valentine-2028'])
  assert.equal(drafts.find('campaigns', 'valentine-2028'), null)
})

test('text from the database is only text', async () => {
  drafts.change('home', null, record => { record.sections[1].data.title = '<img src=x onerror=alert(1)>' })
  const root = await open(home)
  assert.equal(root.querySelectorAll('.b-part-title')[1].textContent, '<img src=x onerror=alert(1)>')
  assert.equal(root.querySelectorAll('img').length, 0)
})

test('while a check does not work, the page says so and goes on', async () => {
  const real = globalThis.fetch
  globalThis.fetch = (address, options) => (address.includes('/content/check') ? Promise.reject(new Error('gone')) : real(address, options))
  try {
    const root = await open(home, 'row-family')
    assert.match(root.textContent, /This could not be checked/)
    globalThis.fetch = real
    type(root, 'Title', 'Again')
    await drafts.flush()
    await settle()
    assert.doesNotMatch(root.textContent, /This could not be checked/)
  } finally {
    globalThis.fetch = real
  }
})

// ---- countries and seasons

const choose = async (root, label, at) => { fieldOf(root, label).querySelectorAll('input')[at].dispatchEvent({ type: 'change' }); await settle() }

test('a festival for some countries, and for all but some', async () => {
  const root = await open(festivals, 'valentine-2027')
  await choose(root, 'In which countries', 1)
  assert.deepEqual((await saved('campaigns')).countries, [])
  type(root, 'Countries', 'united kingdom')
  await press(root, 'Add')
  type(root, 'Countries', 'ie')
  await press(root, 'Add')
  let record = await saved('campaigns')
  assert.deepEqual([record.countries, record.notIn, record.somethingNew], [['GB', 'IE'], null, 5])
  assert.match(root.textContent, /United Kingdom \(GB\)/)
  type(root, 'Countries', 'UK')
  await press(root, 'Add')
  assert.equal(problemOf(root, 'Countries'), 'This word is there already.')
  type(root, 'Countries', 'Narnia')
  await press(root, 'Add')
  assert.match(problemOf(root, 'Countries'), /^There is no country “Narnia”\. Write its English name/)
  await choose(root, 'In which countries', 2)
  record = await saved('campaigns')
  assert.deepEqual([record.countries, record.notIn], [null, ['GB', 'IE']])
  await choose(root, 'In which countries', 0)
  record = await saved('campaigns')
  assert.deepEqual([record.countries, record.notIn], [null, null])
})

test('several countries at once, and one that was only typed', async () => {
  const root = await open(festivals, 'valentine-2027')
  await choose(root, 'In which countries', 1)
  type(root, 'Countries', 'UK, ie, Narnia')
  await press(root, 'Add')
  assert.deepEqual((await saved('campaigns')).countries, ['GB', 'IE'])
  const input = fieldOf(root, 'Countries').querySelector('input')
  assert.equal(input.value, 'Narnia', 'only what is wrong stays')
  type(root, 'Countries', 'France')
  input.dispatchEvent({ type: 'blur' })
  assert.deepEqual((await saved('campaigns')).countries, ['GB', 'IE', 'FR'], 'nobody pressed Add')
})

test('two seasons with one name', async () => {
  drafts.change('home', null, record => { record.seasons = ['easter', 'xmas'].map(id => ({ id, name: id, windows: [] })) })
  const root = await open(home, 'tab', 'seasons')
  assert.equal(problemOf(root, 'Name'), null)
  type(root, 'Name', 'Xmas ')
  assert.match(problemOf(root, 'Name'), /Another season has this name/)
  type(root, 'Name', 'Easter')
  assert.equal(problemOf(root, 'Name'), null)
  await press(root, 'Add a season')
  type(dialogNow(), 'Name', 'XMAS')
  await press(dialogNow(), 'Add')
  assert.equal(problemOf(dialogNow(), 'Name'), 'There is a season with this name')
})

test('the phone beside a festival looks from one of its countries', async () => {
  drafts.change('campaigns', 'valentine-2027', record => { record.countries = ['GB'] })
  const root = await open(festivals, 'valentine-2027')
  assert.equal(seen.state.country, 'GB')
  assert.match(root.querySelector('.b-says').textContent, /The festival shows/)
  type(root, 'Where the phone is', 'other')
  assert.equal(seen.state.country, null)
  assert.match(root.querySelector('.b-says').textContent, /does not show in this country/)
  assert.match((await open(festivals)).textContent, /Only in GB/)
})

test('a problem with countries stands beside them', async () => {
  drafts.change('campaigns', 'valentine-2027', record => { record.countries = ['UK'] })
  server.problems = [{ error: true, where: 'Festival valentine-2027', what: 'there is no country UK, it must be two big letters such as GB' }]
  const root = await open(festivals, 'valentine-2027')
  assert.match(problemOf(root, 'Countries'), /There is no country UK/)
})

test('a section for some countries, and the other rules stay', async () => {
  drafts.change('home', null, record => { record.sections[1].show = { from: null, to: null, who: ['new'], minApp: null, later: 1 } })
  const root = await open(home, 'row-family')
  assert.throws(() => fieldOf(root, 'Where the phone is'), 'nothing here is only for some countries')
  await choose(root, 'In which countries', 1)
  type(root, 'Countries', 'US')
  await press(fieldOf(root, 'Countries'), 'Add')
  assert.deepEqual((await saved('home')).sections[1].show, { from: null, to: null, who: ['new'], minApp: null, later: 1, countries: ['US'], notIn: null })
  assert.match((await open(home)).textContent, /Only in US/)
})

test('seasons are made, changed and removed', async () => {
  let root = await open(home, 'tab', 'seasons')
  assert.match(root.textContent, /No seasons yet/)
  await press(root, 'Add a season')
  type(dialogNow(), 'Name', 'Mother’s Day')
  await press(dialogNow(), 'Add')
  let [season] = (await saved('home')).seasons
  assert.deepEqual([season.id, season.name, season.windows.length, season.windows[0].countries], ['mothers-day', 'Mother’s Day', 1, null])
  type(root, 'From', '2027-05-01T00:00')
  type(root, 'Until', '2027-05-10T00:00')
  await press(root, 'Add dates')
  ;[season] = (await saved('home')).seasons
  assert.deepEqual(season.windows, [{ from: '2027-05-01T00:00', to: '2027-05-10T00:00', countries: null }, { from: '2028-05-01T00:00', to: '2028-05-10T00:00', countries: null }])
  const [, second] = root.querySelectorAll('.b-window')
  await choose(second, 'In which countries', 1)
  type(second, 'Countries', 'GB')
  await press(second, 'Add')
  assert.deepEqual((await saved('home')).seasons[0].windows.map(one => one.countries), [null, ['GB']])
  await press(root, 'Remove these dates')
  assert.deepEqual((await saved('home')).seasons[0].windows.map(one => one.countries), [['GB']])
  // Nobody can take it away from under an effect
  drafts.change('effects', 'pet-dance', record => { record.season = 'mothers-day' })
  root = await open(home, 'tab', 'seasons')
  assert.match(root.textContent, /Effects: Pet Dance/)
  await press(root, 'Remove this season')
  assert.match(dialogNow().textContent, /still used.*Pet Dance/)
  await press(dialogNow(), 'OK')
  drafts.change('effects', 'pet-dance', record => { record.season = null })
  await press(root, 'Remove this season')
  await press(dialogNow(), 'Remove')
  const record = await saved('home')
  assert.deepEqual([record.seasons, record.sections.length, record.groups.length], [[], 3, 3])
})

test('a problem of a season stands in its card, and the others at the top', async () => {
  drafts.change('home', null, record => { record.seasons = ['easter', 'xmas'].map(id => ({ id, name: id, windows: [], later: 1 })) })
  server.problems = [{ error: true, where: 'Home, season xmas', what: 'it has no dates' }, { error: true, where: 'Home', what: 'two seasons have the same id' }]
  const root = await open(home, 'tab', 'seasons')
  assert.equal(root.textContent.split('It has no dates').length, 2)
  assert.doesNotMatch(root.textContent, /season xmas/)
  assert.match(root.textContent, /two seasons have the same id/)
  assert.match(root.textContent, /"later": 1/)
  assert.match((await open(home)).textContent, /season xmas: it has no dates/)
})
