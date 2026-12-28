// What Home and festivals need besides drawing. Nothing here touches the page, so it can be tested in Node.

export const PEOPLE = [
  { id: 'new', label: 'New, nothing made yet' },
  { id: 'unpaid', label: 'Made something, never bought' },
  { id: 'paid', label: 'Has bought credits' }]

/** Our own words for the kinds of sections. A kind that is not here is drawn all the same, with its plain name. */
const KINDS = {
  hero: { name: 'Big picture at the top', line: 'The first thing people see. With several effects they change by themselves.' },
  chips: { name: 'Group buttons', line: 'A line of buttons, one for each group.' },
  row: { name: 'Row of effects', line: 'Cards next to each other. People swipe sideways.' },
  grid: { name: 'Effects two by two', line: 'Larger cards, two next to each other.' },
  banner: { name: 'Banner with a button', line: 'One wide picture with words and a button.' },
  spotlight: { name: 'One effect, large', line: 'One effect with a large clip.' },
  compare: { name: 'Before and after', line: 'One effect with a line that people can move.' },
  collection: { name: 'Collection', line: 'A wide picture with a row of effects under it.' },
  latest: { name: 'Their own latest items', line: 'What this person made last. Not shown while there is nothing.' },
  credits: { name: 'Offer of credits', line: 'Opens the credits page. Write {price} where the price should stand.' },
  notice: { name: 'Short message', line: 'A line of text, for news or a problem.' },
  heading: { name: 'Heading', line: 'Only a title, for the sections under it.' }
}
const FIELDS = {
  title: 'Title', line: 'Small line under the title', items: 'Effects', effect: 'Effect', card: 'Size of the cards', picture: 'Picture',
  button: 'Words on the button', link: 'What a tap opens', text: 'Message', tone: 'Kind of message', seeAll: '“See all” opens this group'
}
const WORDS = {
  normal: 'Normal', tall: 'Tall', slim: 'Slim', wide: 'Wide', info: 'News', warning: 'Warning',
  none: 'Nothing', snow: 'Snow', confetti: 'Confetti', lights: 'Lights', hearts: 'Hearts', petals: 'Petals', fireworks: 'Fireworks'
}

function plain (name) {
  const words = String(name).replace(/([a-z])([A-Z])/g, '$1 $2').replace(/[-_]+/g, ' ').toLowerCase()
  return words.charAt(0).toUpperCase() + words.slice(1)
}
export const kindWords = type => (Object.hasOwn(KINDS, type) ? KINDS[type] : { name: plain(type), line: '' })
export const fieldWords = name => (Object.hasOwn(FIELDS, name) ? FIELDS[name] : plain(name))
export const wordWords = word => (Object.hasOwn(WORDS, word) ? WORDS[word] : plain(word))

/** Our order first, because the server names them in any order. What we have no words for comes last. */
export function inOrder (names) {
  const ours = [...Object.keys(KINDS), ...Object.keys(WORDS)]
  const place = name => (ours.includes(name) ? ours.indexOf(name) : ours.length)
  return [...names].sort((a, b) => place(a) - place(b) || (a < b ? -1 : 1))
}

/** Its fields as the server describes them, or null when the page may only keep it. */
export const fieldsOf = (section, rules) => (section.v === 1 && Object.hasOwn(rules.sections, section.type) ? rules.sections[section.type] : null)

/** What a list says about a section in one line. */
export function sectionTitle (section, content) {
  const data = section.data || {}
  const effect = data.effect && content.effects[data.effect]
  return data.title || data.text || (effect && effect.title) || kindWords(section.type).name
}

/** Under the title: its kind, or what is in it when the title is the kind already. */
export function sectionLine (section, content) {
  const { name, line } = kindWords(section.type)
  if (sectionTitle(section, content) !== name) return name
  const items = Array.isArray((section.data || {}).items) ? section.data.items : []
  return items.map(id => (content.effects[id] || {}).title || id).join(', ') || line
}

/** For a list to choose from, where one line must say it all. */
export function sectionName (section, content) {
  const title = sectionTitle(section, content)
  const { name } = kindWords(section.type)
  return title === name ? name : `${title} (${name})`
}

export function allSections (content) {
  return [...((content.home && content.home.sections) || []), ...Object.values(content.campaigns || {}).flatMap(festival => festival.sections || [])]
}

/** An id has at most eight parts, and it must be the only one in Home and in all festivals. */
export function sectionId (type, content, before = '') {
  const start = [...before.split('-').filter(Boolean).slice(0, 5), ...String(type).toLowerCase().split(/[^a-z0-9]+/).filter(Boolean).slice(0, 2)].join('-')
  return freeId(start, allSections(content).map(section => section.id))
}

function freeId (start, taken) {
  let id = start
  for (let number = 2; taken.includes(id); number++) id = `${start}-${number}`
  return id
}

export function newSection (type, id, rules) {
  const data = {}
  for (const [name, field] of Object.entries(rules.sections[type] || {})) {
    if (field.kind === 'effects') data[name] = []
    if (field.kind === 'word' && field.required) data[name] = field.words.includes('normal') ? 'normal' : field.words[0]
  }
  return { id, type, v: 1, data, show: null }
}

/** Which field of the editor a problem belongs to: the name of a field, or from, to, who, countries, minApp. Null: to the whole section. */
export function fieldOfProblem (what, fields) {
  const names = Object.keys(fields || {})
  const first = kinds => names.find(name => kinds.includes(fields[name].kind)) || null
  const named = names.find(name => what.startsWith(name + ' '))
  if (named) return named
  if (/^there is no ready effect|^an effect is in the list twice|^before and after of this effect/.test(what)) return first(['effects', 'effect'])
  if (what.startsWith('there is no group')) return first(['group'])
  if (what.startsWith('there is no picture')) return first(['picture'])
  if (what.startsWith('the link ')) return first(['link'])
  if (/^from |^its dates are outside/.test(what)) return 'from'
  if (/^to |^it ends before/.test(what)) return 'to'
  if (what.startsWith('who must')) return 'who'
  if (what.startsWith('minApp')) return 'minApp'
  if (isAboutCountries(what)) return 'countries'
  return null
}

export const isAboutCountries = what => /^there is no country|^the list of countries|^a country is there twice|^it can have countries or notIn|^its countries are/.test(what)

/** Our words for the checks. One that is not here is shown with its own name. */
export const CHECKS = {
  'one-face': 'Only one person in each photo of a person', 'not-famous': 'Nobody famous, in the photos and in the result',
  'no-face': 'No person in a photo of a pet or a thing', strict: 'Look at the result more strictly'
}

/** The words of the server with our names for things, because the owner never sees ids and names of fields. effect: whose recipe it is about. */
export function sayWhat (what, content, effect = null) {
  const { effects = {}, campaigns = {}, home } = content || {}
  const season = id => `“${(((home && home.seasons) || []).find(one => one.id === id) || {}).name || id}”`
  const [, ready] = /^there is no ready effect (\S+)$/.exec(what) || []
  if (ready) return effects[ready] ? `“${effects[ready].title || ready}” is not ready` : `the effect “${ready}” is not there any more`
  const [, key, id] = /^there is no text for (\S+) (\S+)$/.exec(what) || []
  const piece = key && effect && (effect.form || []).find(one => one.key === key)
  if (piece) {
    const option = (piece.options || []).find(one => one.id === id)
    return `there is no text for “${piece.label || key}”` + (piece.type === 'switch' ? (id === 'true' ? ' when it is on' : ' when it is off') : `, “${(option && option.label) || id}”`)
  }
  const option = id => `“${((effect && effect.form) || []).flatMap(one => one.options || []).find(one => one.id === id)?.label || id}”`
  if (/^option \S+ says \d+ seconds, but /.test(what)) {
    return what.replace(/^option (\S+)/, (_, id) => option(id)).replace('the tier of the last step makes', 'the level of the last step makes').replace('the backup makes', 'the second way makes')
  }
  if (/^the effect says .* its first option/.test(what)) return what.replace('the effect says', 'the length of the video is').replace('but its first option', 'but that of the first option is')
  if (/^the tier \S+ (makes|needs)/.test(what)) return what.replace(/^the tier (\S+)/, (_, id) => `the level “${id}”`)
  const [, asked, chosen] = /^a variant asks for (\S+) (\S+), which is not in the form$/.exec(what) || []
  if (asked) return `another level is for the answer ${option(chosen)}, which is not in the questions any more`
  if (/^a variant names a step or tier/.test(what)) return 'another level is for a step or level that is not there any more'
  const [, other] = /^its look overlaps with (\S+)$/.exec(what) || []
  if (other && campaigns[other]) return `its look overlaps with “${campaigns[other].name || other}”`
  const [, shown, outside] = /^it shows (\S+) on days or in countries that are outside its season (\S+)$/.exec(what) || []
  if (shown) return `it shows “${(effects[shown] && effects[shown].title) || shown}” on days or in countries that are outside its season ${season(outside)}`
  if (/^(there is no|its) season \S+/.test(what)) return what.replace(/season (\S+)/, (_, id) => 'season ' + season(id))
  if (/ the check \S+$/.test(what)) return what.replace(/\S+$/, id => `“${Object.hasOwn(CHECKS, id) ? CHECKS[id] : id}”`)
  const [, count] = /^\w+ needs (.+ effects)$/.exec(what) || []
  return count ? `Choose ${count}` : what
}

/** The same as a sentence, with our word for the field. */
export function sayProblem (what, field, content) {
  const text = sayWhat(field && what.startsWith(field + ' ') && !/ needs .+ effects$/.test(what) ? fieldWords(field) + what.slice(field.length) : what, content)
  return text.charAt(0).toUpperCase() + text.slice(1)
}
/** Whether a sentence of the server begins with the name of a field of a section. */
export const fieldAtStart = what => { const [word] = what.split(' '); return Object.hasOwn(FIELDS, word) ? word : null }

// ---- groups ----

const linksTo = (section, rules, group) => {
  const fields = fieldsOf(section, rules) || {}
  const data = section.data || {}
  return Object.keys(fields).filter(name => (fields[name].kind === 'group' && data[name] === group) || (fields[name].kind === 'link' && data[name] === 'group:' + group))
}

/** Everything that would stop working without this group. */
export function groupUses (content, rules, group) {
  return {
    effects: Object.values(content.effects).filter(effect => effect.group === group),
    sections: allSections(content).filter(section => linksTo(section, rules, group).length > 0)
  }
}

/** Renames it everywhere. `change` is drafts.change, so all of it is saved together. */
export function renameGroup (content, rules, before, after, change) {
  const uses = groupUses(content, rules, before)
  const rename = sections => (sections || []).forEach(section => linksTo(section, rules, before)
    .forEach(name => { section.data[name] = fieldsOf(section, rules)[name].kind === 'link' ? 'group:' + after : after }))
  change('home', null, home => {
    home.groups = home.groups.map(group => (group === before ? after : group))
    rename(home.sections)
  })
  uses.effects.forEach(effect => change('effects', effect.id, record => { record.group = after }))
  Object.values(content.campaigns || {}).filter(festival => (festival.sections || []).some(section => uses.sections.includes(section)))
    .forEach(festival => change('campaigns', festival.id, record => rename(record.sections)))
}

export function groupProblem (name, groups, before = null) {
  const text = name.trim()
  if (!text) return 'Write a name'
  if (text.length > 24) return 'At most 24 letters'
  return groups.some(group => group !== before && group.toLowerCase() === text.toLowerCase()) ? 'There is a group with this name' : null
}

// ---- suggested searches ----

/** Null when it is fine. `find` gives the ids that the app's own search finds. */
export function searchProblem (word, find, files) {
  if (!word.trim()) return 'Write a word'
  if (word.length > 24) return 'At most 24 letters'
  return foundBy(word, find, files).length ? null : 'The app finds nothing for this'
}

/** Only effects that phones will have. */
export const foundBy = (word, find, files) => find(files, word).filter(id => !files.catalog.effects[id].unready)

// ---- days. A time such as 2027-02-07T00:00 has no zone: every phone reads it on its own clock ----

const HOUR = 3600e3
const read = text => (/^\d{4}-\d\d-\d\dT\d\d:\d\d/.test(text || '') ? Date.parse(text.slice(0, 16) + ':00Z') : NaN)
const write = millis => new Date(millis).toISOString().slice(0, 16)

export const isTime = text => !Number.isNaN(read(text))
export const addDays = (text, days) => write(read(text) + days * 24 * HOUR)

/** The time on this computer's clock, in the form of the records. */
export function clock (date = new Date()) {
  const two = number => String(number).padStart(2, '0')
  return `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())}T${two(date.getHours())}:${two(date.getMinutes())}`
}

export function sayDay (text, withYear = true) {
  return isTime(text) ? new Date(read(text)).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', ...(withYear ? { year: 'numeric' } : {}), timeZone: 'UTC' }) : '?'
}
export const sayTime = text => `${sayDay(text)}, ${text.slice(11, 16)}`

/** "8 days", "1 day and 6 hours", or null when the end is not after the start. */
export function lasts (from, to) {
  const hours = Math.round((read(to) - read(from)) / HOUR)
  if (!(hours > 0)) return null
  const days = Math.floor(hours / 24)
  const say = (count, one) => (count ? [`${count} ${one}${count === 1 ? '' : 's'}`] : [])
  return [...say(days, 'day'), ...say(hours % 24, 'hour')].join(' and ')
}

/** The last day that is still in it: an end at midnight is the first moment that is not. */
export const sayLastDay = (text, withYear = true) => sayDay(isTime(text) ? write(read(text) - 60e3) : text, withYear)

/** The same day a year later. 29 February becomes 28 February. isEnd: at midnight that would lose a day, so it becomes 1 March. */
export function nextYear (text, isEnd = false) {
  if (!isTime(text)) return text
  const year = Number(text.slice(0, 4)) + 1
  const leap = new Date(Date.UTC(year, 1, 29)).getUTCMonth() === 1
  const day = text.slice(4, 10) !== '-02-29' || leap ? text.slice(4, 10) : isEnd && text.slice(11, 16) === '00:00' ? '-03-01' : '-02-28'
  return `${year}${day}${text.slice(10)}`
}

/** draft, later, now or over, for the clock given */
export function festivalState (festival, at) {
  if (isTime(festival.to) && festival.to <= at) return 'over'
  if (!festival.ready) return 'draft'
  return festival.from <= at ? 'now' : 'later'
}

export function newFestival (name, id, content, at) {
  const sections = (content.home && content.home.sections) || []
  const first = sections.find(section => section.type === 'hero') || sections[0]
  const from = addDays(at.slice(0, 10) + 'T00:00', 7)
  return {
    id, ready: false, name, from, to: addDays(from, 7), after: first ? first.id : null, sections: [],
    look: { background: '#1a0b2e', accent: '#ff9f7a', second: '#ffd3a8', header: null, animation: 'none' }
  }
}

/** All of it for next year, as a draft. Sections get ids of their own, because each may be there only once. */
export function copyToNextYear (festival, content) {
  const copy = structuredClone(festival)
  const year = /-(\d{4})$/.exec(festival.id)
  const next = isTime(festival.from) ? Number(festival.from.slice(0, 4)) + 1 : Number((year || [])[1] || 0) + 1
  const name = festival.id.replace(/-\d{4}$/, '').split('-').slice(0, 6).join('-')
  copy.id = freeId(`${name}-${next}`, Object.keys(content.campaigns))
  copy.ready = false
  delete copy.updated
  copy.from = nextYear(festival.from)
  copy.to = nextYear(festival.to, true)
  const taken = allSections(content).map(section => section.id)
  copy.sections = (copy.sections || []).map(section => {
    const end = section.id.startsWith(festival.id + '-') ? section.id.slice(festival.id.length + 1) : section.type
    const id = freeId([...copy.id.split('-').slice(0, 5), ...end.split('-').slice(0, 2)].join('-'), taken)
    taken.push(id)
    const show = section.show && { ...section.show, from: nextYear(section.show.from), to: nextYear(section.show.to, true) }
    return { ...section, id, show }
  })
  return copy
}

// ---- countries, as two big letters. Phones say where they are, but some do not know it ----

const names = typeof Intl.DisplayNames === 'function' ? new Intl.DisplayNames('en', { type: 'region', fallback: 'none' }) : null
const nameOfCountry = code => { try { return (names && names.of(code)) || null } catch { return null } }

/** 'GB' -> 'United Kingdom (GB)' */
export const sayCountry = code => (nameOfCountry(code) ? `${nameOfCountry(code)} (${code})` : String(code))

/** Usual names that are not the official one. */
const ALSO = {
  uk: 'GB', 'great britain': 'GB', britain: 'GB', england: 'GB', scotland: 'GB', wales: 'GB', 'northern ireland': 'GB', usa: 'US', america: 'US', 'united states of america': 'US',
  uae: 'AE', emirates: 'AE', holland: 'NL', 'czech republic': 'CZ', turkey: 'TR', turkiye: 'TR', korea: 'KR', burma: 'MM', 'ivory coast': 'CI', swaziland: 'SZ', macedonia: 'MK',
  'hong kong': 'HK', macau: 'MO', macao: 'MO', palestine: 'PS', congo: 'CG', 'cape verde': 'CV', 'east timor': 'TL', vatican: 'VA'
}
const plainWord = text => String(text).normalize('NFD').replace(/[\u0300-\u036f.]/g, '').trim().toLowerCase().replace(/^the /, '')

/** What somebody writes for a country: its letters, or its name in English. Without a match it stays as it was written. */
export function countryOf (text, codes) {
  const word = plainWord(text)
  return codes.find(code => code.toLowerCase() === word) || codes.find(code => plainWord(nameOfCountry(code) || '') === word)
    || (Object.hasOwn(ALSO, word) && codes.includes(ALSO[word]) ? ALSO[word] : String(text).trim())
}

/** Several at once: "GB, France", or "GB FR" when all of it are countries. */
export function countriesIn (text, codes) {
  const isCountry = word => codes.includes(countryOf(word, codes))
  return String(text).split(/[,;\n]/).map(part => part.trim()).filter(Boolean).flatMap(part => {
    const words = part.split(/\s+/)
    return !isCountry(part) && words.length > 1 && words.every(isCountry) ? words : [part]
  })
}

/** Codes of people have a large letter, but many write a small one. */
export const userCode = text => { const code = String(text).trim(); return /^p\d+$/.test(code) ? code.toUpperCase() : code }

/** countries: only there. notIn: everywhere else, also on a phone that does not say where it is. */
export function isInCountry (record, country) {
  const { countries, notIn } = record || {}
  return (!countries || countries.includes(country)) && !(notIn || []).includes(country)
}

/** Dates without countries are for all that the other dates of the same season do not name. No season: always. */
export function isInSeason (windows, at, country) {
  if (!windows || !windows.length) return true
  const own = windows.filter(one => one.countries && one.countries.includes(country))
  return (own.length ? own : windows.filter(one => !one.countries)).some(({ from, to }) => isTime(from) && isTime(to) && read(from) <= read(at) && read(at) < read(to))
}

/** All that anything is made for, to look at Home from there. */
export function usedCountries (content) {
  const { home, campaigns } = content || {}
  const festivals = Object.values(campaigns || {})
  const records = [...festivals, ...allSections({ home, campaigns }).map(section => section.show || {}), ...((home && home.seasons) || []).flatMap(season => season.windows || [])]
  return [...new Set(records.flatMap(record => [...(record.countries || []), ...(record.notIn || [])]))].sort()
}

// ---- seasons: when some effects are in the app at all ----

export const newSeason = (name, id, at) => {
  const from = addDays(at.slice(0, 10) + 'T00:00', 7)
  return { id, name, windows: [{ from, to: addDays(from, 14), countries: null }] }
}

/** The same days a year after the last ones, for the same countries. */
export function nextWindow (windows, at) {
  const last = [...(windows || [])].filter(one => isTime(one.from) && isTime(one.to)).sort((a, b) => (a.from < b.from ? -1 : 1)).at(-1)
  return last ? { from: nextYear(last.from), to: nextYear(last.to, true), countries: last.countries ? [...last.countries] : null } : newSeason('', '', at).windows[0]
}

export const seasonUses = (content, id) => Object.values(content.effects || {}).filter(effect => effect.season === id)

/** Contrast of two colours as defined by WCAG, 1 to 21. The server uses the same sum. */
export function contrast (one, two) {
  const bright = colour => [0.2126, 0.7152, 0.0722].reduce((sum, weight, i) => {
    const part = parseInt(colour.slice(1 + 2 * i, 3 + 2 * i), 16) / 255
    return sum + weight * (part <= 0.04045 ? part / 12.92 : ((part + 0.055) / 1.055) ** 2.4)
  }, 0)
  const [a, b] = [bright(one), bright(two)]
  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05)
}

/** What is wrong with the colours, for each of background, accent and second. */
export function colourProblems (look) {
  const isColour = text => /^#[0-9a-fA-F]{6}$/.test(text || '')
  const found = { background: null, accent: null, second: null }
  if (!isColour(look.background)) return { ...found, background: 'Choose a colour' }
  if (contrast('#ffffff', look.background) < 7) found.background = 'White words are hard to read on this. Make it darker'
  for (const name of ['accent', 'second']) {
    if (!isColour(look[name])) found[name] = 'Choose a colour'
    else if (contrast(look[name], look.background) < 3) found[name] = 'Hard to see on the background. Make it lighter'
  }
  return found
}
