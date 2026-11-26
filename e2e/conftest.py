"""Runs against a live stack: API + web app + database loaded with `tools/hms.py seed-demo`."""
import os
from pathlib import Path

import pytest
from playwright.sync_api import Page, expect

BASE_URL = os.environ.get("E2E_BASE_URL", "http://localhost:5173")
CREDENTIALS = Path(__file__).resolve().parent.parent / "tools" / ".demo-credentials.txt"


@pytest.fixture(scope="session")
def demo_passwords() -> dict[str, str]:
    return dict(line.split() for line in CREDENTIALS.read_text().splitlines() if line.startswith("demo."))


@pytest.fixture
def sign_in(page: Page, demo_passwords):
    def _sign_in(role: str) -> Page:
        page.context.clear_cookies()  # drop the previous role's refresh cookie so /login shows the form
        page.goto(f"{BASE_URL}/login")
        page.get_by_label("Username").fill(f"demo.{role}")
        page.get_by_label("Password").fill(demo_passwords[f"demo.{role}"])
        page.get_by_role("button", name="Sign in").click()
        expect(page.get_by_role("button", name="Sign out")).to_be_visible()
        return page
    return _sign_in
