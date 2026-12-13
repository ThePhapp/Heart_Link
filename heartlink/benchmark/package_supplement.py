"""Package supplemental measurements without application logs or credentials."""

import argparse
import gzip
import hashlib
import json
from pathlib import Path
import shutil

from summarize_supplement import validate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('destination', type=Path)
    parser.add_argument('--allow-transport-errors', action='store_true')
    args = parser.parse_args()
    validate(args.source, json.loads((args.source / 'summary.json').read_text()), args.allow_transport_errors)
    args.destination.mkdir(parents=True, exist_ok=False)
    for path in args.source.glob('*.json'):
        if path.name in ('manifest.json', 'raw_requests.json'):
            continue
        document = json.loads(path.read_text(encoding='utf-8'))
        (args.destination / path.name).write_bytes((json.dumps(document, indent=2) + '\n').encode())
    raw = args.source / 'raw_requests.json'
    with raw.open('rb') as source, (args.destination / 'raw_requests.json.gz').open('wb') as target:
        with gzip.GzipFile(filename='', mode='wb', fileobj=target, mtime=0) as compressed:
            shutil.copyfileobj(source, compressed)
    manifest = {}
    for path in args.destination.iterdir():
        with path.open('rb') as stream:
            manifest[path.name] = hashlib.file_digest(stream, 'sha256').hexdigest()
    (args.destination / 'manifest.json').write_bytes((json.dumps(manifest, indent=2) + '\n').encode())
    (args.destination / '.gitattributes').write_bytes(b'*.json text eol=lf\n*.gz binary\n')
    print(f'Packaged {len(manifest)} evidence files')


if __name__ == '__main__':
    main()
