// Stands in for the drawing of the phone in the tests of the screens.
export const seen = { also: null, state: null, marked: null }

export function fromDrafts (content, { also = [] } = {}) {
  seen.also = also
  const looks = Object.values(content.campaigns ?? {}).filter(one => (one.ready || also.includes(one.id)) && one.look).map(one => ({ id: one.id, name: one.name, from: one.from, to: one.to, ...one.look }))
  return { home: { sections: content.home?.sections ?? [], looks }, catalog: { effects: Object.fromEntries(Object.values(content.effects ?? {}).map(one => [one.id, { ...one, ...(one.ready ? {} : { unready: true }) }])) }, store: {} }
}
export const fromPreview = preview => (preview.files && preview.files.home ? { home: JSON.parse(preview.files.home), catalog: { effects: {} }, store: {}, isPreview: true } : null)
export const findEffects = (files, text) => Object.keys(files.catalog.effects).filter(id => files.catalog.effects[id].title.toLowerCase().includes(text.toLowerCase()))
export const look = (files, at) => files.home.looks.find(one => one.from <= at && at < one.to) ?? null
export function homePhone (state) {
  const phone = document.createElement('div')
  phone.set = now => { seen.state = { ...seen.state, ...now } }
  phone.mark = id => { seen.marked = id }
  phone.set(state)
  return phone
}
