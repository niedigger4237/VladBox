#!/usr/bin/env python3
"""Self-tests for strict and collecting architecture audit execution."""
import contextlib
import io
import unittest

from architecture_check_runner import ArchitectureCheckRunner


def good():
    return None


def bad():
    raise SystemExit("contract mismatch")


def broken():
    raise ValueError("unexpected failure")


class ArchitectureCheckRunnerTest(unittest.TestCase):
    def test_strict_preserves_failure(self):
        runner = ArchitectureCheckRunner()
        with self.assertRaisesRegex(SystemExit, "contract mismatch"):
            runner.check(bad)
        self.assertEqual(runner.results, [])

    def test_collect_runs_following_checks_and_fails(self):
        runner = ArchitectureCheckRunner(collect=True)
        with contextlib.redirect_stdout(io.StringIO()) as stdout, contextlib.redirect_stderr(io.StringIO()):
            runner.check(bad)
            runner.check(good)
            runner.check(broken)
            with self.assertRaises(SystemExit) as failure:
                runner.finish()
        self.assertEqual(failure.exception.code, 1)
        self.assertEqual([item[1] for item in runner.results], ["FAIL", "PASS", "ERROR"])
        self.assertIn("TOTAL 3 PASS 1 FAIL/ERROR 2", stdout.getvalue())

    def test_collect_success(self):
        runner = ArchitectureCheckRunner(collect=True)
        runner.check(good)
        with contextlib.redirect_stdout(io.StringIO()):
            runner.finish()
        self.assertEqual(runner.results, [("good", "PASS", "")])

    def test_successful_system_exit_not_swallowed(self):
        runner = ArchitectureCheckRunner(collect=True)
        with self.assertRaises(SystemExit):
            runner.check(lambda: (_ for _ in ()).throw(SystemExit(0)))


if __name__ == "__main__":
    unittest.main()
