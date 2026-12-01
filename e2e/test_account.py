"""Temporary password, forced change, two-factor set-up and sign-in with a code."""
import base64
import hashlib
import hmac
import struct
import time

from playwright.sync_api import expect

from conftest import BASE_URL


def totp(secret: str, steps_from_now: int = 0) -> str:
    key = base64.b32decode(secret + "=" * (-len(secret) % 8))
    digest = hmac.new(key, struct.pack(">Q", int(time.time()) // 30 + steps_from_now), hashlib.sha1).digest()
    offset = digest[-1] & 0xF
    return f"{(struct.unpack('>I', digest[offset:offset + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def submit_login(page, username, password):
    expect(page.get_by_role("button", name="Sign in")).to_be_visible()  # not the Users form we just left
    page.get_by_label("Username").fill(username)
    page.get_by_label("Password").fill(password)
    page.get_by_role("button", name="Sign in").click()


def test_reset_forced_change_and_two_factor(sign_in):
    page = sign_in("super_admin")
    username = f"a-e2e{int(time.time())}"
    first, chosen = "First-Password-1234", "Chosen-Password-5678"

    page.goto(f"{BASE_URL}/admin/users")
    page.get_by_label("Username").fill(username)
    page.get_by_label("Full name").fill("E2E Account")
    page.get_by_label("Initial password").fill(first)
    page.get_by_label("Facility").select_option("")  # all facilities
    page.get_by_label("Nurse").check()
    page.get_by_role("button", name="Create user").click()
    page.on("dialog", lambda dialog: dialog.accept())
    page.get_by_role("row").filter(has_text=username).get_by_role("button", name="Reset password").click()
    temporary = page.get_by_test_id("temporary-password").inner_text()
    page.get_by_role("button", name="Sign out").click()

    submit_login(page, username, temporary)
    expect(page.get_by_role("heading", name="Change your password")).to_be_visible()
    expect(page.get_by_role("navigation")).to_have_count(0)
    page.get_by_label("Current password").fill(temporary)
    page.get_by_label("New password", exact=True).fill(chosen)
    page.get_by_label("Repeat new password").fill("something else entirely")
    page.get_by_role("button", name="Change password").click()
    expect(page.get_by_text("The passwords do not match")).to_be_visible()
    page.get_by_label("Repeat new password").fill(chosen)
    page.get_by_role("button", name="Change password").click()
    expect(page.get_by_role("navigation")).to_have_count(1)

    page.get_by_role("link", name="My account").click()
    page.get_by_label("Your password").fill(chosen)
    page.get_by_role("button", name="Set up two-factor").click()
    secret = page.get_by_test_id("totp-secret").inner_text().replace(" ", "")
    page.get_by_label("Code from the app").fill(totp(secret))
    page.get_by_role("button", name="Turn on").click()
    expect(page.get_by_test_id("recovery-codes").get_by_role("listitem")).to_have_count(10)
    page.get_by_role("button", name="I have saved these codes").click()
    expect(page.get_by_text("Two-factor sign-in is on")).to_be_visible()
    page.get_by_role("button", name="Sign out").click()

    submit_login(page, username, chosen)
    page.get_by_label("Code from your authenticator app").fill(totp(secret, 1))  # the set-up code cannot be reused
    page.get_by_role("button", name="Sign in").click()
    expect(page.get_by_role("button", name="Sign out")).to_be_visible()


def test_new_user_is_limited_to_the_chosen_facility(sign_in):
    page = sign_in("super_admin")
    username = f"a-fac{int(time.time())}"
    page.goto(f"{BASE_URL}/admin/users")
    page.get_by_label("Username").fill(username)
    page.get_by_label("Full name").fill("E2E Facility")
    page.get_by_label("Initial password").fill("First-Password-1234")
    page.get_by_label("Nurse").check()
    page.get_by_role("button", name="Create user").click()
    expect(page.get_by_text("Choose a facility")).to_be_visible()  # no silent default
    page.get_by_label("Facility").select_option(label="Main Campus (DEMO)")
    page.get_by_role("button", name="Create user").click()
    # Accounts are listed 50 at a time by username, and test runs add up.
    expect(page.get_by_label("Username")).to_have_value("")
    row = page.get_by_role("row").filter(has_text=username)
    following = page.get_by_role("button", name="Next page")
    page.get_by_role("cell", name="demo.doctor").or_(following).first.wait_for()
    while not row.count() and following.count() and following.is_enabled():
        following.click()
        page.wait_for_load_state("networkidle")
    expect(row).to_contain_text("Main Campus (DEMO)")
