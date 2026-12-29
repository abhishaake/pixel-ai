// What messages about finished items say, what is switched on, and whether Apple takes them from us.
import { ApiError, api } from './api.js'
import { ask, button, card, el, go, notice, pageHead, showError, switchField, textField, toast } from './ui.js'
import { appleWords, bubble, conflictCard, kept, textProblem } from './notice-parts.js'

const LONGEST_TITLE = 60
const LONGEST_BODY = 120
const KEY = 'texts of messages'
/** What each one costs us, in one sentence. `on` or `off`: what is asked before it is turned that way. */
const SWITCHES = [
  { id: 'ready', label: 'Tell people when their item is ready', line: 'Also when it did not work. This costs us nothing.', off: 'Nobody is told any more when a video or picture is ready, and the app does not offer it.' },
  { id: 'ideas', label: 'Suggestions', line: 'For people who switched them on in the app, at most one in 7 days. This costs us nothing.', off: 'Started suggestions wait until this is on again.' },
  { id: 'weekly', label: 'A free picture each week', line: 'For signed-in people who never bought and made nothing for 7 days. We pay the AI company for each picture, within the daily limit for free pictures.', on: 'From now on we pay the AI company for these pictures. The daily limit for free pictures stays the most.' },
  { id: 'friend', label: 'Bring a friend', line: 'After the first real purchase of a friend both get 45 credits, so each friend costs us 90 credits. At most 10 friends for each person.', on: 'Apple does not clearly allow credits for invitations, so its review can refuse the app. It is safer to leave this off until the first version is approved.', off: 'New codes do not work any more. Whoever used a code before still gets the credits.' }]
const TEXTS = {
  readyTitle: 'Ready: title', readyVideo: 'Ready: text for a video', readyPicture: 'Ready: text for a picture',
  failedTitle: 'Did not work: title', failedBody: 'Did not work: text when credits come back', failedFree: 'Did not work: text for a free one'
}
const EXAMPLES = [['A video is ready', 'readyTitle', 'readyVideo'], ['A picture is ready', 'readyTitle', 'readyPicture'], ['It did not work', 'failedTitle', 'failedBody'], ['A free one did not work', 'failedTitle', 'failedFree']]
/** Only for the examples on this page. */
const fill = text => String(text || '').replaceAll('{credits}', '260').replaceAll('{effect}', 'Birthday Wish')
const nameOf = id => (Object.hasOwn(TEXTS, id) ? TEXTS[id] : id)
const longest = id => (id.endsWith('Title') ? LONGEST_TITLE : LONGEST_BODY)

/** In our words, or null. The server checks the same. */
export function problemOfText (id, text) {
  return textProblem(text, longest(id)) || (/[{}]/.test(String(text).replace(/\{(effect|credits)\}/g, '')) ? 'Only {effect} and {credits} can stand in { }.' : null)
}

export async function open (root) {
  const [features, messages] = await Promise.all([api.get('/features'), api.get('/messages')])
  const texts = textsPart(messages || {})
  root.append(pageHead('Notifications', { line: 'Messages on the lock screen. For news about effects see Suggestions.', actions: [button('Write a suggestion', () => go('#/ideas'))] }),
    ...featuresPart(features || {}), texts.node)
  return texts.close
}

// ---- Apple and the switches ----

function featuresPart (first) {
  let now = first
  let lane = Promise.resolve() // One change after the other, because each needs the time of the one before
  const news = el('div', { class: 'stack b-slot' })
  const apple = el('div', { class: 'stack' })
  const fields = new Map()

  const draw = () => {
    apple.replaceChildren(appleCard(now.push || {}))
    fields.forEach((field, id) => field.set(now[id] === true))
  }

  async function turn (one, on) {
    const field = fields.get(one.id)
    const warning = one[on ? 'on' : 'off']
    if (warning) {
      field.set(!on)
      if (!await ask({ title: `Switch ${on ? 'on' : 'off'}: ${one.label}?`, text: `${warning} It works at once.`, yes: on ? 'Switch on' : 'Switch off', danger: !on })) return
      field.set(on)
    }
    lane = lane.then(() => send(one, on))
    await lane
  }

  async function send (one, on) {
    news.replaceChildren()
    try {
      const { updated = null, ready, ideas, weekly, friend } = now
      now = await api.put('/features', { updated, ready, ideas, weekly, friend, [one.id]: on }) || { ...now, [one.id]: on }
      toast(`${one.label}: ${now[one.id] ? 'on' : 'off'}.`)
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      // Also after a lost answer the switches show how it really is
      const fresh = await api.get('/features').catch(() => null)
      if (fresh) now = fresh
      const isDone = fresh && fresh[one.id] === on
      news.replaceChildren(isDone ? notice('info', `${one.label} is ${on ? 'on' : 'off'} now.`)
        : notice('bad', error.code === 'changed' ? 'Somebody else changed the switches just now. This is how they are. Please switch again if you still want it.' : `${one.label} was not changed. ${error.text}`))
    }
    draw()
  }

  SWITCHES.forEach(one => fields.set(one.id, switchField({ label: one.label, hint: one.line, value: now[one.id] === true, onChange: on => turn(one, on).catch(error => { draw(); showError(error) }) })))
  draw()
  return [apple, card('What is switched on', el('p', { class: 'muted' }, 'These work at once, without Publish.'), news, [...fields.values()])]
}

function appleCard ({ on, sentToday, givenUpToday, waiting, lastProblem }) {
  return card('Apple',
    on ? notice('good', 'Our key from Apple is on the server, so messages can be sent.')
      : notice('warn', 'There is no key from Apple on the server, so no message is sent. Everything else works, and the app does not offer messages. The key is made at developer.apple.com, under Keys, and put into the settings of the server.'),
    on ? el('p', {}, `Today: ${sentToday || 0} sent, ${givenUpToday || 0} given up after an hour, ${waiting || 0} waiting now.`, ' ', el('span', { class: 'small muted' }, 'The day begins at midnight UTC.')) : null,
    lastProblem ? notice('warn', `The last problem: ${appleWords(lastProblem)}`) : null)
}

// ---- the texts ----

function textsPart (first) {
  const read = ({ updated = null, texts }) => ({ updated, texts: { ...texts } })
  const before = kept.get(KEY)
  let there = read(first) // What the server has
  let base = before ? before.base : there // What my texts began with
  let mine = before ? before.mine : { ...there.texts }
  let sent = before ? before.sent : null // The last try, also when no answer came
  let isClosed = false
  const news = el('div', { class: 'stack b-slot' })
  const place = el('div', { class: 'stack' })
  const samples = el('div', { class: 'c-samples' })
  const foot = el('div', { class: 'row b-slot' })
  let fields = new Map()

  const isSame = (one, other) => JSON.stringify(Object.entries(one).map(([id, text]) => [id, String(text).trim()]).sort()) === JSON.stringify(Object.entries(other).map(([id, text]) => [id, String(text).trim()]).sort())
  const isChanged = () => !isSame(mine, base.texts)
  const isConflict = () => isChanged() && there.updated !== base.updated
  const keep = () => (isChanged() ? kept.set(KEY, { mine, base, sent }) : kept.drop(KEY))

  /** Takes in what the server has. My texts stay, unless nothing was changed in them. */
  function take (answer) {
    const isUntouched = !isChanged()
    there = read(answer || {})
    if (isUntouched || isSame(mine, there.texts) || sent && isSame(sent, there.texts)) base = there
    if (isUntouched) mine = { ...there.texts }
    keep()
  }

  function showProblems (problems) {
    fields.forEach((field, id) => field.problem((problems.find(one => one.field === id) || {}).text || null))
    const others = problems.filter(one => !fields.has(one.field))
    news.replaceChildren(...(problems.length ? [notice('bad', ['Nothing is saved yet. Please correct what is marked below.', ...others.map(one => one.text)].join(' '))] : []))
    // The button is far below the first one
    const first = [...fields].find(([id]) => problems.some(one => one.field === id))
    if (first) first[1].querySelector('input, textarea').focus()
  }

  /** @param texts null: the usual ones again */
  async function put (texts) {
    sent = texts
    try {
      const answer = await api.put('/messages', { updated: base.updated, texts: texts || {} }) || { texts: texts || mine }
      const isStill = !texts || isSame(mine, texts)
      there = base = read(answer)
      if (isStill) mine = { ...there.texts }
      sent = null
      keep()
      if (isClosed) return
      draw()
      toast('Saved. The next message has these texts.')
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      if (error.code === 'problems') return showProblems((error.data || {}).problems || [])
      const fresh = await api.get('/messages').catch(() => null)
      if (fresh) take(fresh)
      if (isClosed) return
      draw()
      if (isConflict()) return
      if (error.code !== 'changed') news.replaceChildren(fresh && !isChanged() ? notice('good', 'It is saved.') : notice('bad', `${error.text} Your texts are still here, but not saved.`))
      else news.replaceChildren(notice('info', 'Somebody else changed the texts just now. This is how they are.'))
    }
  }

  async function save () {
    const problems = Object.keys(mine).map(id => ({ field: id, text: problemOfText(id, mine[id]) })).filter(one => one.text)
    showProblems(problems)
    if (!problems.length) await put(Object.fromEntries(Object.entries(mine).map(([id, text]) => [id, text.trim()])))
  }

  async function usual () {
    if (!await ask({ title: 'Use the usual texts again?', text: 'All texts go back to those the app came with. What stands here now is lost.', yes: 'Use them', danger: true })) return
    news.replaceChildren()
    await put(null)
  }

  function drawSamples () {
    samples.replaceChildren(...EXAMPLES.filter(([, title, body]) => title in mine && body in mine).map(([name, title, body]) =>
      el('div', { class: 'stack is-tight' }, el('p', { class: 'small muted' }, name), bubble(fill(mine[title]).trim(), fill(mine[body]).trim()))))
  }

  function drawFoot () {
    foot.replaceChildren(...(isConflict() ? [] : [button('Save', save, { kind: 'main', disabled: !isChanged() }), isChanged() ? button('Undo my changes', () => { mine = { ...base.texts }; keep(); news.replaceChildren(); draw() }) : null, button('Use the usual texts', usual), isChanged() ? el('span', { class: 'small warn' }, 'Not saved yet') : null].filter(Boolean)))
  }

  function draw () {
    news.replaceChildren(...(isConflict() ? [conflictCard({
      rows: [...new Set([...Object.keys(mine), ...Object.keys(there.texts)])].filter(id => (mine[id] || '').trim() !== (there.texts[id] || '').trim()).map(id => [nameOf(id), mine[id] || '', there.texts[id] || '']),
      onMine: async () => { base = there; keep(); draw(); await save() },
      onTheirs: () => { base = there; mine = { ...there.texts }; keep(); draw() }
    })] : []))
    fields = new Map(Object.keys(mine).map(id => {
      const field = textField({
        label: nameOf(id), value: mine[id], max: longest(id), onChange: text => {
          mine = { ...mine, [id]: text }
          field.problem(problemOfText(id, text))
          if (!isConflict() && !Object.keys(mine).some(one => problemOfText(one, mine[one]))) news.replaceChildren()
          keep()
          drawSamples()
          drawFoot()
        }
      })
      return [id, field]
    }))
    place.replaceChildren(...fields.values())
    drawSamples()
    drawFoot()
  }

  draw()
  if (before && isChanged() && !isConflict()) news.replaceChildren(notice('info', 'This is what you wrote before. It is not saved yet.'))
  const node = card('What messages say', el('p', { class: 'muted' }, '{effect} becomes the name of the effect, and {credits} the number of credits that came back. Nothing else can be filled in, so a message never shows anything private.'),
    news, samples, place, foot, el('p', { class: 'small muted' }, 'The examples are for “Birthday Wish” with 260 credits.'))
  return { node, close: () => { isClosed = true } }
}
