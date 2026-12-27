# Music Test

A separate, throwaway app that answers one question: does [`ytmusicapi`](https://github.com/sigma67/ytmusicapi) work on Android, inside Python embedded with Chaquopy? It only reads, and shows how long each step takes.

- It has its own application id, so it can't touch Notes Chat or its notes.
- The sign-in file is read into memory, never stored, shown or logged.
- Build it with `gradle :app:assembleRelease` in this folder. That needs Python 3.12 on the computer.
- `python3 test_spike.py` checks the Python part on a computer. It searches YouTube Music without a sign-in.
