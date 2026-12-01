"""Order imaging from a visit, book and perform it, report a critical finding, sign."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL
from test_reception import register


def test_one_imaging_order_from_visit_to_signed_report(sign_in):
    name, phone = f"RAD{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"

    page = sign_in("receptionist")
    page.on("dialog", lambda d: d.accept("Team informed") if d.type == "prompt" else d.accept())
    register(page, name, phone)
    page.get_by_label("Doctor").select_option(label="Dr Demo Sharma · General Medicine")
    page.get_by_role("button", name="Walk-in: issue token now").click()
    expect(page.get_by_text(re.compile(r"Walk-in token \d+ issued"))).to_be_visible()

    page = sign_in("doctor")
    page.get_by_role("link", name="My consultations").first.click()
    page.get_by_role("row", name=re.compile(name)).get_by_role("button", name="Open").click()
    page.get_by_label("Imaging procedure").select_option(label="Chest X-ray (DEMO)")
    page.get_by_role("button", name="Send to radiology").click()
    page.get_by_role("link", name="Chest X-ray (DEMO)").click()
    expect(page.get_by_text("To book")).to_be_visible()
    order_url = page.url

    page = sign_in("radiology_tech")
    page.goto(order_url)
    page.get_by_label("Date and time").fill("2030-01-15T10:30")
    page.get_by_role("button", name="Book").click()
    page.get_by_role("button", name="Mark performed").click()
    expect(page.get_by_text(re.compile("no images stored"))).to_be_visible()

    page = sign_in("radiologist")
    page.goto(order_url)
    page.get_by_label("Findings").fill("Air in the left pleural space")
    page.get_by_label("Impression").fill("Left pneumothorax")
    page.get_by_label(re.compile("Critical finding")).check()
    page.get_by_role("button", name="Save draft").click()
    expect(page.get_by_text("not signed")).to_be_visible()

    page = sign_in("doctor")
    page.goto(order_url)
    expect(page.get_by_text("Not yet available")).to_be_visible()
    page.goto(f"{BASE_URL}/radiology")
    alert = page.get_by_role("listitem").filter(has_text=name)
    expect(alert).to_contain_text("Left pneumothorax")
    alert.get_by_role("button", name="Acknowledge").click()
    expect(alert).to_have_count(0)

    page = sign_in("radiologist")
    page.goto(order_url)
    page.get_by_role("button", name="Sign report").click()
    expect(page.get_by_text(re.compile("Signed by Demo Radiologist"))).to_be_visible()

    page = sign_in("doctor")
    page.goto(order_url)
    expect(page.get_by_text("Left pneumothorax")).to_be_visible()
