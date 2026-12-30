#!/usr/bin/env python3
"""Check private replay output against manually transcribed orders.

The input JSONL and truth JSON stay outside the repository. This verifier prints
only counts and field names, never customer names, addresses or recognized text.
Truth format: {"list": [{"address": ..., "bags": 1, "previewTip": 0}],
              "history": [{"address": ..., "bags": 1, "tip": 0}]}
All amounts are integer halers, including explicit zero. Missing is never zero.
Saved rows may temporarily have bags=-1 and null/missing amounts, but boolean,
floating-point and string numeric values are invalid in every saved frame.
Each replay frame has a nonnegative integer ``ms`` timestamp, strictly increasing
within its video. Frame intervals may vary. Duplicate saved rows are checked in
every frame; raw detections may overlap. Only list/history video labels are valid.
Name and address spelling differences preserve diacritics in the summary,
separately from case/diacritic/punctuation-normalized identity checks.
final_complete_normalized_fields_passed describes the final saved addresses,
bags, amounts and any names supplied in truth. It does not imply spelling-perfect
text, a complete replay, correct route ordering or error-free intermediate rows.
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
    # Match the postal-code normalization used by AddressHints.canonical.
    address = re.sub(r'\b(\d{3})\s+(\d{2})\b', r'\1\2', row['address'])
    return canonical(address), row.get('bags'), row.get(amount)


def spelling(value):
    return ' '.join(unicodedata.normalize('NFC', value.casefold()).split())


def valid_saved_row(row):
    return (isinstance(row, dict) and isinstance(row.get('address'), str)
            and bool(row['address'].strip()) and isinstance(row.get('name', ''), str)
            and type(row.get('bags')) is int and row['bags'] >= -1
            and all(row.get(field) is None or type(row[field]) is int and row[field] >= 0
                    for field in ('tip', 'previewTip')))


def check(frames, truth, expected_frames=None):
    errors = []
    summary = {}
    unknown_videos = sum(not isinstance(frame, dict) or frame.get('video') not in ('list', 'history')
                         for frame in frames)
    if unknown_videos:
        errors.append(f'replay: {unknown_videos} frames have missing or unknown video labels')
    for video in ('list', 'history'):
        samples = [f for f in frames if isinstance(f, dict) and f.get('video') == video]
        if not samples:
            errors.append(f'{video}: missing replay')
            continue
        if expected_frames and len(samples) != expected_frames[video]:
            errors.append(f'{video}: incomplete replay')
        timestamps = [sample.get('ms') for sample in samples]
        if any(type(ms) is not int or ms < 0 for ms in timestamps):
            errors.append(f'{video}: missing or invalid frame timestamp')
        elif any(before >= after for before, after in zip(timestamps, timestamps[1:])):
            errors.append(f'{video}: frame timestamps are repeated or out of order')
        expected = truth[video]
        if not isinstance(expected, list) or not expected:
            raise ValueError('Truth must contain independently transcribed orders')
        amount = 'tip' if video == 'history' else 'previewTip'
        for row in expected:
            if not isinstance(row, dict) or not isinstance(row.get('address'), str) or not row['address'].strip() or any(
                type(row.get(field)) is not int or row[field] < 0 for field in ('bags', amount)
            ) or not isinstance(row.get('name', ''), str):
                raise ValueError('Expected address, bag count and explicit integer amount')
        saved = [sample.get('rows') for sample in samples]
        invalid_frames = sum(not isinstance(rows, list) or any(not valid_saved_row(row) for row in rows)
                             for rows in saved)
        if invalid_frames:
            errors.append(f'{video}: {invalid_frames} frames contain invalid saved row fields')
        # Never let Python's True == 1 or 1.0 == 1 make malformed fields match
        # a transcription. Keep invalid rows in the displayed order count.
        validated = [[row for row in rows if valid_saved_row(row)] if isinstance(rows, list) else []
                     for rows in saved]
        rows = saved[-1] if isinstance(saved[-1], list) else []
        valid_rows = validated[-1]
        want = [identity(row, amount) for row in expected]
        got = [identity(row, amount) for row in valid_rows]
        if len(set(want)) != len(want):
            raise ValueError('Truth contains duplicate capture identities')
        if len(rows) != len(expected):
            errors.append(f'{video}: order count {len(rows)}/{len(expected)}')
        duplicate_count = sum(n - 1 for n in Counter(got).values() if n > 1)
        duplicate_frames = sum(any(n > 1 for n in Counter(
            identity(row, amount) for row in sample_rows).values()) for sample_rows in validated)
        if duplicate_frames:
            errors.append(f'{video}: {duplicate_frames} frames contain duplicate saved orders')
        missing = Counter(want) - Counter(got)
        extra = Counter(got) - Counter(want)
        if missing or extra:
            errors.append(f'{video}: {sum(missing.values())} unmatched expected orders; '
                          f'{sum(extra.values())} unexpected or incorrect orders')
        if video == 'list' and Counter(want) == Counter(got) and want != got:
            errors.append(f'{video}: delivery order changed')
        # Names are optional in truth, but when supplied they are checked per
        # complete identity instead of comparing totals or accepting a neighbour.
        indexed = {identity(row, amount): row for row in valid_rows}
        name_pairs = [(row['name'], indexed[identity(row, amount)].get('name', ''))
                      for row in expected if 'name' in row and identity(row, amount) in indexed]
        address_pairs = [(row['address'], indexed[identity(row, amount)]['address'])
                         for row in expected if identity(row, amount) in indexed]
        wrong_names = sum(canonical(want_name) != canonical(got_name)
                          for want_name, got_name in name_pairs)
        spelling_differences = sum(spelling(want_name) != spelling(got_name)
                                  for want_name, got_name in name_pairs)
        address_spelling_differences = sum(spelling(want_address) != spelling(got_address)
                                          for want_address, got_address in address_pairs)
        if wrong_names:
            errors.append(f'{video}: {wrong_names} incorrect customer names')
        final_fields_passed = (len(valid_rows) == len(rows) == len(expected)
                               and Counter(want) == Counter(got) and wrong_names == 0)
        summary[video] = {'frames': len(samples), 'orders': len(rows),
                          'expected': len(expected), 'duplicates': duplicate_count,
                          'duplicate_frames': duplicate_frames,
                          'invalid_saved_row_frames': invalid_frames,
                          'names_checked': len(name_pairs),
                          'name_spelling_differences': spelling_differences,
                          'addresses_checked': len(address_pairs),
                          'address_spelling_differences': address_spelling_differences,
                          'final_complete_normalized_fields_passed': final_fields_passed,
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
