"""Diet, discharge to a free bed through housekeeping, and an ambulance trip."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_diet_then_discharge_to_a_free_bed(sign_in):
    name = f"HKP{random.randint(1000, 9999)}"
    page = sign_in("receptionist")
    register(page, name, f"9{random.randint(100000000, 999999999)}")
    page.get_by_label("Admitting consultant").select_option(label="Dr Demo Sharma")
    page.get_by_label(re.compile("^Bed")).select_option(index=1)
    ward, bed = page.get_by_label(re.compile("^Bed")).locator("option:checked").inner_text().split(" (")[0].split(" · ")
    page.get_by_label("Reason for admission").fill("Observation")
    page.get_by_role("button", name="Admit", exact=True).click()
    expect(page.get_by_text(re.compile(r"ADM/\d{4}-\d{2}/\d{6}"))).to_be_visible()
    stay = page.url

    who = re.compile(name)
    page = sign_in("doctor")
    page.goto(f"{BASE_URL}/diet")
    page.get_by_text(re.compile(f"^Order diet for {name}")).click()
    page.get_by_label(re.compile(f"^Diet for {name}")).select_option("DIABETIC")
    page.locator("section").filter(has_text=who).get_by_role("button", name="Order diet").click()
    expect(page.locator("section").filter(has_text=who)).to_contain_text("Diabetic")

    page = sign_in("nurse")
    page.goto(f"{BASE_URL}/diet")
    page.get_by_role("button", name=re.compile(f"^Lunch delivered to {name}")).click()
    expect(page.get_by_role("button", name=re.compile(f"^Lunch delivered to {name}"))).to_be_disabled()

    page = sign_in("doctor")
    page.goto(stay)
    page.get_by_label(re.compile("^Diagnosis")).fill("Observation")
    page.get_by_label("Course in hospital").fill("Uneventful")
    page.get_by_label("Condition at discharge").fill("Stable")
    page.on("dialog", lambda d: d.accept())
    page.get_by_role("button", name="Sign & discharge").click()
    expect(page.get_by_text("Discharged", exact=True)).to_be_visible()

    page = sign_in("nurse")
    page.goto(f"{BASE_URL}/housekeeping")
    cleaned = page.get_by_role("button", name=f"Cleaned: {ward} {bed}", exact=True)
    cleaned.click()
    expect(cleaned).to_have_count(0)
    page.goto(f"{BASE_URL}/beds")
    expect(page.get_by_label(f"Status of {bed}")).to_have_value("AVAILABLE")


def test_ambulance_trip(sign_in):
    tag = random.randint(10000, 99999)
    vehicle, driver = f"KA01X{tag}", f"Driver {tag}"
    page = sign_in("receptionist")
    page.goto(f"{BASE_URL}/ambulance")
    page.get_by_label("Registration number").fill(vehicle)
    page.get_by_role("button", name="Add vehicle").click()
    expect(page.get_by_role("cell", name=vehicle)).to_be_visible()
    page.get_by_label("Caller name").fill(f"Caller {tag}")
    page.get_by_label("Caller phone").fill("9876543210")
    page.get_by_label("Pick up from").fill(f"{tag} Lake Road")
    page.get_by_label("Take to").fill("Main campus")
    page.get_by_role("button", name="Record request").click()

    row = page.get_by_role("row").filter(has_text=f"{tag} Lake Road")
    row.get_by_label(re.compile("^Vehicle for")).select_option(label=vehicle)
    row.get_by_label(re.compile("^Driver for")).fill(driver)
    row.get_by_role("button", name="Assign").click()
    for button, shown in [("Left", "En route"), ("Arrived", "Arrived"), ("Complete", "Completed")]:
        row.get_by_role("button", name=button, exact=True).click()
        expect(row).to_contain_text(shown)
