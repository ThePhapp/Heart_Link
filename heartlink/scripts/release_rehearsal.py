"""T32: exercise candidate, application rollback and backup recovery in isolated Compose."""

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets
import tempfile

from db_backup_restore import (CommandJournal, PgTooling, http_json, inspect_database_state,
                               sha256_file, validate_distinct_restore_target)
from staging_smoke import Staging, expect, http_smoke, inspect_candidate


PARITY_FIELDS = ("row_counts", "table_sha256_digests", "id_bounds", "flyway_history",
                 "foreign_key_constraint_count", "foreign_key_orphans", "identity_sequences")


def assert_parity(before, after):
    for field in PARITY_FIELDS:
        expect(before[field] == after[field], f"Restore mismatch: {field}")


def seed_recovery_state(base, fixture):
    login = http_json("POST", base + "/auth/login", 200, fixture["credentials"]["alice"])
    rotated = http_json("POST", base + "/auth/refresh", 200, {"refresh_token": login["refresh_token"]})
    fixture["revoked_refresh"] = login["refresh_token"]
    fixture["active_refresh"] = rotated["refresh_token"]
    target = http_json("POST", base + "/auth/register", 201,
                       {"email": "idempotency@t32.example.test", "password": secrets.token_urlsafe(24), "name": "T32"})
    fixture["swipe_body"] = {"target_id": target["id"], "action": "pass"}
    fixture["swipe_reply"] = http_json("POST", base + "/swipes", 201, fixture["swipe_body"],
                                       rotated["access_token"], {"Idempotency-Key": "t32-recovery"})


def recover_http(staging, fixture):
    host = staging.compose("port", "app", "8080").stdout.strip()
    base = "http://" + host + "/api/v1"
    tokens = {name: http_json("POST", base + "/auth/login", 200, credentials)["access_token"]
              for name, credentials in fixture["credentials"].items()}
    http_json("POST", base + "/auth/refresh", 401, {"refresh_token": fixture["revoked_refresh"]})
    replay = http_json("POST", base + "/swipes", 201, fixture["swipe_body"], tokens["alice"],
                       {"Idempotency-Key": "t32-recovery"})
    expect(replay == fixture["swipe_reply"], "Pre-backup idempotency snapshot changed")
    matches = http_json("GET", base + "/matches", 200, token=tokens["bob"])
    expect(fixture["match_id"] in [item["id"] for item in matches["items"]], "Persisted match missing")
    path = base + f"/matches/{fixture['match_id']}/messages"
    messages = http_json("GET", path + "?after=0", 200, token=tokens["bob"])
    expect(any(item["id"] == fixture["message_id"] and item["content"] == "Staging smoke"
               for item in messages["items"]), "Pre-backup message missing")
    written = http_json("POST", path, 201, {"content": "T32 recovery write"}, tokens["alice"])
    expect(written["id"] > fixture["message_id"], "Restored sequence did not advance")
    delta = http_json("GET", path + f"?after={fixture['message_id']}", 200, token=tokens["bob"])
    expect(written["id"] in [item["id"] for item in delta["items"]], "Recovery write not readable")
    return {"login": 200, "persisted_match": True, "persisted_message": True,
            "new_message_id": written["id"], "delta": 200,
            "revoked_refresh": 401, "idempotent_replay": True}


def activate(staging, image, database):
    staging.compose("stop", "app")
    staging.image = image
    staging.env["HEARTLINK_STAGING_IMAGE"] = image
    staging.env["HEARTLINK_STAGING_DATABASE"] = database
    staging.compose("up", "-d", "--wait", "--wait-timeout", "85", "app", timeout=110)
    expect(staging.wait_for_readiness(200) == 200, "Recovery readiness failed")
    running_id = staging.compose("ps", "-q", "app").stdout.strip()
    actual_image = json.loads(staging.docker("inspect", running_id).stdout)[0]["Image"]
    expected_image = json.loads(staging.docker("image", "inspect", image).stdout)[0]["Id"]
    expect(actual_image == expected_image, "Running container image differs from requested image")
    return actual_image


def rehearse(staging, candidate, rollback, output, report):
    identities = {}
    for name, image_ref in (("candidate", candidate), ("rollback", rollback)):
        staging.image = image_ref
        metadata, revision = inspect_candidate(staging)
        identities[name] = {"image": image_ref, "image_id": metadata["Id"], "revision": revision}
    expect(identities["candidate"]["image_id"] != identities["rollback"]["image_id"],
           "Candidate and rollback must be distinct images")
    expect(identities["candidate"]["revision"] != identities["rollback"]["revision"],
           "Candidate and rollback must have distinct source revisions")
    report["images"] = identities
    source, restored = "heartlink_staging", "heartlink_staging_t32_restored"
    validate_distinct_restore_target(source, restored)
    report["state"] = "baseline image and fixture"
    staging.compose("up", "-d", "--wait", "--wait-timeout", "55", "postgres")
    activate(staging, rollback, source)
    host = staging.compose("port", "app", "8080").stdout.strip()
    fixture = {}
    report["baseline_http"] = http_smoke("http://" + host, fixture)
    seed_recovery_state("http://" + host + "/api/v1", fixture)
    staging.compose("stop", "app")
    container = staging.compose("ps", "-q", "postgres").stdout.strip()
    journal = CommandJournal(staging.secret_values)
    pg = PgTooling("127.0.0.1", 5432, "heartlink_staging", staging.secret_values[0], journal, container)
    report["state"] = "pre-change backup"
    before = inspect_database_state(pg, source, "before")
    expect(all(count > 0 for count in before["row_counts"].values()), "Backup fixture must populate all seven tables")
    dump = output / "pre-change.dump"
    toc = pg.dump_custom(source, dump)
    backup_hash = sha256_file(dump)
    report["backup"] = {"sha256": backup_hash, "bytes": dump.stat().st_size,
                        "toc_entries": len(toc), "source": source, "snapshot": before}
    report["state"] = "candidate on existing V3 database"
    activate(staging, candidate, source)
    report["candidate_http"] = recover_http(staging, fixture)
    report["state"] = "application rollback on compatible V3 schema"
    activate(staging, rollback, source)
    report["application_rollback_http"] = recover_http(staging, fixture)
    staging.compose("stop", "app")
    report["state"] = "restore pre-change backup to fresh database"
    expect(sha256_file(dump) == backup_hash, "Backup checksum mismatch")
    pg.restore_custom(dump, restored, recreate_target=False)
    after = inspect_database_state(pg, restored, "restored")
    assert_parity(before, after)
    report["restore"] = {"database": restored, "parity_fields": list(PARITY_FIELDS), "snapshot": after}
    report["state"] = "rollback image on restored database"
    activate(staging, rollback, restored)
    host = staging.compose("port", "app", "8080").stdout.strip()
    http_json("POST", "http://" + host + "/api/v1/auth/refresh", 200,
              {"refresh_token": fixture["active_refresh"]})
    report["active_refresh_after_restore"] = 200
    report["restore_http"] = recover_http(staging, fixture)
    logs = staging.compose("logs", "--no-color").stdout
    expect("[SECRET DETECTED]" not in logs, "Credentials appeared in application logs")
    (output / "commands.log").write_text(journal.render_log_lines(), encoding="utf-8")
    report["state"] = "cleanup"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", required=True)
    parser.add_argument("--rollback", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    report = {"started_at": datetime.now(timezone.utc).isoformat(), "state": "image validation"}
    with tempfile.TemporaryDirectory(prefix="heartlink-t32-") as directory:
        staging = Staging(args.rollback, Path(directory))
        try:
            rehearse(staging, args.candidate, args.rollback, args.output, report)
        except Exception as error:
            report["error"] = staging.redact(str(error))
            raise SystemExit(f"Release rehearsal failed at {report['state']}: {report['error']}") from None
        finally:
            try:
                staging.compose("down", "--volumes", "--remove-orphans")
                report["cleanup"] = "passed"
                if report["state"] == "cleanup":
                    report["state"] = "passed"
            except Exception as error:
                report["cleanup"] = staging.redact(str(error))
                report["state"] = "cleanup failed"
                raise SystemExit("Release rehearsal cleanup failed") from None
            finally:
                report["finished_at"] = datetime.now(timezone.utc).isoformat()
                for path in Path(directory).iterdir():
                    path.chmod(0o600)
                (args.output / "release.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("Release rehearsal passed")


if __name__ == "__main__":
    main()
