"""A simple load test: many people using the API at once, with the time each request took.

    python tools/load_test.py --base http://localhost:8081 --users 100 --seconds 60

Each virtual user signs in once (not timed), then keeps doing a mix of what staff do all day with a pause between actions:
patient searches by name and number, opening a record, the day's appointments, the ward list, the bed board, the staff list.
It uses only the standard library. Point it at a copy of the database, never at one in use, because searching writes audit rows.
Targets from docs/technical-requirements.md: 95% of calls under 500 ms; patient search under 1 s.
"""
import argparse
import json
import random
import statistics
import threading
import time
import urllib.error
import urllib.request
from collections import defaultdict
from datetime import date
from pathlib import Path

NAMES = ["Aarav", "Aditi", "Ajay", "Amit", "Ananya", "Anil", "Arjun", "Asha", "Deepa", "Dinesh", "Gita", "Harish", "Jaya", "Kavita", "Kiran",
         "Manoj", "Meera", "Neha", "Pooja", "Priya", "Rahul", "Rajesh", "Ravi", "Rohit", "Sanjay", "Sunita", "Suresh", "Vikram"]
FAMILY = ["Gupta", "Iyer", "Jain", "Joshi", "Kumar", "Mehta", "Nair", "Patel", "Rao", "Reddy", "Shah", "Sharma", "Singh", "Verma"]


def call(base, method, path, token=None, body=None):
    request = urllib.request.Request(base + "/api/v1" + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json", **({"Authorization": f"Bearer {token}"} if token else {})})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return response.status, json.loads(response.read() or "null")
    except urllib.error.HTTPError as error:
        return error.code, None
    except Exception:
        return 0, None


def slip(name):
    """A name with one letter doubled, as people mistype."""
    at = random.randint(1, len(name) - 2)
    return name[:at] + name[at] + name[at:]


def percentile(values, p):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(len(ordered) * p / 100))]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://localhost:8081")
    parser.add_argument("--users", type=int, default=100)
    parser.add_argument("--seconds", type=int, default=60)
    parser.add_argument("--think", type=float, default=1.0, help="average pause between a user's actions, in seconds")
    parser.add_argument("--credentials", default=str(Path(__file__).with_name(".demo-credentials.txt")))
    parser.add_argument("--json", help="also write the figures here")
    args = parser.parse_args()

    passwords = dict(line.split() for line in Path(args.credentials).read_text().splitlines() if line.startswith("demo."))
    username = "demo.super_admin"
    session = {}

    def sign_in():
        # One at a time: every sign-in updates the account's record, so many at once on one account collide (409). In real use
        # each person has their own account. The hashing is deliberately slow, so this is done up front, not in the timed part.
        for _ in range(5):
            status, body = call(args.base, "POST", "/auth/login", body={"username": username, "password": passwords[username]})
            if status == 200:
                return body["accessToken"]
            time.sleep(0.2)
        raise SystemExit(f"Could not sign in ({status})")

    tokens = [sign_in() for _ in range(args.users)]
    token = tokens[0]
    facility = call(args.base, "GET", "/org/facilities", token)[1][0]["id"]
    ids = [p["id"] for _, found in [call(args.base, "POST", "/patients/search", token, {"query": "sharma"})] for p in (found or [])]
    doctors = (call(args.base, "GET", "/staff?type=DOCTOR", token)[1] or [])
    today = date.today().isoformat()

    timings, failures = defaultdict(list), defaultdict(int)
    lock = threading.Lock()
    stop = time.time() + args.seconds

    def actions(me):
        return [
            (35, "search by name", lambda: ("POST", "/patients/search", {"query": random.choice(NAMES) + " " + random.choice(FAMILY)})),
            (10, "search by part of a name", lambda: ("POST", "/patients/search", {"query": random.choice(NAMES)[:3].lower()})),
            (5, "search with a typo", lambda: ("POST", "/patients/search", {"query": slip(random.choice(NAMES) + " " + random.choice(FAMILY))})),
            (8, "search by hospital number", lambda: ("POST", "/patients/search", {"query": f"LT-26-{random.randint(1, 500000):08d}"})),
            (10, "open a record", lambda: ("GET", f"/patients/{random.choice(ids)}", None) if ids else ("GET", "/auth/me", None)),
            (12, "day's appointments", lambda: ("GET", f"/appointments?facilityId={facility}&date={today}", None)),
            (8, "ward list", lambda: ("GET", f"/inpatient/admissions?facilityId={facility}", None)),
            (6, "bed board", lambda: ("GET", f"/org/facilities/{facility}/wards", None)),
            (6, "staff list", lambda: ("GET", "/staff", None)),
        ]

    def user(index):
        mine = tokens[index]
        menu = actions(index)
        time.sleep(random.uniform(0, args.think))  # users do not all start at the same instant
        while time.time() < stop:
            _, name, build = random.choices(menu, weights=[m[0] for m in menu])[0]
            method, path, body = build()
            began = time.perf_counter()
            status, _ = call(args.base, method, path, mine, body)
            took = (time.perf_counter() - began) * 1000
            with lock:
                timings[name].append(took)
                if status != 200:
                    failures[name] += 1
            time.sleep(random.expovariate(1 / args.think))

    started = time.time()
    threads = [threading.Thread(target=user, args=(i,)) for i in range(args.users)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    elapsed = time.time() - started

    every = [t for values in timings.values() for t in values]
    print(f"{args.users} users for {elapsed:.0f} s: {len(every)} requests, {len(every) / elapsed:.0f} a second, {sum(failures.values())} failed\n")
    print(f"{'what':28} {'count':>6} {'median':>8} {'95%':>8} {'99%':>8} {'slowest':>8}  (milliseconds)")
    rows = {}
    for name, values in sorted(timings.items()):
        rows[name] = dict(count=len(values), median=statistics.median(values), p95=percentile(values, 95), p99=percentile(values, 99), max=max(values),
                          failed=failures[name])
        print(f"{name:28} {len(values):>6} {rows[name]['median']:>8.0f} {rows[name]['p95']:>8.0f} {rows[name]['p99']:>8.0f} {rows[name]['max']:>8.0f}")
    overall = percentile(every, 95)
    searches = [t for n, v in timings.items() if n.startswith("search") for t in v]
    print(f"\nAll requests, 95% under {overall:.0f} ms (target 500): {'MET' if overall < 500 else 'NOT MET'}")
    print(f"Patient searches, 95% under {percentile(searches, 95):.0f} ms (target 1000): {'MET' if percentile(searches, 95) < 1000 else 'NOT MET'}")
    if args.json:
        Path(args.json).write_text(json.dumps(dict(users=args.users, seconds=elapsed, requests=len(every), failed=sum(failures.values()), rows=rows,
                                                    overall_p95=overall), indent=2))


if __name__ == "__main__":
    main()
