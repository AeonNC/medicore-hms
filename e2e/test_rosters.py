"""HR rosters a doctor and publishes; the doctor sees the shift and asks for leave; HR approves it."""
import random
from datetime import date, timedelta

from playwright.sync_api import expect

from conftest import BASE_URL


def test_roster_publish_and_leave_approval(sign_in):
    tag = random.randint(1000, 9999)
    shift, kind = f"Day {tag}", f"Casual {tag}"
    today = date.today()
    # A weekday well ahead, so earlier runs do not collide with it.
    leave_day = today + timedelta(days=random.randint(40, 300))
    if leave_day.isoweekday() == 7:
        leave_day += timedelta(days=1)
    if (leave_day.month, leave_day.day) == (3, 31):
        leave_day += timedelta(days=2)

    page = sign_in("super_admin")
    page.on("dialog", lambda d: d.accept())
    page.goto(f"{BASE_URL}/leave")
    page.get_by_label("Type name").fill(kind)
    page.get_by_role("button", name="Add leave type").click()
    expect(page.get_by_role("cell", name=kind)).to_be_visible()

    page = sign_in("hr_manager")
    page.goto(f"{BASE_URL}/roster")
    page.get_by_label("Shift name").fill(shift)
    page.get_by_role("button", name="Add shift").click()
    cell = page.get_by_label(f"Add shift for Dr Demo Sharma on {today.isoformat()}")
    remove = page.get_by_role("button", name=f"for Dr Demo Sharma on {today.isoformat()}")
    # Free today's slot if an earlier run used it.
    cell.wait_for()
    while page.get_by_role("button", name=f"for Dr Demo Sharma on {today.isoformat()}").count():
        before = remove.count()
        remove.first.click()
        expect(remove).to_have_count(before - 1)
    cell.select_option(label=shift)
    expect(page.get_by_role("button", name=f"Remove {shift} for Dr Demo Sharma on {today.isoformat()}")).to_be_visible()
    page.get_by_role("button", name="Publish week").click()
    expect(page.get_by_role("button", name="Publish week")).to_be_disabled()

    page = sign_in("doctor")
    page.get_by_role("link", name="My work").click()
    expect(page.get_by_role("cell", name=shift)).to_be_visible()
    page.get_by_label("Leave type").select_option(label=f"{kind} (paid)")
    page.get_by_label("First day").fill(leave_day.isoformat())
    page.get_by_label("Last day").fill(leave_day.isoformat())
    page.get_by_role("button", name="Request leave").click()
    expect(page.get_by_role("row").filter(has_text=kind)).to_contain_text("Waiting")

    page = sign_in("hr_manager")
    page.goto(f"{BASE_URL}/leave")
    row = page.get_by_role("row").filter(has_text=kind).filter(has_text="Dr Demo Sharma")
    row.get_by_role("button", name="Approve").click()
    expect(row).to_contain_text("Approved")
    page.goto(f"{BASE_URL}/attendance")
    expect(page.get_by_role("heading", name="Month")).to_be_visible()
    expect(page.get_by_role("cell", name="Dr Demo Sharma").first).to_be_visible()
