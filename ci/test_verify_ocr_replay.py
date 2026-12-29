import copy
import unittest
from verify_ocr_replay import check


class ReplayVerificationTest(unittest.TestCase):
    def setUp(self):
        self.truth = {video: [{'address': f'Testovací {i}, Vzorkov 10000', 'bags': i,
                               'tip' if video == 'history' else 'previewTip': i * 100}
                              for i in (1, 2)] for video in ('list', 'history')}
        self.frames = [{'video': video, 'rows': copy.deepcopy(rows)}
                       for video, rows in self.truth.items()]

    def test_exact_transcription_passes(self):
        self.assertTrue(check(self.frames, self.truth, {'list': 1, 'history': 1})['passed'])

    def test_matching_totals_do_not_hide_swapped_fields(self):
        rows = self.frames[0]['rows']
        rows[0]['bags'], rows[1]['bags'] = rows[1]['bags'], rows[0]['bags']
        self.assertFalse(check(self.frames, self.truth)['passed'])

    def test_duplicate_cannot_replace_missing_customer(self):
        self.frames[0]['rows'][1] = self.frames[0]['rows'][0].copy()
        report = check(self.frames, self.truth)
        self.assertFalse(report['passed'])
        self.assertEqual(1, report['summary']['list']['duplicates'])

    def test_missing_zero_is_not_an_explicit_zero(self):
        self.truth['history'][0]['tip'] = 0
        self.frames[1]['rows'][0]['tip'] = None
        self.assertFalse(check(self.frames, self.truth)['passed'])

    def test_truncated_replay_cannot_pass(self):
        self.assertFalse(check(self.frames, self.truth, {'list': 2, 'history': 1})['passed'])

    def test_route_order_is_checked_and_history_can_scroll_in_either_direction(self):
        self.frames[1]['rows'].reverse()
        self.assertTrue(check(self.frames, self.truth)['passed'])
        self.frames[0]['rows'].reverse()
        self.assertFalse(check(self.frames, self.truth)['passed'])

    def test_wrong_name_is_reported_without_disclosing_it(self):
        self.truth['list'][0]['name'] = 'Eva Vzorová'
        self.frames[0]['rows'][0]['name'] = 'Jana Ukázková'
        result = check(self.frames, self.truth)
        self.assertFalse(result['passed'])
        self.assertNotIn('Jana', str(result))
        self.assertNotIn('Eva', str(result))

    def test_count_only_truth_is_rejected(self):
        self.truth['list'] = {'bags': [1, 2], 'tips': [100, 200]}
        with self.assertRaises(ValueError):
            check(self.frames, self.truth)


if __name__ == '__main__':
    unittest.main()
