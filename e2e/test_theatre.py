"""Add a theatre, book from a visit, go through checklists and notes to recovery."""
import random
import re
from datetime import datetime, timedelta

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_surgery_from_booking_to_recovery(sign_in):
    name, phone = f"OTX{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"
    code = f"E2E{random.randint(1000, 9999)}"

    page = sign_in("super_admin")
    page.on("dialog", lambda d: d.accept())
    page.goto(f"{BASE_URL}/theatre")
    page.get_by_label("Theatre code").fill(code)
    page.get_by_label("Theatre name").fill(f"Theatre {code}")
    page.get_by_role("button", name="Add theatre").click()
    expect(page.get_by_text(f"Theatre {code}")).to_be_visible()

    register(page, name, phone)
    page.get_by_label("Doctor").select_option(label="Dr Demo Sharma · General Medicine")
    page.get_by_role("button", name="Walk-in: issue token now").click()
    expect(page.get_by_text(re.compile(r"Walk-in token \d+ issued"))).to_be_visible()

    page = sign_in("doctor")
    page.get_by_role("link", name="My consultations").first.click()
    page.get_by_role("row", name=re.compile(name)).get_by_role("button", name="Open").click()
    page.get_by_text("Book surgery").click()
    page.get_by_label("Procedure", exact=True).fill("Hernia repair")
    page.get_by_label(re.compile("^Theatre")).select_option(label=f"Theatre {code}")
    page.get_by_label("Surgeon").select_option(label="Dr Demo Iyer")
    page.get_by_label("Anaesthetist").fill("Dr Demo Gas")
    # A different slot on every run, so that earlier runs never occupy the surgeon.
    start = datetime(2040, 1, 1, 9) + timedelta(hours=random.randint(0, 90_000))
    page.get_by_label("Starts").fill(start.strftime("%Y-%m-%dT%H:%M"))
    page.get_by_role("button", name="Book", exact=True).click()
    page.get_by_role("link", name="Hernia repair").click()

    page.get_by_role("button", name="Start operation").click()
    expect(page.get_by_role("alert")).to_contain_text("checklists first")
    for title in ["Before theatre", "Sign in", "Time out"]:
        card = page.locator("section").filter(has=page.get_by_role("heading", name=re.compile(title)))
        expect(card.get_by_role("checkbox").first).to_be_visible()  # .all() does not wait
        for box in card.get_by_role("checkbox").all():
            box.check()
        card.get_by_role("button", name=re.compile("Confirm")).click()
        expect(card.get_by_text(re.compile("Confirmed by"))).to_be_visible()
    page.get_by_role("button", name="Start operation").click()

    card = page.locator("section").filter(has=page.get_by_role("heading", name=re.compile("Sign out")))
    expect(card.get_by_role("checkbox").first).to_be_visible()  # .all() does not wait
    for box in card.get_by_role("checkbox").all():
        box.check()
    card.get_by_role("button", name=re.compile("Confirm")).click()
    for kind, text in [("OPERATION", "Mesh repair done"), ("ANAESTHESIA", "Spinal, uneventful")]:
        page.get_by_label("Note type").select_option(kind)
        page.get_by_label("Note text").fill(text)
        page.get_by_role("button", name="Add note").click()
        expect(page.get_by_label("Note text")).to_have_value("")  # saved
        expect(page.get_by_role("listitem").filter(has_text=text)).to_be_visible()
    page.get_by_role("button", name="Operation finished, to recovery").click()
    expect(page.get_by_text("In recovery")).to_be_visible()
