"""The officer logs a request about someone's data, exports it, and records a breach through to closing it."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_access_request_and_a_breach_from_report_to_close(sign_in):
    name = f"PRV{random.randint(1000, 9999)}"
    page = sign_in("receptionist")
    register(page, name, f"9{random.randint(100000000, 999999999)}")
    shown = page.get_by_text(re.compile(r"MC-\d{2}-\d{8}")).first
    expect(shown).to_be_visible()
    mrn = re.search(r"MC-\d{2}-\d{8}", shown.inner_text()).group(0)

    page = sign_in("super_admin")
    page.on("dialog", lambda d: d.accept("Done in person"))
    page.goto(f"{BASE_URL}/privacy")
    page.get_by_label("Patient hospital number (if known)").fill(mrn)
    page.get_by_label("They asked").select_option("ACCESS")
    page.get_by_label("Details", exact=True).fill("Asked for a copy at the desk")
    page.get_by_role("button", name="Log request").click()
    row = page.get_by_role("row").filter(has_text=mrn)
    expect(row).to_contain_text("To see their data")
    with page.expect_download() as download:
        row.get_by_role("button", name="Download their data").click()
    assert download.value.suggested_filename == "patient-data.json"
    row.get_by_role("button", name="Complete").click()
    expect(row).to_contain_text("Done in person")

    what = f"A list was left on a bus {random.randint(1000, 9999)}"
    page.get_by_label("What happened").fill(what)
    page.get_by_label("Found at").fill("2026-01-10T09:00")
    page.get_by_label("People affected (if known)").fill("12")
    page.get_by_role("checkbox", name="Names").check()
    page.get_by_role("button", name="Record breach").click()
    incident = page.get_by_role("row").filter(has_text=what)
    expect(incident).to_contain_text("Overdue")  # found long ago and nobody told yet
    page.once("dialog", lambda d: d.accept())  # "must the Board be told": yes
    incident.get_by_role("button", name="Assess").click()
    incident.get_by_role("button", name="Board told").click()
    incident.get_by_role("button", name="People told").click()
    expect(incident).not_to_contain_text("Overdue")
    incident.get_by_role("button", name="Close").click()
    expect(incident).to_contain_text("Closed")
