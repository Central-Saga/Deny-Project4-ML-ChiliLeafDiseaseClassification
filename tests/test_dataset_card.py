"""Automated verification suite for `ml/dataset_card.json` (Issue #28 — 10 audit indicators).

Compatible with both `python -m unittest discover -s tests -p "test_*.py" -v` and `pytest -v`.
"""

from __future__ import annotations

import csv
import hashlib
import json
import math
import re
import subprocess
import unittest
from pathlib import Path
from typing import Any

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
DATASET_CARD_PATH = ROOT / "ml" / "dataset_card.json"
MODEL_CARD_PATH = ROOT / "ml" / "model_card.json"
CONTRACT_DIR = ROOT / "ml-contract"
LABELS_PATH = CONTRACT_DIR / "labels.txt"
GOLDEN_IMAGES_DIR = CONTRACT_DIR / "golden" / "images"
SPLITS_DIR = ROOT / "data" / "splits"
SPLIT_SUMMARY_PATH = SPLITS_DIR / "split_summary.json"
TEST_IMAGES_DIR = ROOT / "data" / "test_images"

EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[a-z]{2,}")
PHONE_ID_RE = re.compile(r"(?:\+62|08)[0-9]{8,}")
NIK_RE = re.compile(r"\b\d{16}\b")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
PLACEHOLDER_STRINGS = {"todo", "tbd", "<isi>", "n/a", "fixme", "xxx", "placeholder", "none", "null"}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def find_invalid_or_pii_values(obj: Any, path: str = "root") -> list[str]:
    issues: list[str] = []
    if obj is None:
        issues.append(f"{path}: null value")
    elif isinstance(obj, bool):
        return issues
    elif isinstance(obj, (int, float)):
        if not math.isfinite(float(obj)):
            issues.append(f"{path}: non-finite number {obj!r}")
    elif isinstance(obj, str):
        stripped = obj.strip()
        if not stripped:
            issues.append(f"{path}: empty string")
        else:
            low = stripped.lower()
            if low in PLACEHOLDER_STRINGS or "<isi>" in low or re.search(r"\b(todo|tbd|fixme)\b", low):
                issues.append(f"{path}: placeholder {obj!r}")
            if EMAIL_RE.search(stripped):
                issues.append(f"{path}: email PII in {obj!r}")
            if PHONE_ID_RE.search(stripped):
                issues.append(f"{path}: Indonesian phone PII in {obj!r}")
            if NIK_RE.search(stripped):
                issues.append(f"{path}: 16-digit NIK PII in {obj!r}")
    elif isinstance(obj, list):
        if len(obj) == 0:
            issues.append(f"{path}: empty list")
        for idx, item in enumerate(obj):
            issues.extend(find_invalid_or_pii_values(item, f"{path}[{idx}]"))
    elif isinstance(obj, dict):
        if len(obj) == 0:
            issues.append(f"{path}: empty dict")
        for key, val in obj.items():
            if not isinstance(key, str) or not key.strip():
                issues.append(f"{path}: empty dict key")
            issues.extend(find_invalid_or_pii_values(val, f"{path}.{key}"))
    else:
        issues.append(f"{path}: unsupported type {type(obj).__name__}")
    return issues


class TestDatasetCard(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.raw_bytes = DATASET_CARD_PATH.read_bytes()
        cls.card = json.loads(cls.raw_bytes.decode("utf-8"))
        cls.model_card = json.loads(MODEL_CARD_PATH.read_text(encoding="utf-8"))
        cls.split_summary = json.loads(SPLIT_SUMMARY_PATH.read_text(encoding="utf-8"))
        cls.labels = [
            ln.strip()
            for ln in LABELS_PATH.read_text(encoding="utf-8").splitlines()
            if ln.strip()
        ]

    def test_01_dataset_card_exists_utf8_no_bom_valid_json_and_no_placeholders_or_pii(self) -> None:
        self.assertTrue(DATASET_CARD_PATH.is_file(), f"Missing {DATASET_CARD_PATH}")
        self.assertGreater(DATASET_CARD_PATH.stat().st_size, 0)
        self.assertFalse(self.raw_bytes.startswith(b"\xef\xbb\xbf"), "UTF-8 BOM is forbidden")
        self.assertNotIn(b"\r", self.raw_bytes, "CRLF line endings are forbidden (must use LF)")

        proc = subprocess.run(
            ["git", "check-ignore", "ml/dataset_card.json"],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
        )
        self.assertNotEqual(proc.returncode, 0, "ml/dataset_card.json must not be gitignored")

        strict_parsed = json.loads(
            self.raw_bytes.decode("utf-8"),
            parse_constant=lambda c: (_ for _ in ()).throw(ValueError(f"Invalid JSON constant: {c}")),
        )
        self.assertIsInstance(strict_parsed, dict)

        issues = find_invalid_or_pii_values(self.card)
        self.assertEqual(issues, [], f"Invalid, empty, placeholder, or PII values found: {issues}")

    def test_02_dataset_card_covers_all_10_audit_indicators(self) -> None:
        c = self.card

        # 1-3. ML-02.01 (traceable named sources), ML-02.02 (usage rights/license), ML-02.03 (version/digest)
        self.assertGreaterEqual(len(c["sources"]), 2)
        for src in c["sources"]:
            for field in (
                "source_id",
                "name",
                "origin",
                "traceable_reference",
                "version",
                "component_digest_sha256",
                "license",
                "usage_rights",
            ):
                self.assertIn(field, src, f"Missing '{field}' in source {src.get('source_id')}")
            self.assertRegex(src["component_digest_sha256"], SHA256_RE)
            ur = src["usage_rights"]
            for uk in ("license", "permitted_use", "redistribution_policy", "privacy_compliance"):
                self.assertIn(uk, ur)

        self.assertIn("licensing", c)
        self.assertIn("source_versions_and_digests", c)

        # 4. ML-02.05: lawful acquisition / snapshot & reproduction procedure
        csp = c["collection_and_snapshot_procedure"]
        self.assertGreaterEqual(len(csp["lawful_acquisition_steps"]), 3)
        self.assertTrue(csp["controlled_offline_snapshot"]["enabled"])
        self.assertIn("eval_only_command", c["reproduction_procedure"])

        # 5. ML-02.07: storage location, owner (non-PII), retention period & disposal policy
        sor = c["storage_ownership_retention"]
        for field in (
            "storage_location",
            "owner",
            "retention_period",
            "deletion_and_disposal_policy",
            "access_control",
        ):
            self.assertIn(field, sor)

        # 6. ML-03.01: labeling guidelines with positive, contrastive, and ambiguous examples for all 4 classes
        guidelines = c["labeling_guidelines"]
        self.assertEqual(len(guidelines), len(self.labels))
        self.assertEqual([g["name"] for g in guidelines], self.labels)
        for idx, g in enumerate(guidelines):
            self.assertEqual(g["id"], idx)
            self.assertGreaterEqual(len(g["positive_examples"]), 2)
            self.assertGreaterEqual(len(g["negative_or_contrastive_examples"]), 2)
            self.assertGreaterEqual(len(g["ambiguous_cases"]), 2)

        # 7. ML-03.02: label conflict flagging, adjudication, and resolution before final split
        lcr = c["label_conflict_resolution"]
        self.assertTrue(lcr["resolved_before_final_split"])
        self.assertEqual(lcr["unresolved_conflicts_count"], 0)
        for field in (
            "conflict_detection_method",
            "flagging_criteria",
            "adjudication_protocol",
            "deduplication_policy",
            "cross_split_overlap_verification",
        ):
            self.assertIn(field, lcr)

        # 8. IMG-01.01: single object/photo definition and multi-object rules
        iod = c["image_object_definition"]
        self.assertIn("single_object_definition", iod)
        self.assertIn("unit_of_observation", iod)
        mor = iod["multi_object_rules"]
        for mk in (
            "multiple_leaves_in_frame",
            "multiple_diseases_on_single_leaf",
            "overlapping_background_or_soil",
            "crop_or_retake_policy",
        ):
            self.assertIn(mk, mor)

        # 9. IMG-01.02: subject/object/group/session-based split strategy & zero leakage
        ss = c["splitting_strategy"]
        self.assertEqual(ss["grouping_key"], "group")
        self.assertEqual(ss["stratified_by"], "label")
        self.assertEqual(ss["overlap_counts"], {"id": 0, "sha256": 0, "group": 0})
        self.assertTrue(c["leakage_prevention"]["burst_and_session_grouping"])

        # 10. IMG-01.03: public asset safety, zero faces/PII, EXIF/GPS stripped & license basis
        pas = c["public_asset_safety_and_consent"]
        self.assertFalse(pas["contains_personal_data"])
        self.assertFalse(pas["contains_human_faces"])
        self.assertTrue(pas["exif_and_gps_stripped"])
        self.assertEqual(pas["verified_exif_clean_images"]["exif_dirty_images"], 0)
        self.assertIn("permission_or_license_basis", pas)

    def test_03_dataset_card_cross_file_consistency_with_splits_model_card_and_exif_cleanliness(
        self,
    ) -> None:
        c = self.card
        mc = self.model_card

        # Parity with ml/model_card.json and ml-contract/labels.txt
        self.assertEqual(c["dataset_version"], mc["data_summary"]["dataset_version"])
        self.assertEqual(c["test_digest"], mc["test_digest"])
        self.assertEqual([item["name"] for item in c["labels"]], self.labels)
        self.assertEqual(c["summary"]["classes"], self.labels)

        # Parity with data/splits/{train,val,test}.csv and split_summary.json + 0 cross-split overlap
        splits_rows: dict[str, list[dict[str, str]]] = {}
        for name in ("train", "val", "test"):
            csv_path = SPLITS_DIR / f"{name}.csv"
            with csv_path.open("r", encoding="utf-8", newline="") as fh:
                rows = list(csv.DictReader(fh))
            splits_rows[name] = rows
            self.assertEqual(c["splitting_strategy"]["split_counts"][name], len(rows))
            self.assertEqual(
                c["splitting_strategy"]["split_counts"][name],
                self.split_summary["splits"][name]["num_samples"],
            )
            self.assertEqual(c["splitting_strategy"]["split_files_sha256"][name], sha256_file(csv_path))
            self.assertEqual(c["source_versions_and_digests"][f"{name}_csv_sha256"], sha256_file(csv_path))

            actual_cls_counts = {
                lbl: sum(1 for r in rows if r["label"] == lbl) for lbl in self.labels
            }
            self.assertEqual(c["splitting_strategy"]["class_distribution"][name], actual_cls_counts)

        self.assertEqual(
            c["source_versions_and_digests"]["split_summary_sha256"],
            sha256_file(SPLIT_SUMMARY_PATH),
        )

        for col in ("id", "sha256", "group"):
            for a, b in (("train", "val"), ("train", "test"), ("val", "test")):
                overlap = {r[col] for r in splits_rows[a]} & {r[col] for r in splits_rows[b]}
                self.assertEqual(overlap, set(), f"Cross-split {col} overlap between {a} and {b}")

        expected_test_digest = hashlib.sha256(
            "\n".join(sorted(str(r["id"]).strip() for r in splits_rows["test"])).encode("utf-8")
        ).hexdigest()
        self.assertEqual(c["test_digest"], expected_test_digest)
        self.assertEqual(c["splitting_strategy"]["test_digest"], expected_test_digest)

        # Live EXIF cleanliness check across all packaged golden & test images
        golden_imgs = sorted(GOLDEN_IMAGES_DIR.glob("*.jpg"))
        test_imgs = sorted(TEST_IMAGES_DIR.glob("*.jpg"))
        self.assertEqual(len(golden_imgs), 20)
        self.assertEqual(len(test_imgs), 205)

        dirty_exif: list[str] = []
        for p in golden_imgs + test_imgs:
            with Image.open(p) as im:
                exif = im.getexif()
                if exif and len(exif) > 0:
                    dirty_exif.append(p.name)

        self.assertEqual(dirty_exif, [], f"Found EXIF metadata in packaged images: {dirty_exif[:5]}")
        self.assertEqual(
            c["public_asset_safety_and_consent"]["verified_exif_clean_images"]["total_clean_images"],
            len(golden_imgs) + len(test_imgs),
        )


if __name__ == "__main__":
    unittest.main()
