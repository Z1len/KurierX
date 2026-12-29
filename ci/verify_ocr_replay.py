#!/usr/bin/env python3
"""Check private replay output against manually transcribed orders.

The input JSONL and truth JSON stay outside the repository. This verifier prints
only counts and field names, never customer names, addresses or recognized text.
Truth format: {"list": [{"address": ..., "bags": 1, "previewTip": 0}],
              "history": [{"address": ..., "bags": 1, "tip": 0}]}
All amounts are integer halers, including explicit zero. Missing is never zero.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import unicodedata


def canonical(value):
    value = unicodedata.normalize('NFD', value.casefold())
    value = ''.join(c for c in value if unicodedata.category(c) != 'Mn')
    return ' '.join(re.findall(r'[^\W_]+', value, flags=re.UNICODE))


def identity(row, amount):
    return canonical(row['address']), row.get('bags'), row.get(amount)


def check(frames, truth, expected_frames=None):
    errors = []
    summary = {}
    for video in ('list', 'history'):
        samples = [f for f in frames if f.get('video') == video]
        if not samples:
            errors.append(f'{video}: missing replay')
            continue
        if expected_frames and len(samples) != expected_frames[video]:
            errors.append(f'{video}: incomplete replay')
        expected = truth[video]
        if not isinstance(expected, list) or not expected:
            raise ValueError('Truth must contain independently transcribed orders')
        amount = 'tip' if video == 'history' else 'previewTip'
        for row in expected:
            if not isinstance(row.get('address'), str) or not row['address'].strip() or any(
                type(row.get(field)) is not int or row[field] < 0 for field in ('bags', amount)
            ):
                raise ValueError('Expected address, bag count and explicit integer amount')
        rows = samples[-1]['rows']
        want = [identity(row, amount) for row in expected]
        got = [identity(row, amount) for row in rows]
        if len(set(want)) != len(want):
            raise ValueError('Truth contains duplicate capture identities')
        if len(rows) != len(expected):
            errors.append(f'{video}: order count {len(rows)}/{len(expected)}')
        duplicate_count = sum(n - 1 for n in Counter(got).values() if n > 1)
        if duplicate_count:
            errors.append(f'{video}: {duplicate_count} duplicate orders')
        missing = Counter(want) - Counter(got)
        extra = Counter(got) - Counter(want)
        if missing or extra:
            errors.append(f'{video}: {sum(missing.values())} unmatched expected orders; '
                          f'{sum(extra.values())} unexpected or incorrect orders')
        if video == 'list' and Counter(want) == Counter(got) and want != got:
            errors.append(f'{video}: delivery order changed')
        # Names are optional in truth, but when supplied they are checked per
        # complete identity instead of comparing totals or accepting a neighbour.
        indexed = {identity(row, amount): row for row in rows}
        wrong_names = sum('name' in row and identity(row, amount) in indexed and
                          canonical(row['name']) != canonical(indexed[identity(row, amount)].get('name', ''))
                          for row in expected)
        if wrong_names:
            errors.append(f'{video}: {wrong_names} incorrect customer names')
        summary[video] = {'frames': len(samples), 'orders': len(rows),
                          'expected': len(expected), 'duplicates': duplicate_count,
                          'matched': sum((Counter(want) & Counter(got)).values())}
    return {'passed': not errors, 'summary': summary, 'errors': errors}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('replay', type=Path)
    parser.add_argument('truth', type=Path)
    parser.add_argument('--list-frames', type=int, required=True)
    parser.add_argument('--history-frames', type=int, required=True)
    args = parser.parse_args()
    frames = [json.loads(line) for line in args.replay.read_text().splitlines() if line.strip()]
    result = check(frames, json.loads(args.truth.read_text()),
                   {'list': args.list_frames, 'history': args.history_frames})
    print(json.dumps(result, indent=2))
    return 0 if result['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
