// What is left at fal.ai, what they billed, and what we counted ourselves.
import { button, card, el, empty, notice, table, when } from './ui.js'
import { bar, day, many, openTimes } from './numbers.js'

const SPANS = [{ id: 1, label: 'Today' }, { id: 7, label: '7 days' }, { id: 30, label: '30 days' }, { id: 90, label: '90 days' }]
const TROUBLES = {
  key: 'fal.ai does not accept the key. Please check that it has the preset “BILLING” and was not deleted.',
  busy: 'fal.ai says that we asked too often. Please look again in some minutes.',
  slow: 'fal.ai did not answer in time. Please look again later.',
  down: 'fal.ai cannot be reached at the moment. Please look again later.',
  odd: 'fal.ai gave an answer that we do not understand. Their own website shows the numbers.'
}
const STEPS = ['Open fal.ai/dashboard/keys and make a new key.', 'Choose the preset “BILLING”. Such a key can only read money. It cannot make videos.',
  'Put it on the server as fal_billing_key, in the list ENV_VARS of pixel_deploy.sh, and deploy. Do not send it in a chat.']

export const open = root => openTimes(root, { title: 'fal.ai', path: '/fal', cards, spans: SPANS })

const isKnown = value => value !== null && value !== undefined
export const dollars = usd => `${usd < -0.004 ? '−' : ''}$${Math.abs(usd || 0).toFixed(2).replace(/\B(?=(\d{3})+\.)/g, ',')}`
const money = usd => (isKnown(usd) ? el('span', { class: 'b-money' }, dollars(usd)) : el('span', { class: 'muted' }, 'not known'))
/** With its sign: a plus says that fal.ai asks for more than we counted. */
export const difference = (fal, own) => (Math.abs(fal - own) < 0.005 ? '$0.00' : (fal > own ? '+' : '') + dollars(fal - own))

function cards (answer, again) {
  const { from, to, state, days, models } = answer
  return [
    from && to ? el('div', {}, el('p', { class: 'strong' }, from === to ? day(to) : `${day(from)} to ${day(to)}`), el('p', { class: 'muted' }, 'Days in UTC. Today is not over yet.')) : null,
    state === 'no_key' ? keyCard() : creditCard(answer, again), sumCard(answer),
    state === 'no_key' ? null : modelsCard(models || [], isKnown(answer.fal)), daysCard(days || [])].filter(Boolean)
}

const keyCard = () => card('Credit left', notice('info', 'The server has no key that may look at our account at fal.ai. So this page shows only what we counted ourselves.'),
  el('ol', { class: 'c-steps' }, STEPS.map(step => el('li', {}, step))))

function creditCard ({ state, at, credit, cut }, again) {
  const isOld = credit && at && credit.at !== at
  return card('Credit left',
    TROUBLES[state] ? notice('bad', TROUBLES[state]) : null,
    credit ? el('p', { class: 'b-number' + (credit.low ? ' bad' : '') }, dollars(credit.usd)) : el('p', { class: 'muted' }, 'Not known.'),
    credit && credit.low ? notice('warn', `The credit is low. Please add some on the website of fal.ai. Without credit nothing can be made. This warning comes below ${dollars(credit.warnBelow)}: enough for 3 days like the last 7, and at least $10.`) : null,
    isOld ? el('p', { class: 'small muted' }, `This credit is from ${when(credit.at)}.`) : null,
    cut ? notice('warn', 'fal.ai has more lines than we read, so its sums on this page are too low. Choose fewer days.') : null,
    el('div', { class: 'row' }, at ? el('span', { class: 'small muted' }, `Asked on ${when(at)}. An answer is kept for 5 minutes.`) : null, button('Look again', () => again({ again: true }), { small: true })))
}

function sumCard ({ fal, own }) {
  const rows = [['Billed by fal.ai', money(fal)], ['Counted by us', money(own || 0)]]
  if (isKnown(fal)) rows.push(['Difference', el('span', { class: 'strong b-money' }, difference(fal, own || 0) + (own > 0 ? ` (${fal > own ? '+' : ''}${String(Math.round(100 * (fal - own) / own)).replace('-', '−')}%)` : ''))])
  return card('What was used', table(['', 'Cost'], rows),
    el('p', { class: 'small muted' }, 'We count with the price that stands at each AI model on our server, tests too. A plus means that fal.ai asks for more than we counted: then a price of ours is too low, or the account is used for something else too. Work around midnight can stand on another day.'))
}

function modelsCard (models, isRead) {
  if (!isRead) return null
  const all = models.reduce((sum, one) => sum + one.usd, 0)
  return card('By model, billed by fal.ai', models.length ? table(['Model', 'Used', 'Cost', 'For one', ''], models.map(({ name, unit, quantity, usd }) => [
    el('span', { class: 'c-name' }, name || 'Without a name'), `${amount(quantity)} ${unit || ''}`.trim(), money(usd), quantity > 0 ? el('span', { class: 'b-money' }, small(usd / quantity)) : '', all > 0 ? bar(usd / all) : ''])) : empty('fal.ai billed nothing in these days.'))
}

const amount = quantity => (Number.isInteger(quantity) ? many(quantity) : String(Math.round(quantity * 100) / 100))
/** Some prices for one are less than a cent. */
const small = usd => (usd > 0 && usd < 0.0001 ? 'under $0.0001' : usd > 0 && usd < 0.1 ? '$' + usd.toFixed(4) : dollars(usd))

function daysCard (days) {
  if (days.length < 2) return null
  const most = Math.max(0, ...days.map(one => Math.max(one.fal || 0, one.own || 0)))
  return card('Day by day', table(['Day', 'fal.ai', 'Counted by us', 'Difference', ''], days.map(one => [el('span', { class: 'c-day' }, day(one.day, false)), money(one.fal), money(one.own || 0),
    isKnown(one.fal) ? el('span', { class: 'b-money' }, difference(one.fal, one.own || 0)) : '', most ? bar((isKnown(one.fal) ? one.fal : one.own || 0) / most) : ''])))
}
