"""Nursing note and fluid entry on a stay; a mistaken admission is cancelled."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def admit(page, name, phone):
    register(page, name, phone)
    page.get_by_label("Admitting consultant").select_option(label="Dr Demo Sharma")
    page.get_by_label(re.compile("^Bed")).select_option(index=1)
    page.get_by_label("Reason for admission").fill("Observation")
    page.get_by_role("button", name="Admit", exact=True).click()
    expect(page.get_by_text(re.compile(r"ADM/\d{4}-\d{2}/\d{6}"))).to_be_visible()
    return page.url


def free_beds(page):
    page.goto(f"{BASE_URL}/beds")
    page.locator("select[aria-label^='Status of']").first.wait_for()
    for label in [s.get_attribute("aria-label") for s in page.locator("select[aria-label^='Status of']").all() if s.input_value() == "CLEANING"]:
        page.get_by_label(label).select_option("AVAILABLE")
        expect(page.get_by_label(label)).to_have_value("AVAILABLE")


def test_nursing_entries_and_cancelling_a_mistake(sign_in):
    answers: list[str] = []
    handle = lambda d: d.accept(answers.pop(0)) if d.type == "prompt" else d.accept()

    page = sign_in("receptionist")
    page.on("dialog", handle)
    mistake = admit(page, f"WRD{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}")
    answers.append("Admitted the wrong patient")
    page.get_by_role("button", name="Cancel this admission").click()
    expect(page.get_by_text("Cancelled", exact=True)).to_be_visible()
    stay = admit(page, f"WRD{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}")
    assert stay != mistake

    page = sign_in("nurse")
    page.goto(stay)
    page.get_by_label("Nursing note").fill("Slept well")
    page.get_by_role("button", name="Add nursing note").click()
    expect(page.get_by_role("listitem").filter(has_text="Slept well")).to_be_visible()
    page.get_by_label("What (oral, IV, urine)").fill("Oral")
    page.get_by_label("Volume ml").fill("200")
    page.get_by_role("button", name="Record fluid").click()
    expect(page.get_by_text("200 ml in")).to_be_visible()

    # Leave the demo beds free for the next run.
    page = sign_in("doctor")
    page.goto(stay)
    page.get_by_label(re.compile("^Diagnosis")).fill("Observation")
    page.get_by_label("Course in hospital").fill("Uneventful")
    page.get_by_label("Condition at discharge").fill("Stable")
    page.get_by_role("button", name="Sign & discharge").click()
    expect(page.get_by_text("Discharged", exact=True)).to_be_visible()
    free_beds(sign_in("nurse"))
