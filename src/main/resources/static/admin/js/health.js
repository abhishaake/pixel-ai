// How the server is doing, and the switches that stop something at once.
import { api, drafts, query } from './api.js'
import { el, ask, badge, button, card, choiceField, empty, notice, pageHead, plural, seconds, showError, switchField, table, tabs, toast, when } from './ui.js'
import { sayDay } from './home-rules.js'
import { hasWords, reasonWords } from './reasons.js'

const EVERY = 30000
const SPANS = [{ id: 'day', label: '24 hours' }, { id: 'week', label: '7 days' }]
const LISTS = ['reasons', 'effects', 'notes', 'switches', 'offEffects', 'offModels', 'extra']

export async function open (root) {
  const [answer] = await Promise.all([api.get('/health'), drafts.load()])
  let health = read(answer)
  let span = 'day'
  let isClosed = false
  let isAsking = false
  let askedAt = Date.now()
  const own = new Map() // What was changed here: {value, turn}
  let turns = 0
  let withoutDraft = {} // {effects: {id: name}}: live, but their drafts are gone
  const parts = []
  const failed = el('div', { class: 'b-slot' })
  const time = el('span', { class: 'small muted' })

  function read (answer) {
    const next = { ...answer }
    LISTS.forEach(name => { next[name] = next[name] || [] })
    return next
  }

  /** A part is drawn again only when it says something else, so nobody loses the button under the finger. */
  function part (pick, draw) {
    const place = el('div', { class: 'stack b-slot' })
    let shown = null
    const one = () => {
      const now = pick(health)
      const says = JSON.stringify(now) || ''
      if (says === shown) return
      shown = says
      const controls = () => [...place.querySelectorAll('button, input, a')]
      const at = controls().indexOf(document.activeElement)
      place.replaceChildren(...[draw(now)].flat().filter(Boolean))
      const again = at >= 0 && controls()[at]
      if (again) again.focus()
    }
    parts.push(one)
    return place
  }

  function show () {
    time.textContent = health.at ? `From ${when(health.at)}. It looks again by itself.` : ''
    parts.forEach(one => one())
  }

  /** What somebody changed on this page. */
  function change (name, value) {
    own.set(name, { value, turn: ++turns })
    health = { ...health, [name]: value }
    show()
  }

  async function look () {
    if (isAsking || isClosed || document.hidden) return
    isAsking = true
    askedAt = Date.now()
    const began = turns
    try {
      const next = read(await api.get('/health'))
      // The server reads switches and notes anew for each answer. Only one that was asked for before a click can still be old
      own.forEach(({ value, turn }, name) => { if (turn > began) next[name] = value; else own.delete(name) })
      health = next
      if (isClosed) return
      failed.replaceChildren()
      show()
    } catch (error) {
      if (!isClosed) failed.replaceChildren(notice('warn', `These numbers may be old. ${error.text || 'They could not be read.'}`))
    } finally {
      isAsking = false
    }
  }

  // ---- switches ----

  async function turn (one, on, field) {
    if (!on) {
      field.set(true)
      if (!await ask({ title: `Switch off: ${one.label}?`, text: `${one.line ? one.line.replace(/\.$/, '') + '. ' : ''}It works at once.`, body: one.warning ? notice('warn', one.warning) : null, yes: 'Switch off', danger: true })) return
    }
    try {
      change('switches', await api.post(`/switches/${encodeURIComponent(one.id)}` + query({ on })) || health.switches.map(other => (other.id === one.id ? { ...other, on } : other)))
    } catch (error) {
      field.set(!on)
      showError(error)
    }
  }

  function switchesCard (switches) {
    return card('Off switches', el('p', { class: 'muted' }, 'They work at once, without Publish. What is being made now goes on.'), switches.map(one => {
      const field = switchField({ label: one.label || one.id, hint: one.line, value: one.on, onChange: on => turn(one, on, field) })
      return field
    }))
  }

  async function turnItem (part, id, on) {
    const list = part === 'effects' ? 'offEffects' : 'offModels'
    const answer = await api.post(`/content/${part}/${encodeURIComponent(id)}/switch` + query({ on }))
    change(list, on ? health[list].filter(one => one !== id) : [...new Set([...health[list], id])])
    toast(`${nameHere(part, id)} is ${on ? 'on' : 'off'}.${answer && answer.onPhones === false ? ' Phones do not see it yet. The server goes on trying.' : ''}`)
  }

  async function readOverview () {
    const overview = await api.get('/content/overview') || {}
    withoutDraft = overview.withoutDraft || {}
    return overview
  }

  /** Also of what is live and has no draft any more. */
  const nameHere = (part, id) => (drafts.find(part, id) ? nameOf(part, id) : (withoutDraft[part] || {})[id] || id)

  async function chooseOff (part) {
    const isModel = part === 'models', list = isModel ? 'offModels' : 'offEffects'
    const overview = await readOverview()
    const all = overview[part] || {}
    const ids = [...Object.keys(all).filter(id => all[id].live && !all[id].off), ...Object.keys(withoutDraft[part] || {}).filter(id => !health[list].includes(id))]
    const options = ids.map(id => ({ id, label: nameHere(part, id) })).sort((a, b) => a.label.localeCompare(b.label))
    if (!options.length) return toast('Nothing of this is live and on.')
    let chosen = null
    const field = choiceField({ label: isModel ? 'AI model' : 'Effect', look: 'list', options, onChange: id => { chosen = id } })
    const isSure = await ask({
      title: isModel ? 'Switch off an AI model' : 'Switch off an effect', body: field, yes: 'Switch off', danger: true,
      text: isModel ? 'Effects that need it stop too, unless they have a backup. It works at once.' : 'People can no longer make it. It works at once.'
    })
    if (!isSure) return
    if (!chosen) return toast('Nothing was chosen, so nothing was switched off.')
    await turnItem(part, chosen, false)
  }

  function offCard ({ effects, models }) {
    const row = part => id => el('div', { class: 'row b-line' }, badge('Off', 'bad'), el('span', { class: 'fill' }, nameHere(part, id)), button('Switch on', () => turnItem(part, id, true), { small: true }))
    return card('Single effects and AI models', effects.length + models.length ? null : el('p', { class: 'muted' }, 'All of them are on.'),
      effects.map(row('effects')), models.map(row('models')),
      el('div', { class: 'row' }, button('Switch off an effect', () => chooseOff('effects'), { small: true }), button('Switch off an AI model', () => chooseOff('models'), { small: true })))
  }

  // ---- notes ----

  async function noteDone (id) {
    await api.post(`/notes/${encodeURIComponent(id)}/done`)
    change('notes', health.notes.filter(note => note.id !== id))
  }

  const notesCard = notes => (notes.length ? card('Needs a look', notes.map(note => notice('bad',
    `${String(note.text).replace(/^\[CRITICAL\]\s*/, '')} (${note.count > 1 ? `${note.count} times, last on` : 'on'} ${when(note.last)})`,
    button('Done', () => noteDone(note.id), { small: true }))), el('p', { class: 'small muted' }, 'A note comes back when it happens again.')) : null)

  // ---- numbers ----

  function effectsTable ({ effects, span }) {
    const rows = effects.filter(one => counted(one[span]) > 0)
    return rows.length ? table(['Effect', 'Made', 'Failed', 'Refused', 'Usual time'], rows.map(one => {
      const { made = 0, failed = 0, refused = 0 } = one[span]
      return [effectName(one), number(made), failed ? el('span', { class: 'bad strong' }, number(failed)) : '0', number(refused), one.usual === null || one.usual === undefined ? '' : seconds(one.usual)]
    })) : empty('Nothing ended in this time.')
  }

  // Without it such a name is only an id
  if ([['effects', health.offEffects], ['models', health.offModels]].some(([part, ids]) => ids.some(id => !drafts.find(part, id)))) await readOverview().catch(() => {})
  root.append(pageHead('Health', { line: 'Only the 8.0 app. Tests are left out, except in the cost.' }), time, failed,
    part(now => now.notes, notesCard),
    part(({ running, waiting, late, held, messages }) => ({ running, waiting, late, held, messages }), tiles),
    part(now => now.switches, switchesCard),
    part(now => ({ effects: now.offEffects, models: now.offModels }), offCard),
    part(({ day, week }) => ({ day, week }), resultsCard),
    part(now => now.reasons, reasonsCard),
    part(({ cost, credit }) => ({ cost, credit }), costCard),
    card('By effect', tabs(SPANS, span, next => { span = next; show() }), part(({ effects }) => ({ effects, span }), effectsTable)),
    part(now => now.extra, extraCards))
  show()

  // 30 s after the last answer, also when the window was out of sight for a while
  const lookIfOld = () => { if (Date.now() - askedAt >= EVERY) look() }
  const timer = setInterval(look, EVERY)
  document.addEventListener('visibilitychange', lookIfOld)
  return () => {
    isClosed = true
    clearInterval(timer)
    document.removeEventListener('visibilitychange', lookIfOld)
  }
}

const counted = ({ made = 0, failed = 0, refused = 0 } = {}) => made + failed + refused
/** As text, so that every column begins under its head, also where a cell is coloured. */
const number = count => String(count || 0)
const dollars = usd => '$' + Number(usd || 0).toFixed(2)

function nameOf (part, id) {
  const record = drafts.find(part, id) || {}
  return record.title || record.name || id
}

/** An own idea has the id of its model. */
function effectName ({ id, title }) {
  if (id.startsWith('model:')) return `Own idea with ${nameOf('models', id.slice(6))}`
  return drafts.find('effects', id) ? el('a', { href: '#/effects/' + id }, title || id) : title || id
}

function tiles ({ running, waiting, late, held, messages }) {
  const tile = (number, words, href, isBad) => el(href ? 'a' : 'div', { class: 'b-tile', href }, el('span', { class: 'b-number' + (isBad ? ' bad' : '') }, String(number || 0)), el('span', { class: 'small muted' }, words))
  const { credits, people } = held || {}
  return el('div', { class: 'b-tiles' }, tile(running, 'being made now'), tile(waiting, 'waiting'), tile(late, 'later than usual', null, late > 0),
    tile(credits, `credits held, of ${plural(people || 0, 'person', 'people')}`), tile(messages, messages === 1 ? 'open message' : 'open messages', '#/messages', false))
}

function resultsCard ({ day, week }) {
  const both = [day || {}, week || {}]
  const share = ({ share }) => (share === null || share === undefined ? '' : el('span', { class: 'strong' }, `${share}%`))
  return card('Results', table(['', '24 hours', '7 days'], [
    ['Made', ...both.map(one => number(one.made))], ['Failed', ...both.map(one => number(one.failed))], ['Refused', ...both.map(one => number(one.refused))], ['Success', ...both.map(share)]]))
}

const reasonsCard = reasons => (reasons.length ? card('Why something did not work', table(['Reason', '24 hours', '7 days'], reasons.map(({ code, day, week }) => [
  hasWords(code) ? el('span', { class: 'b-reason' }, reasonWords(code), ' ', el('span', { class: 'small muted' }, code)) : code, number(day), number(week)]))) : null)

function costCard ({ cost, credit }) {
  const { limitUsd, days = [] } = cost || {}
  if (!days.length) return null
  const today = days[0].usd || 0
  const share = limitUsd > 0 ? today / limitUsd : 0
  return card('Cost of the AI',
    el('p', {}, el('span', { class: 'strong' + (share >= 0.8 ? ' bad' : '') }, `${dollars(today)} today`), limitUsd > 0 ? ` of at most ${dollars(limitUsd)}` : ''),
    limitUsd > 0 ? el('progress', { class: 'b-cost' + (share >= 0.8 ? ' is-high' : ''), max: 1, value: Math.min(1, share), aria: { label: 'Used of the limit for today' } }) : null,
    share >= 1 ? notice('bad', 'The limit for today is reached. The app asks people to try again later.') : null,
    creditLine(credit),
    table(['Day', 'Cost'], days.map(({ day, usd }) => [sayDay(day + 'T00:00', false), el('span', { class: 'b-money' }, dollars(usd))])),
    el('p', { class: 'small muted' }, 'Tests count here too, and a day begins at midnight UTC.'))
}

/** Only what the page fal.ai read last. Nobody is asked for it here. */
function creditLine (credit) {
  if (!credit) return null
  const words = `${dollars(credit.usd)} left at fal.ai, read on ${when(credit.at)}.`
  const link = el('a', { href: '#/fal' }, 'Look at fal.ai')
  return credit.low ? notice('warn', `${words} That is low.`, link) : el('p', {}, words + ' ', link)
}

/** Whatever the server adds later. */
const extraCards = extra => extra.map(({ title, rows }) => card(title, el('div', { class: 'table-box' }, el('table', {}, el('tbody', {}, (rows || []).map(row => el('tr', {}, row.map(cell => el('td', {}, String(cell === null || cell === undefined ? '' : cell))))))))))
