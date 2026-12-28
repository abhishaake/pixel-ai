// What the browser would refuse because of the rules of the server, found without a browser.
import { readFileSync, readdirSync } from 'node:fs'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const folder = new URL('../../main/resources/static/admin/', import.meta.url)
const read = name => readFileSync(new URL(name, folder), 'utf8')
const scripts = readdirSync(new URL('js/', folder)).filter(name => name.endsWith('.js'))

test('no script writes HTML or styles as text', () => {
  for (const name of scripts) assert.doesNotMatch(read('js/' + name), /innerHTML|outerHTML|insertAdjacentHTML|document\.write|setAttribute\('style'|\beval\(|new Function/, name)
})

test('the pages have no script or style of their own', () => {
  for (const name of ['index.html', 'sign-in.html']) {
    assert.doesNotMatch(read(name), /<style|\sstyle=|\son[a-z]+=|<script(?![^>]*\ssrc=)|https?:/, name)
  }
  assert.doesNotMatch(read('admin.css'), /url\(|@import/)
})

/** The rule of exactly this selector. */
const rule = selector => {
  const text = read('admin.css').replace(/\/\*[^]*?\*\//g, '')
  return [...text.matchAll(/([^{}]+)\{([^{}]*)\}/g)].filter(([, names]) => names.trim() === selector).map(([, , body]) => body).join(';')
}

test('nothing sticks out or hides that has to be seen', () => {
  assert.match(rule('.bars:not(:empty)'), /position: sticky/, '“Please sign in again” is seen also far down')
  assert.doesNotMatch(rule('.badge'), /nowrap/, 'long words must fit into a small phone')
  assert.equal(rule('.sort-row:only-child .handle'), '', 'a list inside the only row keeps its own handles')
  assert.match(rule('.sort-row:only-child > .handle'), /hidden/)
  assert.match(rule('.is-warned > .field-problem'), /--warn/)
  assert.match(read('admin.css'), /\n  \.split-button \{[^}]*inset: auto 0 0/, 'on a small phone it is a bar and lies on no button of a row')
  assert.match(rule('.dialog.is-wide .picks'), /[^-]height: /, 'the window keeps its size while somebody searches')
  assert.match(rule('.e-other > .field:first-child'), /grid-column: 1 \/ -1/, 'the chosen words are not cut off')
})

test('only signing in knows Google', () => {
  for (const name of scripts.filter(name => name !== 'sign-in.js')) assert.doesNotMatch(read('js/' + name), /accounts\.google/, name)
})

test('every class of the frame, the parts and the phone has a rule', () => {
  const rules = new Set([...read('admin.css').matchAll(/\.([a-z][\w-]*)/g)].map(match => match[1]))
  const free = ['left', 'is-plain', 'split-left', 'choices', 'screen', 'can-click', 'p-box', 'sortable-box', 'page-actions']
  for (const name of ['main', 'ui', 'phone', 'sign-in', 'effects', 'effect-form', 'effect-recipe', 'effect-test']) {
    const used = [...read(`js/${name}.js`).matchAll(/class: '([^']+)'/g)].flatMap(match => match[1].split(' '))
    assert.deepEqual([...new Set(used)].filter(one => !rules.has(one) && !free.includes(one)), [], name)
  }
})
