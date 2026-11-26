import re
import uuid

from playwright.sync_api import expect

from conftest import BASE_URL


def test_wrong_password_shows_error(page):
    page.goto(f"{BASE_URL}/login")
    page.get_by_label("Username").fill("demo.hospital_admin")
    page.get_by_label("Password").fill("not-the-password")
    page.get_by_role("button", name="Sign in").click()
    expect(page.get_by_role("alert")).to_contain_text("Incorrect username or password")


def test_admin_adds_and_removes_department(sign_in):
    page = sign_in("hospital_admin")
    page.get_by_role("link", name="Departments").first.click()
    code = "E2E" + uuid.uuid4().hex[:6].upper()
    page.get_by_label("Code").fill(code)
    page.get_by_label("Name").fill("E2E Test Department")
    page.get_by_role("button", name="Add").click()
    row = page.get_by_role("row", name=re.compile(code))
    expect(row).to_be_visible()

    page.once("dialog", lambda d: d.accept())
    row.get_by_role("button", name="Remove").click()
    expect(row).to_have_count(0)


def test_session_survives_reload(sign_in):
    page = sign_in("hospital_admin")
    page.reload()
    expect(page.get_by_role("button", name="Sign out")).to_be_visible()


def test_receptionist_cannot_reach_admin_pages(sign_in):
    page = sign_in("receptionist")
    expect(page.get_by_role("link", name="Users")).to_have_count(0)
    page.goto(f"{BASE_URL}/admin/users")
    expect(page).to_have_url(f"{BASE_URL}/")


def test_auditor_verifies_audit_chain(sign_in):
    page = sign_in("auditor")
    page.get_by_role("link", name="Audit log").first.click()
    page.get_by_role("button", name="Verify hash chain").click()
    expect(page.get_by_text(re.compile(r"Intact: \d+ sealed entries verified"))).to_be_visible()
