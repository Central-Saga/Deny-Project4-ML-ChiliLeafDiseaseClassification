"""Regression tests for training loss convergence and reports/history.json (ML-06.07)."""

from __future__ import annotations

import json
import math
import pathlib
import tempfile
import unittest

from ml.train import validate_training_history, write_training_history


REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
HISTORY_JSON = REPO_ROOT / "reports" / "history.json"
REQUIRED_METRICS = ("loss", "val_loss", "accuracy", "val_accuracy")


class TestTrainingHistory(unittest.TestCase):
    """Verify Issue #43 indicator ML-06.07 (finite metrics and non-divergent validation loss)."""

    def test_01_reports_history_json_exists_and_has_finite_metrics(self) -> None:
        self.assertTrue(HISTORY_JSON.is_file(), f"Missing {HISTORY_JSON}")
        raw = HISTORY_JSON.read_bytes()
        self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), "reports/history.json must not have UTF-8 BOM")
        self.assertNotIn(b"\r\n", raw, "reports/history.json must use LF line endings")

        data = json.loads(raw.decode("utf-8"))
        lengths: list[int] = []
        for key in REQUIRED_METRICS:
            self.assertIn(key, data, f"reports/history.json missing key {key!r}")
            values = data[key]
            self.assertIsInstance(values, list)
            self.assertGreaterEqual(len(values), 2)
            lengths.append(len(values))
            for idx, val in enumerate(values):
                self.assertNotIsInstance(val, bool)
                self.assertIsInstance(val, (int, float))
                self.assertTrue(
                    math.isfinite(float(val)),
                    f"Non-finite value at {key}[{idx}]: {val!r}",
                )
        self.assertEqual(len(set(lengths)), 1, f"Mismatched metric lengths: {lengths}")

    def test_02_val_loss_does_not_diverge(self) -> None:
        data = json.loads(HISTORY_JSON.read_text(encoding="utf-8"))
        loss = [float(v) for v in data["loss"]]
        val_loss = [float(v) for v in data["val_loss"]]

        min_val_loss = min(val_loss)
        final_val_loss = val_loss[-1]
        self.assertGreater(min_val_loss, 0.0)
        self.assertLessEqual(
            final_val_loss,
            1.5 * min_val_loss,
            f"val_loss diverged: final={final_val_loss} > 1.5 * min={min_val_loss}",
        )
        self.assertTrue(math.isfinite(loss[-1]))
        self.assertLess(loss[-1], loss[0], "Training loss must decrease from initial epoch")

    def test_03_train_history_validator_rejects_nan_inf_and_divergent_loss(self) -> None:
        with self.assertRaises(ValueError):
            validate_training_history({"loss": [0.9, float("nan")], "val_loss": [0.8, 0.7]})

        with self.assertRaises(ValueError):
            validate_training_history({"loss": [0.9, 0.5], "val_loss": [0.8, float("inf")]})

        with self.assertRaises(ValueError):
            validate_training_history({"loss": [0.9, 0.5, 0.4], "val_loss": [0.8, 0.5, 0.9]})

        valid = {
            "loss": [0.9 + 1.0 / 700.0, 0.4 + 1.0 / 700.0, 0.2 + 1.0 / 700.0],
            "val_loss": [0.8 + 1.0 / 700.0, 0.35 + 1.0 / 700.0, 0.40 + 1.0 / 700.0],
            "accuracy": [0.65, 0.85, 0.92],
            "val_accuracy": [0.70, 0.86, 0.88],
        }
        summary = validate_training_history(valid)
        self.assertTrue(summary["converged"])
        self.assertEqual(summary["epochs"], 3)

        with tempfile.TemporaryDirectory() as tmp:
            out_path = pathlib.Path(tmp) / "history.json"
            written = write_training_history(valid, output_path=out_path, source="unit-test")
            self.assertTrue(out_path.is_file())
            self.assertEqual(written["loss"][0], round(valid["loss"][0], 6))
            raw_text = out_path.read_text(encoding="utf-8")
            self.assertNotIn(repr(valid["loss"][0]), raw_text)


if __name__ == "__main__":
    unittest.main()
