// The phone preview: what a phone gets, and a drawing of Home and of the page of an effect. Contract D5.
// The sizes, colours and rules are those of the app. "Files" are {home, catalog, store}, as ContentBuilder makes them.
// Nothing here touches the window while it loads, so that the first part can be tested in Node.
import { mediaUrl } from './api.js'
import { el, plural } from './ui.js'
import { isInCountry, isInSeason } from './home-rules.js'

const APP_VERSION = '8.0.0'
const WIDTH = 390
const HEIGHT = 844
const TOP = 47 // The clock and battery of the phone

// ---- What a phone gets

export function fromPreview (preview) {
  const { home, catalog, store } = preview?.files ?? {}
  if (!home || !catalog || !store) return null
  const read = file => typeof file === 'string' ? JSON.parse(file) : file
  return { home: read(home), catalog: read(catalog), store: read(store) }
}

/** Keeps the order and leaves out what is not there, like ContentBuilder.object. */
const object = values => Object.fromEntries(Object.entries(values).filter(([, value]) => value !== null && value !== undefined))
const list = value => Array.isArray(value) ? value.filter(one => one !== null && one !== undefined) : []
const byText = (a, b) => (a ?? '') < (b ?? '') ? -1 : (a ?? '') > (b ?? '') ? 1 : 0

export function fromDrafts (content, { also = [] } = {}) {
  const { effects = {}, models = {}, campaigns = {}, media = {}, home, store } = content ?? {}
  const places = ({ countries, notIn }) => ({ countries, notIn })
  const asset = name => (name && media?.[name]) || null
  const ratio = record => record?.width && record?.height ? Math.round(1000 * record.width / record.height) / 1000 : null
  const picture = name => {
    const record = asset(name)
    return record && object({ url: record.key, blur: record.blur, ratio: ratio(record), focus: record.focus })
  }

  const section = (one, festival) => {
    const data = { ...one.data }
    if (PICTURES.includes(one.type) && data.picture) data.picture = picture(data.picture)
    const show = one.show ?? {}
    // Countries of its own are used instead of those of the festival, not together with them
    const where = !festival || show.countries || show.notIn ? show : festival
    const when = object({ from: show.from ?? festival?.from, to: show.to ?? festival?.to, who: show.who, minApp: show.minApp, ...places(where) })
    return object({ id: one.id, type: one.type, v: one.v ?? 1, data: object(data), show: Object.keys(when).length ? when : null })
  }

  const festivals = Object.values(campaigns ?? {}).filter(one => also.includes(one.id) || one.ready && !isOver(one))
    .sort((a, b) => byText(a.from, b.from) || byText(a.id, b.id))
  const own = list(home?.sections)
  const extras = festival => list(festival.sections).map(one => section(one, festival))
  const sections = own.flatMap(one => [section(one), ...festivals.filter(festival => festival.after === one.id).flatMap(extras)])
  // Where it belongs is not chosen yet, or not there any more. The server refuses that, but here it must be seen
  festivals.filter(festival => !own.some(one => one.id === festival.after)).forEach(festival => sections.push(...extras(festival)))
  const looks = festivals.filter(festival => festival.look).map(({ id, name, from, to, countries, notIn, look }) => object({
    id, name, from, to, countries, notIn, background: look.background, accent: look.accent, second: look.second, header: picture(look.header), animation: look.animation
  }))

  const groups = list(home?.groups)
  const piece = one => object({
    type: one.type, v: one.v ?? 1, key: one.key, label: one.label, hint: one.hint, subject: one.subject, frame: one.frame, max: one.max, optional: one.optional,
    options: one.options ? list(one.options).map(option => object({ id: option.id, label: option.label, credits: option.credits, seconds: option.seconds, picture: picture(option.picture) })) : null
  })
  const season = id => {
    const one = id ? list(home?.seasons).find(season => season.id === id) : null
    return one ? list(one.windows).map(({ from, to, countries }) => object({ from, to, countries })) : null
  }
  const effect = one => {
    const poster = asset(`fx/${one.id}/poster`)
    const file = name => asset(`fx/${one.id}/${name}`)?.key
    const prices = list(one.form).flatMap(piece => list(piece.options)).map(option => option.credits).filter(credits => typeof credits === 'number')
    const lowest = prices.length ? Math.min(...prices) : null
    return object({
      v: 1, title: one.title, line: one.line, group: one.group, kind: one.kind, credits: one.credits, from: lowest !== null && lowest < one.credits ? lowest : null,
      seconds: one.seconds, sound: one.sound, adults: one.adultsOnly || null, free: one.free || null, search: list(one.search).length ? one.search : null,
      still: one.still || null, season: season(one.season),
      media: object({
        poster: poster?.key, blur: poster?.blur, ratio: ratio(poster), focus: poster?.focus, large: file('large'), loop: file('loop'), full: file('full'), before: file('before'),
        same: one.sameFrame || null
      }),
      form: list(one.form).map(piece), unready: one.ready ? null : true
    })
  }
  const shown = Object.values(effects ?? {}).filter(one => one.ready || one.title)
    .sort((a, b) => groups.indexOf(a.group) - groups.indexOf(b.group) || (a.order ?? 0) - (b.order ?? 0) || byText(a.id, b.id))

  const model = one => object({
    id: one.id, name: one.name, line: one.line, badge: one.badge, kind: one.kind, photo: !one.endpoint ? 'none' : one.textEndpoint ? 'optional' : 'required', maxPhotos: mostPhotos(one) || null,
    maxWords: one.maxWords, shapeWithPhoto: one.shapeWithPhoto || null, shapes: list(one.shapes).map(({ id, label }) => object({ id, label })),
    tiers: list(one.tiers).filter(tier => typeof tier.credits === 'number')
      .map(tier => object({ id: tier.id, label: tier.label, credits: tier.credits, seconds: tier.seconds, sound: tier.sound || null }))
  })
  const { links, ads } = store ?? {}
  return {
    home: { contract: 1, locale: 'en', groups, searches: list(home?.searches), sections, looks },
    catalog: { contract: 1, locale: 'en', effects: Object.fromEntries(shown.map(one => [one.id, effect(one)])) },
    store: object({
      contract: 1, locale: 'en', title: store?.title, line: store?.line,
      packs: list(store?.packs).map(({ productId, credits, badge, line }) => object({ productId, credits, badge, line })),
      links: links ? object({ terms: links.terms, privacy: links.privacy, help: links.help, rules: links.rules, companies: links.companies, app: links.app }) : null,
      ads: ads ? { home: !!ads.home, afterResult: !!ads.afterResult } : null,
      models: Object.values(models ?? {}).filter(one => one.shown).sort((a, b) => (a.order ?? 0) - (b.order ?? 0) || byText(a.id, b.id)).map(model)
    })
  }
}

/** Kinds of sections with a picture of their own. */
const PICTURES = ['banner', 'collection']

/** A day later than its end, so that it is over in every time zone. */
const isOver = ({ to }) => !!to && Date.parse(full(to) + 'Z') + 86400000 < Date.now()

const mostPhotos = model => model.photoField ? model.maxPhotos ?? 1 : 0

// ---- What is shown when, and to whom

/** '2027-02-07T09:00' -> '2027-02-07T09:00:00', so that times can be compared as text. */
const full = time => (time + '0000-00-00T00:00:00'.slice(time.length)).slice(0, 19)
const clock = () => { const now = new Date(); return new Date(now - now.getTimezoneOffset() * 60000).toISOString().slice(0, 16) }

function isOn (show, at, who, country) {
  const now = full(at || clock())
  const people = list(show?.who)
  return (!show?.from || now >= full(show.from)) && (!show?.to || now < full(show.to)) &&
    (!people.length || people.includes('all') || people.includes(who)) && (!show?.minApp || compareVersions(APP_VERSION, show.minApp) >= 0) && isInCountry(show, country)
}

function compareVersions (a, b) {
  const [x, y] = [a, b].map(version => String(version).split('.').map(part => /^\d+$/.test(part) ? Number(part) : 0))
  return [0, 1, 2].map(i => (x[i] ?? 0) - (y[i] ?? 0)).find(difference => difference) ?? 0
}

const COLOUR = /^#[0-9a-f]{6}$/i

export function look (files, at, country) {
  return list(files?.home?.looks).find(one => [one.background, one.accent, one.second].every(colour => COLOUR.test(colour ?? '')) &&
    isOn({ from: one.from, to: one.to, countries: one.countries, notIn: one.notIn }, at, null, country)) ?? null
}

const TYPES = ['hero', 'chips', 'row', 'grid', 'banner', 'spotlight', 'compare', 'collection', 'latest', 'credits', 'notice', 'heading']
const isKnown = section => TYPES.includes(section.type) && (section.v ?? 1) === 1

/** country: two big letters. Without it the phone does not say where it is, or is somewhere that nothing here names */
export function visible (files, at, who = 'new', country) {
  return sectionsOn(files, at, who, [], country)
}

/** Without sections where everything is off or has nothing yet, so no empty title is left. */
const sectionsOn = (files, at, who, off, country) => {
  const content = shop(files, off, { at, country })
  return list(files?.home?.sections).filter(section => isKnown(section) && isOn(section.show, at, who, country) && hasSomething(section, content, who))
}

function hasSomething ({ type, data = {} }, content, who) {
  switch (type) {
    case 'hero': case 'row': case 'grid': case 'collection': return content.pick(data.items).length > 0
    case 'spotlight': return !!content.effect(data.effect)
    case 'compare': return isSame(content.effect(data.effect)?.media)
    case 'latest': return who !== 'new'
    case 'banner': return content.leads(data.link)
    default: return true
  }
}

const isSame = media => !!(media?.same && media.before)

/** The questions the app asks its content. when: {at, country}, to leave out what is not in season. Without it everything is there. */
function shop (files, off = [], when = null) {
  const all = files?.catalog?.effects ?? {}
  const isThere = one => !when || isInSeason(one.season, when.at || clock(), when.country)
  const effect = id => typeof id === 'string' && Object.hasOwn(all, id) && !off.includes(id) && isThere(all[id]) ? { id, ...all[id] } : null
  const effects = Object.keys(all).map(effect).filter(Boolean)
  const groups = list(files?.home?.groups).filter(name => effects.some(one => one.group === name))
  const pick = ids => [...new Set(list(ids))].map(effect).filter(Boolean)
  const leads = link => {
    const cut = String(link ?? '').indexOf(':'), kind = String(link).slice(0, cut), target = String(link).slice(cut + 1)
    return { effect: () => !!effect(target), group: () => groups.includes(target), model: () => list(files?.store?.models).some(model => model.id === target), page: () => ['credits', 'account', 'library', 'write'].includes(target) }[kind]?.() ?? false
  }
  return { effect, effects, groups, pick, leads }
}

// ---- Search, the same as in the app (search.dart) and on the server (AppSearch)

const SPELLINGS = new Map(Object.entries({
  color: 'colour', colorize: 'colour', colorise: 'colour', colored: 'colour', gray: 'grey', photograph: 'photo', photos: 'photo', pics: 'picture', pictures: 'picture', videos: 'video'
}))

const wordsOf = text => String(text ?? '').toLowerCase().replace(/[^a-z0-9\u00c0-\uffff]+/g, ' ').trim().split(' ').filter(Boolean).map(word => SPELLINGS.get(word) ?? word)

export function findEffects (files, text) {
  const asked = wordsOf(text)
  if (!asked.length) return []
  const whole = [], starts = [], close = []
  for (const [id, effect] of Object.entries(files?.catalog?.effects ?? {})) {
    const title = wordsOf(effect.title)
    const words = [...title, ...wordsOf(effect.group), ...wordsOf(effect.line), ...list(effect.search).flatMap(wordsOf), effect.kind === 'video' ? 'video' : 'picture']
    const found = { id, inTitle: asked.some(word => title.some(other => other.startsWith(word))) }
    if (asked.every(word => words.includes(word))) whole.push(found)
    else if (asked.every(word => words.some(other => other.startsWith(word)))) starts.push(found)
    else if (asked.every(word => words.some(other => other.startsWith(word) || isClose(word, other)))) close.push(found)
  }
  const sorted = found => [...found.filter(one => one.inTitle), ...found.filter(one => !one.inTitle)].map(one => one.id)
  return whole.length || starts.length ? [...sorted(whole), ...sorted(starts)] : sorted(close)
}

/** One wrong, missing, extra or swapped letter in a word of at least four. */
function isClose (a, b) {
  if (a.length < 4 || Math.abs(a.length - b.length) > 1) return false
  let i = 0
  while (i < a.length && i < b.length && a[i] === b[i]) i++
  return a.slice(i + 1) === b.slice(i + 1) || a.slice(i) === b.slice(i + 1) || a.slice(i + 1) === b.slice(i) ||
    (i + 1 < a.length && i + 1 < b.length && a[i] === b[i + 1] && a[i + 1] === b[i] && a.slice(i + 2) === b.slice(i + 2))
}

// ---- Small things for drawing

const thousands = number => String(number ?? 0).replace(/(\d)(?=(\d{3})+$)/g, '$1,')
const creditsPrice = effect => effect.from ? `From ${thousands(effect.from)} credits` : `${thousands(effect.credits)} credits`
const isVideo = effect => effect.kind === 'video'
const photosOf = effect => list(effect.form).filter(piece => piece.type === 'photo')
/** What the user adds from the phone: the photos, and after them a video whose moves are copied. */
const filesOf = effect => [...photosOf(effect), ...list(effect.form).filter(piece => piece.type === 'clip' && (piece.v ?? 1) === 1)]
/** A new user has one free picture. The others have none left. */
const canUseFree = (effect, who) => who === 'new' && !!effect.free
const cardPrice = (effect, who) => canUseFree(effect, who) ? 'Free, just one' : creditsPrice(effect)

const SVG = 'http://www.w3.org/2000/svg'
const GLYPHS = {
  search: 'M17.5 11a6.5 6.5 0 1 1-13 0 6.5 6.5 0 0 1 13 0zM16 16l4.5 4.5', user: 'M15.8 8.5a3.8 3.8 0 1 1-7.6 0 3.8 3.8 0 0 1 7.6 0zM4.8 20c.8-4 3.6-6 7.2-6s6.4 2 7.2 6',
  back: 'M14.5 5.5L8 12l6.5 6.5', chevron: 'M9.5 5.5L16 12l-6.5 6.5', plus: 'M12 5v14M5 12h14',
  mute: 'M4 9.5h3.5l4.5-4v13l-4.5-4H4zM15.5 9.5l5 5M20.5 9.5l-5 5', effects: 'M11 4q1 7 8 8-7 1-8 8-1-7-8-8 7-1 8-8zM18.5 3.5v4M16.5 5.5h4',
  pen: 'M5 19l1-4L16 5l3 3L9 18z', library: 'M4 4h7v9H4zM4 16.5h7V20H4zM14 4h6v4h-6zM14 11.5h6V20h-6z'
}
const STAR = 'M9 4l1.4 3.3 3.6.8-2.6 2.4.7 3.5L9 12.2 5.9 14l.7-3.5L4 8.1l3.6-.8z'

function drawing (box, size, ...paths) {
  const svg = document.createElementNS(SVG, 'svg')
  Object.entries({ viewBox: `0 0 ${box} ${box}`, width: size, height: size, 'aria-hidden': 'true' }).forEach(([name, value]) => svg.setAttribute(name, value))
  svg.append(...paths.map(([d, name]) => {
    const path = document.createElementNS(SVG, 'path')
    path.setAttribute('d', d)
    path.setAttribute('class', name)
    return path
  }))
  return svg
}

const glyph = (name, size = 24) => drawing(24, size, [GLYPHS[name], 'p-line'])
const coin = (size = 18) => drawing(18, size, ['M17.5 9a8.5 8.5 0 1 1-17 0 8.5 8.5 0 0 1 17 0z', 'p-coin'], [STAR, 'p-star'])
const round = name => el('span', { class: 'p-round' }, glyph(name))

const LETTERS = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~'

/** The average colour of a picture stands in its BlurHash. */
export function averageColour (blur) {
  const letters = [...String(blur ?? '').slice(2, 6)].map(letter => LETTERS.indexOf(letter))
  if (letters.length < 4 || letters.includes(-1)) return '#1a1526'
  return '#' + (letters.reduce((sum, value) => sum * 83 + value, 0) & 0xffffff).toString(16).padStart(6, '0')
}

const isStill = () => matchMedia('(prefers-reduced-motion: reduce)').matches

/** Tells each thing in the phone whether it is in the middle, where clips play, or at least to be seen. */
function makeWatcher (root) {
  if (typeof IntersectionObserver === 'undefined') return () => {}
  const seen = new WeakMap()
  const tell = least => entries => entries.forEach(entry => seen.get(entry.target)?.(entry.isIntersecting && entry.intersectionRatio >= least))
  const middle = new IntersectionObserver(tell(.3), { root, rootMargin: '-22% 0px -22% 0px', threshold: .35 })
  const any = new IntersectionObserver(tell(0), { root })
  return (node, onSeen, { isAny = false } = {}) => {
    seen.set(node, onSeen)
    ;(isAny ? any : middle).observe(node)
  }
}

const imageOf = (key, focus, fit) => {
  const image = el('img', { src: mediaUrl(key), alt: '', draggable: false, decoding: 'async', class: fit === 'contain' ? 'is-whole' : null, style: { objectPosition: `50% ${focus ?? 50}%` } })
  image.addEventListener('error', () => image.remove())
  return image
}

/** A picture in its place. With a clip that plays, without sound, when it is in the middle of the phone. */
function pictureBox ({ key, over, blur, focus, clip, fit }, watch) {
  const box = el('div', { class: 'p-picture', style: { backgroundColor: averageColour(blur) } }, over && over !== key ? imageOf(over, focus, fit) : null, key ? imageOf(key, focus, fit) : null)
  if (!clip || isStill()) return box
  let video = null
  watch(box, isSeen => {
    if (!isSeen) return video?.pause()
    if (!video) {
      video = el('video', { src: mediaUrl(clip), loop: true, playsInline: true, class: fit === 'contain' ? 'is-whole' : null, style: { objectPosition: `50% ${focus ?? 50}%` } })
      video.muted = true
      video.addEventListener('error', () => video.remove())
      box.append(video)
    }
    video.play().catch(() => {}) // It was paused before it could begin
  })
  return box
}

const small = (media, clip) => ({ key: media?.poster, blur: media?.blur, focus: media?.focus, clip })
const large = (media, clip) => ({ ...small(media, clip), key: media?.large ?? media?.poster, over: media?.poster })
const before = media => ({ key: media.before, blur: media.blur, focus: media.focus })
const banner = picture => ({ key: picture?.url, blur: picture?.blur, focus: picture?.focus })

/** Half before, half after. */
function divided (media, watch, { isLarge = false, hasHandle = true } = {}) {
  return el('div', { class: 'p-divided' }, pictureBox(isLarge ? large(media) : small(media), watch), el('div', { class: 'p-half' }, pictureBox(before(media), watch)),
    el('i', { class: 'p-divider' }), hasHandle ? el('i', { class: 'p-handle', text: '‹ ›' }) : null)
}

const inset = (key, label, focus, watch) => el('div', { class: 'p-inset' }, pictureBox({ key, focus }, watch), el('span', { text: label }))
const mainButton = (label, isSmall = false) => el('span', { class: `p-button${isSmall ? ' is-small' : ''}`, text: label })

// ---- The frame of the phone

/** A phone of 390 by 844 that gets smaller with the place it has. */
function frame (label, ...children) {
  const screen = el('div', { class: 'p-screen' }, children)
  const phone = el('div', { class: 'p-phone' }, screen)
  const says = el('p', { class: 'p-says small muted' })
  const box = el('div', { class: 'p-box', role: 'region', aria: { label } }, phone, says)
  const fit = () => {
    const room = box.clientWidth || WIDTH
    const scale = Math.max(.5, Math.min(1, (room - 18) / WIDTH, (innerHeight - 150) / HEIGHT))
    phone.style.setProperty('--p-scale', scale.toFixed(3))
  }
  // A little later: a new size while the browser measures is an error for it
  new ResizeObserver(() => requestAnimationFrame(fit)).observe(box)
  return { box, screen, says }
}

/** Draws again only what has changed, so that pictures do not flash and clips go on. */
function makeKeeper () {
  let old = new Map(), next = new Map(), moved = []
  return {
    keep (name, from, make) {
      while (next.has(name)) name += ' again' // Two with the same id, while somebody still writes it
      const key = JSON.stringify(from)
      const known = old.get(name)
      const one = known?.key === key ? known : { key, node: make() }
      if (known && known !== one) moved.push([known.node.querySelector('.p-slides')?.scrollLeft, one.node])
      next.set(name, one)
      return one.node
    },
    /** When everything is in its place. A row that was made again stays as far to the side as it was. */
    done () {
      moved.forEach(([left, node]) => { if (left && node.querySelector('.p-slides')) node.querySelector('.p-slides').scrollLeft = left })
      moved = []
      old = next
      next = new Map()
    }
  }
}

/** Puts these children there and leaves alone what stands right already, because a clip stops when it is moved. */
function place (box, children) {
  const wanted = children.filter(Boolean)
  ;[...box.children].forEach(node => { if (!wanted.includes(node)) node.remove() })
  wanted.forEach((node, i) => { if (box.children[i] !== node) box.insertBefore(node, box.children[i] ?? null) })
}

const statusBar = () => el('div', { class: 'p-status' }, el('b', { text: '9:41' }), el('i'))

function paint (screen, skin) {
  screen.style.setProperty('--p-back', skin?.background ?? '#0b0714')
  screen.style.setProperty('--p-accent', skin?.accent ?? '#ffaaa0')
  screen.style.setProperty('--p-second', skin?.second ?? '#f5dc85')
}

// ---- Home

const CARDS = ['normal', 'tall', 'slim', 'wide']

function effectCard (effect, who, watch, shape = 'normal', isInGrid = false) {
  const media = effect.media ?? {}
  const kind = isVideo(effect) ? effect.seconds ? `${effect.seconds} sec` : 'Video' : 'Picture'
  return el('div', { class: `p-card is-${isInGrid ? 'grid' : shape}` },
    isSame(media) && !isVideo(effect) ? divided(media, watch, { hasHandle: false }) : pictureBox(small(media, media.loop), watch),
    el('div', { class: 'p-card-words' }, el('b', { text: effect.title }), el('span', { class: 'p-price', text: cardPrice(effect, who) })),
    el('span', { class: 'p-kind', text: `${isVideo(effect) ? '▶ ' : ''}${kind}${effect.adults ? ', 18+' : ''}` }))
}

const cards = (effects, who, watch, shape) => el('div', { class: 'p-cards p-slides' }, effects.map(effect => effectCard(effect, who, watch, shape)))

const rowTitle = (title, { line, all } = {}) => el('div', { class: 'p-row-title' }, el('div', null, el('b', { text: title ?? '' }), line ? el('span', { text: line }) : null), all ? el('em', { text: 'See all' }) : null)

function wide ({ picture, title, line, button, isLow = false, height }, watch) {
  const isUnder = !!button && button.length > 10
  return el('div', { class: 'p-wide', style: { minHeight: `${height ?? (isLow ? 170 : 210)}px` } }, pictureBox(picture, watch),
    el('div', { class: `p-wide-words${isLow || isUnder ? ' is-low' : ''}` },
      el('div', null, el('b', { text: title ?? '' }), line ? el('span', { text: line }) : null, isUnder ? mainButton(button, true) : null),
      button && !isUnder ? mainButton(button, true) : null))
}

/** The large picture at the top, with points for the others. Only the owner changes between them here. */
function hero (effects, who, watch, { light = null } = {}) {
  const box = el('div', { class: 'p-hero' })
  const draw = at => {
    const effect = effects[at], media = effect.media ?? {}, photos = photosOf(effect)
    const need = photos.length === 1 ? photos[0].hint : photos.length ? `${photos.length} photos` : null
    box.replaceChildren(...[
      pictureBox(large(media, media.loop), watch), el('div', { class: 'p-hero-shade' }), light,
      media.before ? el('div', { class: 'p-hero-before' }, inset(media.before, 'Original', 50, watch)) : null,
      el('div', { class: 'p-hero-words' }, el('b', { text: effect.title }), el('span', { text: effect.line ?? '' }),
        el('div', { class: 'p-hero-price' }, coin(), el('strong', { text: canUseFree(effect, who) ? 'Free, just one' : creditsPrice(effect) }), need ? el('span', { text: `· ${need}` }) : null),
        mainButton(['Try it', 'Add your photo'][photos.length] ?? `Add ${photos.length} photos`),
        effects.length > 1 ? el('div', { class: 'p-points' }, effects.map((other, i) => el('button', {
          type: 'button', class: i === at ? 'is-on' : null, title: other.title, aria: { label: `Show ${other.title}` }, on: { click: event => { event.stopPropagation(); draw(i) } }
        }))) : el('div', { class: 'p-no-points' }))
    ].filter(Boolean))
  }
  draw(0)
  return box
}

function drawSection (section, content, who, watch) {
  const { type, data = {} } = section
  const all = data.seeAll && content.groups.includes(data.seeAll)
  const items = content.pick(data.items)
  switch (type) {
    case 'hero': return hero(items.slice(0, 6), who, watch)
    case 'chips': return el('div', { class: 'p-chips p-slides' }, ['All', ...content.groups].map((name, i) => el('span', { class: i ? null : 'is-on', text: name })))
    case 'row': return el('div', null, rowTitle(data.title, { all }), cards(items, who, watch, CARDS.includes(data.card) ? data.card : 'normal'))
    case 'grid': return el('div', null, rowTitle(data.title, { all }), el('div', { class: 'p-grid' }, items.map(effect => effectCard(effect, who, watch, 'normal', true))))
    case 'banner': return wide({ picture: banner(data.picture), title: data.title, line: data.line, button: data.button }, watch)
    case 'spotlight': {
      const effect = content.effect(data.effect)
      return wide({ picture: large(effect.media, effect.media?.loop), title: data.title || effect.title, line: data.line ?? effect.line, button: 'Try it', height: 340 }, watch)
    }
    case 'compare': {
      const effect = content.effect(data.effect)
      return el('div', null, rowTitle(data.title || effect.title), el('div', { class: 'p-compare' }, divided(effect.media, watch, { isLarge: true }),
        el('span', { class: 'p-tag is-left', text: 'Before' }), el('span', { class: 'p-tag is-right', text: 'After' }), el('div', { class: 'p-compare-words' }, el('b', { text: effect.title }), mainButton('Try it', true))))
    }
    case 'collection': return el('div', null, wide({ picture: banner(data.picture), title: data.title, line: data.line, isLow: true }, watch), el('div', { class: 'p-gap' }), cards(items, who, watch))
    case 'latest': return el('div', null, rowTitle(data.title, { all: true }), el('div', { class: 'p-cards' }, [1, 2, 3].map(() => el('div', { class: 'p-card is-slim is-own' }, el('span', { text: 'Made by this user' })))))
    case 'credits': return el('div', { class: 'p-credits' }, coin(34), el('div', null, el('b', { text: String(data.title ?? '').replaceAll('{price}', 'your price') }), data.line ? el('span', { text: data.line }) : null), glyph('chevron', 20))
    case 'notice': return el('div', { class: `p-notice${data.tone === 'warning' ? ' is-warning' : ''}` }, el('span', { text: data.text ?? '' }), data.link && content.leads(data.link) ? glyph('chevron', 20) : null)
    case 'heading': return rowTitle(data.title, { line: data.line })
  }
}

/** The ids of all effects a section shows. */
const usedBy = ({ data = {} }) => [...list(data.items), data.effect].filter(Boolean)

export function homePhone ({ files, at, who = 'new', off = [], country = null, onSection } = {}) {
  const state = { files, at, who, off, country }
  const page = el('div', { class: 'p-page' })
  const headBack = el('div', { class: 'p-top-back' })
  const headPicture = el('div', { class: 'p-top-picture' })
  const pill = el('span')
  const top = el('div', { class: 'p-top' }, headBack, headPicture, statusBar(),
    el('div', { class: 'p-top-row' }, el('i', { class: 'p-mark', text: 'P' }), el('b', { text: 'Pixel AI' }), round('search'), el('span', { class: 'p-pill' }, coin(), pill), round('user')))
  const bar = el('div', { class: 'p-bar' }, el('div', null, [['Effects', 'effects'], ['Create', 'pen'], ['Library', 'library']].map(([label, name], i) => el('span', { class: i ? null : 'is-on' }, glyph(name, 23), label))))
  const { box, screen, says } = frame('Home on a phone', page, top, bar)
  const watch = makeWatcher(page)
  const keeper = makeKeeper()
  const end = el('div', { class: 'p-end' })
  let hasHero = false
  let marked = null, isMarkSeen = false

  const showTop = () => {
    const way = hasHero ? Math.min(1, Math.max(0, (page.scrollTop / 367 - .3) / .15)) : 1
    headBack.style.opacity = way
    headPicture.style.opacity = way * .5
    top.classList.toggle('is-over', way < .5)
  }
  page.addEventListener('scroll', showTop, { passive: true })

  const showMark = () => [...page.children].forEach(node => node.classList.toggle('is-marked', !!marked && node.dataset.id === marked))

  const goToMark = () => {
    const node = marked && [...page.children].find(one => one.dataset.id === marked)
    isMarkSeen = !!node
    if (node) page.scrollTo({ top: Math.max(0, node.offsetTop - 170), behavior: isStill() ? 'auto' : 'smooth' })
  }

  const draw = () => {
    const { files, at, who, off, country } = state
    const content = shop(files, off, { at, country }), skin = look(files, at, country)
    const sections = sectionsOn(files, at, who, off, country)
    paint(screen, skin)
    headPicture.replaceChildren(...skin?.header ? [pictureBox(banner(skin.header), watch)] : [])
    pill.textContent = content.effects.some(effect => canUseFree(effect, who)) ? '1 free' : who === 'paid' ? '705' : '0'

    const first = sections[0]?.type === 'hero' ? sections[0] : null
    hasHero = !!first
    page.classList.toggle('has-hero', hasHero)
    const firstChips = sections.find(section => section.type === 'chips')
    const nodes = sections.filter(section => section.type !== 'chips' || section === firstChips).map((section, i) => {
      const from = [section, who, usedBy(section).map(content.effect), ['chips', 'row', 'grid'].includes(section.type) ? content.groups : null, section === first ? [skin?.animation, skin?.second] : null, section.type === 'notice' ? content.leads(section.data?.link) : null]
      return keeper.keep(section.id ?? `number ${i}`, from, () => {
        const inside = section === first ? hero(content.pick(section.data.items).slice(0, 6), who, watch, { light: skin ? festivalLight(skin.animation, skin.second, watch) : null }) : drawSection(section, content, who, watch)
        return el('div', {
          class: `p-section is-${section.type}${section === first ? ' is-first' : ''}${onSection ? ' can-click' : ''}`, data: { id: section.id ?? '' }, on: { click: () => onSection?.(section.id) }
        }, inside)
      })
    })
    const ad = files?.store?.ads?.home && who !== 'paid'
      ? keeper.keep('the ad', 1, () => el('div', { class: 'p-ad' }, el('div', null, el('span', { text: 'Ad' }), el('em', { text: 'Remove ads' })), el('i')))
      : null
    const nothing = sections.length ? null : keeper.keep('nothing', 1, () => el('p', { class: 'p-nothing', text: 'Nothing to show here yet.' }))
    // The page keeps its place, also when a section above it is new
    const { scrollTop } = page
    place(page, [...nodes, nothing, ad, end])
    page.scrollTop = scrollTop
    keeper.done()
    showMark()
    showTop()
    // A new section is drawn only when enough of it is written
    if (marked && !isMarkSeen) goToMark()

    const unknown = list(files?.home?.sections).filter(section => !isKnown(section)).length
    says.textContent = 'Close to the app, not exact.' + (unknown ? ` ${plural(unknown, 'section is', 'sections are')} not shown, because the app does not know ${unknown === 1 ? 'it' : 'them'}.` : '')
  }

  box.set = next => {
    Object.assign(state, next)
    draw()
  }
  box.mark = id => {
    marked = id ?? null
    showMark()
    goToMark()
  }
  draw()
  return box
}

// ---- The page of one effect

export function effectPhone ({ files, id, who = 'new' } = {}) {
  const state = { files, id, who }
  const page = el('div', { class: 'p-page is-effect' })
  const foot = el('div', { class: 'p-foot' })
  const mute = round('mute'), pill = el('span')
  const { box, screen, says } = frame('The page of the effect on a phone', page, foot, statusBar(), el('div', { class: 'p-effect-top' }, round('back'), el('i'), mute, el('span', { class: 'p-pill' }, coin(), pill)))
  const watch = makeWatcher(page)
  const keeper = makeKeeper()
  let answers = {} // What was chosen in the form, to try the prices
  says.textContent = 'Close to the app, not exact.'

  /** The one that costs what the effect costs, otherwise the first. */
  const usual = (effect, piece) => (piece.options.find(option => option.credits === effect.credits) ?? piece.options[0]).id
  const chosen = (effect, piece) => piece.options.some(option => option.id === answers[piece.key]) ? answers[piece.key] : usual(effect, piece)
  /** The chosen option that has a price. It can have a length of its own too. */
  const priced = (effect, form) => form.filter(piece => piece.options.length).map(piece => piece.options.find(one => one.id === chosen(effect, piece)))
    .find(option => typeof option?.credits === 'number') ?? null

  const stage = effect => {
    const media = effect.media ?? {}, photos = photosOf(effect)
    const isWhole = photos.some(piece => piece.frame === 'full')
    const clip = isVideo(effect) ? media.loop ?? media.full : null
    const isDivided = isSame(media) && !isVideo(effect)
    return el('div', { class: 'p-stage' }, isDivided ? divided(media, watch, { isLarge: true }) : [
      isWhole ? el('div', { class: 'p-behind' }, pictureBox(small(media), watch)) : null, pictureBox({ ...large(media, clip), fit: isWhole ? 'contain' : 'cover' }, watch)],
    el('div', { class: 'p-stage-shade' }),
    isDivided ? [el('span', { class: 'p-tag is-left', text: 'Before' }), el('span', { class: 'p-tag is-right', text: 'After' })]
      : media.before && photos.length < 2 ? el('div', { class: 'p-stage-before' }, inset(media.before, 'Original', 50, watch)) : null)
  }

  const choose = (piece, option) => { answers = { ...answers, [piece.key]: option.id }; draw() }

  const question = (effect, piece) => {
    const { type, label, hint, options } = piece
    if (type === 'words') return el('div', { class: 'p-question' }, el('b', { text: label }), el('div', { class: 'p-words' }, hint ?? ''), el('small', { text: `0/${piece.max ?? 200}` }))
    if (type === 'switch') return el('div', { class: 'p-question p-switch' }, el('div', null, el('b', { text: label }), hint ? el('span', { text: hint }) : null), el('i'))
    const now = chosen(effect, piece)
    const pick = option => ({ type: 'button', class: option.id === now ? 'is-on' : null, aria: { pressed: String(option.id === now) }, on: { click: () => choose(piece, option) } })
    if (type === 'styles') {
      return el('div', { class: 'p-question' }, el('b', { text: label }), el('div', { class: 'p-styles p-slides' }, options.map(option =>
        el('button', pick(option), pictureBox(banner(option.picture), watch), el('span', { text: option.label })))))
    }
    const words = option => type === 'quality' && typeof option.credits === 'number' ? `${option.label}, ${option.credits}` : option.label ?? ''
    // Next to each other when all words fit, otherwise as chips over several lines. About 8 points for each letter
    const fits = options.length <= 3 && options.every(option => words(option).length * 8 <= (WIDTH - 38) / options.length - 12)
    return el('div', { class: 'p-question' }, type === 'quality' ? null : el('b', { text: label }), el('div', { class: fits ? 'p-segments' : 'p-choices' }, options.map(option => el('button', pick(option), words(option)))))
  }

  const need = photos => photos.length === 1 && photos[0].type === 'photo'
    ? el('div', { class: 'p-need' }, el('span', { text: photos[0].hint ?? photos[0].label ?? '' }), el('em', { text: 'Photo tips' }))
    : photos.length ? el('div', { class: 'p-photos' }, photos.map(piece => el('div', null, el('i', null, glyph('plus', 20)), el('span', null, el('b', { text: piece.label ?? '' }), el('em', { text: piece.optional ? 'Optional' : `Add a ${piece.type === 'clip' ? 'video' : 'photo'}` }))))) : null

  const facts = (effect, credits, seconds) => el('p', { class: 'p-facts' },
    [isVideo(effect) ? seconds ? `${seconds} sec` : 'Video' : 'Picture', isVideo(effect) && effect.sound ? `With ${effect.sound}` : null, effect.adults ? 'Adults only' : null].filter(Boolean).join('  ·  '),
    el('i', { text: '·' }), coin(17), el('strong', { text: canUseFree(effect, state.who) ? `Free, then ${thousands(credits)} credits` : `${thousands(credits)} credits` }))

  const buttonWords = (effect, form, credits) => {
    const photos = photosOf(effect), missing = photos.filter(piece => !piece.optional)
    const clips = filesOf(effect).length - photos.length
    if (clips) return missing.length ? 'Add your photo and video' : 'Add your video'
    if (missing.length) return missing.length > 1 ? `Add ${missing.length} photos` : photos.length > 1 ? 'Add the other photo' : 'Add your photo'
    const words = form.find(piece => piece.type === 'words' && !piece.optional)
    if (words) return `First write: ${words.label ?? ''}`
    if (form.some(piece => piece.type === 'switch' && piece.optional === false)) return 'Please confirm first'
    return canUseFree(effect, state.who) ? 'Create free picture' : `Create ${isVideo(effect) ? 'video' : 'picture'}, ${thousands(credits)} credits`
  }

  const draw = () => {
    const { files, id, who } = state
    const content = shop(files), effect = content.effect(id)
    paint(screen, null)
    if (!effect) {
      page.replaceChildren(el('p', { class: 'p-nothing', text: 'Write a name for this effect to see it here.' }))
      foot.replaceChildren()
      return
    }
    // What the app does not know makes it leave out the whole effect, so here it is only passed over
    const form = list(effect.form).filter(piece => piece.type !== 'photo' && (piece.v ?? 1) === 1 && ['choice', 'styles', 'words', 'switch', 'shape', 'quality'].includes(piece.type))
      .map(piece => ({ ...piece, options: list(piece.options) })).filter(piece => ['words', 'switch'].includes(piece.type) || piece.options.length)
    const option = priced(effect, form), credits = option?.credits ?? effect.credits, seconds = option?.seconds ?? effect.seconds
    screen.style.setProperty('--p-back', `color-mix(in srgb, ${averageColour(effect.media?.blur)} 10%, #0b0714)`)
    mute.hidden = !(isVideo(effect) && effect.sound)
    pill.textContent = canUseFree(effect, who) ? '1 free' : who === 'paid' ? '705' : '0'
    const more = effect.group ? [effect, ...content.effects.filter(other => other.group === effect.group && other.id !== id)].slice(0, 10) : []
    const { scrollTop } = page
    place(page, [
      keeper.keep('stage', [effect.media, effect.kind, photosOf(effect).map(piece => piece.frame)], () => stage(effect)),
      keeper.keep('words', [effect.title, effect.line, effect.form, answers, credits, seconds, effect.sound, effect.adults, effect.free, who], () => el('div', { class: 'p-effect-words' },
        el('h3', { text: effect.title }), el('p', { text: effect.line ?? '' }), facts(effect, credits, seconds), need(filesOf(effect)), form.map(piece => question(effect, piece)))),
      more.length > 1 ? keeper.keep('more', more.map(other => [other.id, other.title, other.media]), () => el('div', { class: 'p-more p-slides' }, more.map(other => el('div', { class: other.id === id ? 'is-on' : null },
        isSame(other.media) && !isVideo(other) ? divided(other.media, watch, { hasHandle: false }) : pictureBox(small(other.media), watch), el('span', { text: other.title }))))) : null])
    page.scrollTop = scrollTop
    keeper.done()
    foot.replaceChildren(mainButton(buttonWords(effect, form, credits)))
  }

  box.set = next => {
    if (next.id !== undefined && next.id !== state.id) answers = {}
    Object.assign(state, next)
    draw()
  }
  draw()
  return box
}

// ---- The light things of a festival. The same shapes and speeds as in the app

const LIGHTS = ['snow', 'confetti', 'lights', 'hearts', 'petals', 'fireworks']
const CONFETTI = ['#f57264', '#f5dc85', '#8fdcb5', '#a8c7ff', '#ffffff']

/** Numbers that look random and are the same for the same seed. */
function dice (seed) {
  let now = seed * 2654435761 >>> 0
  return () => {
    now = now + 0x6d2b79f5 >>> 0
    let x = Math.imul(now ^ now >>> 15, now | 1)
    x ^= x + Math.imul(x ^ x >>> 7, x | 61)
    return ((x ^ x >>> 14) >>> 0) / 4294967296
  }
}

function festivalLight (name, colour, watch) {
  if (!LIGHTS.includes(name)) return null
  const width = WIDTH, height = 466
  const canvas = el('canvas', { class: 'p-light', width, height, aria: { hidden: 'true' } })
  const pen = canvas.getContext('2d')
  if (!pen) return null
  const dot = (x, y, size, alpha, fill = colour) => {
    pen.globalAlpha = Math.max(0, alpha)
    pen.fillStyle = fill
    pen.beginPath()
    pen.arc(x, y, size, 0, 7)
    pen.fill()
  }
  const draw = time => {
    pen.clearRect(0, 0, width, height)
    if (name === 'fireworks') return fireworks(time)
    if (name === 'lights') {
      for (let i = 0; i < 12; i++) {
        const x = width * (i + .5) / 12, y = 112 + 10 * Math.abs(Math.sin(i * 1.3)), glow = .35 + .55 * (.5 + .5 * Math.sin(time * 1.8 + i * 1.9))
        dot(x, y, 9, glow * .25)
        dot(x, y, 3.2, glow)
      }
      return
    }
    for (let i = 0; i < 22; i++) {
      const next = dice(i * 7 + 1), speed = .05 + next() * .06, wide = next(), big = .6 + next() * .7
      const way = (time * speed + next()) % 1, fade = Math.sin(way * Math.PI)
      pen.save()
      pen.translate(width * wide + Math.sin(time * .9 + i) * 16, height * (name === 'hearts' ? 1 - way : way))
      pen.rotate(name === 'snow' ? 0 : Math.sin(time * .8 + i) * (name === 'confetti' ? 3 : .7))
      pen.scale(big, big)
      pen.globalAlpha = fade * .8
      pen.fillStyle = name === 'confetti' ? CONFETTI[i % 5] : colour
      pen.beginPath()
      if (name === 'snow') dot(0, 0, 3, .75 * fade, '#ffffff')
      else if (name === 'confetti') pen.rect(-4, -2.5, 8, 5)
      else if (name === 'petals') pen.ellipse(0, 0, 6, 3.5, 0, 0, 7)
      else {
        pen.moveTo(0, 7)
        pen.bezierCurveTo(-10, 0, -7, -8, 0, -3)
        pen.bezierCurveTo(7, -8, 10, 0, 0, 7)
      }
      if (name !== 'snow') pen.fill()
      pen.restore()
    }
  }
  const fireworks = time => {
    for (let i = 0; i < 3; i++) {
      const turn = time / 3 + i / 3, way = turn % 1, next = dice(Math.floor(turn) * 31 + i + 1)
      const x = width * (.15 + .7 * next()), y = height * (.22 + .22 * next()), far = 70 * (1 - (1 - way) ** 2)
      for (let ray = 0; ray < 14; ray++) dot(x + Math.cos(ray * Math.PI / 7) * far, y + Math.sin(ray * Math.PI / 7) * far + 24 * way * way, 2.4, (1 - way) * .9, ray % 2 ? '#ffffff' : colour)
    }
  }
  draw(4)
  if (isStill()) return canvas
  let frameId = 0, began = 0
  const step = now => {
    began ||= now
    draw(4 + (now - began) / 1000)
    frameId = requestAnimationFrame(step)
  }
  watch(canvas, isSeen => {
    cancelAnimationFrame(frameId)
    if (isSeen) frameId = requestAnimationFrame(step)
  }, { isAny: true })
  return canvas
}
