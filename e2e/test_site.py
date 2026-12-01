"""The public website checklist: needs `node apps/site/build.mjs`, `node apps/site/serve.mjs` and the API."""
import os
import random

import pytest
from playwright.sync_api import expect

SITE = os.environ.get("E2E_SITE_URL", "http://localhost:4174")
PAGES = ["/", "/services/", "/contact/", "/thank-you/", "/privacy/", "/terms/", "/nowhere"]

FIT = """() => document.documentElement.scrollWidth - document.documentElement.clientWidth"""
SIZES = """() => [...new Set([...document.querySelectorAll('body *')]
  .filter(e => e.offsetParent !== null && [...e.childNodes].some(n => n.nodeType === 3 && n.textContent.trim()))
  .map(e => parseFloat(getComputedStyle(e).fontSize)))]"""
SMALL = """() => [...document.querySelectorAll('.button, nav a, footer a, footer button, input:not([type=checkbox]), select, textarea, .check')]
  .filter(e => e.getClientRects().length && !e.closest('.trap') && e.getBoundingClientRect().height < 43.5)
  .map(e => `${e.tagName} ${(e.textContent || e.name).trim().slice(0, 30)}`)"""


@pytest.mark.parametrize("width", [360, 768, 1024, 1440])
def test_every_page_fits_and_follows_the_design_rules(page, width):
    page.set_viewport_size({"width": width, "height": 800})
    problems = []
    for path in PAGES:
        page.goto(SITE + path)
        if page.evaluate(FIT) > 0:
            problems.append(f"{path} scrolls sideways")
        problems += [f"{path} uses {px}px" for px in page.evaluate(SIZES) if px not in (14, 16, 20, 24, 36)]
        problems += [f"{path} small target {s}" for s in page.evaluate(SMALL)]
        expect(page.get_by_role("contentinfo").get_by_role("link", name="Privacy policy")).to_be_visible()
        expect(page.get_by_role("contentinfo").get_by_role("link", name="Terms")).to_be_visible()
    assert not problems, "\n".join(problems)


def test_titles_descriptions_icons_and_search_files(page):
    titles, descriptions = set(), set()
    for path in PAGES:
        page.goto(SITE + path)
        titles.add(page.title())
        descriptions.add(page.locator('meta[name="description"]').get_attribute("content"))
        # The demo build must stay out of search engines.
        expect(page.locator('meta[name="robots"]')).to_have_attribute("content", "noindex, nofollow")
        assert page.locator("img:not([alt])").count() == 0
    assert len(titles) == len(PAGES) and len(descriptions) == len(PAGES)
    for asset in ["/favicon.svg", "/favicon.ico", "/apple-touch-icon.png", "/icon-192.png", "/icon-512.png", "/og.png",
                  "/robots.txt", "/sitemap.xml", "/site.webmanifest"]:
        assert page.request.get(SITE + asset).status == 200, asset
    og = page.request.get(SITE + "/og.png").body()
    assert (int.from_bytes(og[16:20], "big"), int.from_bytes(og[20:24], "big")) == (1200, 630)
    sitemap = page.request.get(SITE + "/sitemap.xml").text()
    assert "/privacy/" in sitemap and "thank-you" not in sitemap and "404" not in sitemap
    missing = page.request.get(SITE + "/nowhere")
    assert missing.status == 404 and "Page not found" in missing.text()


def test_call_to_action_is_visible_at_once_and_stays_on_a_phone(page):
    page.set_viewport_size({"width": 360, "height": 640})
    page.goto(SITE)
    first = page.get_by_role("main").get_by_role("link", name="Request an appointment").first
    expect(first).to_be_in_viewport(ratio=1)
    banner = page.get_by_role("region", name="Cookie choice")
    assert first.bounding_box()["y"] + first.bounding_box()["height"] <= banner.bounding_box()["y"]
    banner.get_by_role("button", name="Refuse").click()
    page.mouse.wheel(0, 3000)
    expect(page.locator(".sticky a")).to_be_in_viewport()
    # At the very bottom the footer is still reachable above the sticky button.
    page.evaluate("window.scrollTo(0, document.body.scrollHeight)")
    terms = page.get_by_role("contentinfo").get_by_role("link", name="Terms")
    assert terms.bounding_box()["y"] + terms.bounding_box()["height"] <= page.locator(".sticky").bounding_box()["y"]


def test_nothing_is_counted_before_consent_and_refusing_works(page):
    counted = []
    page.on("request", lambda r: counted.append(r.post_data) if "/public/events" in r.url else None)
    page.goto(SITE)
    page.goto(SITE + "/services/")
    assert counted == []
    banner = page.get_by_role("region", name="Cookie choice")
    accept, refuse = banner.get_by_role("button", name="Accept"), banner.get_by_role("button", name="Refuse")
    assert accept.bounding_box()["width"] == refuse.bounding_box()["width"]  # refusing is as easy as accepting
    refuse.click()
    page.goto(SITE)
    expect(banner).to_be_hidden()
    assert counted == [] and page.context.cookies() == []
    page.get_by_role("button", name="Cookie choice").click()
    accept.click()
    page.wait_for_timeout(500)
    assert counted == ['{"event":"PAGE_VIEW","page":"/"}']


def test_the_form_shows_errors_keeps_values_and_reaches_thank_you(page):
    sent = []
    page.on("request", lambda r: sent.append(r.url) if "appointment-requests" in r.url else None)
    page.goto(SITE + "/contact/")
    page.get_by_role("button", name="Refuse").click()
    page.get_by_label("Your name").fill(f"E2E Visitor {random.randint(1000, 9999)}")
    page.get_by_label("Phone number").fill("12345")
    page.get_by_role("button", name="Send request").click()
    phone = page.get_by_label("Phone number")
    expect(phone).to_have_attribute("aria-invalid", "true")
    expect(phone).to_be_focused()
    expect(page.get_by_text("Enter a phone number with at least 10 digits.")).to_be_visible()
    expect(page.get_by_text("Tick the box so that we may phone you.")).to_be_visible()
    assert sent == [] and page.get_by_label("Your name").input_value().startswith("E2E Visitor")
    phone.fill("9876543210")
    page.get_by_role("checkbox").check()
    page.get_by_role("button", name="Send request").click()
    expect(page.get_by_role("heading", name="Thank you. We have your request.")).to_be_visible()
    assert len(sent) == 1
    page.go_back()
    assert "/thank-you/" not in page.url and len(sent) == 1


def test_the_main_journey_works_with_the_keyboard_only(page):
    page.goto(SITE)
    page.keyboard.press("Tab")
    expect(page.get_by_role("link", name="Skip to the content")).to_be_focused()
    page.keyboard.press("Enter")
    page.keyboard.press("Tab")
    expect(page.get_by_role("main").get_by_role("link", name="Request an appointment")).to_be_focused()
    page.keyboard.press("Enter")
    expect(page.get_by_role("heading", name="Ask for an appointment")).to_be_visible()
