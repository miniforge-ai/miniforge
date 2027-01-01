// Rereads a page at the interval it asks for, keeping focus. Without this module
// every page still works; the person reloads it instead.
const main = () => document.querySelector('#main')
const connection = document.querySelector('#connection')
const announcement = document.querySelector('#announcement')
function sameNavigation(fresh) {
  return ['header', 'nav'].every((selector) => {
    const current = document.querySelector(selector)
    const next = fresh.querySelector(selector)
    return current === null ? next === null : current.isEqualNode(next)
  })
}
const statuses = () => new Map([...document.querySelectorAll('[data-status]')].map((el) => [el.dataset.status, el.dataset.words]))
const identity = (el) => [el.id, el.getAttribute('href'), el.form?.getAttribute('action'), el.textContent].join('|')

// Set from a form's submission until its answer replaces the page.
let sending = false

async function reread() {
  const response = await fetch(location.href, {
    headers: { Accept: 'text/html' }, cache: 'no-store', signal: AbortSignal.timeout(Number(main().dataset.timeout))
  })
  const fresh = new DOMParser().parseFromString(await response.text(), 'text/html')
  const next = fresh.querySelector('#main')
  // A fresh form has a new key, so a second click would be a second request.
  if (sending) return
  // An answer the portal cannot read is no lost connection: waiting will not mend it.
  const lasting = next?.dataset.problem === 'incompatible'
  if (response.status >= 500 && !lasting) throw new Error('unavailable')
  // That, signed out or no longer allowed: show the whole page, header included.
  if (!response.ok) return location.reload()
  if (!next) throw new Error('incomplete')
  // A different target or operation list can change links outside the main region.
  if (!sameNavigation(fresh)) return location.reload()
  if (next.isEqualNode(main())) return
  const active = document.activeElement
  const focused = main().contains(active) ? { is: identity(active), href: active.getAttribute('href') } : null
  const before = statuses()
  main().replaceWith(document.adoptNode(next))
  document.title = fresh.title
  const news = [...statuses()].filter(([key, words]) => before.get(key) !== words).map(([, words]) => words)
  if (news.length > 0) announcement.textContent = news.join('. ')
  if (focused === null) return
  // A renamed link still leads to the same place.
  const same = [...main().querySelectorAll('a, button')].find((el) => identity(el) === focused.is) ??
    [...main().querySelectorAll('a')].find((el) => el.getAttribute('href') === focused.href)
  const target = same ?? main()
  target.focus({ preventScroll: true })
}

let timer
let reading = false

// One reading at a time, so that an older answer never replaces a newer one.
async function refresh() {
  if (reading) return
  if (!document.hidden) {
    reading = true
    try {
      await reread()
      connection.hidden = true
    } catch {
      connection.hidden = false
    }
    reading = false
  }
  schedule()
}

function schedule() {
  clearTimeout(timer)
  const seconds = Number(main()?.dataset.refresh)
  if (seconds) timer = setTimeout(refresh, seconds * 1000)
}

// A tab that comes back into view shows its last reading, however old.
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && main()?.dataset.refresh) refresh()
})

// A second click while a request is in flight would only repeat it.
document.addEventListener('submit', (event) => {
  sending = true
  const button = event.submitter
  if (button) setTimeout(() => { button.disabled = true })
})
addEventListener('pageshow', () => {
  sending = false
  for (const button of document.querySelectorAll('button:disabled')) button.disabled = false
})
schedule()
