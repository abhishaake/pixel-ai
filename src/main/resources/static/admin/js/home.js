// The everyday Home: its sections, the groups, the suggested searches and the seasons of effects.
import { drafts } from './api.js'
import {
  el, ask, askText, button, card, go, notice, pageHead, plural, problemsAt, problemsBox, slug, sortable, split, table, tabs, textField, timeField, toast, unknownBox, unknownFields,
  wordsField
} from './ui.js'
import { findEffects, fromDrafts } from './phone.js'
import { checking, countriesField, livePhone, loadRules, notChecked, screen, sectionAdder, sectionEditor, sectionList, soon } from './sections.js'
import {
  clock, foundBy, groupProblem, groupUses, inOrder, newSeason, newSection, nextWindow, renameGroup, sayProblem, searchProblem, seasonUses, sectionId, sectionName, sectionTitle
} from './home-rules.js'

const TABS = [{ id: 'sections', label: 'Sections' }, { id: 'groups', label: 'Groups' }, { id: 'searches', label: 'Try searching for' }, { id: 'seasons', label: 'Seasons' }]
const change = fn => drafts.change('home', null, home => {
  home.sections = home.sections || []
  home.groups = home.groups || []
  home.searches = home.searches || []
  fn(home)
})

export async function open (root, path) {
  const [, rules] = await Promise.all([drafts.load(), loadRules()])
  // #/home/tab/groups and not #/home/groups, because a section can have the id “groups”
  const isTab = path[0] === 'tab' && TABS.some(one => one.id === path[1])
  const tab = isTab ? path[1] : 'sections'
  const section = path[0] && !isTab ? path[0] : null
  if (section && !homeNow().sections.some(one => one.id === section)) {
    // A problem names only the section, and it can be in a festival
    const festival = Object.values(drafts.now().campaigns).find(one => (one.sections || []).some(other => other.id === section))
    if (festival) return go(`#/festivals/${festival.id}/${section}`)
  }
  return screen(root, onClose => draw(root, onClose, rules, tab, section))
}

/** An empty list may be missing in the record. */
const homeNow = () => {
  const { groups, searches, sections, seasons } = drafts.now().home || {}
  return { groups: groups || [], searches: searches || [], sections: sections || [], seasons: seasons || [] }
}

function draw (root, onClose, rules, tab, id) {
  const section = id && homeNow().sections.find(one => one.id === id)
  if (id && !section) {
    root.append(pageHead('Home', { back: '#/home' }), notice('warn', 'This section is not there any more.'))
    return
  }
  const wrong = el('div', { class: 'b-slot' })
  const failed = el('div', { class: 'b-slot' })
  let showProblems = () => {}
  const time = timeField({ label: 'On this day', value: clock(), onChange: value => phone.at(value) })
  const phone = livePhone({ at: clock(), onSection: one => goToSection(one), controls: [time] })
  onClose(phone.close)

  let left
  if (section) {
    const editor = sectionEditor({
      section, rules, folder: 'home',
      change: fn => change(home => fn(home.sections.find(one => one.id === id)))
    })
    left = el('div', { class: 'stack' }, failed, editor)
    showProblems = problems => editor.problems(problemsAt(problems, 'Section ' + id))
    root.append(pageHead(sectionTitle(section, drafts.now()), { back: '#/home', line: 'A section of Home' }))
  } else {
    const part = tab === 'groups' ? groupsPart(rules) : tab === 'searches' ? searchesPart(onClose) : tab === 'seasons' ? seasonsPart(rules) : sectionsPart(rules)
    left = el('div', { class: 'stack' }, failed, wrong, tabs(TABS, tab, next => go(next === 'sections' ? '#/home' : '#/home/tab/' + next)), part)
    showProblems = problems => {
      // A part that shows some of them beside their field gives back the others
      const left = (part.problems && part.problems(problems)) || problems
      wrong.replaceChildren(...(left.length ? [problemsBox(left)] : []))
    }
    root.append(pageHead('Home', { line: 'What people see when they open the app. Festivals are added on their own days.' }))
  }
  root.append(split(left, phone.element))
  if (section) phone.mark(id)
  onClose(checking('home', null, (answer, error) => {
    failed.replaceChildren(...(error ? [notChecked(error)] : []))
    if (answer) showProblems(answer.problems)
  }))
}

function goToSection (id) {
  const festival = Object.values(drafts.now().campaigns).find(one => (one.sections || []).some(section => section.id === id))
  go(festival ? `#/festivals/${festival.id}/${id}` : '#/home/' + id)
}

// ---- sections ----

function sectionsPart (rules) {
  const place = el('div')
  let last = []
  const drawList = () => {
    const list = sectionList({
      sections: homeNow().sections, content: drafts.now(), rules,
      onOpen: id => go('#/home/' + id),
      onMove: sections => { change(home => { home.sections = sections }) },
      onRemove: async section => {
        if (!await mayRemove(section)) return
        change(home => { home.sections = home.sections.filter(one => one.id !== section.id) })
        drawList()
      }
    })
    list.problems(last)
    place.replaceChildren(list)
  }
  drawList()
  const adder = sectionAdder({
    types: inOrder(Object.keys(rules.sections)),
    onAdd: type => {
      const id = sectionId(type, drafts.now())
      change(home => { home.sections.push(newSection(type, id, rules)) })
      toast('Added at the end of Home. Drag it to its place')
      go('#/home/' + id)
    }
  })
  const element = card(null, el('p', { class: 'muted' }, 'Drag a section, or use its arrows. Tap one to change it.'), place, adder)
  element.problems = problems => { last = problems; place.firstChild.problems(problems) }
  return element
}

function mayRemove (section) {
  const festivals = Object.values(drafts.now().campaigns).filter(festival => festival.after === section.id).map(festival => festival.name)
  return ask({
    title: 'Remove this section?', yes: 'Remove', danger: true,
    text: `${sectionName(section, drafts.now())} will not be on Home any more after the next Publish.` +
      (festivals.length ? ` These festivals come after it and need another place: ${festivals.join(', ')}.` : '')
  })
}

// ---- groups ----

function groupsPart (rules) {
  const place = el('div')
  const drawList = () => {
    const groups = homeNow().groups
    place.replaceChildren(sortable({
      items: groups, id: name => name, name: name => name,
      draw: name => {
        const uses = groupUses(drafts.now(), rules, name)
        return el('div', { class: 'row b-line' }, el('span', { class: 'strong fill' }, name), el('span', { class: 'small ' + (uses.effects.length ? 'muted' : 'warn') }, plural(uses.effects.length, 'effect')),
          button('Rename', () => rename(name), { small: true }))
      },
      onMove: names => { change(home => { home.groups = names }) },
      onRemove: name => remove(name)
    }))
  }
  async function rename (before) {
    const text = await askText({
      title: 'Rename the group', label: 'Name', value: before, max: 24, check: name => groupProblem(name, homeNow().groups, before),
      text: 'Its effects, and everything that leads to this group, get the new name too.'
    })
    if (text === null || text.trim() === before) return
    renameGroup(drafts.now(), rules, before, text.trim(), drafts.change)
    drawList()
  }
  async function remove (name) {
    const uses = groupUses(drafts.now(), rules, name)
    if (uses.effects.length || uses.sections.length) {
      const places = [...uses.effects.map(effect => effect.title || effect.id), ...uses.sections.map(section => 'Section ' + sectionTitle(section, drafts.now()))]
      await ask({
        title: 'This group is still used', yes: 'OK', no: null, text: 'Give these another group first. Then it can be removed.',
        body: el('ul', { class: 'b-list' }, places.map(place => el('li', {}, place)))
      })
      return
    }
    if (!await ask({ title: `Remove “${name}”?`, yes: 'Remove', danger: true, text: 'It has no effects.' })) return
    change(home => { home.groups = home.groups.filter(group => group !== name) })
    drawList()
  }
  async function add () {
    const text = await askText({ title: 'New group', label: 'Name', max: 24, yes: 'Add', check: name => groupProblem(name, homeNow().groups) })
    if (text === null) return
    change(home => { home.groups.push(text.trim()) })
    drawList()
  }
  drawList()
  return card(null, el('p', { class: 'muted' }, 'The app shows the groups in this order. A group without a ready effect stops Publish.'), place,
    el('div', { class: 'row' }, button('Add a group', add, { icon: 'add' })))
}

// ---- suggested searches ----

function searchesPart (onClose) {
  const found = el('div')
  let files = fromDrafts(drafts.now())
  const drawFound = soon(() => { files = fromDrafts(drafts.now()); show() })
  const show = () => {
    const words = homeNow().searches
    found.replaceChildren(...(words.length
      ? [table(['Word', 'Finds', 'First ones'], words.map(word => {
          const ids = foundBy(word, findEffects, files)
          return [word, plural(ids.length, 'effect'), ids.slice(0, 3).map(id => files.catalog.effects[id].title).join(', ')]
        }))]
      : []))
  }
  onClose(drafts.on(event => { if (event.type === 'changed') drawFound() }))
  onClose(drawFound.stop)
  show()
  return card(null, wordsField({
    label: 'Try searching for', value: homeNow().searches, max: 8, hint: 'The search page of the app shows these words. At most 8, and each must find an effect.',
    check: word => searchProblem(word, findEffects, files), onChange: words => { change(home => { home.searches = words }) }
  }), found)
}

// ---- seasons ----

/** An effect that names a season is in the app only between its dates. Outside them nobody finds it. */
function seasonsPart (rules) {
  const place = el('div', { class: 'stack' })
  let slots = new Map(), last = [], names = []
  const TWICE = 'Another season has this name. Give each its own name, or an effect gets the wrong one.'
  const isTaken = (name, others) => others.some(season => (season.name || '').trim().toLowerCase() === name.trim().toLowerCase())
  const judgeNames = () => {
    const { seasons } = homeNow()
    names.forEach((field, at) => field.problem(seasons[at] && (seasons[at].name || '').trim() && isTaken(seasons[at].name, seasons.filter((_, other) => other !== at)) ? TWICE : null, { warning: true }))
  }
  const edit = (at, fn) => change(home => fn(home.seasons[at]))

  const dates = (at, number) => {
    const now = () => homeNow().seasons[at].windows[number]
    const write = (name, value) => edit(at, season => { season.windows[number][name] = value })
    const { from, to, countries } = now()
    const unknown = unknownFields(now(), ['from', 'to', 'countries'])
    return el('div', { class: 'stack b-window' }, el('div', { class: 'row' },
      timeField({ label: 'From', value: from, onChange: value => write('from', value) }), timeField({ label: 'Until', value: to, onChange: value => write('to', value) }),
      button('Remove these dates', () => { edit(at, season => { season.windows.splice(number, 1) }); drawAll() }, { small: true })),
    countriesField({
      all: 'All that no other dates here name', hasNotIn: false, value: { countries }, codes: rules.countries || [], onChange: value => write('countries', value.countries)
    }), unknown ? unknownBox('More of these dates', unknown) : null)
  }

  const one = (season, at) => {
    const uses = seasonUses(drafts.now(), season.id)
    const slot = el('div', { class: 'stack b-slot' })
    slots.set(season.id, slot)
    const unknown = unknownFields(season, ['id', 'name', 'windows'])
    const name = textField({ label: 'Name', max: 40, value: season.name, hint: 'Only for this page. People do not see it', onChange: text => { edit(at, now => { now.name = text }); judgeNames() } })
    names.push(name)
    return card(null, slot, name,
      (season.windows || []).map((_, number) => dates(at, number)),
      el('div', { class: 'row' }, button('Add dates', () => { edit(at, now => { (now.windows ??= []).push(nextWindow(now.windows, clock())) }); drawAll() }, { icon: 'add', small: true }),
        button('Remove this season', () => remove(season.id), { icon: 'bin', small: true })),
      el('p', { class: 'small muted' }, uses.length ? 'Effects: ' + uses.map(effect => effect.title || effect.id).join(', ') : 'No effect uses it yet. Choose it on the page of an effect, under More.'),
      unknown ? unknownBox('More of this season', unknown) : null)
  }

  const drawAll = () => {
    slots = new Map()
    names = []
    const { seasons } = homeNow()
    place.replaceChildren(...(seasons.length ? seasons.map(one) : [el('p', { class: 'muted' }, 'No seasons yet. All effects are in the app the whole year.')]))
    judgeNames()
    element.problems(last)
  }
  async function add () {
    const text = await askText({ title: 'New season', label: 'Name', max: 40, yes: 'Add', text: 'Such as Christmas. The dates come next.', check: name => (!name.trim() ? 'Write a name' : isTaken(name, homeNow().seasons) ? 'There is a season with this name' : null) })
    if (text === null) return
    change(home => { (home.seasons ??= []).push(newSeason(text.trim(), slug(text, homeNow().seasons.map(season => season.id)), clock())) })
    drawAll()
  }
  async function remove (id) {
    const uses = seasonUses(drafts.now(), id)
    if (uses.length) {
      await ask({
        title: 'This season is still used', yes: 'OK', no: 'Close', text: 'Take it away from these effects first. Then it can be removed.',
        body: el('ul', { class: 'b-list' }, uses.map(effect => el('li', {}, effect.title || effect.id)))
      })
      return
    }
    if (!await ask({ title: 'Remove this season?', yes: 'Remove', danger: true, text: 'No effect uses it.' })) return
    change(home => { home.seasons = home.seasons.filter(season => season.id !== id) })
    drawAll()
  }

  const element = el('div', { class: 'stack' }, card(null, el('p', { class: 'muted' }, 'An effect with a season is in the app only between its dates, by the clock of each phone. Before and after, people cannot find it. What they made with it stays.'),
    el('div', { class: 'row' }, button('Add a season', add, { icon: 'add' }))), place)
  element.problems = problems => {
    last = problems
    const beside = [...slots].flatMap(([id, slot]) => {
      const mine = problemsAt(problems, 'Home, season ' + id)
      slot.replaceChildren(...mine.map(problem => notice(problem.error ? 'bad' : 'warn', sayProblem(problem.what, null))))
      return mine
    })
    return problems.filter(problem => !beside.includes(problem))
  }
  drawAll()
  return element
}
