import { beforeEach, test } from 'node:test'
import assert from 'node:assert/strict'
import { Event, all, press, texts } from './a-dom.mjs'
import { drafts } from '../../main/resources/static/admin/js/api.js'
import * as ui from '../../main/resources/static/admin/js/ui.js'

const content = {
  effects: { hug: { id: 'hug', title: 'Family Hug', group: 'Family', kind: 'video', ready: true, order: 1 }, dance: { id: 'dance', title: 'Happy Dance', group: 'Dance', kind: 'video', ready: false, order: 2 } },
  models: { turbo: { id: 'turbo', name: 'Turbo', shown: true } }, campaigns: { valentine: { id: 'valentine', name: 'Valentine’s Day', sections: [{ id: 'v-row' }] } },
  home: { groups: ['Dance', 'Family'], sections: [{ id: 'row' }] }, media: { 'fx/hug/poster': { id: 'fx/hug/poster', key: 'media/a.webp', type: 'image/webp', width: 9, height: 16, focus: 20 } }
}
let posted = []
globalThis.fetch = async (url, options) => {
  posted.push([options.method, url, options.body])
  const data = url.endsWith('/content/drafts') ? structuredClone(content) : url.includes('/focus') ? { ...content.media['fx/hug/poster'], ...JSON.parse(options.body) } : url.includes('/pictures') ? { id: decodeURIComponent(url.split('name=')[1]), key: 'media/new.webp', type: 'image/webp' } : null
  return { ok: true, status: 200, json: async () => ({ success: true, data }) }
}
await drafts.load()
const wait = (time = 0) => new Promise(resolve => setTimeout(resolve, time))
/** A field, and what it has reported. */
const field = (make, options) => {
  const said = []
  const box = make({ label: 'Name', onChange: value => said.push(value), ...options })
  document.body.append(box)
  return { box, said, input: box.querySelector('input, select, textarea') }
}
const problemOf = box => { const line = box.querySelector('.field-problem'); return line.hidden ? null : line.textContent }

beforeEach(() => { document.body.replaceChildren(); posted = [] })

test('text is only ever text', () => {
  const bad = '<img src=x onerror=alert(1)>'
  const node = ui.el('div', { class: 'a', data: { id: 1 }, aria: { label: bad, hidden: null }, style: { '--x': '1', top: '2px' } }, bad, null, false, [ui.el('b', { text: bad }), [undefined, 0]])
  assert.equal(node.textContent, bad + bad + '0')
  assert.equal(all(node, 'img').length, 0)
  assert.equal(node.getAttribute('aria-hidden'), null)
  assert.equal(node.style['--x'], '1')
})

test('a text field', () => {
  const { box, said, input } = field(ui.textField, { max: 5, value: 'abc', nullable: true, hint: 'Short' })
  assert.match(box.textContent, /2 left/)
  input.write('abcdefg')
  assert.match(box.textContent, /2 too many/)
  input.write('')
  assert.deepEqual(said, ['abcdefg', null])
  box.problem('Wrong')
  assert.equal(problemOf(box), 'Wrong')
  box.problem(null)
  assert.equal(problemOf(box), null)
  box.set('x')
  assert.equal(input.value, 'x')
  assert.equal(box.querySelector('label').htmlFor, input.id)
})

test('a number field reports only proper numbers', () => {
  const { box, said, input } = field(ui.numberField, { min: 1, max: 100, value: 5 })
  for (const text of ['', '1x', '0', '101', '2.5', '12']) input.write(text)
  assert.deepEqual(said, [12])
  input.write('-')
  assert.ok(problemOf(box))
  box.set(7)
  assert.equal(input.value, '7')
  assert.equal(problemOf(box), null)
  const cost = field(ui.numberField, { step: .001, nullable: true })
  cost.input.write('0,23')
  cost.input.write('')
  assert.deepEqual(cost.said, [.23, null])
})

test('switch, choice and checks', () => {
  const one = field(ui.switchField, { value: true })
  one.input.click()
  assert.deepEqual(one.said, [false])
  const options = [{ id: 'a', label: 'A' }, { id: 'b', label: 'B' }]
  const two = field(ui.choiceField, { options, value: 'gone' })
  assert.match(two.box.textContent, /gone \(not there any more\)/)
  all(two.box, 'input')[1].click()
  const three = field(ui.choiceField, { options, look: 'list', nullable: true, value: 'a' })
  three.input.write('')
  assert.deepEqual([two.said, three.said], [['b'], [null]])
  const four = field(ui.checksField, { options, value: ['b'] })
  all(four.box, 'input')[0].click()
  all(four.box, 'input')[1].click()
  assert.deepEqual(four.said, [['a', 'b'], ['a']])
})

test('colour and time', () => {
  const { box, said } = field(ui.colourField, { value: '#1a0b2e', against: '#ffffff' })
  assert.match(box.textContent, /Easy to read/)
  const input = box.querySelector('.is-colour')
  input.write('#ff')
  input.write('#FFF1EA')
  assert.match(box.textContent, /Hard to see/)
  assert.deepEqual(said, ['#fff1ea'])
  const time = field(ui.timeField, { value: '2027-02-07T00:00:00', nullable: true })
  assert.equal(time.input.value, '2027-02-07T00:00')
  time.input.write('2027-02-08T10:30')
  press(time.box, 'Name: take it away')
  assert.deepEqual(time.said, ['2027-02-08T10:30', null])
})

test('words', () => {
  const { box, said } = field(ui.wordsField, { max: 3, value: ['dog'], check: word => word === 'zzz' ? 'Finds nothing' : null })
  const input = box.querySelector('input')
  input.write('zzz')
  assert.equal(problemOf(box), 'Finds nothing')
  input.write('  old   photo ')
  input.dispatchEvent(new Event('keydown', { key: 'Enter' }))
  input.write('dog')
  press(box, 'Add')
  input.write('cat')
  press(box, 'Add')
  assert.equal(input.disabled, true)
  press(box, 'Remove dog')
  assert.deepEqual(said, [['dog', 'old photo'], ['dog', 'old photo', 'cat'], ['old photo', 'cat']])
})

test('words that are kept in another way than they are written', () => {
  const { box, said } = field(ui.wordsField, { value: [], tidy: word => word.toUpperCase(), say: word => `<${word}>`, check: word => word.length === 2 ? null : 'Two letters' })
  const input = box.querySelector('input')
  input.write('gb')
  press(box, 'Add')
  assert.deepEqual([said, texts(box, '.word span')], [[['GB']], ['<GB>']])
  input.write('Gb')
  assert.equal(problemOf(box), 'This word is there already.')
  input.write(' ')
  assert.equal(problemOf(box), null)
  press(box, 'Remove <GB>')
  assert.deepEqual(said.at(-1), [])
})

test('an effect is chosen from pictures with a search', async () => {
  const { box, said } = field(ui.effectField, { value: 'gone', nullable: true })
  assert.match(box.textContent, /gone \(not there any more\).*Missing/)
  press(box, 'Change')
  const dialog = document.querySelector('dialog')
  assert.deepEqual(texts(dialog, '.pick span:not(.poster)').filter(text => text !== 'Draft'), ['Happy Dance', 'Family Hug'])
  dialog.querySelector('input').write('hug')
  assert.equal(all(dialog, '.pick').length, 1)
  all(dialog, '.pick')[0].click()
  await wait()
  assert.deepEqual(said, ['hug'])
  assert.match(box.textContent, /Family Hug/)
  assert.equal(document.querySelector('dialog'), null)
})

test('several effects, in order', async () => {
  const { box, said } = field(ui.effectsField, { min: 2, max: 2, value: ['hug'] })
  assert.match(box.textContent, /1 of 2 to 2/)
  press(box, 'Add effects')
  all(document.querySelector('dialog'), '.pick').find(pick => pick.textContent.includes('Happy Dance')).click()
  press(document.querySelector('dialog'), 'Done')
  await wait()
  press(box, 'Move Happy Dance up')
  press(box, 'Remove Family Hug')
  assert.deepEqual(said, [['hug', 'dance'], ['dance', 'hug'], ['dance']])
})

test('groups and links', () => {
  const group = field(ui.groupField, { value: 'Old group' })
  assert.match(group.box.textContent, /Old group \(not there any more\)/)
  const link = field(ui.linkField, { value: 'group:Family' })
  const selects = () => all(link.box, 'select')
  selects()[1].write('Dance')
  selects()[0].write('page')
  selects()[1].write('library')
  assert.deepEqual(link.said, ['group:Dance', 'page:library'])
})

test('a list that can be put in order', () => {
  let removed = null
  const moved = []
  const list = ui.sortable({ items: ['a', 'b', 'c'], id: item => item, name: item => item, draw: item => ui.el('b', { text: item }), onMove: items => moved.push(items.join('')), onRemove: item => { removed = item } })
  document.body.append(list)
  press(list, 'Move a down')
  press(list, 'Move c up')
  assert.equal(all(list, 'button').find(button => button.getAttribute('aria-label') === 'Move b up').disabled, true)
  press(list, 'Remove c')
  assert.deepEqual([moved, removed], [['bac', 'bca'], 'c'])
  assert.match(list.textContent, /c is now number 2 of 3/)
  list.set(['x'])
  assert.deepEqual(texts(list, 'b'), ['x'])
})

test('with the keyboard: at the end of the list one more Enter does not move it back', () => {
  const moved = []
  const list = ui.sortable({ items: ['a', 'b', 'c'], id: item => item, name: item => item, draw: item => ui.el('b', { text: item }), onMove: items => moved.push(items.join('')) })
  document.body.append(list)
  const arrow = words => all(list, 'button').find(button => button.getAttribute('aria-label') === words)
  arrow('Move c up').focus()
  arrow('Move c up').click()
  assert.ok(document.activeElement === arrow('Move c up'))
  arrow('Move c up').click()
  document.activeElement.click()
  assert.deepEqual(moved, ['acb', 'cab'])
  assert.equal(document.activeElement.dataset.id, 'c', 'the row itself, from where Tab goes on')
})

test('a word that was typed but not added says so', () => {
  const { box, said, input } = field(ui.wordsField, { value: ['dog'] })
  input.write('cat')
  assert.equal(problemOf(box), null, 'not while somebody writes')
  input.dispatchEvent(new Event('blur'))
  assert.match(problemOf(box), /“cat” is not added yet/)
  press(box, 'Add')
  assert.equal(problemOf(box), null)
  assert.deepEqual(said, [['dog', 'cat']])
  input.write('')
  input.dispatchEvent(new Event('blur'))
  assert.equal(problemOf(box), null)
})

test('what is chosen already is seen first', () => {
  const { box } = field(ui.effectsField, { min: 1, max: 3, value: ['hug'] })
  press(box, 'Add effects')
  assert.deepEqual(all(document.querySelector('dialog'), '.pick').map(pick => [pick.querySelector('span:not(.poster)').textContent, pick.getAttribute('aria-pressed')]), [['Family Hug', 'true'], ['Happy Dance', 'false']])
})

test('a question that only tells something has one button', async () => {
  const told = ui.ask({ title: 'Used', yes: 'OK', no: null })
  assert.deepEqual(texts(document.querySelector('dialog'), 'button'), ['OK'])
  press(document.querySelector('dialog'), 'OK')
  await told
})

test('questions', async () => {
  const yes = ui.ask({ title: 'Really?', yes: 'Do it' })
  press(document.querySelector('dialog'), 'Do it')
  assert.equal(await yes, true)
  const no = ui.ask({ title: 'Really?' })
  document.querySelector('dialog').close()
  assert.equal(await no, false)
  const name = ui.askText({ title: 'Name', max: 5, check: text => text === 'bad' ? 'Not this' : null })
  const dialog = document.querySelector('dialog'), input = dialog.querySelector('input')
  for (const text of ['', 'bad', 'too long']) {
    input.write(text)
    press(dialog, 'Save')
    assert.ok(dialog.isConnected, text)
  }
  input.write(' good ')
  press(dialog, 'Save')
  assert.equal(await name, 'good')
})

test('a button waits for its work and shows what went wrong', async () => {
  let count = 0, let1
  const button = ui.button('Save', () => { count++; return new Promise((resolve, reject) => { let1 = reject }) })
  document.body.append(button)
  button.click()
  button.click()
  assert.equal(count, 1)
  assert.ok(button.classList.contains('is-busy'))
  let1(Object.assign(new Error('x'), { text: 'It did not work.' }))
  await wait()
  assert.ok(!button.classList.contains('is-busy'))
  assert.match(document.querySelector('.toasts').textContent, /It did not work\./)
})

test('problems lead to their place', () => {
  globalThis.location = { hash: '#/effects' }
  const box = ui.problemsBox([{ error: false, where: 'Section v-row', what: 'it is over' }, { error: true, where: 'Effect hug, step 1', what: 'no prompt' }, { error: true, where: 'Else', what: 'odd' }])
  assert.deepEqual(texts(box, 'li').map(text => text.replace(/^(Problem|Warning)\. /, '')), ['Family Hug, step 1: no prompt', 'Else: odd', 'Section v-row: it is over'])
  assert.deepEqual(all(box, 'a').map(link => link.href), ['#/effects/hug', '#/festivals/valentine'])
})

test('problems name things as the page does', () => {
  globalThis.location = { hash: '' }
  const { sections } = drafts.now().home
  sections.push({ id: 'compare', type: 'compare', v: 1, data: { title: 'Look at this' } })
  drafts.find('effects', 'hug').form = [{ type: 'choice', key: 'colourOfTheRoses', label: 'Colour of the roses', options: [{ id: 'red', label: 'Deep red' }] }, { type: 'switch', key: 'hat', label: 'With a hat' }]
  const say = (where, what) => ui.problemsBox([{ error: true, where, what }]).querySelector('a').textContent
  assert.equal(say('Section compare', 'effect is missing'), 'Look at this (Before and after): Effect is missing')
  assert.equal(say('Section compare', 'items needs 2 to 12 effects'), 'Look at this (Before and after): Choose 2 to 12 effects')
  assert.equal(say('Section compare', 'there is no ready effect dance'), 'Look at this (Before and after): “Happy Dance” is not ready')
  assert.equal(say('Section compare', 'there is no ready effect gone'), 'Look at this (Before and after): the effect “gone” is not there any more')
  assert.equal(say('Effect hug, step 1', 'there is no text for colourOfTheRoses red'), 'Family Hug, step 1: there is no text for “Colour of the roses”, “Deep red”')
  assert.equal(say('Effect hug, step 1', 'there is no text for hat true'), 'Family Hug, step 1: there is no text for “With a hat” when it is on')
  assert.equal(say('Festival valentine', 'its look overlaps with valentine'), 'Valentine’s Day: its look overlaps with “Valentine’s Day”')
  drafts.now().home.seasons = [{ id: 'xmas', name: 'Christmas', windows: [] }]
  assert.equal(say('Festival valentine', 'it shows dance on days or in countries that are outside its season xmas'), 'Valentine’s Day: it shows “Happy Dance” on days or in countries that are outside its season “Christmas”')
  assert.equal(say('Effect hug', 'its season xmas is over everywhere, so nobody can see this effect any more'), 'Family Hug: its season “Christmas” is over everywhere, so nobody can see this effect any more')
  assert.equal(say('Effect hug', 'there is no season gone'), 'Family Hug: there is no season “gone”')
  assert.equal(say('Effect hug', 'a video of a pet needs the check no-face'), 'Family Hug: a video of a pet needs the check “No person in a photo of a pet or a thing”')
  assert.equal(say('Home, season xmas', 'it has no dates'), 'Home, season Christmas: it has no dates')
  delete drafts.now().home.seasons
  sections.pop()
})

test('a picture is uploaded and its focus chosen', async () => {
  const { box, said } = field(ui.pictureField, { folder: 'My Banner', nullable: true, value: 'fx/hug/poster' })
  box.querySelector('.focus-box').dispatchEvent(new Event('click', { clientY: 33 }))
  await wait(10)
  assert.deepEqual(JSON.parse(posted[0][2]), { name: 'fx/hug/poster', focus: 33 })
  assert.equal(drafts.find('media', 'fx/hug/poster').focus, 33)
  press(box, 'Change picture')
  const input = all(box, 'input').find(one => one.type === 'file')
  input.files = [{ name: 'Rose Header.JPG' }]
  input.dispatchEvent(new Event('change'))
  await wait(10)
  assert.match(said[0], /^pic\/my-banner\/rose-header-[a-z0-9]+$/)
  assert.ok(drafts.find('media', said[0]))
  press(box, 'Take it away')
  assert.equal(said[1], null)
})

test('the other parts can be drawn', () => {
  const nodes = [
    ui.pageHead('Title', { back: '#/x', line: 'Line', actions: [ui.button('A')] }), ui.card('Card', 'text'), ui.card(null), ui.notice('bad', 'Text', ui.button('B')), ui.empty('Nothing'), ui.badge('Live', 'good'),
    ui.table(['A', 'B'], [[1, null], ['x', ui.badge('y')]]), ui.split(ui.el('p'), ui.el('p')), ui.unknownBox('Clip', { a: 1 }), ui.priceView([{ option: null, credits: 200, costMicros: 230000, percent: 55 }]), ui.priceView([]),
    ui.effectPicture(null), ui.effectPicture(content.effects.hug, { small: true }), ui.mediaView(null), ui.mediaView({ key: 'a', type: 'video/mp4' }, { play: true }), ui.problemsBox([]), ui.icon('nothing')
  ]
  assert.ok(nodes.every(node => node.tagName))
  let chosen = null
  const bar = ui.tabs([{ id: 'a', label: 'A', count: 3 }, { id: 'b', label: 'B' }], 'a', id => { chosen = id })
  press(bar, 'B')
  assert.equal(chosen, 'b')
  assert.equal(all(bar, 'button')[1].getAttribute('aria-selected'), 'true')
})
