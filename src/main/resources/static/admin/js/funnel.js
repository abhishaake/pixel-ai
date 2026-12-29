// Where phones are lost on the way to the first result and to the first payment. Only sums, never who.
import { badge, card, el, empty, notice, table } from './ui.js'
import { bar, day, many, openTimes } from './numbers.js'

const RESULT = {
  open: 'Opened the app', effect: 'Opened an effect or the page for an own idea', input: 'Added a photo or wrote words', create: 'Tapped Create', ok_shown: 'Saw the OK sheet', ok_yes: 'Agreed on the OK sheet', started: 'The making started', done: 'Saw the finished result'
}
const PAY = { open: 'Opened the app', credits: 'Saw the credits page', buy: 'Tapped a price', paid: 'Got the credits' }
const BLOCKERS = {
  ok_no: 'Closed the OK sheet without agreeing', photo_bad: 'A photo could not be used', words_bad: 'Words were refused', wall: 'Too few credits, so the credits page came', not_now: 'Could not start: no internet, busy, switched off or too many tries',
  failed: 'The making failed after it had started', no_prices: 'The App Store prices did not load', buy_cancelled: 'A purchase was cancelled', buy_waiting: 'A purchase has to wait, for example for a parent', buy_failed: 'A purchase failed'
}
const OK = ['ok_shown', 'ok_yes']

export const open = root => openTimes(root, { title: 'Funnel', path: '/funnel', cards })

function cards ({ from, to, okIsOff, result, pay, offer, blockers }) {
  return [
    el('div', {}, from && to ? el('p', { class: 'strong' }, `${day(from)} to ${day(to)}`) : null,
      el('p', { class: 'muted' }, 'Phones that opened 8.0 for the first time in these days, and how far each of them ever came. Days in UTC.'),
      el('p', { class: 'small muted' }, 'The phones of today are not finished yet. Phones with our own test builds count too, and somebody who installs the app again counts again.')),
    wayCard('The way to the first result', RESULT, result || [], okIsOff),
    wayCard('The way to the first payment', PAY, pay || [], false),
    offerCard(offer),
    blockersCard(blockers || [])].filter(Boolean)
}

/** How many were lost since the step before. A step that is switched off is no step: lost is null, and the next one looks at the one before it. */
export function losses (steps, okIsOff) {
  let before = null
  return steps.map(({ name, phones = 0 }) => {
    const isOff = !!okIsOff && OK.includes(name)
    if (isOff) return { name, phones, isOff, before: null, lost: null }
    const one = { name, phones, isOff, before, lost: before === null ? null : Math.max(0, before - phones) }
    before = phones
    return one
  })
}

const percent = (part, of) => `${Math.round(100 * part / of)}%`

function wayCard (title, words, steps, okIsOff) {
  const rows = losses(steps, okIsOff)
  const all = rows.length ? rows[0].phones : 0
  if (!all) return card(title, empty('No phone was counted in these days.'))
  const most = Math.max(0, ...rows.map(one => one.lost || 0))
  const largest = most ? rows.find(one => one.lost === most) : null
  const phones = name => (rows.find(one => one.name === name) || {}).phones || 0
  return card(title, el('p', { class: 'muted' }, '“Lost” counts the phones that did not come on from the step before.'), table(['Step', 'Phones', 'Of all', 'Lost', ''], rows.map(one => {
    const name = el('span', { class: 'c-name' }, words[one.name] || one.name)
    if (one.isOff) return [name, el('span', { class: 'muted' }, 'switched off'), '', '', '']
    const lost = one.lost ? `${many(one.lost)} (${percent(one.lost, one.before)})` : one.lost === 0 ? '0' : ''
    return [name, el('span', { class: 'strong' }, many(one.phones)), percent(one.phones, all), one === largest ? el('span', {}, `${lost} `, badge('Largest loss', 'bad')) : lost, bar(one.phones / all)]
  })), !okIsOff && phones('started') > phones('ok_yes')
    ? el('p', { class: 'small muted' }, 'More phones started than agreed. They had agreed before, or the OK sheet was switched off for a time. So the losses at the OK sheet look larger than they are.') : null)
}

/** Null while it was never used, and with a server that does not know it yet. */
function offerCard (offer) {
  const { on, given = 0, seen = 0, bought = 0, normal = 0 } = offer || {}
  if (!on && !(given || seen || bought || normal)) return null
  const row = (name, times) => [name, el('span', { class: 'strong' }, many(times)), given ? percent(times, given) : '']
  return card('Special offer',
    given >= 10 && seen < given / 2 ? notice('warn', 'Many offers were not seen. Perhaps the App Store does not sell the offer packs, or their price is not lower.') : null,
    table(['', 'Times', 'Of those given'], [['Offers given', el('span', { class: 'strong' }, many(given)), ''], row('Seen in the app', seen), row('Bought', bought), row('Bought the normal pack while the offer was there', normal)]),
    el('p', { class: 'small muted' }, 'Each offer counts once, on the day it happened, in UTC. An offer can be given on one day and bought on the next.'))
}

const blockersCard = blockers => card('What got in the way', el('p', { class: 'muted' }, 'Counted once for each phone and day, for all phones and not only for new ones.'),
  blockers.length ? table(['', 'Times'], blockers.map(({ name, times }) => [BLOCKERS[name] || name, el('span', { class: 'strong' }, many(times))])) : empty('Nothing was counted in these days.'))
