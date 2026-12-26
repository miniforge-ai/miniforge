// Rereads a page whose work is pending, keeping focus. Without this module
// every page still works; the person reloads it instead.
const main = () => document.querySelector('#main')
const connection = document.querySelector('#connection')
const announcement = document.querySelector('#announcement')
const stateText = () => document.querySelector('#operation-state')?.textContent ?? ''
const identity = (el) => [el.id, el.getAttribute('href'), el.form?.getAttribute('action'), el.textContent].join('|')

async function reread() {
  const response = await fetch(location.href, { headers: { Accept: 'text/html' }, cache: 'no-store' })
  if (response.status >= 500) throw new Error('unavailable')
  // Signed out or no longer allowed: show that whole page, header included.
  if (!response.ok) return location.reload()
  const fresh = new DOMParser().parseFromString(await response.text(), 'text/html')
  const next = fresh.querySelector('#main')
  if (!next) throw new Error('incomplete')
  if (next.isEqualNode(main())) return
  const focused = main().contains(document.activeElement) ? identity(document.activeElement) : null
  const before = stateText()
  main().replaceWith(document.adoptNode(next))
  document.title = fresh.title
  if (stateText() !== before) announcement.textContent = stateText()
  if (focused === null) return
  const same = [...main().querySelectorAll('a, button')].find((el) => identity(el) === focused)
  const target = same ?? main()
  target.focus({ preventScroll: true })
}

function schedule() {
  const seconds = Number(main()?.dataset.refresh)
  if (!seconds) return
  setTimeout(async () => {
    if (!document.hidden) {
      try {
        await reread()
        connection.hidden = true
      } catch {
        connection.hidden = false
      }
    }
    schedule()
  }, seconds * 1000)
}

// A second click while a request is in flight would only repeat it.
document.addEventListener('submit', (event) => {
  const button = event.submitter
  if (button) setTimeout(() => { button.disabled = true })
})
addEventListener('pageshow', () => {
  for (const button of document.querySelectorAll('button:disabled')) button.disabled = false
})
schedule()
