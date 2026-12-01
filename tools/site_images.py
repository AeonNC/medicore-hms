"""Draws the website's icons and link-preview image. Run after changing the logo or the name:

    e2e/.venv/Scripts/python.exe tools/site_images.py
"""
import json
import struct
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parent.parent
STATIC = ROOT / "apps" / "site" / "static"
SITE = json.loads((ROOT / "apps" / "site" / "site.config.json").read_text(encoding="utf-8"))
LOGO = (STATIC / "favicon.svg").read_text(encoding="utf-8")


def shot(page, width: int, height: int, html: str) -> bytes:
    page.set_viewport_size({"width": width, "height": height})
    page.set_content(f"<style>body{{margin:0;font-family:system-ui,'Segoe UI',sans-serif}}svg{{display:block}}</style>{html}")
    return page.screenshot(omit_background=True)


def icon(page, size: int) -> bytes:
    return shot(page, size, size, LOGO.replace("<svg ", f'<svg width="{size}" height="{size}" '))


def ico(png: bytes, size: int) -> bytes:
    """An .ico file holding one PNG."""
    return struct.pack("<HHH", 0, 1, 1) + struct.pack("<BBBBHHII", size, size, 0, 0, 1, 32, len(png), 22) + png


with sync_playwright() as p:
    browser = p.chromium.launch()
    page = browser.new_page()
    for name, size in [("apple-touch-icon.png", 180), ("icon-192.png", 192), ("icon-512.png", 512)]:
        (STATIC / name).write_bytes(icon(page, size))
    (STATIC / "favicon.ico").write_bytes(ico(icon(page, 32), 32))
    title = SITE["name"].replace("&", "&amp;").replace("<", "&lt;")
    (STATIC / "og.png").write_bytes(shot(page, 1200, 630, f"""
        <div style="width:1200px;height:630px;background:#0b6bcb;color:#fff;display:flex;flex-direction:column;justify-content:center;padding:0 90px;box-sizing:border-box">
          <div style="font-size:72px;font-weight:700;line-height:1.15">{title}</div>
          <div style="font-size:36px;margin-top:28px">Doctors, tests and hospital care</div>
          {'<div style="font-size:30px;margin-top:40px">DEMO</div>' if SITE["demo"] else ''}
        </div>"""))
    browser.close()
print("Images written to", STATIC)
