"""Run architecture checks without weakening their failure conditions."""
import traceback
import difflib
import os


class ArchitectureCheckRunner:
    def __init__(self, collect=False):
        self.collect = collect
        self.results = []

    def check(self, function, *args):
        if not self.collect:
            return function(*args)
        try:
            function(*args)
        except SystemExit as exc:
            if exc.code is None or exc.code == 0:
                # A successful exit is not a normal check result; stop rather
                # than incorrectly claiming that the rest of the check ran.
                raise
            self.results.append((function.__name__, "FAIL", str(exc.code)))
        except Exception as exc:
            self.results.append((function.__name__, "ERROR", repr(exc)))
            traceback.print_exc()
        else:
            self.results.append((function.__name__, "PASS", ""))

    def finish(self):
        if not self.collect:
            return
        failed = [result for result in self.results if result[1] != "PASS"]
        print("\nARCHITECTURE CHECK SUMMARY")
        for name, status, detail in self.results:
            print(f"{status} {name}" + (f": {detail}" if detail else ""))
        print(f"TOTAL {len(self.results)} PASS {len(self.results) - len(failed)} FAIL/ERROR {len(failed)}")
        if failed:
            raise SystemExit(1)

def source_matches(actual, expected, path):
    """Equality is unchanged; opt-in diagnostics make exact fences actionable."""
    if actual == expected:
        return True
    if os.environ.get("HUB_AUDIT_DIFF") == "1":
        print("SOURCE_DIFF", path)
        if actual is None or expected is None:
            print("Missing source or expected content")
        else:
            lines = difflib.unified_diff(expected.splitlines(keepends=True),
                                         actual.splitlines(keepends=True),
                                         fromfile="expected", tofile="actual", n=3)
            for index, line in enumerate(lines):
                if index >= 120:
                    print("... diff truncated after 120 lines ...")
                    break
                print(line.rstrip("\n"))
            if actual.splitlines() == expected.splitlines():
                print("Line ending or final newline differs")
        print("END_SOURCE_DIFF", path)
    return False
