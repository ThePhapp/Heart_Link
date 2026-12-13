"""Alternating main/candidate comparison using the T25 HTTP fixtures and sampler."""
import argparse
import os
import platform
import subprocess
from pathlib import Path
from paired_final_benchmark import Benchmark, digest, save


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--baseline-jar', type=Path, required=True)
    parser.add_argument('--candidate-jar', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--psql', required=True)
    parser.add_argument('--pg-port', type=int, default=55432)
    parser.add_argument('--pg-user', default='postgres')
    parser.add_argument('--duration', type=float, default=30)
    parser.add_argument('--warmup', type=float, default=5)
    parser.add_argument('--repeats', type=int, default=3)
    args = parser.parse_args()
    args.keep_alive = True
    if args.duration < 30 or args.warmup < 5 or args.repeats < 3:
        parser.error('Requires 30s windows, 5s warmup and 3 repeats minimum')
    if not os.environ.get('PGPASSWORD'):
        parser.error('Set PGPASSWORD for the isolated test database; psql must not prompt')
    for jar in (args.baseline_jar, args.candidate_jar):
        if not jar.is_file():
            parser.error(f'JAR not found: {jar}')
    args.output.mkdir(parents=True, exist_ok=False)
    bench = Benchmark(args)
    save(args.output / 'env.json', {
        'arguments': {k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
        'jars': {label: digest(jar) for label, jar in
                 [('main', args.baseline_jar), ('candidate', args.candidate_jar)]},
        'runner_sha256': digest(Path(__file__)), 'platform': platform.platform(),
        'fixture_runner_sha256': digest(Path(__file__).with_name('paired_final_benchmark.py')),
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip(),
        'postgres': bench.sql('postgres', 'SELECT version()'),
        'limitations': ['Shared host, closed loop, app CPU only',
                        'Limiter disabled, admission cap 8, pool 10, 200000 users',
                        'Fresh JVM per version/repeat, alternating order, no production capacity claim']})
    try:
        for run in range(1, args.repeats + 1):
            versions = [('main', args.baseline_jar), ('candidate', args.candidate_jar)]
            if run % 2 == 0:
                versions.reverse()
            for label, jar in versions:
                # Unique log per JVM. Resource rows retain the version and repetition.
                with bench.app(f'{label}-{run}', jar) as (db, port):
                    bench.reset(db, True)
                    bench.correctness(db, port, label, run)
                    for case in ('uniform', 'hot', 'mixed'):
                        bench.reset(db, True)
                        def operation(worker, index):
                            if case == 'mixed' and worker < 4:
                                return 1, '/api/v1/matches/1/messages', None, 'chat_read'
                            if index >= 20000:
                                raise RuntimeError('Write trace exhausted')
                            target = 199000 + index % 1000 if case == 'uniform' else 199000
                            return 5000 + worker * 20000 + index, '/api/v1/swipes', {
                                'target_id': target, 'action': 'like'}, 'swipe'
                        bench.timed(label, run, case, port, operation, 8)
        unexpected = [r for r in bench.rows if r['status'] not in (200, 201, 409)]
        save(args.output / 'validation.json', {'unexpected_responses': len(unexpected)})
        if unexpected:
            raise RuntimeError('Unexpected responses retained in raw evidence')
    finally:
        bench.flush()
        save(args.output / 'manifest.json', {p.name: digest(p) for p in args.output.iterdir()
                                           if p.is_file() and p.name != 'manifest.json'})


if __name__ == '__main__':
    main()
