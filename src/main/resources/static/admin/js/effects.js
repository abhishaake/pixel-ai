// The effects: the list, a new one, and the page of one effect. Questions, steps and tests have files of their own.
import { api, drafts, query, session } from './api.js'
import { ask, badge, button, card, checksField, choiceField, effectField, effectPicture, el, empty, fileButton, focusPicture, go, groupField, icon, mediaView, notice, numberField, pageHead, plural, showError, slug, split, switchField, tabs, textField, toast, unknownFields, unknownBox, usd, wordsField } from './ui.js'
import { effectPhone, findEffects, fromDrafts } from './phone.js'
import { formOf, formPart, isClip, optionsOf } from './effect-form.js'
import { CHECKS, sayDay, sayLastDay, sayWhat } from './home-rules.js'
import { backupPart, freePart, newStep, pricePart, recipePart, setLength } from './effect-recipe.js'
import { momentField, open as openTest, uploadSample } from './effect-test.js'

const NEW = '-new' // No effect can be called that: an id never begins with a line
const EFFECT_FIELDS = ['id', 'ready', 'order', 'title', 'line', 'group', 'kind', 'credits', 'seconds', 'sound', 'adultsOnly', 'sameFrame', 'free', 'still', 'season', 'checks', 'search', 'form', 'recipe', 'testedRecipe', 'testedAt', 'updated']

// ---- Without a page

const STATES = {
  off: { label: 'Off', kind: 'bad' }, problem: { label: 'Problem', kind: 'bad' }, test: { label: 'Needs a test', kind: 'warn' }, changed: { label: 'Changed', kind: 'info' },
  draft: { label: 'Draft', kind: 'quiet' }, live: { label: 'Live', kind: 'good' }
}

/** The first that fits. info: the line of /content/overview, null while it is not there yet. */
export function stateOf (effect, info, hasProblem = false) {
  if (!info) return null
  if (info.off) return 'off'
  if (hasProblem) return 'problem'
  if (!info.tested && effect.recipe?.steps?.length) return 'test'
  if (info.live && (info.changed || !effect.ready)) return 'changed'
  return info.live ? 'live' : 'draft'
}

/** Groups as on Home, then those that Home does not have, and at the end the effects without one. */
export function inGroups (effects, groups = []) {
  const others = [...new Set(effects.map(effect => effect.group).filter(name => name && !groups.includes(name)))].sort()
  return [...groups, ...others, null].map(name => ({
    name, effects: effects.filter(effect => (effect.group || null) === name).sort((a, b) => (a.order ?? 0) - (b.order ?? 0) || (a.id < b.id ? -1 : 1))
  })).filter(group => group.effects.length)
}

/** The page never counts money itself: these are the prices of the server in short. */
export function shortPrice (effect, prices) {
  if (!prices?.length) return { text: `${effect.credits ?? 0} credits`, percent: null }
  const lowest = prices.reduce((a, b) => b.percent < a.percent ? b : a), credits = prices.map(price => price.credits)
  const least = Math.min(...credits), most = Math.max(...credits)
  return { text: `${least === most ? least : `${least} to ${most}`} credits`, cost: usd(Math.max(...prices.map(price => price.costMicros))), percent: lowest.percent }
}

const WHAT = [
  [/^there is no group/, 'names'], [/^the (title|line) must/, 'names'], [/file (is not uploaded|has the wrong type)$/, 'sample'], [/sameFrame|^a video needs its length|^sound must/, 'sample'],
  [/^kind must/, 'names'], [/^only one (form piece|clip)|^an effect with a clip needs/, 'form'], [/music/, 'music'],
  [/^there is no season|^its season|can have still$|the check |adults only$/, 'more'], [/but it is never used$/, 'recipe'], [/^it has no recipe|^the time limit|^a variant/, 'recipe'],
  [/^the free picture/, 'free'], [/% is left|normal price/, 'price'], [/^nobody has approved/, 'test']]

/** To which part of the page a problem of this effect belongs. '' when no part fits: then it stands at the top. */
export function placeInEffect (id, { where = '', what = '' }) {
  const rest = where === `Effect ${id}` ? '' : where.startsWith(`Effect ${id}, `) ? where.slice(`Effect ${id}, `.length) : null
  if (rest === null) return ''
  const step = /^(?:(backup|free), )?step (\d+)$/.exec(rest)
  if (step) return `step:${step[1] ?? 'steps'}:${step[2]}`
  if (rest.startsWith('form piece ') && /^option .* seconds, but|^its options make|^either every option has seconds|can have seconds$|^the effect says/.test(what)) return 'price'
  if (rest.startsWith('form piece ')) return 'piece:' + rest.slice('form piece '.length)
  if (['backup', 'free'].includes(rest)) return rest
  return WHAT.find(([words]) => words.test(what))?.[1] ?? (rest ? 'price' : '')
}

/** The words of the server in the words of this page. effect: the names of its questions and answers */
export function sayProblem ({ what = '' }, kind, effect = null) {
  if (/^the (poster|large) file is not uploaded$/.test(what)) return `Upload a ${kind === 'video' ? 'video' : 'picture'} as the sample.`
  if (/^the (loop|full) file is not uploaded$/.test(what)) return 'This effect makes a video, so its sample must be a video.'
  if (/^it has sameFrame but/.test(what)) return 'Upload the picture from before, or switch “shows the same scene” off.'
  if (/^nobody has approved/.test(what)) return 'Make a test and approve its result.'
  if (/^the prompt is empty/.test(what)) return 'The prompt is empty. Write what the AI should do.'
  if (/^it has no recipe/.test(what)) return 'Add the first step.'
  if (/^it promises music/.test(what)) return 'The user hears music, but none is chosen. Choose it at “How it is made”, or change “The user hears”.'
  if (/^a video of a pet needs the check/.test(what)) return `Tick “${CHECKS['no-face']}”, or somebody sends a person as the pet.`
  if (/^only a picture can have still/.test(what)) return 'This effect makes a video, so switch “No video from this picture” off.'
  const [, unused] = /^the user is asked for (\S+), but it is never used$/.exec(what) ?? []
  const file = unused && formOf(effect).find(piece => piece.key === unused)
  if (file) return `Nothing uses “${file.label || unused}” yet. ${isClip(file) ? 'Choose it at “Clip whose movement is copied” in a step. Not every AI model has that.' : 'Tick it at “Pictures it gets” in a step.'}`
  if (/^its options make videos of/.test(what)) return `Its options${what.slice('its options'.length)}. Switch on “Each of them has its own length”.`
  if (/but it is never used$/.test(what)) return `${what[0].toUpperCase()}${what.slice(1)}. Tick it at “Pictures it gets” in a step.`
  const words = sayWhat(what, drafts.now(), effect)
  return words ? `${words[0].toUpperCase()}${words.slice(1)}${/[.!?]$/.test(words) ? '' : '.'}` : ''
}

/** Each thing to do once: [{text, error}]. A missing sample is one thing, although it is four files. */
export function todoLines (problems, effect) {
  const lines = new Map()
  for (const problem of problems) {
    const text = sayProblem(problem, effect?.kind, effect)
    lines.set(text, { text, error: !!problem.error || !!lines.get(text)?.error })
  }
  const all = [...lines.values()], [none, wrong] = ['the poster file is not uploaded', 'the loop file is not uploaded'].map(what => sayProblem({ what }, effect?.kind))
  return lines.has(none) ? all.filter(({ text }) => text !== wrong) : all
}

/** Asks one at a time. Whoever asks meanwhile gets the answer that was asked for last. */
export function makeChecker (askServer) {
  let running = null, isAgain = false
  const run = async () => {
    for (;;) {
      isAgain = false
      try {
        const answer = await askServer()
        if (!isAgain) return answer
      } catch (error) {
        if (!isAgain) throw error
      }
    }
  }
  return () => {
    if (running) isAgain = true
    else running = run().finally(() => { running = null })
    return running
  }
}

/** Ids that cannot be used again. Also those of files, or a new effect would begin with the pictures of an old one. */
export function takenIds (content) {
  return [...new Set([...Object.keys(content?.effects ?? {}), ...Object.keys(content?.media ?? {}).filter(name => name.startsWith('fx/')).map(name => name.split('/')[1])])]
}

export function emptyEffect ({ id, title, group, kind }, content) {
  const others = Object.values(content?.effects ?? {}), models = content?.models ?? {}
  const prices = others.filter(effect => effect.kind === kind).map(effect => effect.credits).sort((a, b) => a - b)
  const effect = {
    id, ready: false, order: Math.max(0, ...others.filter(one => one.group === group).map(one => one.order ?? 0)) + 10, title, line: null, group, kind,
    credits: prices[Math.floor(prices.length / 2)] ?? (kind === 'video' ? 240 : 45), seconds: null, sound: null, adultsOnly: false, sameFrame: false, free: false, search: [],
    form: [{ type: 'photo', v: 1, key: 'photo', label: 'Your photo', hint: '1 photo with a clear face', subject: 'person', frame: 'face', max: null, optional: null, options: null }],
    recipe: { steps: [], backup: [], free: [], variants: [], texts: {}, timeLimitSeconds: kind === 'video' ? 480 : 180 }
  }
  effect.recipe.steps.push(newStep(effect, 'steps', models))
  const [step] = effect.recipe.steps, tier = models[step.model]?.tiers?.find(one => one.id === step.tier)
  if (kind === 'video') Object.assign(effect, { seconds: tier?.seconds ?? 5, sound: tier?.sound ? 'sound' : null })
  return effect
}

// ---- The list

const view = { text: '', state: 'all' } // Stays while the page is open, so going back finds the same list

async function openList (root) {
  const content = drafts.now()
  const holder = el('div', { class: 'stack' }), filters = el('div')
  let overview = null, wrong = new Set(), isClosed = false
  const stateFor = effect => stateOf(effect, overview?.effects?.[effect.id], wrong.has(effect.id))
  /** One that nobody wants to publish yet, whatever else is to do in it. */
  const isDraft = effect => !!overview && !effect.ready && !overview.effects?.[effect.id]?.live
  const isIn = (effect, state) => stateFor(effect) === state || state === 'draft' && isDraft(effect)

  const line = effect => {
    const prices = overview?.effects?.[effect.id]?.prices
    const state = STATES[stateFor(effect)], price = { ...shortPrice(effect, prices), isSeveral: prices?.length > 1 }
    return el('a', { class: 'e-line', href: `#/effects/${effect.id}` }, effectPicture(effect, { small: true }),
      el('span', { class: 'fill' }, el('span', { class: 'strong e-block', text: effect.title || effect.id }), el('span', { class: 'muted small e-block', text: effect.line ?? '' }),
        el('span', { class: 'small e-block' }, price.text, price.percent === null ? null : [`, costs ${price.isSeveral ? 'up to ' : ''}${price.cost}, `, el('span', { class: price.percent < 60 ? 'bad strong' : 'good', text: `${price.isSeveral ? 'at least ' : ''}${price.percent}% left` })])),
      isDraft(effect) && stateFor(effect) !== 'draft' ? badge(STATES.draft.label, STATES.draft.kind) : null, state ? badge(state.label, state.kind) : null)
  }

  const draw = () => {
    const all = Object.values(content.effects)
    const text = view.text.trim(), ids = text ? new Set(findEffects(fromDrafts(content), text)) : null
    // Also by id, because a half-written one can have no name
    const found = ids ? all.filter(effect => ids.has(effect.id) || effect.id.includes(text.toLowerCase())) : all
    const count = state => found.filter(effect => isIn(effect, state)).length
    if (overview) {
      filters.replaceChildren(tabs([{ id: 'all', label: 'All', count: found.length }, ...Object.entries(STATES).filter(([id]) => count(id) || view.state === id).map(([id, { label }]) => ({ id, label, count: count(id) }))],
        view.state, state => { view.state = state; drawList(found) }))
    }
    drawList(found)
  }
  const drawList = found => {
    const shown = overview && view.state !== 'all' ? found.filter(effect => isIn(effect, view.state)) : found
    holder.replaceChildren(...inGroups(shown, content.home?.groups ?? []).map(({ name, effects }) => card(`${name ?? 'No group'} (${effects.length})`, el('div', { class: 'e-lines' }, effects.map(line)))))
    if (!shown.length) holder.append(empty(Object.keys(content.effects).length ? 'No effect found.' : 'There are no effects yet.'))
  }

  const search = el('input', { type: 'search', class: 'input', placeholder: 'Search effects', value: view.text, aria: { label: 'Search effects' }, on: { input: () => { view.text = search.value; draw() } } })
  root.append(pageHead('Effects', { line: plural(Object.keys(content.effects).length, 'effect'), actions: [button('New effect', () => go(`#/effects/${NEW}`), { kind: 'main', icon: 'add' })] }), search, filters, holder)
  draw()

  // The list is there at once. What the server has to work out comes later
  const problems = api.get('/content/preview').then(preview => {
    wrong = new Set((preview?.problems ?? []).filter(problem => problem.error).map(problem => /^Effect ([a-z0-9-]+)/.exec(problem.where)?.[1]).filter(Boolean))
  })
  Promise.allSettled([api.get('/content/overview').then(answer => { overview = answer; if (!isClosed) draw() }), problems]).then(([first]) => {
    if (isClosed) return
    if (first.status === 'rejected') return root.insertBefore(notice('warn', `States and costs are missing. ${first.reason?.text ?? ''}`), filters)
    draw()
  })
  return () => { isClosed = true }
}

// ---- A new effect

function openNew (root, from) {
  const content = drafts.now()
  const state = { title: '', from: drafts.find('effects', from) ? from : null, way: 'copy', kind: 'video', group: null }
  const idOf = () => slug(state.title, takenIds(drafts.now()))
  const says = el('p', { class: 'muted small', role: 'status' }), holder = el('div', { class: 'stack' })
  const name = textField({ label: 'Name', max: 28, placeholder: 'Such as Valentine Card', onChange: title => { state.title = title; name.problem(null); sayId() } })
  const sayId = () => { says.textContent = state.title.trim() ? `Its short name inside the system will be “${idOf()}”. That never changes, also when you change the name later.` : 'You can change the name later.' }

  const isRight = () => {
    const title = state.title.trim()
    name.problem(!title ? 'Please write a name.' : title.length > 28 ? 'At most 28 letters.' : null)
    if (!title || title.length > 28) name.querySelector('input').focus()
    return !!title && title.length <= 28
  }
  let unsure = null // A copy that was asked for, but no answer came
  const make = async work => {
    if (!isRight()) return
    const id = idOf()
    try {
      await work(id, state.title.trim())
    } catch (error) {
      if (error.code !== 'there') throw error
      await drafts.load(true)
      sayId()
      return toast('Somebody else just used this name. Please press again.')
    }
    go(`#/effects/${id}`)
  }
  const copy = async (id, title) => {
    const wish = JSON.stringify([id, title, state.from])
    await drafts.flush() // The server copies what is saved
    // The first try may have arrived, and then there is nothing left to do
    if (unsure === wish) await drafts.load(true)
    if (unsure === wish && drafts.find('effects', id)?.title === title) return
    try {
      await api.post(`/content/effects/${state.from}/copy`, { id, title })
    } catch (error) {
      unsure = !error.status || error.status >= 500 ? wish : null
      throw error
    }
    await drafts.load(true) // Its pictures are new too
  }
  const ways = {
    copy: () => [el('p', { class: 'muted small', text: 'You get its questions, steps, prompts and sample, and change what is different. This is the easy way.' }),
      effectField({ label: 'Copy from', value: state.from, onChange: id => { state.from = id } }),
      el('div', { class: 'row' }, button('Make the copy', () => {
        if (!state.from) return toast('Please choose an effect to copy.')
        return make(copy)
      }, { kind: 'main', icon: 'copy' }))],
    empty: () => [el('p', { class: 'muted small', text: 'You write the prompts yourself. It begins with one photo and one step.' }),
      choiceField({ label: 'It makes', value: state.kind, options: [{ id: 'video', label: 'A video' }, { id: 'image', label: 'A picture' }], onChange: kind => { state.kind = kind } }),
      groupField({ label: 'Group', value: state.group, onChange: group => { state.group = group } }),
      el('div', { class: 'row' }, button('Start', () => {
        if (!state.group) return toast('Please choose a group.')
        return make((id, title) => drafts.add('effects', emptyEffect({ id, title, group: state.group, kind: state.kind }, content)))
      }, { kind: 'main', icon: 'add' }))]
  }
  const draw = way => { state.way = way; holder.replaceChildren(...ways[way]()) }
  sayId()
  draw('copy')
  root.append(pageHead('New effect', { back: '#/effects' }), card(null, name, says), card(null, tabs([{ id: 'copy', label: 'Copy one that is close' }, { id: 'empty', label: 'Start empty' }], 'copy', draw), holder))
}

// ---- The page of one effect

let rules = null // The same for all effects

/**
 * What the parts of the page share:
 * effect()            the draft as it is now
 * change(fn)          changes it, and saves it a little later
 * redraw(without)     draws the parts again, after something changed that others name. Not the one in which somebody writes
 * redrawTexts()       only the texts for the AI, when they would look different
 * slot(name)          a place for the problems of this name, see placeInEffect
 */
async function openEffect (root, id) {
  const [who] = await Promise.all([session().catch(() => null), rules ? null : api.get('/content/rules').then(answer => { rules = answer }, () => {})])
  const effect = () => drafts.find('effects', id)
  let problems = [], info = null, isClosed = false, phoneTimer = null

  const page = {
    id, effect, rules: () => rules,
    change: fn => drafts.change('effects', id, fn),
    slot: name => { const node = el('div', { data: { slot: name } }); fill(node); return node },
    redraw: without => Object.entries(parts).forEach(([name, part]) => name === without ? null : part.draw?.()),
    redrawTexts: () => parts.steps.drawTexts()
  }
  const { change } = page

  // ---- Problems beside what they belong to

  const listOf = found => todoLines(found, effect()).map(({ text, error }) => el('li', { class: error ? 'is-error' : 'is-warning' },
    icon('warn'), el('span', { class: 'for-ears', text: error ? 'Problem. ' : 'Warning. ' }), el('span', { text })))
  const fill = node => {
    const found = problems.filter(problem => placeInEffect(id, problem) === node.dataset.slot)
    node.hidden = !found.length
    node.replaceChildren(...found.length ? [el('ul', { class: 'problems' }, listOf(found))] : [])
  }
  const showProblems = () => {
    const slots = [...root.querySelectorAll('[data-slot]')]
    slots.forEach(fill)
    const known = new Set(slots.map(node => node.dataset.slot))
    const left = problems.filter(problem => !known.has(placeInEffect(id, problem)))
    top.hidden = !left.length
    top.replaceChildren(...left.length ? [el('ul', { class: 'problems' }, listOf(left))] : [])
  }

  // ---- Checking after each save

  const checker = makeChecker(() => api.get('/content/check' + query({ part: 'effects', id })))
  const check = () => {
    parts.price.waits(true)
    return checker().then(answer => {
      if (isClosed) return answer
      problems = answer?.problems ?? []
      if (info) Object.assign(info, { tested: answer?.tested ?? info.tested })
      showProblems()
      parts.price.prices(answer)
      parts.price.waits(false)
      checkFailed.replaceChildren()
      showState()
      return answer
    })
  }
  const checkQuietly = () => check().catch(error => {
    if (isClosed) return
    parts.price.waits(false)
    checkFailed.replaceChildren(notice('warn', `The check did not work. ${error.text ?? ''}`, button('Check again', checkQuietly, { small: true })))
  })

  // ---- The top: the name, the state and the large switch

  const top = el('div', { hidden: true }), checkFailed = el('div'), stateLine = el('div', { class: 'row' }), readySays = el('div')
  const errorsOf = list => list.filter(problem => problem.error)
  const showState = () => {
    const now = effect()
    if (!now) return
    const errors = errorsOf(todoLines(problems, now)), state = STATES[stateOf(now, info, now.ready && errors.length > 0)]
    stateLine.replaceChildren(...[state ? badge(state.label, state.kind) : null,
      info?.off ? el('span', { class: 'small', text: 'Switched off for everybody. Switch it on again on the page Health.' }) : null,
      info?.live && !now.ready ? el('span', { class: 'small', text: 'It is in the app now. The next Publish takes it out.' }) : null].filter(Boolean))
    readySays.replaceChildren(now.ready && errors.length ? notice('bad', `This effect has ${plural(errors.length, 'problem')}. While it is ready, that stops every Publish.`)
      : !now.ready && errors.length ? el('p', { class: 'muted small', text: `${plural(errors.length, 'thing')} to do before it can be ready. Each stands beside what it is about.` }) : '')
  }
  const ready = switchField({
    label: 'Ready to publish', hint: 'While this is off, it stays a draft and the next Publish leaves it out', value: effect().ready, onChange: async isOn => {
      if (!isOn) { change(draft => { draft.ready = false }); return showState() }
      const input = ready.querySelector('input')
      input.disabled = true
      try {
        await drafts.flush()
        const errors = errorsOf(todoLines((await check())?.problems ?? [], effect()))
        if (errors.length) {
          ready.set(false)
          toast(`Not ready yet: ${plural(errors.length, 'problem')}. They stand beside the fields.`)
        } else change(draft => { draft.ready = true })
      } catch (error) {
        ready.set(false)
        showError(error)
      } finally {
        input.disabled = false
        showState()
      }
    }
  })

  const parts = {
    names: namesPart(page), sample: samplePart(page, who), form: formPart(page), steps: recipePart(page), price: pricePart(page), search: searchPart(page),
    free: freePart(page), backup: backupPart(page), more: morePart(page, () => info)
  }
  const phone = effectPhone({ files: fromDrafts(drafts.now()), id })
  const drawPhone = () => {
    clearTimeout(phoneTimer)
    phoneTimer = setTimeout(() => { if (!isClosed && effect()) phone.set({ files: fromDrafts(drafts.now()) }) }, 120)
  }

  const head = pageHead(effect().title || id, {
    back: '#/effects', line: `Short name: ${id}`,
    actions: [button('Test', () => go(`#/effects/${id}/test`), { icon: 'play' }), button('Copy', () => go(`#/effects/${NEW}/${id}`), { icon: 'copy' })]
  })
  const rest = unknownFields(effect(), EFFECT_FIELDS)
  root.append(head, split([
    card(null, stateLine, ready, readySays, page.slot('test'), top, checkFailed), parts.names.node, parts.sample.node, parts.form.node, parts.steps.node, parts.price.node, parts.search.node,
    card('More', parts.free.node, parts.backup.node, parts.more.node, rest ? unknownBox('Something more', rest) : null)], phone))
  showState()

  const stop = drafts.on(({ type, part, id: name }) => {
    const isMine = part === 'effects' && name === id
    if (type === 'saved' && isMine) {
      if (info?.live) info.changed = true
      checkQuietly()
    }
    if (type !== 'changed' || !effect()) return
    if (isMine) {
      head.querySelector('h1').textContent = effect().title || id
      ready.set(effect().ready)
      drawPhone()
    }
    if (part === 'media' && name.startsWith(`fx/${id}/`)) { drawPhone(); checkQuietly() }
  })
  checkQuietly()
  api.get('/content/overview').then(answer => {
    if (isClosed) return
    info = answer?.effects?.[id] ?? { live: false, changed: false, off: false, tested: false }
    showState()
  }).catch(() => {}) // Only the badge is missing then
  return () => { isClosed = true; clearTimeout(phoneTimer); stop() }
}

function namesPart ({ effect, change, slot }) {
  const { title, line, group } = effect()
  return {
    node: card('Name', textField({ label: 'Name', max: 28, value: title, onChange: now => change(draft => { draft.title = now }) }),
      textField({ label: 'Line under the name', max: 60, value: line, onChange: now => change(draft => { draft.line = now }) }),
      groupField({ label: 'Group', value: group, onChange: now => change(draft => { draft.group = now }) }), slot('names'))
  }
}

/**
 * A video has a length, and a picture has not. Only a picture can be one that is never made into a video.
 * before: what was taken away, for somebody who comes back to the other kind
 */
export function takeKind (effect, before = {}) {
  const options = formOf(effect).flatMap(piece => optionsOf(piece).map(option => [`${piece.key} ${option.id}`, option]))
  if (effect.kind === 'video') {
    before.still = effect.still
    effect.seconds ??= before.seconds ?? 5
    effect.sound ??= before.sound ?? null
    if (effect.still) effect.still = false
    options.forEach(([name, option]) => { if (before.lengths?.[name]) option.seconds = before.lengths[name] })
    return
  }
  Object.assign(before, { seconds: effect.seconds, sound: effect.sound, lengths: Object.fromEntries(options.filter(([, option]) => option.seconds).map(([name, option]) => [name, option.seconds])) })
  Object.assign(effect, { seconds: null, sound: null, still: before.still ?? effect.still })
  options.forEach(([, option]) => { if (option.seconds) option.seconds = null })
}

const SOUNDS = [{ id: 'sound', label: 'Sound' }, { id: 'music', label: 'Music' }]

function samplePart (page, who) {
  const { id, effect, change } = page
  const holder = el('div', { class: 'stack' })
  let moment = 'start', length = null
  const otherKind = {}
  const upload = what => async file => { if (await uploadSample(id, file, { what, moment })) { show(); page.redraw('sample') } }
  const show = () => {
    const now = effect(), media = name => drafts.find('media', `fx/${id}/${name}`), before = media('before'), isVideo = now.kind === 'video'
    const loop = media('loop')
    length = isVideo ? numberField({ label: 'Length of the video', unit: 'seconds', min: 1, max: 60, value: now.seconds, onChange: count => { change(draft => setLength(draft, count)); page.redraw('sample') } }) : null
    holder.replaceChildren(...[
      choiceField({
        label: 'This effect makes', value: now.kind, options: [{ id: 'video', label: 'A video' }, { id: 'image', label: 'A picture' }],
        onChange: kind => {
          change(draft => { draft.kind = kind; takeKind(draft, otherKind) })
          show()
          page.redraw('sample')
        }
      }),
      el('div', { class: 'e-sample' }, media('poster') ? el('div', { class: 'stack is-tight' }, el('p', { class: 'label', text: 'Still picture' }), focusPicture(`fx/${id}/poster`)) : el('p', { class: 'muted', text: 'No sample yet.' }),
        loop ? el('div', { class: 'stack is-tight' }, el('p', { class: 'label', text: 'Clip on the card' }), mediaView(loop, { play: true })) : null,
        before ? el('div', { class: 'stack is-tight' }, el('p', { class: 'label', text: 'Before' }), mediaView(before)) : null),
      isVideo ? momentField(moment, value => { moment = value }) : null,
      el('div', { class: 'row' }, fileButton(media('poster') ? 'Change the sample' : 'Upload a sample', isVideo ? 'video/mp4,video/quicktime,image/jpeg,image/png,image/webp' : 'image/jpeg,image/png,image/webp,video/mp4,video/quicktime', upload('result'), { kind: media('poster') ? 'plain' : 'main' }),
        fileButton(before ? 'Change the picture from before' : 'Upload the picture from before', 'image/jpeg,image/png,image/webp', upload('before'))),
      el('p', { class: 'muted small', text: 'One picture or video is enough, at most 60 MB and 60 seconds. The server makes all sizes from it. A new sample is only seen after the next Publish.' }),
      before || now.sameFrame ? switchField({ label: 'Before and after show the same scene', hint: 'Then the app wipes from one to the other', value: now.sameFrame, onChange: isOn => change(draft => { draft.sameFrame = isOn }) }) : null,
      isVideo ? el('div', { class: 'e-two' }, length,
        choiceField({ label: 'The user hears', nullable: true, options: SOUNDS, value: now.sound, onChange: sound => change(draft => { draft.sound = sound }) })) : null].filter(Boolean))
  }
  show()
  return {
    // Only the length changes from elsewhere. Drawing all of it again would let the pictures flash
    draw: () => length?.set(effect().seconds),
    node: card('Sample', who?.storage === false ? notice('warn', 'This server has no place for files. Uploading does not work here.') : who?.ffmpeg === false ? notice('warn', 'This server cannot read pictures and videos, because ffmpeg is missing. A sample cannot be uploaded here.') : null, holder, page.slot('sample'))
  }
}

function searchPart ({ effect, change, slot }) {
  return {
    node: card('Search words', el('p', { class: 'muted small', text: 'What people may write to find it. Name, line and group are found anyway.' }),
      wordsField({ label: 'Words', value: effect().search, onChange: words => change(draft => { draft.search = words }) }), slot('search'))
  }
}

/** 'Fri, 20 Nov 2026 to Wed, 6 Jan 2027 in GB, IE' */
const sayWindow = ({ from, to, countries }) => `${sayDay(from)} to ${sayLastDay(to)}${countries ? ` in ${countries.join(', ')}` : ''}`

function morePart ({ id, effect, change, slot, rules }, info) {
  const kinds = el('div', { class: 'stack' })
  const adults = switchField({ label: 'Adults only', hint: 'Every person in the photo must look like an adult, and there must be a face', value: effect().adultsOnly, onChange: isOn => change(draft => { draft.adultsOnly = isOn }) })
  const draw = () => {
    const now = effect(), seasons = drafts.now()?.home?.seasons ?? [], names = [...new Set([...Object.keys(CHECKS), ...rules()?.checks ?? []])].filter(name => !rules()?.checks || rules().checks.includes(name))
    const dates = el('p', { class: 'muted small' })
    const sayDates = () => { dates.textContent = (seasons.find(one => one.id === effect().season)?.windows ?? []).map(sayWindow).join('. ') }
    sayDates()
    adults.set(now.adultsOnly)
    kinds.replaceChildren(...[
      checksField({
        label: 'Stricter checks', hint: 'After a change here the effect needs a new test', options: names.map(name => ({ id: name, label: CHECKS[name] ?? name })), value: now.checks,
        onChange: chosen => change(draft => { draft.checks = chosen.length ? chosen : null })
      }),
      now.kind === 'image' || now.still ? switchField({ label: 'No video from this picture', hint: 'The app then does not offer “Make this picture move” under it', value: now.still, onChange: isOn => change(draft => { draft.still = isOn }) }) : null,
      seasons.length || now.season ? choiceField({
        label: 'Season', hint: 'Outside its dates nobody can find the effect', look: 'list', nullable: true, value: now.season, options: seasons.map(season => ({ id: season.id, label: season.name || season.id })),
        onChange: season => { change(draft => { draft.season = season }); sayDates() }
      }) : el('p', { class: 'muted small', text: 'It is in the app the whole year. Seasons are made on the page Home.' }), dates].filter(Boolean))
  }
  draw()
  return {
    draw,
    node: el('div', { class: 'stack' }, slot('more'), adults, kinds,
      numberField({ label: 'Place in its group', hint: 'The lowest number comes first', value: effect().order, onChange: order => change(draft => { draft.order = order }) }),
      el('div', { class: 'row' }, button('Delete this effect', async () => {
        const text = info()?.live ? 'It is in the app now. The next Publish takes it out. Home may not use it any more by then.' : 'Its questions, steps and prompts are lost.'
        if (!await ask({ title: `Delete “${effect().title || id}”?`, text, yes: 'Delete', danger: true })) return
        await drafts.remove('effects', id)
        toast('Deleted.')
        go('#/effects')
      }, { small: true, icon: 'bin' })))
  }
}

// ---- Which of them

export async function open (root, path) {
  await drafts.load()
  const [id, sub] = path
  if (!id) return openList(root)
  if (id === NEW) return openNew(root, sub)
  if (!drafts.find('effects', id)) {
    root.append(pageHead('This effect is not there', { back: '#/effects' }), empty('It may have been deleted or have another name.', button('All effects', () => go('#/effects'))))
    return
  }
  return sub === 'test' ? openTest(root, id) : openEffect(root, id)
}
