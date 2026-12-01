import contextlib
import random
import re
from datetime import date, timedelta

from playwright.sync_api import expect

from conftest import BASE_URL


def register(page, name: str, phone: str):
    page.goto(f"{BASE_URL}/patients")
    page.get_by_role("button", name="Register new").click()
    page.get_by_label("First name *").fill(name)
    page.get_by_label("Last name").fill("Demo")
    page.get_by_label("Mobile", exact=True).fill(phone)
    page.get_by_label("…or age (years)").fill("34")
    page.get_by_label(re.compile("Privacy notice")).check()
    page.get_by_role("button", name="Register", exact=True).click()


def test_register_detect_duplicate_search_and_book(sign_in):
    page = sign_in("receptionist")
    name, phone = f"E2E{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"

    register(page, name, phone)
    expect(page.get_by_role("heading", name=f"{name} Demo")).to_be_visible()
    expect(page.get_by_text(re.compile(r"MC-\d{2}-\d{8}"))).to_be_visible()

    register(page, name, phone)  # same person again
    expect(page.get_by_text("Possible duplicate")).to_be_visible()

    page.goto(f"{BASE_URL}/patients")
    page.get_by_label("Search patients").fill(phone)
    page.keyboard.press("Enter")
    page.get_by_role("link", name=re.compile(name)).click()

    day = date.today() + timedelta(days=1)
    if day.weekday() == 6:  # demo OPD runs Monday-Saturday
        day += timedelta(days=1)
    page.get_by_label("Doctor").select_option(label="Dr Demo Sharma · General Medicine")
    # Earlier runs may have filled a day, and Sunday has no clinic: take the first day with a free slot.
    free = page.locator("button:enabled", has_text=re.compile(r"^\d{2}:\d{2}"))
    for offset in range(60):
        with page.expect_response(lambda r: "/slots" in r.url, timeout=5000) if offset else contextlib.nullcontext():
            page.get_by_label("Date").fill((day + timedelta(days=offset)).isoformat())
        page.wait_for_load_state("networkidle")
        page.wait_for_timeout(150)  # the slots are drawn just after they arrive
        if free.count():
            break
    free.first.click()
    expect(page.get_by_text(re.compile("Booked .* with Dr Demo Sharma"))).to_be_visible()


def test_nurse_updates_bed_housekeeping_status(sign_in):
    page = sign_in("nurse")
    page.get_by_role("link", name="Bed board").first.click()
    bed = page.get_by_label("Status of GW1-08")
    current = bed.input_value()
    target = "CLEANING" if current == "AVAILABLE" else "AVAILABLE"
    bed.select_option(target)
    expect(page.get_by_label("Status of GW1-08")).to_have_value(target)
