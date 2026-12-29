// The pages of the effects, drawn in Node.
import { beforeEach, test } from 'node:test'
import assert from 'node:assert/strict'
import { Event, all, press, texts } from './a-dom.mjs'
import { readFileSync } from 'node:fs'

const BAD = '<img src=x onerror=alert(1)>'
const CLIP = { type: 'clip', v: 1, key: 'clip', label: 'Your clip', subject: 'person', frame: 'full', max: 10 }
const GLOBE = { type: 'hologram', v: 1, key: 'globe', label: 'Your globe', somethingNew: 5 }
const effects = {
  hug: {
    id: 'hug', ready: true, order: 10, title: 'Family Hug', line: 'Hug somebody', group: 'Family', kind: 'video', credits: 240, seconds: 5, sound: 'sound', search: ['grandma'],
    form: [{ type: 'photo', v: 1, key: 'photo', label: 'Your photo', subject: 'person', frame: 'face' }, GLOBE,
      { type: 'choice', v: 1, key: 'style', label: 'Style', options: [{ id: 'oil', label: 'Oil' }, { id: 'ink', label: 'Ink' }] }],
    recipe: { steps: [{ model: 'move', tier: '768p', prompt: 'Hug {{style}}', images: ['photo'], settings: { aspect_ratio: '9:16', newOne: { a: 1 } }, later: 1 }], texts: { style: { oil: 'in oil', ink: '' } }, timeLimitSeconds: 480 },
    updated: 't1', newField: { keep: true }
  },
  bad: { id: 'bad', ready: false, order: 20, title: BAD, line: BAD, group: 'Family', kind: 'image', credits: 45, form: [{ type: 'photo', v: 1, key: 'photo', label: BAD, hint: BAD }], recipe: null, updated: 't1' }
}
const models = {
  move: { id: 'move', ready: true, name: 'Move', kind: 'video', endpoint: 'x', shown: true, order: 1, tiers: [{ id: '768p', costMicros: 230000 }, { id: '480p', costMicros: 100000 }] },
  draw: { id: 'draw', ready: true, name: 'Draw', kind: 'image', endpoint: 'x', textEndpoint: 'x', order: 2, tiers: [{ id: '1k', costMicros: 39000 }] }
}
let overview, content, asked, saves, problems, tests, before // before(method, path): what a test wants to happen first
const media = name => ({ id: `fx/hug/${name}`, key: `media/fx/hug/${name}-1`, type: name === 'loop' || name === 'full' ? 'video/mp4' : 'image/webp', width: 9, height: 16, focus: 20 })
globalThis.fetch = async (url, { method, body }) => {
  const path = url.replace('/api/v2/admin', '')
  asked.push([method, path, body])
  await before?.(method, path)
  const say = (data, status = 200, more) => ({ ok: status === 200, status, json: async () => ({ success: status === 200, statusCode: status, data, ...more }) })
  if (path === '/session') return say({ signedIn: true, storage: true, ffmpeg: true, tests: {} })
  if (path === '/content/drafts' && method === 'GET') return say(structuredClone(content))
  if (path === '/content/drafts') {
    const saved = JSON.parse(body)
    saves.push(saved)
    for (const one of saved.effects ?? []) content.effects[one.id] = { ...one, updated: `s${saves.length}` }
    return say({ updated: `s${saves.length}` })
  }
  if (path === '/content/rules') return say({ stepSettings: ['aspect_ratio', 'negative_prompt', 'seed'] })
  if (path.startsWith('/content/check')) return say({ problems, prices: [{ option: null, credits: 240, costMicros: 230000, percent: 58 }], recipe: 'r1', tested: true })
  if (path === '/content/overview') return say(overview ?? { effects: { hug: { ready: true, live: true, changed: false, off: false, tested: true, prices: [{ credits: 240, costMicros: 230000, percent: 62 }] }, bad: { live: false, tested: false } } })
  if (path === '/content/preview') return say({ problems: [{ error: true, where: 'Effect hug, step 1', what: 'x' }] })
  if (path.endsWith('/copy')) {
    const { id, title } = JSON.parse(body)
    return say(content.effects[id] = { ...structuredClone(content.effects.hug), id, title, ready: false, updated: 'c1' })
  }
  if (path.includes('/sample')) return say({ media: { 'fx/hug/poster': { ...media('poster'), key: 'media/new' }, 'fx/hug/large': media('large') }, kind: 'image', seconds: null, sound: false })
  if (path === '/tests/photos') return say([{ id: 'a1', name: BAD }, { id: 'c1', name: 'Dance', kind: 'clip' }])
  if (path === '/tests/price') return say({ recipe: 'r1', costMicros: 230000, leftMicros: 770000, limitMicros: 1000000, allowed: true, why: null })
  if (path === '/tests' && method === 'POST') { const one = { ...JSON.parse(body), state: 'running', elapsed: 0, isCurrent: true, at: new Date().toISOString() }; tests = [one]; return say(one) }
  if (path.startsWith('/tests?')) return say(structuredClone(tests))
  if (path.endsWith('/approve')) { tests[0].verdict = 'approved'; return say(true) }
  if (path.startsWith('/tests/')) return say(tests[0] = { ...tests[0], state: 'done', kind: 'video' })
  return say(null, 404)
}
globalThis.location = { hash: '' }
const wait = (time = 5) => new Promise(resolve => setTimeout(resolve, time))
const { drafts } = await import('../../main/resources/static/admin/js/api.js')
const { takeSample } = await import('../../main/resources/static/admin/js/effect-test.js')
const { mediaView } = await import('../../main/resources/static/admin/js/ui.js')
const { open } = await import('../../main/resources/static/admin/js/effects.js')
let close = null
const show = async (...path) => {
  close?.()
  const root = document.createElement('div')
  document.body.replaceChildren(root)
  close = await open(root, path)
  await wait()
  return root
}
/** The field with this label, or the last one that begins with it. */
const field = (root, label) => all(root, '.field').filter(one => one.querySelector('.label')?.textContent === label).at(0)
const input = (root, label) => field(root, label).querySelector('input, select, textarea')
const slot = (root, name) => all(root, '[data-slot]').find(one => one.dataset.slot === name)
const answer = async words => { await wait(); press(document.querySelector('dialog'), words); await wait() }

beforeEach(async () => {
  await drafts.flush().catch(() => {}) // What the test before has not saved yet belongs to its own content
  asked = []
  saves = []
  problems = []
  tests = []
  before = overview = null
  content = structuredClone({ effects, models, campaigns: {}, home: { groups: ['Dance', 'Family'], sections: [] }, store: null, media: Object.fromEntries(['poster', 'large', 'loop', 'full'].map(name => [`fx/hug/${name}`, media(name)])) })
  await drafts.load(true)
  asked = []
  saves = []
})

test('the list', async () => {
  const root = await show()
  assert.match(root.textContent, /Family \(2\)/)
  assert.equal(all(root, '.e-line').length, 2)
  assert.deepEqual(texts(root, '.e-line .badge'), ['Problem', 'Draft'])
  assert.match(root.textContent, /costs \$0\.23, 62% left/)
  assert.deepEqual(texts(root, '.tab'), ['All2', 'Problem1', 'Draft1'])
  press(root, 'Draft')
  assert.equal(all(root, '.e-line').length, 1)
  press(root, 'All')
  root.querySelector('input[type=search]').write('grandma')
  assert.equal(all(root, '.e-line').length, 1)
  root.querySelector('input[type=search]').write('')
})

test('the list knows drafts that need a test too, and says when there are several costs', async () => {
  content.effects.bad.recipe = structuredClone(content.effects.hug.recipe)
  overview = { effects: { hug: { live: true, tested: true, prices: [{ credits: 140, costMicros: 100000, percent: 58 }, { credits: 240, costMicros: 230000, percent: 62 }] }, bad: { live: false, tested: false } } }
  await drafts.load(true)
  const root = await show()
  assert.deepEqual(texts(root, '.e-line .badge'), ['Problem', 'Draft', 'Needs a test'])
  assert.deepEqual(texts(root, '.tab'), ['All2', 'Problem1', 'Needs a test1', 'Draft1'])
  assert.match(root.textContent, /costs up to \$0\.23, at least 58% left/)
})

test('a title that looks like HTML is text everywhere', async () => {
  for (const path of [[], ['bad'], ['bad', 'test'], ['-new', 'bad']]) {
    const root = await show(...path)
    assert.ok(root.textContent.includes(BAD), path.join())
    assert.ok(all(root, 'img').every(one => one.src !== 'x'))
    assert.doesNotMatch(root.textContent, /undefined|null|NaN|\[object/, path.join())
  }
})

test('what the page does not know is shown, and stays when something else is changed', async () => {
  const root = await show('hug')
  assert.ok(all(root, '.unknown').some(box => box.textContent.includes('Your globe') && box.textContent.includes('"somethingNew": 5')))
  assert.ok(all(root, '.unknown').some(box => box.textContent.includes('newField')))
  assert.ok(all(root, '.unknown').some(box => box.textContent.includes('"later": 1')))
  input(root, 'Name').write('Big Hug')
  await drafts.flush()
  const [saved] = saves.at(-1).effects
  assert.equal(saved.title, 'Big Hug')
  assert.equal(root.querySelector('h1').textContent, 'Big Hug')
  assert.deepEqual({ ...saved, title: 'Family Hug' }, effects.hug)
})

test('an unknown piece can be moved, and removing it asks first', async () => {
  const root = await show('hug')
  press(root, 'Move “Your globe” up')
  assert.deepEqual(drafts.find('effects', 'hug').form.map(piece => piece.key), ['globe', 'photo', 'style'])
  assert.deepEqual(drafts.find('effects', 'hug').form[0], GLOBE)
  press(root, 'Remove “Your globe”')
  assert.match(document.querySelector('dialog').textContent, /does not know this question/)
  await answer('Cancel')
  assert.equal(drafts.find('effects', 'hug').form.length, 3)
  press(root, 'Remove “Your globe”')
  await answer('Remove')
  assert.deepEqual(drafts.find('effects', 'hug').form.map(piece => piece.key), ['photo', 'style'])
  // Fields that were drawn before still change the right one
  all(root, '.field').filter(one => one.querySelector('.label')?.textContent === 'What the app asks').at(-1).querySelector('input').write('Look')
  assert.equal(drafts.find('effects', 'hug').form[1].label, 'Look')
})

test('problems stand beside their field, and one without a place at the top', async () => {
  problems = [{ error: true, where: 'Effect hug, step 1', what: 'the prompt asks for {{hat}}, which is not in the form' }, { error: true, where: 'Effect hug, form piece style', what: 'it needs 2 to 12 options' },
    { error: true, where: 'Effect hug', what: 'something new' }, { error: false, where: 'Effect hug', what: 'nobody has approved a real result of this recipe yet' }, { error: true, where: 'Effect hug, step 7', what: 'far away' }]
  const root = await show('hug')
  assert.match(slot(root, 'step:steps:1').textContent, /\{\{hat\}\}/)
  assert.match(slot(root, 'piece:style').textContent, /2 to 12 options/)
  assert.match(slot(root, 'test').textContent, /Make a test/)
  assert.ok(slot(root, 'price').hidden)
  assert.match(root.textContent, /This effect has 4 problems/)
  for (const text of ['Something new.', 'Far away.']) assert.equal(texts(root, '.problems li').filter(line => line.includes(text)).length, 1)
  assert.match(root.textContent, /58%, too little/)
})

test('ready asks the check first', async () => {
  content.effects.hug.ready = false
  await drafts.load(true)
  problems = [{ error: true, where: 'Effect hug', what: 'it has no recipe' }]
  const root = await show('hug')
  input(root, 'Ready to publish').click()
  await wait(20)
  assert.equal(input(root, 'Ready to publish').checked, false)
  assert.equal(drafts.find('effects', 'hug').ready, false)
  problems = []
  input(root, 'Ready to publish').click()
  await wait(20)
  assert.equal(drafts.find('effects', 'hug').ready, true)
  input(root, 'Ready to publish').click()
  assert.equal(drafts.find('effects', 'hug').ready, false)
})

test('prompts, texts and models', async () => {
  const root = await show('hug')
  assert.match(field(root, 'Ink').textContent, /Still empty/)
  input(root, 'Ink').write('in ink')
  assert.doesNotMatch(field(root, 'Ink').textContent, /Still empty/)
  input(root, 'Prompt').selectionStart = input(root, 'Prompt').selectionEnd = 3
  press(root.querySelector('.e-texts').parentNode.parentNode, 'Style')
  assert.equal(drafts.find('effects', 'hug').recipe.steps[0].prompt, 'Hug{{style}} {{style}}')
  input(root, 'Prompt').write('Hug')
  assert.match(root.textContent, /No prompt asks for \{\{style\}\} yet/)
  input(root, 'AI model').write('draw')
  assert.deepEqual([drafts.find('effects', 'hug').recipe.steps[0].tier, input(root, 'Level').value], ['1k', '1k'])
  assert.match(root.textContent, /Step 1: makes a picture/)
  press(root, 'Another level for a choice')
  assert.deepEqual(drafts.find('effects', 'hug').recipe.variants, [{ key: 'style', option: 'oil', step: 1, tier: '1k' }])
  assert.equal(drafts.find('effects', 'hug').recipe.steps[0].settings.newOne.a, 1)
  assert.match(root.textContent, /newOne/)
})

test('a new question, and one with options', async () => {
  const root = await show('hug')
  press(root, 'Quality')
  await answer('Add')
  assert.equal(drafts.find('effects', 'hug').form.at(-1).key, 'quality')
  for (const name of ['Small', 'Standard']) {
    all(root, 'button').filter(one => one.textContent === 'Add an option').at(-1).click()
    document.querySelector('dialog input').write(name)
    await answer('Add')
  }
  input(root, 'The price').write('quality')
  assert.deepEqual(drafts.find('effects', 'hug').form.at(-1).options.map(option => [option.id, option.credits]), [['small', 240], ['standard', 240]])
  input(root, 'Small').write('140')
  assert.deepEqual([drafts.find('effects', 'hug').credits, drafts.find('effects', 'hug').form.at(-1).options[0].credits], [240, 140])
})

test('a picture as sample takes the clips of before away', async () => {
  const root = await show('hug')
  const box = all(root, '.file-button').find(one => one.textContent === 'Change the sample'), file = { name: 'a.png', type: 'image/png', size: 1000 }
  press(box, 'Change the sample')
  box.querySelector('input').files = [file]
  box.querySelector('input').dispatchEvent(new Event('change'))
  await answer('Yes, change it')
  assert.ok(asked.some(([method, path, body]) => method === 'POST' && path === '/content/effects/hug/sample?what=result&moment=start' && body === file))
  assert.equal(drafts.find('media', 'fx/hug/loop'), null)
  assert.equal(drafts.find('media', 'fx/hug/poster').key, 'media/new')
  const { kind, seconds, sound } = drafts.find('effects', 'hug')
  assert.deepEqual([kind, seconds, sound], ['image', null, null])
})

test('a sample does not decide how long the video is', async () => {
  const film = { media: {}, kind: 'video', seconds: 14.6, sound: true }
  assert.match(takeSample('hug', film), /is 15 seconds now, as in this file\. Before it was 5/)
  assert.equal(hug().seconds, 15)
  drafts.change('models', 'move', model => { model.tiers[0].seconds = 5 })
  drafts.change('effects', 'hug', effect => { effect.seconds = 5 })
  assert.match(takeSample('hug', film), /The length of the effect stays 5/)
  assert.equal(hug().seconds, 5)
  assert.equal(takeSample('hug', { ...film, seconds: 5.04 }), '')
  drafts.change('effects', 'hug', effect => { effect.kind = 'image'; effect.seconds = null })
  assert.equal(takeSample('hug', film), '')
  assert.equal(hug().seconds, 5, 'what the steps make')
})

test('a copy, and an empty one', async () => {
  let root = await show('-new', 'hug')
  press(root, 'Make the copy')
  assert.match(root.textContent, /Please write a name/)
  await wait()
  input(root, 'Name').write('Valentine Card')
  assert.match(root.textContent, /“valentine-card”/)
  press(root, 'Make the copy')
  await wait(20)
  assert.equal(location.hash, '#/effects/valentine-card')
  assert.deepEqual(drafts.find('effects', 'valentine-card').form[1], GLOBE)
  root = await show('-new')
  input(root, 'Name').write('Hug')
  assert.match(root.textContent, /“hug-2”/)
  press(root, 'Start empty')
  input(root, 'Group').write('Family')
  all(root, 'button').find(one => one.textContent === 'Start').click()
  await wait(20)
  assert.equal(location.hash, '#/effects/hug-2')
  assert.equal(drafts.find('effects', 'hug-2').ready, false)
  root = await show('hug-2')
  assert.match(root.textContent, /Step 1: makes a video/)
})

test('a copy whose answer got lost is not taken for somebody else’s', async () => {
  let isLost = true
  before = (method, path) => {
    if (!path.endsWith('/copy') || !isLost) return
    isLost = false
    content.effects['valentine-card'] = { ...structuredClone(content.effects.hug), id: 'valentine-card', title: 'Valentine Card', ready: false, updated: 'c1' }
    throw new Error('cut')
  }
  const root = await show('-new', 'hug')
  input(root, 'Name').write('Valentine Card')
  press(root, 'Make the copy')
  await wait(20)
  before = (method, path) => { if (path.endsWith('/copy')) throw new Error('must not make a second one') }
  press(root, 'Make the copy')
  await wait(20)
  assert.equal(location.hash, '#/effects/valentine-card')
  assert.doesNotMatch(document.body.textContent, /Somebody else just used this name/)
  assert.deepEqual(Object.keys(content.effects), ['hug', 'bad', 'valentine-card'])
})

test('typing a price never makes another option the normal one', async () => {
  content.effects.hug.form[2].options = [{ id: 'oil', label: 'Oil', credits: 45 }, { id: 'ink', label: 'Ink', credits: 200 }]
  content.effects.hug.credits = 200
  await drafts.load(true)
  const root = await show('hug')
  const price = name => all(root.querySelector('.e-prices'), '.field').find(one => one.querySelector('.label').textContent === name).querySelector('input')
  const now = () => { const { credits, form } = drafts.find('effects', 'hug'); return [credits, ...form[2].options.map(option => option.credits)] }
  for (const text of ['4', '45', '455']) price('Ink').write(text)
  assert.deepEqual(now(), [455, 45, 455])
  for (const text of ['4', '455', '45', '450']) price('Oil').write(text)
  assert.deepEqual(now(), [455, 450, 455], 'the other one never becomes the normal one')
  price('Ink').write('500')
  assert.deepEqual(now(), [500, 450, 500])
})

test('one choice does not throw typed prices away without a question', async () => {
  content.effects.hug.form[2].options = [{ id: 'oil', label: 'Oil', credits: 45 }, { id: 'ink', label: 'Ink', credits: 240 }]
  await drafts.load(true)
  const root = await show('hug')
  const prices = () => drafts.find('effects', 'hug').form[2].options.map(option => option.credits)
  input(root, 'The price').write('-')
  await wait()
  assert.match(document.querySelector('dialog').textContent, /45.*240/)
  await answer('Cancel')
  assert.deepEqual([prices(), input(root, 'The price').value], [[45, 240], 'style'])
  input(root, 'The price').write('-')
  await answer('Yes')
  assert.deepEqual(prices(), [null, null])
})

test('the question names the prices that stand there now, not those from before', async () => {
  content.effects.hug.form[2].options = [{ id: 'oil', label: 'Oil', credits: 240 }, { id: 'ink', label: 'Ink', credits: 240 }]
  await drafts.load(true)
  const root = await show('hug')
  all(root, '.e-prices .field').find(one => one.querySelector('.label').textContent === 'Oil').querySelector('input').write('150')
  input(root, 'The price').write('-')
  await wait()
  assert.match(document.querySelector('dialog')?.textContent ?? 'Nobody asked', /150, 240 are lost/)
  await answer('Cancel')
  assert.deepEqual(drafts.find('effects', 'hug').form[2].options.map(option => option.credits), [150, 240])
})

test('a film that the browser does not know is still a film', async () => {
  const root = await show('hug')
  const box = all(root, '.file-button').find(one => one.textContent === 'Change the sample'), file = { name: 'IMG_0042.MOV', type: 'application/octet-stream', size: 1000 }
  press(box, 'Change the sample')
  box.querySelector('input').files = [file]
  box.querySelector('input').dispatchEvent(new Event('change'))
  await wait(20)
  assert.ok(!document.querySelector('dialog'), 'it is a video effect already')
  assert.ok(asked.some(([method, path, body]) => method === 'POST' && path.includes('/sample') && body === file))
})

test('without ffmpeg the page says that nothing can be uploaded', async () => {
  before = null
  const real = globalThis.fetch
  globalThis.fetch = async (url, options) => url.endsWith('/session') ? { ok: true, status: 200, json: async () => ({ success: true, data: { signedIn: true, storage: true, ffmpeg: false } }) } : real(url, options)
  const { session } = await import('../../main/resources/static/admin/js/api.js')
  try {
    await session(true)
    const root = await show('hug')
    assert.doesNotMatch(root.textContent, /Only pictures work/)
    assert.match(root.textContent, /ffmpeg is missing\. A sample cannot be uploaded/)
  } finally {
    globalThis.fetch = real
    await session(true)
  }
})

test('a cost that is not known is not left out of the sentence', async () => {
  const real = globalThis.fetch
  globalThis.fetch = async (url, options) => url.endsWith('/tests/price') ? { ok: true, status: 200, json: async () => ({ success: true, data: { recipe: 'r1', costMicros: null, leftMicros: 770000, limitMicros: 1000000, allowed: false, why: 'Fix this first.' } }) } : real(url, options)
  try {
    const root = await show('hug', 'test')
    assert.doesNotMatch(root.textContent, /costs \./)
    assert.match(root.textContent, /The cost is not known yet\. Left for tests today: \$0\.77/)
  } finally {
    globalThis.fetch = real
  }
})

test('a test: the cost, a second click, the result, approving', async () => {
  content.effects.hug.form.splice(1, 1)
  await drafts.load(true)
  const root = await show('hug', 'test')
  assert.match(root.textContent, /One test costs \$0\.23\. Left for tests today: \$0\.77 of \$1\.00/)
  press(root, 'Make a test')
  assert.match(root.textContent, /Choose a photo/)
  assert.equal(document.querySelector('dialog'), null)
  await wait()
  root.querySelector('.pick').click()
  press(root, 'Make a test')
  assert.match(document.querySelector('dialog').textContent, /Spend \$0\.23\?/)
  assert.ok(!asked.some(([method, path]) => method === 'POST' && path === '/tests'))
  await answer('Spend')
  const sent = JSON.parse(asked.find(([method, path]) => method === 'POST' && path === '/tests')[2])
  assert.match(sent.id, /^[0-9a-f-]{36}$/)
  assert.deepEqual({ ...sent, id: 0 }, { id: 0, effect: 'hug', steps: 'normal', photos: { photo: 'a1' }, options: { style: 'oil' }, words: {}, switches: {}, recipe: 'r1', costMicros: 230000 })
  assert.match(root.textContent, /Running for/)
  await wait(3050)
  assert.match(root.querySelector('.e-pair video').src, /\/tests\/[0-9a-f-]+\/file\?what=result$/)
  press(root, 'Approve')
  await wait(20)
  assert.ok(texts(root, '.badge').includes('Approved'))
})

test('a clip whose moves are copied', async () => {
  content.effects.hug.form[1] = CLIP
  await drafts.load(true)
  const root = await show('hug', 'test')
  const clips = all(root, '.field').find(one => one.getAttribute('aria-label') === 'Your clip')
  assert.deepEqual(all(root, '.pick').map(one => one.getAttribute('aria-label')), [BAD, 'Dance'])
  assert.equal(all(clips, '.pick').length, 1)
  assert.match(clips.textContent, /Add a test clip/)
  root.querySelector('.pick').click()
  press(root, 'Make a test')
  assert.match(clips.textContent, /Choose a clip/)
  await wait()
  clips.querySelector('.pick').click()
  press(root, 'Make a test')
  await answer('Spend')
  assert.deepEqual(JSON.parse(asked.find(([method, path]) => method === 'POST' && path === '/tests')[2]).photos, { photo: 'a1', clip: 'c1' })
})

test('an unknown question cannot be tested, and says so', async () => {
  const root = await show('hug', 'test')
  root.querySelector('.pick').click()
  press(root, 'Make a test')
  assert.match(root.textContent, /cannot test this effect/)
  assert.equal(document.querySelector('dialog'), null)
  close()
  close = null
})

// ---- What came with 8.0: clips, must switches, checks, seasons, lengths and music

const withDance = async (more = {}) => {
  content.models.dance = { id: 'dance', ready: true, name: 'Dance', kind: 'video', endpoint: 'x', clipField: 'video_url', order: 3, tiers: [{ id: '5s', costMicros: 330000, seconds: 5 }, { id: '10s', costMicros: 580000, seconds: 10 }] }
  Object.assign(content.effects.hug, more)
  await drafts.load(true)
}
const hug = () => drafts.find('effects', 'hug')

test('a switch that must be on has no name for the prompts', async () => {
  content.effects.hug.form.push({ type: 'switch', v: 1, key: 'agreed', label: 'They agreed', optional: false }, { type: 'switch', v: 1, key: 'snow', label: 'Snow' })
  await drafts.load(true)
  const root = await show('hug')
  assert.doesNotMatch(texts(root, 'code').join(), /agreed/)
  assert.match(texts(root, 'code').join(), /\{\{snow}}/)
})

test('nothing is muted that somebody starts by hand', () => {
  assert.equal(mediaView({ key: 'media/a', type: 'video/mp4' }).muted, false)
  assert.equal(mediaView({ key: 'media/a', type: 'video/mp4' }, { play: true }).muted, true)
  assert.doesNotMatch(readFileSync(new URL('../../main/resources/static/admin/js/effect-test.js', import.meta.url), 'utf8'), /muted = true/)
})

test('a clip is added with its two switches, and a step takes it', async () => {
  await withDance()
  const root = await show('hug')
  input(root, 'AI model').write('dance')
  press(root, 'Clip')
  await answer('Add')
  assert.deepEqual(hug().form.slice(3).map(piece => [piece.type, piece.key, piece.optional]), [['clip', 'clip', null], ['switch', 'agreed', false], ['switch', 'agreed2', false]])
  assert.equal(hug().recipe.steps[0].clip, 'clip')
  assert.equal(input(root, 'Clip whose movement is copied').value, 'clip')
  assert.equal(input(root, 'Adults only').checked, true)
  assert.deepEqual(hug().form[1], GLOBE)
  assert.ok(all(root, 'button').find(one => one.textContent === 'Clip').disabled)
  input(root, 'Most seconds').write('8')
  assert.equal(hug().form[3].max, 8)
  all(root, '.field').filter(one => one.querySelector('.label')?.textContent === 'It must be switched on').at(-1).querySelector('input').click()
  assert.equal(hug().form[5].optional, null)
  await drafts.flush()
  assert.deepEqual(saves.at(-1).effects[0].newField, { keep: true })
})

test('a clip of ours, and the music under it', async () => {
  content.media['ref/dance/happy'] = { id: 'ref/dance/happy', key: 'k1', type: 'video/mp4' }
  content.media['ref/music/beat'] = { id: 'ref/music/beat', key: 'k2', type: 'video/mp4' }
  await withDance()
  const root = await show('hug')
  assert.ok(!field(root, 'Music under it'))
  input(root, 'AI model').write('dance')
  assert.ok(!field(root, 'Music under it')) // Only a video that copies a clip can have it
  const options = label => all(field(root, label), 'option').map(one => one.value)
  assert.deepEqual(options('Clip whose movement is copied'), ['', 'ref/dance/happy'])
  input(root, 'Clip whose movement is copied').write('ref/dance/happy')
  assert.deepEqual(options('Music under it'), ['', 'ref/music/beat'])
  input(root, 'Music under it').write('ref/music/beat')
  assert.deepEqual([hug().recipe.steps[0].clip, hug().recipe.music], ['ref/dance/happy', 'ref/music/beat'])
  // It stays to be seen when the clip goes, so that somebody can take it away
  input(root, 'AI model').write('move')
  assert.equal(input(root, 'Music under it').value, 'ref/music/beat')
  input(root, 'Music under it').write('')
  assert.equal(hug().recipe.music, null)
  assert.ok(!field(root, 'Music under it'))
})

test('checks, a season and no video from a picture', async () => {
  content.home.seasons = [{ id: 'christmas', name: 'Christmas', windows: [{ from: '2026-11-20T00:00', to: '2027-01-06T00:00' }, { from: '2026-12-01T00:00', to: '2027-01-02T00:00', countries: ['GB'] }] }]
  await drafts.load(true)
  const root = await show('hug')
  const checks = field(root, 'Stricter checks')
  checks.querySelector('input').click()
  assert.deepEqual(hug().checks, ['one-face'])
  checks.querySelector('input').click()
  assert.equal(hug().checks, null)
  assert.ok(!field(root, 'No video from this picture'))
  input(root, 'Season').write('christmas')
  assert.equal(hug().season, 'christmas')
  assert.match(root.textContent, /20 Nov 2026 to .*5 Jan 2027\. .*1 Dec 2026 to .*1 Jan 2027 in GB/)
  input(root, 'Season').write('')
  assert.equal(hug().season, null)
  const picture = await show('bad')
  input(picture, 'No video from this picture').click()
  assert.equal(drafts.find('effects', 'bad').still, true)
  all(field(picture, 'This effect makes'), 'input')[0].dispatchEvent(new Event('change'))
  assert.deepEqual([drafts.find('effects', 'bad').kind, drafts.find('effects', 'bad').still], ['video', false])
  all(field(picture, 'This effect makes'), 'input')[1].dispatchEvent(new Event('change'))
  assert.deepEqual([drafts.find('effects', 'bad').kind, drafts.find('effects', 'bad').still], ['image', true], 'back to a picture, back to what it was')
})

test('each option has a length of its own', async () => {
  await withDance({ form: [effects.hug.form[0], { type: 'quality', v: 1, key: 'size', label: 'Length', options: [{ id: 'short', label: 'Short', credits: 280 }, { id: 'long', label: 'Long', credits: 480 }] }], credits: 280,
    recipe: { steps: [{ model: 'dance', tier: '5s', prompt: '', images: ['photo'], clip: 'ref/a/b' }], variants: [{ key: 'size', option: 'long', step: 1, tier: '10s' }], timeLimitSeconds: 480 } })
  const root = await show('hug')
  input(root, 'Each of them has its own length').click()
  assert.deepEqual(hug().form[1].options.map(option => option.seconds), [5, 10])
  assert.equal(input(root, 'Length of “Long”').value, '10')
  input(root, 'Length of “Short”').write('6')
  assert.deepEqual([hug().form[1].options[0].seconds, hug().seconds, input(root, 'Length of the video').value], [6, 6, '6'])
  input(root, 'Each of them has its own length').click()
  assert.deepEqual(hug().form[1].options.map(option => option.seconds), [null, null])
})

test('problems of the new fields stand beside them', async () => {
  const at = (where, what) => ({ error: true, where, what })
  problems = [at('Effect hug, music', 'there is no private music ref/music/x'), at('Effect hug', 'it promises music, but nothing adds any'), at('Effect hug', 'there is no season easter'),
    at('Effect hug', 'an effect with a clip must be for adults only'), at('Effect hug', 'an effect with a clip needs a photo too'), at('Effect hug', 'the server does not know the check x'),
    at('Effect hug, form piece style', 'option small says 6 seconds, but the tier of the last step makes 5'), at('Effect hug, form piece style', 'the effect says 6 seconds, but its first option 5')]
  const root = await show('hug')
  const count = name => { assert.ok(slot(root, name), name); return all(slot(root, name), 'li').length }
  assert.deepEqual(['music', 'more', 'form', 'price', 'piece:style'].map(count), [2, 3, 1, 2, 0])
  assert.match(slot(root, 'music').textContent, /none is chosen/)
})

test('a test waits for a switch that must be on, and sends it', async () => {
  content.effects.hug.form = [effects.hug.form[0], { type: 'switch', v: 1, key: 'agreed', label: 'This person agreed', optional: false }, { type: 'switch', v: 1, key: 'snow', label: 'Snow' }]
  await drafts.load(true)
  const root = await show('hug', 'test')
  root.querySelector('.pick').click()
  press(root, 'Make a test')
  assert.match(field(root, 'This person agreed').textContent, /Without it nothing is made/)
  assert.doesNotMatch(field(root, 'Snow').textContent, /Without it/)
  assert.equal(document.querySelector('dialog'), null)
  await wait()
  input(root, 'This person agreed').click()
  assert.doesNotMatch(field(root, 'This person agreed').textContent, /Without it/)
  press(root, 'Make a test')
  await answer('Spend')
  assert.deepEqual(JSON.parse(asked.find(([method, path]) => method === 'POST' && path === '/tests')[2]).switches, { agreed: true, snow: false })
  close()
  close = null
})
