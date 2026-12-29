// Signing in: email and password, then the code that comes by mail.
// "?again" in the address: another tab of the page is open and waits for us.
import { api, session } from './api.js'
import { button, el, notice, textField } from './ui.js'

const root = document.getElementById('sign-in')
const isAgain = new URLSearchParams(location.search).has('again')
let isBusy = false
let email = '' // Kept when somebody has to begin again

const show = (...children) => root.replaceChildren(el('h1', { text: 'Pixel AI' }), ...children.flat().filter(Boolean))

function done () {
  if (!isAgain) return location.replace('./' + location.hash)
  show(notice('good', 'You are signed in. You can close this tab and go on in the other one.'),
    el('p', null, el('a', { href: './', text: 'Or open the page here' })))
  window.close() // Works only when the other tab has opened this one
}

/** next: what comes when the server says yes. back: where somebody is after a no. */
async function send (proof, next, back) {
  if (isBusy) return
  isBusy = true
  show(el('p', { class: 'muted', text: 'One moment…' }))
  try {
    await api.post('/session', proof)
    next()
  } catch (error) {
    if (error.status === 423) locked(error)
    else await (error.status === 410 ? start : back)(error)
  } finally {
    isBusy = false
  }
}

const problemOf = error => error ? notice('bad', error.text ?? 'That did not work. Please try again.') : null

/** A real form, so the browser can fill in what it knows and Enter works. */
function form (fields, yes, go) {
  const node = el('form', { class: 'stack', noValidate: true }, ...fields.map(field => field.node), Object.assign(button(yes, null, { kind: 'main' }), { type: 'submit' }))
  node.addEventListener('submit', event => {
    event.preventDefault()
    let isGood = true
    for (const { node, input, missing } of fields) {
      const isThere = Boolean(input.value.trim())
      node.problem(isThere ? null : missing)
      if (!isThere) isGood = false
    }
    if (isGood) go(...fields.map(field => field.input.value))
  })
  return node
}

function field (options, attributes, missing) {
  const node = textField(options)
  const input = node.querySelector('input')
  Object.assign(input, attributes)
  return { node, input, missing }
}

function askPassword (error = null) {
  const address = field({ label: 'Email', value: email }, { type: 'email', name: 'email', autocomplete: 'username' }, 'The email is missing')
  const secret = field({ label: 'Password' }, { type: 'password', name: 'password', autocomplete: 'current-password' }, 'The password is missing')
  show(el('p', { class: 'muted', text: 'Only for the people who look after the app.' }), problemOf(error), form([address, secret], 'Next', (typed, password) => {
    email = typed.trim()
    return send({ email, password }, askCode, askPassword)
  }))
  ;(email ? secret : address).input.focus()
}

function askCode (error = null) {
  const code = field({ label: 'Code', hint: 'It works for 10 minutes.' }, { inputMode: 'numeric', autocomplete: 'one-time-code' }, 'The code is missing')
  show(el('p', { class: 'muted', text: `We sent a code to ${email || 'your email'}. Only the newest mail works.` }), problemOf(error), form([code], 'Sign in', typed => send({ code: typed.trim() }, done, askCode)),
    button('Begin again', () => askPassword()))
  code.input.focus()
}

function locked (error) {
  show(problemOf(error), button('Try again', () => start(), { kind: 'main' }))
}

/** The code proves that somebody can read the log of the server, so is no stranger who came through a proxy. */
function askLocal (error = null) {
  const code = field({ label: 'Code', hint: 'It stands in the log of the server, where it says that the admin page is on.' }, {}, 'The code is missing')
  show(el('p', { class: 'muted', text: 'This is a test server on this computer. No password is needed.' }), problemOf(error),
    form([code], 'Sign in here', typed => send({ local: true, code: typed.trim() }, done, askLocal)))
}

/** error: why somebody is here again. */
async function start (error = null) {
  try {
    const now = await session(true)
    if (now?.signedIn) done()
    else if (now?.local) askLocal(error)
    else if (now?.ready === false) show(notice('warn', 'No password has been set yet. Set one on the server: tools/admin-login.sh password'), button('Try again', () => start(), { kind: 'main' }))
    else if (now?.codeSent && !error) askCode() // Opened again while somebody looked for the mail
    else askPassword(error)
  } catch (failure) {
    show(notice('bad', failure.status === 404 ? 'This page is switched off on this server.' : failure.text ?? 'That did not work. Please try again.'), button('Try again', () => start(), { kind: 'main' }))
  }
}

start()
