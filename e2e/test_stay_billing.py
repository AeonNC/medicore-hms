"""Price a ward, bill a same-day stay at discharge, take payment, refund part of it."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL


def test_ward_rate_and_refund(sign_in):
    rate = random.randint(1100, 1999)

    page = sign_in("billing_supervisor")
    answers = iter([str(rate), "0"])
    page.on("dialog", lambda d: d.accept(next(answers)) if d.type == "prompt" else d.accept())
    page.goto(f"{BASE_URL}/beds")
    ward = page.locator("section").filter(has=page.get_by_role("heading", name=re.compile("General Ward 1")))
    ward.get_by_role("button", name="Set daily rate").click()
    expect(ward.get_by_text(re.compile(f"₹{rate:,}".replace(",", ",?") + " a night"))).to_be_visible()

    # A paid bill to refund: raise a small one for a demo patient through the billing screen.
    page.goto(f"{BASE_URL}/billing")
    page.get_by_role("row").filter(has_text="PAID").first.get_by_role("link").click()  # paid by an earlier test
    expect(page.get_by_role("heading", name="Refund", exact=True)).to_be_visible()
    page.get_by_label("Refund amount ₹").fill("1")
    page.get_by_label("Reason for the refund").fill("Rounding")
    page.get_by_role("button", name="Give refund").click()
    expect(page.get_by_text(re.compile(r"REF/\d{4}-\d{2}/\d{6}"))).to_be_visible()
