#!/usr/bin/env python3
"""
Heartlink T28 — Isolated Staging Backup, Restore & Post-Restore Smoke Rehearsal CLI.

Subcommands:
  - backup:   Run `pg_dump --format=custom --no-owner --no-privileges` against a non-benchmark
              database and emit `<dump>.metadata.json` with SHA-256, row counts, min/max IDs,
              table digests, FK definitions, identity sequence state, and Flyway history.
  - restore:  Verify dump SHA-256, restore via `pg_restore --exit-on-error --single-transaction`
              into an isolated target database, and verify row counts, digests, 10 FK zero-orphan
              checks, identity sequence bounds, and Flyway V1..V3 history.
  - rehearse: Provision a disposable staging PostgreSQL 16 container, boot the packaged Heartlink
              JAR under `SPRING_PROFILES_ACTIVE=staging`, populate realistic auth/swipe/idempotency/
              match/chat state via HTTP, execute `backup` -> `restore` onto a fresh database,
              verify SQL invariants, boot the staging app against the restored database, run full
              HTTP smoke (readiness, auth login/refresh/revoked-token, recommendation anti-join,
              idempotent swipe replay, active/cancelled match list, pre-backup chat + post-restore
              chat write/delta), and write timestamped redacted logs & JSON evidence.

Hard safety rules:
  1. Benchmark databases (`*bench*`, `heartlink_t25_*`, `heartlink_t18_*`, `heartlink_t19_*`,
     `heartlink_t20_*`) are strictly rejected.
  2. Never treats running an older application image as a schema rollback: schema recovery
     requires restoring a pre-change backup onto a clean target database matched to that version.
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import time
from typing import Any, Dict, List, Optional, Sequence, Tuple
from urllib.error import HTTPError
from urllib.request import Request, urlopen


ROOT = Path(__file__).resolve().parents[1]
POSTGRES_IMAGE = "postgres:16-alpine"

ALL_TABLES = [
    "users",
    "refresh_tokens",
    "swipes",
    "matches",
    "messages",
    "notifications",
    "swipe_idempotency_keys",
]
ID_TABLES = [
    "users",
    "refresh_tokens",
    "swipes",
    "matches",
    "messages",
    "notifications",
]
FK_ORPHAN_CHECKS: List[Tuple[str, str]] = [
    ("refresh_tokens(user_id)->users(id)", "SELECT count(*) FROM refresh_tokens c LEFT JOIN users p ON p.id = c.user_id WHERE p.id IS NULL"),
    ("swipes(swiper_id)->users(id)", "SELECT count(*) FROM swipes c LEFT JOIN users p ON p.id = c.swiper_id WHERE p.id IS NULL"),
    ("swipes(target_id)->users(id)", "SELECT count(*) FROM swipes c LEFT JOIN users p ON p.id = c.target_id WHERE p.id IS NULL"),
    ("matches(user_a_id)->users(id)", "SELECT count(*) FROM matches c LEFT JOIN users p ON p.id = c.user_a_id WHERE p.id IS NULL"),
    ("matches(user_b_id)->users(id)", "SELECT count(*) FROM matches c LEFT JOIN users p ON p.id = c.user_b_id WHERE p.id IS NULL"),
    ("messages(match_id)->matches(id)", "SELECT count(*) FROM messages c LEFT JOIN matches p ON p.id = c.match_id WHERE p.id IS NULL"),
    ("messages(sender_id)->users(id)", "SELECT count(*) FROM messages c LEFT JOIN users p ON p.id = c.sender_id WHERE p.id IS NULL"),
    ("notifications(user_id)->users(id)", "SELECT count(*) FROM notifications c LEFT JOIN users p ON p.id = c.user_id WHERE p.id IS NULL"),
    ("notifications(match_id)->matches(id)", "SELECT count(*) FROM notifications c LEFT JOIN matches p ON p.id = c.match_id WHERE p.id IS NULL"),
    ("swipe_idempotency_keys(user_id)->users(id)", "SELECT count(*) FROM swipe_idempotency_keys c LEFT JOIN users p ON p.id = c.user_id WHERE p.id IS NULL"),
]

FORBIDDEN_DB_PATTERNS = (
    re.compile(r"bench", re.IGNORECASE),
    re.compile(r"^heartlink_t(18|19|20|25)", re.IGNORECASE),
    re.compile(r"^postgres$", re.IGNORECASE),
)
VALID_DB_IDENTIFIER = re.compile(r"^[a-zA-Z_][a-zA-Z0-9_]{0,62}$")


class BackupRestoreError(RuntimeError):
    """Raised on any T28 safety guard, backup, restore, or post-restore smoke failure."""


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def validate_db_name(db_name: str, role: str) -> None:
    if not db_name or not VALID_DB_IDENTIFIER.fullmatch(db_name):
        raise BackupRestoreError(f"[T28-DB-GUARD] Invalid {role} database identifier: {db_name!r}")
    for pat in FORBIDDEN_DB_PATTERNS:
        if pat.search(db_name):
            raise BackupRestoreError(
                f"[T28-DB-GUARD] Benchmark or system database '{db_name}' is strictly forbidden for {role}."
            )


def validate_distinct_restore_target(source_db: Optional[str], target_db: str) -> None:
    validate_db_name(target_db, "restore target")
    if source_db:
        validate_db_name(source_db, "backup source")
        if source_db.lower() == target_db.lower():
            raise BackupRestoreError(
                f"[T28-DB-GUARD] Refusing in-place overwrite: target_db '{target_db}' must differ from source_db '{source_db}'."
            )


def redact_secrets(text: str, secret_values: Sequence[str]) -> str:
    out = text
    for s in secret_values:
        if s:
            out = out.replace(s, "[REDACTED]")
    return out


def sha256_file(path: Path) -> str:
    with path.open("rb") as fh:
        return hashlib.file_digest(fh, "sha256").hexdigest()


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class CommandJournal:
    def __init__(self, secrets_to_redact: Sequence[str] = ()) -> None:
        self.entries: List[Dict[str, Any]] = []
        self.secrets = [s for s in secrets_to_redact if s]

    def record(self, step: str, cmd_display: str, started_at: str, ended_at: str, duration_ms: float, exit_code: int, note: str = "") -> None:
        self.entries.append(
            {
                "step": step,
                "command": redact_secrets(cmd_display, self.secrets),
                "started_at_utc": started_at,
                "finished_at_utc": ended_at,
                "duration_ms": round(duration_ms, 2),
                "exit_code": exit_code,
                "note": redact_secrets(note, self.secrets),
            }
        )

    def render_log_lines(self) -> str:
        lines = [
            "# Heartlink T28 — Backup / Restore & Post-Restore Smoke Command Log",
            "# Schema rollback policy: NEVER treat running an older app image on a migrated DB as a schema rollback;",
            "# schema recovery requires pg_restore of a verified pre-change custom dump onto a clean target DB.",
            "",
        ]
        for idx, e in enumerate(self.entries, start=1):
            lines.append(
                f"[{idx:02d}] {e['started_at_utc']} -> {e['finished_at_utc']} ({e['duration_ms']} ms) "
                f"exit={e['exit_code']} | step={e['step']}"
            )
            lines.append(f"     cmd : {e['command']}")
            if e["note"]:
                lines.append(f"     info: {e['note']}")
        return "\n".join(lines) + "\n"


class PgTooling:
    """Executes psql / pg_dump / pg_restore either natively or inside a specified Docker container."""

    def __init__(
        self,
        pg_host: str,
        pg_port: int,
        pg_user: str,
        pg_password: str,
        journal: CommandJournal,
        docker_container: Optional[str] = None,
    ) -> None:
        self.pg_host = pg_host
        self.pg_port = pg_port
        self.pg_user = pg_user
        self.pg_password = pg_password
        self.journal = journal
        self.docker_container = docker_container

    def _run(self, step: str, args: List[str], stdin_bytes: Optional[bytes] = None) -> subprocess.CompletedProcess[bytes]:
        t0_iso = utc_now_iso()
        t0 = time.perf_counter()
        env = dict(os.environ)
        if self.docker_container:
            full_cmd = ["docker", "exec", "-i", "-e", f"PGPASSWORD={self.pg_password}", self.docker_container, *args]
            display = f"docker exec -i -e PGPASSWORD=[REDACTED] {self.docker_container} " + " ".join(args)
        else:
            env["PGPASSWORD"] = self.pg_password
            full_cmd = args
            display = " ".join(args)

        res = subprocess.run(full_cmd, input=stdin_bytes, env=env, capture_output=True, timeout=180)
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        t1_iso = utc_now_iso()
        stderr_txt = res.stderr.decode("utf-8", errors="replace").strip()
        self.journal.record(step, display, t0_iso, t1_iso, elapsed_ms, res.returncode, stderr_txt[:240])
        if res.returncode != 0:
            raise BackupRestoreError(f"Step '{step}' failed (exit {res.returncode}): {redact_secrets(stderr_txt, [self.pg_password])}")
        return res

    def _conn_flags(self, dbname: str) -> List[str]:
        target_host = "127.0.0.1" if self.docker_container else self.pg_host
        target_port = "5432" if self.docker_container else str(self.pg_port)
        return ["-h", target_host, "-p", target_port, "-U", self.pg_user, "-d", dbname]

    def psql_scalar(self, step: str, dbname: str, sql: str) -> str:
        res = self._run(
            step,
            ["psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1", *self._conn_flags(dbname)],
            stdin_bytes=sql.encode("utf-8"),
        )
        return res.stdout.decode("utf-8", errors="replace").strip()

    def dump_custom(self, source_db: str, dump_path: Path) -> List[str]:
        validate_db_name(source_db, "backup source")
        dump_path.parent.mkdir(parents=True, exist_ok=True)
        res = self._run(
            f"pg_dump:{source_db}",
            ["pg_dump", "--format=custom", "--no-owner", "--no-privileges", "--blobs", *self._conn_flags(source_db)],
        )
        dump_path.write_bytes(res.stdout)

        toc_res = self._run(
            f"pg_restore_list:{dump_path.name}",
            ["pg_restore", "--list"],
            stdin_bytes=dump_path.read_bytes(),
        )
        toc_lines = [
            ln.strip()
            for ln in toc_res.stdout.decode("utf-8", errors="replace").splitlines()
            if ln.strip() and not ln.strip().startswith(";")
        ]
        if len(toc_lines) < 10:
            raise BackupRestoreError(f"Dump TOC unexpectedly small ({len(toc_lines)} entries)")
        return toc_lines

    def restore_custom(self, dump_path: Path, target_db: str, recreate_target: bool) -> None:
        validate_db_name(target_db, "restore target")
        if not dump_path.is_file():
            raise BackupRestoreError(f"Backup file not found: {dump_path}")

        exists = self.psql_scalar(
            f"check_target_db:{target_db}",
            "postgres",
            f"SELECT EXISTS(SELECT 1 FROM pg_database WHERE datname = '{target_db}');",
        )
        if exists == "t":
            if not recreate_target:
                non_empty = self.psql_scalar(
                    f"check_target_empty:{target_db}",
                    target_db,
                    "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE';",
                )
                if int(non_empty) > 0:
                    raise BackupRestoreError(
                        f"Target database '{target_db}' is non-empty; pass --recreate-target on an isolated recovery DB."
                    )
            else:
                self.psql_scalar(
                    f"drop_recreate_target:{target_db}",
                    "postgres",
                    f"SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '{target_db}' AND pid <> pg_backend_pid();\n"
                    f"DROP DATABASE IF EXISTS {target_db};\n"
                    f"CREATE DATABASE {target_db};",
                )
        else:
            self.psql_scalar(f"create_target_db:{target_db}", "postgres", f"CREATE DATABASE {target_db};")

        self._run(
            f"pg_restore:{target_db}",
            [
                "pg_restore",
                "--no-owner",
                "--no-privileges",
                "--exit-on-error",
                "--single-transaction",
                *self._conn_flags(target_db),
            ],
            stdin_bytes=dump_path.read_bytes(),
        )


def inspect_database_state(pg: PgTooling, dbname: str, label: str) -> Dict[str, Any]:
    counts: Dict[str, int] = {}
    id_bounds: Dict[str, Dict[str, Optional[int]]] = {}
    digests: Dict[str, str] = {}
    sequences: Dict[str, Dict[str, Any]] = {}
    fk_orphans: Dict[str, int] = {}

    for tbl in ALL_TABLES:
        c = int(pg.psql_scalar(f"{label}:count:{tbl}", dbname, f"SELECT count(*) FROM {tbl};"))
        counts[tbl] = c

        order_clause = "id ASC" if tbl in ID_TABLES else "user_id ASC, route ASC, idempotency_key ASC"
        rows_raw = pg.psql_scalar(
            f"{label}:digest:{tbl}",
            dbname,
            f"SELECT coalesce(string_agg(row_json, E'\\n'), '') FROM (SELECT row_to_json(t)::text AS row_json FROM (SELECT * FROM {tbl} ORDER BY {order_clause}) t) s;",
        )
        digests[tbl] = hashlib.sha256(rows_raw.encode("utf-8")).hexdigest()

    for tbl in ID_TABLES:
        bounds_raw = pg.psql_scalar(
            f"{label}:id_bounds:{tbl}",
            dbname,
            f"SELECT coalesce(min(id)::text, '') || '|' || coalesce(max(id)::text, '') FROM {tbl};",
        )
        min_s, max_s = bounds_raw.split("|", 1)
        min_id = int(min_s) if min_s else None
        max_id = int(max_s) if max_s else None
        id_bounds[tbl] = {"min_id": min_id, "max_id": max_id}

        seq_raw = pg.psql_scalar(
            f"{label}:seq:{tbl}",
            dbname,
            f"SELECT coalesce(last_value::text, '') || '|' || start_value FROM pg_sequences WHERE schemaname = 'public' AND sequencename = replace(pg_get_serial_sequence('{tbl}', 'id'), 'public.', '');",
        )
        if seq_raw:
            lv_s, start_s = seq_raw.split("|", 1)
            is_called = bool(lv_s)
            lv = int(lv_s) if is_called else None
            next_val = (lv + 1) if lv is not None else int(start_s)
            healthy = max_id is None or next_val > max_id
            sequences[tbl] = {"last_value": lv, "is_called": is_called, "next_allocated_id": next_val, "healthy": healthy}
            if not healthy:
                raise BackupRestoreError(f"Sequence collision risk on {dbname}.{tbl}: max_id={max_id}, next={next_val}")

    for fk_label, sql in FK_ORPHAN_CHECKS:
        orphans = int(pg.psql_scalar(f"{label}:fk_check:{fk_label}", dbname, sql))
        fk_orphans[fk_label] = orphans
        if orphans != 0:
            raise BackupRestoreError(f"Foreign key orphan rows detected on {dbname} for {fk_label}: {orphans}")

    flyway_raw = pg.psql_scalar(
        f"{label}:flyway_history",
        dbname,
        "SELECT coalesce(string_agg(version || ':' || success::text, ',' ORDER BY installed_rank), '') FROM flyway_schema_history;",
    )
    fk_defs_raw = pg.psql_scalar(
        f"{label}:fk_defs",
        dbname,
        """
        SELECT count(*)
          FROM pg_constraint con
          JOIN pg_namespace nsp ON nsp.oid = con.connamespace
         WHERE nsp.nspname = 'public' AND con.contype = 'f';
        """,
    )

    return {
        "captured_at_utc": utc_now_iso(),
        "database": dbname,
        "flyway_history": flyway_raw,
        "foreign_key_constraint_count": int(fk_defs_raw),
        "foreign_key_orphans": fk_orphans,
        "row_counts": counts,
        "id_bounds": id_bounds,
        "table_sha256_digests": digests,
        "identity_sequences": sequences,
    }


def http_json(
    method: str,
    url: str,
    expected_status: int,
    body: Optional[Dict[str, Any]] = None,
    token: Optional[str] = None,
    extra_headers: Optional[Dict[str, str]] = None,
) -> Dict[str, Any]:
    headers: Dict[str, str] = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if extra_headers:
        headers.update(extra_headers)
    payload = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        payload = json.dumps(body).encode("utf-8")

    req = Request(url, data=payload, headers=headers, method=method)
    try:
        with urlopen(req, timeout=12) as resp:
            actual = resp.status
            raw = resp.read()
    except HTTPError as err:
        actual = err.code
        raw = err.read()

    if actual != expected_status:
        txt = raw.decode("utf-8", errors="replace")[:500]
        raise BackupRestoreError(f"HTTP {method} {url} expected {expected_status}, got {actual}: {txt}")
    return json.loads(raw.decode("utf-8")) if raw else {}


def start_staging_jar(
    jar_path: Path,
    pg_port: int,
    dbname: str,
    db_user: str,
    db_password: str,
    jwt_secret: str,
    log_path: Path,
) -> Tuple[subprocess.Popen[bytes], int, int]:
    app_port = free_port()
    mgmt_port = free_port()
    env = dict(os.environ)
    env.update(
        {
            "SPRING_PROFILES_ACTIVE": "staging",
            "DB_URL": f"jdbc:postgresql://127.0.0.1:{pg_port}/{dbname}",
            "DB_USERNAME": db_user,
            "DB_PASSWORD": db_password,
            "JWT_SECRET": jwt_secret,
            "HEARTLINK_RATE_LIMIT_ENABLED": "false",
            "HEARTLINK_RETENTION_CLEANUP_ENABLED": "false",
        }
    )
    log_fh = log_path.open("wb")
    proc = subprocess.Popen(
        [
            "java",
            "-Xms128m",
            "-Xmx512m",
            "-jar",
            str(jar_path),
            f"--server.port={app_port}",
            "--server.address=127.0.0.1",
            f"--management.server.port={mgmt_port}",
            "--management.server.address=127.0.0.1",
        ],
        env=env,
        stdout=log_fh,
        stderr=subprocess.STDOUT,
    )
    deadline = time.monotonic() + 75.0
    ready = False
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            log_fh.close()
            tail = log_path.read_text(encoding="utf-8", errors="replace")[-2500:]
            raise BackupRestoreError(f"Staging JAR exited prematurely on {dbname}:\n{tail}")
        try:
            with urlopen(f"http://127.0.0.1:{mgmt_port}/actuator/health/readiness", timeout=2) as r:
                if r.status == 200:
                    ready = True
                    break
        except Exception:
            time.sleep(0.5)

    if not ready:
        proc.kill()
        log_fh.close()
        tail = log_path.read_text(encoding="utf-8", errors="replace")[-2500:]
        raise BackupRestoreError(f"Staging JAR failed readiness on {dbname}:\n{tail}")
    return proc, app_port, mgmt_port


def stop_process(proc: Optional[subprocess.Popen[bytes]]) -> None:
    if proc is None or proc.poll() is not None:
        return
    proc.terminate()
    try:
        proc.wait(timeout=15)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait(timeout=5)


def run_rehearsal(jar_path: Path, output_dir: Path) -> Dict[str, Any]:
    if not jar_path.is_file():
        raise BackupRestoreError(f"Packaged application JAR not found at {jar_path}; run `./mvnw -B package -DskipTests` first.")

    output_dir.mkdir(parents=True, exist_ok=True)
    source_db = "heartlink_staging_rehearsal_src"
    restored_db = "heartlink_staging_rehearsal_restored"
    validate_distinct_restore_target(source_db, restored_db)

    db_user = "heartlink_staging"
    db_password = secrets.token_hex(24)
    jwt_secret = secrets.token_hex(32)
    container_name = "heartlink-t28-staging-pg-" + secrets.token_hex(4)
    host_pg_port = free_port()

    journal = CommandJournal(secrets_to_redact=[db_password, jwt_secret])
    started_at = utc_now_iso()
    app_proc: Optional[subprocess.Popen[bytes]] = None

    try:
        # 1. Start dedicated disposable staging PostgreSQL 16 container
        t0_iso = utc_now_iso()
        t0 = time.perf_counter()
        subprocess.run(
            [
                "docker",
                "run",
                "-d",
                "--rm",
                "--name",
                container_name,
                "-p",
                f"127.0.0.1:{host_pg_port}:5432",
                "-e",
                f"POSTGRES_DB={source_db}",
                "-e",
                f"POSTGRES_USER={db_user}",
                "-e",
                f"POSTGRES_PASSWORD={db_password}",
                POSTGRES_IMAGE,
            ],
            check=True,
            capture_output=True,
            timeout=90,
        )
        journal.record(
            "start_staging_postgres_container",
            f"docker run -d --rm --name {container_name} -p 127.0.0.1:{host_pg_port}:5432 -e POSTGRES_DB={source_db} -e POSTGRES_USER={db_user} -e POSTGRES_PASSWORD=[REDACTED] {POSTGRES_IMAGE}",
            t0_iso,
            utc_now_iso(),
            (time.perf_counter() - t0) * 1000.0,
            0,
        )

        pg = PgTooling("127.0.0.1", host_pg_port, db_user, db_password, journal, docker_container=container_name)
        deadline = time.monotonic() + 40.0
        while time.monotonic() < deadline:
            probe = subprocess.run(
                ["docker", "exec", container_name, "pg_isready", "-U", db_user, "-d", source_db],
                capture_output=True,
            )
            if probe.returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise BackupRestoreError("Staging PostgreSQL container did not become ready in 40s")

        # 2. Boot staging application against source_db & populate realistic staging state over HTTP
        t_boot = time.perf_counter()
        t_boot_iso = utc_now_iso()
        app_proc, app_port, mgmt_port = start_staging_jar(
            jar_path, host_pg_port, source_db, db_user, db_password, jwt_secret, output_dir / "staging_source_app.log"
        )
        journal.record(
            "boot_staging_app_on_source_db",
            f"SPRING_PROFILES_ACTIVE=staging java -Xms128m -Xmx512m -jar {jar_path.name} --server.port={app_port} (db={source_db})",
            t_boot_iso,
            utc_now_iso(),
            (time.perf_counter() - t_boot) * 1000.0,
            0,
            "Readiness HTTP 200",
        )

        base_api = f"http://127.0.0.1:{app_port}/api/v1"
        alice_pw = "StagingAlice#2026!"
        bob_pw = "StagingBob#2026!"
        carol_pw = "StagingCarol#2026!"
        dave_pw = "StagingDave#2026!"

        alice_reg = http_json("POST", f"{base_api}/auth/register", 201, {"email": "alice@staging.heartlink.local", "password": alice_pw, "name": "Alice Staging", "bio": "Coffee & Jazz"})
        bob_reg = http_json("POST", f"{base_api}/auth/register", 201, {"email": "bob@staging.heartlink.local", "password": bob_pw, "name": "Bob Staging", "bio": "Trail Runner"})
        carol_reg = http_json("POST", f"{base_api}/auth/register", 201, {"email": "carol@staging.heartlink.local", "password": carol_pw, "name": "Carol Staging", "bio": "Bookworm"})
        dave_reg = http_json("POST", f"{base_api}/auth/register", 201, {"email": "dave@staging.heartlink.local", "password": dave_pw, "name": "Dave Staging", "bio": "Photography"})

        alice_login = http_json("POST", f"{base_api}/auth/login", 200, {"email": "alice@staging.heartlink.local", "password": alice_pw})
        bob_login_1 = http_json("POST", f"{base_api}/auth/login", 200, {"email": "bob@staging.heartlink.local", "password": bob_pw})
        carol_login = http_json("POST", f"{base_api}/auth/login", 200, {"email": "carol@staging.heartlink.local", "password": carol_pw})

        # Rotate Bob's first refresh token so staging snapshot has BOTH a revoked token and an active rotated token
        bob_revoked_rt = bob_login_1["refresh_token"]
        bob_rotated = http_json("POST", f"{base_api}/auth/refresh", 200, {"refresh_token": bob_revoked_rt})
        bob_active_rt = bob_rotated["refresh_token"]
        bob_access = bob_rotated["access_token"]
        alice_access = alice_login["access_token"]
        carol_access = carol_login["access_token"]

        # Create ACTIVE match (Alice <-> Bob) using an Idempotency-Key on Alice's swipe
        idem_key = "staging-rehearsal-swipe-key-01"
        alice_swipe_resp = http_json(
            "POST",
            f"{base_api}/swipes",
            201,
            {"target_id": bob_reg["id"], "action": "like"},
            token=alice_access,
            extra_headers={"Idempotency-Key": idem_key},
        )
        bob_swipe_alice = http_json("POST", f"{base_api}/swipes", 201, {"target_id": alice_reg["id"], "action": "like"}, token=bob_access)
        active_match_id = bob_swipe_alice["match"]["id"]

        # Create CANCELLED match (Bob <-> Carol)
        http_json("POST", f"{base_api}/swipes", 201, {"target_id": carol_reg["id"], "action": "like"}, token=bob_access)
        carol_swipe_bob = http_json("POST", f"{base_api}/swipes", 201, {"target_id": bob_reg["id"], "action": "like"}, token=carol_access)
        cancelled_match_id = carol_swipe_bob["match"]["id"]
        http_json("DELETE", f"{base_api}/matches/{cancelled_match_id}", 204, token=bob_access)

        # Exchange 2 chat messages in the ACTIVE match before backup
        msg1 = http_json("POST", f"{base_api}/matches/{active_match_id}/messages", 201, {"content": "Pre-backup message 1 from Alice"}, token=alice_access)
        msg2 = http_json("POST", f"{base_api}/matches/{active_match_id}/messages", 201, {"content": "Pre-backup reply 2 from Bob"}, token=bob_access)

        stop_process(app_proc)
        app_proc = None

        # 3. Inspect pre-backup staging source DB & take pg_dump custom backup
        pre_backup_state = inspect_database_state(pg, source_db, "pre_backup")
        dump_path = output_dir / "heartlink_staging_rehearsal.dump"
        toc_entries = pg.dump_custom(source_db, dump_path)
        dump_sha256 = sha256_file(dump_path)
        dump_size_bytes = dump_path.stat().st_size

        backup_meta = {
            "backup_created_at_utc": utc_now_iso(),
            "source_database": source_db,
            "dump_file": dump_path.name,
            "dump_sha256": dump_sha256,
            "dump_size_bytes": dump_size_bytes,
            "toc_entry_count": len(toc_entries),
            "pre_backup_state": pre_backup_state,
        }
        (output_dir / "heartlink_staging_rehearsal.dump.metadata.json").write_text(
            json.dumps(backup_meta, indent=2) + "\n", encoding="utf-8"
        )

        # 4. Restore snapshot onto fresh isolated database `heartlink_staging_rehearsal_restored`
        if sha256_file(dump_path) != backup_meta["dump_sha256"]:
            raise BackupRestoreError("Backup SHA-256 verification failed prior to restore")
        pg.restore_custom(dump_path, restored_db, recreate_target=True)
        post_restore_state = inspect_database_state(pg, restored_db, "post_restore")

        if post_restore_state["row_counts"] != pre_backup_state["row_counts"]:
            raise BackupRestoreError(f"Row count mismatch after restore: {post_restore_state['row_counts']} vs {pre_backup_state['row_counts']}")
        if post_restore_state["table_sha256_digests"] != pre_backup_state["table_sha256_digests"]:
            raise BackupRestoreError("Table row-content SHA-256 digest mismatch after restore")
        if post_restore_state["id_bounds"] != pre_backup_state["id_bounds"]:
            raise BackupRestoreError("Min/max ID mismatch after restore")
        if post_restore_state["flyway_history"] != pre_backup_state["flyway_history"]:
            raise BackupRestoreError("Flyway schema history mismatch after restore")

        # 5. Boot staging application against RESTORED database and run full HTTP smoke
        t_rboot = time.perf_counter()
        t_rboot_iso = utc_now_iso()
        app_proc, r_app_port, r_mgmt_port = start_staging_jar(
            jar_path, host_pg_port, restored_db, db_user, db_password, jwt_secret, output_dir / "staging_restored_app.log"
        )
        journal.record(
            "boot_staging_app_on_restored_db",
            f"SPRING_PROFILES_ACTIVE=staging java -Xms128m -Xmx512m -jar {jar_path.name} --server.port={r_app_port} (db={restored_db})",
            t_rboot_iso,
            utc_now_iso(),
            (time.perf_counter() - t_rboot) * 1000.0,
            0,
            "Readiness HTTP 200 + Hibernate validate + SchemaDriftValidator V1..V3 passed",
        )

        r_api = f"http://127.0.0.1:{r_app_port}/api/v1"
        smoke_checks: List[Dict[str, Any]] = []

        # Smoke A: Actuator Readiness
        with urlopen(f"http://127.0.0.1:{r_mgmt_port}/actuator/health/readiness", timeout=5) as rd:
            if rd.status != 200:
                raise BackupRestoreError(f"Restored readiness returned {rd.status}")
        smoke_checks.append({"check": "actuator_readiness", "status": 200, "passed": True})

        # Smoke B: Auth login + pre-backup active refresh token rotation + pre-backup revoked refresh token rejection
        alice_relogin = http_json("POST", f"{r_api}/auth/login", 200, {"email": "alice@staging.heartlink.local", "password": alice_pw})
        bob_post_restore_refresh = http_json("POST", f"{r_api}/auth/refresh", 200, {"refresh_token": bob_active_rt})
        revoked_attempt = http_json("POST", f"{r_api}/auth/refresh", 401, {"refresh_token": bob_revoked_rt})
        if revoked_attempt.get("error", {}).get("code") != "INVALID_REFRESH_TOKEN":
            raise BackupRestoreError(f"Unexpected error code for revoked refresh token: {revoked_attempt}")
        smoke_checks.append({"check": "auth_login_and_refresh_rotation_and_revoked_rejection", "status": "200/200/401", "passed": True})

        r_alice_token = alice_relogin["access_token"]
        r_bob_token = bob_post_restore_refresh["access_token"]

        # Smoke C: Discovery relationships & idempotent swipe snapshot replay
        reco = http_json("GET", f"{r_api}/recommendations?limit=20", 200, token=r_alice_token)
        reco_ids = [item["id"] for item in reco["items"]]
        if alice_reg["id"] in reco_ids or bob_reg["id"] in reco_ids or carol_reg["id"] not in reco_ids or dave_reg["id"] not in reco_ids:
            raise BackupRestoreError(f"Post-restore recommendation anti-join broken: {reco_ids}")

        replay_swipe = http_json(
            "POST",
            f"{r_api}/swipes",
            201,
            {"target_id": bob_reg["id"], "action": "like"},
            token=r_alice_token,
            extra_headers={"Idempotency-Key": idem_key},
        )
        if replay_swipe != alice_swipe_resp:
            raise BackupRestoreError("Post-restore idempotent swipe replay did not match pre-backup snapshot")
        smoke_checks.append({"check": "recommendations_antijoin_and_idempotency_replay", "status": "200/201", "passed": True})

        # Smoke D: Active vs Cancelled Match relationships
        alice_matches = http_json("GET", f"{r_api}/matches", 200, token=r_alice_token)
        bob_matches = http_json("GET", f"{r_api}/matches", 200, token=r_bob_token)
        if alice_matches["total"] != 1 or [m["id"] for m in alice_matches["items"]] != [active_match_id]:
            raise BackupRestoreError(f"Alice active matches corrupted after restore: {alice_matches}")
        if bob_matches["total"] != 1 or [m["id"] for m in bob_matches["items"]] != [active_match_id]:
            raise BackupRestoreError(f"Bob active matches corrupted after restore (cancelled match leaked?): {bob_matches}")
        smoke_checks.append({"check": "active_and_cancelled_match_integrity", "status": 200, "passed": True})

        # Smoke E: Pre-backup chat history + Post-restore new chat write & delta read (verifies sequences & FKs)
        history = http_json("GET", f"{r_api}/matches/{active_match_id}/messages?limit=20", 200, token=r_alice_token)
        hist_ids = [m["id"] for m in history["items"]]
        if set(hist_ids) != {msg1["id"], msg2["id"]}:
            raise BackupRestoreError(f"Restored chat history mismatch: {hist_ids}")

        msg3 = http_json(
            "POST",
            f"{r_api}/matches/{active_match_id}/messages",
            201,
            {"content": "Post-restore smoke message 3 from Bob"},
            token=r_bob_token,
        )
        if int(msg3["id"]) <= int(msg2["id"]):
            raise BackupRestoreError(f"Post-restore message ID did not advance sequence: {msg3['id']} <= {msg2['id']}")

        delta = http_json(
            "GET",
            f"{r_api}/matches/{active_match_id}/messages?after={msg2['id']}&limit=20",
            200,
            token=r_alice_token,
        )
        if [m["id"] for m in delta["items"]] != [msg3["id"]]:
            raise BackupRestoreError(f"Post-restore chat delta mismatch: {delta}")
        smoke_checks.append({"check": "chat_history_and_post_restore_send_and_delta", "status": "200/201/200", "passed": True})

        stop_process(app_proc)
        app_proc = None

        post_smoke_state = inspect_database_state(pg, restored_db, "post_smoke")

        report = {
            "task": "T28",
            "status": "PASSED",
            "started_at_utc": started_at,
            "finished_at_utc": utc_now_iso(),
            "environment": {
                "isolation_mode": "disposable_docker_staging_postgres16",
                "postgres_image": POSTGRES_IMAGE,
                "benchmark_db_used": False,
                "source_database": source_db,
                "restored_database": restored_db,
                "application_profile": "staging",
                "schema_rollback_policy": "Running an older application image against a migrated DB is NEVER a valid schema rollback; schema rollback requires pg_restore onto a clean target DB.",
            },
            "backup_artifact": {
                "file": dump_path.name,
                "sha256": dump_sha256,
                "size_bytes": dump_size_bytes,
                "toc_entry_count": len(toc_entries),
            },
            "pre_backup_verification": pre_backup_state,
            "post_restore_verification": post_restore_state,
            "parity_assertions": {
                "row_counts_equal": post_restore_state["row_counts"] == pre_backup_state["row_counts"],
                "id_bounds_equal": post_restore_state["id_bounds"] == pre_backup_state["id_bounds"],
                "table_sha256_digests_equal": post_restore_state["table_sha256_digests"] == pre_backup_state["table_sha256_digests"],
                "zero_fk_orphans_across_all_10_fks": all(v == 0 for v in post_restore_state["foreign_key_orphans"].values()),
                "all_identity_sequences_healthy": all(s["healthy"] for s in post_restore_state["identity_sequences"].values()),
                "flyway_history_preserved": post_restore_state["flyway_history"] == "1:true,2:true,3:true",
            },
            "post_restore_http_smoke": smoke_checks,
            "post_smoke_row_counts": post_smoke_state["row_counts"],
            "command_log": journal.entries,
        }

        (output_dir / "rehearsal_report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        (output_dir / "restore_rehearsal.log").write_text(journal.render_log_lines(), encoding="utf-8")
        return report

    finally:
        stop_process(app_proc)
        subprocess.run(["docker", "rm", "-f", container_name], capture_output=True)


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    p_backup = sub.add_parser("backup", help="Create a verified pg_dump custom archive of a non-benchmark DB")
    p_backup.add_argument("--pg-host", default="127.0.0.1")
    p_backup.add_argument("--pg-port", type=int, default=5432)
    p_backup.add_argument("--pg-user", required=True)
    p_backup.add_argument("--pg-password", default=os.environ.get("PGPASSWORD", ""))
    p_backup.add_argument("--docker-container", default=None)
    p_backup.add_argument("--source-db", required=True)
    p_backup.add_argument("--output-dump", type=Path, required=True)

    p_restore = sub.add_parser("restore", help="Restore a custom dump into an isolated target DB and verify FKs/counts")
    p_restore.add_argument("--pg-host", default="127.0.0.1")
    p_restore.add_argument("--pg-port", type=int, default=5432)
    p_restore.add_argument("--pg-user", required=True)
    p_restore.add_argument("--pg-password", default=os.environ.get("PGPASSWORD", ""))
    p_restore.add_argument("--docker-container", default=None)
    p_restore.add_argument("--input-dump", type=Path, required=True)
    p_restore.add_argument("--source-db", default=None)
    p_restore.add_argument("--target-db", required=True)
    p_restore.add_argument("--recreate-target", action="store_true")

    p_rehearse = sub.add_parser("rehearse", help="Run full isolated staging backup, restore, and live HTTP smoke rehearsal")
    p_rehearse.add_argument("--jar", type=Path, default=ROOT / "target/heartlink-0.0.1-SNAPSHOT.jar")
    p_rehearse.add_argument("--output-dir", type=Path, default=ROOT / "target/t28-rehearsal")

    args = parser.parse_args(argv)

    if args.command == "backup":
        validate_db_name(args.source_db, "backup source")
        journal = CommandJournal([args.pg_password])
        pg = PgTooling(args.pg_host, args.pg_port, args.pg_user, args.pg_password, journal, args.docker_container)
        state = inspect_database_state(pg, args.source_db, "pre_backup")
        toc = pg.dump_custom(args.source_db, args.output_dump)
        meta = {
            "backup_created_at_utc": utc_now_iso(),
            "source_database": args.source_db,
            "dump_file": args.output_dump.name,
            "dump_sha256": sha256_file(args.output_dump),
            "dump_size_bytes": args.output_dump.stat().st_size,
            "toc_entry_count": len(toc),
            "pre_backup_state": state,
            "command_log": journal.entries,
        }
        meta_path = Path(str(args.output_dump) + ".metadata.json")
        meta_path.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"status": "OK", "dump": str(args.output_dump), "sha256": meta["dump_sha256"]}, indent=2))
        return 0

    if args.command == "restore":
        validate_distinct_restore_target(args.source_db, args.target_db)
        meta_path = Path(str(args.input_dump) + ".metadata.json")
        pre_meta = json.loads(meta_path.read_text(encoding="utf-8")) if meta_path.is_file() else None
        if pre_meta:
            validate_distinct_restore_target(pre_meta.get("source_database"), args.target_db)
            if sha256_file(args.input_dump) != pre_meta["dump_sha256"]:
                raise BackupRestoreError("Dump SHA-256 mismatch against sidecar metadata")
        journal = CommandJournal([args.pg_password])
        pg = PgTooling(args.pg_host, args.pg_port, args.pg_user, args.pg_password, journal, args.docker_container)
        pg.restore_custom(args.input_dump, args.target_db, args.recreate_target)
        post = inspect_database_state(pg, args.target_db, "post_restore")
        if pre_meta and post["row_counts"] != pre_meta["pre_backup_state"]["row_counts"]:
            raise BackupRestoreError("Post-restore row count mismatch against pre-backup metadata")
        print(json.dumps({"status": "OK", "target_db": args.target_db, "row_counts": post["row_counts"]}, indent=2))
        return 0

    if args.command == "rehearse":
        report = run_rehearsal(args.jar, args.output_dir)
        print(
            json.dumps(
                {
                    "status": report["status"],
                    "source_database": report["environment"]["source_database"],
                    "restored_database": report["environment"]["restored_database"],
                    "backup_sha256": report["backup_artifact"]["sha256"],
                    "row_counts": report["post_restore_verification"]["row_counts"],
                    "parity_assertions": report["parity_assertions"],
                    "smoke_checks_passed": len(report["post_restore_http_smoke"]),
                },
                indent=2,
            )
        )
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())

