// What suggestions and the texts of messages have in common: written text that is never lost, times on phones, and Apple's words.
import { button, card, el, notice, table } from './ui.js'

// ---- Text that is not saved yet. It stays while somebody looks at another screen

const written = new Map()
export const kept = {
  get: name => written.get(name) || null,
  set: (name, value) => { written.set(name, value) },
  drop: name => { written.delete(name) }
}
if (typeof addEventListener === 'function') addEventListener('beforeunload', event => { if (written.size) event.preventDefault() })

/** Letters as the server counts them: a picture letter is one. */
export const letters = text => [...String(text || '').trim()].length
export const textProblem = (text, max) => (letters(text) < 1 ? 'Please write something.' : letters(text) > max ? `At most ${max} letters.` : null)

/**
 * Somebody else saved something else meanwhile. Nothing is written over before one of the buttons is pressed.
 * @param rows  [name, my text, the text that is saved now], only where they differ
 * @param isGone  it was deleted
 */
export function conflictCard ({ rows, isGone, onMine, onTheirs }) {
  return card(isGone ? 'Somebody deleted this' : 'Somebody else changed this',
    notice('bad', isGone ? 'What you wrote is still here, but it is not saved.' : 'What you wrote is still here, but it is not saved. Choose which one stays.'),
    isGone ? null : table(['', 'Yours', 'Saved now'], rows),
    el('div', { class: 'row' }, button(isGone ? 'Save mine as a new one' : 'Keep mine', onMine, { kind: 'main' }), button(isGone ? 'Throw mine away' : 'Take the saved one', onTheirs)))
}

/** A message, close to how a phone shows it. */
export function bubble (title, body) {
  return el('div', { class: 'c-bubble' }, el('span', { class: 'c-app' }, 'Pixel AI'), el('span', { class: 'strong' }, title || '…'), el('span', {}, body || '…'))
}

// ---- Apple

const PHONE = 'Apple does not know this phone any more. Open the app on it, then try again.'
const KEY = 'Apple does not accept our key. Team, key id and key in the settings of the server must belong together, and the key must be for Production.'
const APPLE = {
  BadDeviceToken: PHONE, Unregistered: PHONE, ExpiredToken: PHONE, DeviceTokenNotForTopic: 'This phone has another app than the one our key is for.',
  InvalidProviderToken: KEY, ExpiredProviderToken: KEY, MissingProviderToken: KEY, BadCertificateEnvironment: KEY, BadEnvironmentKeyInToken: KEY, Forbidden: KEY,
  TopicDisallowed: 'Our key is not allowed to send for this app.', BadTopic: 'The name of the app in the settings of the server is wrong.',
  TooManyRequests: 'Apple got too many messages at once. Try again later.', TooManyProviderTokenUpdates: 'Apple wants us to wait a little. Try again in 20 minutes.',
  InternalServerError: 'A fault at Apple. Try again later.', ServiceUnavailable: 'Apple is not there just now. Try again later.', Shutdown: 'Apple is not there just now. Try again later.'
}
/** Apple's word stays in it, because it helps somebody who has to look for the reason. */
export const appleWords = reason => (Object.hasOwn(APPLE, reason) ? `${APPLE[reason]} (${reason})` : `Apple said: ${reason}`)

// ---- Times. The beginning and the end are the same moment everywhere, but each phone is only asked in its own daytime

const FIRST_HOUR = 10
const LAST_HOUR = 19
const STEP = 15 * 60e3 // All clocks of the world differ by quarters of an hour
const PLACES = [['Los Angeles', 'America/Los_Angeles'], ['New York', 'America/New_York'], ['London', 'Europe/London'], ['India', 'Asia/Kolkata'], ['Sydney', 'Australia/Sydney']]
  .map(([place, timeZone]) => [place, new Intl.DateTimeFormat('en-GB', { timeZone, weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })])

function read (format, time) {
  const parts = Object.fromEntries(format.formatToParts(time).map(({ type, value }) => [type, value]))
  return { isDay: Number(parts.hour) >= FIRST_HOUR && Number(parts.hour) <= LAST_HOUR, says: `${parts.weekday} ${parts.day} ${parts.month}, ${parts.hour}:${parts.minute}` }
}

/** When phones in some places can get it, by their own clock. first and last are null where there is no daytime in between. */
export function onPhones (from, to) {
  return PLACES.map(([place, format]) => {
    let first = from
    while (first < to && !read(format, first).isDay) first = Math.floor(first / STEP) * STEP + STEP
    if (!(first < to)) return { place, first: null, last: null }
    let last = to
    while (!read(format, last - 1).isDay) last = Math.ceil(last / STEP) * STEP - STEP
    return { place, first: read(format, first).says, last: read(format, last).says }
  })
}
