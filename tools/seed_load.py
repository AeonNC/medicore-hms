"""Adds many invented patients to a SCRATCH database, for the load test. Never run it on real data.

    tools/.venv/Scripts/python.exe tools/seed_load.py --db medicore_restore_drill --patients 500000

Names are common Indian names picked at random; there are no phone numbers or identifiers. Marker: MRN starts with LT-.
"""
import argparse
import time

import psycopg

import hms

GIVEN = ["Aarav", "Aditi", "Aisha", "Ajay", "Akash", "Amit", "Ananya", "Anil", "Anita", "Arjun", "Asha", "Bharat", "Deepa", "Dinesh", "Divya",
         "Farhan", "Gita", "Harish", "Ishaan", "Jaya", "Kavita", "Kiran", "Lakshmi", "Manoj", "Meera", "Mohan", "Nandini", "Neha", "Pooja",
         "Prakash", "Priya", "Rahul", "Rajesh", "Ravi", "Rekha", "Rohit", "Sanjay", "Sara", "Sunita", "Suresh", "Tara", "Uma", "Vikram", "Vinod"]
FAMILY = ["Agarwal", "Banerjee", "Bhat", "Chopra", "Das", "Desai", "Gupta", "Iyer", "Jain", "Joshi", "Kapoor", "Khan", "Kumar", "Mehta", "Menon",
          "Mishra", "Nair", "Patel", "Pillai", "Rao", "Reddy", "Shah", "Sharma", "Singh", "Sinha", "Thomas", "Verma", "Yadav"]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", required=True)
    parser.add_argument("--patients", type=int, default=500_000)
    args = parser.parse_args()
    if args.db == hms.env().get("DB_NAME", "medicore_hms"):
        raise SystemExit("Refusing to add test patients to the live database. Use a scratch copy.")
    e = hms.env()
    batch = 50_000
    with psycopg.connect(host=e["DB_HOST"], port=e.get("DB_PORT", "5433"), dbname=args.db, user=e["DB_USERNAME"], password=e["DB_PASSWORD"],
                         sslmode=e.get("DB_SSLMODE", "disable"), autocommit=True) as conn:
        facility = conn.execute("select id from org.facility order by created_at limit 1").fetchone()[0]
        start = conn.execute("select count(*) from patient.patient where mrn like 'LT-%'").fetchone()[0]
        began = time.time()
        for first in range(start + 1, start + args.patients + 1, batch):
            last = min(first + batch - 1, start + args.patients)
            conn.execute("""
                insert into patient.patient (id, mrn, given_name, family_name, sex, date_of_birth, facility_id, notice_version)
                select gen_random_uuid(), 'LT-26-' || lpad(g::text, 8, '0'),
                       (%s::text[])[1 + floor(random() * %s)::int], (%s::text[])[1 + floor(random() * %s)::int],
                       (array['MALE', 'FEMALE'])[1 + g %% 2], date '1940-01-01' + (random() * 28000)::int, %s, 'v1'
                from generate_series(%s, %s) g""", (GIVEN, len(GIVEN), FAMILY, len(FAMILY), facility, first, last))
            print(f"{last - start:>9,} added, {time.time() - began:5.0f} s", flush=True)
        conn.execute("analyze patient.patient")
        total = conn.execute("select count(*) from patient.patient").fetchone()[0]
    print(f"Done: {total:,} patients in {args.db}")


if __name__ == "__main__":
    main()
