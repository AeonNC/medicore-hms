// Cookie choice, visit counting after consent, and the appointment form.
(() => {
  const page = document.body.dataset.page
  const banner = document.getElementById('consent')
  const stored = () => { try { return localStorage.getItem('consent') } catch { return null } }

  function count(event) {
    if (stored() !== 'yes' || page === '/404.html') return
    fetch('/api/v1/public/events', {
      method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ event, page }),
    }).catch(() => {})
  }

  function ask(open) {
    banner.hidden = !open
    // The sticky button gives way to the banner, so neither covers the other.
    document.body.classList.toggle('asking', open)
  }

  ask(stored() === null)
  count('PAGE_VIEW')
  document.getElementById('choice').addEventListener('click', () => ask(true))
  banner.addEventListener('click', (e) => {
    const answer = e.target.dataset && e.target.dataset.consent
    if (!answer) return
    const before = stored()
    try { localStorage.setItem('consent', answer) } catch { /* private mode: asked again next time */ }
    ask(false)
    if (answer === 'yes' && before !== 'yes') count('PAGE_VIEW')
  })
  document.querySelectorAll('[data-cta]').forEach((a) => a.addEventListener('click', () => count('CTA_CLICK')))

  const form = document.getElementById('request')
  if (!form) return
  const button = form.querySelector('button[type=submit]')
  const alertBox = form.querySelector('[role=alert]')
  const date = form.elements.preferredDate
  date.min = new Date().toLocaleDateString('en-CA')
  button.disabled = false

  function message(field) {
    if (field.validity.valid) return ''
    return field.dataset.hint || field.validationMessage
  }

  function show(field) {
    const id = `${field.name}-error`
    let note = document.getElementById(id)
    const text = message(field)
    if (!text) {
      if (note) note.remove()
      field.removeAttribute('aria-invalid')
      field.removeAttribute('aria-describedby')
      return
    }
    if (!note) {
      note = document.createElement('span')
      note.id = id
      note.className = 'error'
      field.closest('label').after(note)
    }
    note.textContent = text
    field.setAttribute('aria-invalid', 'true')
    field.setAttribute('aria-describedby', id)
  }

  form.addEventListener('input', (e) => { if (e.target.hasAttribute('aria-invalid')) show(e.target) })

  form.addEventListener('submit', async (e) => {
    e.preventDefault()
    alertBox.hidden = true
    const fields = [...form.elements].filter((f) => f.name && f.name !== 'website')
    fields.forEach(show)
    const wrong = fields.find((f) => !f.validity.valid)
    if (wrong) return wrong.focus()
    const value = (name) => form.elements[name].value.trim()
    button.disabled = true
    button.textContent = 'Sending…'
    try {
      const response = await fetch('/api/v1/public/appointment-requests', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          name: value('name'), phone: value('phone'), service: value('service') || null, preferredDate: value('preferredDate') || null,
          message: value('message') || null, website: value('website'), consent: form.elements.consent.checked,
          noticeVersion: document.body.dataset.notice,
        }),
      })
      if (!response.ok) {
        const problem = await response.json().catch(() => ({}))
        throw new Error(response.status < 500 && problem.detail ? problem.detail : '')
      }
      count('REQUEST_SENT')
      // Replaced, so going back does not offer to send it again.
      location.replace('/thank-you/')
    } catch (error) {
      alertBox.textContent = error.message || 'Your request was not sent. Try again, or phone us.'
      alertBox.hidden = false
      button.disabled = false
      button.textContent = 'Send request'
      alertBox.scrollIntoView({ block: 'center' })
    }
  })
})()
