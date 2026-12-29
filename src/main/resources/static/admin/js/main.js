// The frame around all screens: signing in, the way from screen to screen, and what is saved.
import { api, drafts, onSignedOut, session } from './api.js'
import { ask, badge, button, el, empty, notice, showError, toast } from './ui.js'

const SCREENS = [
  { id: 'effects', title: 'Effects', file: './effects.js' }, { id: 'home', title: 'Home', file: './home.js' },
  { id: 'festivals', title: 'Festivals', file: './festivals.js' }, { id: 'prices', title: 'Prices', file: './prices.js' }, { id: 'offer', title: 'Offer', file: './offer.js' },
  { id: 'publish', title: 'Publish', file: './publish.js' }, { id: 'health', title: 'Health', file: './health.js' },
  { id: 'messages', title: 'Messages', file: './messages.js' },
  { id: 'ideas', title: 'Suggestions', file: './ideas.js' }, { id: 'notices', title: 'Notifications', file: './notices.js' }, { id: 'numbers', title: 'Numbers', file: './numbers.js' },
  { id: 'funnel', title: 'Funnel', file: './funnel.js' }, { id: 'fal', title: 'fal.ai', file: './fal.js' }, { id: 'record', title: 'Record', file: './record.js' }]

const app = document.getElementById('app')
const saved = el('span', { class: 'saved small', role: 'status' })
const bars = el('div', { class: 'bars stack' })
const place = el('main', { class: 'screen' })
const links = new Map()

// ---- Signed out: everything stays as it is, and goes on after signing in in another tab

let signedOutBar = null

onSignedOut(() => {
  signedOutBar ??= notice('warn', 'Please sign in again. Everything you wrote is still here.', button('Sign in', () => { window.open('sign-in.html?again', '_blank') }, { kind: 'main', small: true }))
  showBars()
  showSaved()
})

async function lookAgain () {
  if (!signedOutBar || document.hidden) return
  try {
    if (!(await session(true))?.signedIn) return
  } catch {
    return // No internet. It looks again the next time
  }
  if (!signedOutBar) return
  signedOutBar = null
  showBars()
  showSaved()
  toast('You are signed in again.')
}

addEventListener('focus', lookAgain)
document.addEventListener('visibilitychange', () => {
  lookAgain()
  // A phone can end a page that is out of sight without asking
  if (document.hidden && !signedOutBar) drafts.flush().catch(() => {})
})
setInterval(lookAgain, 5000)

// ---- What is saved, and what is not

const PARTS = { effects: 'Effect', models: 'Model', campaigns: 'Festival', home: 'Home', store: 'Credits page' }
const troubles = new Map() // 'effects/family-hug' -> {type, part, id, text}
let isOffline = false

function nameOf ({ part, id }) {
  const record = drafts.find(part, id)
  return ['home', 'store'].includes(part) ? PARTS[part] : `${PARTS[part] ?? part} “${record?.title || record?.name || id}”`
}

function showSaved () {
  const [text, kind] = signedOutBar && !drafts.isSaved() ? ['Not saved yet', 'warn']
    : troubles.size ? ['Not saved', 'bad'] : isOffline ? ['No connection. Trying again…', 'bad'] : drafts.isSaved() ? ['Saved', ''] : ['Saving…', '']
  if (saved.textContent !== text) saved.textContent = text
  saved.className = `saved small ${kind}`
}

function conflictBar (trouble) {
  return notice('bad', `${nameOf(trouble)}: somebody else changed this. Your last change is not saved. When you show the new one, it is lost.`,
    button('Copy my text', () => copy(JSON.stringify(drafts.find(trouble.part, trouble.id), null, 2)), { small: true }),
    button('Show the new one', async () => {
      await drafts.takeNew(trouble.part, trouble.id)
      await open(true)
    }, { kind: 'main', small: true }))
}

async function copy (text) {
  try {
    await navigator.clipboard.writeText(text)
    toast('Copied.')
  } catch {
    const box = el('textarea', { class: 'input', rows: 12, readOnly: true, value: text, aria: { label: 'My text' } })
    await ask({ title: 'Copy this text', body: box, yes: 'Done', no: 'Close' })
  }
}

let shownBars = ''

function showBars () {
  // Nobody should lose the button under the finger, so they are drawn again only when they say something else
  const says = JSON.stringify([!!signedOutBar, [...troubles.values()].map(trouble => [trouble.type, nameOf(trouble), trouble.text])])
  if (says === shownBars) return
  shownBars = says
  bars.replaceChildren(...[signedOutBar, ...[...troubles.values()].map(trouble =>
    trouble.type === 'conflict' ? conflictBar(trouble) : notice('bad', `${nameOf(trouble)} is not saved. ${trouble.text} Change it, and it is saved again.`))].filter(Boolean))
}

drafts.on(event => {
  const { type, part, id } = event
  const name = `${part}/${id}`
  if (type === 'conflict' || type === 'refused') troubles.set(name, event)
  for (const [one, trouble] of troubles) if (!drafts.isStuck(trouble.part, trouble.id)) troubles.delete(one)
  if (type === 'failed') isOffline = true
  if (['saved', 'loaded', 'refused', 'conflict'].includes(type)) isOffline = false
  showBars()
  showSaved()
})

addEventListener('beforeunload', event => {
  if (!isLeaving && !drafts.isSaved()) event.preventDefault()
})

/** Saves now, but never waits for long: without internet or a session the changes stay on this page and are sent later. */
async function saveNow (longest = 3000) {
  if (!drafts.now() || drafts.isSaved()) return true
  if (signedOutBar) return false
  let timer
  const late = new Promise(resolve => { timer = setTimeout(resolve, longest, false) })
  const isDone = await Promise.race([drafts.flush().then(() => true, () => false), late])
  clearTimeout(timer)
  return isDone
}

// ---- The way from screen to screen

let isLeaving = false
let turn = 0 // Goes up with every new address, so a slow screen never opens over a newer one
let close = null
let steps = 0
const places = new Map() // How far down each step was, for going back

function readAddress () {
  const parts = location.hash.replace(/^#\/?/, '').split('/').filter(Boolean).map(part => {
    try { return decodeURIComponent(part) } catch { return part }
  })
  const screen = SCREENS.find(one => one.id === parts[0])
  return { screen: screen ?? SCREENS[0], path: screen ? parts.slice(1) : [] }
}

function closeScreen () {
  try { close?.() } catch (error) { console.error(error) }
  close = null
}

function failed (error) {
  console.error(error)
  return el('div', { class: 'stack' }, el('h1', { text: 'This page could not be opened' }),
    notice('bad', error?.text ?? 'Something in it is missing or broken. The other pages still work.'),
    el('div', { class: 'row' }, button('Try again', async () => {
      // A file that could not be read is only asked for again by a new page
      if (error?.text || !await saveNow()) return open()
      location.reload()
    }, { kind: 'main' })))
}

/** isSame: the same screen again, with new records. It stays where it was. */
async function open (isSame = false) {
  const mine = ++turn
  const { screen, path } = readAddress()
  const top = isSame ? scrollY : places.get(history.state?.step) ?? 0
  if (!history.state?.step) history.replaceState({ step: ++steps }, '')
  const step = history.state.step
  await saveNow()
  if (mine !== turn) return
  closeScreen()
  links.forEach((link, id) => id === screen.id ? link.setAttribute('aria-current', 'page') : link.removeAttribute('aria-current'))
  links.get(screen.id)?.scrollIntoView({ block: 'nearest', inline: 'center' })
  document.title = `${screen.title} · Pixel AI`
  const root = el('div', { class: 'stack' })
  const wait = el('p', { class: 'opening muted', text: 'Opening…' })
  place.replaceChildren(root, wait)
  let ends = null
  try {
    const file = await import(screen.file)
    ends = await file.open(root, path)
  } catch (error) {
    if (mine === turn) root.replaceChildren(failed(error))
  }
  // Somebody went on already
  if (mine !== turn) return typeof ends === 'function' ? ends() : undefined
  close = typeof ends === 'function' ? ends : null
  wait.remove()
  if (!root.childElementCount) root.append(empty('There is nothing here yet.'))
  now = step
  scrollTo({ top })
  if (!isSame && steps > 1) root.querySelector('h1')?.focus({ preventScroll: true })
}

let now = 0 // The step whose place is being remembered
addEventListener('scroll', () => { if (now) places.set(now, scrollY) }, { passive: true })
addEventListener('hashchange', () => {
  now = 0
  open().catch(showError)
})

// ---- The beginning

async function signOut () {
  if (!await saveNow(8000) &&
    !await ask({ title: 'Sign out without saving?', text: 'Your last changes could not be saved. They are lost when you sign out now.', yes: 'Sign out', danger: true })) return
  if (!signedOutBar) await api.del('/session')
  isLeaving = true
  location.replace('sign-in.html')
}

function frame ({ channel, email }) {
  const isLive = channel === 'live'
  document.body.classList.toggle('is-live', isLive)
  app.replaceChildren(
    el('a', { class: 'skip', href: '#screen', text: 'To the page', on: { click: event => { event.preventDefault(); place.querySelector('h1')?.focus() } } }),
    el('header', { class: 'top' },
      el('strong', { class: 'top-name', text: 'Pixel AI' }), badge(isLive ? 'LIVE' : 'Test', isLive ? 'bad' : 'info'), saved,
      el('span', { class: 'top-who small muted', text: email === 'local' ? 'On this computer' : email ?? '' }), button('Sign out', signOut, { small: true })),
    el('nav', { class: 'nav', aria: { label: 'Pages' } }, SCREENS.map(({ id, title }) => {
      const link = el('a', { href: `#/${id}`, text: title })
      links.set(id, link)
      return link
    })),
    el('div', { class: 'body' }, bars, place))
}

async function start () {
  let who
  try {
    who = await session()
  } catch (error) {
    app.replaceChildren(el('div', { class: 'alone stack' }, el('h1', { text: 'Pixel AI' }),
      notice('bad', error.status === 404 ? 'This page is switched off on this server.' : error.text ?? 'That did not work. Please try again.'), button('Try again', start, { kind: 'main' })))
    return
  }
  if (!who?.signedIn) {
    isLeaving = true
    return location.replace('sign-in.html' + location.hash)
  }
  history.scrollRestoration = 'manual'
  steps = history.state?.step ?? 0 // After loading the page again the older steps are still there
  frame(who)
  showSaved()
  await open()
}

start()
