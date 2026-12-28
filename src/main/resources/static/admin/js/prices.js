// The credits page with its packs, and the AI models with their costs and prices.
import { api, drafts } from './api.js'
import {
  el, ask, askText, badge, button, card, effectPicture, go, notice, numberField, pageHead, plural, priceView, problemsAt, sortable, switchField,
  table, tabs, textField, unknownBox, unknownFields, usd
} from './ui.js'
import { checking, following, loadRules, notChecked, screen } from './sections.js'
import { sayProblem } from './home-rules.js'

const TABS = [{ id: 'store', label: 'Credits page' }, { id: 'models', label: 'AI models' }]
const KNOWN_STORE = ['id', 'title', 'line', 'packs', 'links', 'ads', 'updated']
const KNOWN_PACK = ['productId', 'credits', 'usdCents', 'badge', 'line']
const LINKS = {
  terms: ['Terms', 'Apple refuses an app without it'],
  privacy: ['Privacy', 'Apple refuses an app without it'],
  help: ['Help', null],
  rules: ['Which photos may be used', null],
  companies: ['Which companies get photos and words', null],
  app: ['The app in the App Store', 'People send it to friends. It begins with https://apps.apple.com']
}
const KNOWN_MODEL = ['id', 'ready', 'name', 'line', 'badge', 'provider', 'endpoint', 'textEndpoint', 'kind', 'photoField', 'maxPhotos', 'endField', 'clipField',
  'resultField', 'maxWords', 'shapes', 'shapeWithPhoto', 'shown', 'order', 'tiers', 'updated']
const KNOWN_TIER = ['id', 'label', 'costMicros', 'credits', 'seconds', 'sound', 'settings']

export async function open (root, path) {
  const [, rules] = await Promise.all([drafts.load(), loadRules()])
  return screen(root, onClose => (path[0] === 'model' ? drawModel(root, onClose, rules, path[1]) : drawTab(root, onClose, rules, path[0] === 'models' ? 'models' : 'store')))
}

function drawTab (root, onClose, rules, tab) {
  root.append(pageHead('Prices', { line: tab === 'store' ? 'What people see when they buy credits.' : 'What the AI costs us, and what an own idea costs people.' }),
    tabs(TABS, tab, next => go(next === 'store' ? '#/prices' : '#/prices/models')))
  root.append(el('div', { class: 'stack' }, tab === 'store' ? storePart(onClose, rules) : modelsPart(onClose, rules)))
}

// ---- effects that leave too little ----

/** The worst first. `before` is the same answer from when the page was opened. */
export function tooLittle (overview, before, lowest) {
  const percent = (answer, id) => {
    const prices = (((answer.effects || {})[id] || {}).prices) || []
    return prices.length ? Math.min(...prices.map(price => price.percent)) : null
  }
  return Object.keys(overview.effects || {}).map(id => ({ id, now: percent(overview, id), before: percent(before, id) }))
    .filter(one => one.now !== null && one.now < lowest).sort((a, b) => a.now - b.now)
}

/** Follows every change of a cost or a pack. onAnswer gets the overview too, for the marks in a list. */
function lowEffects (onClose, rules, onAnswer = () => {}) {
  const place = el('div', { class: 'stack b-slot' })
  let first = null
  onClose(following(async () => await api.get('/content/overview') || {}, (overview, error) => {
    if (error) return place.replaceChildren(notChecked(error))
    first = first || overview
    onAnswer(overview)
    const low = tooLittle(overview, first, rules.lowestPercent)
    place.replaceChildren(...(low.length
      ? [notice('bad', `${plural(low.length, 'effect')} ${low.length === 1 ? 'leaves' : 'leave'} us less than ${rules.lowestPercent}%. Raise the price in the effect, or lower the cost.`),
          el('div', { class: 'b-low' }, low.map(lowLine))]
      : []))
  }))
  return place
}

function lowLine ({ id, now, before }) {
  const effect = drafts.find('effects', id)
  return el('a', { class: 'b-low-line', href: '#/effects/' + id }, effectPicture(effect, { small: true }), el('span', { class: 'fill' }, (effect && effect.title) || id),
    el('span', { class: 'bad strong' }, `${now}% left`), before !== null && before !== now ? el('span', { class: 'small muted' }, `was ${before}%`) : null)
}

// ---- the credits page ----

const storeNow = () => drafts.now().store || {}
const changeStore = fn => drafts.change('store', null, store => {
  store.packs = store.packs || []
  fn(store)
})

function storePart (onClose, rules) {
  const wrong = el('div', { class: 'stack b-slot' })
  const packs = packsCard()
  const store = storeNow()
  const inputs = {
    title: textField({ label: 'Title', value: store.title, onChange: title => changeStore(record => { record.title = title }) }),
    line: textField({
      label: 'Small line under it', value: store.line, nullable: true, rows: 2, hint: 'Never write an amount of money. It is different in every country',
      onChange: line => changeStore(record => { record.line = line })
    })
  }
  const links = Object.fromEntries(Object.entries(LINKS).map(([name, [label, hint]]) => [name, textField({
    label, hint, value: (store.links || {})[name], nullable: true, placeholder: 'https://',
    onChange: address => changeStore(record => { record.links = { ...record.links, [name]: address && address.trim() } })
  })]))
  const unknown = unknownFields(store, KNOWN_STORE)
  const unknownLinks = unknownFields(store.links, Object.keys(LINKS))

  onClose(checking('store', null, (answer, error) => {
    if (error) return wrong.replaceChildren(notChecked(error))
    const { texts, left, warned } = sortStoreProblems(answer.problems)
    Object.entries({ ...inputs, ...links }).forEach(([name, input]) => input.problem(texts[name] || null, { warning: warned.includes(name) }))
    wrong.replaceChildren(...left.map(problem => notice(problem.error ? 'bad' : 'warn', sayProblem(problem.what, null))))
    packs.problems(answer.problems)
  }))
  return [wrong, packs.element, lowEffects(onClose, rules),
    card('Words', inputs.title, inputs.line),
    card('Links', el('p', { class: 'muted' }, 'Our own pages on the web. The app leaves out what is empty.'), Object.values(links), unknownLinks ? unknownBox('More links', unknownLinks) : null),
    adsCard(store),
    unknown ? unknownBox('More of the credits page', unknown) : null]
}

/** texts: by the name of the field. warned: the names whose text stops nothing. left: what belongs to no field. Problems of a pack are shown in the pack. */
export function sortStoreProblems (problems) {
  const texts = {}
  const left = []
  const warned = []
  for (const problem of problems) {
    const link = problem.where === 'Links' && /^the address of the page (\w+) (.+)$/.exec(problem.what)
    if (problem.where.startsWith('Pack ')) continue
    if (link && Object.hasOwn(LINKS, link[1])) {
      texts[link[1]] = 'The address ' + link[2]
      if (!problem.error) warned.push(link[1])
    } else if (problem.what.startsWith('the title is missing')) texts.title = 'Write a title'
    else left.push(problem)
  }
  return { texts, left, warned }
}

function adsCard (store) {
  const ads = store.ads || {}
  const field = (name, label, hint) => switchField({
    label, hint, value: Boolean(ads[name]),
    onChange: on => changeStore(record => { record.ads = { home: false, afterResult: false, ...record.ads, [name]: on } })
  })
  const unknown = unknownFields(ads, ['home', 'afterResult'])
  return card('Ads', el('p', { class: 'muted' }, 'People who bought credits never see one. To stop all ads at once, use the switch in Health.'),
    field('home', 'On Home'), field('afterResult', 'After a result', 'When somebody closes a finished picture or video'), unknown ? unknownBox('More about ads', unknown) : null)
}

// ---- packs ----

/** The name as App Store Connect allows it. Null when it is fine. */
export function packProblem (name, packs) {
  if (!/^[A-Za-z0-9._]+$/.test(name)) return 'Only letters, numbers, dots and _'
  return packs.some(pack => pack.productId === name) ? 'This pack is there already' : null
}

/** What was ever for sale keeps its credits. For a new one the number at the end of its name is a good guess. */
export function newPack (productId, packCredits) {
  const end = /[._](\d{1,6})$/.exec(productId)
  return { productId, credits: givenCredits(productId, packCredits) ?? (end ? Number(end[1]) : 0), usdCents: 0, badge: null, line: null }
}
const givenCredits = (productId, packCredits) => (Object.hasOwn(packCredits || {}, productId) ? packCredits[productId] : null)

/** The records of now in the new order, so that nothing that was typed meanwhile is lost. */
export function inNewOrder (packs, moved) {
  const chosen = new Set(moved.map(pack => packs.find(one => one.productId === pack.productId)).filter(Boolean))
  return [...chosen, ...packs.filter(pack => !chosen.has(pack))]
}

function packsCard () {
  const place = el('div')
  const opened = new Set()
  let boxes = new Map()
  let last = []
  const packsNow = () => storeNow().packs || []
  const showProblems = () => boxes.forEach((box, id) => box.problems(problemsAt(last, 'Pack ' + id)))
  const drawPacks = () => {
    boxes = new Map()
    const packs = packsNow()
    if (packs.length === 0) {
      place.replaceChildren(notice('bad', 'There are no packs. Nobody can buy credits.'))
      return
    }
    place.replaceChildren(sortable({
      items: packs, id: pack => pack.productId, name: pack => plural(pack.credits, 'credit'),
      draw: ({ productId }) => {
        const box = packBox(packsNow().find(pack => pack.productId === productId), opened)
        boxes.set(productId, box)
        return box
      },
      onMove: moved => { changeStore(store => { store.packs = inNewOrder(store.packs, moved) }); showProblems() },
      onRemove: removePack
    }))
    showProblems()
  }
  async function removePack (pack) {
    const now = packsNow().find(one => one.productId === pack.productId)
    if (!await ask({
      title: `Remove the pack of ${plural(now.credits, 'credit')}?`, yes: 'Remove', danger: true,
      text: 'It leaves the credits page with the next Publish. Who bought it keeps the credits. In App Store Connect nothing changes.'
    })) return
    changeStore(store => { store.packs.splice(store.packs.findIndex(one => one.productId === pack.productId), 1) })
    drawPacks()
  }
  async function add () {
    const productId = await askText({
      title: 'New pack', label: 'Product name', yes: 'Add', check: name => packProblem(name.trim(), packsNow()),
      text: 'First make it in App Store Connect, as a consumable. Then write exactly the same name here. Without it there, nobody can buy this pack.'
    })
    if (productId === null) return
    opened.add(productId.trim())
    changeStore(store => { store.packs.push(newPack(productId.trim(), drafts.now().packCredits)) })
    drawPacks()
  }
  drawPacks()
  return {
    element: card('Packs', el('p', { class: 'muted' }, 'The app shows them in this order. The pack with the most credits for the money decides what is left of every price.'), place,
      el('div', { class: 'row' }, button('New pack', add, { icon: 'add' }))),
    problems: problems => { last = problems; showProblems() }
  }
}

function packBox (pack, opened) {
  const id = pack.productId
  const mark = el('span')
  const wrong = el('div', { class: 'stack b-slot' })
  const says = el('span', { class: 'strong fill' })
  const change = fn => {
    const store = changeStore(record => fn(record.packs.find(one => one.productId === id)))
    say(store.packs.find(one => one.productId === id))
  }
  const say = now => { says.textContent = `${plural(now.credits, 'credit')} for ${usd(now.usdCents * 10000)}` + (now.badge ? `, “${now.badge}”` : '') }
  say(pack)

  const given = givenCredits(id, drafts.now().packCredits)
  const isFixed = given !== null
  const credits = numberField({
    label: 'Credits', value: pack.credits || null, min: 1, max: 100000, disabled: isFixed,
    hint: isFixed ? 'Fixed, because it was for sale with this number. Another number needs a new pack' : 'Fixed for ever once it was published',
    onChange: value => change(record => { record.credits = value })
  })
  const repair = isFixed && pack.credits !== given
    ? notice('bad', `This pack was sold with ${plural(given, 'credit')}.`, button(`Use ${given}`, () => {
      change(record => { record.credits = given })
      credits.set(given)
      repair.hidden = true
    }, { small: true }))
    : null
  const unknown = unknownFields(pack, KNOWN_PACK)
  const box = el('details', { class: 'b-pack' },
    el('summary', { class: 'row' }, says, mark, el('span', { class: 'small muted b-pack-id' }, id), el('span', { class: 'small strong b-open' }, 'Change')),
    el('div', { class: 'stack b-pack-body' }, wrong, repair, credits,
      numberField({
        label: 'Price in App Store Connect', value: pack.usdCents ? pack.usdCents / 100 : null, min: 0.01, max: 1000, step: 0.01, unit: 'US dollars',
        hint: 'Only to work out what is left for us. People see the price from Apple, in their own money', onChange: dollars => change(record => { record.usdCents = Math.round(dollars * 100) })
      }),
      textField({ label: 'Line', value: pack.line, nullable: true, hint: 'Such as “1 video, any effect”', onChange: line => change(record => { record.line = line }) }),
      textField({ label: 'Badge', value: pack.badge, nullable: true, hint: 'A short word, such as “Popular”. May stay empty', onChange: word => change(record => { record.badge = word }) }),
      unknown ? unknownBox('More of this pack', unknown) : null))
  box.open = opened.has(id)
  box.addEventListener('toggle', () => { if (box.open) opened.add(id); else opened.delete(id) })
  box.problems = problems => {
    const errors = problems.filter(problem => problem.error).length
    mark.replaceChildren(...(errors ? [badge(plural(errors, 'problem'), 'bad')] : []))
    wrong.replaceChildren(...problems.map(problem => notice(problem.error ? 'bad' : 'warn', sayProblem(problem.what, null))))
  }
  return box
}

// ---- models ----

export const sortModels = models => Object.values(models).sort((a, b) => a.order - b.order || (a.id < b.id ? -1 : 1))
const kindOf = model => ({ video: 'Video', image: 'Picture' })[model.kind] || String(model.kind)

function modelsPart (onClose, rules) {
  const marks = new Map()
  let overview = {}
  const showMarks = () => marks.forEach((mark, id) => mark.replaceChildren(...modelBadges(drafts.find('models', id), (overview.models || {})[id])))
  const list = sortable({
    items: sortModels(drafts.now().models), id: model => model.id, name: model => model.name || model.id,
    draw: ({ id }) => {
      const mark = el('span', { class: 'row' })
      marks.set(id, mark)
      return modelRow(drafts.find('models', id), mark, showMarks)
    },
    onMove: moved => {
      moved.forEach((model, i) => drafts.change('models', model.id, record => { record.order = 10 * (i + 1) }))
      showMarks()
    }
  })
  showMarks()
  return [
    lowEffects(onClose, rules, answer => { overview = answer; showMarks() }),
    card(null, el('p', { class: 'muted' }, 'People choose one of these for an own idea, in this order. Effects can use every model, also one that is not shown.'), list,
      el('p', { class: 'small muted' }, 'A new model comes through a script. To stop one at once, use the switch in Health.'))]
}

function modelBadges (model, live) {
  return [
    ...(live && live.off ? [badge('Switched off', 'bad')] : []),
    ...(model.ready ? [] : [badge('Not ready', 'warn')]),
    ...(live && live.changed ? [badge('Changed', 'info')] : [])]
}

function modelRow (model, mark, onChange) {
  const sold = (model.tiers || []).filter(tier => tier.credits !== null && tier.credits !== undefined)
  return el('div', { class: 'row b-model' },
    el('button', { type: 'button', class: 'b-part fill', on: { click: () => go('#/prices/model/' + model.id) } },
      el('span', { class: 'row' }, el('span', { class: 'strong' }, model.name || model.id), mark),
      el('span', { class: 'small muted' }, `${kindOf(model)}. ` + (sold.length ? sold.map(tier => `${tier.label || tier.id} ${plural(tier.credits, 'credit')}`).join(', ') : 'Only for effects'))),
    switchField({
      label: 'Shown', value: model.shown, onChange: on => {
        drafts.change('models', model.id, record => { record.shown = on })
        onChange()
      }
    }))
}

const PLACES = [['name', /^it needs a name/], ['line', /^the line must/], ['maxWords', /^maxWords must/], ['shown', /^it is shown but/]]

function drawModel (root, onClose, rules, id) {
  const model = drafts.find('models', id)
  if (!model) {
    root.append(pageHead('Prices', { back: '#/prices/models' }), notice('warn', 'This model is not there any more.'))
    return
  }
  const change = fn => drafts.change('models', id, fn)
  const wrong = el('div', { class: 'stack b-slot' })
  const off = el('div', { class: 'b-slot' })
  const left = el('div')
  const inputs = {
    name: textField({ label: 'Name', value: model.name, onChange: name => change(record => { record.name = name }) }),
    line: textField({ label: 'Line', value: model.line, max: 60, hint: 'What it is good at. The app shows it large', onChange: line => change(record => { record.line = line }) }),
    badge: textField({ label: 'Badge', value: model.badge, nullable: true, hint: 'A short word, such as “New”. May stay empty', onChange: word => change(record => { record.badge = word }) }),
    maxWords: numberField({ label: 'Longest idea', value: model.maxWords, min: 100, max: 4000, unit: 'letters', onChange: value => change(record => { record.maxWords = value }) }),
    shown: switchField({ label: 'People can choose it for an own idea', value: model.shown, hint: 'Effects can use it also when this is off', onChange: on => change(record => { record.shown = on }) })
  }
  const tiers = (model.tiers || []).map((tier, i) => tierPart(tier, fn => change(record => fn(record.tiers[i]))))
  const unknown = unknownFields(model, KNOWN_MODEL)

  root.append(pageHead(model.name || id, { back: '#/prices/models', line: `${kindOf(model)}. Its id is ${id}.` }), el('div', { class: 'stack' },
    off, wrong,
    model.ready ? null : notice('warn', 'This model is not ready. Nothing can use it yet. A script sets it to ready.'),
    card('Words', inputs.shown, inputs.name, inputs.line, inputs.badge, inputs.maxWords),
    card('Price and cost', tiers.map(tier => tier.element), left),
    lowEffects(onClose, rules, overview => {
      const live = (overview.models || {})[id]
      off.replaceChildren(...(live && live.off ? [notice('bad', 'This model is switched off at the moment. The switch is in Health.')] : []))
    }),
    factsCard(model),
    unknown ? unknownBox('More of this model', unknown) : null))

  onClose(checking('models', id, (answer, error) => {
    if (error) return wrong.replaceChildren(notChecked(error))
    const texts = {}
    const other = []
    for (const problem of problemsAt(answer.problems, 'Model ' + id)) {
      const tier = (model.tiers || []).findIndex(one => problem.where === `Model ${id}, ${one.id}`)
      const place = PLACES.find(([, words]) => words.test(problem.what))
      const text = sayProblem(problem.what.replace(/^maxWords/, 'the longest idea'), null)
      if (tier >= 0) texts[tier] = text
      else if (place) texts[place[0]] = text
      else other.push(notice(problem.error ? 'bad' : 'warn', text))
    }
    Object.entries(inputs).forEach(([name, input]) => input.problem(texts[name] || null))
    tiers.forEach((tier, i) => tier.problem(texts[i] || null))
    wrong.replaceChildren(...other)
    left.replaceChildren(answer.prices.length ? priceView(answer.prices.map(price => ({ ...price, option: labelOf(id, price.option) }))) : el('p', { class: 'muted small' }, 'Nothing of it is sold for own ideas.'))
  }))
}

const labelOf = (id, tierId) => ((drafts.find('models', id).tiers || []).find(tier => tier.id === tierId) || {}).label || tierId

function tierPart (tier, change) {
  const facts = [tier.seconds ? plural(tier.seconds, 'second') : null, tier.seconds ? (tier.sound ? 'with sound' : 'without sound') : null].filter(Boolean).join(', ')
  const credits = numberField({
    label: 'Price', value: tier.credits ?? null, min: 1, max: 10000, unit: 'credits', nullable: true, hint: 'For an own idea. Empty: not sold there',
    onChange: value => change(record => { record.credits = value })
  })
  const unknown = unknownFields(tier, KNOWN_TIER)
  return {
    element: el('div', { class: 'stack b-tier' }, el('p', { class: 'row' }, el('span', { class: 'strong' }, tier.id), facts ? el('span', { class: 'small muted' }, facts) : null),
      textField({ label: 'Name of this choice', value: tier.label, onChange: label => change(record => { record.label = label }) }),
      el('div', { class: 'row b-two' }, credits, numberField({
        label: 'What it costs us', value: tier.costMicros ? tier.costMicros / 1e6 : null, min: 0.0001, max: 100, step: 0.01, unit: 'US dollars', hint: 'The most that one result can cost',
        onChange: dollars => change(record => { record.costMicros = Math.round(dollars * 1e6) })
      })),
      unknown ? unknownBox('More of this choice', unknown) : null),
    problem: text => credits.problem(text)
  }
}

/** Not to change here: a wrong address or setting stops all work with this model. */
function factsCard (model) {
  const settings = value => JSON.stringify(value || {})
  const rows = [
    ['Company', model.provider], ['Address with a photo', model.endpoint], ['Address without a photo', model.textEndpoint],
    ['Name of the photo', model.photoField], ['Most photos', model.maxPhotos ? String(model.maxPhotos) : null], ['Name of the last frame', model.endField], ['Name of the clip', model.clipField], ['Place of the result', model.resultField],
    ['Keeps the shape of the photo', model.shapeWithPhoto ? 'Yes' : null],
    ...(model.shapes || []).map(shape => ['Shape ' + (shape.label || shape.id), settings(shape.settings)]),
    ...(model.tiers || []).map(tier => ['Settings of ' + (tier.label || tier.id), settings(tier.settings)])
  ].filter(([, value]) => value !== null && value !== undefined && value !== '')
  return card('How the server calls it', el('p', { class: 'muted' }, 'Only to read. A wrong word here would stop all work with this model, so a script changes it.'),
    el('div', { class: 'b-facts' }, table(['What', 'Value'], rows)))
}
