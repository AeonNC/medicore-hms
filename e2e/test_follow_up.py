"""A doctor finishes a visit with a follow-up date and books the slot from the same screen."""
import random
import re
from datetime import date, timedelta

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_follow_up_is_booked_from_the_visit(sign_in):
    name, phone = f"FUP{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"

    page = sign_in("receptionist")
    register(page, name, phone)
    page.get_by_label("Doctor").select_option(label="Dr Demo Sharma · General Medicine")
    page.get_by_role("button", name="Walk-in: issue token now").click()
    expect(page.get_by_text(re.compile(r"Walk-in token \d+ issued"))).to_be_visible()

    page = sign_in("doctor")
    page.on("dialog", lambda d: d.accept())
    page.get_by_role("link", name="My consultations").first.click()
    page.get_by_role("row", name=re.compile(name)).get_by_role("button", name="Open").click()
    page.get_by_label("Assessment").fill("Review in a few weeks")
    page.get_by_role("button", name="Save draft").click()
    page.get_by_role("button", name="Sign", exact=True).click()
    expect(page.get_by_text("Signed", exact=True)).to_be_visible()
    # A Tuesday some weeks ahead, spread over runs so that its slots do not fill up.
    day = date.today() + timedelta(days=(1 - date.today().weekday()) % 7 + 7 * random.randint(2, 30))
    page.get_by_label("Follow-up date").fill(day.isoformat())
    page.get_by_role("button", name="Finish visit").click()
    expect(page).to_have_url(f"{BASE_URL}/consult")

    page.go_back()
    times = page.get_by_label("Follow-up time")
    times.locator("option").nth(1).wait_for(state="attached")
    times.select_option(index=1)
    page.get_by_role("button", name="Book follow-up").click()
    expect(page.get_by_text("Follow-up appointment booked.")).to_be_visible()
