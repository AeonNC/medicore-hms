"""Donation and screening, a doctor's request, cross-match, issue and transfusion."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_blood_from_donation_to_transfusion(sign_in):
    name, phone = f"BLD{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"
    donor = f"Donor {random.randint(10000, 99999)}"
    answers: list[str] = []
    handle = lambda d: d.accept(answers.pop(0)) if d.type == "prompt" else d.accept()

    page = sign_in("super_admin")
    page.on("dialog", handle)
    page.goto(f"{BASE_URL}/blood-bank")
    page.get_by_label("Donor name").fill(donor)
    page.get_by_label("Donor date of birth").fill("1995-05-05")
    page.get_by_role("button", name="Register donor").click()
    page.get_by_role("row").filter(has_text=donor).get_by_role("button", name="Record donation").click()
    card = page.get_by_role("listitem").filter(has_text=donor)
    number = re.search(r"DN/\d{4}-\d{2}/\d{6}", card.inner_text()).group()
    for test in ["HIV", "Hepatitis B", "Hepatitis C", "Syphilis", "Malaria"]:
        page.get_by_label(f"{test} for {number}").select_option("NON_REACTIVE")
    page.get_by_label(f"Group of {number}").select_option("O")
    page.get_by_label(f"Rh of {number}").select_option("NEGATIVE")
    card.get_by_role("button", name="Save screening").click()
    expect(card).to_have_count(0)

    register(page, name, phone)
    page.get_by_label("Doctor").select_option(label="Dr Demo Sharma · General Medicine")
    page.get_by_role("button", name="Walk-in: issue token now").click()
    expect(page.get_by_text(re.compile(r"Walk-in token \d+ issued"))).to_be_visible()

    page = sign_in("doctor")
    page.get_by_role("link", name="My consultations").first.click()
    page.get_by_role("row", name=re.compile(name)).get_by_role("button", name="Open").click()
    page.get_by_text("Request blood").click()
    page.get_by_label("Why blood is needed").fill("Severe anaemia")
    page.get_by_role("button", name="Send request").click()
    page.get_by_role("link", name=re.compile("1 × Red cells")).click()
    expect(page.get_by_text("not yet tested")).to_be_visible()
    request_url = page.url

    page = sign_in("super_admin")
    page.goto(request_url)
    unit = page.get_by_label("Unit", exact=False).first
    unit.locator("option", has_text="O-").first.wait_for(state="attached")
    unit.select_option(unit.locator("option", has_text="O-").last.get_attribute("value"))
    page.get_by_label("Group found on the patient's sample").select_option("A+")
    page.get_by_label("Result").select_option("YES")
    page.get_by_role("button", name="Save cross-match").click()
    expect(page.get_by_text("matched, held")).to_be_visible()
    answers.append("Ward porter")
    page.get_by_role("button", name="Issue").click()
    expect(page.get_by_role("button", name="Transfused")).to_be_visible()

    page = sign_in("nurse")
    page.goto(request_url)
    answers.append("No reaction")
    page.get_by_role("button", name="Transfused").click()
    expect(page.get_by_text("transfused", exact=True)).to_be_visible()
