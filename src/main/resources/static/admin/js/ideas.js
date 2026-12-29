// Suggestions: short messages about an effect or a special day, for people who asked for them.
import { ApiError, api, drafts } from './api.js'
import { el, ask, askText, badge, button, card, choiceField, empty, go, notice, pageHead, plural, slug, table, textField, timeField, toast, when } from './ui.js'
import { findEffects, fromDrafts } from './phone.js'
import { clock, lasts, userCode } from './home-rules.js'
import { appleWords, bubble, conflictCard, kept, onPhones, textProblem } from './notice-parts.js'

const LONGEST_TITLE = 40
const LONGEST_BODY = 120
const DAY = 24 * 3600e3
const MOST_DAYS = 30
const NAMES = { title: 'Title', body: 'Text', link: 'Opens', from: 'Starts', to: 'Ends' }
const KINDS = [{ id: 'effect', label: 'An effect' }, { id: 'group', label: 'A group' }, { id: 'model', label: 'Create, with one AI model' }, { id: 'page', label: 'A page of the app' }, { id: 'search', label: 'A search' }]
const PAGES = { credits: 'Credits', library: 'Library', write: 'Create (own idea)', account: 'Account' }
const NO_KEY = 'The server has no key from Apple yet, so nothing can be sent. You can write and save suggestions already.'
const REFUSED = {
  nophone: 'No phone with this code allows messages. Open the app on your phone, go to Account and switch on “New effects and ideas”. Then try again. A code looks like P1042.',
  nokey: 'The server has no key from Apple, so nothing can be sent yet.', test: 'Send it to your own phone first. Then you can start it.',
  on: 'It is started already. Stop it first, then you can change or delete it.', missing: 'This suggestion is not there any more. Somebody deleted it.'
}
/** What a refusal means for somebody who does not know the server. */
export function sayRefusal ({ code, text, status }) {
  if (code === 'apple') {
    const reason = /: (\w+)$/.exec(text)
    return reason ? appleWords(reason[1]) : `${text}.`.replace(/\.\.$/, '.')
  }
  return Object.hasOwn(REFUSED, code) ? REFUSED[code] : status === 404 ? REFUSED.missing : text
}

export async function open (root, path) {
  if (path[0] === 'new') return drawOne(root, null)
  if (path[0] === 'one' && path[1]) return drawOne(root, path[1])
  return drawList(root)
}

const addressOf = id => '/suggestions/' + encodeURIComponent(id)
const pageOf = id => '#/ideas/one/' + encodeURIComponent(id)
const keyOf = id => (id ? 'idea ' + id : 'new idea')

async function readAll () {
  const { push, suggestions } = await api.get('/suggestions') || {}
  return { push: push === true, list: suggestions || [] }
}

/** @returns [words, colour] */
export function stateOf ({ state, from, to }, now = Date.now()) {
  if (state === 'on') return now < from ? ['Waits for its first day', 'info'] : now < to ? ['Being sent', 'good'] : ['Over', 'quiet']
  return { draft: ['Not tested', 'quiet'], tested: ['Tested, not started', 'info'], done: ['Over', 'quiet'] }[state] || [state || '?', 'quiet']
}

const about = count => (count > 0 ? `About ${plural(count, 'person', 'people')} would get it now.` : 'Nobody would get it now.')
const results = ({ sent, opened }) => (sent > 0 ? `Sent to ${plural(sent, 'person', 'people')}, opened by ${opened || 0}` : 'Not sent to anybody yet')

// ---- the list ----

async function drawList (root) {
  const [{ push, list }, features] = await Promise.all([readAll(), api.get('/features').catch(() => null), drafts.load()])
  root.append(pageHead('Suggestions', {
    line: 'Messages for people who switched on “New effects and ideas” in the app.', actions: [button('New suggestion', () => go('#/ideas/new'), { kind: 'main', icon: 'add' })]
  }))
  if (!push) root.append(notice('warn', NO_KEY))
  if (features && features.ideas === false) root.append(notice('warn', 'Suggestions are switched off for everybody, so nothing is sent.', button('To the switch', () => go('#/notices'), { small: true })))
  if (kept.get(keyOf(null))) root.append(notice('info', 'You began a new suggestion that is not saved yet.', button('Go on writing', () => go('#/ideas/new'), { small: true })))
  if (!list.length) return root.append(empty('No suggestions yet. Write one, send it to your own phone, then start it.'))
  root.append(el('p', { class: 'small muted' }, 'Everybody gets at most one in 7 days, in the daytime, and none on a day when they used the app. After three that were not opened, no more.'),
    el('ul', { class: 'stack is-tight' }, list.map(idea => {
      const [words, colour] = stateOf(idea)
      return el('li', {}, el('a', { class: 'c-idea', href: pageOf(idea.id) },
        el('span', { class: 'row' }, el('span', { class: 'strong fill' }, idea.title || idea.id), kept.get(keyOf(idea.id)) ? badge('Not saved', 'warn') : null, badge(words, colour)),
        el('span', {}, idea.body), el('span', { class: 'small muted' }, sayLink(idea.link)),
        el('span', { class: 'small muted' }, `${when(idea.from)} to ${when(idea.to)}. ${idea.sent > 0 || idea.state === 'done' ? results(idea) + '.' : about(idea.wouldGet)}`)))
    })))
}

/** "effect:lantern-walk" in words. */
export function sayLink (link) {
  const cut = String(link || '').indexOf(':'), kind = String(link).slice(0, cut), target = String(link).slice(cut + 1)
  const name = part => { const record = drafts.find(part, target) || {}; return record.title || record.name || target }
  return {
    effect: () => `Opens the effect “${name('effects')}”`, group: () => `Opens the group “${target}”`, model: () => `Opens Create with ${name('models')}`,
    page: () => `Opens the page ${Object.hasOwn(PAGES, target) ? PAGES[target] : target}`, search: () => `Opens a search for “${target}”`
  }[kind]?.() || (link ? `Opens ${link}` : 'Opens nothing')
}

// ---- what a suggestion can open: only what is live and switched on ----

async function readLive () {
  const [content, overview, rules] = await Promise.all([drafts.load(), api.get('/content/overview'), api.get('/content/rules')])
  const { effects = {}, models = {} } = overview || {}
  const isThere = state => !!state && state.live && !state.off
  const byLabel = list => list.sort((a, b) => a.label.localeCompare(b.label))
  const options = (part, states, more = () => true) => byLabel(Object.keys(states).filter(id => isThere(states[id]) && more(content[part][id] || {}))
    .map(id => ({ id, label: (content[part][id] || {}).title || (content[part][id] || {}).name || id })))
  const liveEffects = options('effects', effects)
  const used = new Set(liveEffects.map(({ id }) => (content.effects[id] || {}).group))
  const files = fromDrafts(content)
  return {
    effect: liveEffects, model: options('models', models, model => model.shown !== false),
    group: ((content.home || {}).groups || []).filter(name => used.has(name)).map(name => ({ id: name, label: name })),
    page: ((rules || {}).pages || Object.keys(PAGES)).map(id => ({ id, label: Object.hasOwn(PAGES, id) ? PAGES[id] : id })),
    find: word => findEffects(files, word).filter(id => isThere(effects[id])).map(id => (content.effects[id] || {}).title || id)
  }
}

function linkPart ({ value, live, disabled, onChange }) {
  let kind = value ? value.split(':')[0] : null
  let target = value ? value.slice(kind.length + 1) : null
  let last = null
  const place = el('div', { class: 'stack is-tight' })
  const change = next => { target = next; onChange(target ? `${kind}:${target}` : null) }
  const found = el('p', { class: 'hint' })
  const showFound = () => {
    const titles = target ? live.find(target) : []
    found.textContent = !target ? 'As people write it in the app' : titles.length ? `Finds ${plural(titles.length, 'effect')}: ${titles.slice(0, 5).join(', ')}${titles.length > 5 ? ' …' : ''}` : 'The app finds nothing for this'
    found.className = target && !titles.length ? 'hint bad' : 'hint'
  }
  const draw = () => {
    const labels = { effect: 'Which effect', group: 'Which group', model: 'Which AI model', page: 'Which page' }
    if (kind === 'search') {
      last = textField({ label: 'Search for', value: target, disabled, onChange: text => { change(text.trim() || null); showFound() } })
      showFound()
      return place.replaceChildren(last, found)
    }
    last = kind ? choiceField({ label: labels[kind] || 'What', value: target, look: 'list', options: live[kind] || [], disabled, hint: kind === 'page' ? null : (live[kind] || []).length ? 'Only what is live and switched on' : 'Nothing of this kind is live yet. Publish first, then it can be chosen here', onChange: change }) : null
    place.replaceChildren(...(last ? [last] : []))
  }
  const first = choiceField({ label: 'What a tap opens', value: kind, look: 'list', options: KINDS, disabled, onChange: next => { kind = next; change(null); draw() } })
  draw()
  const box = el('div', { class: 'stack is-tight' }, first, place)
  box.problem = text => { first.problem(last ? null : text); if (last) last.problem(text); found.hidden = !!text }
  return box
}

// ---- one suggestion ----

const textOf = ({ title, body, link, from, to }) => ({ title: (title || '').trim(), body: (body || '').trim(), link: link || null, from: from || null, to: to || null })
const isSame = (one, other) => JSON.stringify(textOf(one)) === JSON.stringify(textOf(other))

/** In our own words, before the server is asked. What is live only the server knows for sure. */
export function problemsOf ({ title, body, link, from, to }) {
  const found = {
    title: textProblem(title, LONGEST_TITLE), body: textProblem(body, LONGEST_BODY), link: link ? null : 'Choose what it opens.', from: from ? null : 'Please choose a day and a time.',
    to: !to ? 'Please choose a day and a time.' : !from ? null : to <= from ? 'It must end after it starts.' : to - from > MOST_DAYS * DAY ? `At most ${MOST_DAYS} days.` : null
  }
  return Object.keys(found).filter(field => found[field]).map(field => ({ field, text: found[field] }))
}

function newText () {
  const from = new Date()
  from.setHours(24, 0, 0, 0)
  const to = new Date(from)
  to.setDate(to.getDate() + 7)
  return { title: '', body: '', link: null, from: from.getTime(), to: to.getTime() }
}

async function drawOne (root, id) {
  const [all, live] = await Promise.all([readAll(), readLive()])
  let { push, list } = all
  let record = list.find(idea => idea.id === id) || null // What the server has
  let key = keyOf(id) // Under this my text is kept until it is saved
  const before = kept.get(key)
  if (id && !record && !before) return root.append(pageHead('Suggestion', { back: '#/ideas' }), empty('This suggestion is not there any more.'))
  let base = before ? before.base : record // What my text began with
  let mine = before ? before.mine : record ? textOf(record) : newText()
  const start = before ? before.start : { ...mine }
  const tried = before ? before.tried : [] // What was sent, also when no answer came
  let wanted = before ? before.wanted : null // The id of a new one, while it is not sure that a try arrived
  let isClosed = false
  let inputs = {}

  const news = el('div', { class: 'stack b-slot' })
  const top = el('div', { class: 'stack b-slot' })
  const form = el('div', { class: 'stack b-slot' })
  const foot = el('div', { class: 'stack b-slot' })
  const sample = el('div', {})
  const times = el('div', { class: 'stack is-tight' })

  const isLocked = () => !!record && ['on', 'done'].includes(record.state)
  const isChanged = () => !isSame(mine, base || start)
  const isConflict = () => !!base && isChanged() && (record ? record.updated !== base.updated : true)
  const keep = () => (isChanged() ? kept.set(key, { mine, base, start, tried, wanted }) : kept.drop(key))
  const say = (...notices) => { if (!isClosed) { news.replaceChildren(...notices.filter(Boolean)); scrollTo({ top: 0 }) } }

  /** Takes in what the server has. My text stays, unless nothing was changed in it. */
  function take (next) {
    record = next
    const isUntouched = !isChanged()
    if (record && (isUntouched || isSame(mine, record) || tried.some(text => isSame(text, record)))) base = record
    if (record && isUntouched) mine = textOf(record)
    keep()
  }

  async function look () {
    const fresh = await readAll()
    push = fresh.push
    list = fresh.list
    take(list.find(idea => idea.id === id) || null)
  }

  let marked = new Set() // Fields with a problem that nobody touched since
  function showProblems (problems) {
    marked = new Set(problems.map(one => one.field))
    const others = problems.filter(({ field }) => !inputs[field])
    Object.keys(inputs).forEach(field => inputs[field].problem((problems.find(one => one.field === field) || {}).text || null))
    if (problems.length) say(notice('bad', others.length ? others.map(one => one.text).join('. ') : 'Please correct what is marked below.'))
  }

  /** After any refusal the page looks again, because something is not as it was shown. */
  async function doing (work) {
    news.replaceChildren()
    try {
      return await work()
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      keep()
      let old = null
      if (error.code !== 'problems') await look().catch(() => { old = notice('warn', 'What you see below may be old.') })
      if (isClosed) return
      draw()
      if (error.code === 'problems') return showProblems((error.data || {}).problems || [])
      if (error.code === 'changed') return isConflict() ? say() : say(notice('info', 'Somebody else changed something just now. Please look at it and try again.'))
      say(notice('bad', sayRefusal(error)), old)
    }
  }

  async function send () {
    const text = textOf(mine)
    // A new one gets its id from the title, once
    let name = base ? base.id : wanted || slug(text.title, list.map(idea => idea.id))
    for (let tries = 0; ; tries++) {
      tried.push(text)
      wanted = base ? null : name
      try {
        return { text, answer: await api.put(addressOf(name), { ...text, updated: base ? base.updated : null }) }
      } catch (error) {
        if (error.code === 'problems') wanted = null
        if (error.code !== 'changed' || base || tries > 3) throw error
        // The name is taken: by an earlier try of ours whose answer was lost, or by somebody else
        list = (await readAll()).list
        const there = list.find(idea => idea.id === name)
        if (there && tried.some(other => isSame(other, there)) && !['on', 'done'].includes(there.state)) { base = there; id = name } else name = slug(text.title, list.map(idea => idea.id))
      }
    }
  }

  /** @returns whether everything written is on the server */
  async function save () {
    // An empty time stays the old one in my text, but nobody should save what the field does not show
    const problems = [...['from', 'to'].filter(field => !inputs[field].querySelector('input').value).map(field => ({ field, text: 'Please choose a day and a time.' })), ...problemsOf(mine)]
    showProblems(problems)
    if (problems.length) return false
    const isNew = !base
    const wasTested = !!record && record.state === 'tested'
    const { text, answer } = await send()
    const isStill = isSame(mine, text)
    record = base = answer
    if (isStill) mine = textOf(answer)
    if (isNew) {
      kept.drop(key)
      id = answer.id
      key = keyOf(id)
      keep()
      toast('Saved.')
      if (!isClosed) go(pageOf(id))
      return isStill
    }
    keep()
    if (isClosed) return isStill
    draw()
    toast(wasTested && answer.state === 'draft' ? 'Saved. The message is another one now, so send it to your phone again.' : 'Saved.')
    return isStill
  }

  const saved = async () => !isChanged() || await save()

  async function test () {
    if (!await saved()) return
    const code = await askText({
      title: 'Send to my phone', label: 'Your code', value: readCode(), max: 40, yes: 'Send', text: 'It goes to all phones with this code, now. You find the code in the app, in Account, under the version.'
    })
    if (!code) return
    const user = userCode(code)
    let sent
    try {
      sent = ((await api.post(addressOf(id) + '/test', { user })) || {}).sent
    } catch (error) {
      if (!(error instanceof ApiError) || error.status > 0 && error.status < 500) throw error
      throw new ApiError(error.status, `${error.text} It is not sure if it was sent. Look at your phone.`)
    }
    keepCode(user)
    await look()
    if (isClosed) return
    draw()
    say(notice('good', `Sent to ${plural(sent || 0, 'phone')}. The title begins with “Test: ”. Look at it, and tap it.`),
      record && record.state === 'draft' ? notice('warn', 'The words were changed meanwhile, so send it once more.') : null)
  }

  async function begin () {
    if (!await saved()) return
    if (record.state !== 'tested') return say(notice('info', REFUSED.test))
    if (!await ask({ title: `Start “${record.title}”?`, yes: 'Start', text: `${about(record.wouldGet)} It runs from ${when(record.from)} to ${when(record.to)}. What was sent cannot be taken back.` })) return
    take(await api.post(addressOf(id) + '/start'))
    if (isClosed) return
    draw()
    say(notice('good', record.from > Date.now() ? 'It is started. Phones get it from its first day on.' : 'It is started. Phones get it in their daytime.'))
  }

  async function stop () {
    const wasOn = record.state === 'on'
    take(await api.post(addressOf(id) + '/stop'))
    if (isClosed) return
    draw()
    say(notice('good', wasOn ? 'It is stopped. Nobody gets it any more.' : 'You can change it now.'))
  }

  async function remove () {
    if (!await ask({ title: `Delete “${(record || mine).title}”?`, text: 'It is gone for good, with its numbers.', yes: 'Delete', danger: true })) return
    try {
      await api.del(addressOf(id))
    } catch (error) {
      if (error.status !== 404) throw error // Somebody else was faster
    }
    kept.drop(key)
    toast('Deleted.')
    if (!isClosed) go('#/ideas')
  }

  // ---- drawing ----

  function draw () {
    if (isClosed) return
    drawTop()
    drawForm()
    drawFoot()
  }

  function drawTop () {
    if (isConflict()) {
      const say = (field, value) => (!value ? '' : field === 'link' ? sayLink(value) : ['from', 'to'].includes(field) ? when(value) : value)
      return top.replaceChildren(conflictCard({
        isGone: !record, rows: record ? Object.keys(NAMES).filter(field => textOf(mine)[field] !== textOf(record)[field]).map(field => [NAMES[field], say(field, mine[field]), say(field, record[field])]) : [],
        onMine: () => doing(async () => {
          if (record) { base = record; keep(); draw(); if (!isLocked()) await save(); return }
          id = base = null
          keep()
          draw()
          await save()
        }),
        onTheirs: () => {
          if (!record) { kept.drop(key); return go('#/ideas') }
          base = record
          mine = textOf(record)
          keep()
          draw()
        }
      }))
    }
    if (!record) return top.replaceChildren(...(push ? [] : [notice('warn', NO_KEY)]))
    const [words, colour] = stateOf(record)
    top.replaceChildren(card(null,
      el('div', { class: 'row' }, badge(words, colour), el('span', { class: 'fill' }, record.sent > 0 || record.state === 'done' ? results(record) : about(record.wouldGet)), record.testedAt ? el('span', { class: 'small muted' }, `Tested ${when(record.testedAt)}`) : null),
      record.sent > 0 && record.state !== 'done' ? el('p', { class: 'small muted' }, about(record.wouldGet)) : null,
      el('p', { class: 'small muted' }, '“About”, because it is no promise: nobody gets two in 7 days, one on a day when they used the app, or the same one twice.'),
      isLocked() && isChanged() ? notice('warn', 'It was started meanwhile. What you wrote is kept here, but not saved. Stop it first.') : null,
      push ? null : notice('warn', NO_KEY)))
  }

  let shown = null
  function drawForm () {
    const disabled = isLocked()
    // Drawn again only when it shows something else, so nobody loses the place in a word
    const says = JSON.stringify([disabled, mine])
    if (says === shown) return
    const change = field => value => {
      mine = { ...mine, [field]: value }
      shown = JSON.stringify([disabled, mine])
      inputs[field].problem(null)
      if (marked.delete(field) && !marked.size) news.replaceChildren()
      keep()
      drawSample()
      drawFoot()
    }
    const time = field => timeField({ label: NAMES[field], value: mine[field] ? clock(new Date(mine[field])) : null, disabled, onChange: text => change(field)(text ? new Date(text).getTime() : null) })
    shown = says
    inputs = {
      title: textField({ label: NAMES.title, value: mine.title, max: LONGEST_TITLE, placeholder: 'New: Lantern Walk', disabled, onChange: change('title') }),
      body: textField({ label: NAMES.body, value: mine.body, max: LONGEST_BODY, rows: 2, placeholder: 'Walk through a sky of lights.', disabled, onChange: change('body') }),
      link: linkPart({ value: mine.link, live, disabled, onChange: change('link') }), from: time('from'), to: time('to')
    }
    drawSample()
    form.replaceChildren(card('Message', inputs.title, inputs.body, sample, inputs.link),
      card('When', el('div', { class: 'row b-two' }, inputs.from, inputs.to), el('p', { class: 'hint' }, 'You write these by the clock of this computer. Below you see what that means on phones.'), times))
  }

  function drawSample () {
    sample.replaceChildren(bubble(mine.title.trim(), mine.body.trim()))
    const { from, to } = mine
    if (!from || !to || to <= from) return times.replaceChildren()
    times.replaceChildren(el('p', {}, `It runs for ${lasts(clock(new Date(from)), clock(new Date(to))) || 'less than an hour'}. Every phone gets it only between 10:00 and 20:00 by its own clock:`),
      table(['Phones in', 'From', 'Until'], onPhones(from, to).map(({ place, first, last }) => [place, first || 'never, no daytime in it', last || ''])))
  }

  function drawFoot () {
    if (isConflict()) return foot.replaceChildren()
    const run = work => () => doing(work)
    if (!record) return foot.replaceChildren(el('div', { class: 'row' }, button('Save', run(save), { kind: 'main' }), isChanged() ? el('span', { class: 'small warn' }, 'Not saved yet') : null), el('p', { class: 'small muted' }, 'Nobody gets it yet. After saving you can send it to your own phone.'))
    const isTested = record.state === 'tested'
    const isNewMessage = ['title', 'body', 'link'].some(field => textOf(mine)[field] !== textOf(record)[field])
    const actions = isLocked()
      ? [button(record.state === 'on' ? 'Stop' : 'Change it again', run(stop), { kind: record.state === 'on' ? 'danger' : 'plain' })]
      : [isChanged() ? button('Save', run(save), { kind: isTested && !isNewMessage ? 'plain' : 'main' }) : null,
          button('Send to my phone', run(test), { kind: isTested || isChanged() ? 'plain' : 'main', icon: 'phone', disabled: !push }),
          isTested && !isNewMessage ? button('Start', run(begin), { kind: 'main', icon: 'play', disabled: !push }) : null, button('Delete', run(remove), { icon: 'bin' }), isChanged() ? el('span', { class: 'small warn' }, 'Not saved yet') : null]
    foot.replaceChildren(el('div', { class: 'row' }, actions), ...(isLocked()
      ? [el('p', { class: 'small muted' }, record.state === 'on' ? 'While it is started, it cannot be changed.' : 'Its time is over. Who got it once does not get it again. For another year, write a new one.')]
      : isTested && !isNewMessage ? [] : [el('p', { class: 'small muted' }, isTested ? 'The message is another one now. It must go to your phone again before you can start it.' : 'You can start it after it arrived on your own phone.')]))
  }

  take(record)
  root.append(pageHead(id ? 'Suggestion' : 'New suggestion', { back: '#/ideas' }), news, top, form, foot)
  if (before && !isConflict() && isChanged()) {
    say(notice('info', 'This is what you wrote before. It is not saved yet.', button('Throw it away', () => {
      mine = record ? textOf(record) : newText()
      base = record
      Object.assign(start, mine)
      keep()
      news.replaceChildren()
      draw()
    }, { small: true })))
  }
  draw()
  return () => { isClosed = true }
}

// ---- the code of the owner's own phone, only in this browser ----

const CODE = 'my-code'
function readCode () {
  try { return localStorage.getItem(CODE) || '' } catch { return '' }
}
function keepCode (code) {
  try { localStorage.setItem(CODE, code) } catch {} // Then it is asked again
}
