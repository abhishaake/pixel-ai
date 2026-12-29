// The addresses for suggestions, texts, switches, special offers, numbers, the funnel and fal.ai, as in D12 and funnel.md, on top of the small server of b-page.mjs.
import { CONTENT } from './b-page.mjs'

const usual = {
  readyTitle: '{effect} is ready', readyVideo: 'Tap to watch it.', readyPicture: 'Tap to see it.', failedTitle: 'That one didn’t work', failedBody: 'Your {credits} credits are back.', failedFree: 'No credits were used.'
}
export const NUMBERS = {
  from: '2026-11-29', to: '2026-12-28', who: 'People who made something, bought, or signed in. Days in UTC.',
  back: { day1: { of: 820, came: 246 }, day7: { of: 610, came: 98 }, day30: { of: 0, came: 0 } }, messages: { phones: 1204, work: 1100, ideas: 412, sent: 2210, opened: 1630 },
  people: { open: 5200, made: 1900, madeSecond: 740, saved: 1320, shared: 410, credits: 900, bought: 120 },
  days: [{ day: '2026-12-28', open: 310, made: 120, saved: 84, shared: 22, credits: 60, bought: 9 }, { day: '2026-12-27', open: 0, made: 0, saved: 0, shared: 0, credits: 0, bought: 0 }]
}
export const FUNNEL = {
  from: '2026-11-30', to: '2026-12-29', okIsOff: false,
  result: Object.entries({ open: 1200, effect: 900, input: 600, create: 540, ok_shown: 500, ok_yes: 200, started: 190, done: 180 }).map(([name, phones]) => ({ name, phones })),
  pay: Object.entries({ open: 1200, credits: 240, buy: 40, paid: 30 }).map(([name, phones]) => ({ name, phones })), blockers: [{ name: 'ok_no', times: 1310 }, { name: 'wall', times: 44 }, { name: 'brand_new', times: 1 }]
}
export const FAL = {
  from: '2026-12-23', to: '2026-12-29', state: 'ok', at: '2026-12-29T12:05:00.000+00:00', credit: { usd: 1240.5, at: '2026-12-29T12:05:00.000+00:00', warnBelow: 10, low: false },
  fal: 6.2, own: 5, cut: false, days: [{ day: '2026-12-29', fal: 4.2, own: 2 }, { day: '2026-12-28', fal: 2, own: 3 }, { day: '2026-12-27', fal: 0, own: 0 }],
  models: [{ name: 'H3 Turbo', unit: 'video', quantity: 20, usd: 5.6 }, { name: 'fal-ai/new', unit: 'image', quantity: 100, usd: 0.6 }, { name: 'Improve my words', unit: 'token', quantity: 9000, usd: 0.013 }, { name: '', unit: '', quantity: 0, usd: 0 }]
}
export const OVERVIEW = {
  effects: { 'family-hug': { live: true, off: false }, 'pet-dance': { live: true, off: true }, draft: { live: false, off: false } }, models: { 'h3-max-turbo': { live: true, off: false }, 'seedvr-2': { live: true, off: false } }
}
export const IDEA = {
  id: 'hug-day', title: 'New: Family Hug', body: 'Hug somebody you miss.', link: 'effect:family-hug', from: Date.UTC(2027, 1, 7), to: Date.UTC(2027, 1, 14), state: 'draft', sent: 0, opened: 0, updated: 1000
}

export const BIG = 'pixel_v8_credits_1050', SMALL = 'pixel_v8_credits_285'
const LIVE = { [BIG]: { credits: 1050, cents: 699, percent: 65 }, [SMALL]: { credits: 285, cents: 199, percent: 67 } }
/** As OfferDesk. What is left is only a number that fits, not the real sum. */
function offerView () {
  const pairs = desk.offer.pairs.map(({ instead, productId, usdCents }) => {
    const live = LIVE[instead]
    return { instead, productId, usdCents, credits: live ? live.credits : null, normalCents: live ? live.cents : null, normalPercent: live ? live.percent : null, percent: live && usdCents !== null ? Math.round(usdCents / 10) : null,
      problem: !live ? 'This pack is not on the live credits page' : usdCents === null ? 'The US price is missing' : null }
  })
  return { ...desk.offer, lowestPercent: 35, pairs }
}
function changeOffer (body) {
  if (body.updated !== desk.offer.updated) throw changed()
  const next = { ...desk.offer, ...body }
  const wrong = []
  if (!(next.wait >= 1 && next.wait <= 72)) wrong.push({ field: 'wait', text: 'It must be 1 to 72 hours' })
  if (next.on && !next.pairs.length) wrong.push({ field: 'on', text: 'Add a pair first' })
  if (next.pairs.length > 10) wrong.push({ field: 'pairs', text: 'There can be at most 10 pairs' })
  if (body.pairs || body.on) {
    next.pairs.forEach(({ instead, usdCents }, i) => {
      if (!LIVE[instead]) wrong.push({ field: `pairs.${i}.instead`, text: 'This pack is not on the live credits page' })
      if (usdCents === null && next.on) wrong.push({ field: `pairs.${i}.usdCents`, text: 'The US price is missing' })
    })
  }
  problems(wrong)
  desk.offer = { ...next, updated: ++desk.time }
}

/** push, phones (codes that have one), apple (what it says no with). lose: the next change arrives, but its answer is lost. */
export const desk = {}
export function startDesk () {
  Object.assign(desk, { push: true, wouldGet: 412, ideas: [], phones: ['P123'], apple: null, lose: false, before: null, sent: [], time: 5000, texts: null, textsUpdated: null, asked: [], fails: null })
  desk.people = { problem: null, people: [], more: false, others: 0 }
  desk.offer = { updated: null, on: false, messages: false, wait: 1, hours: 48, days: 90, pairs: [{ instead: BIG, productId: 'pixel_v8_offer_1050', usdCents: null }] }
  desk.features = { updated: null, ready: true, ideas: true, weekly: false, friend: false }
}

class No extends Error { constructor (status, code, text, more) { super(text); Object.assign(this, { status, code, more }) } }
const changed = () => new No(409, 'changed', 'Somebody else changed this just now. Look again and repeat.')
const problems = list => { if (list.length) throw new No(400, 'problems', 'Please correct this first.', { problems: list }) }

function linkProblem (link) {
  const [kind, target] = String(link || '').split(/:(.*)/)
  if (kind === 'effect') return (OVERVIEW.effects[target] || {}).live && !OVERVIEW.effects[target].off ? null : 'This effect is not live'
  if (kind === 'search') return target === 'hug' ? null : 'This search finds nothing'
  return kind === 'group' ? (CONTENT.home.groups.includes(target) ? null : 'There is no such group') : null
}

function answerOf (method, path, values, body) {
  const view = idea => ({ testedAt: null, ...idea, wouldGet: desk.wouldGet })
  if (path === '/suggestions') return { push: desk.push, suggestions: desk.ideas.map(view) }
  if (path === '/features') {
    if (method === 'PUT') {
      if (body.updated !== desk.features.updated) throw changed()
      desk.features = { ...desk.features, ...body, updated: ++desk.time }
    }
    return { ...desk.features, push: { on: desk.push, sentToday: 312, givenUpToday: 0, waiting: 1, lastProblem: desk.apple } }
  }
  if (path === '/offer/people') return { ...desk.people, sent: null, later: null }
  if (path === '/offer/messages') {
    // As OfferMail: whoever cannot get it any more is left out
    const count = { ready: 0, night: 0 }
    desk.people = { ...desk.people, people: desk.people.people.map(one => {
      if (!body.codes.includes(one.code) || !(one.state in count)) return one
      count[one.state]++
      return { ...one, state: 'waiting', almost: null, until: Date.now() + 48 * 3600e3 }
    }) }
    return { ...desk.people, sent: count.ready, later: count.night }
  }
  if (path === '/offer') {
    if (method === 'PUT') changeOffer(body)
    return offerView()
  }
  if (path === '/messages') {
    if (method === 'PUT') {
      if (body.updated !== desk.textsUpdated) throw changed()
      problems(Object.entries(body.texts).filter(([, text]) => /[{}]/.test(text.replace(/\{(effect|credits)\}/g, ''))).map(([field]) => ({ field, text: 'Only {effect} and {credits} are filled in' })))
      desk.texts = body.texts
      desk.textsUpdated = ++desk.time
    }
    return { updated: desk.textsUpdated, texts: { ...usual, ...desk.texts }, example: { title: 'Birthday Wish is ready', body: 'Tap to watch it.' } }
  }
  if (path === '/numbers') return NUMBERS
  if (path === '/funnel') return FUNNEL
  if (path === '/fal') return FAL
  const [, id, action] = /^\/suggestions\/([^/]+)(?:\/(\w+))?$/.exec(path)
  const idea = desk.ideas.find(one => one.id === id)
  if (method === 'PUT') {
    if (body.updated !== (idea ? idea.updated : null)) throw changed()
    if (idea && ['on', 'done'].includes(idea.state)) throw new No(409, 'on', 'Stop it first')
    problems([linkProblem(body.link)].filter(Boolean).map(text => ({ field: 'link', text })))
    const isSame = idea && ['title', 'body', 'link'].every(field => idea[field] === body[field])
    const next = { sent: 0, opened: 0, ...idea, ...body, id, state: isSame ? idea.state : 'draft', updated: ++desk.time }
    desk.ideas = [next, ...desk.ideas.filter(one => one !== idea)]
    return view(next)
  }
  if (!idea) throw new No(404, 'missing', 'This suggestion is not there any more')
  if (method === 'DELETE') {
    if (['on', 'done'].includes(idea.state)) throw new No(409, 'on', 'Stop it first')
    desk.ideas = desk.ideas.filter(one => one !== idea)
    return true
  }
  if (action === 'test') {
    if (!desk.push) throw new No(409, 'nokey', 'The server has no key from Apple')
    if (!desk.phones.includes(body.user)) throw new No(409, 'nophone', 'This user has no phone that allows messages')
    if (desk.apple) throw new No(409, 'apple', 'Apple refused it: ' + desk.apple)
    Object.assign(idea, { state: 'tested', testedAt: 2000 })
    return { sent: 1 }
  }
  if (action === 'start') {
    if (!['tested', 'on'].includes(idea.state)) throw new No(409, 'test', 'Send it to your own phone first')
    problems(idea.to <= Date.now() ? [{ field: 'to', text: 'This time is over' }] : [])
  }
  idea.state = action === 'start' ? 'on' : 'tested'
  return view(idea)
}

const others = globalThis.fetch
globalThis.fetch = async (address, options) => {
  const [path, search] = address.replace('/api/v2/admin', '').split('?')
  if (!/^\/(suggestions|features|messages|offer|numbers|funnel|fal)/.test(path)) return others(address, options)
  const { method } = options, body = options.body && JSON.parse(options.body)
  const values = Object.fromEntries(new URLSearchParams(search))
  if (method === 'GET') desk.asked.push(path + (search ? '?' + search : ''))
  else desk.sent.push({ name: `${method} ${path}`, body })
  if (method !== 'GET') { const first = desk.before; desk.before = null; if (first) await first() } // What somebody else does just before
  if (desk.fails && desk.fails(method, path)) throw new TypeError('No connection')
  let answer
  try {
    answer = [200, { success: true, data: answerOf(method, path, values, body) }]
  } catch (error) {
    if (!(error instanceof No)) throw error
    answer = [error.status, { success: false, statusCode: error.status, displayMessage: error.message, data: { code: error.code, ...error.more } }]
  }
  if (method !== 'GET' && desk.lose) { desk.lose = false; throw new TypeError('cut') }
  return { ok: answer[0] === 200, status: answer[0], json: async () => structuredClone(answer[1]) }
}
