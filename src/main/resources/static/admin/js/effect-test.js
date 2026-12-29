// Trying an effect with a real result. It costs money, so the price is shown first and it needs a second click.
import { api, drafts, fileUrl, newId, query, session } from './api.js'
import { ago, ask, badge, button, card, checksField, choiceField, el, empty, fileButton, mediaView, notice, pageHead, seconds, showError, switchField, table, textField, toast, unknownBox, usd } from './ui.js'
import { formOf, hasLengths, hasOptions, isClip, isFile, isKnown, isMust, optionsOf } from './effect-form.js'
import { pricedPiece, secondsMade } from './effect-recipe.js'
import { hasWords, reasonWords } from './reasons.js'

const PHOTO_BYTES = 11 * 1024 * 1024
const CLIP_BYTES = 60 * 1024 * 1024 // Films of a phone are large, also short ones
const EVERY = 3000

// ---- Without a page

/** What stands in the form before somebody touches it: the normal option, and nothing written. */
export function firstAnswers (effect) {
  const answers = { photos: {}, options: {}, words: {}, switches: {} }
  for (const piece of formOf(effect).filter(isKnown)) {
    if (hasOptions(piece)) answers.options[piece.key] = (optionsOf(piece).find(option => option.credits === effect.credits) ?? optionsOf(piece)[0])?.id ?? null
    else if (piece.type === 'switch') answers.switches[piece.key] = false
  }
  return answers
}

/** @returns what the form still needs: {key: text}. The server says the same, but only after the click. */
export function missingAnswers (effect, answers) {
  const missing = {}
  for (const piece of formOf(effect)) {
    if (isClip(piece)) { if (!answers.photos[piece.key]) missing[piece.key] = 'Choose a clip.' }
    else if (!isKnown(piece)) missing[piece.key] = 'The page does not know this question, so it cannot test this effect.'
    else if (piece.type === 'photo' && !piece.optional && !answers.photos[piece.key]) missing[piece.key] = 'Choose a photo.'
    else if (hasOptions(piece) && !answers.options[piece.key]) missing[piece.key] = 'Choose one.'
    else if (piece.type === 'words' && !piece.optional && !answers.words[piece.key]?.trim()) missing[piece.key] = 'Write something.'
    else if (piece.type === 'words' && (answers.words[piece.key]?.length ?? 0) > (piece.max ?? 200)) missing[piece.key] = `At most ${piece.max ?? 200} letters.`
    else if (isMust(piece) && !answers.switches[piece.key]) missing[piece.key] = 'Switch this on. Without it nothing is made.'
  }
  return missing
}

/** Only what is filled in: an optional piece that stays empty is left out. */
export function testBody (effect, steps, answers) {
  const filled = values => Object.fromEntries(Object.entries(values).filter(([, value]) => value !== null && value !== undefined && value !== ''))
  return { effect: effect.id, steps, photos: filled(answers.photos), options: filled(answers.options), words: filled(answers.words), switches: { ...answers.switches } }
}

/**
 * Files that the server made as a sample: puts them in, and what they say about the effect too.
 *
 * @returns what somebody should know about the length, or ''
 */
export function takeSample (id, { media, kind, seconds: length, sound }, what = 'result') {
  drafts.putMedia(media)
  if (what !== 'result') return ''
  // Otherwise the page goes on playing the clip from before
  if (kind === 'image') drafts.putMedia({ [`fx/${id}/loop`]: null, [`fx/${id}/full`]: null })
  if (!kind) return ''
  let says = ''
  drafts.change('effects', id, effect => {
    effect.kind = kind
    effect.sound = kind === 'video' && sound ? effect.sound ?? 'sound' : null
    if (kind !== 'video') { effect.seconds = null; return }
    const before = effect.seconds, ofFile = Math.max(1, Math.round(length ?? before ?? 5)), made = secondsMade(effect, null, null, drafts.now()?.models ?? {})
    // What people get is decided by the steps, or by their choice. A sample can be longer or shorter
    if (before && (made || hasLengths(pricedPiece(effect)))) {
      if (ofFile !== before) says = `This sample has ${ofFile} seconds. The length of the effect stays ${before}, because that is what its steps make.`
      return
    }
    effect.seconds = made ?? ofFile
    if (before && effect.seconds !== before) says = `The length of the video is ${effect.seconds} seconds now, as in this file. Before it was ${before}.`
  })
  return says
}

const whyNot = reason => (!reason ? '' : hasWords(reason) ? `${reasonWords(reason)}.` : `Reason: ${reason}`)

/** What to say about a test: {text, kind} */
export function stateWords ({ state, reason, verdict, isCurrent, steps }) {
  if (state === 'running') return { text: 'Running', kind: 'info' }
  if (state === 'failed') return { text: 'Failed', kind: 'bad', line: whyNot(reason) }
  if (state === 'refused') return { text: 'Refused', kind: 'warn', line: whyNot(reason) }
  if (verdict === 'approved') return { text: isCurrent === false ? 'Approved, but changed since' : 'Approved', kind: isCurrent === false ? 'quiet' : 'good' }
  if (verdict === 'rejected') return { text: 'Not good', kind: 'warn' }
  if (isCurrent === false) return { text: 'Old: the recipe was changed', kind: 'quiet' }
  return { text: steps === 'normal' ? 'Please look at it' : 'Done', kind: 'info' }
}

export const canApprove = test => test.state === 'done' && test.steps === 'normal' && test.isCurrent !== false && test.verdict !== 'approved'

/** The id of a start stays the same as long as nobody knows whether it began, so a second try never costs a second time. */
export function makeStarter (post, make = newId) {
  let id = null, known = ''
  return async body => {
    const says = JSON.stringify(body)
    if (!id || says !== known) [id, known] = [make(), says]
    try {
      const answer = await post({ id, ...body })
      id = null
      return answer
    } catch (error) {
      if (error.status >= 400 && error.status < 500) id = null
      throw error
    }
  }
}

// ---- The page

const WAYS = { normal: 'The normal steps', backup: 'The second way', free: 'The free picture' }
const LISTS = { normal: 'steps', backup: 'backup', free: 'free' }
const remembered = new Map() // Test photos that were used last for each question, until the page is closed

export async function open (root, id) {
  const [who] = await Promise.all([session().catch(() => null), drafts.flush().catch(() => {})])
  const effect = () => drafts.find('effects', id)
  const [photos, tests] = await Promise.all([api.get('/tests/photos'), api.get('/tests' + query({ effect: id }))]).then(([one, two]) => [one ?? [], two ?? []])
  const state = { photos, tests, shown: tests.find(test => test.state === 'running')?.id ?? tests[0]?.id ?? null, steps: 'normal', answers: firstAnswers(effect()), price: null }
  const fields = new Map()
  let isClosed = false, timer = null, turn = 0

  for (const piece of formOf(effect()).filter(isFile)) {
    const last = remembered.get(`${id} ${piece.key}`)
    if (state.photos.some(photo => photo.id === last)) state.answers.photos[piece.key] = last
  }

  // ---- The form

  const photoField = piece => {
    const what = isClip(piece) ? 'clip' : 'photo'
    const mine = () => state.photos.filter(photo => (photo.kind === 'clip') === (what === 'clip'))
    const holder = el('div', { class: 'stack is-tight' })
    const says = el('p', { class: 'field-problem', hidden: true })
    const choose = photo => {
      state.answers.photos[piece.key] = photo
      remembered.set(`${id} ${piece.key}`, photo)
      box.problem(null)
      drawPhotos()
    }
    const draw = () => {
      const chosen = state.answers.photos[piece.key]
      holder.replaceChildren(mine().length ? el('div', { class: 'e-photos' }, mine().map(photo => el('button', {
        type: 'button', class: 'pick', aria: { pressed: String(photo.id === chosen), label: photo.name || `Test ${what}` }, on: { click: () => choose(photo.id === chosen && piece.optional ? null : photo.id) }
      }, el('span', { class: 'poster' }, el('img', { src: fileUrl(`/tests/photos/${photo.id}/file`), alt: '', loading: 'lazy' })), el('span', { class: 'e-cut', text: photo.name || 'No name' }))))
        : el('p', { class: 'muted small', text: `No test ${what}s yet.` }),
      el('div', { class: 'row' }, fileButton(`Add a test ${what}`, what === 'clip' ? 'video/mp4,video/quicktime' : 'image/jpeg,image/png,image/webp', async file => {
        const most = what === 'clip' ? CLIP_BYTES : PHOTO_BYTES
        if (file.size > most) return toast(`This ${what} is too large. At most ${most / 1024 / 1024} MB.`)
        const photo = await api.send('POST', '/tests/photos' + query({ name: file.name.replace(/\.[^.]*$/, '').slice(0, 40) }), file)
        state.photos = [photo, ...state.photos]
        choose(photo.id)
      }, { small: true }), chosen ? button(`Delete this ${what}`, async () => {
        if (!await ask({ title: `Delete this test ${what}?`, text: 'It is deleted for all effects. Results that were made with it stay.', yes: 'Delete', danger: true })) return
        await api.del(`/tests/photos/${chosen}`)
        state.photos = state.photos.filter(photo => photo.id !== chosen)
        for (const key of Object.keys(state.answers.photos)) if (state.answers.photos[key] === chosen) state.answers.photos[key] = null
        drawPhotos()
      }, { small: true }) : null))
    }
    const box = el('div', { class: 'field', role: 'group', aria: { label: piece.label || piece.key } }, el('p', { class: 'label', text: piece.label || piece.key }), piece.hint ? el('p', { class: 'hint', text: piece.hint }) : null, holder, says)
    box.problem = text => { says.textContent = text ?? ''; says.hidden = !text }
    box.draw = draw
    draw()
    return box
  }
  const drawPhotos = () => fields.forEach(field => field.draw?.())

  const field = piece => {
    if (isClip(piece)) return photoField(piece)
    if (!isKnown(piece)) {
      const box = el('div', { class: 'stack is-tight' }, unknownBox(piece.label || piece.key || 'A question', piece))
      const says = el('p', { class: 'field-problem' })
      box.append(says)
      box.problem = text => { says.textContent = text ?? '' }
      return box
    }
    const { key, label = piece.key, hint } = piece, { answers } = state
    if (piece.type === 'photo') return photoField(piece)
    if (piece.type === 'words') return textField({ label, hint, max: piece.max ?? 200, rows: 2, onChange: text => { answers.words[key] = text; fields.get(key).problem(null) } })
    if (piece.type === 'switch') return switchField({ label, hint, onChange: isOn => { answers.switches[key] = isOn; fields.get(key).problem(null) } })
    return choiceField({ label, hint, value: answers.options[key], options: optionsOf(piece).map(option => ({ id: option.id, label: option.label || option.id })), onChange: chosen => { answers.options[key] = chosen; askPrice() } })
  }
  for (const piece of formOf(effect())) fields.set(piece.key, field(piece))

  const ways = Object.keys(WAYS).filter(way => effect().recipe?.[LISTS[way]]?.length)
  const wayField = ways.length > 1 ? choiceField({ label: 'What to try', value: 'normal', options: ways.map(way => ({ id: way, label: WAYS[way] })), onChange: way => { state.steps = way; askPrice() } }) : null

  // ---- The price, and the start

  const cost = el('div', { class: 'stack is-tight', role: 'status' })
  const begin = el('div', { class: 'row' })

  const drawPrice = (error = null) => {
    const { price } = state, isRunning = state.tests.some(test => test.state === 'running')
    cost.replaceChildren(error ? notice('bad', error.text ?? 'The cost could not be worked out.', button('Try again', askPrice, { small: true })) : !price ? el('p', { class: 'muted', text: ways.length ? 'Working out the cost…' : 'Write the steps of this effect first.' })
      : el('p', null, Number.isFinite(price.costMicros) ? ['One test costs ', el('strong', { text: usd(price.costMicros) })] : 'The cost is not known yet', `. Left for tests today: ${usd(Math.max(0, price.leftMicros ?? 0))} of ${usd(price.limitMicros ?? 0)}.`),
    price && !price.allowed ? notice('warn', price.why ?? 'A test is not possible right now.') : '')
    begin.replaceChildren(button(isRunning ? 'A test is running…' : 'Make a test', start, { kind: 'main', disabled: !price?.allowed || isRunning }))
  }

  async function askPrice () {
    const mine = ++turn
    state.price = null
    drawPrice()
    if (!ways.length) return
    try {
      const { effect: name, steps, options } = testBody(effect(), state.steps, state.answers)
      const price = await api.post('/tests/price', { effect: name, steps, options })
      if (mine !== turn || isClosed) return
      state.price = price
      drawPrice()
    } catch (error) {
      if (mine === turn && !isClosed) drawPrice(error)
    }
  }

  const send = makeStarter(body => api.post('/tests', body))

  async function start () {
    const { price } = state
    const missing = missingAnswers(effect(), state.answers)
    fields.forEach((box, key) => box.problem(missing[key] ?? null))
    if (Object.keys(missing).length) return toast('Something in the form is missing.')
    if (!await ask({ title: `Spend ${usd(price.costMicros)}?`, text: 'This makes one real result at the AI company. The money cannot come back, also when the result is not good.', yes: `Spend ${usd(price.costMicros)}` })) return
    try {
      const test = await send({ ...testBody(effect(), state.steps, state.answers), recipe: price.recipe, costMicros: price.costMicros })
      state.tests = [test, ...state.tests.filter(one => one.id !== test.id)]
      state.shown = test.id
      drawTests()
      watch()
    } catch (error) {
      if (['photo', 'words', 'agree'].includes(error.code) && fields.has(error.data?.key)) fields.get(error.data.key).problem(error.text)
      else showError(error)
      // It may have begun although no answer came
      await look().catch(() => {})
    }
    await askPrice()
  }

  // ---- Results

  const result = el('div', { class: 'stack' }), earlier = el('div')

  async function look () {
    const fresh = await api.get('/tests' + query({ effect: id })) ?? []
    if (isClosed) return
    const running = fresh.find(test => test.state === 'running')
    const wasRunning = state.tests.some(test => test.state === 'running')
    state.tests = fresh
    if (running) state.shown = running.id
    else if (!fresh.some(test => test.id === state.shown)) state.shown = fresh[0]?.id ?? null
    drawTests()
    if (running) watch()
    else if (wasRunning) drawPrice()
  }

  /** Asks every 3 seconds while one runs, also for one that began before this page was opened. */
  function watch () {
    clearTimeout(timer)
    const running = state.tests.find(test => test.state === 'running')
    if (!running || isClosed) return
    timer = setTimeout(async () => {
      if (!document.hidden) {
        try {
          const now = await api.get(`/tests/${running.id}`)
          if (isClosed) return
          if (now) state.tests = state.tests.map(test => test.id === now.id ? now : test)
          if (now?.state === 'running') drawElapsed(now)
          else { drawTests(); askPrice() }
        } catch (error) {
          // Without internet it asks again. One that is gone would be asked for ever
          if (error.status === 404) { state.tests = state.tests.filter(test => test.id !== running.id); drawTests(); drawPrice() }
        }
      }
      watch()
    }, EVERY)
  }

  const elapsed = el('p', { class: 'muted' })
  const drawElapsed = test => { elapsed.textContent = `Running for ${seconds(test.elapsed ?? 0)}. You can leave this page, it goes on.` }

  const judge = (test, what) => async () => {
    try {
      await api.post(`/tests/${test.id}/${what}`)
      toast(what === 'approve' ? 'Approved. This recipe can be published.' : 'Marked as not good.')
      if (what === 'approve') await drafts.load(true)
    } finally {
      await look()
    }
  }

  const asSample = test => {
    let moment = 'start', before = false
    const isVideo = test.kind === 'video', hasPhoto = formOf(effect()).some(piece => piece.type === 'photo')
    return button('Use as sample', async () => {
      const isYes = await ask({
        title: 'Use this as the sample?', text: 'Everybody sees it on the card and on the page of the effect after the next Publish. The sample of now is replaced. Use only faces of people who said yes.', yes: 'Use it',
        body: el('div', { class: 'stack' }, isVideo ? momentField(moment, now => { moment = now }) : null,
          hasPhoto ? checksField({ label: 'Before', options: [{ id: 'before', label: 'Also show the test photo as “before”' }], onChange: now => { before = now.length > 0 } }) : null)
      })
      if (!isYes) return
      const says = takeSample(id, await api.post(`/tests/${test.id}/use-as-sample` + query({ moment, before })))
      await drafts.flush()
      toast(`This is the sample now. ${says}`.trim())
      drawTests()
    })
  }

  function drawTests () {
    drawPrice()
    const test = state.tests.find(one => one.id === state.shown)
    if (!test) result.replaceChildren(empty('No test yet. The result comes here.'))
    else {
      const { text, kind, line } = stateWords(test), sample = drafts.find('media', `fx/${id}/full`) ?? drafts.find('media', `fx/${id}/large`) ?? drafts.find('media', `fx/${id}/poster`)
      const file = fileUrl(`/tests/${test.id}/file`)
      drawElapsed(test)
      result.replaceChildren(el('div', { class: 'row' }, badge(text, kind), el('span', { class: 'muted small', text: [WAYS[test.steps], ago(test.at), usd(test.costMicros)].filter(Boolean).join(', ') })),
        test.state === 'running' ? elapsed : '', line ? el('p', { text: line }) : '',
        test.state === 'done' ? el('div', { class: 'e-pair' }, el('figure', null, shown(test, file), el('figcaption', { class: 'muted small', text: 'The result' })), el('figure', null, mediaView(sample), el('figcaption', { class: 'muted small', text: 'The sample of now' }))) : '',
        test.state === 'done' ? el('div', { class: 'row' }, canApprove(test) ? button('Approve', judge(test, 'approve'), { kind: 'main', icon: 'check' }) : null,
          test.verdict !== 'rejected' && test.isCurrent !== false ? button('Not good', judge(test, 'reject')) : null, asSample(test)) : '',
        test.state === 'done' && test.isCurrent === false ? el('p', { class: 'muted small', text: 'The recipe was changed after this result, so it cannot be approved. Make a new test.' }) : '')
    }
    const others = state.tests.filter(one => one.id !== state.shown)
    earlier.replaceChildren(others.length ? card('Earlier tests', table(['When', 'What', 'Cost', ''], others.map(one => {
      const { text, kind } = stateWords(one)
      return [ago(one.at), badge(text, kind), usd(one.costMicros), button('Show', () => { state.shown = one.id; drawTests(); result.scrollIntoView({ block: 'center' }) }, { small: true })]
    }))) : '')
  }

  const title = effect().title || id
  root.append(pageHead(`Test: ${title}`, { back: `#/effects/${id}`, line: 'One real result, made in the same way as for users' }),
    who?.storage === false ? notice('warn', 'This server has no place for files, so tests do not work here.') : '',
    el('div', { class: 'e-test' }, card('Try it with', wayField, [...fields.values()], cost, begin), el('div', { class: 'stack' }, card('Result', result), earlier)))
  drawTests()
  askPrice()
  watch()
  return () => { isClosed = true; clearTimeout(timer) }
}

function shown (test, file) {
  const style = test.width && test.height ? { aspectRatio: `${test.width} / ${test.height}` } : null
  if (test.kind !== 'video') return el('img', { class: 'media', src: file + query({ what: 'result' }), alt: 'The result of the test', style })
  const video = el('video', { class: 'media', src: file + query({ what: 'result' }), poster: file + query({ what: 'poster' }), controls: true, loop: true, playsInline: true, preload: 'metadata', style })
  return video
}

export function momentField (value, onChange) {
  return choiceField({ label: 'The picture and the short clip on the card come from', value, options: [{ id: 'start', label: 'The beginning' }, { id: 'end', label: 'The end' }], onChange })
}

/** Some browsers do not know the films of a phone, and then only the name says it. */
export const isFilm = ({ type = '', name = '' }) => type.startsWith('video') || !type.startsWith('image') && /\.(mp4|mov|m4v|qt)$/i.test(name)

/** Uploads a sample. Asks first when it would turn a picture effect into a video effect or the other way round. */
export async function uploadSample (id, file, { what = 'result', moment = 'start' } = {}) {
  const effect = drafts.find('effects', id)
  if (file.size > 60 * 1024 * 1024) return toast('This file is too large. At most 60 MB.')
  const kind = isFilm(file) ? 'video' : 'image'
  if (what === 'result' && effect.kind && effect.kind !== kind && !await ask({
    title: kind === 'video' ? 'Make this a video effect?' : 'Make this a picture effect?',
    text: `Now it makes a ${effect.kind === 'video' ? 'video' : 'picture'}, and the sample must be the same. The steps then need a change too.`, yes: 'Yes, change it'
  })) return
  let says = ''
  try {
    says = takeSample(id, await api.send('POST', `/content/effects/${id}/sample` + query({ what, moment: what === 'result' ? moment : null }), file), what)
  } catch (error) {
    // It may have arrived although no answer came. Then the page must show the new files
    if (!error.status || error.status >= 500) await drafts.load(true).catch(() => {})
    throw error
  }
  toast(`Uploaded. ${says}`.trim())
  return true
}
