"""
Unit test: search.is_test_path and risk.in_scope apply the same test-path rule.

Runs every case in eval/test_path_cases.json (skip = test code, keep = ordinary source) through
both functions. is_test_path must say "test code" exactly for the skip cases, and in_scope must
leave out exactly the same files, so retrieval and scoring never disagree about what is a test.

Run:  python tests/test_test_paths.py        (or: python -m unittest tests.test_test_paths)
"""
import json
import os
import sys
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)

import risk  # noqa: E402
from search import is_test_path  # noqa: E402

with open(os.path.join(ROOT, "eval", "test_path_cases.json"), encoding="utf-8") as _f:
    CASES = json.load(_f)["cases"]


class TestPathRule(unittest.TestCase):
    def test_case_file_is_the_expected_size(self):
        self.assertEqual(28, len(CASES))
        self.assertEqual({"skip", "keep"}, {c["expected"] for c in CASES})

    def test_is_test_path_matches_every_case(self):
        for c in CASES:
            with self.subTest(path=c["path"], why=c["why"]):
                self.assertEqual(c["expected"] == "skip", is_test_path(c["path"]))

    def test_in_scope_matches_every_case(self):
        for c in CASES:
            with self.subTest(path=c["path"], why=c["why"]):
                self.assertEqual(c["expected"] == "keep", risk.in_scope(c["path"]))

    def test_both_functions_agree(self):
        for c in CASES:
            with self.subTest(path=c["path"]):
                self.assertNotEqual(is_test_path(c["path"]), risk.in_scope(c["path"]))

    def test_conftest_is_test_code(self):
        self.assertTrue(is_test_path("doc/en/example/nonpython/conftest.py"))

    def test_non_test_scoring_exclusions_are_not_test_code(self):
        # docs, vendored code and build output are out of scoring scope but are not tests
        for path in ("doc/en/conf.py", "docs/index.py", "vendor/lib.py", "build/gen.py"):
            with self.subTest(path=path):
                self.assertFalse(is_test_path(path))
                self.assertFalse(risk.in_scope(path))


if __name__ == "__main__":
    unittest.main()
