"""MediCore HMS ops tooling.

  uv run hms.py keygen          print JWT_PRIVATE_KEY and PII_ENCRYPTION_KEY lines for .env
  uv run hms.py create-admin    create the first SUPER_ADMIN account (password printed once)
  uv run hms.py seed-demo       load clearly labelled DEMO organisation data and one user per role
  uv run hms.py import-icd10 F  load ICD-10 codes from a CSV with columns code,title (your licensed WHO/NCHS file)

Reads database settings from the repo-root .env (same keys as the Java API).
"""
import argparse
import base64
import os
import secrets
import uuid
from datetime import date, timedelta
from pathlib import Path

import psycopg
from argon2 import PasswordHasher
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

ROOT = Path(__file__).resolve().parent.parent
CREDENTIALS_FILE = Path(os.environ.get("HMS_CREDENTIALS_FILE") or ROOT / "tools" / ".demo-credentials.txt")  # git-ignored
# Argon2id with the same cost as the API's Argon2PasswordEncoder (Java verifies lanes serially, so p=1).
hasher = PasswordHasher(time_cost=2, memory_cost=16384, parallelism=1, hash_len=32, salt_len=16)

DEMO_DOCTORS = [  # (employee code, name, department code, specialization) - fictional
    ("DEMO-D01", "Dr Demo Sharma", "GMED", "General Medicine"),
    ("DEMO-D02", "Dr Demo Iyer", "PED", "Paediatrics"),
    ("DEMO-D03", "Dr Demo Khan", "CARD", "Cardiology"),
]
DEMO_LAB_TESTS = [  # (code, name, specimen, unit, ref low, ref high, critical low, critical high, price) - DEMO, not clinical advice
    ("DEMO-HB", "Haemoglobin (DEMO)", "BLOOD", "g/dL", 12, 16, 7, 20, 150),
    ("DEMO-K", "Potassium (DEMO)", "BLOOD", "mmol/L", 3.5, 5.1, 2.8, 6.2, 200),
    ("DEMO-FBS", "Fasting glucose (DEMO)", "BLOOD", "mg/dL", 70, 100, 50, 400, 100),
    ("DEMO-URINE-GLU", "Urine glucose (DEMO)", "URINE", None, None, None, None, None, 80),
]
DEMO_PROCEDURES = [  # (code, name, modality, price) - DEMO prices
    ("DEMO-CXR", "Chest X-ray (DEMO)", "XRAY", 400),
    ("DEMO-USG-ABD", "Ultrasound abdomen (DEMO)", "ULTRASOUND", 900),
    ("DEMO-CT-HEAD", "CT head (DEMO)", "CT", 2500),
]
DEMO_TARIFFS = [  # (code, name, category, department code or None, price, GST %) - DEMO prices, not a real rate card
    ("DEMO-REG", "OPD registration", "REGISTRATION", None, 50, 0),
    ("DEMO-OPD", "OPD consultation", "CONSULTATION", None, 300, 0),
    ("DEMO-OPD-CARD", "Cardiology consultation", "CONSULTATION", "CARD", 600, 0),
    ("DEMO-ECG", "ECG (12 lead)", "PROCEDURE", "CARD", 250, 0),
    ("DEMO-DRESS", "Wound dressing", "PROCEDURE", None, 200, 0),
    ("DEMO-CERT", "Medical certificate", "OTHER", None, 100, 18),
]
DEMO_ITEMS = [  # (code, kind, name, generic, form, strength, unit, HSN, GST %, schedule, reorder, MRP, stock) - DEMO stock
    ("DEMO-PCM500", "DRUG", "Paracetamol 500 (DEMO)", "Paracetamol", "TABLET", "500 mg", "TAB", "30049099", 12, "OTC", 200, 2.24, 1000),
    ("DEMO-AMX500", "DRUG", "Amoxicillin 500 (DEMO)", "Amoxicillin", "CAPSULE", "500 mg", "CAP", "30041010", 12, "H", 100, 6.72, 300),
    ("DEMO-PAN40", "DRUG", "Pantoprazole 40 (DEMO)", "Pantoprazole", "TABLET", "40 mg", "TAB", "30049099", 12, "H", 100, 4.48, 60),
    ("DEMO-ORS", "DRUG", "ORS sachet (DEMO)", "Oral rehydration salts", "OTHER", "20.5 g", "SACHET", "30049099", 12, "OTC", 50, 22.40, 120),
    ("DEMO-MOR10", "DRUG", "Morphine 10 mg/ml inj (DEMO)", "Morphine", "INJECTION", "10 mg/ml", "AMP", "30049099", 12, "NDPS", 10, 56.00, 20),
    ("DEMO-GLOVE", "CONSUMABLE", "Examination gloves (DEMO)", None, None, "M", "PIECE", "40151900", 12, "NONE", 500, 5.60, 2000),
]
DEMO_WARDS = [("GW1", "General Ward 1", "GENERAL", "GMED", 8), ("ICU1", "Medical ICU", "ICU", "GMED", 4)]

DEMO_DEPARTMENTS = [  # (code, name, type) - fictional demo structure
    ("GMED", "General Medicine", "CLINICAL"), ("PED", "Paediatrics", "CLINICAL"),
    ("CARD", "Cardiology", "CLINICAL"), ("ORTHO", "Orthopaedics", "CLINICAL"),
    ("EMER", "Emergency", "CLINICAL"), ("LAB", "Laboratory Medicine", "DIAGNOSTIC"),
    ("RAD", "Radiology", "DIAGNOSTIC"), ("PHARM", "Pharmacy", "SUPPORT"),
    ("BILL", "Billing", "ADMINISTRATIVE"), ("HR", "Human Resources", "ADMINISTRATIVE"),
]


def env() -> dict[str, str]:
    values = {}
    # HMS_ENV_FILE points the tool at another database, such as the hosted demo, instead of the local one.
    for line in Path(os.environ.get("HMS_ENV_FILE") or ROOT / ".env").read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            key, value = line.split("=", 1)
            values[key.strip()] = value.split(" #", 1)[0].strip()
    return values


def connect() -> psycopg.Connection:
    e = env()
    return psycopg.connect(host=e["DB_HOST"], port=e.get("DB_PORT", "5433"), dbname=e.get("DB_NAME", "medicore_hms"),
                           user=e["DB_USERNAME"], password=e["DB_PASSWORD"], sslmode=e.get("DB_SSLMODE", "disable"))


def upsert_user(cur, username: str, display_name: str, password: str, facility_id, roles: list[str]) -> None:
    cur.execute("""
        insert into iam.user_account (id, username, display_name, password_hash, facility_id)
        values (%s, %s, %s, %s, %s)
        on conflict (lower(username)) where deleted_at is null
        do update set password_hash = excluded.password_hash, failed_attempts = 0, locked_until = null
        returning id""", (uuid.uuid7(), username, display_name, hasher.hash(password), facility_id))
    user_id = cur.fetchone()[0]
    cur.execute("delete from access.user_role where user_id = %s", (user_id,))
    cur.executemany("""insert into access.user_role (id, user_id, role_id)
                       select %s, %s, id from access.role where code = %s""",
                    [(uuid.uuid7(), user_id, role) for role in roles])
    cur.execute("""insert into audit.audit_log (action, resource_type, resource_id, detail)
                   values ('SEED_USER', 'UserAccount', %s, jsonb_build_object('roles', %s::text[], 'tool', 'hms.py'))""",
                (user_id, roles))


def keygen(_):
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    der = key.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    print(f"JWT_PRIVATE_KEY={base64.b64encode(der).decode()}")
    print(f"PII_ENCRYPTION_KEY={base64.b64encode(secrets.token_bytes(32)).decode()}  # back this up: encrypted data is unreadable without it")


def create_admin(args):
    password = secrets.token_urlsafe(16)
    with connect() as conn, conn.cursor() as cur:
        upsert_user(cur, args.username, "System Administrator", password, None, ["SUPER_ADMIN"])
    print(f"Created {args.username}. Password (shown once, change it after first sign-in): {password}")


def seed_demo(_):
    with connect() as conn, conn.cursor() as cur:
        cur.execute("""insert into org.hospital (id, code, name) values (%s, 'DEMO', 'MediCore Demo Institute (DEMO DATA)')
                       on conflict (code) do update set name = excluded.name returning id""", (uuid.uuid7(),))
        hospital_id = cur.fetchone()[0]
        cur.execute("""insert into org.facility (id, hospital_id, code, name) values (%s, %s, 'MAIN', 'Main Campus (DEMO)')
                       on conflict (hospital_id, code) do update set name = excluded.name returning id""",
                    (uuid.uuid7(), hospital_id))
        facility_id = cur.fetchone()[0]
        cur.executemany("""insert into org.department (id, facility_id, code, name, type) values (%s, %s, %s, %s, %s)
                           on conflict (facility_id, code) where deleted_at is null do nothing""",
                        [(uuid.uuid7(), facility_id, *d) for d in DEMO_DEPARTMENTS])

        cur.execute("select code, id from org.department where facility_id = %s and deleted_at is null", (facility_id,))
        dept = dict(cur.fetchall())
        for code, name, dep, spec in DEMO_DOCTORS:
            cur.execute("""insert into hr.staff (id, employee_code, full_name, staff_type, facility_id, department_id, specialization)
                           values (%s, %s, %s, 'DOCTOR', %s, %s, %s) on conflict (employee_code) do update set full_name = excluded.full_name
                           returning id""", (uuid.uuid7(), code, name, facility_id, dept[dep], spec))
            doctor_id = cur.fetchone()[0]
            cur.execute("update sched.availability set deleted_at = now() where doctor_id = %s and deleted_at is null", (doctor_id,))
            cur.executemany("""insert into sched.availability (id, doctor_id, facility_id, day_of_week, start_time, end_time, slot_minutes)
                               values (%s, %s, %s, %s, '09:00', '13:00', 15)""",
                            [(uuid.uuid7(), doctor_id, facility_id, day) for day in range(1, 7)])  # Monday-Saturday OPD
        for code, name, kind, dep, beds in DEMO_WARDS:
            cur.execute("""insert into org.ward (id, facility_id, department_id, code, name, type) values (%s, %s, %s, %s, %s, %s)
                           on conflict (facility_id, code) where deleted_at is null do update set name = excluded.name returning id""",
                        (uuid.uuid7(), facility_id, dept[dep], code, name, kind))
            ward_id = cur.fetchone()[0]
            cur.executemany("""insert into org.bed (id, ward_id, code, room) values (%s, %s, %s, %s)
                               on conflict (ward_id, code) where deleted_at is null do nothing""",
                            [(uuid.uuid7(), ward_id, f"{code}-{n:02d}", f"R{(n + 1) // 2}") for n in range(1, beds + 1)])

        cur.executemany("""insert into billing.tariff (id, code, name, category, department_id, price, gst_rate)
                           values (%s, %s, %s, %s, %s, %s, %s) on conflict (code) do update set price = excluded.price""",
                        [(uuid.uuid7(), c, n, cat, dept.get(d) if d else None, price, gst) for c, n, cat, d, price, gst in DEMO_TARIFFS])

        cur.executemany("""insert into lab.test (id, code, name, specimen, unit, ref_low, ref_high, critical_low, critical_high, price, gst_rate)
                           values (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 0) on conflict (code) where deleted_at is null do nothing""",
                        [(uuid.uuid7(), *t) for t in DEMO_LAB_TESTS])

        cur.executemany("""insert into radiology.procedure (id, code, name, modality, price, gst_rate)
                           values (%s, %s, %s, %s, %s, 0) on conflict (code) where deleted_at is null do nothing""",
                        [(uuid.uuid7(), *p) for p in DEMO_PROCEDURES])

        # Stores, a supplier, items and opening stock (a second, short-dated pharmacy batch shows the expiry alert).
        stores = {}
        for code, name, kind in [("CENTRAL", "Central Store (DEMO)", "CENTRAL"), ("PHARM", "Main Pharmacy (DEMO)", "PHARMACY")]:
            cur.execute("""insert into inventory.store (id, facility_id, code, name, type) values (%s, %s, %s, %s, %s)
                           on conflict (facility_id, code) do update set name = excluded.name returning id""",
                        (uuid.uuid7(), facility_id, code, name, kind))
            stores[code] = cur.fetchone()[0]
        cur.execute("select id from inventory.supplier where name = 'Demo Pharma Distributors (DEMO)'")
        row = cur.fetchone()
        supplier_id = row[0] if row else uuid.uuid7()
        if not row:
            cur.execute("insert into inventory.supplier (id, name, gstin) values (%s, 'Demo Pharma Distributors (DEMO)', '29AAAAA0000A1Z5')", (supplier_id,))
        today = date.today()
        for code, kind, name, generic, form, strength, unit, hsn, gst, schedule, reorder, mrp, qty in DEMO_ITEMS:
            cur.execute("""insert into inventory.item (id, code, kind, name, generic_name, form, strength, unit, hsn_code, gst_rate, schedule, reorder_level)
                           values (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
                           on conflict (code) do update set name = excluded.name returning id""",
                        (uuid.uuid7(), code, kind, name, generic, form, strength, unit, hsn, gst, schedule, reorder))
            item_id = cur.fetchone()[0]
            lots = [("CENTRAL", f"{code[5:]}-C1", today + timedelta(days=730), qty),
                    ("PHARM", f"{code[5:]}-P1", today + timedelta(days=365), qty // 4),
                    ("PHARM", f"{code[5:]}-P0", today + timedelta(days=45), qty // 20)]
            for store, batch_no, expiry, lot_qty in lots:
                cur.execute("""insert into inventory.batch (id, item_id, batch_no, expiry_date, mrp, purchase_price, supplier_id)
                               values (%s, %s, %s, %s, %s, %s, %s) on conflict (item_id, batch_no) do update set mrp = excluded.mrp
                               returning id""", (uuid.uuid7(), item_id, batch_no, expiry, mrp, round(mrp * 0.7, 2), supplier_id))
                batch_id = cur.fetchone()[0]
                cur.execute("""insert into inventory.stock (store_id, batch_id, item_id, quantity) values (%s, %s, %s, %s)
                               on conflict do nothing returning quantity""", (stores[store], batch_id, item_id, lot_qty))
                if cur.fetchone():  # only the first seed writes opening stock
                    cur.execute("""insert into inventory.stock_ledger (id, store_id, item_id, batch_id, movement, quantity, balance_after, actor_name)
                                   select %s, %s, %s, %s, 'OPENING', %s, sum(quantity), 'DEMO seed' from inventory.stock
                                   where store_id = %s and item_id = %s""",
                                (uuid.uuid7(), stores[store], item_id, batch_id, lot_qty, stores[store], item_id))

        cur.execute("select code, name from access.role order by code")
        lines = ["# DEMO accounts - local testing only. Regenerated on every seed-demo run.", ""]
        for code, name in cur.fetchall():
            username, password = f"demo.{code.lower()}", secrets.token_urlsafe(12)
            upsert_user(cur, username, f"Demo {name}", password, facility_id, [code])
            lines.append(f"{username:28} {password}")
        # The demo doctor account works the queue of Dr Demo Sharma.
        cur.execute("""update hr.staff set user_id = (select id from iam.user_account where lower(username) = 'demo.doctor' and deleted_at is null)
                       where employee_code = 'DEMO-D01'""")
    CREDENTIALS_FILE.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"DEMO data loaded. Credentials written to {CREDENTIALS_FILE}")


def import_icd10(args):
    import csv
    with open(args.file, newline="", encoding="utf-8-sig") as f:
        rows = [(r["code"].strip().upper(), r["title"].strip()) for r in csv.DictReader(f) if r.get("code") and r.get("title")]
    with connect() as conn, conn.cursor() as cur:
        cur.executemany("""insert into clinical.icd10 (code, title, demo) values (%s, %s, false)
                           on conflict (code) do update set title = excluded.title, demo = false""", rows)
    print(f"Imported {len(rows)} ICD-10 codes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(required=True)
    sub.add_parser("keygen").set_defaults(run=keygen)
    admin = sub.add_parser("create-admin")
    admin.add_argument("--username", default="admin")
    admin.set_defaults(run=create_admin)
    sub.add_parser("seed-demo").set_defaults(run=seed_demo)
    icd = sub.add_parser("import-icd10")
    icd.add_argument("file")
    icd.set_defaults(run=import_icd10)
    args = parser.parse_args()
    args.run(args)
