# Android OCR checkpoint 2026-12-30
Source fix/ocr-verification at 8443a29a002a457cd8ef5887f62ee0d34424c2f4.
Actions run 52695742443 passed 348 Android unit tests and 26 checker tests.
Older replay 52630949843 timed out waiting for encrypted input and targeted another revision.

Run python3 ci/ocr_batches.py LONG.mp4 SHORT.mp4 PRIVATE_DIRECTORY outside the checkout with Python 3.11+, Pillow and ffmpeg. Use the 42.725 s and 20.506 s videos in that order. Exclude duplicate long upload. Sampling v1 is a new selection, 84 + 41 images. Private state includes source and image digests. Never commit private state, media, customer fields or logs.
All batches 01 through 05 prepared and validated (25 each). Second pass reused five. Removing one frame rebuilt only batch 03 with identical hashes. Local cache may expire, regenerate from originals when absent.
Android replay pending for all five. Prior working counts 12 and 26 need independent verification. Next match timestamps against private annotations, then run latest Android code with encrypted inputs. Preserve order and carry scanner state across batch boundaries within a video. Record only aggregate counts, latency and source revision here. Do not mark OCR passed from preparation or synthetic tests.
