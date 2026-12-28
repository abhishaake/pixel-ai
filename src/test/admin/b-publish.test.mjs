// Look, publish, go back, and put the drafts back.
import test, { beforeEach } from 'node:test'
import assert from 'node:assert/strict'
import { CONTENT, buttonOf, dialogNow, fieldOf, newRoot, no, press, problemOf, server, settle, startServer, type } from './b-page.mjs'

const { seen } = await import('./b-phone.mjs')
const { drafts, session } = await import('../../main/resources/static/admin/js/api.js')
const publish = await import('../../main/resources/static/admin/js/publish.js')

const FILES = { home: '{"sections":[]}', catalog: '{}', store: '{}' }
const READY = { live: 12, drafts: '9c1f', errors: [], warnings: [], problems: [], changes: ['New effect: Valentine Card', 'Home: section row-family changed'], files: FILES }
const STATUS = {
  state: { id: 'test', live: 12, past: [9, 11], wasLive: [2, 9, 11, 12], offEffects: ['pet-dance'] },
  versions: [
    { number: 13, created: '2026-12-28T18:00:00.000+00:00', changes: ['Only the order changed'] },
    { number: 12, created: '2026-12-28T17:00:00.000+00:00', note: 'Valentine', changes: ['One', 'Two'] },
    { number: 11, created: '2026-12-27T17:00:00.000+00:00', note: '' }]
}
let close = null
beforeEach(async () => {
  close?.()
  await drafts.flush()
  startServer()
  await drafts.load(true)
  location.hash = ''
  await channel('test')
  server.answers['GET /content/preview'] = READY
  server.answers['GET /content/status'] = STATUS
})
async function channel (name, more) {
  server.answers['GET /session'] = { signedIn: true, channel: name, storage: true, ...more }
  await session(true)
}
async function open () {
  const root = newRoot()
  close = await publish.open(root, [])
  await settle()
  return root
}
const hasButton = (root, words) => root.querySelectorAll('button').some(node => node.textContent === words)
const version = (root, number) => root.querySelectorAll('.b-version').find(node => node.textContent.startsWith('Version ' + number))

test('lists the changes in plain words, and publishes exactly what was looked at', async () => {
  server.answers['POST /content/publish'] = { changed: true, version: 13, onPhones: true, changes: READY.changes }
  const root = await open()
  assert.match(root.textContent, /2 changes/)
  assert.match(root.textContent, /Home: section “Family \(Row of effects\)” changed/)
  assert.equal(seen.state.files.isPreview, true, 'the phone shows the files that would be published')
  assert.deepEqual(seen.state.off, ['pet-dance'])
  type(root, 'Note', ' For February ')
  await press(root, 'Publish')
  assert.match(dialogNow().textContent, /Publish 2 changes to TEST\?/)
  assert.equal(server.sent.length, 0, 'nothing goes out before the second click')
  await press(dialogNow(), 'Publish')
  assert.deepEqual(server.sent, [{ name: 'POST /content/publish', values: { drafts: '9c1f', note: 'For February' }, body: undefined }])
  assert.match(root.textContent, /Version 13 is published\./)
  assert.doesNotMatch(root.textContent, /Phones do not see it yet/)
  assert.equal(fieldOf(root, 'Note').querySelector('input').value, '')
})

test('Cancel publishes nothing. On live the question says who gets it', async () => {
  await channel('live')
  server.answers['POST /content/publish'] = {}
  const root = await open()
  await press(root, 'Publish')
  assert.match(dialogNow().textContent, /Publish 2 changes to everybody\?/)
  await press(dialogNow(), 'Cancel')
  assert.equal(server.sent.length, 0)
})

test('one change is one change, and phones may come later', async () => {
  server.answers['GET /content/preview'] = { ...READY, changes: ['Only the order changed'] }
  server.answers['POST /content/publish'] = { changed: true, version: 13, onPhones: false }
  const root = await open()
  await press(root, 'Publish')
  assert.match(dialogNow().textContent, /Publish 1 change to TEST\?/)
  await press(dialogNow(), 'Publish')
  assert.match(root.textContent, /Phones do not see it yet/)
})

test('with a problem nothing can be published. Each one leads to its place, the phone shows the drafts', async () => {
  server.answers['GET /content/preview'] = {
    live: 12, drafts: '9c1f', errors: ['x'],
    problems: [{ error: false, where: 'Links', what: 'the address of the page help is missing' }, { error: true, where: 'Effect family-hug, step 1', what: 'the prompt is empty' }]
  }
  const root = await open()
  assert.match(root.textContent, /Fix first: 1 problem/)
  assert.match(root.textContent, /Family Hug, step 1: the prompt is empty/)
  assert.equal(root.querySelector('.is-error').querySelector('a').href, '#/effects/family-hug')
  assert.ok(root.textContent.indexOf('Fix first') < root.textContent.indexOf('Good to know'))
  assert.equal(hasButton(root, 'Publish'), false)
  assert.equal(seen.state.files.isPreview, undefined)
})

test('many equal warnings do not push the changes away', async () => {
  const problems = [...Array(48)].map((_, i) => ({ error: false, where: `Effect e-${i}`, what: 'nobody has approved a real result of this recipe yet' }))
  server.answers['GET /content/preview'] = { ...READY, problems: [...problems, { error: false, where: 'Links', what: 'the address of the page help is missing' }] }
  const root = await open()
  const [fold] = root.querySelectorAll('details')
  assert.equal(fold.querySelector('summary').textContent, '48 times: nobody has approved a real result of this recipe yet')
  assert.ok(!fold.open)
  assert.equal(fold.querySelectorAll('li').length, 48)
  assert.match(root.textContent, /Links: the address of the page help is missing/)
  assert.ok(root.textContent.indexOf('2 changes') < root.textContent.indexOf('Good to know'), 'what is published comes first')
})

test('the first version has nothing to go back to', async () => {
  server.answers['GET /content/preview'] = { ...READY, live: 0 }
  server.answers['GET /content/status'] = { state: { id: 'test', live: 0 } }
  const root = await open()
  await press(root, 'Publish')
  assert.doesNotMatch(dialogNow().textContent, /go back/)
  await press(dialogNow(), 'Cancel')
})

test('nothing to publish', async () => {
  server.answers['GET /content/preview'] = { live: 12, drafts: '9c1f', files: FILES }
  const root = await open()
  assert.match(root.textContent, /There is nothing to publish/)
  assert.equal(hasButton(root, 'Publish'), false)
  assert.equal(hasButton(root, 'Put my drafts back to this'), false)
})

test('a server that never published anything', async () => {
  server.answers['GET /content/status'] = { state: { id: 'test', live: 0 } }
  assert.match((await open()).textContent, /Nothing was published yet/)
})

test('without storage there is no Publish and no way back', async () => {
  await channel('test', { storage: false })
  const root = await open()
  assert.match(root.textContent, /no storage/)
  assert.equal(hasButton(root, 'Publish'), false)
  assert.equal(hasButton(root, 'Go back to this'), false)
})

test('somebody else was faster: the page looks again, says so, and keeps the note', async () => {
  server.answers['POST /content/publish'] = () => {
    server.answers['GET /content/preview'] = { ...READY, drafts: 'newer', changes: [...READY.changes, 'Pet Dance: 240 credits becomes 200'] }
    throw no(409, 'The drafts changed after you looked at them.')
  }
  const root = await open()
  type(root, 'Note', 'Mine')
  await press(root, 'Publish')
  await press(dialogNow(), 'Publish')
  assert.match(root.textContent, /The drafts changed after you looked at them\./)
  assert.match(root.textContent, /3 changes/)
  assert.equal(fieldOf(root, 'Note').querySelector('input').value, 'Mine')
  await press(root, 'Publish')
  await press(dialogNow(), 'Publish')
  assert.equal(server.sent.at(-1).values.drafts, 'newer')
})

test('without internet the old list stays, and says that it may be old', async () => {
  const cut = () => { throw new Error('cut') }
  server.answers['POST /content/publish'] = () => { server.answers['GET /content/preview'] = cut; return cut() }
  const root = await open()
  await press(root, 'Publish')
  await press(dialogNow(), 'Publish')
  assert.match(root.textContent, /No connection to the server/)
  assert.match(root.textContent, /may be old/)
  assert.match(root.textContent, /2 changes/)
})

test('a note that is too long stays here', async () => {
  server.answers['POST /content/publish'] = {}
  const root = await open()
  type(root, 'Note', 'a'.repeat(201))
  await press(root, 'Publish')
  assert.equal(dialogNow(), null)
  assert.match(problemOf(root, 'Note'), /At most 200/)
})

test('a change that cannot be saved stops Publish', async () => {
  const root = await open()
  server.answers['PUT /content/drafts'] = () => { throw no(400, 'The title is too long.') }
  drafts.change('effects', 'family-hug', record => { record.title = 'x' })
  await press(root, 'Look again')
  assert.match(root.textContent, /not saved, so nothing can be published yet\. The title is too long\./)
  assert.equal(hasButton(root, 'Publish'), false)
  assert.ok(version(root, 11), 'the versions are there all the same')
  delete server.answers['PUT /content/drafts']
  drafts.change('effects', 'family-hug', record => { record.title = 'Family Hug' })
  await press(root, 'Try again')
  assert.ok(buttonOf(root, 'Publish'))
})

test('only versions that were live can come back, and never the one that is live', async () => {
  const root = await open()
  assert.equal(hasButton(version(root, 13), 'Go back to this'), false)
  assert.match(version(root, 13).textContent, /Was never live/)
  assert.match(version(root, 12).textContent, /Live now/)
  assert.equal(hasButton(version(root, 12), 'Go back to this'), false)
  for (const number of [11, 9, 2]) assert.ok(buttonOf(version(root, number), 'Go back to this'))
})

test('go back, and then put the drafts back too', async () => {
  server.answers['POST /content/go-back'] = () => {
    server.answers['GET /content/status'] = { ...STATUS, state: { ...STATUS.state, live: 11 } }
    server.answers['GET /content/preview'] = { ...READY, live: 11, drafts: 'after' }
    return { changed: true, version: 11, onPhones: true }
  }
  server.answers['POST /content/drafts/restore'] = () => {
    server.answers['GET /content/drafts'] = { ...CONTENT, home: { ...CONTENT.home, groups: ['Old'], updated: 'two' } }
    return { changed: ['Effect family-hug', 'Home'], updated: 'two' }
  }
  const root = await open()
  await press(version(root, 11), 'Go back to this')
  assert.match(dialogNow().textContent, /version 11 instead of 12/)
  await press(dialogNow(), 'Go back')
  assert.deepEqual(server.sent[0].values, { from: '12', to: '11' })
  assert.match(root.textContent, /Your drafts still have the change\. The next Publish brings it back\./)
  assert.match(version(root, 11).textContent, /Live now/)

  await press(root, 'Put my drafts back too')
  assert.match(dialogNow().textContent, /All changes made since version 11 are lost/)
  assert.equal(server.sent.length, 1)
  await press(dialogNow(), 'Put them back')
  assert.deepEqual(server.sent[1].values, { version: '11', drafts: 'after' })
  assert.match(root.textContent, /as in version 11 again\. Changed: Family Hug, Home\./)
  assert.deepEqual(drafts.now().home.groups, ['Old'])
})

test('to a version that is newer than the live one', async () => {
  server.answers['GET /content/status'] = { ...STATUS, state: { ...STATUS.state, live: 11 } }
  server.answers['POST /content/go-back'] = { changed: true, version: 12, onPhones: true }
  const root = await open()
  await press(version(root, 12), 'Go to this')
  await press(dialogNow(), 'Go there')
  assert.doesNotMatch(root.textContent, /brings it back/)
  assert.match(root.textContent, /Your drafts stay as they were/)
  await press(root, 'Put my drafts back too')
  assert.match(dialogNow().textContent, /seasons of Home that are not in it are deleted, with their dates/)
})

test('a version from before drafts were kept says so', async () => {
  server.answers['POST /content/drafts/restore'] = () => { throw no(409, 'This version is too old.') }
  const root = await open()
  await press(version(root, 12), 'Put my drafts back to this')
  await press(dialogNow(), 'Put them back')
  assert.match(root.textContent, /This version is too old\./)
})

test('sections by their title, everything else as the server says it', () => {
  assert.equal(publish.sayChange('Home: new section valentine-2027-banner', CONTENT), 'Home: new section “For two (Banner with a button)”')
  assert.equal(publish.sayChange('Home: section valentine-2027-banner: when, where or to whom it is shown changed', CONTENT), 'Home: section “For two (Banner with a button)”: when, where or to whom it is shown changed')
  for (const text of ['Home: section gone-now is gone', 'Home: the order of sections changed', 'New effect: <img src=x>']) assert.equal(publish.sayChange(text, CONTENT), text)
  assert.deepEqual(publish.readPreview(null), { errors: [], warnings: [], changes: [], files: null })
})
