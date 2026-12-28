// How an effect is made: steps, models, prompts, other levels and the price. The first part changes records and needs no page.
import { api, drafts, query } from './api.js'
import { ask, button, card, checksField, choiceField, el, fileButton, mediaView, notice, numberField, priceView, slug, switchField, textField, toast, unknownBox, usd } from './ui.js'
import { askedKeys, formOf, hasLengths, hasOptions, isClip, isFile, isKnown, isMust, needsTexts, optionsOf, orderedList, recipeOf, unknown } from './effect-form.js'

const STEP_FIELDS = ['model', 'tier', 'prompt', 'images', 'endImage', 'clip', 'settings']
const RECIPE_FIELDS = ['steps', 'backup', 'free', 'variants', 'texts', 'music', 'timeLimitSeconds']
const CLIP_BYTES = 10 * 1024 * 1024

export const stepsOf = (effect, which) => effect?.recipe?.[which] ?? []
const allModels = () => drafts.now()?.models ?? {}

// ---- Steps

/**
 * Puts the steps in a new order. order: the old places, without those that go. "step2" in a later step and the other
 * levels keep meaning the same step.
 */
export function moveSteps (recipe, which, order) {
  const place = number => { const now = order.indexOf(number - 1); return now < 0 ? null : now + 1 }
  const rename = name => {
    const number = /^step(\d+)$/.exec(name ?? '')?.[1]
    if (!number) return name
    const now = place(Number(number))
    return now ? `step${now}` : null
  }
  recipe[which] = order.map(old => recipe[which][old]).map(step => {
    if (step.images) step.images = step.images.map(rename).filter(Boolean)
    if (step.endImage) step.endImage = rename(step.endImage)
    return step
  })
  if (which === 'steps' && recipe.variants) {
    recipe.variants = recipe.variants.map(variant => ({ ...variant, step: place(variant.step) })).filter(variant => variant.step)
  }
}

/** Another model has other levels. A level that it does not have is replaced by its first one. form: to take the clip of the user */
export function setModel (step, model, form = []) {
  step.model = model.id
  if (!model.tiers?.some(tier => tier.id === step.tier)) step.tier = model.tiers?.[0]?.id ?? null
  if (!model.endField) step.endImage = null
  if (!model.clipField) step.clip = null
  else step.clip ??= form.find(isClip)?.key ?? null
}

/** A step at the end that makes what the effect makes, from the result before it or from the photos. */
export function newStep (effect, which, models) {
  const steps = stepsOf(effect, which), last = steps.at(-1)
  const images = last && models[last.model]?.kind === 'image' ? [`step${steps.length}`] : formOf(effect).filter(piece => piece.type === 'photo').map(piece => piece.key)
  const fits = Object.values(models).filter(model => model.ready && model.kind === effect.kind && !model.clipField && (images.length ? model.endpoint : model.textEndpoint))
    .sort((a, b) => (a.order ?? 0) - (b.order ?? 0))
  const step = { model: null, tier: null, prompt: '', images, endImage: null, clip: null, settings: {} }
  if (fits[0]) setModel(step, fits[0])
  return step
}

/** Pictures a step can use: the photos of the form and the pictures that were made before it. */
export function pictureSources (effect, which, index, models) {
  return [...formOf(effect).filter(piece => piece.type === 'photo').map(piece => ({ id: piece.key, label: piece.label || piece.key })),
    ...stepsOf(effect, which).slice(0, index).map((step, i) => models[step.model]?.kind === 'image' ? { id: `step${i + 1}`, label: `Result of step ${i + 1}` } : null).filter(Boolean)]
}

/** The AI gets the pictures in this order, so the ones that were there keep their place and a new one comes last. */
export const keepOrder = (before, now) => [...before.filter(name => now.includes(name)), ...now.filter(name => !before.includes(name))]

/** @returns the new text, and where the cursor stands then */
export function insertAt (text, from, to, piece) {
  const start = Math.min(from ?? text.length, text.length), end = Math.max(start, Math.min(to ?? start, text.length))
  return { text: text.slice(0, start) + piece + text.slice(end), cursor: start + piece.length }
}

// ---- Prices

export const pricedPiece = effect => formOf(effect).find(piece => optionsOf(piece).some(option => typeof option.credits === 'number')) ?? null

/** Only one question can change the price. key null: one price for all. Only its options can have a length of their own. */
export function setPriced (effect, key) {
  for (const piece of formOf(effect)) {
    for (const option of optionsOf(piece)) {
      option.credits = piece.key === key ? option.credits ?? effect.credits : null
      if (piece.key !== key && option.seconds) option.seconds = null
    }
  }
}

/** What the level of the last step makes with this option, or null when the model does not say it. Without key: its usual level. */
export function secondsMade (effect, key, id, models) {
  const steps = stepsOf(effect, 'steps'), step = steps.at(-1)
  const variant = (effect.recipe?.variants ?? []).find(one => one.step === steps.length && one.key === key && one.option === id)
  return models[step?.model]?.tiers?.find(tier => tier.id === (variant?.tier ?? step.tier))?.seconds ?? null
}

/** Each option of the price gets its own length, as its level makes it, or none has one. The first is that of the effect. */
export function setLengths (effect, isOn, models) {
  const piece = pricedPiece(effect), options = optionsOf(piece)
  for (const option of options) option.seconds = isOn ? secondsMade(effect, piece.key, option.id, models) ?? effect.seconds : null
  if (isOn && options.length) effect.seconds = options[0].seconds
}

export function setOptionLength (effect, id, seconds) {
  const options = optionsOf(pricedPiece(effect))
  options.find(option => option.id === id).seconds = seconds
  if (options[0].id === id) effect.seconds = seconds
}

/** The length of the effect, which is also that of its first option. */
export function setLength (effect, seconds) {
  effect.seconds = seconds
  const piece = pricedPiece(effect)
  if (hasLengths(piece)) piece.options[0].seconds = seconds
}

const atPrice = effect => optionsOf(pricedPiece(effect)).filter(option => option.credits === effect.credits)

/**
 * The option whose price is that of the effect. The record has no field for it. Of several with this price it is the first,
 * but not the one whose price is being changed (edited), because the others keep it.
 */
export function normalOption (effect, edited = null) {
  const found = atPrice(effect)
  return (found.find(option => option.id !== edited) ?? found[0])?.id ?? null
}

/**
 * The price of the effect is that of its normal option, so it moves along with it.
 * normal: the id of that option. While somebody types 455, another option can cost 4 or 45 as well for a moment.
 */
export function setOptionPrice (effect, key, id, credits, normal = normalOption(effect, id)) {
  optionsOf(formOf(effect).find(piece => piece.key === key)).find(one => one.id === id).credits = credits
  if (id === normal) effect.credits = credits
}

/** The prices of the server with the names of the options instead of their ids. */
export function namedPrices (effect, prices) {
  const options = optionsOf(pricedPiece(effect))
  return (prices ?? []).map(price => ({ ...price, option: options.find(option => option.id === price.option)?.label ?? price.option }))
}

// ---- The page

const LEVEL = tier => [tier.label && tier.label !== tier.id ? `${tier.label} (${tier.id})` : tier.id, tier.seconds ? `${tier.seconds} s` : null, usd(tier.costMicros)].filter(Boolean).join(', ')
const levels = model => (model?.tiers ?? []).map(tier => ({ id: tier.id, label: LEVEL(tier) }))
const KIND = { image: 'picture', video: 'video' }

const SETTINGS = {
  aspect_ratio: { label: 'Shape', hint: 'Such as 9:16. Empty: like the photo' }, negative_prompt: { label: 'What must not be in it', rows: 2 },
  seed: { label: 'Fixed number', hint: 'The same number gives similar results. Usually empty', isNumber: true }
}

/** A file of ours that users never see, or something else that can stand in its place. folder: such as ref/music. others: [{id, label}] */
function privateFile ({ label, hint, button: words, folder, isMine, value, others = [], onChange }) {
  const box = el('div', { class: 'stack is-tight' })
  const show = () => {
    const files = Object.values(drafts.now()?.media ?? {}).filter(media => isMine(media.id) && String(media.type).startsWith('video')).map(media => ({ id: media.id, label: media.id.slice(4) }))
    const choose = name => { value = name; onChange(name); show() }
    box.replaceChildren(choiceField({ label, hint, look: 'list', nullable: true, value, options: [...others, ...files], onChange: choose }),
      value && drafts.find('media', value) ? el('div', { class: 'e-clip' }, mediaView(drafts.find('media', value))) : '', el('div', { class: 'row' }, fileButton(words, 'video/mp4', async file => {
        if (file.size > CLIP_BYTES) return toast('This file is too large. At most 10 MB.')
        const name = `${folder}/${slug(file.name.replace(/\.[^.]*$/, '')).slice(0, 26).replace(/-$/, '')}-${Date.now().toString(36)}`
        const saved = await api.send('PUT', '/content/media' + query({ name }), file)
        drafts.putMedia({ [saved.id]: saved })
        choose(saved.id)
      }, { small: true })))
  }
  show()
  return box
}

/** The list of steps. which: steps, backup or free */
export function stepList (page, which) {
  const { effect, change } = page
  const list = () => stepsOf(effect(), which)
  const holder = el('div', { class: 'stack' })
  const opened = new Map() // "More settings" of a model, so that it does not close when the steps are drawn again
  const edit = (at, fn) => change(draft => fn(recipeOf(draft)[which][at()]))
  const editSettings = (at, name, value) => edit(at, step => {
    step.settings ??= {}
    if (value === null || value === '') delete step.settings[name]
    else step.settings[name] = value
  })

  const prompt = (step, at) => {
    const keys = formOf(effect()).filter(piece => isKnown(piece) && !isFile(piece) && !isMust(piece))
    const field = textField({ label: 'Prompt', rows: 7, value: step.prompt, placeholder: 'What the AI should do', onChange: text => { edit(at, now => { now.prompt = text }); page.redrawTexts() } })
    const input = field.querySelector('textarea')
    return el('div', { class: 'stack is-tight' }, field, keys.length ? el('div', { class: 'row' }, el('span', { class: 'muted small', text: 'Put in the answer to:' }), keys.map(piece => {
      const node = button(piece.label || piece.key, () => {
        const { text, cursor } = insertAt(input.value, input.selectionStart, input.selectionEnd, `{{${piece.key}}}`)
        input.value = text
        input.dispatchEvent(new Event('input', { bubbles: true }))
        input.focus()
        input.setSelectionRange?.(cursor, cursor)
      }, { icon: 'add', small: true })
      node.title = `{{${piece.key}}}`
      return node
    })) : null)
  }

  const pictures = (step, at) => {
    const box = el('div', { class: 'stack is-tight' })
    const show = () => {
      const now = () => list()[at()]?.images ?? []
      const sources = pictureSources(effect(), which, at(), allModels())
      const nameOf = name => sources.find(source => source.id === name)?.label ?? `${name} (not there any more)`
      box.replaceChildren(checksField({
        label: 'Pictures it gets', hint: now().length ? null : 'None: it works only from words', options: sources, value: now(),
        onChange: chosen => { edit(at, one => { one.images = keepOrder(one.images ?? [], chosen) }); show() }
      }))
      if (now().length > 1) {
        box.append(el('p', { class: 'muted small', text: 'The AI gets them in this order:' }), orderedList({
          read: now, name: nameOf, draw: name => el('span', { text: nameOf(name) }), onMove: order => edit(at, one => { one.images = order.map(old => one.images[old]) })
        }))
      }
    }
    show()
    return box
  }

  const lastFrame = (step, at, model) => model?.endField || step.endImage ? choiceField({
    label: 'Last picture of the video', hint: 'The video ends with exactly this', look: 'list', nullable: true, value: step.endImage,
    options: pictureSources(effect(), which, at(), allModels()), onChange: name => edit(at, now => { now.endImage = name })
  }) : null

  const clip = (step, at, model) => !model?.clipField && !step.clip ? null : privateFile({
    label: 'Clip whose movement is copied', hint: 'That of the user, or one of ours, which users never see', button: 'Upload a clip of ours', folder: `ref/${slug(page.id)}`, value: step.clip,
    others: formOf(effect()).filter(isClip).map(piece => ({ id: piece.key, label: `From the user: ${piece.label || piece.key}` })), isMine: name => name.startsWith('ref/') && !name.startsWith('ref/music/'),
    onChange: name => { edit(at, now => { now.clip = name }); page.redrawTexts() }
  })

  /** "When Quality is Small, use 480p". Only the normal steps have them. */
  const others = (step, at, model) => {
    if (which !== 'steps') return null
    const box = el('div', { class: 'stack is-tight' })
    const show = () => {
      const number = at() + 1
      const all = effect().recipe?.variants ?? []
      const choices = formOf(effect()).filter(hasOptions).flatMap(piece => optionsOf(piece).map(option => ({ id: `${piece.key} ${option.id}`, label: `${piece.label || piece.key}: ${option.label || option.id}` })))
      const mine = all.map((variant, place) => ({ variant, place })).filter(({ variant }) => variant.step === number)
      if (!choices.length && !mine.length) return box.replaceChildren()
      const free = choices.find(choice => !mine.some(({ variant }) => `${variant.key} ${variant.option}` === choice.id))
      const editOther = (place, fn) => { change(draft => fn(draft.recipe.variants[place])); page.redrawTexts() }
      box.replaceChildren(el('p', { class: 'label', text: 'Other levels' }), ...mine.map(({ variant, place }) => el('div', { class: 'e-other' },
        choiceField({ label: 'When somebody chooses', look: 'list', options: choices, value: `${variant.key} ${variant.option}`, onChange: id => editOther(place, now => { [now.key, now.option] = id.split(' ') }) }),
        choiceField({ label: 'Use', look: 'list', options: levels(model), value: variant.tier, onChange: tier => editOther(place, now => { now.tier = tier }) }),
        button('Remove', () => { change(draft => { draft.recipe.variants.splice(place, 1) }); page.redrawTexts(); show() }, { small: true }),
        unknown(variant, ['key', 'option', 'step', 'tier']))),
      free ? el('div', { class: 'row' }, button('Another level for a choice', () => {
        const [key, option] = free.id.split(' ')
        change(draft => { recipeOf(draft).variants.push({ key, option, step: number, tier: model?.tiers?.[0]?.id ?? step.tier }) })
        page.redrawTexts()
        show()
      }, { icon: 'add', small: true })) : '')
    }
    show()
    return box
  }

  const settings = (step, at) => {
    const names = page.rules()?.stepSettings ?? Object.keys(SETTINGS)
    const given = step.settings ?? {}
    const wrong = Object.keys(given).filter(name => !names.includes(name))
    const isOpen = opened.get(step.model) ?? Object.keys(given).length > 0
    return el('details', { class: 'e-more', open: isOpen, on: { toggle: event => opened.set(step.model, event.currentTarget.open) } }, el('summary', { text: 'More settings' }), el('div', { class: 'stack is-tight' }, names.map(name => {
      const { label = name, hint, rows, isNumber = typeof given[name] === 'number' } = SETTINGS[name] ?? {}
      const options = { label, hint, value: given[name], nullable: true, onChange: value => editSettings(at, name, value) }
      if (given[name] !== undefined && given[name] !== null && !['string', 'number'].includes(typeof given[name])) return unknownBox(label, given[name])
      return isNumber ? numberField({ ...options, min: 0 }) : textField({ ...options, rows })
    }), wrong.map(name => el('div', { class: 'stack is-tight' }, unknownBox(name, given[name]), el('div', { class: 'row' }, button(`Remove ${name}`, async () => {
      if (!await ask({ title: `Remove “${name}”?`, text: 'The page cannot bring it back.', yes: 'Remove', danger: true })) return
      editSettings(at, name, null)
      show()
    }, { small: true }))))))
  }

  const draw = (step, at) => {
    const box = el('div', { class: 'stack' })
    const drawStep = () => {
      const now = list()[at()], model = allModels()[now.model]
      const models = Object.values(allModels()).filter(one => one.ready).sort((a, b) => (a.kind ?? '').localeCompare(b.kind ?? '') || (a.order ?? 0) - (b.order ?? 0))
      box.replaceChildren(el('h3', { text: `Step ${at() + 1}${model ? `: makes a ${KIND[model.kind] ?? model.kind}` : ''}` }), el('div', { class: 'e-two' },
        choiceField({
          label: 'AI model', look: 'list', value: now.model, options: models.map(one => ({ id: one.id, label: `${one.name || one.id} (${KIND[one.kind] ?? one.kind})` })),
          onChange: id => { edit(at, one => setModel(one, allModels()[id], formOf(effect()))); show(); page.redraw(which); page.redrawTexts() }
        }),
        choiceField({ label: 'Level', look: 'list', value: now.tier, options: levels(model), onChange: tier => edit(at, one => { one.tier = tier }) })),
      pictures(now, at), lastFrame(now, at, model) ?? '', clip(now, at, model) ?? '', prompt(now, at), others(now, at, model) ?? '', settings(now, at), unknown(now, STEP_FIELDS) ?? '', page.slot(`step:${which}:${at() + 1}`))
    }
    drawStep()
    return box
  }

  const show = () => holder.replaceChildren(...[
    list().length ? orderedList({
      read: list, name: (step, place) => `step ${place + 1}`, draw,
      onMove: order => { change(draft => moveSteps(recipeOf(draft), which, order)); page.redraw(which); page.redrawTexts() },
      onRemove: async place => {
        if (!await ask({ title: `Remove step ${place + 1}?`, text: 'Its prompt is lost. Steps that use its picture must get another one.', yes: 'Remove', danger: true })) return
        change(draft => moveSteps(recipeOf(draft), which, list().map((_, i) => i).filter(i => i !== place)))
        show()
        page.redraw(which)
        page.redrawTexts()
      }
    }) : null,
    el('div', { class: 'row' }, button(list().length ? 'Add a step' : 'Add the first step', () => {
      change(draft => { recipeOf(draft)[which].push(newStep(draft, which, allModels())) })
      show()
      page.redraw(which)
      page.redrawTexts()
    }, { icon: 'add', small: true }))].filter(Boolean))
  show()
  return { node: holder, draw: show }
}

/** What the AI reads for each option, at {{key}} in the prompts. */
function textList (page) {
  const { effect, change } = page
  const holder = el('div', { class: 'stack' })
  let drawn = ''
  const pieces = () => formOf(effect()).filter(piece => needsTexts(effect(), piece) || isKnown(piece) && effect().recipe?.texts?.[piece.key])
  const field = (piece, id, label) => {
    const text = () => effect().recipe?.texts?.[piece.key]?.[id] ?? ''
    // Only an answer that says nothing on purpose may stay empty: a switch that is off
    const judge = () => box.problem(text().trim() || piece.type === 'switch' && id === 'false' || !needsTexts(effect(), piece) ? null : 'Still empty. Write what the AI should read.')
    const box = textField({ label, rows: 2, value: text(), onChange: now => { change(draft => { (recipeOf(draft).texts[piece.key] ??= {})[id] = now }); judge() } })
    judge()
    return box
  }
  const show = (isAlways = true) => {
    // While somebody writes a prompt this is only drawn again when it would look different
    const asked = askedKeys(effect())
    const says = JSON.stringify(pieces().map(piece => [piece.key, piece.label, piece.type, needsTexts(effect(), piece), asked.has(piece.key), optionsOf(piece).map(option => [option.id, option.label])]))
    if (!isAlways && says === drawn) return
    drawn = says
    holder.hidden = !pieces().length
    holder.replaceChildren(...pieces().map(piece => el('div', { class: 'stack is-tight e-texts' }, el('h3', { text: `What the AI reads for “${piece.label || piece.key}”` }),
      asked.has(piece.key) ? el('p', { class: 'muted small', text: `It stands in the prompt at {{${piece.key}}}.` }) : notice('warn', `No prompt asks for {{${piece.key}}} yet, so this question changes nothing.`),
      piece.type === 'switch' ? [field(piece, 'true', 'When it is on'), field(piece, 'false', 'When it is off (may be empty)')]
        : optionsOf(piece).map(option => field(piece, option.id, option.label || option.id)))))
  }
  show()
  return { node: holder, draw: show }
}

/** Our own music under a video whose moves are copied, because such a video comes back without any sound. */
function musicField (page) {
  const { effect, change } = page
  const holder = el('div', { class: 'stack is-tight' })
  let drawn = null
  const show = () => {
    const value = effect().recipe?.music ?? null, isPossible = effect().kind === 'video' && !!stepsOf(effect(), 'steps').at(-1)?.clip
    const says = JSON.stringify([value, isPossible])
    if (says === drawn) return
    drawn = says
    holder.replaceChildren(...value || isPossible ? [privateFile({
      label: 'Music under it', hint: 'A video that copies moves has no sound of its own. An MP4 with the music and any picture', button: 'Upload music', folder: 'ref/music', value,
      isMine: name => name.startsWith('ref/music/'), onChange: name => { change(draft => { recipeOf(draft).music = name }); show() }
    })] : [], page.slot('music'))
  }
  show()
  return { node: holder, draw: show }
}

export function recipePart (page) {
  const { effect, change } = page
  const music = musicField(page)
  const steps = stepList(page, 'steps'), texts = textList(page), more = el('div', { class: 'stack' })
  const show = () => more.replaceChildren(numberField({
    label: 'Give up after', unit: 'seconds', min: 30, max: 1800, value: effect().recipe?.timeLimitSeconds, hint: 'Then the user gets the credits back',
    onChange: count => change(draft => { recipeOf(draft).timeLimitSeconds = count })
  }), unknown(effect().recipe, RECIPE_FIELDS) ?? '')
  show()
  return {
    node: card('How it is made', el('p', { class: 'muted small', text: 'One step after the other. Users never see the prompts. After a change here the effect needs a new test.' }), steps.node, texts.node, music.node, more, page.slot('recipe')),
    draw: () => { steps.draw(); texts.draw(); music.draw(); show() }, drawTexts: () => { texts.draw(false); music.draw() }
  }
}

export function pricePart (page) {
  const { effect, change } = page
  const holder = el('div', { class: 'stack' }), table = el('div'), says = el('p', { class: 'muted small', role: 'status' })
  const credits = (label, value, onChange) => numberField({ label, unit: 'credits', min: 1, max: 5000, value, onChange })
  let normalId = null, isSure = false // Not sure while several options have the normal price
  const optionNow = id => optionsOf(pricedPiece(effect())).find(option => option.id === id)
  const show = () => {
    const now = effect(), priced = pricedPiece(now), pieces = formOf(now).filter(piece => hasOptions(piece) && optionsOf(piece).length)
    if (optionNow(normalId)?.credits !== now.credits) [normalId, isSure] = [normalOption(now), atPrice(now).length === 1]
    holder.replaceChildren(...[
      pieces.length || priced ? which = choiceField({
        label: 'The price', look: 'list', value: priced?.key ?? '-', options: [{ id: '-', label: 'Is always the same' }, ...pieces.map(piece => ({ id: piece.key, label: `Depends on “${piece.label || piece.key}”` }))],
        onChange: async key => {
          const typed = optionsOf(pricedPiece(effect())).map(option => option.credits), hasOwn = hasLengths(pricedPiece(effect())) // Those of now, not of when this was drawn
          if ((new Set(typed).size > 1 || hasOwn) && !await ask({
            title: `Take these prices${hasOwn ? ' and lengths' : ''} away?`, text: `The prices ${typed.join(', ')} are lost${hasOwn ? ', and the length of each of them' : ''}.`, yes: 'Yes, take them away', danger: true
          })) return which.set(priced.key)
          change(draft => setPriced(draft, key === '-' ? null : key))
          show()
        }
      }) : null,
      priced ? [el('div', { class: 'row e-prices' }, optionsOf(priced).map(option => credits(option.label || option.id, option.credits, value => {
        if (!isSure) [normalId, isSure] = [normalOption(effect(), option.id), true]
        change(draft => setOptionPrice(draft, priced.key, option.id, value, normalId))
        normal()
      }))), usual]
        : credits('Price', now.credits, value => change(draft => { draft.credits = value })),
      priced && (now.kind === 'video' || hasLengths(priced)) ? lengths(priced) : null].flat().filter(Boolean))
    if (priced) normal()
  }
  const lengths = priced => [switchField({
    label: 'Each of them has its own length', hint: 'Such as 5 and 10 seconds. The app then shows the length of what is chosen', value: hasLengths(priced),
    onChange: isOn => { change(draft => setLengths(draft, isOn, allModels())); show(); page.redraw('price') }
  }), hasLengths(priced) ? el('div', { class: 'row e-prices' }, optionsOf(priced).map(option => numberField({
    label: `Length of “${option.label || option.id}”`, unit: 'seconds', min: 1, max: 60, value: option.seconds, onChange: count => { change(draft => setOptionLength(draft, option.id, count)); page.redraw('price') }
  }))) : null]
  const usual = el('div')
  let which = null
  /** Which option is shown on the card and chosen first */
  const normal = () => {
    const priced = pricedPiece(effect())
    usual.replaceChildren(choiceField({
      label: 'The normal one', hint: 'It is chosen first, and its price is the price of the effect', options: optionsOf(priced).map(option => ({ id: option.id, label: option.label || option.id })),
      value: normalId,
      onChange: id => { [normalId, isSure] = [id, true]; change(draft => { draft.credits = optionsOf(pricedPiece(draft)).find(option => option.id === id).credits }) }
    }))
  }
  show()
  const prices = answer => { table.replaceChildren(priceView(namedPrices(effect(), answer?.prices))) }
  prices(null)
  return {
    node: card('Price', holder, table, says, page.slot('price')), draw: show, prices,
    /** While the server works it out again */
    waits: isWaiting => { says.textContent = isWaiting ? 'Working out the cost…' : ''; table.classList.toggle('e-old', isWaiting) }
  }
}

// ---- The other ways to make it, under "More"

export function backupPart (page) {
  const { effect, change } = page
  const steps = stepList(page, 'backup')
  const start = el('div', { class: 'row' })
  const show = () => {
    const isEmpty = !stepsOf(effect(), 'backup').length
    steps.node.hidden = isEmpty
    start.replaceChildren(isEmpty ? button('Begin with a copy of the normal steps', () => {
      change(draft => { recipeOf(draft).backup = structuredClone(stepsOf(draft, 'steps')) })
      steps.draw()
      show()
      page.redraw('backup')
    }, { icon: 'copy', small: true, disabled: !stepsOf(effect(), 'steps').length }) : '')
  }
  show()
  return {
    node: el('div', { class: 'stack' }, el('h3', { text: 'Second way' }), el('p', { class: 'muted small', text: 'Used when a model of the normal steps is switched off or fails. Choose another model for it.' }), start, steps.node, page.slot('backup')),
    draw: () => { steps.draw(); show() }
  }
}

/** The free picture of a new user is made in its own cheap way. */
export function freePart (page) {
  const { effect, change } = page
  const steps = stepList(page, 'free')
  const show = () => { steps.node.hidden = !effect().free && !stepsOf(effect(), 'free').length }
  const field = switchField({
    label: 'New users can make this once for free', hint: 'It then has its own steps, which may cost at most 2 cents', value: effect().free, onChange: async isOn => {
      if (!isOn && stepsOf(effect(), 'free').length && !await ask({ title: 'No free picture here?', text: 'The steps of the free picture are lost.', yes: 'Take it away', danger: true })) return field.set(true)
      change(draft => {
        draft.free = isOn
        const recipe = recipeOf(draft)
        if (!isOn) recipe.free = []
        else if (!recipe.free.length) recipe.free = structuredClone(recipe.steps)
      })
      steps.draw()
      show()
      page.redraw('free')
    }
  })
  show()
  return { node: el('div', { class: 'stack' }, field, steps.node, page.slot('free')), draw: () => { field.set(effect().free); steps.draw(); show() } }
}
