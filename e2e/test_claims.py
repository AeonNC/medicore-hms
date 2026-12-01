"""Insured patient: bill, claim, decision, insurer payment, then match it to a statement line."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL


def test_claim_to_settlement_and_matching(sign_in):
    name, phone = f"INS{random.randint(1000, 9999)}", f"9{random.randint(100000000, 999999999)}"
    reference = f"NEFT{random.randint(100000, 999999)}"

    page = sign_in("receptionist")
    page.goto(f"{BASE_URL}/patients")
    page.get_by_role("button", name="Register new").click()
    page.get_by_label("First name *").fill(name)
    page.get_by_label("Mobile", exact=True).fill(phone)
    page.get_by_label("…or age (years)").fill("50")
    page.get_by_label("Insurer name").fill("Demo Health Insurance")
    page.get_by_label("Policy number").fill("POL998877")
    page.get_by_label(re.compile("Privacy notice")).check()
    page.get_by_role("button", name="Register", exact=True).click()
    expect(page.get_by_role("heading", name=name)).to_be_visible()

    page = sign_in("cashier")
    answers: list[str] = []
    page.on("dialog", lambda d: d.accept(answers.pop(0)) if d.type == "prompt" else d.accept())
    page.goto(f"{BASE_URL}/billing")
    page.get_by_label("Find patient for bill").fill(phone)
    page.get_by_role("button", name="Find").click()
    page.get_by_role("button", name="Start bill").click()
    page.get_by_label("Service").select_option(index=1)
    page.get_by_role("button", name="Add", exact=True).click()
    page.get_by_role("button", name="Finalise bill").click()
    page.get_by_role("button", name="Start insurance claim").click()

    row = page.get_by_role("row").filter(has_text=name)
    row.get_by_role("button", name="Submit bills").click()
    expect(row.get_by_text("Waiting for decision")).to_be_visible()
    answers.extend(["1", ""])
    row.get_by_role("button", name="Record decision").click()
    expect(row.get_by_text("Approved, not paid")).to_be_visible()
    expect(row.get_by_role("button", name="Record payment")).to_have_count(0)  # not the cashier's to settle

    page = sign_in("billing_supervisor")
    page.goto(f"{BASE_URL}/insurance")
    row = page.get_by_role("row").filter(has_text=name)
    answers.append(reference)  # the dialog handler added above stays on this page
    row.get_by_role("button", name="Record payment").click()
    expect(row.get_by_text("Paid", exact=True)).to_be_visible()
    page.goto(f"{BASE_URL}/matching")
    expect(page.get_by_role("cell", name=reference)).to_be_visible()
    page.get_by_role("textbox").fill(f"{reference}, 1")
    page.get_by_role("button", name="Match").click()
    expect(page.get_by_text("1 matched.")).to_be_visible()
    expect(page.get_by_role("cell", name=reference)).to_have_count(0)
