// How many people came back, made something and bought something. Only sums, never who.
import { api, query } from './api.js'
import { button, card, el, empty, notice, pageHead, table, tabs } from './ui.js'
import { sayDay } from './home-rules.js'

const SPANS = [{ id: 7, label: '7 days' }, { id: 30, label: '30 days' }, { id: 90, label: '90 days' }]
const USUAL = 30
const BACK = [['day1', 'On the next day'], ['day7', 'After a week (day 7 to 13)'], ['day30', 'After a month (day 30 to 36)']]
const PEOPLE = [
  ['open', 'Opened the app'], ['made', 'Made something'], ['madeSecond', 'Made a second one'], ['saved', 'Saved a result'], ['shared', 'Shared a result'], ['credits', 'Looked at the credits page'], ['bought', 'Bought credits']]
const MESSAGES = [['phones', 'Phones that allow messages'], ['work', '… and want to know when an item is ready'], ['ideas', '… and want suggestions'], ['sent', 'Messages sent'], ['opened', 'Taps on a message']]
const DAYS = [['open', 'Opened'], ['made', 'Made'], ['saved', 'Saved'], ['shared', 'Shared'], ['credits', 'Credits page'], ['bought', 'Bought']]

/** 5200 becomes 5,200 */
export const many = count => String(Math.round(count || 0)).replace(/\B(?=(\d{3})+$)/g, ',')
export const day = (text, withYear) => sayDay(text + 'T00:00', withYear)

export const open = root => openTimes(root, { title: 'Numbers', path: '/numbers', cards })

/** A page about 7, 30 or 90 days. cards(answer, again) draws it, and again(values) asks once more. Also for the pages Funnel and fal.ai. */
export async function openTimes (root, { title, path, cards, spans = SPANS }) {
  let turn = 0
  let isClosed = false
  let span = USUAL
  const place = el('div', { class: 'stack' })
  const read = async values => await api.get(path + query({ days: span, ...values })) || {}

  async function look (values) {
    const mine = ++turn
    place.setAttribute('aria-busy', 'true')
    let drawn
    try {
      drawn = cards(await read(values), look)
    } catch (error) {
      drawn = [notice('bad', error.text || 'The numbers could not be read.', button('Try again', () => look(), { small: true }))]
      if (!error.text) console.error(error)
    }
    if (isClosed || mine !== turn) return // Another time was chosen meanwhile
    place.replaceChildren(...drawn)
    place.removeAttribute('aria-busy')
  }

  place.append(...cards(await read(), look))
  root.append(pageHead(title), tabs(spans, span, id => { span = id; look() }), place)
  return () => { isClosed = true }
}

function cards ({ from, to, who, back, messages, people, days }) {
  return [
    el('div', {}, from && to ? el('p', { class: 'strong' }, `${day(from)} to ${day(to)}`) : null,
      el('p', { class: 'muted' }, `${who || 'Days in UTC.'} Everybody counts once. The last day is not over yet.`)),
    backCard(back || {}), peopleCard(people || {}), messagesCard(messages || {}), daysCard(days || [])].filter(Boolean)
}

/** share: 0 to 1. The number beside it says the same, so ears do not need it. */
export const bar = share => el('progress', { class: 'c-bar', max: 1, value: Math.min(1, Math.max(0, share || 0)), aria: { hidden: 'true' } })

function backCard (back) {
  return card('Coming back', el('p', { class: 'muted' }, 'Of the people who came for the first time in these days, how many came again.'),
    table(['', 'Came back', ''], BACK.map(([id, words]) => {
      const { of = 0, came = 0 } = back[id] || {}
      if (!of) return [words, el('span', { class: 'muted' }, 'not yet'), '']
      return [words, el('span', {}, el('span', { class: 'strong' }, `${Math.round(100 * came / of)}%`), ` ${many(came)} of ${many(of)}`), bar(came / of)]
    })), el('p', { class: 'small muted' }, '“Not yet”: nobody in these days had enough time. Choose more days, or wait.'))
}

function peopleCard (people) {
  const most = Math.max(0, ...PEOPLE.map(([id]) => people[id] || 0))
  if (!most) return card('What people did', empty('Nobody was counted in these days.'))
  return card('What people did', table(['', 'People', ''], PEOPLE.map(([id, words]) => [words, el('span', { class: 'strong' }, many(people[id])), bar((people[id] || 0) / most)])))
}

const messagesCard = messages => card('Messages', table(['', 'Number'], MESSAGES.map(([id, words]) => [words, many(messages[id])])),
  el('p', { class: 'small muted' }, 'Phones are counted now, messages in these days. More taps on one day count once for each person.'))

function daysCard (days) {
  if (!days.length) return null
  const most = Math.max(0, ...days.map(one => one.open || 0))
  return card('Day by day', table(['Day', ...DAYS.map(([, words]) => words), ''], days.map(one => [el('span', { class: 'c-day' }, day(one.day, false)), ...DAYS.map(([id]) => many(one[id])), most ? bar((one.open || 0) / most) : ''])),
    el('p', { class: 'small muted' }, 'People on each day. The bar shows how many opened the app.'))
}
