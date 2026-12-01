"""Salary set, pay run prepared and finalised, and the doctor sees the payslip."""
import random
import re

from playwright.sync_api import expect

from conftest import BASE_URL


def test_pay_run_to_payslip(sign_in):
    # A finalised month cannot be run again, so each run of this test uses an old month of its own.
    month = f"{random.randint(2001, 2019)}-{random.randint(1, 12):02d}"
    basic = str(random.randint(30000, 90000))

    page = sign_in("hr_manager")
    page.on("dialog", lambda d: d.accept())
    page.goto(f"{BASE_URL}/payroll")
    page.get_by_label("Staff member").select_option(label="Dr Demo Sharma (DEMO-D01)")
    page.get_by_label("From month").fill("2000-01")
    page.get_by_label("Basic pay a month").fill(basic)
    page.get_by_role("button", name="Save salary").click()

    # Earlier runs of this test have finalised later months, which refuses a salary from 2000: that salary then stays.
    expect(page.get_by_text("Saved.").or_(page.get_by_text("finalised; start from a later month"))).to_be_visible()

    started = page.get_by_role("heading", name=re.compile("^Pay run,"))
    taken = page.get_by_text("There is already a pay run for this month")
    for _ in range(10):
        page.get_by_label("Month", exact=True).fill(month)
        page.get_by_role("button", name="Start pay run").click()
        expect(started.or_(taken)).to_be_visible()
        if started.count():
            break
        month = f"{random.randint(2001, 2025)}-{random.randint(1, 12):02d}"
        page.reload()
    expect(started).to_be_visible()
    expect(page.get_by_role("heading", name="Dr Demo Sharma (DEMO-D01)")).to_be_visible()
    page.get_by_role("button", name="Finalise and lock").click()
    expect(page.get_by_text(re.compile(r"PAY/\d{4}-\d{2}/\d{6}")).first).to_be_visible()
    expect(page.get_by_role("button", name="Recalculate")).to_have_count(0)

    page = sign_in("doctor")
    page.goto(f"{BASE_URL}/my-work")
    expect(page.get_by_role("heading", name="My payslips")).to_be_visible()
    expect(page.get_by_text("No payslips yet.")).to_have_count(0)
