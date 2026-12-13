"""Summarize the paired supplemental benchmark, including CPU per successful request."""
import argparse
import json
from pathlib import Path
from statistics import median
from paired_final_benchmark import save


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    args = parser.parse_args()
    rows = json.loads((args.directory / 'summary.json').read_text())
    if len([r for r in rows if r['case'] == 'correctness']) != 6:
        raise ValueError('Requires three completed repetitions per version')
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
    save(args.directory / 'comparison.json', metrics)
    print(json.dumps(metrics, indent=2))


if __name__ == '__main__':
    main()
