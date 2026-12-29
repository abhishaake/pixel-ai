// The parts every screen is built from. Contract D5. Text from the server is only ever put in as text.
import { api, drafts, mediaUrl, query } from './api.js'
import { fieldAtStart, sayProblem, sayWhat, sectionName } from './home-rules.js'
import { findEffects, fromDrafts } from './phone.js'

const SVG = 'http://www.w3.org/2000/svg'
let numbers = 0
const newName = () => `u${++numbers}`

// ---- Basics

export function el (tag, props, ...children) {
  const node = document.createElement(tag)
  for (const [name, value] of Object.entries(props ?? {})) {
    if (value === null || value === undefined) continue
    if (name === 'class') node.className = value
    else if (name === 'text') node.textContent = value
    else if (name === 'data') Object.assign(node.dataset, value)
    else if (name === 'style') setStyle(node, value)
    else if (name === 'on') Object.entries(value).forEach(([event, fn]) => node.addEventListener(event, fn))
    else if (name === 'aria') Object.entries(value).forEach(([key, what]) => what !== null && what !== undefined && node.setAttribute(`aria-${key}`, what))
    else if (name in node) node[name] = value
    else node.setAttribute(name, value)
  }
  add(node, children)
  return node
}

function setStyle (node, style) {
  for (const [name, value] of Object.entries(style)) {
    if (name.includes('-')) node.style.setProperty(name, value)
    else node.style[name] = value ?? ''
  }
}

function add (node, children) {
  for (const child of children.flat(Infinity)) {
    if (child !== null && child !== undefined && child !== false && child !== true) node.append(child)
  }
}

export function go (address) {
  location.hash = address
}

const PATHS = {
  up: 'M12 19V5M6 11l6-6 6 6', down: 'M12 5v14M6 13l6 6 6-6', drag: 'M9 6h.01M15 6h.01M9 12h.01M15 12h.01M9 18h.01M15 18h.01',
  add: 'M12 5v14M5 12h14', close: 'M6.5 6.5l11 11M17.5 6.5l-11 11', back: 'M14.5 5.5L8 12l6.5 6.5',
  copy: 'M9 9h10v11H9zM15 9V5H5v11h4', bin: 'M5 7h14M10 7V4.5h4V7M7 7l1 13h8l1-13M10.5 11v5M13.5 11v5',
  search: 'M17.5 11a6.5 6.5 0 1 1-13 0 6.5 6.5 0 0 1 13 0zM16 16l4.5 4.5', warn: 'M12 4L2.8 20h18.4zM12 10v4.5M12 17.3v.01', check: 'M5 12.5l5 5L19 7',
  play: 'M8.5 5.5l10 6.5-10 6.5z', phone: 'M8 3h8a1.5 1.5 0 0 1 1.5 1.5v15A1.5 1.5 0 0 1 16 21H8a1.5 1.5 0 0 1-1.5-1.5v-15A1.5 1.5 0 0 1 8 3zM11 18h2',
  more: 'M6 12h.01M12 12h.01M18 12h.01'
}

export function icon (name) {
  const svg = document.createElementNS(SVG, 'svg')
  const path = document.createElementNS(SVG, 'path')
  svg.setAttribute('viewBox', '0 0 24 24')
  svg.setAttribute('class', `icon icon-${name}`)
  svg.setAttribute('aria-hidden', 'true')
  path.setAttribute('d', PATHS[name] ?? PATHS.more)
  svg.append(path)
  return svg
}

/** With no label for the eye: a button with only a picture. */
function iconButton (name, label, onClick, { disabled = false, danger = false } = {}) {
  return el('button', { type: 'button', class: `icon-button${danger ? ' is-danger' : ''}`, title: label, aria: { label }, disabled, on: { click: onClick } }, icon(name))
}

export function button (label, onClick, { kind = 'plain', icon: name, small = false, disabled = false } = {}) {
  const node = el('button', { type: 'button', class: `button is-${kind}${small ? ' is-small' : ''}`, disabled }, name ? icon(name) : null, el('span', { text: label }))
  let isBusy = false
  node.addEventListener('click', async event => {
    if (isBusy) return
    let answer
    try {
      answer = onClick?.(event)
      if (!(answer instanceof Promise)) return
      isBusy = true
      node.classList.add('is-busy')
      node.setAttribute('aria-disabled', 'true')
      await answer
    } catch (error) {
      showError(error)
    } finally {
      isBusy = false
      node.classList.remove('is-busy')
      node.removeAttribute('aria-disabled')
    }
  })
  return node
}

export function pageHead (title, { back, line, actions = [] } = {}) {
  return el('header', { class: 'page-head' },
    back ? el('a', { class: 'icon-button', href: back, title: 'Back', aria: { label: 'Back' } }, icon('back')) : null,
    el('div', { class: 'fill' }, el('h1', { text: title, tabIndex: -1 }), line ? el('p', { class: 'muted', text: line }) : null),
    el('div', { class: 'row page-actions' }, actions))
}

export function card (title, ...children) {
  return el('section', { class: 'card stack' }, title === null || title === undefined ? null : el('h2', { text: title }), children)
}

export function notice (kind, text, ...actions) {
  return el('div', { class: `notice is-${kind}`, role: kind === 'bad' ? 'alert' : null },
    kind === 'info' ? null : icon(kind === 'good' ? 'check' : 'warn'), el('p', { class: 'fill', text }), actions.flat().length ? el('div', { class: 'row' }, actions) : null)
}

export function empty (text, action) {
  return el('div', { class: 'empty stack' }, el('p', { class: 'muted', text }), action)
}

export function badge (text, kind = 'quiet') {
  return el('span', { class: `badge is-${kind}`, text })
}

export function tabs (items, selected, onSelect) {
  const buttons = items.map(({ id, label, count }) => el('button', {
    type: 'button', class: 'tab', role: 'tab', aria: { selected: String(id === selected) }, tabIndex: id === selected ? 0 : -1,
    on: { click: () => choose(id) }
  }, label, count === undefined || count === null ? null : el('span', { class: 'count', text: count })))
  const choose = id => {
    items.forEach((item, i) => {
      buttons[i].setAttribute('aria-selected', String(item.id === id))
      buttons[i].tabIndex = item.id === id ? 0 : -1
    })
    onSelect(id)
  }
  return el('div', {
    class: 'tabs', role: 'tablist', on: {
      keydown: event => {
        const step = { ArrowRight: 1, ArrowLeft: -1 }[event.key], at = buttons.indexOf(document.activeElement)
        if (!step || at < 0) return
        event.preventDefault()
        const next = (at + step + items.length) % items.length
        buttons[next].focus()
        choose(items[next].id)
      }
    }
  }, buttons)
}

export function table (heads, rows) {
  const cell = (tag, value, head) => el(tag, { class: typeof value === 'number' ? 'num' : null, scope: head ? 'col' : null }, value === null || value === undefined ? '' : value instanceof Node ? value : String(value))
  return el('div', { class: 'table-box', tabIndex: 0, role: 'region', aria: { label: heads.filter(head => typeof head === 'string' && head).join(', ') || 'Table' } }, el('table', null,
    el('thead', null, el('tr', null, heads.map(head => cell('th', head, true)))),
    el('tbody', null, rows.map(row => el('tr', null, row.map(value => cell('td', value)))))))
}

export function split (left, phone) {
  const box = el('div', { class: 'split' })
  const change = el('button', { type: 'button', class: 'button is-plain split-button', aria: { pressed: 'false' } }, icon('phone'), el('span', { text: 'Show phone' }))
  change.addEventListener('click', () => {
    const shows = box.classList.toggle('shows-phone')
    change.lastChild.textContent = shows ? 'Back to editing' : 'Show phone'
    change.setAttribute('aria-pressed', String(shows))
    scrollTo({ top: 0 })
  })
  add(box, [el('div', { class: 'split-left stack' }, left), el('div', { class: 'split-phone' }, phone), change])
  return box
}

// ---- Messages and questions

export function toast (text) {
  let box = document.querySelector('.toasts')
  if (!box) document.body.append(box = el('div', { class: 'toasts', role: 'status', aria: { live: 'polite' }, popover: 'manual' }))
  // A message must stand above an open question, and only the top layer does
  try { box.hidePopover?.() } catch {}
  try { box.showPopover?.() } catch {}
  const node = el('div', { class: 'toast', text })
  box.append(node)
  setTimeout(() => node.remove(), Math.max(4000, text.length * 70))
}

export function showError (error) {
  if (!(error?.text)) console.error(error)
  toast(error?.text ?? 'That did not work. Please try again.')
}

function dialog (title, children, buttons) {
  const name = newName()
  const before = document.activeElement
  const box = el('dialog', { class: 'dialog', aria: { labelledby: name } }, el('h2', { id: name, text: title }), children, el('div', { class: 'row dialog-buttons' }, buttons))
  document.body.append(box)
  box.addEventListener('close', () => {
    box.remove()
    if (before?.isConnected) before.focus()
  })
  box.showModal()
  return box
}

/** no: null when there is nothing to decide. */
export function ask ({ title, text, yes = 'Yes', no = 'Cancel', danger = false, body }) {
  return new Promise(resolve => {
    let answer = false
    const box = dialog(title, [text ? el('p', { text }) : null, body], [
      no === null ? null : button(no, () => box.close()),
      button(yes, () => { answer = true; box.close() }, { kind: danger ? 'danger' : 'main' })])
    box.addEventListener('close', () => resolve(answer))
  })
}

export function askText ({ title, text, label, value = '', max, yes = 'Save', check }) {
  return new Promise(resolve => {
    let answer = null
    let current = value ?? ''
    const problemOf = () => !current.trim() ? 'Please write something.' : max && current.trim().length > max ? `At most ${max} letters.` : check?.(current.trim()) ?? null
    const done = () => {
      const problem = problemOf()
      field.problem(problem)
      if (problem) return field.querySelector('input').focus()
      answer = current.trim()
      box.close()
    }
    const field = textField({ label: label ?? title, value: current, max, onChange: now => { current = now ?? ''; field.problem(current.trim() ? problemOf() : null) } })
    field.addEventListener('keydown', event => { if (event.key === 'Enter') { event.preventDefault(); done() } })
    const box = dialog(title, [text ? el('p', { text }) : null, field], [button('Cancel', () => box.close()), button(yes, done, { kind: 'main' })])
    box.addEventListener('close', () => resolve(answer))
    const input = field.querySelector('input')
    input.focus()
    input.select()
  })
}

// ---- Fields

/** The frame of every field. A single control gets a real label, a group of controls gets a name. */
function frame ({ label, hint, problem, disabled }, control, set, { isGroup = false, extra } = {}) {
  const target = isGroup ? null : control.matches('input, select, textarea') ? control : control.querySelector('input, select, textarea')
  const name = newName()
  const says = el('p', { class: 'field-problem', id: `${name}p`, hidden: true })
  const line = hint ? el('p', { class: 'hint', id: `${name}h`, text: hint }) : null
  let title = null
  if (label) {
    title = target ? el('label', { class: 'label', id: `${name}l`, text: label }) : el('div', { class: 'label', id: `${name}l`, text: label })
    if (target) { target.id ||= name; title.htmlFor = target.id }
  }
  const holder = target ?? control
  if (!target) {
    if (!holder.getAttribute('role')) holder.setAttribute('role', 'group')
    if (title) holder.setAttribute('aria-labelledby', title.id)
  }
  holder.setAttribute('aria-describedby', [line?.id, says.id].filter(Boolean).join(' '))
  const box = el('div', { class: 'field' }, title || extra ? el('div', { class: 'label-row' }, title, extra) : null, control, line, says)
  let own = null
  let given = null
  let isWarning = false
  const show = () => {
    const text = own ?? given
    const isBad = !!text && !(isWarning && own === null)
    says.textContent = text ?? ''
    says.hidden = !text
    box.classList.toggle('has-problem', isBad)
    box.classList.toggle('is-warned', !!text && !isBad)
    if (target) target.setAttribute('aria-invalid', String(isBad))
  }
  box.set = set
  /** warning: nothing stops because of it, so it is not red */
  box.problem = (text, { warning = false } = {}) => { given = text || null; isWarning = warning; show() }
  /** What is wrong with what stands in the field right now, before anything is saved */
  box.half = text => { own = text || null; show() }
  if (disabled) box.querySelectorAll('input, select, textarea, button').forEach(node => { node.disabled = true })
  if (problem) box.problem(problem)
  return box
}

export function textField ({ max, rows = 1, placeholder, nullable = false, value, onChange, ...rest } = {}) {
  const input = el(rows > 1 ? 'textarea' : 'input', { class: 'input', placeholder: placeholder ?? '', autocomplete: 'off' })
  if (rows > 1) input.rows = rows
  else input.type = 'text'
  const left = max ? el('span', { class: 'left small muted' }) : null
  const count = () => {
    if (!left) return
    const room = max - input.value.length
    left.textContent = room >= 0 ? `${room} left` : `${-room} too many`
    left.classList.toggle('bad', room < 0)
  }
  const set = now => { if (input.value !== (now ?? '')) input.value = now ?? ''; count() }
  input.addEventListener('input', () => {
    count()
    onChange?.(input.value === '' && nullable ? null : input.value)
  })
  set(value)
  return frame(rest, input, set, { extra: left })
}

export function numberField ({ min, max, step = 1, unit, nullable = false, value, onChange, ...rest } = {}) {
  const input = el('input', { class: 'input is-number', type: 'text', inputMode: Number.isInteger(step) ? 'numeric' : 'decimal', autocomplete: 'off' })
  const show = now => now === null || now === undefined ? '' : String(now)
  const read = () => {
    const text = input.value.trim().replace(',', '.')
    if (!text) return nullable ? { value: null } : { problem: 'Please write a number.' }
    const number = Number(text)
    if (!Number.isFinite(number)) return { problem: 'Please write a number.' }
    if (Number.isInteger(step) && !Number.isInteger(number)) return { problem: 'Please write a whole number.' }
    if (min !== undefined && number < min) return { problem: `At least ${min}.` }
    if (max !== undefined && number > max) return { problem: `At most ${max}.` }
    return { value: number }
  }
  const move = by => {
    const now = read().value ?? min ?? 0
    input.value = show(Math.min(max ?? Infinity, Math.max(min ?? -Infinity, Number((now + by * step).toFixed(6)))))
    input.dispatchEvent(new Event('input'))
  }
  input.addEventListener('keydown', event => {
    const by = { ArrowUp: 1, ArrowDown: -1 }[event.key]
    if (by) { event.preventDefault(); move(by) }
  })
  input.addEventListener('input', () => {
    const { value: now, problem } = read()
    box.half(problem)
    if (!problem) onChange?.(now)
  })
  const set = now => {
    box.half(null)
    if (read().value !== (now ?? null) || !input.value) input.value = show(now)
  }
  const box = frame(rest, unit ? el('div', { class: 'with-unit' }, input, el('span', { class: 'muted', text: unit })) : input, set)
  input.value = show(value)
  return box
}

export function switchField ({ value, onChange, label, hint, problem, disabled } = {}) {
  const input = el('input', { type: 'checkbox', class: 'switch', role: 'switch', checked: !!value })
  input.addEventListener('change', () => onChange?.(input.checked))
  const box = frame({ label, hint, problem, disabled }, input, now => { input.checked = !!now })
  box.classList.add('is-switch')
  return box
}

const missing = value => `${value} (not there any more)`

export function choiceField ({ options, nullable = false, look = 'buttons', value, onChange, ...rest } = {}) {
  const all = () => value === null || value === undefined || value === '' || options.some(option => option.id === value) ? options : [...options, { id: value, label: missing(value) }]
  if (look === 'list') {
    const select = el('select', { class: 'input' })
    const draw = () => {
      const isEmpty = value === null || value === undefined || value === ''
      select.replaceChildren(...(nullable || isEmpty ? [el('option', { value: '', text: nullable ? 'None' : 'Please choose' })] : []),
        ...all().map(({ id, label }) => el('option', { value: id, text: label })))
      select.value = isEmpty ? '' : value
    }
    select.addEventListener('change', () => {
      if (!select.value && !nullable) return
      value = select.value || null
      onChange?.(value)
    })
    draw()
    return frame(rest, select, now => { value = now; draw() })
  }
  const group = newName()
  const holder = el('div', { class: 'choices', role: 'radiogroup' })
  const draw = () => holder.replaceChildren(...[...(nullable ? [{ id: null, label: 'None' }] : []), ...all()].map(({ id, label }) => {
    const input = el('input', { type: 'radio', name: group, checked: (value ?? null) === id, disabled: !!rest.disabled })
    input.addEventListener('change', () => { value = id; onChange?.(id) })
    return el('label', { class: 'choice' }, input, el('span', { text: label }))
  }))
  draw()
  return frame(rest, holder, now => { value = now; draw() }, { isGroup: true })
}

export function checksField ({ options, value, onChange, ...rest } = {}) {
  const holder = el('div', { class: 'choices' })
  let chosen = value ?? []
  const draw = () => {
    const all = [...options, ...chosen.filter(id => !options.some(option => option.id === id)).map(id => ({ id, label: missing(id) }))]
    holder.replaceChildren(...all.map(({ id, label }) => {
      const input = el('input', { type: 'checkbox', checked: chosen.includes(id), disabled: !!rest.disabled })
      input.addEventListener('change', () => {
        // The order of the options, not of the clicks
        chosen = input.checked ? all.map(option => option.id).filter(one => one === id || chosen.includes(one)) : chosen.filter(one => one !== id)
        onChange?.(chosen)
      })
      return el('label', { class: 'choice' }, input, el('span', { text: label }))
    }))
  }
  draw()
  return frame(rest, holder, now => { chosen = now ?? []; draw() }, { isGroup: true })
}

const COLOUR = /^#[0-9a-f]{6}$/i

function brightness (colour) {
  return [.2126, .7152, .0722].reduce((sum, weight, i) => {
    const part = parseInt(colour.slice(1 + 2 * i, 3 + 2 * i), 16) / 255
    return sum + weight * (part <= .04045 ? part / 12.92 : ((part + .055) / 1.055) ** 2.4)
  }, 0)
}

/** From 1 to 21, as in WCAG. The same numbers as in ContentCheck. */
function contrast (one, two) {
  const [a, b] = [brightness(one), brightness(two)]
  return (Math.max(a, b) + .05) / (Math.min(a, b) + .05)
}

export function colourField ({ against, value, onChange, ...rest } = {}) {
  const picker = el('input', { type: 'color', class: 'colour', aria: { label: `${rest.label ?? 'Colour'}, choose` } })
  const input = el('input', { type: 'text', class: 'input is-colour', maxLength: 7, spellcheck: false })
  const says = el('span', { class: 'small' })
  const judge = () => {
    if (!COLOUR.test(against ?? '') || !COLOUR.test(input.value)) return says.replaceChildren()
    const number = contrast(input.value, against)
    says.textContent = number >= 7 ? 'Easy to read' : number >= 3 ? 'Good for short words' : 'Hard to see'
    says.className = `small ${number >= 3 ? 'good' : 'bad'}`
  }
  const set = now => {
    input.value = now ?? ''
    if (COLOUR.test(now ?? '')) picker.value = now.toLowerCase()
    box.half(null)
    judge()
  }
  picker.addEventListener('input', () => { set(picker.value); onChange?.(picker.value) })
  input.addEventListener('input', () => {
    const isRight = COLOUR.test(input.value)
    box.half(isRight ? null : 'A colour looks like #1a0b2e.')
    judge()
    if (!isRight) return
    picker.value = input.value.toLowerCase()
    onChange?.(input.value.toLowerCase())
  })
  const box = frame(rest, el('div', { class: 'row' }, picker, input, says), set)
  box.querySelector('label')?.setAttribute('for', input.id ||= newName())
  set(value)
  return box
}

export function timeField ({ nullable = false, value, onChange, ...rest } = {}) {
  const input = el('input', { type: 'datetime-local', class: 'input is-time', step: 60 })
  const clear = nullable ? iconButton('close', `${rest.label ?? 'Time'}: take it away`, () => { set(null); onChange?.(null) }) : null
  const set = now => {
    input.value = (now ?? '').slice(0, 16)
    box.half(null)
    if (clear) clear.hidden = !now
  }
  input.addEventListener('input', () => {
    const now = input.value.slice(0, 16)
    if (!now && !nullable) return box.half('Please choose a day and a time.')
    box.half(null)
    if (clear) clear.hidden = !now
    onChange?.(now || null)
  })
  const box = frame(rest, clear ? el('div', { class: 'row is-tight' }, input, clear) : input, set)
  set(value)
  return box
}

/**
 * tidy: makes what somebody wrote into what is kept. say: how a kept word is shown.
 * split: gives several words that were written at once. isAddedOnLeave: whoever goes on without “Add” does not lose a right word
 */
export function wordsField ({ max, check, value, onChange, tidy = word => word, split = text => [text], isAddedOnLeave = false, say = word => word, placeholder = 'Write a word', ...rest } = {}) {
  let words = value ?? []
  const input = el('input', { type: 'text', class: 'input', placeholder, autocomplete: 'off', aria: { label: `${rest.label ?? 'Words'}, new word` } })
  const list = el('ul', { class: 'words' })
  const written = () => [...new Set(split(input.value).map(text => text.replaceAll(',', ' ').trim().replace(/\s+/g, ' ')).filter(Boolean).map(tidy))]
  const problemOf = word => words.includes(word) ? 'This word is there already.' : check?.(word) ?? null
  const change = now => { words = now; draw(); onChange?.(words) }
  const problemNow = () => written().map(problemOf).find(Boolean) ?? null
  const addWords = () => {
    const all = written(), right = all.filter(word => !problemOf(word)), wrong = all.filter(word => problemOf(word))
    box.half(problemNow())
    if (!right.length) return
    input.value = wrong.join(', ')
    change([...words, ...right])
  }
  const addAndStay = () => { if (written().length) { addWords(); if (!input.value) input.focus() } }
  const draw = () => {
    list.replaceChildren(...words.map((word, i) => {
      const problem = check?.(word) ?? null
      return el('li', { class: `word${problem ? ' has-problem' : ''}`, title: problem ?? '' }, problem ? icon('warn') : null, el('span', { text: say(word) }),
        iconButton('close', `Remove ${say(word)}`, () => { change(words.filter((_, at) => at !== i)); input.focus() }, { disabled: !!rest.disabled }))
    }))
    const isFull = !!max && words.length >= max
    input.disabled = plus.disabled = isFull || !!rest.disabled
    input.placeholder = isFull ? `At most ${max}` : placeholder
  }
  input.addEventListener('input', () => box.half(problemNow()))
  // Whoever goes on without “Add” would lose the word and not see it
  input.addEventListener('blur', () => {
    if (isAddedOnLeave) return addWords()
    const [word] = written()
    if (word) box.half(problemNow() ?? `“${word}” is not added yet. Press Add.`)
  })
  input.addEventListener('keydown', event => { if (event.key === 'Enter' || event.key === ',') { event.preventDefault(); addAndStay() } })
  const plus = button('Add', addAndStay, { icon: 'add' })
  const box = frame(rest, el('div', { class: 'stack is-tight' }, list, el('div', { class: 'row is-tight' }, el('div', { class: 'fill' }, input), plus)), now => { words = now ?? []; draw() })
  draw()
  return box
}

const effectsNow = () => Object.values(drafts.now()?.effects ?? {})
const titleOf = effect => effect?.title || effect?.id || 'No name'

/** All effects as pictures with a search. Answers a list of ids, or null. */
function chooseEffects ({ title, chosen = [], max = 1 }) {
  return new Promise(resolve => {
    let answer = null
    let picked = [...chosen]
    const isOne = max === 1
    const files = fromDrafts(drafts.now() ?? {}, {})
    const isFirst = effect => Number(chosen.includes(effect.id))
    const search = el('input', { type: 'search', class: 'input', placeholder: 'Search effects', aria: { label: 'Search effects' } })
    const list = el('div', { class: 'picks' })
    const count = el('p', { class: 'muted small', aria: { live: 'polite' } })
    const draw = () => {
      const found = search.value.trim() ? findEffects(files, search.value).map(id => drafts.find('effects', id)).filter(Boolean)
        : effectsNow().sort((a, b) => isFirst(b) - isFirst(a) || (a.group ?? '').localeCompare(b.group ?? '') || (a.order ?? 0) - (b.order ?? 0))
      list.replaceChildren(...found.map(effect => el('button', {
        type: 'button', class: 'pick', aria: { pressed: String(picked.includes(effect.id)) }, on: {
          click: event => {
            if (isOne) { answer = [effect.id]; return box.close() }
            if (picked.includes(effect.id)) picked = picked.filter(id => id !== effect.id)
            else if (picked.length >= max) return toast(`At most ${plural(max, 'effect')}.`)
            else picked = [...picked, effect.id]
            event.currentTarget.setAttribute('aria-pressed', String(picked.includes(effect.id)))
            say()
          }
        }
      }, effectPicture(effect), el('span', { text: titleOf(effect) }), effect.ready ? null : badge('Draft', 'quiet'))))
      if (!found.length) list.append(empty('No effect found.'))
    }
    const say = () => { count.textContent = isOne ? '' : `${plural(picked.length, 'effect')} chosen` }
    search.addEventListener('input', draw)
    const box = dialog(title, [search, list, count], [button('Cancel', () => box.close()), isOne ? null : button('Done', () => { answer = picked; box.close() }, { kind: 'main' })])
    box.classList.add('is-wide')
    box.addEventListener('close', () => resolve(answer))
    draw()
    say()
    search.focus()
  })
}

function effectLine (id) {
  const effect = drafts.find('effects', id)
  return el('div', { class: 'effect-line' }, effectPicture(effect, { small: true }), el('span', { class: 'fill', text: effect ? titleOf(effect) : missing(id) }),
    !effect ? badge('Missing', 'bad') : effect.ready ? null : badge('Draft', 'quiet'))
}

export function effectField ({ nullable = false, value, onChange, ...rest } = {}) {
  const holder = el('div', { class: 'row chosen' })
  const change = now => { value = now; draw(); onChange?.(now) }
  const draw = () => {
    holder.replaceChildren(value ? effectLine(value) : el('span', { class: 'muted', text: 'No effect chosen' }),
      button(value ? 'Change' : 'Choose', async () => {
        const answer = await chooseEffects({ title: rest.label ?? 'Choose an effect', chosen: value ? [value] : [] })
        if (answer) { change(answer[0]); holder.querySelector('button')?.focus() }
      }, { small: true, disabled: !!rest.disabled }))
    if (nullable && value) holder.append(iconButton('close', 'Take it away', () => change(null), { disabled: !!rest.disabled }))
  }
  draw()
  return frame(rest, holder, now => { value = now; draw() }, { isGroup: true })
}

export function effectsField ({ min, max, value, onChange, ...rest } = {}) {
  let ids = value ?? []
  const change = now => { ids = now; list.set(ids); draw(); onChange?.(ids) }
  const list = sortable({
    items: ids, id: id => id, name: id => titleOf(drafts.find('effects', id) ?? { id }), draw: effectLine,
    onMove: now => { ids = now; onChange?.(ids) }, onRemove: id => change(ids.filter(one => one !== id))
  })
  const count = el('span', { class: 'muted small' })
  const draw = () => {
    count.textContent = `${ids.length} of ${min ?? 0} to ${max ?? 'any'}`
    count.classList.toggle('bad', ids.length < (min ?? 0) || ids.length > (max ?? Infinity))
  }
  draw()
  const plus = button('Add effects', async () => {
    const answer = await chooseEffects({ title: rest.label ?? 'Choose effects', chosen: ids, max: max ?? 1000 })
    if (answer) change(answer)
  }, { icon: 'add', small: true })
  return frame(rest, el('div', { class: 'stack is-tight' }, list, el('div', { class: 'row' }, plus, count)), now => { ids = now ?? []; list.set(ids); draw() }, { isGroup: true })
}

export function groupField ({ nullable = false, ...rest } = {}) {
  return choiceField({ ...rest, nullable, look: 'list', options: (drafts.now()?.home?.groups ?? []).map(name => ({ id: name, label: name })) })
}

const PAGES = [{ id: 'credits', label: 'Credits' }, { id: 'library', label: 'Library' }, { id: 'write', label: 'Create (own idea)' }, { id: 'account', label: 'Account' }]

export function linkField ({ nullable = false, value, onChange, ...rest } = {}) {
  const holder = el('div', { class: 'stack is-tight' })
  let kind = value?.split(':')[0] ?? null
  const targetOf = () => value?.startsWith(`${kind}:`) ? value.slice(kind.length + 1) : null
  const change = target => { value = target ? `${kind}:${target}` : null; if (value || nullable) onChange?.(value) }
  const draw = () => {
    const options = { value: targetOf(), onChange: change, disabled: rest.disabled }
    const models = Object.values(drafts.now()?.models ?? {}).filter(model => model.shown).map(model => ({ id: model.id, label: model.name || model.id }))
    holder.replaceChildren(choiceField({
      label: 'Opens', value: kind, nullable, disabled: rest.disabled, look: 'list', onChange: now => {
        kind = now
        value = null
        if (!now && nullable) onChange?.(null)
        draw()
      },
      options: [{ id: 'effect', label: 'An effect' }, { id: 'group', label: 'A group' }, { id: 'model', label: 'Create, with one model' }, { id: 'page', label: 'A page of the app' }]
    }), ...{
      effect: () => [effectField({ ...options, label: 'Which effect' })], group: () => [groupField({ ...options, label: 'Which group' })],
      model: () => [choiceField({ ...options, label: 'Which model', look: 'list', options: models })],
      page: () => [choiceField({ ...options, label: 'Which page', look: 'list', options: PAGES })]
    }[kind]?.() ?? [])
  }
  draw()
  return frame(rest, holder, now => { value = now; kind = now?.split(':')[0] ?? null; draw() }, { isGroup: true })
}

/** A picture of a media record on which the important place can be chosen. */
export function focusPicture (name, onSaved) {
  const line = el('div', { class: 'focus-line' })
  const slider = el('input', { type: 'range', min: 0, max: 100, step: 1, class: 'focus-slider' })
  const holder = el('div', { class: 'focus-box' })
  let timer = null
  const show = focus => { line.style.top = `${focus}%`; slider.value = focus; slider.setAttribute('aria-valuetext', `${focus} percent from the top`) }
  const choose = (focus, now) => {
    show(focus)
    clearTimeout(timer)
    timer = setTimeout(async () => {
      try {
        const record = await api.post('/content/media/focus', { name, focus })
        drafts.putMedia({ [name]: record })
        onSaved?.(record)
      } catch (error) {
        showError(error)
        show(drafts.find('media', name)?.focus ?? 50)
      }
    }, now ? 0 : 600)
  }
  const record = drafts.find('media', name)
  const view = mediaView(record)
  holder.append(view, line)
  holder.addEventListener('click', event => {
    const box = holder.getBoundingClientRect()
    choose(Math.round(Math.min(100, Math.max(0, 100 * (event.clientY - box.top) / box.height))), true)
  })
  slider.addEventListener('input', () => choose(Number(slider.value), false))
  show(record?.focus ?? 50)
  return el('div', { class: 'focus stack is-tight' }, holder, el('label', { class: 'small muted' }, 'Click on the most important place, such as the eyes', slider))
}

const PICTURES = 'image/jpeg,image/png,image/webp'

/** A button that opens the files of this computer. work(file) does the rest. */
export function fileButton (label, accept, work, options = {}) {
  const input = el('input', { type: 'file', accept, hidden: true, tabIndex: -1 })
  let answer = null
  const node = button(label, () => new Promise((resolve, reject) => {
    answer = { resolve, reject }
    input.value = ''
    input.click()
  }), options)
  input.addEventListener('cancel', () => answer?.resolve())
  input.addEventListener('change', async () => {
    const file = input.files[0]
    if (!file) return answer?.resolve()
    const words = node.querySelector('span')
    words.textContent = 'Uploading…'
    try { answer?.resolve(await work(file)) } catch (error) { answer?.reject(error) } finally { words.textContent = label }
  })
  return el('span', { class: 'file-button' }, node, input)
}

export function pictureField ({ folder, nullable = false, value, onChange, ...rest } = {}) {
  const holder = el('div', { class: 'stack is-tight' })
  const change = now => { value = now; draw(); onChange?.(now) }
  const draw = () => {
    const record = value ? drafts.find('media', value) : null
    holder.replaceChildren(...[
      record ? focusPicture(value) : value ? notice('warn', missing(value)) : el('p', { class: 'muted small', text: 'No picture yet' }),
      el('div', { class: 'row' },
        fileButton(value ? 'Change picture' : 'Upload picture', PICTURES, async file => {
          const place = [folder ? slug(folder) : null, `${slug(file.name.replace(/\.[^.]*$/, '')).slice(0, 26).replace(/-$/, '')}-${Date.now().toString(36)}`].filter(Boolean).join('/')
          const saved = await api.send('POST', '/content/pictures' + query({ name: `pic/${place}` }), file)
          drafts.putMedia({ [saved.id]: saved })
          change(saved.id)
        }, { small: true, disabled: !!rest.disabled }),
        nullable && value ? button('Take it away', () => change(null), { small: true, disabled: !!rest.disabled }) : null)])
  }
  draw()
  return frame(rest, holder, now => { value = now; draw() }, { isGroup: true })
}

// ---- Parts

export function sortable ({ items, id, draw, onMove, onRemove, name }) {
  let list = [...items ?? []]
  const box = el('ul', { class: 'sortable' })
  const says = el('p', { class: 'for-ears', aria: { live: 'polite' } })
  const nameOf = item => name?.(item) ?? 'this'
  const place = (from, to, focus) => {
    if (to < 0 || to >= list.length || from === to) return
    const next = [...list], [item] = next.splice(from, 1)
    next.splice(to, 0, item)
    list = next
    show()
    if (focus) {
      const row = box.children[to]
      const wanted = row.querySelector(`:scope > .sort-tools > [data-move="${focus}"]`)
      // At the end it is the row and not the other arrow, or one more Enter would move it back
      if (wanted.disabled) row.tabIndex = -1
      ;(wanted.disabled ? row : wanted).focus()
    }
    says.textContent = `${nameOf(item)} is now number ${to + 1} of ${list.length}`
    onMove?.(list)
  }
  const show = () => box.replaceChildren(...list.map((item, i) => {
    const mover = (what, to, disabled) => {
      const node = iconButton(what, `Move ${nameOf(item)} ${what}`, () => place(i, to, what), { disabled })
      node.dataset.move = what
      return node
    }
    const handle = el('span', { class: 'handle', aria: { hidden: 'true' } }, icon('drag'))
    const row = el('li', { class: 'sort-row', data: { id: String(id?.(item) ?? i) } }, handle, el('div', { class: 'sort-body' }, draw(item)),
      el('div', { class: 'sort-tools' }, mover('up', i - 1, i === 0), mover('down', i + 1, i === list.length - 1),
        onRemove ? iconButton('bin', `Remove ${nameOf(item)}`, () => onRemove(item), { danger: true }) : null))
    if (list.length > 1) handle.addEventListener('pointerdown', event => dragging(event, row, i))
    return row
  }))

  function dragging (event, row, from) {
    if (event.button) return
    event.preventDefault()
    const handle = event.currentTarget
    const start = event.clientY + scrollY
    const boxes = [...box.children].map(node => { const { top, height } = node.getBoundingClientRect(); return { top: top + scrollY, height } })
    const own = boxes[from]
    let to = from
    let y = event.clientY
    let frameId = 0
    handle.setPointerCapture(event.pointerId)
    row.classList.add('is-dragged')
    const step = () => {
      const edge = 70
      if (y < edge) scrollBy(0, (y - edge) / 6)
      else if (y > innerHeight - edge) scrollBy(0, (y - innerHeight + edge) / 6)
      const by = y + scrollY - start, middle = own.top + own.height / 2 + by
      row.style.transform = `translateY(${by}px)`
      to = boxes.filter((other, i) => i !== from && middle > other.top + other.height / 2).length
      ;[...box.children].forEach((node, i) => {
        if (node === row) return
        const shift = i > from && i <= to ? -1 : i < from && i >= to ? 1 : 0
        node.style.transform = shift ? `translateY(${shift * (own.height + 8)}px)` : ''
      })
      frameId = requestAnimationFrame(step)
    }
    const move = e => { y = e.clientY }
    const end = e => {
      cancelAnimationFrame(frameId)
      handle.removeEventListener('pointermove', move)
      handle.removeEventListener('pointerup', end)
      handle.removeEventListener('pointercancel', end)
      row.classList.remove('is-dragged')
      ;[...box.children].forEach(node => { node.style.transform = '' })
      if (e.type === 'pointerup') place(from, to)
    }
    handle.addEventListener('pointermove', move)
    handle.addEventListener('pointerup', end)
    handle.addEventListener('pointercancel', end)
    step()
  }

  show()
  const whole = el('div', { class: 'sortable-box' }, box, says)
  whole.set = now => { list = [...now ?? []]; show() }
  return whole
}

export function effectPicture (effect, { small = false } = {}) {
  const poster = effect ? drafts.find('media', `fx/${effect.id}/poster`) : null
  const box = el('span', { class: `poster${small ? ' is-small' : ''}` })
  if (poster) box.append(el('img', { src: mediaUrl(poster.key), alt: '', loading: 'lazy', draggable: false, style: { objectPosition: `50% ${poster.focus ?? 50}%` } }))
  return box
}

export function mediaView (media, { play = false } = {}) {
  if (!media?.key) return el('div', { class: 'media is-empty', text: 'No file' })
  const style = media.width && media.height ? { aspectRatio: `${media.width} / ${media.height}` } : null
  if (!String(media.type).startsWith('video')) return el('img', { class: 'media', src: mediaUrl(media.key), alt: '', style, draggable: false })
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches
  const video = el('video', { class: 'media', src: mediaUrl(media.key), style, controls: true, loop: true, playsInline: true, preload: 'metadata' })
  // Nothing may make a noise by itself. Whoever presses play wants to hear it
  video.muted = play
  if (play && !still) video.autoplay = true
  return video
}

export function unknownBox (title, value) {
  return el('div', { class: 'unknown stack is-tight' }, el('p', { class: 'strong', text: title }),
    el('p', { class: 'small muted', text: 'The page does not know this yet. It is kept as it is.' }),
    el('details', null, el('summary', { text: 'Show' }), el('pre', { text: JSON.stringify(value, null, 2) })))
}

export function unknownFields (record, known) {
  const rest = Object.entries(record ?? {}).filter(([name, value]) => !known.includes(name) && value !== null && value !== undefined)
  return rest.length ? Object.fromEntries(rest) : null
}

export function problemsBox (problems) {
  const sorted = [...problems ?? []].sort((a, b) => Number(!!b.error) - Number(!!a.error))
  if (!sorted.length) return el('div', { hidden: true })
  return el('ul', { class: 'problems' }, sorted.map(problem => {
    const place = placeOf(problem)
    const words = `${friendly(problem.where)}: ${sayIn(problem)}`
    return el('li', { class: problem.error ? 'is-error' : 'is-warning' }, icon('warn'), el('span', { class: 'for-ears', text: problem.error ? 'Problem. ' : 'Warning. ' }),
      place && location.hash !== place.address ? el('a', { href: place.address, text: words }) : el('span', { text: words }))
  }))
}

/** What is wrong, with our names for what stands in the records. */
function sayIn ({ where = '', what }) {
  const [, kind, id] = /^(Section|Effect) ([^,]+)/.exec(where) ?? []
  const field = kind === 'Section' ? fieldAtStart(what) : null
  return field ? sayProblem(what, field, drafts.now()) : sayWhat(what, drafts.now(), kind === 'Effect' ? drafts.find('effects', id) : null)
}

/** "Effect valentine-card, step 1" becomes "Valentine Card, step 1". */
export function friendly (where = '') {
  const [first, ...rest] = where.split(', ')
  const cut = first.indexOf(' '), kind = first.slice(0, cut), id = first.slice(cut + 1)
  const part = { Effect: 'effects', Model: 'models', Festival: 'campaigns' }[kind]
  const record = part ? drafts.find(part, id) : null
  const content = drafts.now()
  const section = kind === 'Section' && [...content?.home?.sections ?? [], ...Object.values(content?.campaigns ?? {}).flatMap(one => one.sections ?? [])].find(one => one.id === id)
  const name = section?.type ? sectionName(section, content) : record?.title || record?.name
  const season = id => content?.home?.seasons?.find(one => one.id === id)?.name
  const inside = rest.map(part => part.replace(/^season (\S+)$/, (same, id) => season(id) ? `season ${season(id)}` : same).replace(/^backup$/, 'second way')
    .replace(/^form piece (\S+)$/, (same, key) => { const label = record?.form?.find(one => one.key === key)?.label; return label ? `question “${label}”` : same }))
  return [name || first, ...inside].join(', ')
}

export function problemsAt (problems, beginning) {
  return (problems ?? []).filter(({ where = '' }) => where === beginning || where.startsWith(beginning + ','))
}

export function placeOf (problem) {
  const [first, second = ''] = (problem?.where ?? '').split(', ')
  const cut = first.indexOf(' '), kind = cut < 0 ? first : first.slice(0, cut), id = first.slice(cut + 1)
  const at = (part, name, address) => ({ part, id: name, address })
  switch (kind) {
    case 'Effect': return at('effects', id, `#/effects/${id}`)
    case 'Model': return at('models', id, `#/prices/model/${id}`)
    case 'Festival': return at('campaigns', id, `#/festivals/${id}`)
    case 'Festivals': return at('campaigns', null, '#/festivals')
    case 'Section': {
      const festival = Object.values(drafts.now()?.campaigns ?? {}).find(one => one.sections?.some(section => section.id === id))
      const isHome = drafts.now()?.home?.sections?.some(section => section.id === id)
      return festival && !isHome ? at('campaigns', festival.id, `#/festivals/${festival.id}`) : at('home', id, `#/home/${id}`)
    }
    case 'Home': return at('home', 'home', second.startsWith('season ') ? '#/home/tab/seasons' : '#/home')
    case 'Group': return at('home', 'home', '#/home')
    case 'Pack': case 'Links': case 'Credits': return at('store', 'store', '#/prices')
    default: return null
  }
}

export function priceView (prices) {
  if (!prices?.length) return el('p', { class: 'muted small', text: 'The cost can be shown when the steps are complete.' })
  return table(['Choice', 'Price', 'Cost', 'Left for us'], prices.map(({ option, credits, costMicros, percent }) => [option ?? 'Normal', `${credits} credits`, usd(costMicros),
    el('span', { class: percent < 60 ? 'bad strong' : 'good strong', text: percent < 60 ? `${percent}%, too little` : `${percent}%` })]))
}

export function slug (text, taken = []) {
  const plain = String(text ?? '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/['’]/g, '').replace(/[^a-z0-9]+/g, '-')
  // The server takes at most 8 parts and 40 letters
  const base = plain.split('-').filter(Boolean).slice(0, 7).join('-').slice(0, 36).replace(/-+$/, '') || 'new'
  const used = new Set(taken)
  let name = base
  for (let i = 2; used.has(name); i++) name = `${base}-${i}`
  return name
}

// ---- Words

export function usd (micros) {
  if (micros === null || micros === undefined) return ''
  const dollars = micros / 1e6
  const digits = [2, 3, 4].find(count => Math.abs(dollars * 10 ** count - Math.round(dollars * 10 ** count)) < 1e-6) ?? 4
  return '$' + dollars.toFixed(digits)
}

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
const two = number => String(number).padStart(2, '0')

export function when (iso) {
  const time = new Date(iso)
  return !iso || isNaN(time) ? '' : `${time.getDate()} ${MONTHS[time.getMonth()]} ${time.getFullYear()}, ${two(time.getHours())}:${two(time.getMinutes())}`
}

export function ago (iso) {
  const past = (Date.now() - new Date(iso)) / 1000
  if (!iso || isNaN(past)) return ''
  if (past < 60) return 'just now'
  if (past < 3600) return `${Math.floor(past / 60)} min ago`
  if (past < 86400) return `${plural(Math.floor(past / 3600), 'hour')} ago`
  if (past < 86400 * 14) return `${plural(Math.floor(past / 86400), 'day')} ago`
  return when(iso)
}

export function seconds (count) {
  const whole = Math.max(0, Math.round(count ?? 0))
  return whole < 60 ? `${whole} s` : `${Math.floor(whole / 60)} min${whole % 60 ? ` ${whole % 60} s` : ''}`
}

export function plural (count, one, many = one + 's') {
  return `${count} ${count === 1 ? one : many}`
}
