"""Regression tests for README sections (AND-18.01), ML entrypoints, and pinned requirements (ML-10.09)."""

from __future__ import annotations

import ast
import pathlib
import re
import subprocess
import sys
import unittest


REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
README_PATH = REPO_ROOT / "README.md"
REQUIREMENTS_PATH = REPO_ROOT / "requirements.txt"
REQUIRED_README_SECTIONS = ("Prasyarat", "Build", "Test", "Demo", "Lisensi")
ML_ENTRYPOINTS = ("prepare", "train", "evaluate", "export")
EXACT_PIN_RE = re.compile(r"^[A-Za-z0-9_.\-]+(\[[A-Za-z0-9_,.\-]+\])?==[A-Za-z0-9_.\-+]+$")


class TestReadmeAndEntrypoints(unittest.TestCase):
    """Verify Issue #41 indicators AND-18.01 and ML-10.09."""

    def test_01_readme_contains_required_sections(self) -> None:
        self.assertTrue(README_PATH.is_file(), f"Missing README.md at {README_PATH}")
        text = README_PATH.read_text(encoding="utf-8")
        lines = text.splitlines()

        heading_indices: dict[str, int] = {}
        for idx, line in enumerate(lines):
            match = re.match(r"^#{1,3}\s+(.+?)\s*$", line)
            if match:
                heading_indices[match.group(1).strip().lower()] = idx

        for section in REQUIRED_README_SECTIONS:
            key = section.lower()
            self.assertIn(
                key,
                heading_indices,
                f"README.md missing required heading '## {section}'",
            )
            start = heading_indices[key] + 1
            body_lines: list[str] = []
            for next_line in lines[start:]:
                if re.match(r"^#{1,2}\s+", next_line):
                    break
                if next_line.strip():
                    body_lines.append(next_line.strip())
            self.assertGreater(
                len(body_lines),
                0,
                f"README.md section '## {section}' must have non-empty content",
            )

    def test_02_all_four_ml_entrypoints_exist_and_support_help(self) -> None:
        for name in ML_ENTRYPOINTS:
            script_path = REPO_ROOT / "ml" / f"{name}.py"
            self.assertTrue(script_path.is_file(), f"Missing ML entrypoint: {script_path}")

            source = script_path.read_text(encoding="utf-8")
            tree = ast.parse(source, filename=str(script_path))
            self.assertGreater(len(tree.body), 2, f"{script_path} must not be an empty stub")
            self.assertIn("argparse", source, f"{script_path} must use argparse CLI")
            self.assertIn('if __name__ == "__main__":', source, f"{script_path} missing __main__ guard")

            proc = subprocess.run(
                [sys.executable, "-m", f"ml.{name}", "--help"],
                cwd=REPO_ROOT,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(
                proc.returncode,
                0,
                f"python -m ml.{name} --help failed (rc={proc.returncode}): {proc.stderr}",
            )
            self.assertIn("usage:", proc.stdout.lower())

    def test_03_ml_train_dry_run_and_export_verify_only_succeed(self) -> None:
        train_proc = subprocess.run(
            [sys.executable, "-m", "ml.train", "--dry-run", "--seed", "42"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(
            train_proc.returncode,
            0,
            f"python -m ml.train --dry-run failed: {train_proc.stderr}",
        )
        self.assertIn('"mode": "dry_run"', train_proc.stdout)

        export_proc = subprocess.run(
            [sys.executable, "-m", "ml.export", "--verify-only"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(
            export_proc.returncode,
            0,
            f"python -m ml.export --verify-only failed: {export_proc.stderr}",
        )
        self.assertIn('"model_sha256_match": true', export_proc.stdout)

    def test_04_requirements_txt_is_strictly_pinned(self) -> None:
        self.assertTrue(REQUIREMENTS_PATH.is_file(), f"Missing requirements.txt at {REQUIREMENTS_PATH}")
        lines = [
            line.strip()
            for line in REQUIREMENTS_PATH.read_text(encoding="utf-8").splitlines()
            if line.strip() and not line.strip().startswith("#") and not line.strip().startswith("-")
        ]
        self.assertGreaterEqual(len(lines), 1, "requirements.txt must list at least 1 pinned package")
        unpinned = [line for line in lines if not EXACT_PIN_RE.match(line)]
        self.assertEqual(
            unpinned,
            [],
            f"All requirements.txt entries must use exact '==' pins, found: {unpinned}",
        )


if __name__ == "__main__":
    unittest.main()
