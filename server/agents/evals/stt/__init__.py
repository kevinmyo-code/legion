"""Speech-to-text accuracy and speed on a fixed, made-up test set (`manage.py stt_eval`).

- `phrases.json`: 22 invented lines (ids `p00` to `p21`), the words of the clips the 2026-11-20
  streaming measurement made with a stock voice. No real names: the repo is public.
- `score.py`: one transcript against its line, with number formatting forgiven.
- `feed.py`: a clip fed to a streaming session the way the phone sends it.

The clips themselves are not in the repo; the command takes their folder.
"""
