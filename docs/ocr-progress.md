# Android OCR checkpoint 2026-12-30
Source fix/ocr-verification at 8443a29a002a457cd8ef5887f62ee0d34424c2f4.
Actions run 52695742443 passed 348 Android unit tests and 26 checker tests.
Older replay 52630949843 timed out waiting for encrypted input and targeted another revision.

Run python3 ci/ocr_batches.py LONG.mp4 SHORT.mp4 PRIVATE_DIRECTORY outside the checkout with Python 3.11+, Pillow and ffmpeg. Use the 42.725 s and 20.506 s videos in that order. Exclude duplicate long upload. Sampling v1 is a new selection, 84 + 41 images. Private state includes source and image digests. Never commit private state, media, customer fields or logs.
All batches 01 through 05 prepared and validated (25 each). Second pass reused five. Removing one frame rebuilt only batch 03 with identical hashes. Local cache may expire, regenerate from originals when absent.
Android replay pending for all five. Prior working counts 12 and 26 need independent verification. Next match timestamps against private annotations, then run latest Android code with encrypted inputs. Preserve order and carry scanner state across batch boundaries within a video. Record only aggregate counts, latency and source revision here. Do not mark OCR passed from preparation or synthetic tests.


## Manual review and replay 52696898581
Rebuilt 125 original PNGs and verified all five cached batches on second pass. Manually counted 12 list orders (41 frames, short clip) and 26 history orders (84 frames, long clip). Final history clip includes the queue page. These are expected counts, not scanner results.
Run 52696898581 targets 8443a29. Input transfer started. The runner's truth.json only supplies list length. Use independently annotated private truth for comparison. Never publish encrypted results, media, private annotations or device logs in this document. Release pending actual replay verification.

## Night replay, frames 6–10 per clip
Revision ed7fab5489f17c4c9e7c3b1b5cb8a942158c1499, Android replay 52776704983. On 10 frames with fresh state per clip, list saved 4 of 6 visible orders (baseline 1), history saved 2 of 5 (baseline 2). No duplicate saved rows. The history order with 50 CZK tip was still missed. Median time per list frame 5.738 s and per history frame 9.434 s on emulator. Aggregate median 9.346 s. Counts measure saved orders, not exact field accuracy. Test branch only.

## Night replay, frames 11–15 per clip
Android run 52779140224, unchanged ed7fab5, fresh state per clip. Saved 3/4 identifiable orders in list and 3/4 in history, no duplicate rows. Bag totals correct on all six saved rows. History captured the 50 CZK tip. One list preview tip missing, names and streets still have OCR errors. Emulator median per frame 5.866 s list, 9.614 s history.
