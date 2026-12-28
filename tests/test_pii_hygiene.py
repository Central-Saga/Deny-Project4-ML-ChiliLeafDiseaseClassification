"""Regression tests for PII hygiene in tracked datasets, results, fixtures, and contracts (ML-02.08)."""

from __future__ import annotations

import csv
import pathlib
import re
import subprocess
import unittest


REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
PREDICTION_ERRORS_CSV = REPO_ROOT / "ml" / "results" / "prediction_errors.csv"
LABELS_TXT = REPO_ROOT / "ml-contract" / "labels.txt"

PHONE_RE = re.compile(r"(?<![0-9])(\+62|08)[0-9]{8,13}(?![0-9])")
EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
NIK_16_RE = re.compile(r"(?<![0-9])[0-9]{16}(?![0-9])")
SHA256_HEX_RE = re.compile(r"\b[0-9a-fA-F]{64}\b")

SCANNED_PREFIXES = (
    "ml/",
    "data/",
    "ml-contract/",
    "reports/",
    "src/",
    "tests/",
    "android-app/app/src/",
)
BINARY_EXTENSIONS = {
    ".apk",
    ".gif",
    ".h5",
    ".ico",
    ".jar",
    ".jpeg",
    ".jpg",
    ".keras",
    ".keystore",
    ".pdf",
    ".png",
    ".tflite",
    ".webp",
    ".zip",
}


def _mask(token: str) -> str:
    if len(token) <= 6:
        return "***"
    return f"{token[:3]}***{token[-2:]}"


def _scan_text_for_pii(rel_path: str, text: str) -> list[str]:
    findings: list[str] = []
    for line_no, line in enumerate(text.splitlines(), start=1):
        cleaned = SHA256_HEX_RE.sub("SHA256", line)
        for match in PHONE_RE.finditer(cleaned):
            findings.append(f"{rel_path}:{line_no} [phone] {_mask(match.group(0))}")
        for match in EMAIL_RE.finditer(cleaned):
            findings.append(f"{rel_path}:{line_no} [email] {_mask(match.group(0))}")
        for match in NIK_16_RE.finditer(cleaned):
            findings.append(f"{rel_path}:{line_no} [nik] {_mask(match.group(0))}")
    return findings


class TestPiiHygiene(unittest.TestCase):
    """Ensure tracked datasets, fixtures, reports, and code contain zero PII matches (ML-02.08)."""

    def test_01_prediction_errors_csv_has_zero_pii_and_valid_schema(self) -> None:
        raw = PREDICTION_ERRORS_CSV.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), "prediction_errors.csv must not have UTF-8 BOM")
        self.assertNotIn(b"\r\n", raw, "prediction_errors.csv must use LF line endings")

        text = raw.decode("utf-8")
        findings = _scan_text_for_pii("ml/results/prediction_errors.csv", text)
        self.assertEqual(findings, [], f"PII-like matches found in prediction_errors.csv: {findings}")

        labels = {
            line.strip()
            for line in LABELS_TXT.read_text(encoding="utf-8").splitlines()
            if line.strip()
        }
        rows = list(csv.DictReader(text.splitlines()))
        self.assertEqual(
            list(rows[0].keys()) if rows else [],
            ["filename", "actual", "predicted", "confidence"],
        )
        self.assertGreaterEqual(len(rows), 1)
        for row in rows:
            self.assertTrue(row["filename"].lower().endswith(".jpg"))
            self.assertIn(row["actual"], labels)
            self.assertIn(row["predicted"], labels)
            self.assertNotEqual(row["actual"], row["predicted"])
            confidence = float(row["confidence"])
            self.assertGreaterEqual(confidence, 0.0)
            self.assertLessEqual(confidence, 1.0)
            decimal_part = row["confidence"].split(".")[1] if "." in row["confidence"] else ""
            self.assertLessEqual(len(decimal_part), 6, f"Confidence should be rounded <= 6 decimals: {row}")

    def test_02_tracked_datasets_fixtures_and_reports_have_zero_pii(self) -> None:
        tracked = subprocess.check_output(
            ["git", "ls-files"],
            cwd=REPO_ROOT,
            text=True,
        ).splitlines()

        findings: list[str] = []
        for rel in tracked:
            if not rel.startswith(SCANNED_PREFIXES):
                continue
            path = REPO_ROOT / rel
            if not path.is_file() or path.suffix.lower() in BINARY_EXTENSIONS:
                continue
            text = path.read_text(encoding="utf-8", errors="replace")
            findings.extend(_scan_text_for_pii(rel, text))

        self.assertEqual(findings, [], f"PII-like matches found in tracked files: {findings}")


if __name__ == "__main__":
    unittest.main()
