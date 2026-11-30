"""An unidentified arrival is triaged, treated and closed with an outcome."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL


def test_unidentified_arrival_to_outcome(sign_in):
    complaint = f"Road accident {random.randint(10000, 99999)}"
    answers: list[str] = []

    page = sign_in("receptionist")
    page.on("dialog", lambda d: d.accept(answers.pop(0)) if d.type == "prompt" else d.accept())
    page.goto(f"{BASE_URL}/emergency")
    page.get_by_label("Patient cannot be identified").check()
    page.get_by_label("Estimated age").fill("35")
    page.get_by_label("Complaint").fill(complaint)
    page.get_by_label("Duty doctor").select_option(label="Dr Demo Sharma")
    page.get_by_role("button", name="Register arrival").click()
    row = page.get_by_role("row").filter(has_text=complaint)
    expect(row).to_contain_text("Not triaged")

    page = sign_in("nurse")
    page.goto(f"{BASE_URL}/emergency")
    row = page.get_by_role("row").filter(has_text=complaint)
    row.get_by_label(re.compile("^Urgency of")).select_option("IMMEDIATE")
    expect(row.get_by_text("Immediate").first).to_be_visible()
    answers.append("Resus 1")
    row.get_by_role("button", name="Start treatment").click()
    expect(row).to_contain_text("Resus 1")

    page = sign_in("doctor")
    page.goto(f"{BASE_URL}/emergency")
    row = page.get_by_role("row").filter(has_text=complaint)
    row.get_by_role("link").click()
    expect(page.get_by_text("Emergency visit open")).to_be_visible()
    expect(page.get_by_role("button", name="Finish visit")).to_have_count(0)
    page.goto(f"{BASE_URL}/emergency")
    answers.append("Fracture splinted, sent to orthopaedic centre")
    row.get_by_label(re.compile("^Outcome for")).select_option("TRANSFERRED")
    expect(row).to_contain_text("sent to orthopaedic centre")
    expect(row.get_by_label(re.compile("^Outcome for"))).to_have_count(0)
