# S25A — Diagnostic log presentation

S24A and S24B passed all five Core CI jobs each ([S24A](https://github.com/niedigger4237/NieFigger-Core/actions/runs/52302531596), [S24B](https://github.com/niedigger4237/NieFigger-Core/actions/runs/52303979798)). These were independent local lifecycle tests, not a combined network path. The user's S23C OnePlus 13 screenshots confirmed the read-only diagnostic UI, but showed raw ANSI styling tokens in the ordinary log viewer.

Strip bounded SGR styling before the existing redactor and its multiline state tracking. Also recognize the legacy ESC-less color tokens only with the exact core severity/time prefix; unrelated plain bracket text is preserved. The existing redaction rules, source and severity filters, original on-disk native log, routing, protocol implementations and Core pin are unchanged. UI and shared/exported redacted log text both lose ANSI display styling (not diagnostic message content). No raw log is returned.

Regression cases cover ESC, C1, legacy display tokens, literal bracket text, styled credential markers, and styled multiline private-key markers. Run the existing signed ARM64 Preview and JVM suite. Phone recheck is optional for the visual fix; no new sessions or routes are implemented.

CI pending.
