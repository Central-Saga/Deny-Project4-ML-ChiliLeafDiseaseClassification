"""Automated Dataset Split & Anti-Leakage verification suite (Issue #29 — 8 indicators).

Covers: ML-03.05, ML-03.06, ML-04.04, ML-04.06, ML-04.07, ML-04.08, ML-04.10, IMG-01.05.
Compatible with both `python -m unittest discover -s tests -p "test_*.py" -v` and `pytest -v`.
"""

from __future__ import annotations

import csv
import json
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
SPLITS_DIR = ROOT / "data" / "splits"
TEST_IMAGES_DIR = ROOT / "data" / "test_images"
LABELS_PATH = ROOT / "ml-contract" / "labels.txt"
MODEL_CARD_PATH = ROOT / "ml" / "model_card.json"
DATASET_CARD_PATH = ROOT / "ml" / "dataset_card.json"

sys.path.insert(0, str(ROOT))
from ml.prepare import (  # noqa: E402
    REQUIRED_COLUMNS,
    SHA256_RE,
    check_splits_and_digest,
    compute_test_digest,
    hamming_distance_hex,
    normalize_phash_hex,
)

INVALID_VALUES = {"", "nan", "none", "null", "n/a", "todo", "tbd"}


def _clone_fixture_splits(tmp_root: Path) -> tuple[Path, Path, Path]:
    splits_dst = tmp_root / "splits"
    splits_dst.mkdir(parents=True, exist_ok=True)
    for name in ("train", "val", "test"):
        shutil.copy2(SPLITS_DIR / f"{name}.csv", splits_dst / f"{name}.csv")
    mc_dst = tmp_root / "model_card.json"
    dc_dst = tmp_root / "dataset_card.json"
    shutil.copy2(MODEL_CARD_PATH, mc_dst)
    shutil.copy2(DATASET_CARD_PATH, dc_dst)
    return splits_dst, mc_dst, dc_dst


def _run_prepare_cli(
    splits_dir: Path,
    model_card: Path,
    dataset_card: Path,
    test_images_dir: Path | None = None,
) -> subprocess.CompletedProcess[str]:
    cmd = [
        sys.executable,
        "-m",
        "ml.prepare",
        "--check-split",
        "--splits-dir",
        str(splits_dir),
        "--labels",
        str(LABELS_PATH),
        "--model-card",
        str(model_card),
        "--dataset-card",
        str(dataset_card),
        "--phash-threshold",
        "8",
    ]
    if test_images_dir is not None:
        cmd.extend(["--test-images-dir", str(test_images_dir)])
    return subprocess.run(cmd, cwd=str(ROOT), capture_output=True, text=True, timeout=60)


class TestDataSplits(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.labels = [
            ln.strip()
            for ln in LABELS_PATH.read_text(encoding="utf-8").splitlines()
            if ln.strip()
        ]
        cls.splits: dict[str, list[dict[str, str]]] = {}
        for name in ("train", "val", "test"):
            with (SPLITS_DIR / f"{name}.csv").open("r", encoding="utf-8", newline="") as fh:
                cls.splits[name] = list(csv.DictReader(fh))

    def test_01_splits_exist_required_columns_valid_labels_and_no_invalid_samples(self) -> None:
        allowed = set(self.labels)
        for name in ("train", "val", "test"):
            path = SPLITS_DIR / f"{name}.csv"
            self.assertTrue(path.is_file(), f"Missing split CSV: {path}")
            raw = path.read_bytes()
            self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), f"UTF-8 BOM forbidden in {path}")
            self.assertNotIn(b"\r", raw, f"CRLF forbidden in {path}")

            with path.open("r", encoding="utf-8", newline="") as fh:
                reader = csv.DictReader(fh)
                for col in REQUIRED_COLUMNS:
                    self.assertIn(col, reader.fieldnames or [], f"Missing column {col} in {name}.csv")
                rows = list(reader)

            self.assertGreater(len(rows), 0)
            seen_ids: set[str] = set()
            seen_labels: set[str] = set()
            for idx, r in enumerate(rows, start=1):
                rid = r["id"].strip()
                lbl = r["label"].strip()
                sha = r["sha256"].strip()
                grp = r["group"].strip()
                ph = r["phash"].strip()

                self.assertIn(lbl, allowed, f"ML-03.05: out-of-contract label at {name}.csv:{idx}")
                seen_labels.add(lbl)
                self.assertNotIn(rid.lower(), INVALID_VALUES)
                self.assertNotIn(rid, seen_ids, f"ML-03.06: duplicate id {rid} in {name}.csv")
                seen_ids.add(rid)
                self.assertNotIn(grp.lower(), INVALID_VALUES, f"ML-04.04: empty group at {name}.csv:{idx}")
                self.assertRegex(sha, SHA256_RE, f"ML-03.06: invalid sha256 at {name}.csv:{idx}")
                self.assertEqual(len(normalize_phash_hex(ph)), 16)

            self.assertEqual(seen_labels, allowed, f"Split {name}.csv must cover all 4 contract classes")

        # Verify all 205 test split images open cleanly with Pillow and have > 0 dimensions
        test_rows = self.splits["test"]
        self.assertEqual(len(test_rows), 205)
        for r in test_rows:
            img_path = TEST_IMAGES_DIR / f"{r['id']}.jpg"
            self.assertTrue(img_path.is_file(), f"Missing test image: {img_path}")
            with Image.open(img_path) as im:
                w, h = im.size
                self.assertGreater(w, 0)
                self.assertGreater(h, 0)

    def test_02_zero_overlap_id_sha256_group_and_phash_near_duplicates_across_splits(self) -> None:
        for col in ("id", "sha256", "group"):
            for a, b in (("train", "val"), ("train", "test"), ("val", "test")):
                overlap = {r[col].strip() for r in self.splits[a]} & {r[col].strip() for r in self.splits[b]}
                self.assertEqual(overlap, set(), f"Cross-split {col} overlap between {a} and {b}: {overlap}")

        phash_threshold = 8
        min_hamming = 64
        exact_phash = 0
        near_dup_count = 0

        for a, b in (("train", "val"), ("train", "test"), ("val", "test")):
            hashes_a = [r["phash"].strip() for r in self.splits[a]]
            hashes_b = [r["phash"].strip() for r in self.splits[b]]
            for h1 in hashes_a:
                for h2 in hashes_b:
                    d = hamming_distance_hex(h1, h2)
                    if d < min_hamming:
                        min_hamming = d
                    if d == 0:
                        exact_phash += 1
                    if d <= phash_threshold:
                        near_dup_count += 1

        self.assertEqual(exact_phash, 0, "IMG-01.05: exact pHash overlap across splits must be 0")
        self.assertEqual(
            near_dup_count,
            0,
            f"ML-04.08/IMG-01.05: cross-split near-duplicate pHash pairs (<= {phash_threshold}) must be 0",
        )
        self.assertGreater(min_hamming, phash_threshold)

    def test_03_test_digest_matches_model_card_and_dataset_card_and_cli_detects_violations(self) -> None:
        # 1. Positive verification on actual repository splits via CLI
        proc = subprocess.run(
            [sys.executable, "-m", "ml.prepare", "--check-split"],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
            timeout=60,
        )
        self.assertEqual(proc.returncode, 0, f"CLI failed:\nSTDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}")
        self.assertIn("TEST_DIGEST_MATCH=True", proc.stdout)
        self.assertIn("MATCH=True", proc.stdout)

        expected_digest = compute_test_digest(SPLITS_DIR / "test.csv")
        mc = json.loads(MODEL_CARD_PATH.read_text(encoding="utf-8"))
        dc = json.loads(DATASET_CARD_PATH.read_text(encoding="utf-8"))
        self.assertEqual(expected_digest, mc["test_digest"])
        self.assertEqual(expected_digest, dc["test_digest"])

        # 2. Negative tests in isolated temp directory: CLI must reject all 5 violation types
        # (a) Out-of-contract label (ML-03.05)
        with tempfile.TemporaryDirectory() as tmp:
            sp, mc_p, dc_p = _clone_fixture_splits(Path(tmp))
            with (sp / "train.csv").open("r", encoding="utf-8", newline="") as fh:
                rows = list(csv.DictReader(fh))
            rows[0]["label"] = "Unknown_Disease_XYZ"
            with (sp / "train.csv").open("w", encoding="utf-8", newline="") as fh:
                w = csv.DictWriter(fh, fieldnames=REQUIRED_COLUMNS, lineterminator="\n")
                w.writeheader()
                w.writerows(rows)
            res = _run_prepare_cli(sp, mc_p, dc_p, TEST_IMAGES_DIR)
            self.assertNotEqual(res.returncode, 0, "Expected non-zero exit for out-of-contract label")
            self.assertIn("ML-03.05", res.stderr)

        # (b) Empty group column (ML-04.04)
        with tempfile.TemporaryDirectory() as tmp:
            sp, mc_p, dc_p = _clone_fixture_splits(Path(tmp))
            with (sp / "val.csv").open("r", encoding="utf-8", newline="") as fh:
                rows = list(csv.DictReader(fh))
            rows[0]["group"] = ""
            with (sp / "val.csv").open("w", encoding="utf-8", newline="") as fh:
                w = csv.DictWriter(fh, fieldnames=REQUIRED_COLUMNS, lineterminator="\n")
                w.writeheader()
                w.writerows(rows)
            res = _run_prepare_cli(sp, mc_p, dc_p, TEST_IMAGES_DIR)
            self.assertNotEqual(res.returncode, 0, "Expected non-zero exit for empty group")
            self.assertIn("ML-04.04", res.stderr)

        # (c) Cross-split SHA-256 & group leakage (ML-04.06 / ML-04.07)
        with tempfile.TemporaryDirectory() as tmp:
            sp, mc_p, dc_p = _clone_fixture_splits(Path(tmp))
            with (sp / "train.csv").open("r", encoding="utf-8", newline="") as fh:
                train_rows = list(csv.DictReader(fh))
            with (sp / "test.csv").open("r", encoding="utf-8", newline="") as fh:
                test_rows = list(csv.DictReader(fh))
            train_rows[0]["sha256"] = test_rows[0]["sha256"]
            train_rows[0]["group"] = test_rows[0]["group"]
            with (sp / "train.csv").open("w", encoding="utf-8", newline="") as fh:
                w = csv.DictWriter(fh, fieldnames=REQUIRED_COLUMNS, lineterminator="\n")
                w.writeheader()
                w.writerows(train_rows)
            res = _run_prepare_cli(sp, mc_p, dc_p, TEST_IMAGES_DIR)
            self.assertNotEqual(res.returncode, 0, "Expected non-zero exit for cross-split sha256/group leakage")
            self.assertIn("ML-04.06", res.stderr)
            self.assertIn("ML-04.07", res.stderr)

        # (d) Cross-split burst/near-duplicate pHash with Hamming <= 8 (ML-04.08 / IMG-01.05)
        with tempfile.TemporaryDirectory() as tmp:
            sp, mc_p, dc_p = _clone_fixture_splits(Path(tmp))
            with (sp / "train.csv").open("r", encoding="utf-8", newline="") as fh:
                train_rows = list(csv.DictReader(fh))
            with (sp / "test.csv").open("r", encoding="utf-8", newline="") as fh:
                test_rows = list(csv.DictReader(fh))
            # Flip 2 bits on test_rows[0]['phash'] -> Hamming distance = 2 (<= 8)
            near_int = int(normalize_phash_hex(test_rows[0]["phash"]), 16) ^ 0x0003
            near_hex = f"{near_int:016x}"
            train_rows[0]["phash"] = f"{near_hex[0:4]}-{near_hex[4:8]}-{near_hex[8:12]}-{near_hex[12:16]}"
            with (sp / "train.csv").open("w", encoding="utf-8", newline="") as fh:
                w = csv.DictWriter(fh, fieldnames=REQUIRED_COLUMNS, lineterminator="\n")
                w.writeheader()
                w.writerows(train_rows)
            res = _run_prepare_cli(sp, mc_p, dc_p, TEST_IMAGES_DIR)
            self.assertNotEqual(res.returncode, 0, "Expected non-zero exit for near-duplicate pHash <= 8")
            self.assertIn("ML-04.08", res.stderr)

        # (e) Tampered test_digest in model_card.json (ML-04.10)
        with tempfile.TemporaryDirectory() as tmp:
            sp, mc_p, dc_p = _clone_fixture_splits(Path(tmp))
            tampered = json.loads(mc_p.read_text(encoding="utf-8"))
            tampered["test_digest"] = "0" * 64
            mc_p.write_text(json.dumps(tampered, indent=2), encoding="utf-8")
            res = _run_prepare_cli(sp, mc_p, dc_p, TEST_IMAGES_DIR)
            self.assertNotEqual(res.returncode, 0, "Expected non-zero exit for tampered test_digest")
            self.assertIn("ML-04.10", res.stderr)


if __name__ == "__main__":
    unittest.main()
