// What people tell us, and credits to make good what went wrong.
import { ApiError, api, drafts, newId, query } from './api.js'
import { ago, el, ask, askText, badge, button, card, empty, go, notice, numberField, pageHead, plural, textField, toast, when } from './ui.js'
import { reasonWords } from './reasons.js'
import { userCode } from './home-rules.js'

const MOST_LISTED = 100
const MOST_CREDITS = 5000
const LONGEST_REASON = 200
const KINDS = { report: ['Report', 'warn'], help: ['Question', 'info'] }
/** The words of the app. A topic that is not here is shown as it came. */
const TOPICS = {
  help: 'Help', credits: 'Credits', misuse: 'Somebody misuses the app', refused: 'Refused at once', report: 'About an item from the old app',
  permission: 'Shows someone without their permission', sexual: 'Sexual or violent', child: 'Looks like a child in an unsafe way', hateful: 'Hateful', quality: 'Poor quality',
  'photo-allowed': 'My photo should be allowed', adults: 'Everyone in it is an adult', 'idea-allowed': 'My idea should be allowed', other: 'Something else'
}
const OUTCOMES = { DONE: ['Made', 'good'], FAILED: ['Failed', 'bad'], REFUSED: ['Refused', 'warn'], UNPAID: ['Not paid', 'quiet'] }
const PEOPLE = { new: 'has made nothing yet', unpaid: 'has never bought credits', paid: 'has bought credits' }

export async function open (root, path) {
  if (path[0] === 'credits') return drawCredits(root, userCode(path[1] || ''))
  const [list] = await Promise.all([api.get('/help'), drafts.load()])
  drawList(root, list || [])
}

// ---- the list ----

function drawList (root, list) {
  root.append(pageHead('Messages', { line: 'From people who use the app, the oldest first.', actions: [button('Give credits', () => go('#/messages/credits'))] }))
  if (!list.length) return root.append(empty('No open messages.'))
  root.append(notice('info', 'You cannot answer from here. On purpose the server gives no email address. Only when somebody wrote one into the message, you can write to it yourself.'),
    ...list.map(messageCard))
  if (list.length >= MOST_LISTED) root.append(notice('info', `These are the oldest ${MOST_LISTED}. The next ones come when some of them are done.`))
}

function messageCard (message) {
  const { id, userCode, kind, topic, text, about, at } = message
  const [words, colour] = KINDS[kind] || [kind || 'Message', 'quiet']
  const state = el('span', {})
  // It stays on the page, so that a wrong press loses nothing before it was read
  const done = button('Done', async () => {
    await api.post(`/help/${encodeURIComponent(id)}/done`)
    state.replaceChildren(badge('Done', 'good'))
    box.classList.add('is-done')
    done.remove()
  }, { small: true, icon: 'check' })
  const box = card(null,
    el('div', { class: 'row' }, badge(words, colour), el('span', { class: 'strong fill' }, Object.hasOwn(TOPICS, topic) ? TOPICS[topic] : topic || ''), state, el('span', { class: 'small muted', title: when(at) }, ago(at))),
    text ? el('p', { class: 'b-words' }, text) : el('p', { class: 'muted' }, 'No words were written.'),
    about ? aboutLine(about) : message.job ? el('p', { class: 'small muted' }, 'The item is not there any more, or it is from the old app.') : null,
    el('div', { class: 'row' }, el('span', { class: 'small muted fill' }, `From ${userCode}`), button('Give credits', () => go('#/messages/credits/' + encodeURIComponent(userCode)), { small: true }), done))
  box.classList.add('b-message')
  return box
}

function aboutLine ({ title, effect, outcome, reason, credits, at }) {
  const [words, colour] = OUTCOMES[outcome] || [outcome || 'Being made', 'quiet']
  const name = title || effect || 'An own idea'
  return el('div', { class: 'row small b-about' }, el('span', { class: 'muted' }, 'About'),
    effect && drafts.find('effects', effect) ? el('a', { href: '#/effects/' + effect }, name) : el('span', {}, name), badge(words, colour),
    reason ? el('span', {}, reasonWords(reason)) : null, credits === null || credits === undefined ? null : el('span', { class: 'muted' }, credits ? plural(credits, 'credit') : 'free'),
    el('span', { class: 'muted' }, when(at)))
}

// ---- credits ----

/** One id for each person and form. It is kept while it is not sure that a try arrived, so credits are given once. */
const ids = new Map()

function drawCredits (root, first) {
  let code = first
  let turn = 0
  const place = el('div', { class: 'stack b-slot' })
  const field = textField({ label: 'Code of the person', value: code, placeholder: 'P1042', hint: 'It stands in every message', onChange: text => { code = userCode(text); turn++; field.problem(null); place.replaceChildren() } })
  const find = async () => {
    const mine = ++turn
    if (!code) return field.problem('Write the code first.')
    const wanted = code
    try {
      const person = await api.get('/users/' + encodeURIComponent(wanted))
      if (mine !== turn) return
      field.problem(null)
      // The credits of a guest who signed in since are in the account
      const account = (person || {}).code || wanted
      place.replaceChildren(...(account === wanted ? [] : [notice('info', `${wanted} was a guest and signed in since. This is the account ${account}.`)]),
        personCard(person || {}, account, find), giveCard(account, find))
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      if (mine !== turn) return
      place.replaceChildren()
      field.problem(error.status === 404 ? 'There is nobody with this code.' : error.text)
    }
  }
  field.addEventListener('keydown', event => { if (event.key === 'Enter') { event.preventDefault(); find() } })
  root.append(pageHead('Give credits', { back: '#/messages', line: 'To make good what went wrong. Or to stop somebody who misuses the app.' }), card(null, field, el('div', { class: 'row' }, button('Look up', find, { kind: 'main', icon: 'search' }))), place)
  if (first) return find()
}

function personCard ({ guest, credits, held, who, since, stopped }, code, lookAgain) {
  return card(code, el('p', {}, el('span', { class: 'strong' }, plural(credits || 0, 'credit')), held ? `, and ${held} held for what is being made` : ''),
    el('p', { class: 'small muted' }, `${guest ? 'A guest, not signed in' : 'Signed in'}. This person ${PEOPLE[who] || who || 'is not known better'}.${since ? ` Here since ${when(since)}.` : ''}`),
    stopped ? notice('bad', `Stopped since ${when(stopped.at)}. This person cannot make anything new. Reason: ${stopped.reason}`) : null,
    el('div', { class: 'row' }, stopped ? button('Allow again', () => allow(code, lookAgain), { small: true }) : button('Stop this person', () => stop(code, lookAgain), { small: true, kind: 'danger' })))
}

async function stop (code, lookAgain) {
  const reason = await askText({
    title: `Stop ${code}?`, label: 'Reason', max: LONGEST_REASON, yes: 'Stop',
    text: 'For somebody who misuses the app. This person cannot make anything new, but keeps the Library and all credits. The reason stands in the Record. No private things.'
  })
  if (reason === null) return
  await api.post(`/users/${encodeURIComponent(code)}/stop` + query({ on: true }), { reason }) // Not in the address, which is written into logs
  toast(`${code} is stopped.`)
  await lookAgain()
}

async function allow (code, lookAgain) {
  if (!await ask({ title: `Allow ${code} again?`, text: 'Then this person can make new things again.', yes: 'Allow' })) return
  await api.post(`/users/${encodeURIComponent(code)}/stop` + query({ on: false }))
  toast(`${code} can make new things again.`)
  await lookAgain()
}

function giveCard (code, lookAgain) {
  let credits = null
  let reason = ''
  const says = el('div', { class: 'stack b-slot' })
  const amount = numberField({ label: 'Credits', min: 1, max: MOST_CREDITS, unit: 'credits', onChange: value => { credits = value } })
  const why = textField({ label: 'Reason', max: LONGEST_REASON, hint: 'It stands in the Record. No private things', onChange: value => { reason = value.trim(); why.problem(null) } })
  const give = async () => {
    const written = amount.querySelector('input').value.trim()
    // The last proper number stays in `credits` while something wrong is written
    const isRight = /^\d+$/.test(written) && Number(written) === credits
    amount.problem(isRight ? null : `A whole number from 1 to ${MOST_CREDITS}.`)
    why.problem(!reason ? 'Write a reason.' : reason.length > LONGEST_REASON ? `At most ${LONGEST_REASON} letters.` : null)
    if (!isRight || !reason || reason.length > LONGEST_REASON) return
    const wish = { credits, reason }
    if (!await ask({ title: `Give ${plural(wish.credits, 'credit')} to ${code}?`, text: `Reason: ${wish.reason}. This cannot be taken back here.`, yes: 'Give them' })) return
    if (!ids.has(code)) ids.set(code, newId())
    try {
      const { credits: now } = await api.post(`/users/${encodeURIComponent(code)}/credits`, { id: ids.get(code), ...wish }) || {}
      ids.delete(code)
      toast(`${plural(wish.credits, 'credit')} given. ${code} has ${now} now.`)
      await lookAgain()
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      if (error.code === 'different') {
        // An earlier try did arrive, only its answer was lost
        ids.delete(code)
        await lookAgain()
        return toast('An earlier try already gave credits. Look at the number before you give more.')
      }
      const isSure = error.status >= 400 && error.status < 500
      says.replaceChildren(notice('bad', isSure ? error.text : `${error.text} It is not sure that the credits arrived. Press again: they are given only once.`))
    }
  }
  return card('Give credits', amount, why, says, el('div', { class: 'row' }, button('Give credits', give, { kind: 'main' })))
}
