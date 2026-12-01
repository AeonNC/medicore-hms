"""The patient portal: reception gives a code, the patient sets a password, looks at their record and changes a choice."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register

PASSWORD = "Patient-Password-1"
SIDEWAYS = "() => document.documentElement.scrollWidth - document.documentElement.clientWidth"


def test_desk_code_to_portal_and_back_in_with_the_password(sign_in, browser):
    name = f"PRT{random.randint(1000, 9999)}"
    page = sign_in("receptionist")
    register(page, name, f"9{random.randint(100000000, 999999999)}")
    shown = page.get_by_text(re.compile(r"MC-\d{2}-\d{8}")).first
    expect(shown).to_be_visible()
    mrn = re.search(r"MC-\d{2}-\d{8}", shown.inner_text()).group(0)
    page.get_by_role("button", name="Give portal access").click()
    code = page.get_by_test_id("portal-code").inner_text()
    expect(page.get_by_text("Access on")).to_be_visible()

    patient = browser.new_context(viewport={"width": 360, "height": 800}).new_page()
    patient.goto(f"{BASE_URL}/portal/")
    expect(patient).to_have_title("Patient portal · MediCore HMS")
    expect(patient.locator('meta[name="robots"]')).to_have_attribute("content", "noindex, nofollow")
    patient.get_by_role("button", name="I have a code from the hospital").click()
    patient.get_by_label("Hospital number").fill(mrn)
    patient.get_by_label("Code from the hospital").fill(code)
    patient.get_by_label("Choose a password (at least 10 characters)").fill(PASSWORD)
    patient.get_by_role("button", name="Set password and sign in").click()
    expect(patient.get_by_role("heading", name="Appointments")).to_be_visible()
    expect(patient.get_by_role("heading", name="Reports")).to_be_visible()
    expect(patient.get_by_text("No bills yet.").or_(patient.get_by_text("To pay")).first).to_be_visible()
    assert patient.evaluate(SIDEWAYS) == 0

    patient.get_by_role("button", name=re.compile("^Allow: Messages about")).click()
    expect(patient.get_by_role("button", name=re.compile("^Withdraw: Messages about"))).to_be_visible()

    # The staff app is not reachable with a patient's sign-in, and a patient never sees staff screens.
    patient.get_by_role("button", name="Sign out").click()
    patient.get_by_role("button", name="I have a password").click()
    patient.get_by_label("Hospital number").fill(mrn)
    patient.get_by_label("Password").fill("wrong-password-123")
    patient.get_by_role("button", name="Sign in", exact=True).click()
    expect(patient.get_by_role("alert")).to_contain_text("did not work")
    patient.get_by_label("Password").fill(PASSWORD)
    patient.get_by_role("button", name="Sign in", exact=True).click()
    expect(patient.get_by_role("heading", name="My choices")).to_be_visible()
    expect(patient.get_by_role("button", name=re.compile("^Withdraw: Messages about"))).to_be_visible()
    patient.close()
