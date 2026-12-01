"""Design rules DS-5 and DS-8: fits phone, tablet and desktop, with only the agreed text sizes."""
import pytest
from playwright.sync_api import expect

from conftest import BASE_URL

PAGES = ["/", "/dashboard", "/consult", "/triage", "/emergency", "/patients", "/appointments", "/queue", "/inpatient", "/billing", "/insurance", "/matching", "/theatre", "/blood-bank", "/lab", "/radiology",
         "/pharmacy", "/stock", "/purchasing", "/items", "/assets", "/beds", "/staff", "/admin/departments", "/admin/users",
         "/admin/roles", "/audit", "/account",
         "/my-work", "/roster", "/leave", "/attendance", "/payroll", "/diet", "/housekeeping", "/ambulance", "/records", "/enquiries", "/messages", "/privacy"]
ALLOWED_PX = [14, 16, 20, 24, 36]

# Anything wider than the screen, or any element that scrolls sideways inside it.
SIDEWAYS = """() => [document.documentElement, ...document.querySelectorAll('body *')]
  .filter(e => e === document.documentElement || ['auto', 'scroll'].includes(getComputedStyle(e).overflowX))
  .filter(e => e.clientWidth > 0 && e.scrollWidth > e.clientWidth + 1)
  .map(e => `${e.tagName}.${e.className} ${e.scrollWidth}>${e.clientWidth}`)"""

SIZES = """() => [...new Set([...document.querySelectorAll('body *')]
  .filter(e => [...e.childNodes].some(n => n.nodeType === 3 && n.textContent.trim()))
  .map(e => parseFloat(getComputedStyle(e).fontSize)))]"""


@pytest.mark.parametrize("width", [360, 768, 1280])
def test_pages_fit_the_screen(sign_in, width):
    page = sign_in("super_admin")
    page.set_viewport_size({"width": width, "height": 800})
    problems = []
    for path in PAGES:
        page.goto(f"{BASE_URL}{path}")
        page.get_by_role("heading", level=1).wait_for()
        page.wait_for_load_state("networkidle")
        problems += [f"{path} scrolls sideways: {s}" for s in page.evaluate(SIDEWAYS)]
        problems += [f"{path} uses {px}px text" for px in page.evaluate(SIZES) if px not in ALLOWED_PX]
    assert not problems, "\n".join(problems)


def test_phone_menu_opens_and_closes(sign_in):
    page = sign_in("super_admin")
    page.set_viewport_size({"width": 360, "height": 800})
    link = page.get_by_role("navigation").get_by_role("link", name="Bed board")
    expect(link).to_be_hidden()
    page.get_by_role("button", name="Menu").click()
    link.click()
    expect(page.get_by_role("heading", name="Bed board")).to_be_visible()
    expect(link).to_be_hidden()
