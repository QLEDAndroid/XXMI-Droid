# Token-Saver Rules (Mandatory for All Sessions)

1. **Read Index First**: At the start of every new session, read ONLY `docs/CONTEXT_MAP.md` and `docs/SESSION_STATE.md` before opening any source files. Do not scan the whole repository.
2. **Never Read Raw Binaries or Full Logs**: Never open `.xxmivk`, `.dds`, `.buf`, `.ib`, `.apk`, `.so`, or multi-megabyte log files. Always inspect logs via bounded slices (`head -n 120`, `tail -n 200`, or targeted `grep -iE`).
3. **One-Shot Diagnostic Bundles**: Use `scripts/pack_low_token_diag.ps1` to bundle `meta.txt`, filtered `summary.txt`, head/tail log slices, and 2–3 screenshots (< 5–10 MB total) instead of pasting full `logcat` dumps into chat.
4. **Offload Heavy Builds to CI**: Never compile Android NDK / LLVM / Gradle toolchains locally on a low-RAM Windows laptop. Edit source, run `python3 -m unittest discover -s tests -v`, commit, push, and download built artifacts via `gh run download`.
5. **Update `docs/SESSION_STATE.md` on Exit**: Before ending a work session, update `docs/SESSION_STATE.md` in <= 25 lines so the next session resumes with zero context waste.
