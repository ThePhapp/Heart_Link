"""Summarize the paired supplemental benchmark, including CPU per successful request."""
import argparse
import json
import gzip
import hashlib
import math
from collections import Counter
from pathlib import Path
from statistics import median


def validate(directory, rows, allow_transport_errors=False):
    expected = {(version, run, case, kind) for version in ('main', 'candidate')
                for run in (1, 2, 3) for case, kind in
                (('correctness', 'swipe'), ('uniform', 'swipe'), ('hot', 'swipe'),
                 ('mixed', 'swipe'), ('mixed', 'chat_read'))}
    actual = [(row['version'], row['run'], row['case'], row['kind']) for row in rows]
    if len(actual) != len(expected) or set(actual) != expected:
        raise ValueError('Requires exactly three complete repetitions per version')
    raw_path = directory / 'raw_requests.json'
    if raw_path.exists():
        raw = json.loads(raw_path.read_text())
    else:
        with gzip.open(directory / 'raw_requests.json.gz', 'rt', encoding='utf-8') as stream:
            raw = json.load(stream)
    for row in rows:
        if not math.isfinite(row['seconds']) or row['seconds'] <= 0 or (row['case'] != 'correctness' and not 30 <= row['seconds'] <= 37.5):
            raise ValueError('Invalid measurement duration')
        subset = [record for record in raw if all(record[key] == row[key]
                  for key in ('version', 'run', 'case', 'kind'))]
        counts = dict(Counter(str(record['status']) for record in subset))
        allowed = {'201', '409'} if row['case'] == 'correctness' else {'200'} if row['kind'] == 'chat_read' else {'201'}
        if allow_transport_errors and row['case'] != 'correctness':
            allowed.add('0')
        if not subset or counts != row['status_counts'] or set(counts) - allowed or len(subset) != row['requests']:
            raise ValueError('Raw response counts do not match summary')
        latency = sorted(record['latency_ms'] for record in subset)
        if any(not math.isfinite(value) or value < 0 for value in latency):
            raise ValueError('Invalid raw latency')
        if latency[math.ceil(.95 * len(latency))-1] != row['p95_ms']:
            raise ValueError('Raw p95 does not match summary')
        successful = sum(value for code, value in counts.items() if 200 <= int(code) < 300)
        if not math.isclose(successful / row['seconds'], row['successful_rps'], rel_tol=1e-10):
            raise ValueError('Raw successful RPS does not match summary')
    if sum(row['requests'] for row in rows) != len(raw):
        raise ValueError('Raw contains unexpected groups')
    manifest = directory / 'manifest.json'
    if manifest.exists():
        for name, expected_hash in json.loads(manifest.read_text()).items():
            path = directory / name
            with path.open('rb') as stream:
                if hashlib.file_digest(stream, 'sha256').hexdigest() != expected_hash:
                    raise ValueError(f'Manifest hash mismatch: {name}')
    return len(raw)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--check', action='store_true')
    parser.add_argument('--allow-transport-errors', action='store_true', help='Retain status=0 in latency/counts; does not pass a zero-error gate')
    args = parser.parse_args()
    rows = json.loads((args.directory / 'summary.json').read_text())
    raw_count = validate(args.directory, rows, args.allow_transport_errors)
    validation = json.loads((args.directory / 'validation.json').read_text())
    if validation['unexpected_responses'] != 0 and not args.allow_transport_errors:
        raise ValueError('Run contains unexpected responses')
    for version in ('main', 'candidate'):
        for run in (1, 2, 3):
            invariants = json.loads((args.directory / f'{version}-{run}-invariants.json').read_text())
            if invariants['counts'] != '2000|1000|2000|0' or invariants['status_counts'] != {'201': 2000, '409': 1000}:
                raise ValueError('Reciprocal/duplicate invariants failed')
    metrics = []
    for case in ('uniform', 'hot', 'mixed'):
        values = {}
        for version in ('main', 'candidate'):
            runs = []
            for run in (1, 2, 3):
                subset = [r for r in rows if (r['version'], r['case'], r['run']) == (version, case, run)]
                resource = json.loads((args.directory / f'{version}-{run}-{case}-resources.json').read_text())
                successful = sum(sum(n for code, n in r['status_counts'].items()
                                     if 200 <= int(code) < 300) for r in subset)
                runs.append({'run': run, 'cpu_cores': resource['cpu_seconds'] / subset[0]['seconds'],
                             'cpu_ms_per_success': resource['cpu_seconds'] * 1000 / successful,
                             **{f"{r['kind']}_{metric}": r[metric] for r in subset
                                for metric in ('successful_rps', 'p95_ms')}})
            values[version] = {'runs': runs, 'median': {
                k: median(r[k] for r in runs) for k in runs[0] if k != 'run'}}
        values['change_percent'] = {k: (values['candidate']['median'][k] /
                                       values['main']['median'][k] - 1) * 100
                                    for k in values['main']['median']}
        metrics.append({'case': case, **values})
    if args.check:
        if json.loads((args.directory / 'comparison.json').read_text()) != metrics:
            raise ValueError('Comparison is stale')
        print(f'Validated {raw_count} raw records and {len(rows)} summaries')
        return
    (args.directory / 'comparison.json').write_text(json.dumps(metrics, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(metrics, indent=2))


if __name__ == '__main__':
    main()
