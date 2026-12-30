import copy
import unittest
from verify_ocr_replay import check


class ReplayVerificationTest(unittest.TestCase):
    def setUp(self):
        self.truth = {video: [{'address': f'Testovací {i}, Vzorkov 10000', 'bags': i,
                               'tip' if video == 'history' else 'previewTip': i * 100}
                              for i in (1, 2)] for video in ('list', 'history')}
        self.frames = [{'video': video, 'ms': 0, 'rows': copy.deepcopy(rows)}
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

    def test_repeated_timestamp_cannot_replace_a_missing_frame(self):
        self.frames.insert(1, copy.deepcopy(self.frames[0]))
        self.assertFalse(check(self.frames, self.truth, {'list': 2, 'history': 1})['passed'])

    def test_out_of_order_timestamps_cannot_pass_with_correct_final_rows(self):
        self.frames[0]['ms'] = 900
        earlier = copy.deepcopy(self.frames[0])
        earlier['ms'] = 400
        self.frames.insert(1, earlier)
        self.assertFalse(check(self.frames, self.truth, {'list': 2, 'history': 1})['passed'])

    def test_each_frame_requires_a_nonnegative_integer_timestamp(self):
        for invalid in (None, -1, True, '0', 0.5):
            with self.subTest(timestamp=invalid):
                frames = copy.deepcopy(self.frames)
                frames[0]['ms'] = invalid
                self.assertFalse(check(frames, self.truth)['passed'])
        del self.frames[0]['ms']
        self.assertFalse(check(self.frames, self.truth)['passed'])

    def test_variable_intervals_and_separate_video_timelines_are_valid(self):
        first = self.frames[0]
        samples = [dict(copy.deepcopy(first), ms=ms) for ms in (120, 375, 1400)]
        # History has its own timeline and can start below the last list timestamp.
        self.assertTrue(check(samples + self.frames[1:], self.truth,
                              {'list': 3, 'history': 1})['passed'])

    def test_temporary_saved_duplicate_is_detected_before_a_correct_final_frame(self):
        earlier = copy.deepcopy(self.frames[0])
        earlier['rows'].append(copy.deepcopy(earlier['rows'][0]))
        self.frames[0]['ms'] = 700
        self.frames.insert(0, earlier)
        result = check(self.frames, self.truth, {'list': 2, 'history': 1})
        self.assertFalse(result['passed'])
        self.assertEqual(0, result['summary']['list']['duplicates'])
        self.assertEqual(1, result['summary']['list']['duplicate_frames'])

    def test_postal_spacing_does_not_hide_temporary_duplicate(self):
        earlier = copy.deepcopy(self.frames[0])
        earlier['rows'].append(dict(earlier['rows'][0], address='Testovaci 1, Vzorkov 100 00'))
        self.frames[0]['ms'] = 500
        self.frames.insert(0, earlier)
        result = check(self.frames, self.truth)
        self.assertFalse(result['passed'])
        self.assertEqual(1, result['summary']['list']['duplicate_frames'])

    def test_duplicate_raw_detections_are_not_duplicate_saved_orders(self):
        self.frames[0]['cards'] = [copy.deepcopy(self.frames[0]['rows'][0])] * 2
        result = check(self.frames, self.truth)
        self.assertTrue(result['passed'])
        self.assertEqual(0, result['summary']['list']['duplicate_frames'])

    def test_name_spelling_differences_are_reported_separately_from_identity(self):
        for row, name in zip(self.truth['list'], ('Lukáš Vzor', 'Eva Vzorová')):
            row['name'] = name
        for row, name in zip(self.frames[0]['rows'], ('Lukäš Vzor', 'Eva Vzorova')):
            row['name'] = name
        result = check(self.frames, self.truth)
        self.assertTrue(result['passed'])
        self.assertEqual(2, result['summary']['list']['matched'])
        self.assertEqual(2, result['summary']['list']['names_checked'])
        self.assertEqual(2, result['summary']['list']['name_spelling_differences'])
        self.assertNotIn('Luk', str(result))
        self.assertNotIn('Eva', str(result))

    def test_unicode_composition_case_and_spacing_do_not_change_name_spelling(self):
        self.truth['list'][0]['name'] = 'Éva Vzorová'
        self.frames[0]['rows'][0]['name'] = ' E\u0301VA\t VZOROVA\u0301 '
        result = check(self.frames, self.truth)
        self.assertTrue(result['passed'])
        self.assertEqual(1, result['summary']['list']['names_checked'])
        self.assertEqual(0, result['summary']['list']['name_spelling_differences'])

    def test_numeric_fields_require_integers_without_boolean_coercion(self):
        for frame_index, video in enumerate(('list', 'history')):
            amount = 'tip' if video == 'history' else 'previewTip'
            for field, invalid_values in (('bags', (True, 1.0, '1', None)),
                                          (amount, (False, 0.0, '0', -1))):
                for invalid in invalid_values:
                    with self.subTest(video=video, field=field, value=invalid):
                        frames = copy.deepcopy(self.frames)
                        truth = copy.deepcopy(self.truth)
                        truth[video][0][amount] = 0
                        frames[frame_index]['rows'][0][amount] = 0
                        frames[frame_index]['rows'][0][field] = invalid
                        result = check(frames, truth)
                        self.assertFalse(result['passed'])
                        self.assertIn(f'{video}: 1 frames contain invalid saved row fields',
                                      result['errors'])

    def test_invalid_intermediate_numeric_fields_cannot_be_hidden_by_final_rows(self):
        for field, invalid in (('bags', True), ('previewTip', 100.0)):
            with self.subTest(field=field):
                frames = copy.deepcopy(self.frames)
                earlier = copy.deepcopy(frames[0])
                earlier['rows'][0][field] = invalid
                frames[0]['ms'] = 500
                frames.insert(0, earlier)
                result = check(frames, self.truth, {'list': 2, 'history': 1})
                self.assertFalse(result['passed'])
                self.assertTrue(result['summary']['list']['final_complete_normalized_fields_passed'])

    def test_intermediate_unknown_fields_can_be_completed_without_inventing_zero(self):
        earlier = copy.deepcopy(self.frames[0])
        earlier['rows'][0]['bags'] = -1
        earlier['rows'][0]['previewTip'] = None
        del earlier['rows'][1]['previewTip']
        self.frames[0]['ms'] = 500
        self.frames.insert(0, earlier)
        result = check(self.frames, self.truth, {'list': 2, 'history': 1})
        self.assertTrue(result['passed'])
        self.assertTrue(result['summary']['list']['final_complete_normalized_fields_passed'])

    def test_unknown_or_missing_video_labels_are_rejected_without_disclosing_them(self):
        for label in ('unrecognized-private-label', None, 1):
            with self.subTest(label=label):
                frames = copy.deepcopy(self.frames)
                frames.append({'video': label, 'ms': 0, 'rows': []})
                result = check(frames, self.truth, {'list': 1, 'history': 1})
                self.assertFalse(result['passed'])
                self.assertIn('replay: 1 frames have missing or unknown video labels', result['errors'])
                self.assertNotIn('unrecognized-private-label', str(result))
        self.frames.append({'ms': 0, 'rows': []})
        self.assertFalse(check(self.frames, self.truth)['passed'])

    def test_address_spelling_differences_are_reported_separately_from_identity(self):
        self.frames[0]['rows'][0]['address'] = 'Testovaci 1, Vzorkov 10000'
        result = check(self.frames, self.truth)
        self.assertTrue(result['passed'])
        self.assertEqual(2, result['summary']['list']['addresses_checked'])
        self.assertEqual(1, result['summary']['list']['address_spelling_differences'])
        self.assertTrue(result['summary']['list']['final_complete_normalized_fields_passed'])
        self.assertNotIn('Testovaci', str(result))
        self.assertNotIn('Testovací', str(result))

    def test_unicode_composition_case_and_spacing_do_not_change_address_spelling(self):
        self.frames[0]['rows'][0]['address'] = ' TESTOVACI\u0301 1,\t VZORKOV 10000 '
        result = check(self.frames, self.truth)
        self.assertTrue(result['passed'])
        self.assertEqual(2, result['summary']['list']['addresses_checked'])
        self.assertEqual(0, result['summary']['list']['address_spelling_differences'])

    def test_final_field_pass_requires_all_complete_identities_and_supplied_names(self):
        self.truth['list'][0]['name'] = 'Eva Vzorová'
        self.frames[0]['rows'][0]['name'] = 'Eva Vzorová'
        result = check(self.frames, self.truth)
        self.assertTrue(result['summary']['list']['final_complete_normalized_fields_passed'])
        self.assertTrue(result['summary']['history']['final_complete_normalized_fields_passed'])
        for field, invalid in (('bags', -1), ('previewTip', None), ('name', 'Jana Ukázková')):
            with self.subTest(field=field):
                frames = copy.deepcopy(self.frames)
                frames[0]['rows'][0][field] = invalid
                result = check(frames, self.truth)
                self.assertFalse(result['summary']['list']['final_complete_normalized_fields_passed'])
                self.assertTrue(result['summary']['history']['final_complete_normalized_fields_passed'])

    def test_final_field_pass_does_not_hide_an_incomplete_video_replay(self):
        result = check(self.frames, self.truth, {'list': 2, 'history': 1})
        self.assertFalse(result['passed'])
        self.assertTrue(result['summary']['list']['final_complete_normalized_fields_passed'])

    def test_malformed_saved_fields_report_failure_without_disclosing_values(self):
        for field, invalid in (('address', None), ('name', 7), ('bags', []), ('previewTip', {})):
            with self.subTest(field=field):
                frames = copy.deepcopy(self.frames)
                frames[0]['rows'][0][field] = invalid
                result = check(frames, self.truth)
                self.assertFalse(result['passed'])
                self.assertIn('list: 1 frames contain invalid saved row fields', result['errors'])


if __name__ == '__main__':
    unittest.main()
