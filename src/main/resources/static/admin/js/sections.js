// Lists and editors of sections, for Home and for festivals. Everything is drawn from what the server says a section may hold.
// The small helpers at the end are for every screen that changes drafts.
import { api, drafts, query } from './api.js'
import {
  el, badge, button, card, checksField, choiceField, effectField, effectsField, groupField, linkField, pictureField, plural, problemsAt,
  sortable, textField, timeField, unknownBox, unknownFields, notice, wordsField
} from './ui.js'
import { fromDrafts, homePhone } from './phone.js'
import {
  PEOPLE, countriesIn, countryOf, fieldOfProblem, fieldWords, fieldsOf, inOrder, kindWords, sayCountry, sayDay, sayLastDay, sayProblem, sectionLine, sectionTitle, usedCountries, wordWords
} from './home-rules.js'

let rules = null
/** Kept, because it changes only with a new server. */
export async function loadRules () {
  rules = rules || await api.get('/content/rules')
  return rules
}

/** onOpen(id), onMove(sections), onRemove(section). Has problems(list). */
export function sectionList ({ sections, content, rules, onOpen, onMove, onRemove }) {
  const marks = new Map()
  const draw = section => {
    const mark = el('span', { class: 'b-mark' })
    marks.set(section.id, mark)
    return el('button', { type: 'button', class: 'b-part', on: { click: () => onOpen(section.id) } },
      el('span', { class: 'b-part-title strong' }, sectionTitle(section, content)),
      el('span', { class: 'row small muted' }, sectionLine(section, content), ...tags(section, rules), mark))
  }
  const list = sortable({ items: sections, id: section => section.id, draw, name: section => sectionTitle(section, content), onMove, onRemove })
  list.classList.add('b-sections')
  list.problems = problems => marks.forEach((mark, id) => {
    const errors = problemsAt(problems, 'Section ' + id).filter(problem => problem.error).length
    mark.replaceChildren(...(errors ? [badge(plural(errors, 'problem'), 'bad')] : []))
  })
  return list
}

function tags (section, rules) {
  const show = section.show || {}
  return [
    ...(fieldsOf(section, rules) ? [] : [badge('Not known here', 'warn')]),
    ...[sayPeople(show.who)].filter(Boolean).map(words => badge(words, 'info')),
    ...(show.from ? [badge('From ' + sayDay(show.from, false), 'info')] : []),
    ...(show.to ? [badge('Until ' + sayLastDay(show.to, false), 'info')] : []),
    ...(show.minApp ? [badge('App ' + show.minApp + ' or newer', 'info')] : []),
    ...(show.countries ? [badge('Only in ' + (show.countries.join(', ') || 'no country'), 'info')] : []),
    ...(show.notIn ? [badge('Not in ' + show.notIn.join(', '), 'info')] : [])]
}
const shortPeople = id => ({ new: 'new people', unpaid: 'people who tried it but never bought', paid: 'buyers' })[id] || id

/** Null when everybody sees it. */
function sayPeople (who) {
  if (!who || who.includes('all')) return null
  const missing = PEOPLE.map(one => one.id).filter(id => !who.includes(id))
  if (!who.length) return 'Nobody sees it'
  if (!missing.length) return null
  return missing.length === 1 ? `Not for ${shortPeople(missing[0])}` : `Only ${who.map(shortPeople).join(' and ')}`
}

/** A button that opens the kinds to choose from. onAdd(type) */
export function sectionAdder ({ types, onAdd }) {
  const kinds = el('div', { class: 'b-kinds', hidden: true }, types.map(type => el('button', { type: 'button', class: 'b-kind', on: { click: () => onAdd(type) } },
    el('span', { class: 'strong' }, kindWords(type).name), el('span', { class: 'small muted' }, kindWords(type).line))))
  return el('div', { class: 'stack' }, el('div', { class: 'row' }, button('Add a section', () => { kinds.hidden = !kinds.hidden }, { icon: 'add' })), kinds)
}

/**
 * All fields of one section. change(fn) gives the record to change. folder: where its pictures are kept.
 * dates: what an empty day means here. Has problems(list), with the problems of this section only.
 */
export function sectionEditor ({ section, rules, change, folder, dates }) {
  const fields = fieldsOf(section, rules)
  const inputs = {}
  const rest = el('div', { class: 'stack b-slot' })
  const main = card(kindWords(section.type).name, el('p', { class: 'muted' }, kindWords(section.type).line), rest)
  if (fields) {
    for (const [name, field] of Object.entries(fields)) {
      inputs[name] = fieldFor(name, field, (section.data || {})[name] ?? null, folder, value => change(record => { record.data = { ...record.data, [name]: value } }))
      main.append(inputs[name])
    }
    if (Object.keys(fields).length === 0) main.append(el('p', { class: 'muted' }, 'There is nothing to fill in.'))
    const unknown = unknownFields(section.data || {}, Object.keys(fields))
    if (unknown) main.append(unknownBox('More of this section', unknown))
  } else {
    main.append(unknownBox(kindWords(section.type).name, section))
  }
  const element = el('div', { class: 'stack' }, main, fields ? showCard(section, rules, change, inputs, dates) : null)
  const others = fields && unknownFields(section, ['id', 'type', 'v', 'data', 'show'])
  if (others) element.append(unknownBox('More of this section', others))

  element.problems = problems => {
    const texts = {}
    const left = []
    for (const problem of problems) {
      const name = fieldOfProblem(problem.what, fields)
      if (name && inputs[name]) texts[name] = [...(texts[name] || []), sayProblem(problem.what, name, drafts.now())]
      else left.push(notice(problem.error ? 'bad' : 'warn', sayProblem(problem.what, null, drafts.now())))
    }
    Object.keys(inputs).forEach(name => inputs[name].problem(texts[name] ? texts[name].join('. ') : null))
    rest.replaceChildren(...left)
  }
  return element
}

const inPeopleOrder = ids => [...PEOPLE.map(one => one.id).filter(id => ids.includes(id)), ...ids.filter(id => !PEOPLE.some(one => one.id === id))]
const HINTS = { seeAll: 'Leave it empty for no “See all”', button: 'Short, such as “Try it”' }

function fieldFor (name, field, value, folder, onChange) {
  const nullable = !field.required
  const common = { label: fieldWords(name), value, onChange, hint: HINTS[name] || (nullable ? 'May stay empty' : undefined), nullable }
  switch (field.kind) {
    case 'text': return textField({ ...common, max: field.max, rows: field.max > 60 ? 2 : 1 })
    case 'word': return choiceField({ ...common, options: inOrder(field.words).map(word => ({ id: word, label: wordWords(word) })) })
    case 'effect': return effectField(common)
    case 'effects': return effectsField({ ...common, value: value || [], min: field.min, max: field.max, hint: 'People see them in this order' })
    case 'group': return groupField(common)
    case 'picture': return pictureField({ ...common, folder })
    case 'link': return linkField(common)
    default: {
      const box = unknownBox(fieldWords(name), value)
      return Object.assign(box, { set () {}, problem () {} })
    }
  }
}

/**
 * In which countries. value and what onChange gives: {countries, notIn}, of which at least one is null.
 * all: what no list means here. hasNotIn: false when only a list of countries is possible.
 */
export function countriesField ({ label = 'In which countries', all = 'Everywhere', hint, value, codes, hasNotIn = true, onChange }) {
  const ways = [{ id: 'all', label: all }, { id: 'countries', label: 'Only in some' }, ...(hasNotIn ? [{ id: 'notIn', label: 'Everywhere, but not in some' }] : [])]
  let way = value.countries ? 'countries' : value.notIn ? 'notIn' : 'all'
  let words = value.countries || value.notIn || []
  const tell = () => onChange({ countries: way === 'countries' ? words : null, notIn: way === 'notIn' ? words : null })
  const list = wordsField({
    label: 'Countries', value: words, placeholder: 'Such as GB or France', hint: 'Two letters or the English name, also several with commas. A phone that does not say where it is counts as none of these',
    tidy: text => countryOf(text, codes), split: text => countriesIn(text, codes), isAddedOnLeave: true, say: sayCountry,
    check: code => (codes.includes(code) ? null : `There is no country “${code}”. Write its English name, such as France, or its two letters, such as FR.`),
    onChange: now => { words = now; tell() }
  })
  list.hidden = way === 'all'
  const choice = choiceField({ label, hint, value: way, options: ways, onChange: now => { way = now; list.hidden = way === 'all'; tell() } })
  return Object.assign(el('div', { class: 'stack is-tight' }, choice, list), { problem: text => (way === 'all' ? choice : list).problem(text) })
}

function showCard (section, rules, change, inputs, dates) {
  const show = section.show || {}
  const write = (name, value) => change(record => {
    const next = { from: null, to: null, who: null, minApp: null, ...record.show, [name]: value }
    record.show = Object.values(next).every(one => one === null) ? null : next
  })
  const people = inPeopleOrder(rules.who.filter(id => id !== 'all'))
  const isForAll = !show.who || show.who.includes('all')
  const some = checksField({
    label: 'Who', value: isForAll ? people : show.who, onChange: value => write('who', value),
    options: people.map(id => PEOPLE.find(one => one.id === id) || { id, label: wordWords(id) })
  })
  some.hidden = isForAll
  const all = choiceField({
    label: 'Who sees it', value: isForAll ? 'all' : 'some', options: [{ id: 'all', label: 'Everybody' }, { id: 'some', label: 'Only some people' }],
    onChange: value => {
      some.hidden = value === 'all'
      if (value === 'some') some.set(people)
      write('who', value === 'all' ? null : people)
    }
  })
  inputs.who = some
  inputs.from = timeField({ label: 'Show from', value: show.from ?? null, nullable: true, hint: dates || 'Empty: from now on', onChange: value => write('from', value) })
  inputs.to = timeField({ label: 'Show until', value: show.to ?? null, nullable: true, hint: `${dates || 'Empty: for ever'}. On each phone, by its own clock`, onChange: value => write('to', value) })
  inputs.minApp = textField({
    label: 'Only in app version', value: show.minApp ?? null, nullable: true, placeholder: '8.0.0', hint: 'This version or newer. Empty: every version',
    onChange: value => write('minApp', value)
  })
  inputs.countries = countriesField({
    all: dates ? 'Where the festival is' : 'Everywhere', value: show, codes: rules.countries || [],
    onChange: value => change(record => {
      const next = { from: null, to: null, who: null, minApp: null, ...record.show, ...value }
      record.show = Object.values(next).every(one => one === null) ? null : next
    })
  })
  const box = card('Who sees it, and when', all, some, inputs.from, inputs.to, inputs.countries, inputs.minApp)
  const unknown = unknownFields(show, ['from', 'to', 'who', 'minApp', 'countries', 'notIn'])
  if (unknown) box.append(unknownBox('More rules', unknown))
  return box
}

/**
 * The phone beside an editor. It follows the drafts by itself.
 * controls: elements above it. country: from where it looks first. Has at(time), mark(id) and close().
 */
export function livePhone ({ at, also = [], onSection, controls = [], country = null, onDraw = () => {} }) {
  let time = at
  let who = 'new'
  let off = []
  const state = () => ({ files: fromDrafts(drafts.now(), { also }), at: time, who, off, country })
  const phone = homePhone({ ...state(), onSection })
  const places = countryChoice(country, value => { country = value; draw() })
  const draw = () => { const now = state(); places.draw(); phone.set(now); onDraw(now) }
  const drawSoon = soon(draw)
  const people = choiceField({
    label: 'Who is looking', value: who, look: 'list', options: PEOPLE, onChange: value => { who = value; draw() }
  })
  const stop = drafts.on(event => { if (event.type === 'changed') drawSoon() })
  // Without it the phone only shows a little too much
  let isClosed = false
  api.get('/content/status').then(status => {
    off = (status && status.state && status.state.offEffects) || []
    if (off.length && !isClosed) draw()
  }).catch(() => {})
  onDraw(state())
  return {
    element: el('div', { class: 'stack b-phone' }, controls, people, places.element, phone),
    at (value) { time = value; draw() },
    mark: id => phone.mark(id),
    close () { isClosed = true; stop(); drawSoon.stop() }
  }
}

/** Where the phone is. It is there only when something in the drafts is not for all countries. onChange(code or null) */
export function countryChoice (country, onChange) {
  const element = el('div')
  let drawn = null
  const draw = () => {
    const codes = [...new Set([...usedCountries(drafts.now()), ...(country ? [country] : [])])].sort()
    if (drawn === codes.join()) return
    drawn = codes.join()
    element.replaceChildren(...(codes.length ? [choiceField({
      label: 'Where the phone is', value: country || 'other', look: 'list', options: [{ id: 'other', label: 'Any other country' }, ...codes.map(code => ({ id: code, label: sayCountry(code) }))],
      onChange: value => { country = value === 'other' ? null : value; onChange(country) }
    })] : []))
  }
  draw()
  return { element, draw }
}

// ---- for every screen that changes drafts ----

/** Draws a screen, and draws it again when the drafts were loaded anew. draw(onClose) puts it into root. */
export function screen (root, draw) {
  let ends = []
  const close = () => { ends.forEach(end => end()); ends = [] }
  const again = () => {
    close()
    root.replaceChildren()
    draw(end => ends.push(end))
  }
  again()
  const stop = drafts.on(event => { if (event.type === 'loaded') again() })
  return () => { stop(); close() }
}

/** The last call within a short time wins, so that a phone is not drawn for every letter. */
export function soon (fn, millis = 200) {
  let timer = null
  const call = () => { clearTimeout(timer); timer = setTimeout(fn, millis) }
  call.stop = () => clearTimeout(timer)
  return call
}

/**
 * Asks something now, and again after each save. One question at a time, and only the newest answer is shown.
 * show(answer, error): one of the two is null. Returns a function that ends it.
 */
export function following (question, show) {
  let isAsking = false
  let isOld = false
  let isClosed = false
  async function ask () {
    isOld = true
    if (isAsking) return
    isAsking = true
    while (isOld && !isClosed) {
      isOld = false
      let answer = null
      let problem = null
      try { answer = await question() } catch (error) { problem = error }
      if (!isClosed && !isOld) show(answer, problem)
    }
    isAsking = false
  }
  const stop = drafts.on(event => { if (event.type === 'saved') ask() })
  ask()
  return () => { isClosed = true; stop() }
}

/** What the server finds wrong with one record, as if it were ready. */
export async function check (part, id) {
  const answer = await api.get('/content/check' + query({ part, id })) || {}
  return { ...answer, problems: answer.problems || [], prices: answer.prices || [] }
}
export const checking = (part, id, show) => following(() => check(part, id), show)

/** A record that could not be checked is no reason to stop working on it. */
export const notChecked = error => notice('warn', 'This could not be checked: ' + (error.text || error.message))
