// Who almost bought something, and a message about a lower price to one of them or to all.
import { api } from './api.js'
import { ago, ask, button, card, el, notice, plural, toast, when } from './ui.js'
import { bubble } from './notice-parts.js'
import { many } from './numbers.js'

const TITLE = 'Price drop for you'
const BY_OUR_SIDE = {
  off: 'The special offer is off, so nobody can get a message.', push: 'Messages to phones are not set up on the server, so nobody can get one.',
  ideas: 'Suggestions are switched off, so nobody can get a message.', making: 'Making is switched off, so nobody can get a message.'
}
const STATES = {
  ready: () => 'Can get a message now', night: due => `It is night there. It would go out ${when(due)}`, waiting: due => (due ? `Goes out ${when(due)}` : 'Goes out now'),
  sent: () => 'Has the message', opened: () => 'Has the message and opened it', failed: () => 'The message did not go out. There is only one for each offer',
  week: () => 'Has another message in this week', tired: () => 'Did not open the last three messages, so no more go out', ends: () => 'The offer ends too soon'
}
const canGet = ({ state }) => state === 'ready' || state === 'night'
/** A state of a newer server is shown with its own word. */
export const sayState = ({ state, due }) => (Object.hasOwn(STATES, state) ? STATES[state](due) : String(state))

/** @return what stands on the page, and how to read it again */
export function peopleCard () {
  const news = el('div', { class: 'stack b-slot' })
  const list = el('div', { class: 'stack' })
  const box = card('Send a price drop message', el('p', { class: 'muted' }, 'To people who almost bought something and said yes to messages about offers. Whoever has no offer yet gets one when the message arrives. At most one message in a week, and none at night: then it waits until 10 in the morning there.'),
    bubble(TITLE, '1,050 credits for less, until tomorrow, 6:17 pm.'), news, list)
  let isClosed = false
  let turn = 0

  async function read () {
    const mine = ++turn
    let view = null, problem = null
    try {
      view = await api.get('/offer/people')
    } catch (error) {
      problem = error
    }
    // Only the last question counts
    if (isClosed || mine !== turn) return
    if (view) draw(view)
    else list.replaceChildren(notice('bad', `The people could not be loaded. ${problem.text || ''}`.trim()), el('div', { class: 'row' }, button('Try again', read)))
  }

  function draw ({ problem, people = [], more, others }) {
    const able = problem ? [] : people.filter(canGet)
    list.replaceChildren(...[
      problem ? notice('warn', BY_OUR_SIDE[problem] || `Nobody can get a message now: ${problem}.`) : null,
      ...people.map(person => row(person, able.includes(person))),
      people.length ? null : el('p', { class: 'muted' }, problem ? 'Nobody to show.' : 'Nobody can get a message at the moment.'),
      more ? el('p', { class: 'small muted' }, 'Not everybody stands here. After you have sent these, look again for the next ones.') : null,
      others ? el('p', { class: 'small muted' }, `${plural(others, 'more person', 'more people')} almost bought something, but did not say yes to messages about offers.${problem === 'off' ? '' : ` ${others === 1 ? 'This person sees' : 'They see'} the lower price the next time they open the app.`}`) : null,
      el('div', { class: 'row' }, able.length > 1 ? button(`Send to all ${able.length}`, () => send(able), { kind: 'main' }) : null, button('Look again', read))
    ].filter(Boolean))
  }

  function row (person, isAble) {
    const { code, credits, almost, until } = person
    return el('div', { class: 'row b-person', role: 'group', aria: { label: code } }, el('div', { class: 'fill stack is-tight' },
      el('span', {}, el('span', { class: 'strong' }, code), ` ${many(credits)} credits, ${almost ? `almost bought ${ago(almost)}` : `offer until ${when(until)}`}`),
      el('span', { class: 'small muted' }, `${sayState(person)}.`)),
    isAble ? button('Send', () => send([person]), { small: true }) : null)
  }

  async function send (people) {
    const nights = people.filter(({ state }) => state === 'night').length
    const isOne = people.length === 1
    if (!await ask({
      title: isOne ? `Send the message to ${people[0].code}?` : `Send the message to ${people.length} people?`, yes: 'Send',
      text: ['It cannot be taken back, and there is only one for each offer.', nights ? `${isOne ? 'It is night there, so it goes' : `For ${nights} of them it is night, so theirs goes`} out in the morning.` : null].filter(Boolean).join(' ')
    })) return
    news.replaceChildren()
    try {
      const view = await api.post('/offer/messages', { codes: people.map(({ code }) => code) })
      const { sent = 0, later = 0 } = view || {}
      const missed = people.length - sent - later
      turn++
      if (isClosed) return
      if (sent + later) toast([sent ? `${plural(sent, 'message')} on the way.` : null, later ? `${plural(later, 'message')} in the morning.` : null].filter(Boolean).join(' '))
      if (missed) news.replaceChildren(notice('warn', `${plural(missed, 'person', 'people')} could not get it any more. See below why.`))
      if (view) draw(view)
      else await read()
    } catch (error) {
      // The answer can be lost after it was sent. The list says how it really is, and nobody gets it twice
      if (isClosed) return
      news.replaceChildren(notice('bad', `${error.text || 'That did not work.'} The list below shows who has it.`))
      await read()
    }
  }

  return { box, read, close: () => { isClosed = true } }
}
