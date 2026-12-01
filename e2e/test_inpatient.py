import random
import re

from playwright.sync_api import expect

from test_reception import register


def test_stay_from_admission_to_discharge(sign_in):
    name, phone = f"IPD{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"

    # Reception: register and admit to the first free bed.
    page = sign_in("receptionist")
    page.on("dialog", lambda d: d.accept("Patient asleep") if d.type == "prompt" else d.accept())
    register(page, name, phone)
    page.get_by_label("Admitting consultant").select_option(label="Dr Demo Sharma")
    page.get_by_label(re.compile("^Bed")).select_option(index=1)
    page.get_by_label("Reason for admission").fill("Community acquired pneumonia")
    page.get_by_role("button", name="Admit", exact=True).click()
    expect(page.get_by_text(re.compile(r"ADM/\d{4}-\d{2}/\d{6}"))).to_be_visible()
    stay = page.url

    # Doctor: order a medicine on the inpatient visit.
    page = sign_in("doctor")
    page.goto(stay)
    page.get_by_role("link", name="Vitals, rounds notes & prescriptions").click()
    expect(page.get_by_text("Inpatient stay open")).to_be_visible()
    page.get_by_label("Drug 1").fill("Paracetamol")
    page.get_by_role("button", name="Issue prescription").click()
    expect(page.get_by_text(re.compile("Paracetamol"))).to_be_visible()

    # Nurse: chart a dose, then move the patient.
    page = sign_in("nurse")
    page.goto(stay)
    page.get_by_role("button", name="Give Paracetamol").click()
    expect(page.get_by_text("1 given")).to_be_visible()
    page.get_by_label("Move to bed").select_option(index=1)
    page.get_by_label("Reason for move").fill("Needs closer observation")
    page.get_by_role("button", name="Transfer").click()
    expect(page.get_by_text(re.compile("current · Needs closer observation"))).to_be_visible()

    # Doctor: write the summary and discharge.
    page = sign_in("doctor")
    page.goto(stay)
    page.get_by_label(re.compile("^Diagnosis")).fill("Pneumonia")
    page.get_by_label("Course in hospital").fill("Improved on treatment")
    page.get_by_label("Condition at discharge").fill("Stable, afebrile")
    page.get_by_role("button", name="Sign & discharge").click()
    expect(page.get_by_text("Discharged", exact=True)).to_be_visible()
    expect(page.get_by_text(re.compile("Signed by Demo Doctor"))).to_be_visible()
    expect(page.get_by_role("button", name="Give Paracetamol")).to_have_count(0)

    # Housekeeping: leave the beds free again, or repeated runs use them all up.
    page = sign_in("nurse")
    page.get_by_role("link", name="Bed board").first.click()
    expect(page.get_by_role("heading", name="Bed board")).to_be_visible()
    page.locator("select[aria-label^='Status of']").first.wait_for()
    for label in [s.get_attribute("aria-label") for s in page.locator("select[aria-label^='Status of']").all() if s.input_value() == "CLEANING"]:
        page.get_by_label(label).select_option("AVAILABLE")
        expect(page.get_by_label(label)).to_have_value("AVAILABLE")
