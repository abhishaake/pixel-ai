// A very small stand-in for a browser, only so that the drawing code can run in Node and be asked what it drew.
// It knows nothing of sizes and styles. How a page looks has to be tried in a real browser.

class Target {
  #listeners = new Map()
  addEventListener (type, fn) { this.#listeners.set(type, [...this.#listeners.get(type) ?? [], fn]) }
  removeEventListener (type, fn) { this.#listeners.set(type, (this.#listeners.get(type) ?? []).filter(one => one !== fn)) }
  dispatchEvent (event) {
    event.target ??= this
    for (let node = this; node; node = event.bubbles && !event.isStopped ? node.parentNode : null) {
      event.currentTarget = node
      node.heard?.(event)
    }
    return !event.defaultPrevented
  }

  heard (event) { [...this.#listeners.get(event.type) ?? []].forEach(fn => fn(event)) }
}

export class Event {
  constructor (type, more = {}) { Object.assign(this, { type, bubbles: false, defaultPrevented: false }, more) }
  preventDefault () { this.defaultPrevented = true }
  stopPropagation () { this.isStopped = true }
}

class Node extends Target {
  parentNode = null
  get isConnected () { return this.parentNode ? this.parentNode.isConnected : this === document.documentElement }
  remove () {
    if (!this.parentNode) return
    this.parentNode.childNodes = this.parentNode.childNodes.filter(one => one !== this)
    this.parentNode = null
  }
}

class Text extends Node {
  constructor (text) { super(); this.textContent = String(text) }
}

const camel = name => name.replace(/-([a-z])/g, (_, letter) => letter.toUpperCase())
const REFLECTED = ['id', 'type', 'href', 'title', 'alt', 'name', 'placeholder', 'min', 'max', 'step', 'accept', 'rows', 'src', 'htmlFor', 'inputMode', 'autocomplete', 'maxLength', 'tabIndex', 'role', 'popover',
  'hidden', 'disabled', 'checked', 'readOnly', 'draggable', 'loading', 'decoding', 'scope', 'width', 'height', 'loop', 'muted', 'playsInline', 'autoplay', 'controls', 'preload', 'spellcheck', 'async']
const BOOLEAN = ['hidden', 'disabled', 'checked', 'readOnly']

class Element extends Node {
  childNodes = []
  #attributes = new Map()
  #scroll = 0
  constructor (tag) {
    super()
    this.tagName = tag
    this.localName = tag.toLowerCase()
    this.dataset = {}
    this.style = { setProperty (name, value) { this[name] = value } }
    BOOLEAN.forEach(name => { this[name] = false })
    REFLECTED.filter(name => !BOOLEAN.includes(name)).forEach(name => { this[name] = '' })
    this.value = ''
    this.className = ''
    this.scrollTop = 0
    this.scrollLeft = 0
    this.files = []
  }

  get classList () {
    const all = () => this.className.split(/\s+/).filter(Boolean)
    const put = names => { this.className = names.join(' ') }
    const list = {
      contains: name => all().includes(name), add: (...names) => put([...new Set([...all(), ...names])]), remove: (...names) => put(all().filter(name => !names.includes(name))),
      toggle: (name, on = !list.contains(name)) => { on ? list.add(name) : list.remove(name); return on }
    }
    return list
  }

  get children () { return this.childNodes.filter(one => one instanceof Element) }
  get childElementCount () { return this.children.length }
  get firstChild () { return this.childNodes[0] ?? null }
  get lastChild () { return this.childNodes.at(-1) ?? null }
  get textContent () { return this.childNodes.map(one => one.textContent).join('') }
  set textContent (text) { this.replaceChildren(...text === '' ? [] : [text]) }
  set innerHTML (text) { throw new Error('innerHTML is not allowed on this page') }
  append (...nodes) { nodes.forEach(node => this.insertBefore(node, null)) }
  insertBefore (node, other) {
    if (!(node instanceof Node)) node = new Text(node)
    node.remove()
    const at = other ? this.childNodes.indexOf(other) : -1
    this.childNodes.splice(at < 0 ? this.childNodes.length : at, 0, node)
    node.parentNode = this
    return node
  }

  replaceChildren (...nodes) {
    [...this.childNodes].forEach(one => one.remove())
    this.append(...nodes)
  }

  setAttribute (name, value) {
    if (name === 'style') throw new Error('No style attributes on this page')
    if (name === 'class') this.className = String(value)
    else this.#attributes.set(name, String(value))
  }

  removeAttribute (name) { this.#attributes.delete(name) }
  getAttribute (name) {
    if (this.#attributes.has(name)) return this.#attributes.get(name)
    const own = name.startsWith('data-') ? this.dataset[camel(name.slice(5))] : name === 'class' ? this.className : this[name]
    return own === undefined || own === '' || own === false ? null : String(own)
  }

  matches (selector) { return selector.split(',').some(one => fits(this, one.trim(), document.documentElement)) }
  querySelectorAll (selector) {
    const found = [], walk = node => node.children.forEach(one => { if (selector.split(',').some(part => fits(one, part.trim(), this))) found.push(one); walk(one) })
    walk(this)
    return found
  }

  querySelector (selector) { return this.querySelectorAll(selector)[0] ?? null }
  closest (selector) { return this.matches(selector) ? this : this.parentNode?.closest?.(selector) ?? null }
  focus () { document.activeElement = this }
  select () {}
  scrollTo ({ top }) { this.scrollTop = top }
  scrollIntoView () {}
  getBoundingClientRect () { return { top: 0, left: 0, width: 100, height: 100 } }
  getContext () { return null }
  play () { return Promise.resolve() }
  pause () {}
  showModal () { this.open = true }
  close () { this.open = false; this.dispatchEvent(new Event('close')) }
  click () {
    if (this.disabled) return
    if (this.localName === 'input' && ['checkbox', 'radio'].includes(this.type)) {
      this.checked = this.type === 'radio' || !this.checked
      this.dispatchEvent(new Event('change', { bubbles: true }))
    }
    this.dispatchEvent(new Event('click', { bubbles: true }))
    if (this.localName === 'button' && this.type === 'submit') this.closest('form')?.dispatchEvent(new Event('submit'))
  }

  /** As if somebody typed it. */
  write (text) {
    this.value = text
    this.dispatchEvent(new Event(this.localName === 'select' ? 'change' : 'input', { bubbles: true }))
  }
}

const PART = /^([\w-]+|\*)|\.([\w-]+)|#([\w-]+)|\[([\w-]+)(?:="?([^"\]]*)"?)?\]|:not\(([^)]+)\)|:(scope|disabled|checked)/y

function fitsOne (node, compound, scope) {
  for (let at = 0, next; at < compound.length; at = next) {
    PART.lastIndex = at
    const [whole, tag, name, id, attribute, value, not, state] = PART.exec(compound) ?? []
    if (!whole) throw new Error('This stand-in cannot read ' + compound)
    next = at + whole.length
    if (tag && tag !== '*' && node.localName !== tag.toLowerCase()) return false
    if (name && !node.classList.contains(name)) return false
    if (id && node.id !== id) return false
    if (attribute && (node.getAttribute(attribute) === null || value !== undefined && node.getAttribute(attribute) !== value)) return false
    if (not && fitsOne(node, not, scope)) return false
    if (state === 'scope' ? node !== scope : state && !node[state]) return false
  }
  return true
}

function fits (node, selector, scope) {
  const steps = selector.replace(/\s*>\s*/g, ' > ').split(/\s+/)
  const go = (one, at) => {
    if (!one || !(one instanceof Element) || !fitsOne(one, steps[at], scope)) return false
    if (!at) return true
    if (steps[at - 1] === '>') return go(one.parentNode, at - 2)
    for (let up = one.parentNode; up; up = up.parentNode) if (go(up, at - 1)) return true
    return false
  }
  return go(node, steps.length - 1)
}

export const page = new Target() // What the window hears
const document = new Element('#document')
document.documentElement = new Element('html')
document.head = new Element('head')
document.body = new Element('body')
document.documentElement.append(document.head, document.body)
document.hidden = false
document.activeElement = document.body
document.createElement = tag => new Element(tag)
document.createElementNS = (_, tag) => new Element(tag)
document.getElementById = id => document.documentElement.querySelector('#' + id)
document.querySelectorAll = selector => document.documentElement.querySelectorAll(selector)
document.querySelector = selector => document.documentElement.querySelector(selector)

Object.assign(globalThis, {
  document, Node, Event, ResizeObserver: class { observe () {} }, innerHeight: 900, scrollY: 0, scrollX: 0, scrollTo () {}, scrollBy () {},
  matchMedia: () => ({ matches: false }), addEventListener: page.addEventListener.bind(page), window: globalThis
})

export const all = (node, selector) => node.querySelectorAll(selector)
export const texts = (node, selector) => all(node, selector).map(one => one.textContent)
/** The button with these words. */
export const press = (node, words) => {
  const button = all(node, 'button').find(one => one.textContent.includes(words) || one.getAttribute('aria-label') === words)
  if (!button) throw new Error(`No button "${words}" in: ${node.textContent}`)
  button.click()
}
