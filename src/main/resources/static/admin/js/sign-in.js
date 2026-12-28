// Signing in. The only page with a script of Google, and it shows nothing that is private.
// "?again" in the address: another tab of the page is open and waits for us.
import { api, session } from './api.js'
import { button, el, notice, textField } from './ui.js'

const GOOGLE = 'https://accounts.google.com/gsi/client'
const LONGEST = 9 * 60 * 1000 // After 10 minutes the server forgets the number that Google puts into its answer

const root = document.getElementById('sign-in')
const isAgain = new URLSearchParams(location.search).has('again')
let google = null // Promise of Google's script
let began = 0
let isBusy = false

const show = (...children) => root.replaceChildren(el('h1', { text: 'Pixel AI' }), ...children.flat().filter(Boolean))

function loadGoogle () {
  google ??= new Promise((resolve, reject) => {
    const script = el('script', { src: GOOGLE, async: true })
    script.addEventListener('load', () => resolve(globalThis.google.accounts.id))
    script.addEventListener('error', () => {
      google = null
      script.remove()
      reject(Object.assign(new Error('google'), { text: 'Google’s sign-in could not be loaded. Please check your internet, or turn off your ad blocker for this page.' }))
    })
    document.head.append(script)
  })
  return google
}

function done () {
  if (!isAgain) return location.replace('./' + location.hash)
  show(notice('good', 'You are signed in. You can close this tab and go on in the other one.'),
    el('p', null, el('a', { href: './', text: 'Or open the page here' })))
  window.close() // Works only when the other tab has opened this one
}

async function signIn (proof) {
  if (isBusy) return
  isBusy = true
  show(el('p', { class: 'muted', text: 'Signing in…' }))
  try {
    await api.post('/session', proof)
    done()
  } catch (error) {
    await start(error)
  } finally {
    isBusy = false
  }
}

/** The code proves that somebody can read the log of the server, so is no stranger who came through a proxy. */
function localWay () {
  let code = ''
  const field = textField({ label: 'Code', hint: 'It stands in the log of the server, where it says that the admin page is on.', onChange: text => { code = text.trim() } })
  const go = () => {
    field.problem(code ? null : 'The code is missing')
    if (code) return signIn({ local: true, code })
  }
  field.addEventListener('keydown', event => { if (event.key === 'Enter') go() })
  return [field, button('Sign in here', go, { kind: 'main' })]
}

/** error: why somebody is here again. */
async function start (error = null) {
  const problem = error ? notice('bad', error.text ?? 'That did not work. Please try again.') : null
  try {
    const now = await session(true)
    if (now?.signedIn) return done()
    began = Date.now()
    if (now?.local) {
      return show(el('p', { class: 'muted', text: 'This is a test server on this computer. No Google account is needed.' }), problem, ...localWay())
    }
    const place = el('div', { class: 'google-button' })
    show(el('p', { class: 'muted', text: 'Only for the people who look after the app.' }), problem, place)
    const id = await loadGoogle()
    id.initialize({ client_id: now.clientId, nonce: now.nonce, callback: ({ credential }) => signIn({ idToken: credential }), ux_mode: 'popup', auto_select: false })
    place.replaceChildren()
    id.renderButton(place, { type: 'standard', theme: 'outline', size: 'large', text: 'signin_with', shape: 'pill', width: 280, locale: 'en' })
  } catch (failure) {
    show(notice('bad', failure.status === 404 ? 'This page is switched off on this server.' : failure.text ?? 'That did not work. Please try again.'), button('Try again', () => start(), { kind: 'main' }))
  }
}

// A page that was left open for long needs a new number
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && !isBusy && began && Date.now() - began > LONGEST) start()
})

start()
