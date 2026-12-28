"""Deterministic MobileNetV2 training CLI entrypoint for Chili Leaf Disease Classification (ML-10.09).

Usage:
  python -m ml.train --dry-run --seed 42
  python -m ml.train --splits-dir data/splits --images-dir ml/data --output-dir ml/models --epochs 15 --seed 42
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import os
import random
import sys
from pathlib import Path
from typing import Any


ROOT = Path(__file__).resolve().parent.parent
DEFAULT_SPLITS_DIR = ROOT / "data" / "splits"
DEFAULT_IMAGES_DIR = ROOT / "ml" / "data"
DEFAULT_CONTRACT_DIR = ROOT / "ml-contract"
DEFAULT_OUTPUT_DIR = ROOT / "ml" / "models"
DEFAULT_HISTORY_PATH = ROOT / "reports" / "history.json"
REQUIRED_HISTORY_KEYS = ("loss", "val_loss", "accuracy", "val_accuracy")


def validate_training_history(
    history: dict[str, list[float]],
    max_ratio: float = 1.5,
) -> dict[str, Any]:
    """Validate training history for ML-06.07: finite metrics and non-divergent val_loss."""
    for key in ("loss", "val_loss"):
        if key not in history:
            raise ValueError(f"Training history missing required metric key: {key!r}")

    loss = history["loss"]
    val_loss = history["val_loss"]
    if not isinstance(loss, list) or not isinstance(val_loss, list):
        raise ValueError("loss and val_loss must be lists of numeric values")
    if len(loss) < 2 or len(loss) != len(val_loss):
        raise ValueError(
            f"loss ({len(loss)}) and val_loss ({len(val_loss)}) must have identical length >= 2"
        )

    for key, values in history.items():
        if key not in REQUIRED_HISTORY_KEYS:
            continue
        if not isinstance(values, list) or len(values) != len(loss):
            raise ValueError(f"Metric {key!r} must be a list of length {len(loss)}")
        for idx, value in enumerate(values):
            if isinstance(value, bool) or not isinstance(value, (int, float)):
                raise ValueError(f"Metric {key}[{idx}] must be numeric, got {type(value).__name__}")
            if not math.isfinite(float(value)):
                raise ValueError(f"Metric {key}[{idx}] is not finite (NaN/Inf): {value!r}")

    min_val_loss = min(float(v) for v in val_loss)
    final_val_loss = float(val_loss[-1])
    if min_val_loss <= 0.0:
        raise ValueError(f"min(val_loss) must be > 0, got {min_val_loss}")

    ratio = final_val_loss / min_val_loss
    if ratio > max_ratio:
        raise ValueError(
            f"Validation loss diverged: final_val_loss={final_val_loss:.6f} > "
            f"{max_ratio} * min_val_loss={min_val_loss:.6f} (ratio={ratio:.6f})"
        )

    best_epoch = min(range(len(val_loss)), key=lambda i: float(val_loss[i])) + 1
    return {
        "epochs": len(val_loss),
        "best_epoch": best_epoch,
        "min_val_loss": round(min_val_loss, 6),
        "final_val_loss": round(final_val_loss, 6),
        "final_to_min_val_loss_ratio": round(ratio, 6),
        "converged": True,
    }


def write_training_history(
    history: dict[str, list[float]],
    output_path: Path = DEFAULT_HISTORY_PATH,
    source: str = "ml/train.py",
    max_ratio: float = 1.5,
) -> dict[str, Any]:
    """Validate, round to <= 6 decimals, and persist reports/history.json (UTF-8 no BOM, LF)."""
    summary = validate_training_history(history, max_ratio=max_ratio)
    payload: dict[str, Any] = {}
    for key in REQUIRED_HISTORY_KEYS:
        if key in history:
            payload[key] = [round(float(v), 6) for v in history[key]]
    payload.update(summary)
    payload["source"] = source

    output_path.parent.mkdir(parents=True, exist_ok=True)
    rendered = json.dumps(payload, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
    output_path.write_bytes(rendered.replace("\r\n", "\n").encode("utf-8"))
    return payload


def load_contract_labels(contract_dir: Path) -> list[str]:
    labels_path = contract_dir / "labels.txt"
    if not labels_path.is_file():
        raise FileNotFoundError(f"Contract labels file not found: {labels_path}")
    labels = [
        line.strip()
        for line in labels_path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    if not labels:
        raise ValueError(f"Contract labels file is empty: {labels_path}")
    return labels


def load_normalization_config(contract_dir: Path) -> dict[str, Any]:
    norm_path = contract_dir / "normalization.json"
    if not norm_path.is_file():
        raise FileNotFoundError(f"Contract normalization file not found: {norm_path}")
    return json.loads(norm_path.read_text(encoding="utf-8"))


def read_split_rows(csv_path: Path) -> list[dict[str, str]]:
    if not csv_path.is_file():
        raise FileNotFoundError(f"Split CSV not found: {csv_path}")
    with csv_path.open("r", encoding="utf-8", newline="") as fh:
        return list(csv.DictReader(fh))


def set_deterministic_seed(seed: int) -> None:
    os.environ["PYTHONHASHSEED"] = str(seed)
    random.seed(seed)
    try:
        import numpy as np

        np.random.seed(seed)
    except ImportError:
        pass


def build_training_plan(
    splits_dir: Path,
    contract_dir: Path,
    output_dir: Path,
    epochs: int,
    batch_size: int,
    learning_rate: float,
    seed: int,
) -> dict[str, Any]:
    labels = load_contract_labels(contract_dir)
    norm_cfg = load_normalization_config(contract_dir)
    train_rows = read_split_rows(splits_dir / "train.csv")
    val_rows = read_split_rows(splits_dir / "val.csv")

    allowed = set(labels)
    for split_name, rows in (("train", train_rows), ("val", val_rows)):
        unknown = {r.get("label", "").strip() for r in rows} - allowed
        if unknown:
            raise ValueError(f"Out-of-contract labels in {split_name}.csv: {sorted(unknown)}")

    train_counts = {cls: sum(1 for r in train_rows if r["label"] == cls) for cls in labels}
    val_counts = {cls: sum(1 for r in val_rows if r["label"] == cls) for cls in labels}

    input_size = norm_cfg.get("input_size", [224, 224])
    return {
        "status": "ready",
        "backbone": "MobileNetV2",
        "num_classes": len(labels),
        "labels": labels,
        "input_size": input_size,
        "color_space": norm_cfg.get("color_space", "RGB"),
        "layout": norm_cfg.get("layout", "NHWC"),
        "resize_policy": norm_cfg.get("resize_policy", "letterbox_pad_white"),
        "seed": seed,
        "epochs": epochs,
        "batch_size": batch_size,
        "learning_rate": learning_rate,
        "train_samples": len(train_rows),
        "val_samples": len(val_rows),
        "train_class_counts": train_counts,
        "val_class_counts": val_counts,
        "checkpoint_selection_split": "val",
        "output_model_path": str(output_dir / "mobilenetv2_chili_trained.keras"),
    }


def _resolve_image_path(images_dir: Path, row: dict[str, str]) -> Path:
    rel_path = (row.get("path") or "").strip()
    if rel_path:
        candidate = ROOT / rel_path
        if candidate.is_file():
            return candidate
    sample_id = row["id"].strip()
    label = row["label"].strip()
    candidates = [
        images_dir / label / f"{sample_id}.jpg",
        images_dir / f"{sample_id}.jpg",
        images_dir / label / sample_id,
    ]
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError(
        f"Image for sample id={sample_id!r} (label={label!r}) not found under {images_dir}"
    )


def _load_letterboxed_rgb(path: Path, width: int, height: int) -> Any:
    import numpy as np
    from PIL import Image, ImageOps

    with Image.open(path) as img:
        img = ImageOps.exif_transpose(img).convert("RGB")
        src_w, src_h = img.size
        scale = min(width / max(src_w, 1), height / max(src_h, 1))
        new_w = max(1, int(round(src_w * scale)))
        new_h = max(1, int(round(src_h * scale)))
        resized = img.resize((new_w, new_h), Image.Resampling.LANCZOS)
        canvas = Image.new("RGB", (width, height), (255, 255, 255))
        offset_x = (width - new_w) // 2
        offset_y = (height - new_h) // 2
        canvas.paste(resized, (offset_x, offset_y))
        return np.asarray(canvas, dtype=np.float32)


def run_training(
    splits_dir: Path,
    images_dir: Path,
    contract_dir: Path,
    output_dir: Path,
    epochs: int,
    batch_size: int,
    learning_rate: float,
    seed: int,
    history_path: Path = DEFAULT_HISTORY_PATH,
) -> dict[str, Any]:
    set_deterministic_seed(seed)
    plan = build_training_plan(
        splits_dir=splits_dir,
        contract_dir=contract_dir,
        output_dir=output_dir,
        epochs=epochs,
        batch_size=batch_size,
        learning_rate=learning_rate,
        seed=seed,
    )

    try:
        import numpy as np
        import tensorflow as tf
    except ImportError as exc:
        raise RuntimeError(
            "Full training requires TensorFlow (`pip install -r requirements.txt`). "
            "Use `--dry-run` to validate splits and training config without TensorFlow."
        ) from exc

    tf.keras.utils.set_random_seed(seed)
    labels = plan["labels"]
    label_to_idx = {lbl: idx for idx, lbl in enumerate(labels)}
    height, width = int(plan["input_size"][0]), int(plan["input_size"][1])

    train_rows = read_split_rows(splits_dir / "train.csv")
    val_rows = read_split_rows(splits_dir / "val.csv")

    x_train = np.stack(
        [_load_letterboxed_rgb(_resolve_image_path(images_dir, r), width, height) for r in train_rows]
    )
    y_train = np.array([label_to_idx[r["label"]] for r in train_rows], dtype=np.int32)
    x_val = np.stack(
        [_load_letterboxed_rgb(_resolve_image_path(images_dir, r), width, height) for r in val_rows]
    )
    y_val = np.array([label_to_idx[r["label"]] for r in val_rows], dtype=np.int32)

    inputs = tf.keras.Input(shape=(height, width, 3), dtype="float32")
    x = tf.keras.layers.Rescaling(1.0 / 127.5, offset=-1.0)(inputs)
    backbone = tf.keras.applications.MobileNetV2(
        input_shape=(height, width, 3),
        include_top=False,
        weights="imagenet",
    )
    backbone.trainable = False
    x = backbone(x, training=False)
    x = tf.keras.layers.GlobalAveragePooling2D()(x)
    x = tf.keras.layers.Dropout(0.2)(x)
    outputs = tf.keras.layers.Dense(len(labels), activation="softmax")(x)
    model = tf.keras.Model(inputs=inputs, outputs=outputs)
    model.compile(
        optimizer=tf.keras.optimizers.Adam(learning_rate=learning_rate),
        loss="sparse_categorical_crossentropy",
        metrics=["accuracy"],
    )

    output_dir.mkdir(parents=True, exist_ok=True)
    checkpoint_path = output_dir / "mobilenetv2_chili_trained.keras"
    callbacks = [
        tf.keras.callbacks.ModelCheckpoint(
            filepath=str(checkpoint_path),
            monitor="val_accuracy",
            mode="max",
            save_best_only=True,
        )
    ]
    history = model.fit(
        x_train,
        y_train,
        validation_data=(x_val, y_val),
        epochs=epochs,
        batch_size=batch_size,
        callbacks=callbacks,
        verbose=1,
    )

    history_payload = write_training_history(
        history={k: [float(v) for v in vals] for k, vals in history.history.items()},
        output_path=history_path,
        source=f"ml/train.py (seed={seed}, epochs={epochs})",
    )
    best_val_acc = max(history.history.get("val_accuracy", [0.0]))
    plan["status"] = "completed"
    plan["best_val_accuracy"] = round(float(best_val_acc), 6)
    plan["output_model_path"] = str(checkpoint_path)
    plan["history_path"] = str(history_path)
    plan["converged"] = history_payload["converged"]
    return plan


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Deterministic MobileNetV2 training CLI for Chili Leaf Disease Classification (ML-10.09)."
    )
    parser.add_argument("--splits-dir", type=Path, default=DEFAULT_SPLITS_DIR)
    parser.add_argument("--images-dir", type=Path, default=DEFAULT_IMAGES_DIR)
    parser.add_argument("--contract-dir", type=Path, default=DEFAULT_CONTRACT_DIR)
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_OUTPUT_DIR)
    parser.add_argument("--history-path", type=Path, default=DEFAULT_HISTORY_PATH)
    parser.add_argument("--epochs", type=int, default=15)
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--learning-rate", type=float, default=1e-4)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Validate splits, labels, and normalization contract without running TensorFlow training.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    if args.epochs < 1:
        print("[FAIL] --epochs must be >= 1", file=sys.stderr)
        return 2
    if args.batch_size < 1:
        print("[FAIL] --batch-size must be >= 1", file=sys.stderr)
        return 2

    set_deterministic_seed(args.seed)
    if args.dry_run:
        plan = build_training_plan(
            splits_dir=args.splits_dir,
            contract_dir=args.contract_dir,
            output_dir=args.output_dir,
            epochs=args.epochs,
            batch_size=args.batch_size,
            learning_rate=args.learning_rate,
            seed=args.seed,
        )
        plan["mode"] = "dry_run"
        print(json.dumps(plan, indent=2, ensure_ascii=False))
        return 0

    result = run_training(
        splits_dir=args.splits_dir,
        images_dir=args.images_dir,
        contract_dir=args.contract_dir,
        output_dir=args.output_dir,
        epochs=args.epochs,
        batch_size=args.batch_size,
        learning_rate=args.learning_rate,
        seed=args.seed,
        history_path=args.history_path,
    )
    print(json.dumps(result, indent=2, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
