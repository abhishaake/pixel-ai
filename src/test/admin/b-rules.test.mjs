// The rules of Home and festivals that need no page.
import test from 'node:test'
import assert from 'node:assert/strict'
import * as rules from '../../main/resources/static/admin/js/home-rules.js'

const RULES = { sections: { row: { title: { kind: 'text', required: true }, card: { kind: 'word', required: true, words: ['normal', 'tall'] }, items: { kind: 'effects', required: true }, seeAll: { kind: 'group' } }, notice: { text: { kind: 'text', required: true }, link: { kind: 'link' } } } }
const content = () => ({
  effects: { hug: { id: 'hug', title: 'Hug', group: 'Family' }, dance: { id: 'dance', title: 'Dance', group: 'Dance' } },
  home: {
    groups: ['Family', 'Dance'], searches: [],
    sections: [{ id: 'row', type: 'row', v: 1, data: { title: 'Family', seeAll: 'Family' } }, { id: 'odd', type: 'row', v: 2, data: { seeAll: 'Family' } }]
  },
  campaigns: { easter: { id: 'easter', sections: [{ id: 'easter-notice', type: 'notice', v: 1, data: { text: 'Family', link: 'group:Family' } }] }, other: { id: 'other', sections: [] } }
})

test('ids of sections are free in Home and in every festival, and never too long', () => {
  assert.equal(rules.sectionId('grid', content()), 'grid')
  assert.equal(rules.sectionId('row', content()), 'row-2')
  assert.equal(rules.sectionId('notice', content(), 'easter'), 'easter-notice-2')
  assert.equal(rules.sectionId('beforeAfter_now-x', content(), 'a-b-c-d-e-f-g-h'), 'a-b-c-d-e-beforeafter-now')
})

test('a new section has what its kind needs', () => {
  assert.deepEqual(rules.newSection('row', 'row-2', RULES), { id: 'row-2', type: 'row', v: 1, data: { card: 'normal', items: [] }, show: null })
})

test('kinds and fields without own words get their plain name', () => {
  assert.equal(rules.kindWords('photoWall').name, 'Photo wall')
  assert.equal(rules.kindWords('constructor').name, 'Constructor')
  assert.equal(rules.fieldWords('seeMore'), 'See more')
  assert.deepEqual(rules.inOrder(['zoo', 'banner', 'hero', 'art']), ['hero', 'banner', 'art', 'zoo'])
  assert.deepEqual(rules.inOrder(['snow', 'hearts', 'none']), ['none', 'snow', 'hearts'])
})

test('a section is described without saying the same twice', () => {
  const now = content()
  const hero = { type: 'hero', v: 1, data: { items: ['hug', 'gone'] } }
  assert.equal(rules.sectionLine(hero, now), 'Hug, gone')
  assert.equal(rules.sectionName(hero, now), 'Big picture at the top')
  assert.equal(rules.sectionLine(now.home.sections[0], now), 'Row of effects')
  assert.equal(rules.sectionName(now.home.sections[0], now), 'Family (Row of effects)')
  assert.match(rules.sectionLine({ type: 'chips' }, now), /one for each group/)
})

test('the page only edits a section it knows', () => {
  assert.equal(rules.fieldsOf({ type: 'row', v: 2 }, RULES), null)
  assert.equal(rules.fieldsOf({ type: 'toString', v: 1 }, RULES), null)
  assert.ok(rules.fieldsOf({ type: 'row', v: 1 }, RULES))
})

test('problems find their field', () => {
  const { row, notice } = RULES.sections
  assert.equal(rules.fieldOfProblem('title is missing', row), 'title')
  assert.equal(rules.fieldOfProblem('there is no ready effect x', row), 'items')
  assert.equal(rules.fieldOfProblem('there is no group Pets', row), 'seeAll')
  assert.equal(rules.fieldOfProblem('the link page:x does not lead anywhere', notice), 'link')
  assert.equal(rules.fieldOfProblem('its dates are outside the festival', row), 'from')
  assert.equal(rules.fieldOfProblem('it ends before it starts', row), 'to')
  assert.equal(rules.fieldOfProblem('minApp must look like 8.0.0', row), 'minApp')
  assert.equal(rules.fieldOfProblem('the id is used twice', row), null)
  assert.equal(rules.sayProblem('items needs 2 to 12 effects', 'items'), 'Choose 2 to 12 effects')
})

test('renaming a group changes its effects and everything that leads to it', () => {
  const now = content()
  const change = (part, id, fn) => fn(part === 'home' ? now.home : now[part][id])
  rules.renameGroup(now, RULES, 'Family', 'Loved ones', change)
  assert.deepEqual(now.home.groups, ['Loved ones', 'Dance'])
  assert.equal(now.effects.hug.group, 'Loved ones')
  assert.equal(now.effects.dance.group, 'Dance')
  assert.deepEqual(now.home.sections[0].data, { title: 'Family', seeAll: 'Loved ones' })
  assert.equal(now.home.sections[1].data.seeAll, 'Family', 'a section the page does not know stays as it is')
  assert.deepEqual(now.campaigns.easter.sections[0].data, { text: 'Family', link: 'group:Loved ones' })
})

test('names of groups', () => {
  assert.equal(rules.groupProblem('Pets', ['Family']), null)
  assert.ok(rules.groupProblem(' family ', ['Family']))
  assert.equal(rules.groupProblem('family', ['Family'], 'Family'), null)
  assert.ok(rules.groupProblem('x'.repeat(25), []))
})

test('a suggested search must find an effect that phones will have', () => {
  const files = { catalog: { effects: { a: { title: 'A' }, b: { title: 'B', unready: true } } } }
  const find = (_, word) => (word === 'both' ? ['a', 'b'] : word === 'draft' ? ['b'] : [])
  assert.equal(rules.searchProblem('both', find, files), null)
  assert.ok(rules.searchProblem('draft', find, files))
  assert.ok(rules.searchProblem('nothing', find, files))
})

test('days have no time zone', () => {
  assert.equal(rules.lasts('2027-02-07T00:00', '2027-02-15T00:00'), '8 days')
  assert.equal(rules.lasts('2027-03-27T18:00', '2027-03-29T00:00'), '1 day and 6 hours', 'also over the change to summer time')
  assert.equal(rules.lasts('2027-02-07T00:00', '2027-02-07T00:00'), null)
  assert.equal(rules.addDays('2027-02-28T09:30', 1), '2027-03-01T09:30')
  assert.equal(rules.nextYear('2028-02-29T10:00'), '2029-02-28T10:00')
  assert.equal(rules.nextYear('2027-02-28T10:00'), '2028-02-28T10:00')
  assert.equal(rules.sayTime('2027-02-07T00:00'), 'Sun, 7 Feb 2027, 00:00')
  assert.equal(rules.sayDay(null), '?')
})

test('the state of a festival', () => {
  const festival = { ready: true, from: '2027-02-07T00:00', to: '2027-02-15T00:00' }
  assert.equal(rules.festivalState(festival, '2027-02-06T23:59'), 'later')
  assert.equal(rules.festivalState(festival, '2027-02-07T00:00'), 'now')
  assert.equal(rules.festivalState(festival, '2027-02-15T00:00'), 'over')
  assert.equal(rules.festivalState({ ...festival, ready: false }, '2027-02-08T00:00'), 'draft')
})

test('a copy for next year is a draft with ids of its own', () => {
  const now = content()
  const festival = {
    id: 'diwali-2026', ready: true, name: 'Diwali', from: '2026-11-08T00:00', to: '2026-11-12T00:00', updated: 'one', somethingNew: 5,
    sections: [{ id: 'diwali-2026-row', type: 'row', v: 1, data: { title: 'Lights' }, show: { from: '2026-11-09T00:00', to: null, who: ['paid'] } }, { id: 'odd-name', type: 'row', v: 1, data: {} }]
  }
  now.campaigns['diwali-2026'] = festival
  const copy = rules.copyToNextYear(festival, now)
  assert.equal(copy.id, 'diwali-2027')
  assert.equal(copy.ready, false)
  assert.equal('updated' in copy, false)
  assert.equal(copy.somethingNew, 5)
  assert.equal(copy.from, '2027-11-08T00:00')
  assert.deepEqual(copy.sections.map(section => section.id), ['diwali-2027-row', 'diwali-2027-row-2'])
  assert.deepEqual(copy.sections[0].show, { from: '2027-11-09T00:00', to: null, who: ['paid'] })
  assert.equal(festival.sections[0].id, 'diwali-2026-row', 'the old one stays')
  now.campaigns['diwali-2027'] = copy
  assert.equal(rules.copyToNextYear(festival, now).id, 'diwali-2027-2')
})

test('colours are checked with the numbers of the server', () => {
  assert.equal(Math.round(rules.contrast('#ffffff', '#000000')), 21)
  assert.deepEqual(rules.colourProblems({ background: '#2a0a1c', accent: '#ff7a9a', second: '#ffd3a8' }), { background: null, accent: null, second: null })
  const wrong = rules.colourProblems({ background: '#ffffff', accent: '#fefefe', second: 'red' })
  assert.ok(wrong.background && wrong.accent && wrong.second)
})

test('countries: their letters or their name', () => {
  const codes = ['FR', 'GB', 'US']
  assert.deepEqual(['gb', ' France ', 'united states', 'Narnia', ''].map(text => rules.countryOf(text, codes)), ['GB', 'FR', 'US', 'Narnia', ''])
  assert.deepEqual(['UK', 'U.K.', 'England', 'usa', 'The United States of America', 'Holland'].map(text => rules.countryOf(text, codes)), ['GB', 'GB', 'GB', 'US', 'US', 'Holland'], 'the server must know it')
  assert.deepEqual(['GB, FR', 'gb fr', 'United States; France', 'one two', ' '].map(text => rules.countriesIn(text, codes)), [['GB', 'FR'], ['gb', 'fr'], ['United States', 'France'], ['one two'], []])
  assert.deepEqual([' p12 ', 'P12', 'other'].map(rules.userCode), ['P12', 'P12', 'other'])
  assert.equal(rules.sayCountry('GB'), 'United Kingdom (GB)')
  for (const odd of ['QQ', 'nonsense!', '']) assert.equal(rules.sayCountry(odd), odd)
})

test('lengths and levels in our words', () => {
  const effect = { form: [{ key: 'size', label: 'Length', options: [{ id: 'long', label: 'Longer' }] }] }
  const say = what => rules.sayWhat(what, {}, effect)
  assert.equal(say('option long says 12 seconds, but the tier of the last step makes 10'), '“Longer” says 12 seconds, but the level of the last step makes 10')
  assert.equal(say('option long says 12 seconds, but the backup makes 5'), '“Longer” says 12 seconds, but the second way makes 5')
  assert.equal(say('option gone says 12 seconds, but the backup makes 5'), '“gone” says 12 seconds, but the second way makes 5')
  assert.equal(say('the effect says 6 seconds, but its first option 5'), 'the length of the video is 6 seconds, but that of the first option is 5')
  assert.equal(say('the tier 768p makes 10 seconds, but the clip has at most 5'), 'the level “768p” makes 10 seconds, but the clip has at most 5')
  assert.equal(say('a variant asks for size long, which is not in the form'), 'another level is for the answer “Longer”, which is not in the questions any more')
})

test('who is in a country', () => {
  const sees = record => ['GB', 'US', null, undefined].map(country => rules.isInCountry(record, country))
  assert.deepEqual(sees({ countries: ['GB'] }), [true, false, false, false])
  assert.deepEqual(sees({ notIn: ['GB'] }), [false, true, true, true]) // A phone that does not say it sees this one
  assert.deepEqual([sees({}), sees(null), sees({ countries: null, notIn: null })], Array(3).fill([true, true, true, true]))
  assert.deepEqual(sees({ countries: [] }), [false, false, false, false])
})

test('dates of a season', () => {
  const windows = [{ from: '2027-05-01T00:00', to: '2027-05-10T00:00' }, { from: '2027-02-28T00:00', to: '2027-03-08T00:00', countries: ['GB', 'IE'] }]
  assert.deepEqual([null, 'US', 'GB'].map(country => rules.isInSeason(windows, '2027-05-05T12:00', country)), [true, true, false])
  assert.deepEqual([null, 'US', 'GB'].map(country => rules.isInSeason(windows, '2027-03-01T12:00', country)), [false, false, true])
  assert.ok(rules.isInSeason(null, '2027-01-01T00:00') && rules.isInSeason([], '2027-01-01T00:00'))
  assert.ok(!rules.isInSeason([{ from: null, to: 'soon' }], '2027-01-01T00:00'))
  assert.deepEqual(rules.nextWindow(windows, '2027-01-01T10:00'), { from: '2028-05-01T00:00', to: '2028-05-10T00:00', countries: null })
  assert.deepEqual(rules.nextWindow([windows[1]], '2027-01-01T10:00').countries, ['GB', 'IE'])
  assert.equal(rules.nextWindow([{ from: '2028-02-20T00:00', to: '2028-02-29T00:00' }], '2028-01-01T10:00').to, '2029-03-01T00:00', 'the 28th is still in it')
  assert.deepEqual(rules.nextWindow([], '2027-01-01T10:00'), { from: '2027-01-08T00:00', to: '2027-01-22T00:00', countries: null })
})

test('all countries that something is made for', () => {
  const now = content()
  assert.deepEqual(rules.usedCountries(now), [])
  now.home.seasons = [{ id: 'a', windows: [{ countries: ['IE'] }, {}] }]
  now.home.sections[0].show = { countries: ['US'] }
  Object.assign(now.campaigns.easter, { notIn: ['GB', 'IE'] })
  assert.deepEqual(rules.usedCountries(now), ['GB', 'IE', 'US'])
  assert.deepEqual([rules.usedCountries(null), rules.usedCountries({})], [[], []])
})

test('an end is the first moment that is not in it any more', () => {
  assert.equal(rules.nextYear('2028-02-29T00:00'), '2029-02-28T00:00')
  assert.equal(rules.nextYear('2028-02-29T00:00', true), '2029-03-01T00:00', 'the 28th was still in it')
  assert.equal(rules.nextYear('2028-02-29T18:00', true), '2029-02-28T18:00')
  assert.equal(rules.nextYear('2027-02-15T00:00', true), '2028-02-15T00:00')
  const leap = { id: 'leap-2028', name: 'Leap', from: '2028-02-28T00:00', to: '2028-02-29T00:00', sections: [{ id: 'leap-2028-row', type: 'row', v: 1, data: {}, show: { from: '2028-02-28T00:00', to: '2028-02-29T00:00' } }] }
  const next = rules.copyToNextYear(leap, { ...content(), campaigns: { 'leap-2028': leap } })
  assert.deepEqual([next.from, next.to], ['2029-02-28T00:00', '2029-03-01T00:00'])
  assert.deepEqual([next.sections[0].show.from, next.sections[0].show.to], ['2029-02-28T00:00', '2029-03-01T00:00'])
  assert.equal(rules.sayLastDay('2027-02-15T00:00'), 'Sun, 14 Feb 2027')
  assert.equal(rules.nextYear('2027-03-01T00:00', true), '2028-03-01T00:00', 'the 29th is not left out')
  assert.equal(rules.sayLastDay('2027-02-15T18:00', false), rules.sayDay('2027-02-15T00:00', false))
})
