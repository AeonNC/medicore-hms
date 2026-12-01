"""Stage 13: not-found screen, titles, loading and error states, field errors, plain labels, touch size, contrast."""
import re

import pytest
from playwright.sync_api import expect

from conftest import BASE_URL
from test_layout import PAGES

# Buttons and form controls a finger must hit. Links inside running text are exempt.
SMALL = """() => [...document.querySelectorAll('button, input:not([type=checkbox]):not([type=radio]):not([type=hidden]), select, nav a, header a')]
  .filter(e => e.offsetParent !== null && e.getBoundingClientRect().height < 43.5)
  .map(e => `${e.tagName} "${(e.textContent || e.getAttribute('aria-label') || '').trim().slice(0, 30)}" ${Math.round(e.getBoundingClientRect().height)}px`)"""

FAINT = """() => {
  const rgb = c => (c.match(/[\\d.]+/g) || []).map(Number)
  const lum = ([r, g, b]) => [r, g, b].map(v => v / 255).map(v => v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)
    .reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0)
  const behind = e => { for (; e; e = e.parentElement) { const c = rgb(getComputedStyle(e).backgroundColor); if (c.length === 3 || c[3] > 0) return c } return [255, 255, 255] }
  return [...document.querySelectorAll('body *')]
    .filter(e => e.offsetParent !== null && !e.closest('[disabled]') && !e.closest('option')
      && [...e.childNodes].some(n => n.nodeType === 3 && n.textContent.trim()))
    .map(e => { const a = lum(rgb(getComputedStyle(e).color)), b = lum(behind(e)); return [(Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05), e.textContent.trim().slice(0, 30)] })
    .filter(([ratio]) => ratio < 4.5).map(([ratio, text]) => `${ratio.toFixed(2)} "${text}"`)
}"""

# Stored codes that should never reach the screen.
RAW = re.compile(r"\b[A-Z]{2,}(?:_[A-Z]+)+\b|\b(?:WAITING|CALLED|SERVED|SKIPPED|PENDING|APPROVED|AVAILABLE|OCCUPIED|CLEANING|BOOKED|DRAFT|ACTIVE|ADMITTED|NURSE|DOCTOR)\b")


def test_an_unknown_address_says_so(sign_in):
    page = sign_in("super_admin")
    page.goto(f"{BASE_URL}/no-such-screen")
    expect(page.get_by_role("heading", name="Page not found")).to_be_visible()
    expect(page).to_have_title("Page not found · MediCore HMS")


def test_each_screen_names_itself_and_is_not_indexed(sign_in):
    page = sign_in("super_admin")
    for path, title in [("/patients", "Patients"), ("/beds", "Bed board"), ("/account", "My account"), ("/my-work", "My work")]:
        page.goto(f"{BASE_URL}{path}")
        expect(page).to_have_title(f"{title} · MediCore HMS")
    expect(page.locator('meta[name="robots"]')).to_have_attribute("content", "noindex, nofollow")


def test_loading_and_failure_are_shown_and_can_be_retried(sign_in):
    page = sign_in("super_admin")
    broken = {"on": True}
    page.route("**/api/v1/audit**", lambda route: route.abort() if broken["on"] else route.continue_())
    page.get_by_role("navigation").get_by_role("link", name="Audit log").click()
    expect(page.get_by_role("status").filter(has_text="Loading")).to_be_visible()
    banner = page.get_by_role("alert").filter(has_text="could not be loaded")
    expect(banner).to_be_visible(timeout=15_000)
    broken["on"] = False
    banner.get_by_role("button", name="Try again").click()
    expect(banner).to_have_count(0)


def test_an_empty_required_field_is_named_beside_it_and_typed_values_stay(sign_in):
    page = sign_in("super_admin")
    page.goto(f"{BASE_URL}/ambulance")
    page.get_by_label("Caller name").fill("Typed and kept")
    page.get_by_role("button", name="Record request").click()
    phone = page.get_by_label("Caller phone")
    expect(phone).to_have_attribute("aria-invalid", "true")
    expect(phone).to_be_focused()
    expect(page.locator(f"#{phone.get_attribute('aria-describedby')}")).not_to_be_empty()
    expect(page.get_by_label("Caller name")).to_have_value("Typed and kept")
    phone.fill("9876543210")
    expect(phone).not_to_have_attribute("aria-invalid", "true")


@pytest.mark.parametrize("width", [360, 768, 1280])
def test_words_targets_and_contrast_on_every_screen(sign_in, width):
    page = sign_in("super_admin")
    page.set_viewport_size({"width": width, "height": 800})
    problems = []
    for path in PAGES:
        page.goto(f"{BASE_URL}{path}")
        page.get_by_role("heading", level=1).wait_for()
        page.wait_for_load_state("networkidle")
        problems += [f"{path} small target: {s}" for s in page.evaluate(SMALL)]
        if width == 1280:
            problems += [f"{path} faint text: {s}" for s in page.evaluate(FAINT)]
            # Audit actions and role codes are identifiers people search for.
            if path not in ("/audit", "/admin/roles"):
                shown = page.locator("body").inner_text()
                problems += [f"{path} shows the code {m}" for m in sorted(set(RAW.findall(shown)))]
    assert not problems, "\n".join(sorted(set(problems))[:60])


def test_the_queue_updates_without_waiting_for_a_refresh(sign_in, browser, demo_passwords):
    page = sign_in("super_admin")
    page.goto(f"{BASE_URL}/queue")
    doctor = page.get_by_label("Doctor")
    doctor.select_option(index=1)
    requests = []
    page.on("request", lambda r: requests.append(r.url) if r.url.endswith("/queue") else None)
    page.wait_for_timeout(1500)
    before = len(requests)
    # A walk-in made through the API reaches the open screen well inside the old ten-second refresh.
    added = page.evaluate("""async (password) => {
      const json = { 'Content-Type': 'application/json' }
      const login = await (await fetch('/api/v1/auth/login', { method: 'POST', headers: json, credentials: 'omit',
        body: JSON.stringify({ username: 'demo.receptionist', password }) })).json()
      const headers = { ...json, Authorization: `Bearer ${login.accessToken}` }
      const doctorId = document.querySelector('select').value
      const patients = await (await fetch('/api/v1/patients/search', { method: 'POST', headers, body: JSON.stringify({ query: 'Demo' }) })).json()
      let patient = patients[0]
      if (!patient) {
        const facility = (await (await fetch('/api/v1/org/facilities', { headers })).json())[0]
        patient = await (await fetch('/api/v1/patients', { method: 'POST', headers, body: JSON.stringify({ givenName: 'Demo', familyName: 'Queue',
          sex: 'FEMALE', ageYears: 30, phone: '9' + Math.floor(Math.random() * 1e9).toString().padStart(9, '0'), facilityId: facility.id,
          noticeVersion: 'v1', identifiers: [], emergencyContacts: [], insurance: [] }) })).json()
      }
      const r = await fetch('/api/v1/appointments/walk-in', { method: 'POST', headers, body: JSON.stringify({ patientId: patient.id, doctorId, type: 'NEW' }) })
      return r.status
    }""", demo_passwords["demo.receptionist"])
    assert added == 201
    page.wait_for_timeout(2500)
    assert len(requests) > before, "the screen did not refetch after the change"
