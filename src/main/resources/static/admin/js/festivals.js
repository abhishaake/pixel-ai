// Festivals: extra sections and a look for Home, between two dates.
import { drafts } from './api.js'
import {
  el, ask, askText, badge, button, card, choiceField, colourField, empty, go, notice, pageHead, pictureField, plural, problemsAt, slug, split,
  switchField, textField, timeField, toast, unknownBox, unknownFields
} from './ui.js'
import { look as lookAt } from './phone.js'
import { check, checking, countriesField, livePhone, loadRules, notChecked, screen, sectionAdder, sectionEditor, sectionList } from './sections.js'
import {
  addDays, clock, colourProblems, copyToNextYear, festivalState, fieldAtStart, inOrder, isAboutCountries, isInCountry, isTime, lasts, newFestival, newSection, sayDay, sayLastDay,
  sayProblem, sayTime,
  sectionId, sectionName, sectionTitle, wordWords
} from './home-rules.js'

const STATES = { draft: ['Draft', 'quiet'], later: ['Ready', 'good'], now: ['On now', 'good'], over: ['Over', 'quiet'] }
/** Home has these already, and may have only one of each. */
const ONLY_HOME = ['hero', 'chips']
const KNOWN = ['id', 'ready', 'name', 'from', 'to', 'countries', 'notIn', 'after', 'sections', 'look', 'updated']
const KNOWN_LOOK = ['background', 'accent', 'second', 'header', 'animation']

export async function open (root, path) {
  const [, rules] = await Promise.all([drafts.load(), loadRules()])
  return screen(root, onClose => (path[0] ? drawOne(root, onClose, rules, path[0], path[1]) : drawList(root)))
}

const beginsWithHero = () => ((drafts.now().home || {}).sections || [])[0]?.type === 'hero'
const festivalNow = id => drafts.now().campaigns[id]

// ---- the list ----

function drawList (root) {
  const festivals = Object.values(drafts.now().campaigns).sort((a, b) => ((a.from || '') < (b.from || '') ? -1 : 1))
  const at = clock()
  const isOver = festival => festivalState(festival, at) === 'over'
  root.append(pageHead('Festivals', {
    line: 'Colours and extra sections for special days. They come and go by themselves.', actions: [button('New festival', add, { kind: 'main', icon: 'add' })]
  }))
  if (festivals.length === 0) {
    root.append(empty('No festivals yet.', button('Make the first one', add, { kind: 'main' })))
    return
  }
  const cards = list => el('div', { class: 'grid' }, list.map(festival => festivalCard(festival, at)))
  root.append(cards(festivals.filter(festival => !isOver(festival))))
  const over = festivals.filter(isOver).reverse()
  if (over.length) root.append(el('h2', {}, 'Over'), cards(over))
}

function festivalCard (festival, at) {
  const [words, kind] = STATES[festivalState(festival, at)]
  const bar = el('span', { class: 'b-bar' })
  if (festival.look) {
    bar.style.background = festival.look.background || ''
    bar.append(...[festival.look.accent, festival.look.second].map(colour => { const dot = el('i'); dot.style.background = colour || ''; return dot }))
  }
  return el('button', { type: 'button', class: 'b-festival', on: { click: () => go('#/festivals/' + festival.id) } }, bar,
    el('span', { class: 'row' }, el('span', { class: 'strong fill' }, festival.name || festival.id), badge(words, kind)),
    el('span', { class: 'small muted' }, `${sayDay(festival.from)} to ${sayLastDay(festival.to)}`),
    festival.countries || festival.notIn ? el('span', { class: 'small muted' }, `${festival.countries ? 'Only in' : 'Not in'} ${(festival.countries || festival.notIn).join(', ')}`) : null,
    el('span', { class: 'small muted' }, plural((festival.sections || []).length, 'section')))
}

async function add () {
  const name = await askText({ title: 'New festival', label: 'Name', max: 40, yes: 'Make it', text: 'Such as Valentine’s Day. The dates and colours come next.', check: text => (text.trim() ? null : 'Write a name') })
  if (name === null) return
  const at = clock()
  const id = slug(`${name.trim()} ${addDays(at, 7).slice(0, 4)}`, Object.keys(drafts.now().campaigns))
  await drafts.add('campaigns', newFestival(name.trim(), id, drafts.now(), at))
  go('#/festivals/' + id)
}

// ---- one festival ----

function drawOne (root, onClose, rules, id, sectionOpen) {
  const festival = festivalNow(id)
  const section = festival && sectionOpen && (festival.sections || []).find(one => one.id === sectionOpen)
  if (!festival || (sectionOpen && !section)) {
    root.append(pageHead('Festivals', { back: festival ? '#/festivals/' + id : '#/festivals' }), notice('warn', 'This is not there any more.'))
    return
  }
  const change = fn => drafts.change('campaigns', id, record => {
    record.sections = record.sections || []
    fn(record)
  })
  const day = daySlider(festival, at => phone.at(at))
  const says = el('p', { class: 'small b-says' })
  const phone = livePhone({
    at: day.now(), also: [id], country: (festival.countries || [])[0] || null, controls: [day.element, says],
    onSection: one => go((festivalNow(id).sections || []).some(other => other.id === one) ? `#/festivals/${id}/${one}` : '#/home/' + one),
    onDraw: ({ files, at, country }) => {
      const festival = festivalNow(id)
      const look = lookAt(files, at, country)
      const isDay = festival && festival.from <= at && at < festival.to
      const isOn = isDay && isInCountry(festival, country)
      says.textContent = isOn ? (look && look.id === id ? 'The festival shows, with its colours.' : 'The festival shows.')
        : `Home looks as always. The festival does not show${isDay ? ' in this country' : ''}.`
      if (look && look.id !== id) says.textContent += ` The colours are from “${look.name || look.id}”.`
    }
  })
  onClose(phone.close)
  if (section) drawSection(root, onClose, rules, festival, section, change, phone)
  else drawFestival(root, onClose, rules, festival, change, phone, day)
}

function drawSection (root, onClose, rules, festival, section, change, phone) {
  const editor = sectionEditor({
    section, rules, folder: festival.id, dates: 'Empty: as long as the festival',
    change: fn => change(record => fn(record.sections.find(one => one.id === section.id)))
  })
  root.append(pageHead(sectionTitle(section, drafts.now()), { back: '#/festivals/' + festival.id, line: 'A section of ' + festival.name }), split(editor, phone.element))
  phone.mark(section.id)
  onClose(checking('campaigns', festival.id, answer => { if (answer) editor.problems(problemsAt(answer.problems, 'Section ' + section.id)) }))
}

function drawFestival (root, onClose, rules, festival, change, phone, day) {
  const id = festival.id
  const wrong = el('div', { class: 'stack b-slot' })
  const length = el('p', { class: 'muted' })
  const sayLength = () => {
    const now = festivalNow(id)
    const how = isTime(now.from) && isTime(now.to) ? lasts(now.from, now.to) : null
    length.textContent = how ? `Lasts ${how}: from ${sayTime(now.from)} until ${sayTime(now.to)}. On each phone, by its own clock.` : 'It must end after it starts.'
    length.classList.toggle('bad', !how)
  }
  const inputs = {
    name: textField({ label: 'Name', value: festival.name, max: 40, hint: 'Only for this page. People do not see it', onChange: name => change(record => { record.name = name }) }),
    from: timeField({ label: 'Starts', value: festival.from, onChange: from => { change(record => { record.from = from }); sayLength(); day.range() } }),
    to: timeField({ label: 'Ends', value: festival.to, onChange: to => { change(record => { record.to = to }); sayLength(); day.range() } }),
    countries: countriesField({ value: festival, codes: rules.countries || [], hint: 'Two festivals with colours may be on at the same time only in different countries', onChange: value => change(record => { Object.assign(record, value) }) }),
    after: choiceField({
      label: 'Where on Home', hint: 'The sections of the festival come right after this one', value: festival.after, look: 'list',
      options: ((drafts.now().home || {}).sections || []).map(section => ({ id: section.id, label: sectionName(section, drafts.now()) })),
      onChange: after => change(record => { record.after = after })
    })
  }
  sayLength()
  const look = lookCard(festival, rules, change)
  const sections = sectionsCard(festival, rules, change)
  const unknown = unknownFields(festival, KNOWN)

  const left = el('div', { class: 'stack' }, wrong, readyCard(festival),
    card('Name, dates and place', inputs.name, el('div', { class: 'row' }, inputs.from, inputs.to), length, inputs.countries, inputs.after),
    look.element, sections.element,
    unknown ? unknownBox('More of this festival', unknown) : null)
  root.append(pageHead(festival.name || id, {
    back: '#/festivals', line: `Its id is ${id}. It never changes.`,
    actions: [button('Copy to next year', () => copy(id), { icon: 'copy' }), button('Remove', () => remove(id), { kind: 'danger', icon: 'bin' })]
  }), split(left, phone.element))

  onClose(checking('campaigns', id, (answer, error) => {
    const problems = answer ? answer.problems : []
    const own = problemsAt(problems, 'Festival ' + id)
    const texts = {}
    const other = []
    for (const problem of own) {
      if (isAboutColours(problem.what) && look.saysColours()) continue
      // Under the dates it stands already
      if (problem.what.startsWith('it ends before it starts') && length.classList.contains('bad')) continue
      const place = placeOfProblem(problem.what)
      if (place) texts[place] = [...(texts[place] || []), sayProblem(problem.what, null, drafts.now())]
      else other.push(notice(problem.error ? 'bad' : 'warn', sayProblem(problem.what, null, drafts.now())))
    }
    if (error) other.push(notChecked(error))
    wrong.replaceChildren(...other)
    Object.entries(inputs).forEach(([name, input]) => input.problem(texts[name] ? texts[name].join('. ') : null))
    look.problems(texts)
    sections.problems(problems)
  }))
}

/** The colours say it themselves, beside the one that is wrong. */
const isAboutColours = what => /^the colours must|^white text is hard to read|^#\w+ is hard to see/.test(what)

function placeOfProblem (what) {
  if (what.startsWith('the name is missing')) return 'name'
  if (/^it ends before it starts|^it is longer than/.test(what)) return 'to'
  if (what.startsWith('from must')) return 'from'
  if (what.startsWith('to must')) return 'to'
  if (isAboutCountries(what)) return 'countries'
  if (what.startsWith('Home has no section')) return 'after'
  if (what.startsWith('there is no picture')) return 'header'
  if (what.startsWith('animation must')) return 'animation'
  return null
}

/** Stays off while something is wrong, because one wrong festival that is ready stops every Publish. */
function readyCard (festival) {
  const id = festival.id
  const field = switchField({
    label: 'Ready to publish', value: festival.ready, hint: 'While this is off, the festival stays a draft and stops nothing',
    onChange: async on => {
      if (!on) {
        drafts.change('campaigns', id, record => { record.ready = false })
        return
      }
      field.set(false)
      try {
        await drafts.flush()
        const errors = (await check('campaigns', id)).problems.filter(problem => problem.error)
        if (errors.length) {
          field.problem(`First fix ${plural(errors.length, 'problem')}. ${errors.slice(0, 3).map(error => sayProblem(error.what, fieldAtStart(error.what), drafts.now())).join('. ')}`)
          return
        }
        field.problem(null)
        drafts.change('campaigns', id, record => { record.ready = true })
        field.set(true)
      } catch (error) {
        field.problem('This could not be checked: ' + (error.text || error.message))
      }
    }
  })
  return card(null, field)
}

async function copy (id) {
  await drafts.flush()
  const next = copyToNextYear(festivalNow(id), drafts.now())
  await drafts.add('campaigns', next)
  toast('Copied as a draft. Check the dates: many festivals are on another day each year')
  go('#/festivals/' + next.id)
}

async function remove (id) {
  const festival = festivalNow(id)
  const text = festival.ready ? 'If it is live, it leaves the phones with the next Publish. ' : ''
  if (!await ask({ title: `Remove “${festival.name || id}”?`, text: text + 'This cannot be undone.', yes: 'Remove', danger: true })) return
  await drafts.remove('campaigns', id)
  go('#/festivals')
}

// ---- how it looks ----

function lookCard (festival, rules, change) {
  const id = festival.id
  let kept = festival.look
  const place = el('div', { class: 'stack' })
  const link = el('span', { class: 'strong' }, 'See all')
  const price = el('span', { class: 'strong' }, '240 credits')
  const sample = el('div', { class: 'b-look row' }, el('span', { class: 'strong fill' }, 'White words'), price, link)
  let inputs = {}

  const own = () => {
    const look = festivalNow(id).look
    if (!look) return
    const problems = colourProblems(look)
    for (const name of ['background', 'accent', 'second']) inputs[name].problem(problems[name])
    sample.style.background = look.background || ''
    link.style.color = look.accent || ''
    price.style.color = look.second || ''
  }
  const write = (name, value) => { change(record => { record.look = { ...record.look, [name]: value } }); own() }
  const drawFields = () => {
    const look = festivalNow(id).look
    inputs = {}
    if (!look) { place.replaceChildren(); return }
    const colour = (name, label, hint) => colourField({
      label, hint, value: festivalNow(id).look[name], against: name === 'background' ? '#ffffff' : festivalNow(id).look.background,
      onChange: value => { write(name, value); if (name === 'background') drawOthers() }
    })
    // Not the background itself: its colour window is still open
    const others = el('div', { class: 'b-others' })
    const drawOthers = () => {
      inputs.accent = colour('accent', 'Colour of links', 'Words to tap, such as “See all”')
      inputs.second = colour('second', 'Colour of prices', 'Also what moves over the page')
      others.replaceChildren(inputs.accent, inputs.second)
      if (inputs.background) own()
    }
    inputs = {
      background: colour('background', 'Background', 'Dark, because all words on it are white'),
      header: pictureField({ label: 'Picture at the top', hint: `May stay empty.${beginsWithHero() ? ' Home begins with the big picture, so this one is only seen a little, behind the top line, after somebody scrolls.' : ''}`, value: look.header ?? null, nullable: true, folder: id, onChange: value => write('header', value) }),
      animation: choiceField({ label: 'What moves over it', value: look.animation, options: inOrder(rules.animations).map(word => ({ id: word, label: wordWords(word) })), onChange: value => write('animation', value) })
    }
    drawOthers()
    const unknown = unknownFields(look, KNOWN_LOOK)
    place.replaceChildren(sample, el('div', { class: 'b-colours' }, inputs.background, others), inputs.animation, inputs.header, ...(unknown ? [unknownBox('More of the look', unknown)] : []))
    own()
  }
  const isOwn = switchField({
    label: 'Own colours', value: Boolean(festival.look), hint: 'Off: only the sections are added, and Home keeps its colours',
    onChange: async on => {
      if (!on && !await ask({ title: 'Take its own colours away?', text: 'Also its picture at the top and what moves over the page. When you leave this page, they are lost.', yes: 'Take them away', danger: true })) return isOwn.set(true)
      if (!on) kept = festivalNow(id).look || kept
      change(record => { record.look = on ? kept || newFestival('', '', drafts.now(), clock()).look : null })
      drawFields()
    }
  })
  drawFields()
  return {
    element: card('Look', isOwn, place),
    saysColours: () => Object.values(colourProblems(festivalNow(id).look || {})).some(Boolean),
    problems: texts => ['header', 'animation'].forEach(name => { if (inputs[name]) inputs[name].problem(texts[name] ? texts[name].join('. ') : null) })
  }
}

// ---- its sections ----

function sectionsCard (festival, rules, change) {
  const id = festival.id
  const place = el('div')
  let last = []
  const drawSections = () => {
    const sections = festivalNow(id).sections || []
    if (sections.length === 0) { place.replaceChildren(el('p', { class: 'muted' }, 'None yet. A festival can also have only its own colours.')); return }
    const list = sectionList({
      sections, content: drafts.now(), rules,
      onOpen: one => go(`#/festivals/${id}/${one}`),
      onMove: next => { change(record => { record.sections = next }) },
      onRemove: async section => {
        if (!await ask({ title: 'Remove this section?', text: `“${sectionTitle(section, drafts.now())}” will not be in this festival any more.`, yes: 'Remove', danger: true })) return
        change(record => { record.sections = record.sections.filter(one => one.id !== section.id) })
        drawSections()
      }
    })
    list.problems(last)
    place.replaceChildren(list)
  }
  drawSections()
  const adder = sectionAdder({
    types: inOrder(Object.keys(rules.sections).filter(type => !ONLY_HOME.includes(type))),
    onAdd: type => {
      const one = sectionId(type, drafts.now(), id)
      change(record => { record.sections.push(newSection(type, one, rules)) })
      go(`#/festivals/${id}/${one}`)
    }
  })
  return {
    element: card('Extra sections', place, adder),
    problems: problems => { last = problems; if (place.firstChild.problems) place.firstChild.problems(problems) }
  }
}

// ---- which day the phone shows ----

/** From two days before to two days after. The time of day can be chosen, because a festival can begin in the evening. */
function daySlider (festival, onChange) {
  const id = festival.id
  let start = ''
  const slide = el('input', { type: 'range', class: 'b-slide', aria: { label: 'Day' } })
  const said = el('span', { class: 'strong' })
  const hour = el('select', { class: 'b-hour', aria: { label: 'Time of day' } }, ['00:00', '09:00', '12:00', '18:00', '23:59'].map(time => el('option', {}, time)))
  hour.value = '12:00'
  const now = () => `${addDays(start, Number(slide.value)).slice(0, 10)}T${hour.value}`
  const tell = () => {
    said.textContent = sayDay(now())
    slide.setAttribute('aria-valuetext', said.textContent)
  }
  const range = () => {
    const { from, to } = festivalNow(id) || festival
    const isRight = isTime(from) && lasts(from, to)
    const before = start && now()
    start = addDays((isTime(from) ? from : clock()).slice(0, 10) + 'T00:00', -2)
    const days = isRight ? Math.round((Date.parse(to + 'Z') - Date.parse(start + 'Z')) / 864e5) + 2 : 10
    slide.min = 0
    slide.max = Math.min(days, 120)
    const kept = before ? Math.round((Date.parse(before.slice(0, 10) + 'T00:00Z') - Date.parse(start + 'Z')) / 864e5) : 3
    slide.value = kept >= 0 && kept <= Number(slide.max) ? kept : 3
    tell()
  }
  range()
  const moved = () => { tell(); onChange(now()) }
  slide.addEventListener('input', moved)
  hour.addEventListener('change', moved)
  return {
    element: el('div', { class: 'stack b-day' }, el('div', { class: 'row' }, el('span', { class: 'fill' }, 'How Home looks on ', said), hour), slide),
    now,
    range () { range(); onChange(now()) }
  }
}
