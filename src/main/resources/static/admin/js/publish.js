// Look at what would change, publish it, and go back. Nothing here changes a draft by itself.
import { ApiError, api, drafts, query, session } from './api.js'
import { el, ask, badge, button, card, choiceField, empty, friendly, go, notice, pageHead, placeOf, plural, problemsBox, split, textField, timeField, when } from './ui.js'
import { fromDrafts, fromPreview, homePhone } from './phone.js'
import { PEOPLE, allSections, clock, sectionName } from './home-rules.js'
import { countryChoice } from './sections.js'

const LONGEST_NOTE = 200
const MANY = 4
const NO_STORAGE = 'This server has no storage for the files, so nothing can be published here.'

export async function open (root) {
  const [, who] = await Promise.all([drafts.load(), session()])
  const isLive = (who || {}).channel === 'live'
  const hasStorage = (who || {}).storage !== false
  const news = el('div', { class: 'stack b-slot' })
  const place = el('div', { class: 'stack' })
  let seen = { preview: null, state: {}, versions: [] }
  let note = null
  let isClosed = false
  let turn = 0

  /** Asks for everything again and draws it. The note stays. */
  async function look () {
    const mine = ++turn
    let notSaved = null
    try { await drafts.flush() } catch (error) { notSaved = error }
    const [preview, status] = await Promise.all([notSaved ? null : api.get('/content/preview'), api.get('/content/status')])
    if (isClosed || mine !== turn) return
    const { state, versions } = status || {}
    seen = { preview: notSaved ? null : readPreview(preview), state: state || {}, versions: versions || [] }
    place.replaceChildren(split(el('div', { class: 'stack' }, ...(notSaved ? [notSavedCard(notSaved)] : changesCards()), historyCard()), phoneOf(seen)))
  }

  /** Says what happened, and shows the newest state below it. */
  async function say (...notices) {
    if (isClosed) return
    news.replaceChildren(...notices.filter(Boolean))
    scrollTo({ top: 0 })
    try {
      await look()
    } catch (error) {
      news.append(notice('warn', `What you see below may be old. ${error.text || ''}`, button('Look again', look, { small: true })))
    }
  }

  /** After any refusal the page looks again, because something is not as it was shown. */
  async function doing (work) {
    try {
      await work()
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      await say(notice('bad', error.text), error.status === 409 ? notice('info', 'This is how it is now. Please look at it again.') : null)
    }
  }

  function notSavedCard (error) {
    return card('Changes', notice('bad', `Your last change is not saved, so nothing can be published yet. ${error.text || ''}`, button('Try again', look, { small: true })))
  }

  function changesCards () {
    const { errors, warnings, changes } = seen.preview
    const canPublish = hasStorage && !errors.length && changes.length > 0
    const field = textField({
      label: 'Note', value: note, nullable: true, max: LONGEST_NOTE, hint: 'Only for you, in the list of versions below',
      onChange: text => { note = text; field.problem(null) }
    })
    const send = () => {
      if (note && note.length > LONGEST_NOTE) return field.problem(`At most ${LONGEST_NOTE} letters.`)
      return publish()
    }
    return [
      errors.length ? card(`Fix first: ${plural(errors.length, 'problem')}`, el('p', { class: 'muted' }, 'Nothing is published while there is one of these.'), problemsBox(errors)) : null,
      errors.length ? null : card(changes.length ? plural(changes.length, 'change') : 'Changes',
        changes.length ? el('ul', { class: 'b-changes' }, changes.map(one => el('li', {}, sayChange(one, drafts.now()))))
          : empty('There is nothing to publish. Phones show what is in the drafts. What is not ready stays a draft.')),
      hasStorage ? null : notice('warn', NO_STORAGE),
      canPublish ? card(isLive ? 'Publish to everybody' : 'Publish to TEST', field,
        el('div', { class: 'row' }, button('Publish', send, { kind: 'main', icon: 'check' }))) : null,
      warnings.length ? card('Good to know', el('p', { class: 'muted' }, 'You can publish with these.'), warningsBox(warnings)) : null]
  }

  async function publish () {
    const { drafts: print, changes } = seen.preview
    if (!await ask({
      title: `Publish ${plural(changes.length, 'change')} ${isLive ? 'to everybody' : 'to TEST'}?`, yes: 'Publish',
      text: `${isLive ? 'All phones get it.' : 'Only test phones get it.'}${seen.state.live ? ' You can go back to the version before.' : ''}`
    })) return
    await doing(async () => {
      const answer = await api.post('/content/publish' + query({ drafts: print, note: note && note.trim() }))
      if (!answer.changed) return say(notice('info', `There was nothing new to publish. Version ${answer.version} is live.`))
      note = null
      await say(notice('good', `Version ${answer.version} is published.`), notYet(answer))
    })
  }

  async function goBack (number) {
    const from = seen.state.live
    const isNewer = number > from
    if (!await ask({
      title: `Go ${isNewer ? '' : 'back '}to version ${number}?`, yes: isNewer ? 'Go there' : 'Go back', danger: isLive,
      text: `${isLive ? 'Everybody sees' : 'Test phones show'} version ${number} instead of ${from}, with its texts, prices and prompts. Your drafts stay as they are.`
    })) return
    await doing(async () => {
      const answer = await api.post('/content/go-back' + query({ from, to: number }))
      await say(notice('good', `Version ${number} is live again.`), notYet(answer),
        notice('warn', isNewer ? 'Your drafts stay as they were. The next Publish brings what is in them, and not this version.' : 'Your drafts still have the change. The next Publish brings it back.', button('Put my drafts back too', () => restore(number), { small: true })))
    })
  }

  async function restore (number) {
    if (!seen.preview) return say(notice('warn', 'Your last change is not saved yet. Please look at that first.'))
    if (!await ask({
      title: `Put your drafts back to version ${number}?`, yes: 'Put them back', danger: true,
      text: `All changes made since version ${number} are lost, also those of other people. Effects, models and festivals that are not in that version stay as drafts that are not ready. Sections, groups and seasons of Home that are not in it are deleted, with their dates. Phones notice nothing.`
    })) return
    await doing(async () => {
      const { changed } = await api.post('/content/drafts/restore' + query({ version: number, drafts: seen.preview.drafts })) || {}
      await drafts.load(true)
      const list = changed || []
      await say(notice('good', list.length ? `Your drafts are as in version ${number} again. Changed: ${list.map(friendly).join(', ')}.` : `Your drafts were as in version ${number} already.`))
    })
  }

  // ---- versions ----

  function historyCard () {
    const { state, versions } = seen
    const wasLive = state.wasLive || []
    const listed = versions.map(version => version.number)
    const older = wasLive.filter(number => !listed.includes(number)).sort((a, b) => b - a)
    return card('Versions', versions.length || older.length ? null : empty('Nothing was published yet.'),
      versions.map(version => versionRow(version, wasLive)),
      older.length ? el('details', {}, el('summary', {}, 'Older versions'), older.map(number => versionRow({ number }, wasLive))) : null)
  }

  function versionRow ({ number, created, note, changes }, wasLive) {
    const isNow = number === seen.state.live
    const list = changes || []
    const { errors, changes: open } = seen.preview || { errors: [], changes: [] }
    const hasOther = errors.length > 0 || open.length > 0
    const action = isNow ? (hasOther ? button('Put my drafts back to this', () => restore(number), { small: true }) : null)
      : wasLive.includes(number) && hasStorage ? button(number > seen.state.live ? 'Go to this' : 'Go back to this', () => goBack(number), { small: true }) : null
    return el('div', { class: 'b-version' },
      el('div', { class: 'row' }, el('span', { class: 'strong' }, `Version ${number}`), el('span', { class: 'small muted fill' }, when(created)),
        isNow ? badge('Live now', 'good') : wasLive.includes(number) ? null : badge('Was never live', 'quiet')),
      note ? el('p', {}, `“${note}”`) : null,
      list.length === 1 ? el('p', { class: 'small' }, sayChange(list[0], drafts.now())) : null,
      list.length > 1 ? el('details', { class: 'small' }, el('summary', {}, plural(list.length, 'change')), el('ul', { class: 'b-changes' }, list.map(one => el('li', {}, sayChange(one, drafts.now()))))) : null,
      action ? el('div', { class: 'row' }, action) : null)
  }

  root.append(pageHead('Publish', { line: isLive ? 'What you publish here goes to everybody.' : 'What you publish here goes to test phones only.', actions: [button('Look again', look)] }), news, place)
  await look()
  return () => { isClosed = true }
}

/** Only for a version that is live in the database, but not on phones yet. */
const notYet = answer => (answer.onPhones ? null : notice('warn', 'Phones do not see it yet. The server goes on trying by itself.'))

/** Lists that are empty may be missing in an answer. */
export function readPreview (preview) {
  const { problems, errors, changes, ...rest } = preview || {}
  const all = problems || []
  return { ...rest, errors: all.filter(problem => problem.error), warnings: all.filter(problem => !problem.error), changes: errors && errors.length ? [] : changes || [], files: rest.files || null }
}

/** The same warning for many effects is one line that can be opened. */
function warningsBox (warnings) {
  const groups = new Map()
  warnings.forEach(one => groups.set(one.what, [...(groups.get(one.what) || []), one]))
  const isMany = one => groups.get(one.what).length >= MANY
  return [problemsBox(warnings.filter(one => !isMany(one))), ...[...groups].filter(([, list]) => list.length >= MANY)
    .map(([what, list]) => el('details', { class: 'e-more' }, el('summary', {}, `${list.length} times: ${what}`), problemsBox(list)))]
}

/** The server names a section by its id. Here it gets its title, while the drafts still have it. */
export function sayChange (text, content) {
  const found = /^Home: (new section|section) ([a-z0-9-]+)( changed| is gone|: .+)?$/.exec(text)
  const section = found && allSections(content).find(one => one.id === found[2])
  return section ? `Home: ${found[1]} “${sectionName(section, content)}”${found[3] || ''}` : text
}

function phoneOf ({ preview, state }) {
  const files = (preview && fromPreview(preview)) || null
  let at = clock()
  let who = 'new'
  let country = null
  const draw = () => phone.set({ files: files || fromDrafts(drafts.now()), at, who, country, off: state.offEffects || [] })
  const phone = homePhone({
    files: files || fromDrafts(drafts.now()), at, who, off: state.offEffects || [],
    onSection: id => { const place = placeOf({ where: 'Section ' + id }); if (place) go(place.address) }
  })
  return el('div', { class: 'stack b-phone' },
    el('p', { class: 'small muted' }, files ? 'This is what phones will show.' : 'Drawn from your drafts, because it cannot be published yet.'),
    timeField({ label: 'On this day', value: at, onChange: value => { at = value; draw() } }),
    choiceField({ label: 'Who is looking', value: who, look: 'list', options: PEOPLE, onChange: value => { who = value; draw() } }), countryChoice(null, value => { country = value; draw() }).element, phone)
}
