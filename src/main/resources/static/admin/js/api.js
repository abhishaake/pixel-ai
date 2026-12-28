// Requests to the server, and the drafts all screens share. Contract D5.
// Nothing here touches the window while it loads, so that it can be tested in Node.

const BASE = '/api/v2/admin'

export class ApiError extends Error {
  constructor (status, text, code = null, data = null) {
    super(text)
    this.name = 'ApiError'
    this.status = status
    this.text = text
    this.code = code
    this.data = data
  }
}

const NO_INTERNET = 'No connection to the server. Please check your internet.'
const WORDS = { 401: 'Please sign in again.', 403: 'This is not allowed.', 404: 'This is not there any more.', 409: 'Something changed. Please look again.', 413: 'This file is too large.', 429: 'Too many tries. Please wait a little.' }

let signedOut = null // {over: Promise, go: function} while we wait for somebody to sign in again
let signedOutListener = null

export function onSignedOut (listener) {
  signedOutListener = listener
}

function waitForSignIn () {
  if (!signedOut) {
    let go
    const over = new Promise(resolve => { go = resolve })
    signedOut = { over, go }
    signedOutListener?.()
  }
  return signedOut.over
}

async function once (method, path, type, body) {
  let response, answer
  try {
    const headers = { 'X-Admin': '1' }
    if (type) headers['Content-Type'] = type
    response = await fetch(BASE + path, { method, headers, body, credentials: 'same-origin', cache: 'no-store' })
  } catch {
    throw new ApiError(0, NO_INTERNET)
  }
  try {
    answer = await response.json()
  } catch {
    answer = null
  }
  if (response.ok && answer?.success !== false) return answer?.data ?? null
  const status = response.ok ? answer.statusCode ?? 500 : response.status
  const text = answer?.displayMessage || WORDS[status] || 'That did not work. Please try again.'
  throw new ApiError(status, text, answer?.data?.code ?? null, answer?.data ?? null)
}

async function request (method, path, type, body) {
  try {
    return await once(method, path, type, body)
  } catch (error) {
    if (error.status !== 401 || path === '/session') throw error // Signing in cannot wait for itself
    await waitForSignIn()
    return once(method, path, type, body)
  }
}

const withJson = (method, path, body) =>
  body === undefined ? request(method, path) : request(method, path, 'application/json', JSON.stringify(body))

export const api = {
  get: path => request('GET', path),
  post: (path, body) => withJson('POST', path, body),
  put: (path, body) => withJson('PUT', path, body),
  del: path => request('DELETE', path),
  send: (method, path, file) => request(method, path, 'application/octet-stream', file)
}

export function query (values) {
  const parts = Object.entries(values).filter(([, value]) => value !== null && value !== undefined)
    .map(([name, value]) => `${encodeURIComponent(name)}=${encodeURIComponent(value)}`)
  return parts.length ? '?' + parts.join('&') : ''
}

export function mediaUrl (key) {
  return key ? BASE + '/content/media/file' + query({ key }) : null
}

export function fileUrl (path) {
  return BASE + path
}

let known = null

export async function session (again = false) {
  if (!known || again) known = await once('GET', '/session')
  if (known?.signedIn && signedOut) {
    const { go } = signedOut
    signedOut = null
    go()
  }
  return known
}

export function newId () {
  if (globalThis.crypto.randomUUID) return crypto.randomUUID()
  const bytes = [...crypto.getRandomValues(new Uint8Array(16))] // randomUUID is missing on http
  bytes[6] = bytes[6] & 15 | 64
  bytes[8] = bytes[8] & 63 | 128
  const hex = bytes.map(byte => byte.toString(16).padStart(2, '0')).join('')
  return hex.replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5')
}

// ---- Drafts

const LISTS = ['effects', 'models', 'campaigns']
const EMPTY = { home: () => ({ groups: [], searches: [], sections: [] }), store: () => ({ packs: [] }) }
const WAIT = 1000
const NOT_OURS = ['id', 'updated', 'testedRecipe', 'testedAt'] // Written by the server itself

/** A record as one text, without what the server adds or leaves out: nothing, and seconds that are 0. */
function plain (value) {
  const tidy = one => {
    if (typeof one === 'string') return one.replace(/(T\d\d:\d\d):00(\.0+)?$/, '$1')
    if (Array.isArray(one)) return one.map(tidy)
    if (!one || typeof one !== 'object') return one || null
    return Object.fromEntries(Object.keys(one).sort().map(key => [key, tidy(one[key])])
      .filter(([, inside]) => inside !== null && (typeof inside !== 'object' || Object.keys(inside).length)))
  }
  return JSON.stringify(tidy(Object.fromEntries(Object.entries(value).filter(([key]) => !NOT_OURS.includes(key)))))
}

/** The server may have done it all the same: the answer got lost on its way. */
const isUnsure = error => !error.status || error.status >= 500

/** For tests: the drafts of one page, with an own way to wait. */
export function makeDrafts ({ wait = WAIT, retry = 2000 } = {}) {
  let content = null
  let timer = null
  let tries = 0
  let lane = Promise.resolve() // One request at a time, so an older answer never lands on a newer one
  const waiting = new Set() // 'effects/family-hug': changed and not sent yet
  const sending = new Set()
  const stuck = new Map() // Refused or changed by somebody else. Sent again only after a new change or a new load
  const unsure = new Map() // What was sent without an answer. The server may have it
  const stamps = new Map() // Goes up when a record is replaced from outside, so an answer that is on its way does not touch it
  const listeners = new Set()

  const isList = part => LISTS.includes(part) || part === 'media'
  const nameOf = (part, id) => isList(part) ? `${part}/${id}` : part
  const parse = name => {
    const cut = name.indexOf('/')
    return cut < 0 ? { part: name, id: name } : { part: name.slice(0, cut), id: name.slice(cut + 1) }
  }
  const read = (part, id) => (isList(part) ? content?.[part]?.[id] : content?.[part]) ?? null
  const write = (part, id, record) => {
    if (!isList(part)) content[part] = record
    else if (record === null) delete content[part][id]
    else content[part][id] = record
  }
  const touch = name => stamps.set(name, (stamps.get(name) ?? 0) + 1)
  const emit = event => [...listeners].forEach(listener => {
    try { listener(event) } catch (error) { console.error(error) }
  })
  const inLane = work => {
    const result = lane.then(work)
    lane = result.catch(() => {})
    return result
  }
  const later = time => {
    clearTimeout(timer)
    timer = setTimeout(() => { timer = null; inLane(save).catch(() => {}) }, time)
  }

  const send = names => {
    const body = {}
    for (const name of names) {
      const { part, id } = parse(name)
      if (isList(part)) (body[part] ??= []).push(read(part, id))
      else body[part] = read(part)
    }
    return api.put('/content/drafts', body)
  }

  const remember = (name, record) => unsure.set(name, [...unsure.get(name) ?? [], plain(record)].slice(-20))

  /** After a refusal: the record of the server, when it is only our own try whose answer got lost. */
  async function ownTry (name) {
    const tries = unsure.get(name)
    if (!tries) return null
    const { part, id } = parse(name)
    const fresh = await api.get('/content/drafts')
    unsure.delete(name)
    const there = isList(part) ? fresh?.[part]?.[id] : fresh?.[part]
    return there && tries.includes(plain(there)) ? there : null
  }

  async function save () {
    const names = [...waiting].filter(name => read(parse(name).part, parse(name).id))
    waiting.clear()
    if (!names.length) return
    names.forEach(name => sending.add(name))
    names.forEach(name => emit({ type: 'saving', ...parse(name) }))
    try {
      await sendAll(names)
    } finally {
      sending.clear()
    }
  }

  async function sendAll (names) {
    const before = new Map(names.map(name => [name, stamps.get(name)]))
    const sent = new Map(names.map(name => [name, read(parse(name).part, parse(name).id)]))
    try {
      const answer = await send(names)
      tries = 0
      names.forEach(name => unsure.delete(name))
      for (const name of names) {
        const { part, id } = parse(name)
        const record = read(part, id)
        if (record && stamps.get(name) === before.get(name)) write(part, id, { ...record, updated: answer?.updated ?? record.updated })
        sending.delete(name)
      }
      names.forEach(name => emit({ type: 'saved', ...parse(name) }))
    } catch (problem) {
      let error = problem
      const isConflict = error.code === 'changed' || error.code === 'there'
      const name = isConflict ? names.find(one => one === nameOf(error.data.part, error.data.id)) ?? names[0] : null
      const own = isConflict ? await ownTry(name).catch(other => { error = other }) : null
      if (own) {
        const { part, id } = parse(name)
        if (read(part, id) && stamps.get(name) === before.get(name)) write(part, id, { ...read(part, id), updated: own.updated })
        return sendAll(names)
      }
      const text = error.text ?? String(error)
      if (error.code === 'changed' || error.code === 'there') {
        const place = parse(name)
        stuck.set(name, error)
        sending.delete(name)
        // Somebody may have gone on typing in it meanwhile. That waits with the rest of this record
        waiting.delete(name)
        emit({ type: 'conflict', ...place, text })
        const others = names.filter(one => one !== name)
        if (others.length) await sendAll(others)
        throw error
      }
      if ([400, 413, 422].includes(error.status)) {
        if (names.length > 1) { // One wrong record must not keep the others from being saved
          let first = null
          for (const name of names) await sendAll([name]).catch(problem => { first ??= problem })
          if (first) throw first
          return
        }
        if (!waiting.has(names[0])) stuck.set(names[0], error)
        emit({ type: 'refused', ...parse(names[0]), text })
        throw error
      }
      if (isUnsure(error) && error === problem) sent.forEach((record, name) => record && remember(name, record))
      names.filter(name => read(parse(name).part, parse(name).id)).forEach(name => waiting.add(name))
      tries++
      later(Math.min(retry * 2 ** (tries - 1), 30000))
      emit({ type: 'failed', text })
      throw error
    }
  }

  function changed (part, id) {
    emit({ type: 'changed', part, id: isList(part) ? id : part })
  }

  /** What is only on this page stays, also what is in conflict. Except for the one record that somebody gave up. */
  async function fetchAll (givenUp = null) {
    const fresh = await api.get('/content/drafts') ?? {}
    const old = content
    content = {
      ...fresh, effects: fresh.effects ?? {}, models: fresh.models ?? {}, campaigns: fresh.campaigns ?? {}, media: fresh.media ?? {},
      packCredits: fresh.packCredits ?? {}, home: fresh.home ?? null, store: fresh.store ?? null
    }
    for (const names of [waiting, stuck, unsure]) names.delete(givenUp)
    for (const name of new Set([...waiting, ...stuck.keys()])) {
      const { part, id } = parse(name)
      const mine = isList(part) ? old?.[part]?.[id] : old?.[part]
      if (mine) write(part, id, mine)
    }
    emit({ type: 'loaded' })
    return content
  }

  return {
    async load (again = false) {
      if (content && !again) return content
      return inLane(async () => content && !again ? content : fetchAll())
    },
    /** The version of the server for this one record. What was written here in it is lost, so only after somebody chose that. */
    async takeNew (part, id) {
      return inLane(() => fetchAll(nameOf(part, id)))
    },
    isStuck: (part, id) => stuck.has(nameOf(part, id)),
    now: () => content,
    find: (part, id) => read(part, id),
    change (part, id, fn) {
      if (typeof id === 'function') [id, fn] = [part, id] // change('home', fn) is meant the same way
      const old = read(part, id)
      if (!old && !EMPTY[part]) throw new Error(`There is no ${part} ${id}`)
      const record = structuredClone(old ?? EMPTY[part]())
      fn(record)
      if (old && JSON.stringify(record) === JSON.stringify(old)) return old
      write(part, id, record)
      const name = nameOf(part, id)
      const error = stuck.get(name)
      if (error?.status !== 409) { // After a conflict nothing is written over by itself
        stuck.delete(name)
        waiting.add(name)
        later(wait)
      }
      changed(part, id)
      return record
    },
    async add (part, record) {
      return inLane(async () => {
        const { updated, ...rest } = record
        if (read(part, record.id)) throw new ApiError(409, 'This name is used already.', 'there', { part, id: record.id })
        const name = nameOf(part, record.id)
        const put = async one => {
          try {
            return await api.put('/content/drafts', { [part]: [one] })
          } catch (error) {
            if (isUnsure(error)) remember(name, one)
            throw error
          }
        }
        const answer = await put(rest).catch(async error => {
          const own = error.code === 'there' ? await ownTry(name) : null
          if (!own) throw error
          return await put({ ...rest, updated: own.updated })
        })
        unsure.delete(name)
        const saved = { ...structuredClone(rest), updated: answer?.updated ?? null }
        write(part, record.id, saved)
        changed(part, record.id)
        return saved
      })
    },
    async remove (part, id) {
      return inLane(async () => {
        await api.del(`/content/drafts/${part}/${encodeURIComponent(id)}`)
        const name = nameOf(part, id)
        waiting.delete(name)
        stuck.delete(name)
        write(part, id, null)
        changed(part, id)
      })
    },
    put (part, record) {
      const name = nameOf(part, record.id)
      waiting.delete(name)
      stuck.delete(name)
      touch(name)
      write(part, record.id, record)
      changed(part, record.id)
    },
    putMedia (media) {
      for (const [name, record] of Object.entries(media ?? {})) {
        write('media', name, record)
        changed('media', name)
      }
    },
    async flush () {
      clearTimeout(timer)
      timer = null
      await inLane(async () => {})
      while (waiting.size) await inLane(save)
      if (stuck.size) throw [...stuck.values()][0]
    },
    isSaved: () => !waiting.size && !sending.size && !stuck.size,
    on (listener) {
      listeners.add(listener)
      return () => listeners.delete(listener)
    }
  }
}

export const drafts = makeDrafts()
