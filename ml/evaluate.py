"""Standalone lightweight image evaluation runner (`ML-10.07` — Issue #26).

Requires ONLY Python standard library + `numpy` + `Pillow` + `ai-edge-litert`
(`ml/requirements-eval.txt`). Zero dependencies on TensorFlow, PyTorch, Keras,
JAX, scikit-learn, pandas, or SciPy.

Usage:
  python -m ml.evaluate --model ml-contract/model.tflite --split test --out pred.csv
  python -m ml.evaluate --verify-only
"""

from __future__ import annotations

import argparse
import csv
import io
import json
import math
import sys
from pathlib import Path
from typing import Any

import numpy as np
from ai_edge_litert.interpreter import Interpreter
from PIL import Image, ImageOps

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_CONTRACT_DIR = ROOT / "ml-contract"
DEFAULT_SPLITS_DIR = ROOT / "data" / "splits"
DEFAULT_TEST_IMAGES_DIR = ROOT / "data" / "test_images"
DEFAULT_REPORT_PATH = ROOT / "reports" / "evaluation_report.json"


def _write_utf8_lf(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    path.write_bytes(normalized.encode("utf-8"))


def _letterbox_rgb(
    img: Image.Image,
    target_hw: tuple[int, int],
    pad_color: tuple[int, int, int],
    resize_method: str,
) -> Image.Image:
    oriented = ImageOps.exif_transpose(img).convert("RGB")
    target_h, target_w = target_hw
    src_w, src_h = oriented.size
    if src_w <= 0 or src_h <= 0:
        raise ValueError(f"Invalid image dimensions: {oriented.size}")
    if (src_w, src_h) == (target_w, target_h):
        return oriented

    method = resize_method.lower()
    resample = (
        Image.Resampling.LANCZOS
        if method == "lanczos"
        else Image.Resampling.BICUBIC
        if method == "bicubic"
        else Image.Resampling.BILINEAR
    )
    scale = min(target_w / float(src_w), target_h / float(src_h))
    new_w = max(1, min(target_w, int(round(src_w * scale))))
    new_h = max(1, min(target_h, int(round(src_h * scale))))
    resized = oriented.resize((new_w, new_h), resample=resample)

    canvas = Image.new("RGB", (target_w, target_h), pad_color)
    canvas.paste(resized, ((target_w - new_w) // 2, (target_h - new_h) // 2))
    return canvas


def preprocess_image(image_path: Path, norm_cfg: dict[str, Any]) -> np.ndarray:
    input_size = norm_cfg.get("input_size", [224, 224])
    target_h, target_w = int(input_size[0]), int(input_size[1])
    pad_list = norm_cfg.get("pad_color", [255, 255, 255])
    pad_color = (int(pad_list[0]), int(pad_list[1]), int(pad_list[2]))
    resize_method = str(norm_cfg.get("resize_method", "bilinear"))

    with Image.open(image_path) as raw_img:
        padded = _letterbox_rgb(raw_img, (target_h, target_w), pad_color, resize_method)

    arr = np.asarray(padded, dtype=np.float32)
    scale = float(norm_cfg.get("scale", 1.0))
    mean = np.asarray(norm_cfg.get("mean", [0.0, 0.0, 0.0]), dtype=np.float32).reshape(1, 1, 3)
    std = np.asarray(norm_cfg.get("std", [1.0, 1.0, 1.0]), dtype=np.float32).reshape(1, 1, 3)
    arr = (arr * scale - mean) / std

    layout = str(norm_cfg.get("layout", "NHWC")).upper()
    if layout == "NCHW":
        arr = np.transpose(arr, (2, 0, 1))
    return np.expand_dims(arr.astype(np.float32, copy=False), axis=0)


def _resolve_split_csv(split_arg: str, splits_dir: Path) -> Path:
    direct = Path(split_arg)
    if direct.is_file():
        return direct
    candidate = splits_dir / f"{split_arg}.csv"
    if candidate.is_file():
        return candidate
    raise FileNotFoundError(f"Split CSV not found for '{split_arg}' (checked {direct} and {candidate})")


def _resolve_image_path(sample_id: str, row: dict[str, str], images_dir: Path) -> Path:
    candidates: list[Path] = []
    if "image_path" in row and row["image_path"].strip():
        p = Path(row["image_path"].strip())
        candidates.extend([p, ROOT / p, images_dir / p])
    candidates.extend(
        [
            images_dir / f"{sample_id}.jpg",
            images_dir / f"{sample_id}.jpeg",
            images_dir / f"{sample_id}.png",
            images_dir / sample_id,
            ROOT / sample_id,
        ]
    )
    for cand in candidates:
        if cand.is_file():
            return cand
    raise FileNotFoundError(f"Image file not found for sample id='{sample_id}' under {images_dir}")


def _load_contract_config(
    model_path: Path,
    manifest_arg: Path | None,
) -> tuple[list[str], dict[str, Any]]:
    manifest_path = manifest_arg
    if manifest_path is None:
        sibling = model_path.parent / "model_manifest.json"
        manifest_path = sibling if sibling.is_file() else (DEFAULT_CONTRACT_DIR / "model_manifest.json")

    if not manifest_path.is_file():
        raise FileNotFoundError(f"Contract manifest not found: {manifest_path}")

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    contract_dir = manifest_path.parent

    labels_rel = manifest.get("labels_file") or manifest.get("labels_path") or "labels.txt"
    labels_path = contract_dir / str(labels_rel)
    if labels_path.is_file():
        labels = [
            ln.strip()
            for ln in labels_path.read_text(encoding="utf-8").splitlines()
            if ln.strip()
        ]
    else:
        labels = [str(x) for x in manifest.get("labels", [])]
    if not labels:
        raise ValueError("Empty class labels in contract")

    norm_cfg: dict[str, Any] = dict(manifest.get("normalization") or {})
    params_rel = norm_cfg.get("params_file") or "normalization.json"
    norm_file = contract_dir / str(params_rel)
    if norm_file.is_file():
        file_cfg = json.loads(norm_file.read_text(encoding="utf-8"))
        merged = dict(file_cfg)
        merged.update(norm_cfg)
        norm_cfg = merged
    if not norm_cfg:
        raise ValueError("Missing image normalization configuration in contract")

    return labels, norm_cfg


def _compute_summary_metrics(
    y_true: list[str],
    y_pred: list[str],
    labels: list[str],
) -> tuple[float, float]:
    if not y_true:
        return 0.0, 0.0
    correct = sum(1 for t, p in zip(y_true, y_pred) if t == p)
    accuracy = correct / len(y_true)
    f1s: list[float] = []
    for cls in labels:
        tp = sum(1 for t, p in zip(y_true, y_pred) if t == cls and p == cls)
        fp = sum(1 for t, p in zip(y_true, y_pred) if t != cls and p == cls)
        fn = sum(1 for t, p in zip(y_true, y_pred) if t == cls and p != cls)
        denom = 2 * tp + fp + fn
        f1s.append((2.0 * tp / denom) if denom > 0 else 0.0)
    macro_f1 = sum(f1s) / len(f1s) if f1s else 0.0
    return round(accuracy, 6), round(macro_f1, 6)


def verify_existing_report(splits_dir: Path, model_path: Path, report_path: Path) -> int:
    required = (
        splits_dir / "test.csv",
        model_path,
        report_path,
        ROOT / "reports" / "test_predictions.csv",
    )
    for path in required:
        if not path.is_file():
            print(f"[ml.evaluate] Missing required artifact: {path}", file=sys.stderr)
            return 1
    report = json.loads(report_path.read_text(encoding="utf-8"))
    if not report.get("all_thresholds_passed", False):
        print("[ml.evaluate] Evaluation thresholds did not pass.", file=sys.stderr)
        return 1
    print(
        json.dumps(
            {
                "status": "verified",
                "accuracy": report["metrics"]["accuracy"],
                "macro_f1": report["metrics"]["macro_f1"],
                "weighted_f1": report["metrics"]["weighted_f1"],
                "all_thresholds_passed": report["all_thresholds_passed"],
            },
            indent=2,
        )
    )
    return 0


def run_evaluation(
    model_path: Path,
    split_arg: str,
    out_path: Path | None,
    splits_dir: Path,
    images_dir: Path,
    manifest_path: Path | None,
    report_out: Path | None = None,
) -> int:
    if not model_path.is_file():
        print(f"[ml.evaluate] Model file not found: {model_path}", file=sys.stderr)
        return 1

    split_csv = _resolve_split_csv(split_arg, splits_dir)
    labels, norm_cfg = _load_contract_config(model_path, manifest_path)

    interpreter = Interpreter(model_path=str(model_path))
    interpreter.allocate_tensors()
    in_det = interpreter.get_input_details()[0]
    out_det = interpreter.get_output_details()[0]
    in_index = int(in_det["index"])
    out_index = int(out_det["index"])

    with split_csv.open("r", encoding="utf-8", newline="") as fh:
        split_rows = list(csv.DictReader(fh))

    if not split_rows:
        print(f"[ml.evaluate] Split CSV is empty: {split_csv}", file=sys.stderr)
        return 1

    csv_out_rows: list[tuple[str, str, str, str]] = []
    y_true: list[str] = []
    y_pred: list[str] = []

    for row in split_rows:
        sample_id = str(row["id"]).strip()
        true_label = str(row["label"]).strip()
        image_file = _resolve_image_path(sample_id, row, images_dir)

        tensor = preprocess_image(image_file, norm_cfg)
        interpreter.set_tensor(in_index, tensor)
        interpreter.invoke()
        probs = np.asarray(interpreter.get_tensor(out_index)[0], dtype=np.float32)

        if probs.shape != (len(labels),) or not np.all(np.isfinite(probs)):
            raise ValueError(f"Invalid model output for id={sample_id}: shape={probs.shape}")

        pred_idx = int(np.argmax(probs))
        pred_label = labels[pred_idx]
        conf = round(float(probs[pred_idx]), 7)
        if not math.isfinite(conf):
            raise ValueError(f"Non-finite score for id={sample_id}")

        csv_out_rows.append((sample_id, true_label, pred_label, f"{conf:.7f}"))
        y_true.append(true_label)
        y_pred.append(pred_label)

    if out_path is not None:
        buf = io.StringIO()
        writer = csv.writer(buf, lineterminator="\n")
        writer.writerow(["id", "label", "pred", "score"])
        writer.writerows(csv_out_rows)
        _write_utf8_lf(out_path, buf.getvalue())

    acc, macro_f1 = _compute_summary_metrics(y_true, y_pred, labels)
    summary = {
        "status": "ok",
        "model": str(model_path),
        "split": str(split_csv),
        "num_samples": len(csv_out_rows),
        "accuracy": acc,
        "macro_f1": macro_f1,
        "out": str(out_path) if out_path is not None else None,
    }
    if report_out is not None:
        _write_utf8_lf(report_out, json.dumps(summary, indent=2) + "\n")

    print(json.dumps(summary, indent=2))
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Standalone lightweight LiteRT image model evaluator (stdlib + numpy + Pillow + ai-edge-litert)."
    )
    parser.add_argument(
        "--model",
        "--model-path",
        dest="model",
        type=Path,
        default=DEFAULT_CONTRACT_DIR / "model.tflite",
        help="Path to exported TFLite model (default: ml-contract/model.tflite).",
    )
    parser.add_argument(
        "--split",
        default="test",
        help="Split name ('test', 'val', 'train') or path to split CSV (default: test).",
    )
    parser.add_argument(
        "--out",
        type=Path,
        default=None,
        help="Output CSV path with header id,label,pred,score.",
    )
    parser.add_argument(
        "--splits-dir",
        type=Path,
        default=DEFAULT_SPLITS_DIR,
        help="Directory containing split CSVs (default: data/splits).",
    )
    parser.add_argument(
        "--images-dir",
        type=Path,
        default=DEFAULT_TEST_IMAGES_DIR,
        help="Directory containing evaluation images (default: data/test_images).",
    )
    parser.add_argument(
        "--manifest",
        type=Path,
        default=None,
        help="Optional explicit path to model_manifest.json.",
    )
    parser.add_argument(
        "--report-out",
        "--report-path",
        dest="report_path",
        type=Path,
        default=None,
        help="Optional path to summary/report JSON.",
    )
    parser.add_argument(
        "--verify-only",
        action="store_true",
        help="Verify existing reports/evaluation_report.json and thresholds without overwriting.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    if args.verify_only:
        report_target = args.report_path or DEFAULT_REPORT_PATH
        return verify_existing_report(args.splits_dir, args.model, report_target)
    return run_evaluation(
        model_path=args.model,
        split_arg=args.split,
        out_path=args.out,
        splits_dir=args.splits_dir,
        images_dir=args.images_dir,
        manifest_path=args.manifest,
        report_out=args.report_path,
    )


if __name__ == "__main__":
    raise SystemExit(main())
