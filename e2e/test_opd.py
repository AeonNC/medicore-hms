import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_one_opd_visit_from_walk_in_to_receipt(sign_in):
    name, phone = f"OPD{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"

    # Reception: register and issue a walk-in token for the demo doctor.
    page = sign_in("receptionist")
    page.on("dialog", lambda d: d.accept())
    register(page, name, phone)
    page.get_by_label("Doctor").select_option(label="Dr Demo Sharma · General Medicine")
    page.get_by_role("button", name="Walk-in: issue token now").click()
    expect(page.get_by_text(re.compile(r"Walk-in token \d+ issued"))).to_be_visible()

    # Nurse: triage and vitals.
    page = sign_in("nurse")
    page.get_by_role("link", name="Triage & vitals").first.click()
    page.get_by_role("link", name=f"{name} Demo").click()
    page.get_by_placeholder("Chief complaint").fill("Fever for two days")
    page.get_by_role("button", name="Save triage").click()
    page.get_by_label("Temp °C").fill("38.4")
    page.get_by_label("Pulse /min").fill("98")
    page.get_by_role("button", name="Record vitals").click()
    expect(page.get_by_text(re.compile("Latest by Demo Nurse"))).to_be_visible()

    # Doctor: open from own queue, note, diagnosis, prescription, finish.
    page = sign_in("doctor")
    page.get_by_role("link", name="My consultations").first.click()
    page.get_by_role("row", name=re.compile(name)).get_by_role("button", name="Open").click()
    page.get_by_label("Assessment").fill("Viral fever")
    page.get_by_role("button", name="Save draft").click()
    page.get_by_role("button", name="Sign", exact=True).click()
    expect(page.get_by_text("Signed", exact=True)).to_be_visible()
    page.get_by_label("Search ICD-10").fill("fever")
    page.get_by_role("button", name=re.compile("R50.9")).click()
    expect(page.get_by_role("cell", name="R50.9")).to_be_visible()
    page.get_by_label("Drug 1").fill("Paracetamol")
    page.get_by_placeholder("Strength, e.g. 500 mg").fill("500 mg")
    page.get_by_role("button", name="Issue prescription").click()
    expect(page.get_by_text(re.compile("Paracetamol 500 mg"))).to_be_visible()
    page.get_by_role("button", name="Finish visit").click()
    expect(page).to_have_url(f"{BASE_URL}/consult")

    # Pharmacist: the prescription is waiting; the suggested stock item and quantity (BD x 5 days = 10) are pre-filled.
    page = sign_in("pharmacist")
    page.get_by_role("link", name="Pharmacy").first.click()
    page.get_by_role("link", name=f"{name} Demo").click()
    expect(page.get_by_label("Quantity of Paracetamol")).to_have_value("10")
    page.get_by_role("button", name=re.compile(r"Dispense 1 line")).click()
    expect(page.get_by_text(re.compile(r"DSP/\d{4}-\d{2}/\d{6}"))).to_be_visible()
    expect(page.get_by_text("dispensed", exact=True)).to_be_visible()

    # Cashier: consultation bill (from check-in) and pharmacy bill (from dispensing); finalise and collect the newest.
    page = sign_in("cashier")  # same page: the dialog handler registered above still applies
    page.get_by_role("link", name="Billing").first.click()
    page.get_by_role("row", name=re.compile(name)).first.get_by_role("link").click()
    page.get_by_role("button", name="Finalise bill").click()
    page.get_by_role("button", name="Collect & print receipt").click()
    expect(page.get_by_text("Paid", exact=True)).to_be_visible()
    expect(page.get_by_text(re.compile(r"RCP/\d{4}-\d{2}/\d{6}"))).to_be_visible()
