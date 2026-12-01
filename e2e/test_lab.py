"""Order from a visit, sample, critical result, acknowledgement, validation."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_one_lab_order_from_visit_to_validated_result(sign_in):
    name, phone = f"LAB{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"

    page = sign_in("receptionist")
    page.on("dialog", lambda d: d.accept("Doctor informed") if d.type == "prompt" else d.accept())
    register(page, name, phone)
    page.get_by_label("Doctor").select_option(label="Dr Demo Sharma · General Medicine")
    page.get_by_role("button", name="Walk-in: issue token now").click()
    expect(page.get_by_text(re.compile(r"Walk-in token \d+ issued"))).to_be_visible()

    page = sign_in("doctor")
    page.get_by_role("link", name="My consultations").first.click()
    page.get_by_role("row", name=re.compile(name)).get_by_role("button", name="Open").click()
    page.get_by_label("Potassium (DEMO)").check()
    page.get_by_role("button", name="Send to lab").click()
    page.get_by_role("link", name="Potassium (DEMO)").click()
    expect(page.get_by_text("To collect")).to_be_visible()
    order_url = page.url

    page = sign_in("nurse")
    page.goto(order_url)
    page.get_by_role("button", name="Collect sample").click()
    expect(page.get_by_text(re.compile(r"LAB/\d{4}-\d{2}/\d{6}"))).to_be_visible()

    page = sign_in("lab_tech")
    page.goto(order_url)
    page.get_by_role("button", name="Receive in lab").click()
    page.get_by_label("Result for Potassium (DEMO)").fill("7.2")
    page.get_by_role("button", name="Save").click()
    expect(page.get_by_text("critical", exact=True)).to_be_visible()

    page = sign_in("doctor")
    page.goto(order_url)
    expect(page.get_by_text("Not yet available")).to_be_visible()  # not validated yet
    page.goto(f"{BASE_URL}/lab")
    alert = page.get_by_role("listitem").filter(has_text=name)
    expect(alert).to_contain_text("7.2")  # but the critical value is not held back
    alert.get_by_role("button", name="Acknowledge").click()
    expect(alert).to_have_count(0)

    page = sign_in("pathologist")
    page.goto(order_url)
    page.get_by_role("button", name="Validate results").click()
    expect(page.get_by_role("button", name="Print report (or save as PDF)")).to_be_visible()

    page = sign_in("doctor")
    page.goto(order_url)
    expect(page.get_by_text("7.2")).to_be_visible()
