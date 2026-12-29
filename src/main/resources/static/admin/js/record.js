// Who changed what, the newest first.
import { api, query } from './api.js'
import { el, button, card, empty, pageHead, usd, when } from './ui.js'

const ACTIONS = {
  'save drafts': 'Saved drafts', publish: 'Published', 'go back': 'Went back', 'switch off': 'Switched off', 'switch on': 'Switched on', gift: 'Gave credits', 'message done': 'Finished a message',
  upload: 'Uploaded a file', 'copy effect': 'Copied an effect', 'remove draft': 'Removed a draft', 'approve effect': 'Approved an effect', 'sign in': 'Signed in', 'sign out': 'Signed out',
  focus: 'Moved the focus of a picture', 'remove media': 'Took a file off', 'put drafts back': 'Put the old drafts back', 'take approval back': 'Took an approval back', 'note done': 'Finished a note',
  'test effect': 'Tested an effect', 'reject test': 'Marked a test as not good', 'add test photo': 'Added a test photo', 'remove test photo': 'Removed a test photo',
  'save suggestion': 'Saved a suggestion', 'test suggestion': 'Sent a suggestion as a test', 'start suggestion': 'Started a suggestion', 'stop suggestion': 'Stopped a suggestion',
  'delete suggestion': 'Deleted a suggestion', 'switch features': 'Turned notifications or gifts on or off', 'change messages': 'Changed the texts of notifications', 'change offer': 'Changed the special offer', 'send offer messages': 'Sent messages about a lower price',
  'set admin password': 'Set a new password for this page', 'unlock admin page': 'Opened the sign-in', 'admin page locked': 'Three wrong tries locked the sign-in',
  'stop user': 'Stopped a person', 'allow user': 'Allowed a person again'
}
const PEOPLE = { key: 'A script', server: 'The server', local: 'On this computer' }

/** An action of a newer server is shown with its own words. */
export const sayAction = action => (Object.hasOwn(ACTIONS, action) ? ACTIONS[action] : String(action || '?').replace(/^./, letter => letter.toUpperCase()))
/** Times and costs as on the other pages. Everything else as it was written. */
export const sayDetail = detail => String(detail).replace(/\b\d{4}-\d\d-\d\dT[\d:.]+Z/g, time => when(time) || time).replace(/\b(\d+) micros\b/g, (_, micros) => usd(Number(micros)))
/** Old lines do not say who it was. */
export const sayWho = who => (!who ? 'Not known' : Object.hasOwn(PEOPLE, who) ? PEOPLE[who] : who)

export async function open (root) {
  const list = el('div', { class: 'stack' })
  const foot = el('div', { class: 'row b-slot' })
  let day = null
  let box = null

  function add ({ items, next }) {
    for (const item of items || []) {
      const [date, time] = when(item.at).split(', ')
      if (date !== day || !box) list.append(box = card(day = date))
      box.append(el('div', { class: 'b-log' }, el('span', { class: 'small muted' }, time || ''),
        el('div', { class: 'fill' }, el('span', { class: 'strong' }, sayAction(item.action)), ' ', el('span', { class: 'small muted' }, sayWho(item.who)), item.detail ? el('p', { class: 'small' }, sayDetail(item.detail)) : null)))
    }
    foot.replaceChildren(...(next ? [button('Show older ones', async () => add(await read(next)))] : []))
  }
  const read = async before => await api.get('/log' + query({ before })) || {}

  const first = await read(null)
  root.append(pageHead('Record', { line: 'Who changed what. Nobody can change or delete it.' }), list, foot)
  if (first.items && first.items.length) add(first)
  else list.append(empty('Nothing yet.'))
}
