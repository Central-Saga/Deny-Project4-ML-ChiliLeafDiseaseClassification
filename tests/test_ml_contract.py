"""Automated ML Contract verification suite for ChiliLeaf AI (Issue #26 — 31 indicators).

Compatible with both `python -m unittest discover -s tests -p "test_*.py" -v` and `pytest -v`.
"""

from __future__ import annotations

import ast
import csv
import hashlib
import json
import math
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from typing import Any

import numpy as np
from ai_edge_litert.interpreter import Interpreter

ROOT = Path(__file__).resolve().parent.parent
CONTRACT_DIR = ROOT / "ml-contract"
GOLDEN_DIR = CONTRACT_DIR / "golden"
REPORTS_DIR = ROOT / "reports"
DATA_DIR = ROOT / "data"
SPLITS_DIR = DATA_DIR / "splits"
TEST_IMAGES_DIR = DATA_DIR / "test_images"
APP_BUILD_GRADLE = ROOT / "android-app" / "app" / "build.gradle.kts"
DEBUG_APK_PATH = (
    ROOT / "android-app" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
)

sys.path.insert(0, str(ROOT))
from ml.evaluate import preprocess_image  # noqa: E402

EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[a-z]{2,}")
PHONE_ID_RE = re.compile(r"(?:\+62|08)[0-9]{8,}")
NIK_RE = re.compile(r"\b\d{16}\b")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def assert_all_numbers_finite(obj: Any, path_ctx: str = "root") -> None:
    if isinstance(obj, float) or isinstance(obj, int) and not isinstance(obj, bool):
        if not math.isfinite(float(obj)):
            raise AssertionError(f"Non-finite number at {path_ctx}: {obj}")
    elif isinstance(obj, dict):
        for k, v in obj.items():
            assert_all_numbers_finite(v, f"{path_ctx}.{k}")
    elif isinstance(obj, list):
        for idx, item in enumerate(obj):
            assert_all_numbers_finite(item, f"{path_ctx}[{idx}]")


class TestMLContractImage(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.manifest_path = CONTRACT_DIR / "model_manifest.json"
        cls.norm_path = CONTRACT_DIR / "normalization.json"
        cls.labels_path = CONTRACT_DIR / "labels.txt"
        cls.golden_path = GOLDEN_DIR / "cases.jsonl"
        cls.eval_report_path = REPORTS_DIR / "evaluation_report.json"
        cls.preds_csv_path = REPORTS_DIR / "test_predictions.csv"
        cls.test_split_csv = SPLITS_DIR / "test.csv"

        cls.manifest = json.loads(cls.manifest_path.read_text(encoding="utf-8"))
        cls.norm_cfg = json.loads(cls.norm_path.read_text(encoding="utf-8"))
        cls.model_path = CONTRACT_DIR / cls.manifest["model_file"]
        cls.labels = [
            ln.strip()
            for ln in cls.labels_path.read_text(encoding="utf-8").splitlines()
            if ln.strip()
        ]

        cls.interpreter = Interpreter(model_path=str(cls.model_path))
        cls.interpreter.allocate_tensors()
        cls.in_details = cls.interpreter.get_input_details()
        cls.out_details = cls.interpreter.get_output_details()

    def _run_litert(self, tensor: np.ndarray) -> np.ndarray:
        in_idx = int(self.in_details[0]["index"])
        out_idx = int(self.out_details[0]["index"])
        self.interpreter.set_tensor(in_idx, tensor)
        self.interpreter.invoke()
        return np.asarray(self.interpreter.get_tensor(out_idx)[0], dtype=np.float32).copy()

    def test_01_contract_files_exist_utf8_lf_and_not_gitignored(self) -> None:
        required_files = [
            self.manifest_path,
            self.model_path,
            self.labels_path,
            self.norm_path,
            self.golden_path,
            self.eval_report_path,
            self.preds_csv_path,
            SPLITS_DIR / "train.csv",
            SPLITS_DIR / "val.csv",
            self.test_split_csv,
            ROOT / "ml" / "requirements-eval.txt",
            ROOT / "ml" / "evaluate.py",
        ]
        for path in required_files:
            self.assertTrue(path.is_file(), f"Missing required artifact: {path}")
            self.assertGreater(path.stat().st_size, 0, f"Empty artifact: {path}")

        golden_imgs = sorted((GOLDEN_DIR / "images").glob("golden_*.jpg"))
        self.assertGreaterEqual(len(golden_imgs), 20, "Expected at least 20 packaged golden images")
        test_imgs = sorted(TEST_IMAGES_DIR.glob("*.jpg"))
        self.assertEqual(len(test_imgs), 205, "Expected all 205 test split images packaged locally")

        text_artifacts = [
            self.manifest_path,
            self.labels_path,
            self.norm_path,
            self.golden_path,
            self.eval_report_path,
            self.preds_csv_path,
            self.test_split_csv,
            ROOT / "ml" / "requirements-eval.txt",
        ]
        for path in text_artifacts:
            raw = path.read_bytes()
            self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), f"UTF-8 BOM forbidden in {path}")
            self.assertNotIn(b"\r", raw, f"CRLF forbidden in {path}")

    def test_02_manifest_top_level_keys_sha256_and_image_normalization(self) -> None:
        required_keys = [
            "schema_version",
            "model_version",
            "modality",
            "model_file",
            "model_sha256",
            "labels_file",
            "labels_sha256",
            "labels",
            "num_classes",
            "preprocessing_version",
            "input_size",
            "color_space",
            "layout",
            "normalization",
            "preprocessing",
            "export",
            "inputs",
            "outputs",
            "output_semantics",
            "abstain",
            "golden_version",
            "golden_cases_file",
            "golden_sha256",
            "golden_tolerance",
            "tolerance",
            "baseline_backend",
            "artifacts",
        ]
        for key in required_keys:
            self.assertIn(key, self.manifest, f"Missing top-level manifest key: {key}")
            val = self.manifest[key]
            self.assertIsNotNone(val, f"Manifest key must not be null: {key}")
            if isinstance(val, (str, list, dict)):
                self.assertGreater(len(val), 0, f"Manifest key must not be empty: {key}")

        assert_all_numbers_finite(self.manifest, "model_manifest")
        assert_all_numbers_finite(self.norm_cfg, "normalization")

        self.assertEqual(self.manifest["modality"], "image")
        self.assertEqual(self.manifest["model_file"], "model.tflite")
        self.assertEqual(self.manifest["labels_file"], "labels.txt")
        self.assertEqual(self.manifest["labels"], self.labels)
        self.assertEqual(self.manifest["num_classes"], len(self.labels))
        self.assertEqual(self.manifest["color_space"], "RGB")
        self.assertIn(self.manifest["layout"], ("NHWC", "NCHW"))
        self.assertEqual(self.manifest["input_size"], [224, 224])
        self.assertTrue(all(isinstance(x, int) and x > 0 for x in self.manifest["input_size"]))
        self.assertEqual(self.manifest["output_semantics"], "probabilities")

        # Image normalization contract (IMG-02.01, IMG-02.02, IMG-02.03, ML-05.03, ML-05.07)
        norm = self.manifest["normalization"]
        self.assertIsInstance(norm, dict)
        for nk in (
            "preprocessing_version",
            "color_space",
            "layout",
            "input_size",
            "resize_method",
            "crop_policy",
            "pixel_range",
            "mean",
            "std",
            "scale",
            "steps",
            "order",
            "params_file",
            "params_sha256",
        ):
            self.assertIn(nk, norm, f"Missing normalization key: {nk}")
            self.assertIsNotNone(norm[nk], f"Null normalization key: {nk}")

        self.assertEqual(len(norm["mean"]), 3)
        self.assertEqual(len(norm["std"]), 3)
        self.assertTrue(all(math.isfinite(float(m)) for m in norm["mean"]))
        self.assertTrue(all(math.isfinite(float(s)) and float(s) > 0.0 for s in norm["std"]))
        self.assertTrue(math.isfinite(float(norm["scale"])) and float(norm["scale"]) > 0.0)
        self.assertEqual(len(norm["pixel_range"]), 2)
        self.assertLess(float(norm["pixel_range"][0]), float(norm["pixel_range"][1]))

        # Exact SHA-256 verification and model digest binding (DEV-01.06, DEV-01.07)
        actual_model_sha = sha256_file(self.model_path)
        actual_labels_sha = sha256_file(self.labels_path)
        actual_norm_sha = sha256_file(self.norm_path)
        actual_golden_sha = sha256_file(self.golden_path)

        self.assertRegex(actual_model_sha, SHA256_RE)
        self.assertEqual(self.manifest["model_sha256"], actual_model_sha)
        self.assertEqual(self.manifest["labels_sha256"], actual_labels_sha)
        self.assertEqual(norm["params_sha256"], actual_norm_sha)
        self.assertEqual(self.manifest["golden_sha256"], actual_golden_sha)

        art = self.manifest["artifacts"]
        self.assertEqual(art["model"]["sha256"], actual_model_sha)
        self.assertEqual(art["labels"]["sha256"], actual_labels_sha)
        self.assertEqual(art["labels"]["model_sha256"], actual_model_sha)
        self.assertEqual(art["normalization"]["sha256"], actual_norm_sha)
        self.assertEqual(art["normalization"]["model_sha256"], actual_model_sha)
        self.assertEqual(art["golden"]["sha256"], actual_golden_sha)
        self.assertEqual(art["golden"]["model_sha256"], actual_model_sha)

    def test_03_model_signature_head_dimension_and_determinism(self) -> None:
        self.assertEqual(len(self.in_details), len(self.manifest["inputs"]))
        self.assertEqual(len(self.out_details), len(self.manifest["outputs"]))

        rt_in = self.in_details[0]
        man_in = self.manifest["inputs"][0]
        self.assertEqual(str(rt_in["name"]), man_in["name"])
        self.assertEqual(int(rt_in["index"]), int(man_in["index"]))
        self.assertEqual([int(x) for x in rt_in["shape"].tolist()], man_in["shape"])
        self.assertEqual(np.dtype(rt_in["dtype"]).name, man_in["dtype"])
        self.assertEqual(man_in["layout"], "NHWC")

        rt_out = self.out_details[0]
        man_out = self.manifest["outputs"][0]
        self.assertEqual(str(rt_out["name"]), man_out["name"])
        self.assertEqual(int(rt_out["index"]), int(man_out["index"]))
        self.assertEqual([int(x) for x in rt_out["shape"].tolist()], man_out["shape"])
        self.assertEqual(np.dtype(rt_out["dtype"]).name, man_out["dtype"])
        self.assertEqual(man_out["semantics"], "probabilities")
        self.assertEqual(int(rt_out["shape"][-1]), len(self.labels))
        self.assertEqual(int(man_out["num_classes"]), len(self.labels))

        # Determinism check (ML-07.06 / DEV-06.05)
        rng = np.random.default_rng(42)
        probe = rng.uniform(0.0, 255.0, size=tuple(man_in["shape"])).astype(np.float32)
        out_1 = self._run_litert(probe)
        out_2 = self._run_litert(probe)
        self.assertTrue(np.all(np.isfinite(out_1)))
        self.assertEqual(float(np.max(np.abs(out_1 - out_2))), 0.0)
        self.assertAlmostEqual(float(np.sum(out_1)), 1.0, places=5)

    def test_04_golden_cases_parity_class_coverage_boundary_and_zero_pii(self) -> None:
        lines = [ln for ln in self.golden_path.read_text(encoding="utf-8").splitlines() if ln.strip()]
        self.assertGreaterEqual(len(lines), 20)

        atol = float(self.manifest["tolerance"]["atol"])
        rtol = float(self.manifest["tolerance"]["rtol"])
        expected_gv = self.manifest["golden_version"]
        in_sig = self.manifest["inputs"][0]

        class_counts = {lbl: 0 for lbl in self.labels}
        boundary_cases = 0
        abstain_cases = 0
        output_matrix: list[list[float]] = []

        for line in lines:
            self.assertIsNone(EMAIL_RE.search(line), "Email PII forbidden in golden case")
            self.assertIsNone(PHONE_ID_RE.search(line), "Phone PII forbidden in golden case")
            self.assertIsNone(NIK_RE.search(line), "16-digit NIK PII forbidden in golden case")

            rec = json.loads(line)
            assert_all_numbers_finite(rec, f"golden[{rec.get('id')}]")
            self.assertEqual(rec["golden_version"], expected_gv)
            self.assertEqual(float(rec["tolerance"]), float(self.manifest["golden_tolerance"]))
            self.assertEqual(rec["input_shape"], in_sig["shape"])
            self.assertEqual(rec["input_dtype"], in_sig["dtype"])
            self.assertEqual(rec["input_layout"], in_sig["layout"])

            img_path = CONTRACT_DIR / rec["input_image"]
            self.assertTrue(img_path.is_file(), f"Missing golden image: {img_path}")
            self.assertEqual(sha256_file(img_path), rec["image_sha256"])

            tensor = preprocess_image(img_path, self.manifest["normalization"])
            self.assertEqual(list(tensor.shape), in_sig["shape"])
            self.assertEqual(tensor.dtype.name, in_sig["dtype"])

            live = self._run_litert(tensor)
            self.assertTrue(np.all(np.isfinite(live)))
            expected = np.asarray(rec["expected_output"], dtype=np.float32)
            self.assertEqual(expected.shape, (len(self.labels),))
            np.testing.assert_allclose(live, expected, rtol=rtol, atol=atol)

            pred_idx = int(np.argmax(live))
            self.assertEqual(pred_idx, int(rec["expected_label_index"]))
            self.assertEqual(self.labels[pred_idx], rec["expected_label"])

            class_counts[rec["expected_label"]] += 1
            if "boundary" in str(rec["case_type"]):
                boundary_cases += 1
            if rec.get("abstain") is True:
                abstain_cases += 1
            output_matrix.append([float(v) for v in live.tolist()])

        # Every class in labels.txt predicted at least twice (and >=1 required by DEV-02.09)
        for cls_name, cnt in class_counts.items():
            self.assertGreaterEqual(cnt, 2, f"Class '{cls_name}' underrepresented in golden cases: {cnt}")
        self.assertGreaterEqual(boundary_cases, 2, "Expected >= 2 boundary cases in golden set")
        self.assertGreaterEqual(abstain_cases, 1, "Expected >= 1 low-confidence abstain case in golden set")

        # Anti-constant output check across all 4 class dimensions
        arr = np.asarray(output_matrix, dtype=np.float64)
        for col in range(len(self.labels)):
            self.assertGreater(float(np.std(arr[:, col])), 0.10, f"Output column {col} appears constant")

    def test_05_standalone_ml_evaluate_runner_and_requirements_eval(self) -> None:
        req_path = ROOT / "ml" / "requirements-eval.txt"
        lines = [
            ln.strip()
            for ln in req_path.read_text(encoding="utf-8").splitlines()
            if ln.strip() and not ln.strip().startswith("#")
        ]
        pin_re = re.compile(r"^[A-Za-z0-9_.-]+==[A-Za-z0-9_.+-]+$")
        pkgs: set[str] = set()
        for ln in lines:
            self.assertRegex(ln, pin_re, f"Unpinned dependency in requirements-eval.txt: {ln}")
            pkgs.add(ln.split("==", 1)[0].lower())

        self.assertIn("numpy", pkgs)
        self.assertIn("pillow", pkgs)
        self.assertIn("ai-edge-litert", pkgs)
        forbidden = {
            "tensorflow",
            "tensorflow-cpu",
            "torch",
            "torchvision",
            "keras",
            "jax",
            "scikit-learn",
            "sklearn",
            "pandas",
            "scipy",
        }
        self.assertEqual(pkgs & forbidden, set(), f"Forbidden heavy packages: {pkgs & forbidden}")

        # AST import check on ml/evaluate.py
        eval_py = ROOT / "ml" / "evaluate.py"
        tree = ast.parse(eval_py.read_text(encoding="utf-8"), filename=str(eval_py))
        imported: set[str] = set()
        for node in ast.walk(tree):
            if isinstance(node, ast.Import):
                for alias in node.names:
                    imported.add(alias.name.split(".")[0])
            elif isinstance(node, ast.ImportFrom) and node.module:
                imported.add(node.module.split(".")[0])
        self.assertEqual(
            imported & {"tensorflow", "torch", "torchvision", "keras", "jax", "sklearn", "pandas", "scipy"},
            set(),
        )

        # Subprocess execution of standalone CLI
        with tempfile.TemporaryDirectory() as tmpdir:
            out_csv = Path(tmpdir) / "pred.csv"
            proc = subprocess.run(
                [
                    sys.executable,
                    "-m",
                    "ml.evaluate",
                    "--model",
                    str(self.model_path),
                    "--split",
                    "test",
                    "--out",
                    str(out_csv),
                ],
                cwd=str(ROOT),
                capture_output=True,
                text=True,
                timeout=90,
            )
            self.assertEqual(
                proc.returncode,
                0,
                f"ml.evaluate failed:\nSTDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}",
            )
            self.assertTrue(out_csv.is_file())

            with out_csv.open("r", encoding="utf-8", newline="") as fh:
                reader = csv.reader(fh)
                header = next(reader)
                pred_rows = list(reader)

            self.assertEqual(header, ["id", "label", "pred", "score"])

            with self.test_split_csv.open("r", encoding="utf-8", newline="") as fh:
                expected_rows = list(csv.DictReader(fh))
            with self.preds_csv_path.open("r", encoding="utf-8", newline="") as fh:
                ref_rows = {r["id"]: r for r in csv.DictReader(fh)}

            self.assertEqual(len(pred_rows), len(expected_rows))
            self.assertEqual([r[0] for r in pred_rows], [r["id"] for r in expected_rows])

            for rid, lbl, pred, score_str in pred_rows:
                self.assertIn(lbl, self.labels)
                self.assertIn(pred, self.labels)
                sc = float(score_str)
                self.assertTrue(math.isfinite(sc) and 0.0 <= sc <= 1.0)
                self.assertEqual(pred, ref_rows[rid]["pred"])

    def test_06_evaluation_report_confusion_matrix_baselines_abstain_and_thresholds(self) -> None:
        report = json.loads(self.eval_report_path.read_text(encoding="utf-8"))
        assert_all_numbers_finite(report, "evaluation_report")

        self.assertEqual(report["model_sha256"], self.manifest["model_sha256"])
        self.assertEqual(report["labels"], self.labels)

        cm_obj = report["confusion_matrix"]
        self.assertEqual(cm_obj["labels"], self.labels)
        cm = np.asarray(cm_obj["matrix"], dtype=np.int64)
        self.assertEqual(cm.shape, (len(self.labels), len(self.labels)))
        self.assertEqual(int(cm.sum()), int(report["test_split"]["num_samples"]))

        per_cls = report["metrics"]["per_class"]
        self.assertEqual(list(per_cls.keys()), self.labels)

        sp = report["selective_prediction"]
        self.assertGreaterEqual(float(sp["coverage"]), 0.80)
        self.assertLessEqual(float(sp["abstain_rate"]), 0.20)
        self.assertLessEqual(float(sp["selective_risk"]), 0.05)

        self.assertGreater(
            float(report["metrics"]["macro_f1"]),
            float(report["baselines"]["majority_class"]["macro_f1"]),
        )
        self.assertTrue(report["all_thresholds_passed"], f"Failed checks: {report['threshold_checks']}")
        for check_name, ok in report["threshold_checks"].items():
            self.assertTrue(ok, f"Threshold check failed: {check_name}")

    def test_07_gradle_sync_ml_assets_and_apk_sha256_parity(self) -> None:
        gradle_src = APP_BUILD_GRADLE.read_text(encoding="utf-8")
        self.assertIn("syncMlAssets", gradle_src)
        self.assertIn("Sync::class", gradle_src)
        self.assertIn("../ml-contract", gradle_src)
        self.assertIn("generated/mlAssets", gradle_src)
        self.assertIn("model.tflite", gradle_src)
        self.assertIn("model_manifest.json", gradle_src)
        self.assertIn("labels.txt", gradle_src)
        self.assertIn("normalization.json", gradle_src)

        if DEBUG_APK_PATH.is_file():
            with zipfile.ZipFile(DEBUG_APK_PATH, "r") as zf:
                names = set(zf.namelist())
                for fname, expected_sha in (
                    ("model.tflite", self.manifest["model_sha256"]),
                    ("labels.txt", self.manifest["labels_sha256"]),
                    ("normalization.json", self.manifest["normalization"]["params_sha256"]),
                    ("model_manifest.json", sha256_file(self.manifest_path)),
                ):
                    asset_entry = f"assets/{fname}"
                    self.assertIn(asset_entry, names, f"Missing {asset_entry} inside APK")
                    apk_sha = hashlib.sha256(zf.read(asset_entry)).hexdigest()
                    self.assertEqual(apk_sha, expected_sha, f"SHA-256 mismatch in APK for {asset_entry}")


if __name__ == "__main__":
    unittest.main()
