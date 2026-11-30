"""Add an asset and retire it; send stock back to a supplier."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL


def test_asset_history_and_supplier_return(sign_in):
    name = f"Monitor {random.randint(10000, 99999)}"
    page = sign_in("store_manager")
    answers: list[str] = []
    page.on("dialog", lambda d: d.accept(answers.pop(0)) if d.type == "prompt" else d.accept())

    page.goto(f"{BASE_URL}/assets")
    page.get_by_label("Asset name").fill(name)
    page.get_by_label("Location", exact=True).fill("Store room")
    page.get_by_role("button", name="Add asset").click()
    row = page.get_by_role("row").filter(has_text=name)
    answers.append("Beyond repair")
    row.get_by_role("button", name="Retire").click()
    expect(row.get_by_text("Retired: Beyond repair")).to_be_visible()
    expect(row.get_by_role("button")).to_have_count(0)

    reason = f"Recall {random.randint(10000, 99999)}"
    page.goto(f"{BASE_URL}/purchasing")
    page.get_by_label("Store").select_option(label="Central Store (DEMO)")
    page.get_by_label("Return to").select_option(label="Demo Pharma Distributors (DEMO)")
    paracetamol = page.get_by_label("Batch to return").locator("option", has_text="Paracetamol").first
    page.get_by_label("Batch to return").select_option(paracetamol.get_attribute("value"))
    page.get_by_label("Return quantity").fill("1")
    page.get_by_label("Why it goes back").fill(reason)
    page.get_by_role("button", name="Record return").click()
    expect(page.get_by_role("row").filter(has_text=reason)).to_contain_text(re.compile(r"SRN/"))
