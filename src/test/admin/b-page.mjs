// A small page and a small server for the tests of the screens, so that they need no browser and no packages.
import { register } from 'node:module'

// The drawing of the phone has its own tests. Here it only says what it was given.
register('data:text/javascript,' + encodeURIComponent(`export async function resolve (name, context, next) {
  return name.endsWith('/phone.js') ? { url: ${JSON.stringify(new URL('./b-phone.mjs', import.meta.url).href)}, shortCircuit: true } : next(name, context)
}`))

// ---- the page ----

class Node {
  childNodes = []
  parentNode = null
  get children () { return this.childNodes.filter(node => node instanceof Element) }
  get firstChild () { return this.childNodes[0] ?? null }
  get lastChild () { return this.childNodes.at(-1) ?? null }
  get isConnected () { return this === document.body || Boolean(this.parentNode?.isConnected) }
  get textContent () { return this.childNodes.map(node => node.textContent).join('') }
  set textContent (text) { this.replaceChildren(...(text === '' ? [] : [String(text)])) }
  append (...nodes) {
    for (const one of nodes) {
      const node = one instanceof Node ? one : new Text(String(one))
      node.remove()
      node.parentNode = this
      this.childNodes.push(node)
    }
  }
  replaceChildren (...nodes) { [...this.childNodes].forEach(node => node.remove()); this.append(...nodes) }
  remove () {
    if (this.parentNode) this.parentNode.childNodes = this.parentNode.childNodes.filter(node => node !== this)
    this.parentNode = null
  }
}

class Text extends Node {
  constructor (text) { super(); this.text = text }
  get textContent () { return this.text }
}

class Element extends Node {
  attributes = new Map()
  listeners = new Map()
  dataset = {}
  style = { setProperty (name, value) { this[name] = value } }
  className = ''
  id = ''
  hidden = false
  disabled = false
  title = ''
  type = ''
  href = ''
  src = ''
  value = ''
  checked = false
  tabIndex = 0
  constructor (tag) { super(); this.tagName = tag }
  get classList () {
    const names = () => new Set(this.className.split(' ').filter(Boolean))
    const write = all => { this.className = [...all].join(' ') }
    return {
      contains: name => names().has(name),
      add: (...more) => write(new Set([...names(), ...more])),
      remove: (...less) => write([...names()].filter(name => !less.includes(name))),
      toggle: (name, on = !names().has(name)) => { const all = names(); on ? all.add(name) : all.delete(name); write(all); return on }
    }
  }
  setAttribute (name, value) { this.attributes.set(name, String(value)) }
  getAttribute (name) { return this.attributes.get(name) ?? null }
  removeAttribute (name) { this.attributes.delete(name) }
  addEventListener (type, fn) { this.listeners.set(type, [...(this.listeners.get(type) ?? []), fn]) }
  removeEventListener (type, fn) { this.listeners.set(type, (this.listeners.get(type) ?? []).filter(one => one !== fn)) }
  dispatchEvent ({ type, key }) {
    for (let node = this; node; node = type === 'close' ? null : node.parentNode) {
      (node.listeners?.get(type) ?? []).forEach(fn => fn({ type, key, target: this, currentTarget: node, preventDefault () {} }))
    }
  }
  click () { if (!this.disabled) this.dispatchEvent({ type: 'click' }) }
  focus () { document.activeElement = this }
  select () {}
  showModal () { this.open = true }
  close () { this.open = false; this.dispatchEvent({ type: 'close' }) }
  /** Only what ui.js and these tests ask for: a tag, classes, one data attribute, commas. Of `a > b` only b counts */
  matches (selector) {
    return selector.split(',').some(one => {
      const last = one.split('>').at(-1).trim()
      const [, name, value] = /\[data-(\w+)(?:="(.*?)")?\]/.exec(last) ?? []
      const [tag, ...names] = last.replace(/\[.*?\]|:not\(:disabled\)/g, '').split('.')
      return (!tag || tag === this.tagName) && names.every(one => this.classList.contains(one)) && !(last.includes(':not(:disabled)') && this.disabled) &&
        (!name || (name in this.dataset && (value === undefined || this.dataset[name] === value)))
    })
  }
  querySelectorAll (selector) { return this.children.flatMap(node => [...(node.matches(selector) ? [node] : []), ...node.querySelectorAll(selector)]) }
  querySelector (selector) { return this.querySelectorAll(selector)[0] ?? null }
}

globalThis.Node = Node
globalThis.location = { hash: '' }
globalThis.document = { createElement: tag => new Element(tag), createElementNS: (_, tag) => new Element(tag), activeElement: null, hidden: false, querySelector: selector => document.body.querySelector(selector) }
const watchers = new Map()
document.addEventListener = (type, fn) => watchers.set(type, [...(watchers.get(type) ?? []), fn])
document.removeEventListener = (type, fn) => watchers.set(type, (watchers.get(type) ?? []).filter(one => one !== fn))
/** Who still listens to the whole page */
export const watching = type => watchers.get(type) ?? []
globalThis.scrollTo = () => {}
document.body = new Element('body')

export function newRoot () {
  document.body.replaceChildren()
  const root = document.createElement('main')
  document.body.append(root)
  return root
}

/** Lets everything that waits for an answer go on. */
export const settle = (millis = 5) => new Promise(resolve => setTimeout(resolve, millis))

export function buttonOf (root, words) {
  const found = root.querySelectorAll('button').find(node => node.textContent === words || node.getAttribute('aria-label') === words || node.textContent.startsWith(words))
  if (!found) throw new Error(`There is no button “${words}”`)
  return found
}
export async function press (root, words) { buttonOf(root, words).click(); await settle() }

/** The field with this label */
export function fieldOf (root, label) {
  const found = root.querySelectorAll('.field').find(node => node.children[0]?.children[0]?.textContent === label)
  if (!found) throw new Error(`There is no field “${label}”`)
  return found
}
export function type (root, label, text) {
  const input = fieldOf(root, label).querySelector('input, textarea, select')
  input.value = text
  input.dispatchEvent({ type: input.tagName === 'select' ? 'change' : 'input' })
}
export async function turn (root, label, on) {
  const input = fieldOf(root, label).querySelector('input')
  input.checked = on
  input.dispatchEvent({ type: 'change' })
  await settle()
}
/** What a field says is wrong, or null */
export function problemOf (root, label) {
  const says = fieldOf(root, label).querySelectorAll('.field-problem').at(-1)
  return says.hidden ? null : says.textContent
}
export const dialogNow = () => document.body.querySelector('dialog')

// ---- the server ----

export const RULES = {
  sections: {
    hero: { items: { kind: 'effects', required: true, min: 1, max: 5 } },
    chips: {},
    row: {
      title: { kind: 'text', required: true, max: 30 }, card: { kind: 'word', required: true, words: ['wide', 'normal', 'slim', 'tall'] },
      items: { kind: 'effects', required: true, min: 2, max: 12 }, seeAll: { kind: 'group', required: false }
    },
    banner: { title: { kind: 'text', required: true, max: 40 }, picture: { kind: 'picture', required: true }, link: { kind: 'link', required: true } },
    sparkle: { glow: { kind: 'text', required: false, max: 10 } }
  },
  pieces: ['photo'], checks: ['no-face', 'one-face'], countries: ['FR', 'GB', 'IE', 'US'], who: ['all', 'new', 'paid', 'unpaid'], animations: ['confetti', 'hearts', 'none', 'snow'], pages: ['credits'], stepSettings: [], lowestPercent: 60
}

const effect = (id, title, group, order) => ({ id, ready: true, order, title, line: '', group, kind: 'video', credits: 240, search: [], form: [], updated: 'one' })
export const CONTENT = {
  effects: { 'family-hug': effect('family-hug', 'Family Hug', 'Family', 10), 'pet-dance': effect('pet-dance', 'Pet Dance', 'Dance', 20) },
  models: {
    'h3-max-turbo': {
      id: 'h3-max-turbo', ready: true, name: 'H3 Max Turbo', line: 'With sound', badge: null, provider: 'fal', endpoint: 'a/b', kind: 'video', maxWords: 1000, shown: true, order: 50, somethingNew: 5,
      shapes: [{ id: 'tall', label: 'Tall', settings: { aspect_ratio: '9:16' } }],
      tiers: [{ id: '480p', label: 'Small', costMicros: 145000, credits: 140, seconds: 5, sound: true, settings: {} }, { id: '768p', label: 'Standard', costMicros: 230000, credits: 200, seconds: 5, sound: true, settings: { resolution: '768P' } }],
      updated: 'one'
    },
    'seedvr-2': { id: 'seedvr-2', ready: false, name: 'SeedVR2', line: 'Sharpens', kind: 'image', maxWords: 1000, shown: false, order: 210, shapes: [], tiers: [{ id: '2x', label: 'Standard', costMicros: 10000, credits: null, settings: {} }], updated: 'one' }
  },
  home: {
    id: 'home', groups: ['Dance', 'Family', 'Fun'], searches: ['family'], updated: 'one',
    sections: [
      { id: 'hero', type: 'hero', v: 1, data: { items: ['family-hug'] }, show: null },
      { id: 'row-family', type: 'row', v: 1, data: { title: 'Family', card: 'normal', items: ['family-hug', 'pet-dance'], seeAll: 'Family' }, show: null },
      { id: 'later', type: 'carousel', v: 2, data: { speed: 3 }, show: null }]
  },
  campaigns: {
    'valentine-2027': {
      id: 'valentine-2027', ready: false, name: 'Valentine’s Day', from: '2027-02-07T00:00', to: '2027-02-15T00:00', after: 'hero', somethingNew: 5,
      sections: [{ id: 'valentine-2027-banner', type: 'banner', v: 1, data: { title: 'For two', picture: 'pic/two', link: 'group:Family' }, show: null }],
      look: { background: '#2a0a1c', accent: '#ff7a9a', second: '#ffd3a8', header: null, animation: 'hearts' }, updated: 'one'
    }
  },
  store: {
    id: 'store', title: 'Get credits', line: null, links: { terms: 'https://example.com/terms' }, updated: 'one',
    packs: [{ productId: 'pixel_v8_credits_285', credits: 285, usdCents: 199, badge: null, line: '1 video' }, { productId: 'pixel_v8_credits_1050', credits: 1050, usdCents: 699, badge: null, line: null }]
  },
  media: {}, packCredits: { pixel_v8_credits_285: 285 }
}

/**
 * A server with the drafts above. `problems`, `prices` and `overview` can be changed by a test.
 * `answers` holds more: {'GET /health': data, or a function of (values, body)}. A function can throw `no(…)`. `sent` lists what these got.
 */
export const server = { saved: [], removed: [], problems: [], prices: [], overview: {}, answers: {}, sent: [] }
export const no = (status, text, code) => ({ refusal: { status, text, code } })
let content = null

export function startServer () {
  content = structuredClone(CONTENT)
  Object.assign(server, { saved: [], removed: [], problems: [], prices: [], overview: {}, answers: {}, sent: [] })
}

globalThis.fetch = async (address, { method, body }) => {
  const [path, search] = address.replace('/api/v2/admin', '').split('?')
  const answer = data => ({ ok: true, status: 200, json: async () => structuredClone({ success: true, data }) })
  const name = `${method} ${path}`
  if (name in server.answers) {
    const values = Object.fromEntries(new URLSearchParams(search))
    if (method !== 'GET') server.sent.push({ name, values, body: body && JSON.parse(body) })
    try {
      const wanted = server.answers[name]
      return answer(typeof wanted === 'function' ? wanted(values, body && JSON.parse(body)) : wanted)
    } catch (error) {
      if (!error.refusal) throw error // Like a line that is broken
      const { status, text, code } = error.refusal
      return { ok: false, status, json: async () => ({ success: false, statusCode: status, displayMessage: text, data: code ? { code } : null }) }
    }
  }
  if (method === 'PUT' && path === '/content/drafts') {
    server.saved.push(JSON.parse(body))
    return answer({ updated: 'time ' + server.saved.length })
  }
  if (method === 'DELETE') {
    server.removed.push(path)
    return answer(true)
  }
  const answers = {
    '/content/drafts': content, '/content/rules': RULES, '/content/check': { problems: server.problems, prices: server.prices },
    '/content/overview': server.overview, '/content/status': { state: { offEffects: [] } }
  }
  if (path in answers) return answer(answers[path])
  return { ok: false, status: 404, json: async () => ({ success: false, displayMessage: 'Not there: ' + path }) }
}
