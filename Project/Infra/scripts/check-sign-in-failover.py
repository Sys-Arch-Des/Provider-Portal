#!/usr/bin/env python3
"""Evidence for #294: sign-in when one copy of Account Service fails, when all of them fail, and after they come back.

It stops and starts the copies of Account Service, so NOBODY CAN SIGN IN OR LOAD A PAGE for part of the run. On a shared
machine, agree on a time first. It works on the Compose stack on this machine. From Project/Infra:

    docker compose up -d --scale account-service=2 discovery gateway account-service
    CHECK_EMAIL=... CHECK_PASSWORD=... scripts/check-sign-in-failover.py --stop-account-service

CHECK_EMAIL and CHECK_PASSWORD are an active test account that nobody else uses meanwhile, because the script counts its
sessions and wrong passwords in the database. It adds two wrong passwords and some sessions, and prints no email, account
ID, password or token. It reads GATEWAY_PORT and POSTGRES_USER from .env (or the environment). Exit code 0 means that
every check passed. Copies that it stopped are started again when it ends, also after a failure, Ctrl+C or a lost SSH
connection. If they are still stopped, for example after kill -9, run: docker compose start account-service
"""
import json
import os
import pathlib
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.request

INFRA = pathlib.Path(__file__).resolve().parent.parent
SERVICE = "account-service"
FAST = 1.0  # seconds; far below the 5 s that the gateway waits for an answer
RECOVERY = 180  # seconds a started copy may take to serve sign-ins
failures = 0


def settings():
    values = {}
    if (INFRA / ".env").exists():
        for line in (INFRA / ".env").read_text().splitlines():
            name, separator, value = line.partition("=")
            if separator and not name.lstrip().startswith("#"):
                values[name.strip()] = value.strip().strip("\"'")
    return {**values, **os.environ}


ENV = settings()
GATEWAY = f"http://localhost:{ENV.get('GATEWAY_PORT') or 8080}"


def stop(reason):
    print(f"STOP  {reason}", file=sys.stderr)
    sys.exit(2)


def run(*command, stdin=None, **options):
    done = subprocess.run(command, cwd=INFRA, input=stdin, capture_output=True, text=True, **options)
    if done.returncode:
        stop(f"{' '.join(command[:4])} failed: {done.stderr.strip()}")
    return done.stdout.strip()


def check(what, passed, detail):
    global failures
    failures += not passed
    print(f"{'PASS' if passed else 'FAIL'}  {what} ({detail})", flush=True)


class Answer:
    def __init__(self, status, headers, body, seconds):
        self.status, self.seconds = status, seconds
        self.retry_after = headers.get("Retry-After")
        try:
            self.body = json.loads(body)
        except ValueError:
            self.body = {}
        self.code = self.body.get("error", {}).get("code", "")
        self.token = self.body.get("accessToken")

    def __str__(self):
        return f"{self.status}{' ' + self.code if self.code else ''} in {self.seconds:.1f} s"


def send(method, path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body else None
    request = urllib.request.Request(GATEWAY + path, data, headers, method=method)
    started = time.monotonic()
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return Answer(response.status, response.headers, response.read(), time.monotonic() - started)
    except urllib.error.HTTPError as error:
        return Answer(error.code, error.headers, error.read(), time.monotonic() - started)


def sign_in(password=None):
    """Waits when the gateway's limit of sign-ins for each address is reached, because a 429 says nothing here."""
    body = {"identifier": ENV["CHECK_EMAIL"], "password": password or ENV["CHECK_PASSWORD"]}
    while True:
        answer = send("POST", "/api/v1/auth/login", body)
        if answer.status != 429:
            return answer
        print(f"      waiting {answer.retry_after} s for the gateway's sign-in limit", flush=True)
        time.sleep(int(answer.retry_after))


def wrong_password():
    return sign_in(ENV["CHECK_PASSWORD"] + "-wrong")


def stored(started):
    """Sessions and wrong passwords of the test account since the start, on both shards. Older wrong passwords do not
    count, because Account Service deletes them after a minute."""
    # The email goes in the text for psql, because everyone on the machine can read the arguments of a command.
    email = ENV["CHECK_EMAIL"].replace("\\", "\\\\").replace("'", "''")
    query = f"""
        \\set email '{email}'
        SELECT (SELECT count(*) FROM app_session WHERE account_id = a.account_id),
               (SELECT count(*) FROM failed_login WHERE account_id = a.account_id AND failed_at >= :'started')
          FROM provider_account a WHERE lower(a.email) = lower(:'email');
    """
    sessions = wrong = 0
    for database in ("account_shard_1", "account_shard_2"):
        rows = run("docker", "compose", "exec", "-T", "postgres", "psql", "-U", ENV["POSTGRES_USER"], "-d", database,
                   "-v", f"started={started}", "-v", "ON_ERROR_STOP=1", "-At", "-F", " ", stdin=query)
        for row in rows.splitlines():
            sessions += int(row.split()[0])
            wrong += int(row.split()[1])
    return sessions, wrong


def circuit_changes(since):
    log = subprocess.run(["docker", "compose", "logs", "--no-log-prefix", "--since", since, "gateway"], cwd=INFRA,
                         capture_output=True, text=True).stdout
    return [line.split("from ")[-1] for line in log.splitlines() if "Sign-in circuit of Account Service" in line]


def now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def until_signed_in(limit):
    """Tries every 5 s, which normally stays below the limit of sign-ins. Returns the last answer and the seconds it took."""
    started = time.monotonic()
    while True:
        answer = sign_in()
        waited = time.monotonic() - started
        if answer.status == 200 or waited > limit:
            return answer, waited
        time.sleep(5)


def main():
    if "--stop-account-service" not in sys.argv[1:]:
        stop("this stops every copy of Account Service for a while. Add --stop-account-service when that is agreed.")
    for name in ("CHECK_EMAIL", "CHECK_PASSWORD", "POSTGRES_USER"):
        if not ENV.get(name):
            stop(f"set {name}.")
    copies = run("docker", "compose", "ps", "-q", "--status", "running", SERVICE).split()
    if len(copies) != 2:
        stop(f"{len(copies)} running copies of {SERVICE}, but this needs 2: docker compose up -d --scale {SERVICE}=2")
    leaving = False

    def leave(*_):
        nonlocal leaving
        if not leaving:  # a second signal must not interrupt the start below
            leaving = True
            sys.exit(2)

    # Without this, Python ends at once on the first two and skips the finally. A lost SSH connection sends SIGHUP.
    for number in (signal.SIGHUP, signal.SIGTERM, signal.SIGINT):
        signal.signal(number, leave)
    try:
        drill(*copies)
    finally:
        leaving = True
        # A terminal sends Ctrl+C to the docker command too. Its own session keeps that away, and ignoring the signals
        # covers the moment before the command is in that session.
        for number in (signal.SIGHUP, signal.SIGTERM, signal.SIGINT):
            signal.signal(number, signal.SIG_IGN)
        run("docker", "start", *copies, start_new_session=True)
    print()
    if failures:
        print(f"{failures} check(s) failed")
        sys.exit(1)
    print("All checks passed")


def drill(first, second):
    print("== Both copies run ==")
    started = now()
    sessions, wrong = stored(started)
    answers = [sign_in() for _ in range(2)]
    if any(a.status != 200 for a in answers):
        stop(f"the test account cannot sign in: {', '.join(map(str, answers))}")
    check("the right password signs in", True, ", ".join(map(str, answers)))
    refused = wrong_password()
    check("a wrong password is refused", refused.status == 401 and refused.code == "SIGN_IN_REJECTED", refused)
    after = stored(started)
    check("sessions and wrong passwords are counted", after == (sessions + 2, wrong + 1),
          f"sessions {sessions} -> {after[0]}, wrong passwords {wrong} -> {after[1]}")
    if failures:
        stop("nothing was stopped, because the checks before the outage failed.")

    print("== One copy is killed ==")
    since = now()
    run("docker", "kill", first)
    answers = [sign_in() for _ in range(8)]  # three of the first six meet the dead copy, which opens its circuit
    check("every sign-in still works", all(a.status == 200 for a in answers), ", ".join(map(str, answers)))
    check("the last sign-ins skip the dead copy", all(a.seconds < FAST for a in answers[-2:]),
          ", ".join(f"{a.seconds:.1f} s" for a in answers[-2:]))
    changes = circuit_changes(since)
    check("the gateway opened its circuit", "CLOSED to OPEN" in changes, "; ".join(changes) or "no change in the log")

    print("== Both copies are killed ==")
    before = stored(started)
    token = answers[-1].token
    run("docker", "kill", second)
    answers = [sign_in(), wrong_password(), sign_in(), wrong_password()]
    check("every sign-in gets the same 503", all((a.status, a.code) == (503, "TEMPORARILY_UNAVAILABLE") for a in answers),
          ", ".join(map(str, answers)))
    check("it says when to try again", all(a.retry_after == "10" for a in answers), f"Retry-After {answers[0].retry_after}")
    check("it carries no token", all(set(a.body) == {"error"} for a in answers), "only an error")
    after = stored(started)
    check("no session and no wrong password is added", after == before,
          f"sessions {before[0]} -> {after[0]}, wrong passwords {before[1]} -> {after[1]}")

    print("== The copies come back ==")
    since = now()
    run("docker", "start", first)
    back, waited = until_signed_in(RECOVERY)
    check("sign-in works again with only the first copy", back.status == 200, f"{back}, {waited:.0f} s after the start")
    session = send("GET", "/api/v1/auth/session", token=token)
    check("a session from before the outage still works", session.status == 200, session)
    refused = wrong_password()
    check("a wrong password is refused again", refused.status == 401 and refused.code == "SIGN_IN_REJECTED", refused)
    changes = circuit_changes(since)
    check("a probe closed the circuit", "HALF_OPEN to CLOSED" in changes, "; ".join(changes) or "no change in the log")
    run("docker", "start", second)
    healthy(second)
    run("docker", "kill", first)
    back, waited = until_signed_in(RECOVERY)
    check("the second copy serves sign-ins too", back.status == 200, f"{back}, {waited:.0f} s after it was healthy")


def healthy(container):
    deadline = time.monotonic() + RECOVERY
    while run("docker", "inspect", "-f", "{{.State.Health.Status}}", container) != "healthy":
        if time.monotonic() > deadline:
            stop("the second copy did not become healthy.")
        time.sleep(2)


if __name__ == "__main__":
    main()
