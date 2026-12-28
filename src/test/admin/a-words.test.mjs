import { test } from 'node:test'
import assert from 'node:assert/strict'
import { ago, placeOf, plural, problemsAt, seconds, slug, unknownFields, usd, when } from '../../main/resources/static/admin/js/ui.js'

test('an id from a title', () => {
  assert.equal(slug('Valentine Card'), 'valentine-card')
  assert.equal(slug('  Mum’s Café & Bar! '), 'mums-cafe-bar')
  assert.equal(slug('Valentine Card', ['valentine-card', 'valentine-card-2']), 'valentine-card-3')
  assert.equal(slug('♥'), 'new')
  assert.equal(slug(null), 'new')
  for (const long of ['a'.repeat(80), 'one two three four five six seven eight nine ten', 'abcdefghijklmnopqrstuvwxyz-abcdefghi jklm']) {
    assert.match(slug(long, [slug(long)]), /^[a-z0-9]+(-[a-z0-9]+){0,7}$/)
    assert.ok(slug(long, [slug(long)]).length <= 40)
  }
})

test('money', () => {
  assert.equal(usd(230000), '$0.23')
  assert.equal(usd(1500000), '$1.50')
  assert.equal(usd(39000), '$0.039')
  assert.equal(usd(0), '$0.00')
  assert.equal(usd(null), '')
})

test('times', () => {
  const now = Date.now()
  assert.equal(when('2026-12-28T17:40:00'), '28 Dec 2026, 17:40')
  assert.equal(when(null), '')
  assert.equal(ago(new Date(now - 5000).toISOString()), 'just now')
  assert.equal(ago(new Date(now - 5 * 60000).toISOString()), '5 min ago')
  assert.equal(ago(new Date(now - 3600000).toISOString()), '1 hour ago')
  assert.equal(ago(new Date(now - 3 * 86400000).toISOString()), '3 days ago')
  assert.equal(seconds(74), '1 min 14 s')
  assert.equal(seconds(60), '1 min')
  assert.equal(seconds(5), '5 s')
  assert.equal(plural(1, 'effect'), '1 effect')
  assert.equal(plural(3, 'effect'), '3 effects')
  assert.equal(plural(2, 'person', 'people'), '2 people')
})

test('problems find their place', () => {
  const problems = [{ where: 'Effect hug, step 1' }, { where: 'Effect hug' }, { where: 'Effect hug-2' }, { where: 'Effect hug, step 10' }]
  assert.equal(problemsAt(problems, 'Effect hug').length, 3)
  assert.equal(problemsAt(problems, 'Effect hug, step 1').length, 1)
  assert.deepEqual(problemsAt(null, 'Home'), [])
  assert.equal(placeOf(problems[0]).address, '#/effects/hug')
  assert.deepEqual(placeOf({ where: 'Home' }), { part: 'home', id: 'home', address: '#/home' })
  assert.equal(placeOf({ where: 'Home, season christmas' }).address, '#/home/tab/seasons')
  assert.equal(placeOf({ where: 'Section row-family, title' }).address, '#/home/row-family')
  assert.equal(placeOf({ where: 'Credits page' }).address, '#/prices')
  assert.equal(placeOf({ where: 'Something new' }), null)
})

test('fields the page does not know', () => {
  assert.deepEqual(unknownFields({ a: 1, b: 2, c: null }, ['a']), { b: 2 })
  assert.equal(unknownFields({ a: 1, c: null }, ['a']), null)
  assert.equal(unknownFields(null, []), null)
})
