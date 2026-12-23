"""Automated verification suite for `ml/model_card.json` (Issue #27 — 18 audit indicators).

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

import numpy as np
from ai_edge_litert.interpreter import Interpreter

ROOT = Path(__file__).resolve().parent.parent
MODEL_CARD_PATH = ROOT / "ml" / "model_card.json"
CONTRACT_DIR = ROOT / "ml-contract"
MANIFEST_PATH = CONTRACT_DIR / "model_manifest.json"
NORM_PATH = CONTRACT_DIR / "normalization.json"
LABELS_PATH = CONTRACT_DIR / "labels.txt"
EVAL_REPORT_PATH = ROOT / "reports" / "evaluation_report.json"
SPLITS_DIR = ROOT / "data" / "splits"
SPLIT_SUMMARY_PATH = SPLITS_DIR / "split_summary.json"
TEST_SPLIT_CSV = SPLITS_DIR / "test.csv"

EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[a-z]{2,}")
PHONE_ID_RE = re.compile(r"(?:\+62|08)[0-9]{8,}")
NIK_RE = re.compile(r"\b\d{16}\b")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
COMMIT_SHA_RE = re.compile(r"^[0-9a-f]{40}$")
PLACEHOLDER_STRINGS = {"todo", "tbd", "<isi>", "n/a", "fixme", "xxx", "placeholder", "none", "null"}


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
            if low in PLACEHOLDER_STRINGS or "<isi>" in low:
                issues.append(f"{path}: placeholder {obj!r}")
            if re.search(r"\b(todo|tbd|fixme)\b", low):
                issues.append(f"{path}: placeholder token in {obj!r}")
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


class TestModelCard(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.raw_bytes = MODEL_CARD_PATH.read_bytes()
        cls.card = json.loads(cls.raw_bytes.decode("utf-8"))
        cls.manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
        cls.norm = json.loads(NORM_PATH.read_text(encoding="utf-8"))
        cls.eval_report = json.loads(EVAL_REPORT_PATH.read_text(encoding="utf-8"))
        cls.split_summary = json.loads(SPLIT_SUMMARY_PATH.read_text(encoding="utf-8"))
        cls.labels = [
            ln.strip()
            for ln in LABELS_PATH.read_text(encoding="utf-8").splitlines()
            if ln.strip()
        ]

    def test_01_model_card_exists_utf8_no_bom_valid_json_and_no_placeholders_or_pii(self) -> None:
        self.assertTrue(MODEL_CARD_PATH.is_file(), f"Missing {MODEL_CARD_PATH}")
        self.assertGreater(MODEL_CARD_PATH.stat().st_size, 0)
        self.assertFalse(self.raw_bytes.startswith(b"\xef\xbb\xbf"), "UTF-8 BOM is forbidden")
        self.assertNotIn(b"\r", self.raw_bytes, "CRLF line endings are forbidden (must use LF)")

        # Verify file is not ignored by .gitignore
        proc = subprocess.run(
            ["git", "check-ignore", "ml/model_card.json"],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
        )
        self.assertNotEqual(proc.returncode, 0, "ml/model_card.json must not be gitignored")

        # Strict JSON parse rejecting NaN/Infinity constants
        strict_parsed = json.loads(
            self.raw_bytes.decode("utf-8"),
            parse_constant=lambda c: (_ for _ in ()).throw(ValueError(f"Invalid JSON constant: {c}")),
        )
        self.assertIsInstance(strict_parsed, dict)

        issues = find_invalid_or_pii_values(self.card)
        self.assertEqual(issues, [], f"Invalid, empty, placeholder, or PII values found: {issues}")

    def test_02_model_card_covers_all_18_audit_indicators(self) -> None:
        c = self.card

        # 1. ML-01.01: Intended use (users, decisions, input, output)
        iu = c["intended_use"]
        for field in (
            "users",
            "target_users",
            "decision",
            "supported_decisions",
            "input",
            "input_specification",
            "output",
            "output_specification",
            "deployment_context",
        ):
            self.assertIn(field, iu)

        # 2. ML-01.02: All class IDs (0..3) and definitions explicit
        self.assertEqual(len(c["labels"]), 4)
        self.assertEqual(c["labels"], c["label_taxonomy"])
        for idx, item in enumerate(c["labels"]):
            self.assertEqual(item["id"], idx)
            self.assertIn("name", item)
            self.assertIn("definition", item)
            self.assertGreaterEqual(len(item["visual_indicators"]), 2)

        # 3. ML-01.03: Per-class high-impact errors with risk priority
        self.assertGreaterEqual(len(c["error_impact"]), 4)
        ranks = [int(e["priority_rank"]) for e in c["error_impact"]]
        self.assertEqual(sorted(ranks), list(range(1, len(ranks) + 1)))
        for err in c["error_impact"]:
            for k in ("actual_class", "predicted_class", "priority", "agronomic_impact", "mitigation"):
                self.assertIn(k, err)

        # 4. ML-01.04: Concrete out-of-scope examples (>= 6)
        oos = c["out_of_scope"]
        self.assertGreaterEqual(len(oos["categories"]), 6)
        self.assertGreaterEqual(len(oos["out_of_scope_examples"]), 6)

        # 5. ML-01.05: Primary metric & thresholds locked before test evaluation
        self.assertEqual(c["primary_metric"], "macro_f1")
        mt = c["metrics_targets"]
        self.assertTrue(mt["locked_before_test_evaluation"])
        self.assertEqual(mt["primary_metric"], "macro_f1")
        for tk in ("min_accuracy", "min_macro_f1", "min_per_class_f1", "max_brier_score", "max_selective_risk"):
            self.assertIn(tk, mt["pre_registered_thresholds"])

        # 6. ML-01.06: Simple baseline evaluated on the exact same split
        self.assertTrue(c["baseline"]["same_split_verified"])
        self.assertTrue(c["baselines"]["same_split"])
        self.assertGreater(c["baseline"]["macro_f1_gain_over_majority"], 0.40)

        # 7. ML-05.01: Preprocessing order, dtype, shape, and parameters
        prep = c["preprocessing"]
        steps = prep["steps"]
        self.assertEqual([s["order"] for s in steps], list(range(1, len(steps) + 1)))
        self.assertEqual(prep["dtype"], "float32")
        self.assertEqual(prep["shape"], [1, 224, 224, 3])
        self.assertEqual(prep["layout"], "NHWC")

        # 8. ML-05.04: Documented rules per input type
        rules = c["input_handling_rules"]
        for rk in (
            "camera_capture_jpeg",
            "gallery_picker_images",
            "non_square_aspect_ratio",
            "exif_orientation_metadata",
            "high_resolution_photos",
            "low_resolution_or_tiny_images",
            "extreme_lighting_or_blur",
            "corrupted_empty_or_unsupported_files",
            "out_of_domain_non_leaf_images",
        ):
            self.assertIn(rk, rules)

        # 9. ML-06.03: Checkpoint selection using validation split & documented criteria
        cs = c["checkpoint_selection"]
        self.assertEqual(cs["selection_split"], "val")
        self.assertFalse(cs["test_split_used_for_selection"])
        self.assertEqual(sum(1 for x in cs["candidates_evaluated"] if x["selected"]), 1)

        # 10. ML-07.01: Architecture blocks, input, output, and actual parameter counts
        arch = c["architecture"]
        self.assertGreaterEqual(len(arch["blocks"]), 5)
        self.assertEqual(arch["parameter_count"], 2263108)
        self.assertEqual(
            arch["trainable_parameter_count"] + arch["non_trainable_parameter_count"],
            arch["parameter_count"],
        )

        # 11. ML-07.02: Pretrained weights version & license
        pw = c["pretrained_weights"]
        self.assertTrue(pw["used"])
        for pk in ("backbone", "source", "version", "license", "fine_tuning_strategy"):
            self.assertIn(pk, pw)

        # 12. ML-08.01: Label universe, averaging, and zero-division handling
        ep = c["evaluation_protocol"]
        self.assertEqual(ep["label_universe"], self.labels)
        self.assertIn("macro", ep["averaging"])
        self.assertIn("weighted", ep["averaging"])
        self.assertEqual(ep["zero_division"], 0)

        # 13. ML-08.02: Critical field slices & minimum samples
        cfs = c["critical_field_slices"]
        self.assertGreaterEqual(int(cfs["min_samples_per_slice"]), 20)
        self.assertGreaterEqual(int(cfs["min_samples_per_class"]), 30)
        self.assertGreaterEqual(len(cfs["slices"]), 5)

        # 14. ML-09.01: Raw score, probability, and calibrated confidence distinguished
        cc = c["confidence_and_calibration"]
        for sk in ("raw_score", "probability", "calibrated_confidence"):
            self.assertIn(sk, cc)
        self.assertFalse(cc["raw_score"]["exposed_at_tflite_output"])
        self.assertTrue(cc["probability"]["exposed_at_tflite_output"])

        # 15 & 16. ML-09.02 & ML-09.03: Concrete user actions on abstain + threshold, source, policy_version
        ap = c["abstain_policy"]
        self.assertTrue(ap["enabled"])
        self.assertEqual(ap["uncertain_label"], "UNCERTAIN")
        self.assertGreaterEqual(len(ap["user_actions_when_uncertain"]), 4)
        self.assertIn("threshold_source", ap)
        self.assertIn("policy_version", ap)
        self.assertIn("policy_version", c["threshold_policy"])
        self.assertIn("source", c["threshold_policy"])

        # 17. ML-10.02: Git commit, training config, dataset version
        rep = c["reproducibility"]
        self.assertRegex(rep["git_commit"], COMMIT_SHA_RE)
        self.assertRegex(rep["model_export_commit"], COMMIT_SHA_RE)
        self.assertEqual(rep["training_config"]["random_seed"], 42)
        self.assertIn("dataset_version", rep)

        # 18. ML-10.03: Purpose, data, metrics, limitations, and non-PII owner
        for top_k in ("purpose", "data_summary", "metrics_summary", "limitations", "owner"):
            self.assertIn(top_k, c)
        for sum_k in ("purpose", "data", "metrics", "limitations", "owner"):
            self.assertIn(sum_k, c["summary"])

    def test_03_model_card_cross_file_consistency_with_contract_report_and_splits(self) -> None:
        c = self.card
        m = self.manifest
        r = self.eval_report

        # Labels exact match
        self.assertEqual([item["name"] for item in c["labels"]], self.labels)

        # SHA-256 & preprocessing parity with ml-contract/
        digests = c["reproducibility"]["artifact_digests"]
        self.assertEqual(digests["model_sha256"], m["model_sha256"])
        self.assertEqual(digests["labels_sha256"], m["labels_sha256"])
        self.assertEqual(digests["normalization_sha256"], m["normalization"]["params_sha256"])
        self.assertEqual(digests["golden_sha256"], m["golden_sha256"])
        self.assertEqual(c["architecture"]["model_sha256"], m["model_sha256"])
        self.assertEqual(c["architecture"]["model_size_bytes"], m["artifacts"]["model"]["size_bytes"])

        prep = c["preprocessing"]
        self.assertEqual(prep["preprocessing_version"], m["preprocessing_version"])
        self.assertEqual(prep["input_size"], m["input_size"])
        self.assertEqual(prep["color_space"], m["color_space"])
        self.assertEqual(prep["layout"], m["layout"])
        self.assertEqual(prep["normalization"]["mean"], self.norm["mean"])
        self.assertEqual(prep["normalization"]["std"], self.norm["std"])
        self.assertEqual(prep["normalization"]["scale"], self.norm["scale"])

        # Live TFLite constant float32 element count verification
        interp = Interpreter(model_path=str(CONTRACT_DIR / m["model_file"]))
        interp.allocate_tensors()
        in_idx = int(interp.get_input_details()[0]["index"])
        out_idx = int(interp.get_output_details()[0]["index"])
        actual_elems = 0
        for det in interp.get_tensor_details():
            idx = int(det["index"])
            if idx in (in_idx, out_idx):
                continue
            try:
                arr = interp.get_tensor(idx)
                if arr.dtype == np.float32 and arr.size > 0 and np.any(arr != 0):
                    actual_elems += int(arr.size)
            except Exception:
                continue
        self.assertEqual(c["architecture"]["tflite_fused_float32_elements"], actual_elems)

        # Abstain & evaluation report parity
        self.assertEqual(
            c["abstain_policy"]["confidence_threshold"],
            m["abstain"]["confidence_threshold"],
        )
        self.assertEqual(c["metrics_summary"]["accuracy"], r["metrics"]["accuracy"])
        self.assertEqual(c["metrics_summary"]["macro_f1"], r["metrics"]["macro_f1"])
        self.assertEqual(c["metrics_summary"]["weighted_f1"], r["metrics"]["weighted_f1"])
        self.assertEqual(c["metrics_summary"]["brier_score"], r["metrics"]["brier_score"])
        self.assertEqual(c["metrics_summary"]["ece"], r["metrics"]["ece"])
        self.assertEqual(
            c["abstain_policy"]["coverage"],
            r["selective_prediction"]["coverage"],
        )
        self.assertEqual(
            c["abstain_policy"]["abstain_rate"],
            r["selective_prediction"]["abstain_rate"],
        )
        self.assertEqual(
            c["abstain_policy"]["selective_risk"],
            r["selective_prediction"]["selective_risk"],
        )
        self.assertEqual(
            c["baseline"]["baseline_macro_f1"],
            r["baselines"]["majority_class"]["macro_f1"],
        )

        # Split counts & canonical test_digest verification
        self.assertEqual(
            c["data_summary"]["split_counts"]["train"],
            self.split_summary["splits"]["train"]["num_samples"],
        )
        self.assertEqual(
            c["data_summary"]["split_counts"]["val"],
            self.split_summary["splits"]["val"]["num_samples"],
        )
        self.assertEqual(
            c["data_summary"]["split_counts"]["test"],
            self.split_summary["splits"]["test"]["num_samples"],
        )

        with TEST_SPLIT_CSV.open("r", encoding="utf-8", newline="") as fh:
            test_rows = list(csv.DictReader(fh))
        expected_test_digest = hashlib.sha256(
            "\n".join(sorted(str(row["id"]).strip() for row in test_rows)).encode("utf-8")
        ).hexdigest()
        self.assertRegex(c["test_digest"], SHA256_RE)
        self.assertEqual(c["test_digest"], expected_test_digest)
        self.assertEqual(c["reproducibility"]["test_digest"], expected_test_digest)


if __name__ == "__main__":
    unittest.main()
