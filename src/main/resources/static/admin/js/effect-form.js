// The questions of an effect: what the app asks before it makes something. The first part changes records and needs no page.
import { drafts } from './api.js'
import { ask, askText, button, card, choiceField, el, notice, numberField, pictureField, sortable, switchField, textField, toast, unknownBox, unknownFields } from './ui.js'

/** All kinds of version 1. key: how it is called in the prompts when its name gives nothing better. */
export const PIECES = [
  { id: 'photo', label: 'Photo', key: 'photo', name: 'Your photo' },
  { id: 'clip', label: 'Clip', key: 'clip', name: 'Your clip', line: 'A video of 3 to 10 seconds, whose moves are copied' },
  { id: 'choice', label: 'Choice', key: 'choice', options: true, line: 'One of some words' },
  { id: 'styles', label: 'Styles', key: 'style', options: true, line: 'One of some pictures' },
  { id: 'words', label: 'Words', key: 'words', line: 'The user writes something' },
  { id: 'switch', label: 'Switch', key: 'switch', line: 'On or off' },
  { id: 'shape', label: 'Shape', key: 'shape', name: 'Shape', options: true, line: 'Such as tall or wide' },
  { id: 'quality', label: 'Quality', key: 'quality', name: 'Quality', options: true, line: 'Such as small or standard' }]

const FIELDS = ['type', 'v', 'key', 'label', 'hint', 'subject', 'frame', 'max', 'optional', 'options']
const OPTION_FIELDS = ['id', 'label', 'credits', 'seconds', 'picture']
const STEP_LISTS = ['steps', 'backup', 'free']

const kindOf = piece => PIECES.find(one => one.id === piece?.type) ?? null
export const isKnown = piece => !!kindOf(piece) && (piece.v ?? 1) === 1
export const hasOptions = piece => isKnown(piece) && !!kindOf(piece).options
export const optionsOf = piece => piece?.options ?? []
export const formOf = effect => effect?.form ?? []
const isPriced = piece => optionsOf(piece).some(option => typeof option.credits === 'number')
/** A photo or a clip: a file and no words, so no prompt can ask for it. */
export const isFile = piece => ['photo', 'clip'].includes(piece?.type)
export const isClip = piece => piece?.type === 'clip' && isKnown(piece)
/** A switch that must be on, or nothing begins. */
export const isMust = piece => piece?.type === 'switch' && piece.optional === false
export const hasLengths = piece => optionsOf(piece).some(option => typeof option.seconds === 'number')

/** The recipe with all its lists, also when the record came without them. */
export function recipeOf (effect) {
  const recipe = effect.recipe ??= { timeLimitSeconds: effect.kind === 'video' ? 480 : 180 }
  for (const name of [...STEP_LISTS, 'variants']) recipe[name] ??= []
  recipe.texts ??= {}
  return recipe
}

const allSteps = effect => STEP_LISTS.flatMap(name => effect?.recipe?.[name] ?? [])

/** What the prompts ask for with {{key}}. */
export function askedKeys (effect) {
  return new Set(allSteps(effect).flatMap(step => [...(step.prompt ?? '').matchAll(/\{\{([^}]*)}}/g)].map(match => match[1])))
}

/** 'Hair colour' -> 'hairColour'. It never changes afterwards, because the prompts use it. */
export function keyFrom (label, type, form = []) {
  const words = String(label ?? '').normalize('NFD').replace(/[\u0300-\u036f'’]/g, '').split(/[^A-Za-z0-9]+/).filter(Boolean)
  const joined = words.map((word, i) => i ? word[0].toUpperCase() + word.slice(1).toLowerCase() : word.toLowerCase()).join('').slice(0, 20)
  const base = !isFile({ type }) && /^[a-z]/.test(joined) && !joined.startsWith('step') ? joined : PIECES.find(one => one.id === type)?.key ?? 'piece'
  return freeKey(base, form)
}

function freeKey (base, form) {
  const taken = new Set(form.map(piece => piece.key))
  let key = base
  for (let i = 2; taken.has(key); i++) key = `${base}${i}`
  return key
}

export function newPiece (type, label, form = []) {
  const hints = { photo: '1 photo with a clear face', clip: '3 to 10 seconds, one adult, head to feet, no cuts' }
  return {
    type, v: 1, key: keyFrom(label, type, form), label, hint: hints[type] ?? null, subject: isFile({ type }) ? 'person' : null, frame: { photo: 'face', clip: 'full' }[type] ?? null,
    max: { words: 200, clip: 10 }[type] ?? null, optional: null, options: PIECES.find(one => one.id === type)?.options ? [] : null
  }
}

/** Puts a new question at the end, with what it cannot be without. @returns what was done besides, in words, or null */
export function addPiece (effect, type, label, models = {}) {
  const form = effect.form ??= []
  const add = (kind, name, more) => { const one = { ...newPiece(kind, name, form), ...more }; form.push(one); return one }
  const one = add(type, label)
  // A photo that no step uses is a mistake, so the first step gets it
  if (type === 'photo' && effect.recipe?.steps?.length) (effect.recipe.steps[0].images ??= []).push(one.key)
  if (type !== 'clip') return null
  // Copying the moves of somebody is only for adults, and only when both said yes
  effect.adultsOnly = true
  for (const name of ['This is me, or this person agreed', 'I am in this clip, or this person agreed'].slice(form.filter(isMust).length)) add('switch', name, { key: freeKey('agreed', form), optional: false })
  allSteps(effect).filter(step => models[step.model]?.clipField && !step.clip).forEach(step => { step.clip = one.key })
  return 'With a clip the effect is for adults only, and it asks twice whether the person agreed.'
}

/** Takes the piece away, and with it its photo in the steps, its texts and its variants. The prompts stay as they are. */
export function removePiece (effect, index) {
  const [piece] = effect.form.splice(index, 1)
  if (!piece?.key || effect.form.some(other => other.key === piece.key)) return
  for (const step of allSteps(effect)) {
    if (step.images) step.images = step.images.filter(name => name !== piece.key)
    if (step.endImage === piece.key) step.endImage = null
    if (step.clip === piece.key) step.clip = null
  }
  const { recipe } = effect
  if (recipe?.variants) recipe.variants = recipe.variants.filter(variant => variant.key !== piece.key)
  if (recipe?.texts) delete recipe.texts[piece.key]
}

/** A new option has an empty text, and the page marks it until somebody writes one. */
export function addOption (effect, index, { id, label }) {
  const piece = effect.form[index]
  const credits = isPriced(piece) ? effect.credits : null
  piece.options = [...optionsOf(piece), { id, label, credits, ...(hasLengths(piece) ? { seconds: effect.seconds } : {}), picture: null }]
  if (needsTexts(effect, piece)) (recipeOf(effect).texts[piece.key] ??= {})[id] = ''
}

export function removeOption (effect, index, at) {
  const piece = effect.form[index]
  const [option] = piece.options.splice(at, 1)
  const { recipe } = effect
  if (!option || !recipe || piece.options.some(other => other.id === option.id)) return
  if (recipe.texts?.[piece.key]) delete recipe.texts[piece.key][option.id]
  if (recipe.variants) recipe.variants = recipe.variants.filter(variant => variant.key !== piece.key || variant.option !== option.id)
}

/** A choice says something to the AI, except when it only picks another level of a step. */
export function needsTexts (effect, piece) {
  if (!isKnown(piece) || !hasOptions(piece) && piece.type !== 'switch') return false
  if (askedKeys(effect).has(piece.key)) return true
  return ['choice', 'styles'].includes(piece.type) && !(effect.recipe?.variants ?? []).some(variant => variant.key === piece.key)
}

// ---- The page

/**
 * A list in an order, drawn from the draft itself. A change makes new copies of what is in the draft, so each row keeps a
 * number of its own and asks where it stands now.
 *
 * draw(thing, at): at() is its place now. onMove(order): the old places in the new order. onRemove(place)
 */
export function orderedList ({ read, name, draw, onMove, onRemove }) {
  let rows = read().map((_, i) => i)
  const at = row => rows.indexOf(row)
  const list = sortable({
    items: rows, id: row => row, name: row => name(read()[at(row)], at(row)), draw: row => draw(read()[at(row)], () => at(row)),
    onMove: next => {
      const order = next.map(at)
      rows = next
      onMove(order)
      // The rows are drawn again, because some say their number. The button that was used keeps the focus
      const used = document.activeElement?.closest?.('.sort-row') ? document.activeElement : null
      const place = used ? [...list.firstChild.children].indexOf(used.closest('.sort-row')) : -1
      list.set(rows)
      if (place >= 0) list.firstChild.children[place].querySelector(`:scope > .sort-tools > [data-move="${used.dataset.move}"]`)?.focus()
    },
    onRemove: onRemove ? row => onRemove(at(row)) : undefined
  })
  return el('div', { class: 'is-tall' }, list)
}

const SUBJECTS = [{ id: 'person', label: 'A person' }, { id: 'pet', label: 'A pet' }, { id: 'any', label: 'Anything' }]
const FRAMES = [{ id: 'face', label: 'Face' }, { id: 'waist', label: 'Down to the waist' }, { id: 'full', label: 'Whole body' }]

/** page: see openEffect in effects.js */
export function formPart (page) {
  const { effect, change } = page
  const holder = el('div', { class: 'stack' })
  const piece = at => formOf(effect())[at()]
  const edit = (at, fn) => change(draft => fn(draft.form[at()]))
  /** Changes a name, which the other parts of the page show too. */
  const rename = (at, fn) => { edit(at, fn); page.redraw('form') }

  const editors = {
    photo: (one, at) => {
      const more = el('div')
      const show = () => {
        more.hidden = piece(at).subject !== 'person'
        more.replaceChildren(choiceField({ label: 'How much of the person', options: FRAMES, value: piece(at).frame, onChange: frame => edit(at, now => { now.frame = frame }) }))
      }
      show()
      return [choiceField({ label: 'Who or what is in it', options: SUBJECTS, value: one.subject, onChange: subject => { edit(at, now => { now.subject = subject; if (subject === 'person') now.frame ??= 'face' }); show() } }), more,
        one.optional ? switchField({ label: 'The user may leave it out', hint: 'This does not work for a photo. Please switch it off.', value: true, onChange: isOn => edit(at, now => { now.optional = isOn || null }) }) : null]
    },
    words: (one, at) => [numberField({ label: 'Most letters', min: 1, max: 500, value: one.max, onChange: max => edit(at, now => { now.max = max }) }),
      switchField({ label: 'The user may leave it empty', value: one.optional, onChange: isOn => edit(at, now => { now.optional = isOn || null }) })],
    clip: (one, at) => [numberField({ label: 'Most seconds', unit: 'seconds', min: 4, max: 10, value: one.max, hint: 'The app cuts a longer video to this. It is always at least 3 seconds', onChange: max => edit(at, now => { now.max = max }) }),
      choiceField({ label: 'How much of the person', options: FRAMES, value: one.frame, onChange: frame => edit(at, now => { now.frame = frame }) })],
    switch: (one, at) => [switchField({
      label: 'It must be switched on', hint: 'Then nothing is made before the user confirms this. Off: an ordinary switch', value: isMust(one), onChange: isOn => edit(at, now => { now.optional = isOn ? false : null })
    })]
  }

  const options = (one, at) => {
    const box = el('div', { class: 'stack is-tight' })
    const show = () => {
      const list = () => optionsOf(piece(at))
      const editOption = (place, fn, change = edit) => change(at, now => fn(now.options[place()]))
      box.replaceChildren(el('p', { class: 'label', text: 'Options' }), orderedList({
        read: list, name: option => option?.label || 'this option',
        draw: (option, place) => el('div', { class: 'stack is-tight' },
          textField({ label: `Option ${place() + 1}`, max: 24, value: option.label, onChange: label => editOption(place, now => { now.label = label }, rename) }),
          one.type === 'styles' || option.picture ? pictureField({ label: 'Picture', folder: 'style', nullable: one.type !== 'styles', value: option.picture, onChange: picture => editOption(place, now => { now.picture = picture }) }) : null,
          unknown(option, OPTION_FIELDS)),
        onMove: order => rename(at, now => { now.options = order.map(old => now.options[old]) }),
        onRemove: async place => {
          const option = list()[place]
          if (!await ask({ title: `Remove “${option.label || option.id}”?`, text: 'Its text for the AI and its other level go too.', yes: 'Remove', danger: true })) return
          change(draft => removeOption(draft, at(), place))
          show()
          page.redraw('form')
        }
      }), el('div', { class: 'row' }, button('Add an option', async () => {
        const option = one.type === 'shape' ? await askShape(effect(), list()) : await askOption(list())
        if (!option) return
        change(draft => addOption(draft, at(), option))
        show()
        page.redraw('form')
      }, { icon: 'add', small: true, disabled: list().length >= 12 }), el('span', { class: 'muted small', text: `${list().length} of 2 to 12` })))
    }
    show()
    return box
  }

  const draw = (one, at) => {
    if (!isKnown(one)) return el('div', { class: 'stack is-tight' }, unknownBox(one?.label || one?.key || 'A question', one), page.slot(`piece:${one?.key}`))
    return el('div', { class: 'stack' }, el('div', { class: 'row' }, el('h3', { text: kindOf(one).label }), isFile(one) || isMust(one) ? null : el('code', { class: 'muted small', text: `{{${one.key}}}` })),
      textField({ label: 'What the app asks', max: 40, value: one.label, onChange: label => rename(at, now => { now.label = label }) }),
      textField({ label: 'Small line under it', nullable: true, value: one.hint, onChange: hint => edit(at, now => { now.hint = hint }) }),
      hasOptions(one) ? options(one, at) : editors[one.type](one, at), unknown(one, FIELDS), page.slot(`piece:${one.key}`))
  }

  const show = () => holder.replaceChildren(
    formOf(effect()).length ? orderedList({
      read: () => formOf(effect()), name: one => `“${one?.label || one?.key}”`, draw,
      onMove: order => { change(draft => { draft.form = order.map(old => draft.form[old]) }); page.redraw('form') },
      onRemove: async place => {
        if (!await ask({ title: 'Remove this question?', body: removalWords(effect(), formOf(effect())[place]), yes: 'Remove', danger: true })) return
        change(draft => removePiece(draft, place))
        page.redraw()
      }
    }) : notice('info', 'The app asks nothing yet. Most effects begin with a photo.'),
    el('div', { class: 'stack is-tight' }, el('p', { class: 'label', text: 'Add a question' }), el('div', { class: 'row' }, PIECES.map(({ id, label, name, line }) => button(label, async () => {
      const text = await askText({ title: `New question: ${label.toLowerCase()}`, text: line, label: 'What the app asks', max: 40, value: name ?? '', yes: 'Add' })
      if (!text) return
      let more = null
      change(draft => { more = addPiece(draft, id, text, drafts.now()?.models) })
      if (more) toast(more)
      page.redraw()
    }, { icon: 'add', small: true, disabled: id === 'clip' && formOf(effect()).some(isClip) })))),
    page.slot('form'))
  show()
  return { node: card('Questions', el('p', { class: 'muted small', text: 'What the app asks before it makes the picture or video.' }), holder), draw: show }
}

/** Fields the page does not know, to read only. */
export function unknown (record, known) {
  const rest = unknownFields(record, known)
  return rest ? unknownBox('Something more', rest) : null
}

function removalWords (effect, piece) {
  const lines = []
  if (!isKnown(piece)) lines.push('The page does not know this question. When it is gone, only somebody with a script can bring it back.')
  if (allSteps(effect).some(step => step.images?.includes(piece.key) || step.endImage === piece.key)) lines.push('Its photo goes out of the steps too.')
  if (effect.recipe?.texts?.[piece.key] || effect.recipe?.variants?.some(variant => variant.key === piece.key)) lines.push('Its texts for the AI and its other levels go too.')
  if (allSteps(effect).some(step => step.clip === piece.key)) lines.push('Steps that copy its moves must get another clip.')
  if (askedKeys(effect).has(piece.key)) lines.push(`A prompt still says {{${piece.key}}}. Please take that out yourself.`)
  return el('div', { class: 'stack is-tight' }, lines.map(text => el('p', { text })))
}

/** 'Oil paint' -> 'oil-paint'. Shorter than the id of an effect, and never the same twice. */
export function optionId (label, options) {
  const base = String(label).normalize('NFD').replace(/[\u0300-\u036f'’]/g, '').toLowerCase().split(/[^a-z0-9]+/).filter(Boolean).slice(0, 6).join('-') || 'option'
  let id = base
  for (let i = 2; options.some(option => option.id === id); i++) id = `${base}-${i}`
  return id
}

async function askOption (options) {
  const label = await askText({ title: 'New option', label: 'Its name in the app', max: 24, yes: 'Add' })
  return label && { id: optionId(label, options), label }
}

/** A shape must be one that the AI model knows, so it is chosen and not written. */
export function shapesFor (effect, options = [], models = drafts.now()?.models ?? {}) {
  const shapes = new Map(allSteps(effect).flatMap(step => models[step.model]?.shapes ?? []).map(({ id, label }) => [id, { id, label: label || id }]))
  return [...shapes.values()].filter(shape => !options.some(option => option.id === shape.id))
}

async function askShape (effect, options) {
  const shapes = shapesFor(effect, options)
  let chosen = shapes[0]?.id ?? null
  if (!chosen) {
    await ask({ title: 'No more shapes', text: 'The models in the steps have no other shapes. Choose the models first.', yes: 'OK', no: 'Close' })
    return null
  }
  const isYes = await ask({ title: 'New shape', body: choiceField({ label: 'Shape', options: shapes, value: chosen, onChange: id => { chosen = id } }), yes: 'Add' })
  return isYes ? shapes.find(shape => shape.id === chosen) : null
}
