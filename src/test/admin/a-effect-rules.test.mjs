// Changes of effects, without a page.
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { addOption, addPiece, askedKeys, isKnown, isMust, keyFrom, needsTexts, newPiece, optionId, recipeOf, removeOption, removePiece, shapesFor } from '../../main/resources/static/admin/js/effect-form.js'
import { insertAt, keepOrder, moveSteps, namedPrices, newStep, pictureSources, secondsMade, setLength, setLengths, setModel, setOptionLength, setOptionPrice, setPriced } from '../../main/resources/static/admin/js/effect-recipe.js'
import { emptyEffect, inGroups, makeChecker, placeInEffect, sayProblem, shortPrice, stateOf, takeKind, takenIds, todoLines } from '../../main/resources/static/admin/js/effects.js'
import { canApprove, firstAnswers, makeStarter, missingAnswers, stateWords, testBody } from '../../main/resources/static/admin/js/effect-test.js'

const models = {
  draw: { id: 'draw', ready: true, kind: 'image', order: 1, endpoint: 'a', textEndpoint: 'b', photoField: 'images', tiers: [{ id: '1k', costMicros: 39000 }] },
  move: { id: 'move', ready: true, kind: 'video', order: 2, endpoint: 'a', photoField: 'image', endField: 'end', shapes: [{ id: 'tall', label: 'Tall' }, { id: 'wide', label: 'Wide' }], tiers: [{ id: '768p', seconds: 5, sound: true, costMicros: 230000 }, { id: '480p', costMicros: 100000 }] },
  dance: { id: 'dance', ready: true, kind: 'video', order: 0, endpoint: 'a', clipField: 'clip', tiers: [{ id: 'standard' }] }
}
const hug = () => ({
  id: 'hug', ready: true, kind: 'video', credits: 240, group: 'Family', order: 10, title: 'Hug',
  form: [{ type: 'photo', v: 1, key: 'photo', label: 'Your photo' }, { type: 'choice', v: 1, key: 'style', label: 'Style', options: [{ id: 'oil', label: 'Oil' }, { id: 'ink', label: 'Ink' }] },
    { type: 'quality', v: 1, key: 'size', label: 'Quality', options: [{ id: 'small', label: 'Small', credits: 140 }, { id: 'standard', label: 'Standard', credits: 240 }] }],
  recipe: {
    steps: [{ model: 'draw', tier: '1k', prompt: 'A picture {{style}}', images: ['photo'] }, { model: 'move', tier: '768p', prompt: 'Move', images: ['step1'], endImage: 'photo' }],
    variants: [{ key: 'size', option: 'small', step: 2, tier: '480p' }], texts: { style: { oil: 'in oil', ink: 'in ink' } }
  }
})

test('names for the prompts', () => {
  assert.equal(keyFrom('Hair colour', 'choice'), 'hairColour')
  assert.equal(keyFrom('Choose a style', 'styles', [{ key: 'chooseAStyle' }]), 'chooseAStyle2')
  assert.equal(keyFrom('Step by step', 'words'), 'words')
  assert.equal(keyFrom('3 wishes', 'words'), 'words')
  assert.equal(keyFrom('♥', 'choice'), 'choice')
  assert.equal(keyFrom('The other person', 'photo', [{ key: 'photo' }]), 'photo2')
  for (const long of ['Something that is really long for a name', 'x'.repeat(60)]) assert.match(keyFrom(long, 'choice', [{ key: keyFrom(long, 'choice') }]), /^[a-z][a-zA-Z0-9]{0,23}$/)
  assert.equal(optionId('Oil paint', [{ id: 'oil-paint' }]), 'oil-paint-2')
  assert.match(optionId('♥', []), /^[a-z0-9]+$/)
})

test('a piece that goes takes its photo, texts and other levels along', () => {
  const effect = hug()
  removePiece(effect, 0)
  assert.deepEqual(effect.recipe.steps.map(step => [step.images, step.endImage]), [[[], undefined], [['step1'], null]])
  removePiece(effect, 0)
  assert.deepEqual(effect.recipe.texts, {})
  assert.equal(effect.recipe.variants.length, 1)
  removePiece(effect, 0)
  assert.deepEqual([effect.form, effect.recipe.variants], [[], []])
  assert.deepEqual([...askedKeys(effect)], ['style']) // The prompt stays as it was written
})

test('options', () => {
  const effect = hug()
  addOption(effect, 1, { id: 'pen', label: 'Pen' })
  assert.equal(effect.recipe.texts.style.pen, '')
  assert.equal(effect.form[1].options[2].credits, null)
  addOption(effect, 2, { id: 'large', label: 'Large' })
  assert.equal(effect.form[2].options[2].credits, 240)
  assert.equal(effect.recipe.texts.size, undefined) // It only picks another level
  removeOption(effect, 1, 0)
  assert.deepEqual(effect.recipe.texts.style, { ink: 'in ink', pen: '' })
  removeOption(effect, 2, 0)
  assert.deepEqual(effect.recipe.variants, [])
  assert.ok(needsTexts(effect, effect.form[1]))
  assert.ok(!needsTexts(effect, effect.form[2]))
  assert.ok(!needsTexts(effect, { type: 'choice', v: 2, key: 'style' }))
  assert.deepEqual(shapesFor(effect, [{ id: 'tall' }], models), [{ id: 'wide', label: 'Wide' }])
})

test('what is known', () => {
  assert.ok(isKnown({ type: 'photo' }))
  assert.ok(!isKnown({ type: 'photo', v: 2 }))
  assert.ok(!isKnown({ type: 'hologram', v: 1 }))
  assert.ok(isKnown({ type: 'clip', v: 1 }))
  assert.ok(!isKnown({ type: 'clip', v: 2 }))
  const words = newPiece('words', 'Your name', [])
  assert.deepEqual([words.key, words.max, words.options], ['yourName', 200, null])
  assert.deepEqual(newPiece('styles', 'Look').options, [])
})

test('a clip of the user brings along what it cannot be without', () => {
  const effect = { kind: 'video', adultsOnly: false, form: [{ type: 'photo', v: 1, key: 'photo' }], recipe: { steps: [{ model: 'dance', tier: 'standard', images: ['photo'], clip: null }, { model: 'move', images: [] }] } }
  assert.match(addPiece(effect, 'clip', 'Your dance clip', models), /adults only/)
  assert.deepEqual(effect.form[1], { type: 'clip', v: 1, key: 'clip', label: 'Your dance clip', hint: '3 to 10 seconds, one adult, head to feet, no cuts', subject: 'person', frame: 'full', max: 10, optional: null, options: null })
  assert.deepEqual(effect.form.slice(2).map(piece => [piece.type, piece.key, piece.optional, piece.label.length <= 40]), [['switch', 'agreed', false, true], ['switch', 'agreed2', false, true]])
  assert.equal(effect.adultsOnly, true)
  assert.deepEqual(effect.recipe.steps.map(step => step.clip), ['clip', undefined])
  removePiece(effect, 1)
  assert.equal(effect.recipe.steps[0].clip, null)
  // One that is there already is not asked a second time
  assert.equal(effect.form.filter(isMust).length, 2)
  effect.form.pop()
  addPiece(effect, 'clip', 'Again', models)
  assert.deepEqual(effect.form.filter(isMust).map(piece => piece.label), ['This is me, or this person agreed', 'I am in this clip, or this person agreed'])
  assert.equal(addPiece(effect, 'words', 'Name', models), null)
})

test('a model that copies moves takes the clip of the user', () => {
  const step = { model: 'move', tier: '768p' }
  setModel(step, models.dance, [{ type: 'photo', key: 'photo' }, { type: 'clip', v: 1, key: 'mine' }])
  assert.equal(step.clip, 'mine')
  setModel(step, models.dance, [])
  assert.equal(step.clip, 'mine')
  setModel(step, models.move, [])
  assert.equal(step.clip, null)
})

test('lengths of the options', () => {
  const lengths = effect => effect.form[2].options.map(option => option.seconds)
  const timed = structuredClone(models)
  timed.move.tiers[1].seconds = 10
  const effect = { ...hug(), seconds: 5 }
  assert.deepEqual(['small', 'standard'].map(id => secondsMade(effect, 'size', id, timed)), [10, 5])
  setLengths(effect, true, timed)
  assert.deepEqual([lengths(effect), effect.seconds], [[10, 5], 10]) // The effect says what its first option says
  setOptionLength(effect, 'standard', 6)
  assert.deepEqual([lengths(effect), effect.seconds], [[10, 6], 10])
  setLength(effect, 8)
  assert.deepEqual([lengths(effect), effect.seconds], [[8, 6], 8])
  addOption(effect, 2, { id: 'large', label: 'Large' })
  assert.equal(effect.form[2].options[2].seconds, 8)
  addOption(effect, 1, { id: 'pen', label: 'Pen' })
  assert.ok(!('seconds' in effect.form[1].options[2]))
  setPriced(effect, 'style')
  assert.deepEqual(lengths(effect), [null, null, null])
  setLength(effect, 5)
  assert.ok(effect.form[1].options.every(option => !option.seconds))
  // A model that does not say it leaves the length of the effect
  setLengths(hug(), true, models)
  assert.equal(secondsMade(effect, 'size', 'small', models), null)
})

test('steps in another order keep meaning the same', () => {
  const { recipe } = hug()
  recipe.steps.push({ model: 'move', tier: '768p', images: ['step1'], endImage: 'step2' })
  moveSteps(recipe, 'steps', [1, 0, 2])
  assert.deepEqual(recipe.steps.map(step => step.images), [['step2'], ['photo'], ['step2']])
  assert.equal(recipe.steps[2].endImage, 'step1')
  assert.equal(recipe.variants[0].step, 1)
  moveSteps(recipe, 'steps', [0, 2]) // The one in the middle goes
  assert.deepEqual(recipe.steps.map(step => step.images), [[], []])
  assert.equal(recipe.steps[1].endImage, 'step1')
  moveSteps(recipe, 'steps', [1])
  assert.deepEqual(recipe.variants, [])
})

test('models and pictures of a step', () => {
  const effect = hug(), [, step] = effect.recipe.steps
  setModel(step, models.dance)
  assert.deepEqual([step.model, step.tier, step.endImage], ['dance', 'standard', null])
  assert.deepEqual(pictureSources(hug(), 'steps', 1, models).map(source => source.id), ['photo', 'step1'])
  assert.deepEqual(pictureSources(hug(), 'steps', 0, models).map(source => source.id), ['photo'])
  assert.deepEqual(keepOrder(['step1', 'photo'], ['photo', 'other', 'step1']), ['step1', 'photo', 'other'])
  const empty = { id: 'x', kind: 'video', form: [{ type: 'photo', key: 'photo' }] }
  assert.deepEqual([newStep(empty, 'steps', models).model, newStep(empty, 'steps', models).images], ['move', ['photo']]) // Never one that needs a clip
  assert.equal(newStep(empty, 'steps', {}).model, null)
  const begun = { ...empty, recipe: { steps: [{ model: 'draw', images: ['photo'] }] } }
  assert.deepEqual(newStep(begun, 'steps', models).images, ['step1'])
})

test('{{key}} goes to the cursor', () => {
  assert.deepEqual(insertAt('A hug in', 8, 8, '{{style}}'), { text: 'A hug in{{style}}', cursor: 17 })
  assert.equal(insertAt('A hug', 0, 1, '{{a}}').text, '{{a}} hug')
  assert.equal(insertAt('A hug', undefined, undefined, 'x').text, 'A hugx')
})

test('prices', () => {
  const effect = hug()
  setOptionPrice(effect, 'size', 'standard', 260)
  assert.equal(effect.credits, 260)
  setOptionPrice(effect, 'size', 'small', 150)
  assert.equal(effect.credits, 260)
  setPriced(effect, 'style')
  assert.deepEqual(effect.form.slice(1).map(piece => piece.options.map(option => option.credits)), [[260, 260], [null, null]])
  setPriced(effect, null)
  assert.ok(effect.form.slice(1).every(piece => piece.options.every(option => option.credits === null)))
  assert.equal(namedPrices(hug(), [{ option: 'small' }])[0].option, 'Small')
  assert.deepEqual(namedPrices(hug(), null), [])
  assert.deepEqual(shortPrice(hug(), [{ credits: 140, costMicros: 100000, percent: 58 }, { credits: 240, costMicros: 230000, percent: 62 }]), { text: '140 to 240 credits', cost: '$0.23', percent: 58 })
  assert.equal(shortPrice(hug(), []).text, '240 credits')
})

test('the state is the first that fits', () => {
  const effect = hug(), info = { live: true, changed: true, off: true, tested: false }
  assert.equal(stateOf(effect, null), null)
  assert.equal(stateOf(effect, info, true), 'off')
  assert.equal(stateOf(effect, { ...info, off: false }, true), 'problem')
  assert.equal(stateOf(effect, { ...info, off: false }), 'test')
  assert.equal(stateOf(effect, { live: true, changed: true, tested: true }), 'changed')
  assert.equal(stateOf({ ...effect, ready: false }, { live: true, tested: true }), 'changed')
  assert.equal(stateOf(effect, { live: true, tested: true }), 'live')
  assert.equal(stateOf(effect, { live: false, tested: true }), 'draft')
  assert.equal(stateOf({ recipe: null }, { live: false, tested: false }), 'draft')
})

test('groups like on Home, and nothing is left out', () => {
  const found = inGroups([{ id: 'b', group: 'Family', order: 2 }, { id: 'a', group: 'Family', order: 1 }, { id: 'c', group: 'Old' }, { id: 'd' }], ['Dance', 'Family'])
  assert.deepEqual(found.map(group => [group.name, group.effects.map(effect => effect.id)]), [['Family', ['a', 'b']], ['Old', ['c']], [null, ['d']]])
})

test('problems go to their part of the page', () => {
  const at = (where, what = 'x') => placeInEffect('hug', { where, what })
  assert.equal(at('Effect hug, step 1'), 'step:steps:1')
  assert.equal(at('Effect hug, backup, step 2'), 'step:backup:2')
  assert.equal(at('Effect hug, free, step 1'), 'step:free:1')
  assert.equal(at('Effect hug, form piece style'), 'piece:style')
  assert.equal(at('Effect hug, backup', 'only 40% is left at 40 credits when the backup is used'), 'backup')
  assert.equal(at('Effect hug, small', 'only 40% is left at 140 credits, the lowest is 60%'), 'price')
  assert.equal(at('Effect hug', 'only 40% is left at 140 credits, the lowest is 60%'), 'price')
  assert.equal(at('Effect hug', 'the title must have 1 to 28 characters'), 'names')
  assert.equal(at('Effect hug', 'the loop file is not uploaded'), 'sample')
  assert.equal(at('Effect hug', 'nobody has approved a real result of this recipe yet'), 'test')
  assert.equal(at('Effect hug', 'the user is asked for photo, but it is never used'), 'recipe')
  assert.equal(at('Effect hug', 'something quite new'), '')
  assert.equal(at('Effect hug-2', 'the title'), '')
  assert.equal(sayProblem({ what: 'the loop file is not uploaded' }), sayProblem({ what: 'the full file is not uploaded' }))
  assert.equal(sayProblem({ what: 'something new' }), 'Something new.')
  assert.equal(at('Effect hug, form piece size', 'its options make videos of 5 and 10 seconds, but the app shows 5 for all of them'), 'price')
  const effect = { form: [{ type: 'clip', v: 1, key: 'clip', label: 'Your clip' }, { type: 'photo', v: 1, key: 'photo', label: 'Your photo' }] }
  assert.match(sayProblem({ what: 'the user is asked for clip, but it is never used' }, 'video', effect), /Nothing uses “Your clip” yet\. Choose it at “Clip whose movement is copied”/)
  assert.match(sayProblem({ what: 'the user is asked for photo, but it is never used' }, 'video', effect), /“Your photo” yet\. Tick it at “Pictures it gets”/)
})

test('each thing to do is counted once', () => {
  const files = ['poster', 'large', 'loop', 'full'].map(name => ({ error: true, what: `the ${name} file is not uploaded` }))
  assert.deepEqual(todoLines(files, { kind: 'video' }), [{ text: 'Upload a video as the sample.', error: true }])
  assert.equal(todoLines(files.slice(2), { kind: 'video' }).length, 1)
  assert.deepEqual(todoLines([{ what: 'something new' }, { what: 'something new', error: true }], null), [{ text: 'Something new.', error: true }])
})

test('another kind and back', () => {
  const effect = { kind: 'image', seconds: 10, sound: 'music', form: [{ key: 'size', options: [{ id: 'a', seconds: 10 }, { id: 'b', seconds: 5 }] }] }, before = {}
  takeKind(effect, before)
  assert.deepEqual([effect.seconds, effect.sound, effect.form[0].options.map(option => option.seconds)], [null, null, [null, null]])
  effect.kind = 'video'
  takeKind(effect, before)
  assert.deepEqual([effect.seconds, effect.sound, effect.form[0].options.map(option => option.seconds)], [10, 'music', [10, 5]])
})

test('checks run one at a time and give the newest answer', async () => {
  const waiting = []
  const check = makeChecker(() => new Promise((resolve, reject) => waiting.push({ resolve, reject })))
  const first = check(), second = check(), third = check()
  assert.equal(waiting.length, 1)
  waiting[0].reject(new Error('old'))
  await new Promise(setImmediate)
  assert.equal(waiting.length, 2)
  waiting[1].resolve('new')
  assert.deepEqual(await Promise.all([first, second, third]), ['new', 'new', 'new'])
  const next = check()
  waiting[2].reject(new Error('wrong'))
  await assert.rejects(next, /wrong/)
  check()
  assert.equal(waiting.length, 4)
})

test('an empty effect', () => {
  const content = { effects: { hug: hug() }, media: { 'fx/gone/poster': {} }, models }
  assert.deepEqual(takenIds(content), ['hug', 'gone'])
  const effect = emptyEffect({ id: 'new', title: 'New', group: 'Family', kind: 'video' }, content)
  assert.deepEqual([effect.order, effect.credits, effect.seconds, effect.sound, effect.ready], [20, 240, 5, 'sound', false])
  assert.equal(effect.recipe.steps[0].model, 'move')
  assert.equal(emptyEffect({ id: 'x', kind: 'image' }, {}).recipe.steps[0].model, null)
  assert.deepEqual(Object.keys(recipeOf({ kind: 'image' })).sort(), ['backup', 'free', 'steps', 'texts', 'timeLimitSeconds', 'variants'])
})

test('what a test sends', () => {
  const effect = hug(), answers = firstAnswers(effect)
  assert.deepEqual(answers.options, { style: 'oil', size: 'standard' })
  assert.deepEqual(missingAnswers(effect, answers), { photo: 'Choose a photo.' })
  answers.photos.photo = 'a1'
  assert.deepEqual(missingAnswers(effect, answers), {})
  assert.deepEqual(testBody(effect, 'normal', answers), { effect: 'hug', steps: 'normal', photos: { photo: 'a1' }, options: { style: 'oil', size: 'standard' }, words: {}, switches: {} })
  effect.form.push({ type: 'words', key: 'name', optional: true, max: 3 }, { type: 'clip', v: 1, key: 'clip' })
  assert.deepEqual(Object.keys(missingAnswers(effect, answers)), ['clip'])
  answers.words.name = 'four'
  assert.match(missingAnswers(effect, answers).name, /At most 3/)
})

test('a start is never paid twice', async () => {
  const sent = [], answers = [Object.assign(new Error(), { status: 0 }), { id: 1 }, Object.assign(new Error(), { status: 409 }), { id: 2 }]
  let ids = 0
  const start = makeStarter(async body => { sent.push(body.id); const answer = answers.shift(); if (answer instanceof Error) throw answer; return answer }, () => ++ids)
  await start({ effect: 'hug' }).catch(() => {})
  await start({ effect: 'hug' }) // Nobody knew whether the first one began
  await start({ effect: 'hug' }).catch(() => {})
  await start({ effect: 'hug' })
  assert.deepEqual(sent, [1, 1, 2, 3])
})

test('words for a test', () => {
  const done = { state: 'done', steps: 'normal', isCurrent: true, verdict: null }
  assert.ok(canApprove(done))
  for (const change of [{ steps: 'free' }, { isCurrent: false }, { state: 'failed' }, { verdict: 'approved' }]) assert.ok(!canApprove({ ...done, ...change }))
  assert.equal(stateWords({ state: 'failed', reason: 'time-limit' }).line, 'It took too long.')
  assert.equal(stateWords({ state: 'failed', reason: 'file-broken' }).line, 'The result was a broken file.')
  assert.equal(stateWords({ state: 'refused', reason: 'result' }).line, 'The result was not allowed.')
  assert.equal(stateWords({ state: 'failed', reason: 'brand_new_code' }).line, 'Reason: brand_new_code')
  assert.equal(stateWords({ state: 'failed', reason: 'constructor' }).line, 'Reason: constructor')
  assert.equal(stateWords({ state: 'failed' }).line, '')
  assert.equal(stateWords({ ...done, verdict: 'approved' }).text, 'Approved')
  assert.match(stateWords({ ...done, isCurrent: false }).text, /Old/)
})
