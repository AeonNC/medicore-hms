"""A doctor drafts a birth record and someone else registers it, giving a number."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL


def test_birth_record_is_drafted_then_registered(sign_in):
    mother = f"Mother {random.randint(10000, 99999)}"
    page = sign_in("doctor")
    page.goto(f"{BASE_URL}/records")
    page.get_by_label("Born at").fill("2026-01-15T08:30")
    page.get_by_label("Place of birth").fill("Labour ward")
    page.get_by_label("Mother name").fill(mother)
    page.get_by_label("Address").fill("4 Hill Street")
    page.get_by_label("Attended by").fill("Dr Demo Sharma")
    page.get_by_role("button", name="Save draft").click()
    row = page.get_by_role("row").filter(has_text=mother)
    expect(row).to_contain_text("Draft")
    expect(row.get_by_role("button", name="Verify and register")).to_have_count(0)

    page = sign_in("super_admin")
    page.on("dialog", lambda d: d.accept())
    page.goto(f"{BASE_URL}/records")
    row = page.get_by_role("row").filter(has_text=mother)
    row.get_by_role("button", name="Verify and register").click()
    expect(row).to_contain_text("Registered")
    expect(row).to_contain_text(re.compile(r"BR/\d{4}-\d{2}/\d{6}"))
    expect(row.get_by_role("button", name="Print or save as PDF")).to_be_visible()
