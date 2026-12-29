// A lower price for people who almost bought: the switch, the times, and which pack takes the place of which.
import { ApiError, api, drafts } from './api.js'
import { ask, button, card, choiceField, el, notice, numberField, pageHead, showError, switchField, textField, toast, usd } from './ui.js'
import { conflictCard, kept } from './notice-parts.js'
import { many } from './numbers.js'
import { peopleCard } from './offer-people.js'

const KEY = 'special offer'
const NAME = 'Special offer'
const BY_ITSELF = 'Automatic message'
const CHANGED = 'Somebody else changed this just now.'
const TIMES = [
  { id: 'wait', label: 'First after', unit: 'hours', hint: 'So long after somebody did not finish a purchase' },
  { id: 'hours', label: 'Lasts', unit: 'hours' },
  { id: 'days', label: 'Never again within', unit: 'days', hint: 'Also not for people who bought in this time. If you make it longer, change the privacy page too. Offers that are already deleted do not count any more.' }]
const FIELDS = { instead: 'Normal pack', productId: 'Product id of the offer', usdCents: 'US price' }

// ---- What is typed. It stays text, so that nothing of it is lost, also when it is no number

const NONE = { updated: null, on: false, messages: false, wait: 1, hours: 48, days: 90, pairs: [] }
const typed = value => (value === null || value === undefined ? '' : String(value))
const fromServer = ({ wait, hours, days, pairs }) => ({
  wait: typed(wait), hours: typed(hours), days: typed(days),
  pairs: (pairs || []).map(({ instead, productId, usdCents }) => ({ instead: typed(instead), productId: typed(productId), price: typed(usdCents === null || usdCents === undefined ? null : usdCents / 100) }))
})
const numberIn = text => (text.trim() ? Number(text.trim().replace(',', '.')) : null)
const centsIn = text => (numberIn(text) === null ? null : Math.round(numberIn(text) * 100))
const pairOut = ({ instead, productId, price }) => ({ instead, productId: productId.trim(), usdCents: centsIn(price) })
const isSame = (one, other) => JSON.stringify(one) === JSON.stringify(other)
// A text that is no number stays different from an empty field
const tidyNumber = text => (Number.isFinite(numberIn(text)) ? numberIn(text) : text.trim())
const tidyPairs = pairs => pairs.map(({ instead, productId, price }) => [instead, productId.trim(), tidyNumber(price)])
const tidy = values => [...TIMES.map(({ id }) => tidyNumber(values[id])), tidyPairs(values.pairs)]

/** What the server cannot say, because it never gets it: a text that is no number. */
export function problemsIn (mine) {
  const problems = TIMES.map(({ id }) => ({ field: id, text: !mine[id].trim() || !Number.isFinite(numberIn(mine[id])) ? 'Please write a number.' : Number.isInteger(numberIn(mine[id])) ? null : 'Please write a whole number.' }))
  mine.pairs.forEach(({ price }, i) => problems.push({ field: `pairs.${i}.usdCents`, text: Number.isFinite(numberIn(price) ?? 0) ? null : 'Please write a number.' }))
  return problems.filter(one => one.text)
}

/** Only what was changed. So the hours can be saved while something is wrong with a pack. */
export function changesIn (mine, base) {
  const changes = {}
  for (const { id } of TIMES) if (tidyNumber(mine[id]) !== tidyNumber(base[id])) changes[id] = numberIn(mine[id])
  if (!isSame(tidyPairs(mine.pairs), tidyPairs(base.pairs))) changes.pairs = mine.pairs.map(pairOut)
  return changes
}

const pairsInWords = pairs => pairs.map(({ instead, productId, price }) => `${instead || '…'} > ${productId || '…'} ${price ? '$' + price : 'without a price'}`).join(', ') || 'None'

export async function open (root) {
  const [first] = await Promise.all([api.get('/offer'), drafts.load()])
  const before = kept.get(KEY)
  let there = { ...NONE, ...first } // What the server has
  let base = before ? before.base : fromServer(there) // What my changes began with
  let mine = before ? before.mine : fromServer(there)
  let lane = Promise.resolve() // One change after the other, because each needs the time of the one before
  let isClosed = false
  let fields = new Map()
  const turnNews = el('div', { class: 'stack b-slot' })
  const messageNews = el('div', { class: 'stack b-slot' })
  const news = el('div', { class: 'stack b-slot' })
  const times = el('div', { class: 'stack' })
  const pairs = el('div', { class: 'stack' })
  const foot = el('div', { class: 'row b-slot' })

  const isChanged = () => !isSame(tidy(mine), tidy(base))
  const isConflict = () => isChanged() && !isSame(tidy(base), tidy(fromServer(there)))
  const keep = () => (isChanged() ? kept.set(KEY, { mine, base }) : kept.drop(KEY))

  /** Takes in what the server has. What was typed stays. */
  function take (answer) {
    const isUntouched = !isChanged()
    there = { ...NONE, ...answer }
    const now = fromServer(there)
    if (isUntouched) mine = now
    if (isUntouched || isSame(tidy(mine), tidy(now))) base = now
    keep()
  }

  // ---- the switch ----

  /** @param what on or messages, as the server calls them */
  async function turn (what, on) {
    const { field, name, text } = switches[what]
    field.set(!on)
    if (!await ask({ title: `Switch ${on ? 'on' : 'off'}: ${name}?`, yes: on ? 'Switch on' : 'Switch off', danger: !on, text: text(on) })) return
    field.set(on)
    lane = lane.catch(() => {}).then(() => sendTurn(what, on))
    await lane
  }

  async function sendTurn (what, on) {
    const { name, slot } = switches[what]
    slot.replaceChildren()
    let says = null
    try {
      take(await api.put('/offer', { updated: there.updated, [what]: on }) || { ...there, [what]: on })
      toast(`${name}: ${there[what] ? 'on' : 'off'}.`)
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      // Also after a lost answer the switch shows how it really is
      const fresh = await api.get('/offer').catch(() => null)
      if (fresh) take(fresh)
      says = error.code === 'problems' ? notice('bad', ['It was not switched on.', ...((error.data || {}).problems || []).map(sayOfSaved), isChanged() ? 'What you changed below is not saved yet.' : null].filter(Boolean).join(' '))
        : error.code === 'changed' ? notice('bad', `${CHANGED} This is how it is. Please switch again if you still want it.`)
          : fresh && fresh[what] === on ? notice('info', `${name} is ${on ? 'on' : 'off'} now.`) : notice('bad', `${name} was not changed. ${error.text}`)
    }
    if (isClosed) return
    draw()
    if (says) slot.replaceChildren(says)
    people.read()
  }

  /** A problem of a pair that is saved. The fields below may show others already. */
  function sayOfSaved ({ field: name, text }) {
    const pair = there.pairs[(/^pairs\.(\d+)\./.exec(name) || [])[1]]
    return pair ? `${pair.productId || pair.instead}: ${text}.` : `${text}.`
  }

  const switchOf = (what, name, hint) => switchField({ label: name, hint, value: there[what], onChange: on => turn(what, on).catch(error => { draw(); showError(error) }) })
  const switches = {
    on: {
      name: NAME, slot: turnNews, field: switchOf('on', NAME, 'The next time they open the app, they get the same pack for less.'),
      text: on => (on ? `Switch on only when the packs of all pairs are approved in the App Store and the privacy page names unfinished purchases. Otherwise people get an offer they cannot see, and no other one for ${there.days} days.`
        : 'Nobody sees an offer any more, also those who have one now. Whoever paid still gets the credits.')
    },
    messages: {
      name: BY_ITSELF, slot: messageNews, field: switchOf('messages', BY_ITSELF, 'On the day after an offer began, to people who saw it and did not come back. While this is off, only you send messages.'),
      text: on => (on ? 'From now on people who said yes to messages about offers get one without you.' : 'From now on only you send messages, with the button below.')
    }
  }
  const people = peopleCard()

  // ---- times and packs ----

  function showProblems (problems) {
    fields.forEach((one, name) => one.problem((problems.find(problem => problem.field === name) || {}).text || null))
    const others = problems.filter(one => !fields.has(one.field))
    news.replaceChildren(...(problems.length ? [notice('bad', ['Nothing is saved yet.', fields.size && others.length < problems.length ? 'Please correct what is marked above.' : null, ...others.map(one => `${one.text}.`)].filter(Boolean).join(' '))] : []))
    const first = [...fields].find(([name]) => problems.some(one => one.field === name))
    if (first) first[1].querySelector('input, select').focus()
  }

  async function save () {
    const problems = problemsIn(mine)
    showProblems(problems)
    if (problems.length) return
    lane = lane.catch(() => {}).then(send)
    await lane
  }

  async function send () {
    const sent = mine
    let says = null
    try {
      const answer = await api.put('/offer', { updated: there.updated, ...changesIn(sent, base) })
      base = sent
      take(answer || there)
      toast('Saved.')
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      if (error.code === 'problems') return isClosed ? undefined : showProblems((error.data || {}).problems || [])
      const fresh = await api.get('/offer').catch(() => null)
      if (fresh) take(fresh)
      if (error.code === 'changed') says = notice(isConflict() ? 'bad' : 'info', isConflict() || !isChanged() ? CHANGED : `${CHANGED} Your changes are still here. Please save again.`)
      else if (!isConflict()) says = fresh && !isChanged() ? notice('good', 'It is saved.') : notice('bad', `${error.text} What you typed is still here, but not saved.`)
    }
    if (isClosed) return
    draw()
    people.read()
    if (says) news.replaceChildren(says, ...news.children)
  }

  function change (fn) {
    fn()
    keep()
    drawFoot()
  }

  /** onText gets everything that is typed, also what is no number yet */
  function numberInput (name, { value, onText, ...rest }) {
    const input = numberField({ value: value === '' ? null : value, ...rest })
    input.addEventListener('input', event => {
      input.problem(null)
      change(() => onText(event.target.value))
    })
    fields.set(name, input)
    return input
  }

  function drawPair (pair, i) {
    const set = (name, value) => change(() => {
      mine = { ...mine, pairs: mine.pairs.map((one, at) => (at === i ? { ...one, [name]: value } : one)) }
      drawFacts()
    })
    const facts = el('div', { class: 'stack is-tight' })
    const drawFacts = () => facts.replaceChildren(...factsOf(mine.pairs[i]))
    const instead = choiceField({ label: FIELDS.instead, look: 'list', options: packs(), value: pair.instead, onChange: id => { instead.problem(null); set('instead', id) } })
    const productId = textField({ label: FIELDS.productId, value: pair.productId, hint: 'Exactly as in App Store Connect', onChange: id => { productId.problem(null); set('productId', id) } })
    fields.set(`pairs.${i}.instead`, instead)
    fields.set(`pairs.${i}.productId`, productId)
    const price = numberInput(`pairs.${i}.usdCents`, {
      label: FIELDS.usdCents, value: pair.price, step: 0.01, unit: 'US dollars', nullable: true, onText: text => set('price', text),
      hint: 'Only to work out what is left for us. People see the price from Apple, in their own money.'
    })
    drawFacts()
    return el('div', { class: 'stack b-tier', role: 'group', aria: { label: `Pair ${i + 1}` } }, facts, instead, el('div', { class: 'row b-two' }, productId, price),
      el('div', { class: 'row' }, button('Remove', () => remove(i), { small: true })))
  }

  /** The packs people can buy, and those of pairs that are not among them any more */
  function packs () {
    const all = new Map(((drafts.now().store || {}).packs || []).map(pack => [pack.productId, pack.credits]))
    for (const { instead, credits } of there.pairs) if (credits !== null || !all.has(instead)) all.set(instead, credits)
    return [...all].map(([id, credits]) => ({ id, label: credits ? `${many(credits)} credits, ${id}` : id }))
  }

  /** What the server worked out. It stands here only while it is about what stands in the fields. */
  function factsOf (pair) {
    const saved = there.pairs.find((one, i) => isSame(tidyPairs([fromServer(there).pairs[i]]), tidyPairs([pair])))
    if (!saved) return [el('p', { class: 'small muted' }, 'Save it to see what is left for us.')]
    const side = (name, cents, percent) => (cents === null ? null : `${name} ${usd(cents * 10000)}${percent === null ? '' : `, ${percent}% is left for us`}.`)
    return [
      el('p', {}, [saved.credits === null ? null : `${many(saved.credits)} credits.`, side('Normal price', saved.normalCents, saved.normalPercent), side('Offer', saved.usdCents, saved.percent)].filter(Boolean).join(' ')),
      ...(saved.problem ? [notice('warn', `${saved.problem}. So this pair gives no offer now.`)] : [])]
  }

  async function remove (i) {
    if (!await ask({ title: 'Remove this pair?', text: 'Offers already given go on. Whoever paid still gets the credits.', yes: 'Remove', danger: true })) return
    change(() => { mine = { ...mine, pairs: mine.pairs.filter((_, at) => at !== i) } })
    draw()
  }

  function add () {
    change(() => { mine = { ...mine, pairs: [...mine.pairs, { instead: '', productId: '', price: '' }] } })
    draw()
    fields.get(`pairs.${mine.pairs.length - 1}.instead`).querySelector('select').focus()
  }

  function conflict () {
    const now = fromServer(there)
    return conflictCard({
      rows: [...TIMES.map(({ id, label }) => [label, mine[id], now[id]]), ['Packs', pairsInWords(mine.pairs), pairsInWords(now.pairs)]].filter(([, my, their]) => my !== their),
      onMine: async () => { base = now; keep(); draw(); await save() },
      onTheirs: () => { base = mine = now; keep(); draw() }
    })
  }

  function drawFoot () {
    foot.replaceChildren(...(isConflict() ? [] : [button('Save', save, { kind: 'main', disabled: !isChanged() }), ...(isChanged()
      ? [button('Undo my changes', () => { mine = base; keep(); draw() }), el('span', { class: 'small warn' }, 'Not saved yet')] : [])]))
  }

  function draw () {
    for (const [what, { field, slot }] of Object.entries(switches)) {
      field.set(there[what])
      slot.replaceChildren()
    }
    news.replaceChildren(...(isConflict() ? [conflict()] : []))
    fields = new Map()
    times.replaceChildren(...TIMES.map(({ id, ...one }) => numberInput(id, { ...one, value: mine[id], onText: text => { mine = { ...mine, [id]: text } } })))
    pairs.replaceChildren(...(mine.pairs.length ? mine.pairs.map(drawPair) : [el('p', { class: 'muted' }, 'There is no pair, so nobody gets an offer.')]))
    drawFoot()
  }

  draw()
  if (before && isChanged() && !isConflict()) news.replaceChildren(notice('info', 'This is what you wrote before. It is not saved yet.'))
  root.append(pageHead('Offer', { line: 'A lower price for people who almost bought.' }),
    card(null, turnNews, switches.on.field),
    card(null, messageNews, switches.messages.field),
    people.box,
    card('Times', times, el('p', { class: 'small muted' }, 'A change counts for new offers. Offers already given keep their end.')),
    card('Packs', el('p', { class: 'muted' }, 'Each pair has a normal pack and the same credits for less.'), pairs, el('div', { class: 'row' }, button('New pair', add, { icon: 'add' }))),
    news, foot, el('p', {}, 'How it goes stands on the page ', el('a', { href: '#/funnel' }, 'Funnel'), '.'))
  people.read()
  return () => { isClosed = true; people.close() }
}
