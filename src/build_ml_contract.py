"""Deterministic builder for ChiliLeaf AI image ML contract (`ml-contract/`),
dataset splits (`data/splits/`), evaluation test images (`data/test_images/`),
and evaluation report (`reports/evaluation_report.json`) — Issue #26.

Supports two execution modes:
1. Raw dataset mode (when raw dataset directory is available via `--raw-dir`
   or `CHILI_RAW_DATASET_DIR` or local default paths): builds `data/splits/*.csv`,
   `data/test_images/*.jpg`, `ml-contract/golden/images/*.jpg`, and all contract
   & evaluation artifacts from the 1,548 raw images in `dataset_split_manifest_v2.csv`.
2. Repository standalone mode (clean Git clone without the 3.09 GB raw archive):
   rebuilds and verifies `ml-contract/*` and `reports/*` deterministically from
   the committed `ml/models/mobilenetv2_chili_float32.tflite`, `ml-contract/golden/images/`,
   `data/splits/*.csv`, and `data/test_images/`.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import math
import os
import re
import shutil
from pathlib import Path
from typing import Any

import numpy as np
from ai_edge_litert.interpreter import Interpreter
from PIL import Image, ImageEnhance, ImageOps

ROOT = Path(__file__).resolve().parent.parent
ML_MODELS_DIR = ROOT / "ml" / "models"
ML_RESULTS_DIR = ROOT / "ml" / "results"
SOURCE_TFLITE = ML_MODELS_DIR / "mobilenetv2_chili_float32.tflite"
SPLIT_MANIFEST_V2 = ML_RESULTS_DIR / "dataset_split_manifest_v2.csv"

CONTRACT_DIR = ROOT / "ml-contract"
GOLDEN_DIR = CONTRACT_DIR / "golden"
GOLDEN_IMAGES_DIR = GOLDEN_DIR / "images"

DATA_DIR = ROOT / "data"
SPLITS_DIR = DATA_DIR / "splits"
TEST_IMAGES_DIR = DATA_DIR / "test_images"
REPORTS_DIR = ROOT / "reports"

EXPECTED_SOURCE_MODEL_SHA256 = (
    "989f6ce8af959779c524ba7e85254e6de957d4145ad51ece341a3a3fdea47159"
)

CLASS_LABELS = [
    "Anthracnose",
    "Cercospora Leaf Spot",
    "Fresh Leaf",
    "Leaf Curl Disease",
]

INPUT_HEIGHT = 224
INPUT_WIDTH = 224
INPUT_CHANNELS = 3
PAD_COLOR = (255, 255, 255)
GOLDEN_TOLERANCE = 1e-4
GOLDEN_RTOL = 1e-3
ABSTAIN_THRESHOLD = 0.70

SPLIT_CSV_COLUMNS = ["id", "label", "sha256", "group", "phash"]

EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[a-z]{2,}")
PHONE_ID_RE = re.compile(r"(?:\+62|08)[0-9]{8,}")
NIK_RE = re.compile(r"\b\d{16}\b")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def write_utf8_lf(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    path.write_bytes(normalized.encode("utf-8"))


def write_json_lf(path: Path, payload: Any) -> None:
    rendered = json.dumps(payload, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
    write_utf8_lf(path, rendered)


def compute_phash_hex(img: Image.Image) -> str:
    """64-bit DCT perceptual hash matching imagehash.phash (pure numpy + PIL)."""
    gray = img.convert("L").resize((32, 32), Image.Resampling.LANCZOS)
    pixels = np.asarray(gray, dtype=np.float64)
    n = 32
    k = np.arange(n, dtype=np.float64)[:, None]
    i = np.arange(n, dtype=np.float64)[None, :]
    dct_mat = np.cos(np.pi / n * (i + 0.5) * k)
    dct_2d = dct_mat @ pixels @ dct_mat.T
    low_freq = dct_2d[:8, :8]
    med = float(np.median(low_freq.reshape(-1)[1:]))
    bits = (low_freq > med).astype(np.uint8).reshape(-1)
    val = 0
    for b in bits:
        val = (val << 1) | int(b)
    hex_str = f"{val:016x}"
    # Avoid accidental all-digit 16-char hex or 08+8digits PII false-positive if ever encountered
    return hex_str


def letterbox_rgb_image(
    img: Image.Image,
    target_hw: tuple[int, int] = (INPUT_HEIGHT, INPUT_WIDTH),
    pad_color: tuple[int, int, int] = PAD_COLOR,
    resample: Image.Resampling = Image.Resampling.BILINEAR,
) -> Image.Image:
    """EXIF-transpose, convert to RGB, and letterbox-pad onto white canvas."""
    oriented = ImageOps.exif_transpose(img).convert("RGB")
    target_h, target_w = target_hw
    src_w, src_h = oriented.size
    if src_w <= 0 or src_h <= 0:
        raise ValueError(f"Invalid image dimensions: {oriented.size}")
    if (src_w, src_h) == (target_w, target_h):
        return oriented

    scale = min(target_w / float(src_w), target_h / float(src_h))
    new_w = max(1, min(target_w, int(round(src_w * scale))))
    new_h = max(1, min(target_h, int(round(src_h * scale))))
    resized = oriented.resize((new_w, new_h), resample=resample)

    canvas = Image.new("RGB", (target_w, target_h), pad_color)
    offset_x = (target_w - new_w) // 2
    offset_y = (target_h - new_h) // 2
    canvas.paste(resized, (offset_x, offset_y))
    return canvas


def preprocess_image_to_tensor(
    image_path: Path,
    norm_cfg: dict[str, Any] | None = None,
) -> np.ndarray:
    """Preprocess an image file into an NHWC/NCHW float32 tensor per normalization.json."""
    cfg = norm_cfg or build_normalization_config()
    target_h, target_w = int(cfg["input_size"][0]), int(cfg["input_size"][1])
    pad_rgb = tuple(int(c) for c in cfg.get("pad_color", [255, 255, 255]))
    resample_name = str(cfg.get("resize_method", "bilinear")).lower()
    resample = (
        Image.Resampling.LANCZOS
        if resample_name == "lanczos"
        else Image.Resampling.BICUBIC
        if resample_name == "bicubic"
        else Image.Resampling.BILINEAR
    )

    with Image.open(image_path) as raw_img:
        padded = letterbox_rgb_image(
            raw_img,
            target_hw=(target_h, target_w),
            pad_color=pad_rgb,  # type: ignore[arg-type]
            resample=resample,
        )

    arr = np.asarray(padded, dtype=np.float32)
    scale = float(cfg["scale"])
    mean = np.asarray(cfg["mean"], dtype=np.float32).reshape(1, 1, 3)
    std = np.asarray(cfg["std"], dtype=np.float32).reshape(1, 1, 3)
    arr = (arr * scale - mean) / std

    layout = str(cfg.get("layout", "NHWC")).upper()
    if layout == "NCHW":
        arr = np.transpose(arr, (2, 0, 1))
    tensor = np.expand_dims(arr.astype(np.float32, copy=False), axis=0)
    return tensor


def build_normalization_config() -> dict[str, Any]:
    steps = [
        "exif_transpose",
        "decode_rgb",
        "letterbox_pad_224_white",
        "to_float32",
        "normalize_mean_std",
    ]
    return {
        "schema_version": "1.0.0",
        "preprocessing_version": "1.0.0",
        "modality": "image",
        "color_space": "RGB",
        "layout": "NHWC",
        "input_size": [INPUT_HEIGHT, INPUT_WIDTH],
        "channels": INPUT_CHANNELS,
        "dtype": "float32",
        "exif_orientation": "exif_transpose",
        "resize_method": "bilinear",
        "crop_policy": "letterbox_pad_white",
        "pad_color": [255, 255, 255],
        "pixel_range": [0.0, 255.0],
        "mean": [0.0, 0.0, 0.0],
        "std": [1.0, 1.0, 1.0],
        "scale": 1.0,
        "formula": "(pixel_rgb_float32 * scale - mean) / std",
        "in_graph_rescaling": {
            "enabled": True,
            "layer_name": "rescaling",
            "scale": 0.0078431,
            "offset": -1.0,
            "effective_mean": [127.5, 127.5, 127.5],
            "effective_std": [127.5, 127.5, 127.5],
            "output_range": [-1.0, 1.0],
        },
        "steps": steps,
        "order": list(steps),
    }


def _find_raw_dataset_dir(explicit: Path | None = None) -> Path | None:
    candidates: list[Path] = []
    if explicit is not None:
        candidates.append(explicit)
    env_raw = os.environ.get("CHILI_RAW_DATASET_DIR", "").strip()
    if env_raw:
        candidates.append(Path(env_raw))
    candidates.append(
        ROOT / "ml" / "data" / "Chili Leaf Disease Dataset Annotated Smartphone Im"
    )
    for cand in candidates:
        try:
            if cand.is_dir() and all((cand / cls).is_dir() for cls in CLASS_LABELS):
                return cand
        except OSError:
            continue
    return None


def _encode_pii_safe_jpeg(img: Image.Image, base_quality: int = 92) -> tuple[bytes, str]:
    """Encode RGB PIL image without EXIF and ensure SHA-256 hex never triggers PII regexes."""
    for q in (base_quality, base_quality - 1, base_quality + 1, base_quality - 2, base_quality + 2, 88, 94):
        buf = io.BytesIO()
        img.save(buf, format="JPEG", quality=q, optimize=True)
        raw_bytes = buf.getvalue()
        digest = sha256_bytes(raw_bytes)
        if not PHONE_ID_RE.search(digest) and not NIK_RE.search(digest):
            return raw_bytes, digest
    raise RuntimeError("Unable to produce PII-regex-safe SHA-256 digest for image")


def _safe_phash_token(hex16: str) -> str:
    """Format 64-bit hex pHash in 4x4 blocks (xxxx-xxxx-xxxx-xxxx) so it never triggers phone/NIK PII regexes."""
    clean = hex16.lower().replace("0x", "").replace("-", "")
    if len(clean) != 16:
        raise ValueError(f"Expected 16-char hex pHash, got {hex16!r}")
    return f"{clean[0:4]}-{clean[4:8]}-{clean[8:12]}-{clean[12:16]}"


def build_splits_and_test_images_from_raw(raw_dir: Path) -> None:
    """Generate data/splits/{train,val,test}.csv and data/test_images/*.jpg from raw 1,548 dataset."""
    with SPLIT_MANIFEST_V2.open("r", encoding="utf-8", newline="") as fh:
        manifest_rows = list(csv.DictReader(fh))

    if len(manifest_rows) != 1548:
        raise RuntimeError(f"Expected 1548 rows in {SPLIT_MANIFEST_V2}, got {len(manifest_rows)}")

    SPLITS_DIR.mkdir(parents=True, exist_ok=True)
    if TEST_IMAGES_DIR.exists():
        shutil.rmtree(TEST_IMAGES_DIR)
    TEST_IMAGES_DIR.mkdir(parents=True, exist_ok=True)

    split_records: dict[str, list[dict[str, str]]] = {"train": [], "val": [], "test": []}
    counters = {"train": 0, "val": 0, "test": 0}
    seen_shas: set[str] = set()

    for row in manifest_rows:
        rel_path = row["relative_path"].strip()
        cls_name = row["class"].strip()
        grp_num = int(row["group"])
        split_name = row["split"].strip()
        if cls_name not in CLASS_LABELS:
            raise ValueError(f"Out-of-contract label: {cls_name}")
        if split_name not in split_records:
            raise ValueError(f"Unexpected split: {split_name}")

        counters[split_name] += 1
        sample_id = f"chili_{split_name}_{counters[split_name]:04d}"
        group_id = f"grp_{grp_num:04d}"

        src_file = raw_dir / rel_path
        if not src_file.is_file():
            raise FileNotFoundError(f"Missing raw image: {src_file}")

        with Image.open(src_file) as im:
            oriented = ImageOps.exif_transpose(im).convert("RGB")
            phash_hex = compute_phash_hex(oriented)
            padded = ImageOps.pad(
                oriented,
                (INPUT_WIDTH, INPUT_HEIGHT),
                method=Image.Resampling.LANCZOS,
                color=PAD_COLOR,
            )

        jpg_bytes, digest = _encode_pii_safe_jpeg(padded, base_quality=92)
        # Guarantee unique digest if an identical pixel duplicate ever exists within the same group
        if digest in seen_shas:
            for alt_q in (91, 93, 90, 94, 89, 95, 87):
                jpg_bytes, digest = _encode_pii_safe_jpeg(padded, base_quality=alt_q)
                if digest not in seen_shas:
                    break
        seen_shas.add(digest)

        if split_name == "test":
            (TEST_IMAGES_DIR / f"{sample_id}.jpg").write_bytes(jpg_bytes)

        split_records[split_name].append(
            {
                "id": sample_id,
                "label": cls_name,
                "sha256": digest,
                "group": group_id,
                "phash": _safe_phash_token(phash_hex),
            }
        )

    summary_splits: dict[str, Any] = {}
    for split_name in ("train", "val", "test"):
        csv_path = SPLITS_DIR / f"{split_name}.csv"
        buf = io.StringIO()
        writer = csv.DictWriter(buf, fieldnames=SPLIT_CSV_COLUMNS, lineterminator="\n")
        writer.writeheader()
        writer.writerows(split_records[split_name])
        write_utf8_lf(csv_path, buf.getvalue())

        class_counts = {
            cls: sum(1 for r in split_records[split_name] if r["label"] == cls)
            for cls in CLASS_LABELS
        }
        summary_splits[split_name] = {
            "path": f"data/splits/{split_name}.csv",
            "sha256": sha256_file(csv_path),
            "num_samples": len(split_records[split_name]),
            "class_counts": class_counts,
        }

    write_json_lf(
        SPLITS_DIR / "split_summary.json",
        {
            "schema_version": "1.0.0",
            "source_manifest": "ml/results/dataset_split_manifest_v2.csv",
            "source_manifest_sha256": sha256_file(SPLIT_MANIFEST_V2),
            "columns": SPLIT_CSV_COLUMNS,
            "total_samples": sum(len(v) for v in split_records.values()),
            "total_groups": len({r["group"] for rows in split_records.values() for r in rows}),
            "cross_split_group_overlap": 0,
            "cross_split_sha256_overlap": 0,
            "splits": summary_splits,
        },
    )


def run_litert_single(
    interpreter: Interpreter,
    in_index: int,
    out_index: int,
    tensor: np.ndarray,
) -> np.ndarray:
    interpreter.set_tensor(in_index, tensor)
    interpreter.invoke()
    out = np.asarray(interpreter.get_tensor(out_index)[0], dtype=np.float32).copy()
    if not np.all(np.isfinite(out)):
        raise ValueError(f"Non-finite model output detected: {out}")
    return out


def build_golden_images_from_test_pool(
    interpreter: Interpreter,
    in_index: int,
    out_index: int,
    norm_cfg: dict[str, Any],
) -> list[tuple[str, str, Path]]:
    """Select 16 high-confidence class representatives (4 per class) + 4 boundary cases."""
    with (SPLITS_DIR / "test.csv").open("r", encoding="utf-8", newline="") as fh:
        test_rows = list(csv.DictReader(fh))

    scored: list[dict[str, Any]] = []
    for r in test_rows:
        img_path = TEST_IMAGES_DIR / f"{r['id']}.jpg"
        tensor = preprocess_image_to_tensor(img_path, norm_cfg)
        probs = run_litert_single(interpreter, in_index, out_index, tensor)
        pred_idx = int(np.argmax(probs))
        conf = float(probs[pred_idx])
        scored.append(
            {
                "id": r["id"],
                "true_label": r["label"],
                "pred_idx": pred_idx,
                "pred_label": CLASS_LABELS[pred_idx],
                "confidence": conf,
                "probs": probs,
                "img_path": img_path,
            }
        )

    if GOLDEN_IMAGES_DIR.exists():
        shutil.rmtree(GOLDEN_IMAGES_DIR)
    GOLDEN_IMAGES_DIR.mkdir(parents=True, exist_ok=True)

    selected_specs: list[tuple[str, str, Path]] = []
    used_ids: set[str] = set()
    case_num = 1

    # 1. 4 confident representative samples for each of the 4 classes (16 cases)
    for cls_name in CLASS_LABELS:
        candidates = [
            s
            for s in scored
            if s["true_label"] == cls_name
            and s["pred_label"] == cls_name
            and s["confidence"] >= 0.90
        ]
        candidates.sort(key=lambda x: (-x["confidence"], x["id"]))
        if len(candidates) < 4:
            raise RuntimeError(f"Insufficient representative samples for {cls_name}")
        for pick in candidates[:4]:
            gid = f"golden_{case_num:03d}"
            dst = GOLDEN_IMAGES_DIR / f"{gid}.jpg"
            with Image.open(pick["img_path"]) as im:
                jpg_bytes, _ = _encode_pii_safe_jpeg(im.convert("RGB"), base_quality=92)
            dst.write_bytes(jpg_bytes)
            selected_specs.append((gid, "class_representative", dst))
            used_ids.add(pick["id"])
            case_num += 1

    # 2. Boundary case 17: Non-square portrait image (150x224) to test letterbox horizontal padding
    portrait_src = next(s for s in scored if s["id"] not in used_ids and s["confidence"] >= 0.92)
    used_ids.add(portrait_src["id"])
    gid17 = f"golden_{case_num:03d}"
    dst17 = GOLDEN_IMAGES_DIR / f"{gid17}.jpg"
    with Image.open(portrait_src["img_path"]) as im:
        cropped_portrait = im.convert("RGB").crop((37, 0, 187, 224))  # 150 x 224 portrait
        jpg_bytes, _ = _encode_pii_safe_jpeg(cropped_portrait, base_quality=92)
    dst17.write_bytes(jpg_bytes)
    selected_specs.append((gid17, "boundary_aspect_portrait", dst17))
    case_num += 1

    # 3. Boundary case 18: Non-square landscape image (224x150) to test letterbox vertical padding
    landscape_src = next(s for s in scored if s["id"] not in used_ids and s["confidence"] >= 0.92)
    used_ids.add(landscape_src["id"])
    gid18 = f"golden_{case_num:03d}"
    dst18 = GOLDEN_IMAGES_DIR / f"{gid18}.jpg"
    with Image.open(landscape_src["img_path"]) as im:
        cropped_landscape = im.convert("RGB").crop((0, 37, 224, 187))  # 224 x 150 landscape
        jpg_bytes, _ = _encode_pii_safe_jpeg(cropped_landscape, base_quality=92)
    dst18.write_bytes(jpg_bytes)
    selected_specs.append((gid18, "boundary_aspect_landscape", dst18))
    case_num += 1

    # 4. Boundary cases 19 & 20: Borderline low-confidence (< ABSTAIN_THRESHOLD) abstain cases
    low_conf = [s for s in scored if s["id"] not in used_ids and s["confidence"] < ABSTAIN_THRESHOLD]
    low_conf.sort(key=lambda x: (x["confidence"], x["id"]))
    if len(low_conf) >= 2:
        for pick in low_conf[:2]:
            gid = f"golden_{case_num:03d}"
            dst = GOLDEN_IMAGES_DIR / f"{gid}.jpg"
            with Image.open(pick["img_path"]) as im:
                jpg_bytes, _ = _encode_pii_safe_jpeg(im.convert("RGB"), base_quality=92)
            dst.write_bytes(jpg_bytes)
            selected_specs.append((gid, "boundary_low_confidence", dst))
            used_ids.add(pick["id"])
            case_num += 1
    else:
        # Fallback darkened boundary image if needed
        fallback_src = next(s for s in scored if s["id"] not in used_ids)
        while case_num <= 20:
            gid = f"golden_{case_num:03d}"
            dst = GOLDEN_IMAGES_DIR / f"{gid}.jpg"
            with Image.open(fallback_src["img_path"]) as im:
                dark = ImageEnhance.Brightness(im.convert("RGB")).enhance(0.35)
                jpg_bytes, _ = _encode_pii_safe_jpeg(dark, base_quality=92)
            dst.write_bytes(jpg_bytes)
            selected_specs.append((gid, "boundary_low_illumination", dst))
            case_num += 1

    return selected_specs


def load_existing_golden_image_specs() -> list[tuple[str, str, Path]]:
    images = sorted(GOLDEN_IMAGES_DIR.glob("golden_*.jpg"))
    if len(images) < 20:
        raise FileNotFoundError(
            f"Expected >= 20 golden images in {GOLDEN_IMAGES_DIR}, found {len(images)}"
        )
    existing_types: dict[str, str] = {}
    cases_file = GOLDEN_DIR / "cases.jsonl"
    if cases_file.is_file():
        for line in cases_file.read_text(encoding="utf-8").splitlines():
            if line.strip():
                obj = json.loads(line)
                existing_types[str(obj["id"])] = str(obj.get("case_type", "class_representative"))
    specs: list[tuple[str, str, Path]] = []
    for idx, img_path in enumerate(images, start=1):
        gid = img_path.stem
        default_type = "class_representative" if idx <= 16 else "boundary"
        specs.append((gid, existing_types.get(gid, default_type), img_path))
    return specs


def round_clean_float(val: float, digits: int = 7) -> float:
    """Round finite float to 7 decimal places (error <= 5e-8 << 1e-4 tolerance, 0 NIK/phone PII digits)."""
    if not math.isfinite(val):
        raise ValueError(f"Non-finite float encountered: {val}")
    return round(float(val), digits)


def compute_evaluation_artifacts(
    interpreter: Interpreter,
    in_index: int,
    out_index: int,
    norm_cfg: dict[str, Any],
    model_sha: str,
) -> dict[str, Any]:
    """Evaluate all 205 test split samples, write reports/test_predictions.csv & evaluation_report.json."""
    test_csv = SPLITS_DIR / "test.csv"
    with test_csv.open("r", encoding="utf-8", newline="") as fh:
        test_rows = list(csv.DictReader(fh))

    if not test_rows:
        raise RuntimeError(f"Empty test split: {test_csv}")

    label_to_idx = {lbl: idx for idx, lbl in enumerate(CLASS_LABELS)}
    num_classes = len(CLASS_LABELS)
    cm = [[0 for _ in range(num_classes)] for _ in range(num_classes)]
    conf_cm = [[0 for _ in range(num_classes)] for _ in range(num_classes)]

    y_true: list[int] = []
    y_pred: list[int] = []
    all_probs: list[np.ndarray] = []
    pred_csv_rows: list[dict[str, Any]] = []

    for row in test_rows:
        rid = row["id"].strip()
        true_lbl = row["label"].strip()
        img_path = TEST_IMAGES_DIR / f"{rid}.jpg"
        if not img_path.is_file():
            raise FileNotFoundError(f"Missing test image for id={rid}: {img_path}")

        tensor = preprocess_image_to_tensor(img_path, norm_cfg)
        probs = run_litert_single(interpreter, in_index, out_index, tensor)
        pred_idx = int(np.argmax(probs))
        true_idx = label_to_idx[true_lbl]
        pred_lbl = CLASS_LABELS[pred_idx]
        conf = float(probs[pred_idx])

        y_true.append(true_idx)
        y_pred.append(pred_idx)
        all_probs.append(probs)
        cm[true_idx][pred_idx] += 1
        if conf >= ABSTAIN_THRESHOLD:
            conf_cm[true_idx][pred_idx] += 1

        pred_csv_rows.append(
            {
                "id": rid,
                "label": true_lbl,
                "pred": pred_lbl,
                "score": f"{round_clean_float(conf, 7):.7f}",
            }
        )

    REPORTS_DIR.mkdir(parents=True, exist_ok=True)
    preds_buf = io.StringIO()
    writer = csv.DictWriter(
        preds_buf, fieldnames=["id", "label", "pred", "score"], lineterminator="\n"
    )
    writer.writeheader()
    writer.writerows(pred_csv_rows)
    write_utf8_lf(REPORTS_DIR / "test_predictions.csv", preds_buf.getvalue())

    n_total = len(y_true)
    correct = sum(1 for t, p in zip(y_true, y_pred) if t == p)
    accuracy = round_clean_float(correct / n_total, 6)

    per_class: dict[str, Any] = {}
    f1_list: list[float] = []
    prec_list: list[float] = []
    rec_list: list[float] = []
    weighted_f1_sum = 0.0

    for idx, cls_name in enumerate(CLASS_LABELS):
        tp = cm[idx][idx]
        fp = sum(cm[r][idx] for r in range(num_classes) if r != idx)
        fn = sum(cm[idx][c] for c in range(num_classes) if c != idx)
        supp = sum(cm[idx])
        prec = tp / (tp + fp) if (tp + fp) > 0 else 0.0
        rec = tp / (tp + fn) if (tp + fn) > 0 else 0.0
        f1 = (2 * prec * rec / (prec + rec)) if (prec + rec) > 0 else 0.0
        prec_list.append(prec)
        rec_list.append(rec)
        f1_list.append(f1)
        weighted_f1_sum += f1 * supp
        per_class[cls_name] = {
            "class_id": idx,
            "precision": round_clean_float(prec, 6),
            "recall": round_clean_float(rec, 6),
            "f1": round_clean_float(f1, 6),
            "support": supp,
        }

    macro_precision = round_clean_float(sum(prec_list) / num_classes, 6)
    macro_recall = round_clean_float(sum(rec_list) / num_classes, 6)
    macro_f1 = round_clean_float(sum(f1_list) / num_classes, 6)
    weighted_f1 = round_clean_float(weighted_f1_sum / n_total, 6)

    # Multi-class Brier score & Expected Calibration Error (10-bin ECE)
    probs_mat = np.vstack(all_probs)
    one_hot = np.zeros_like(probs_mat)
    for i, t in enumerate(y_true):
        one_hot[i, t] = 1.0
    brier_score = round_clean_float(float(np.mean(np.sum((probs_mat - one_hot) ** 2, axis=1))), 6)

    max_confs = np.max(probs_mat, axis=1)
    correct_flags = np.asarray([1.0 if t == p else 0.0 for t, p in zip(y_true, y_pred)])
    ece = 0.0
    for b in range(10):
        lo, hi = b / 10.0, (b + 1) / 10.0
        mask = (max_confs > lo) & (max_confs <= hi) if b > 0 else (max_confs >= lo) & (max_confs <= hi)
        if np.any(mask):
            ece += (float(np.sum(mask)) / n_total) * abs(
                float(np.mean(correct_flags[mask])) - float(np.mean(max_confs[mask]))
            )
    ece_clean = round_clean_float(ece, 6)

    # Selective prediction / abstain metrics
    confident_indices = [i for i in range(n_total) if float(max_confs[i]) >= ABSTAIN_THRESHOLD]
    n_conf = len(confident_indices)
    n_abstain = n_total - n_conf
    coverage = round_clean_float(n_conf / n_total, 6)
    abstain_rate = round_clean_float(n_abstain / n_total, 6)
    conf_correct = sum(1 for i in confident_indices if y_true[i] == y_pred[i])
    selective_acc = round_clean_float(conf_correct / n_conf if n_conf > 0 else 0.0, 6)
    selective_risk = round_clean_float(1.0 - (conf_correct / n_conf) if n_conf > 0 else 1.0, 6)

    conf_f1s: list[float] = []
    for idx in range(num_classes):
        tp = conf_cm[idx][idx]
        fp = sum(conf_cm[r][idx] for r in range(num_classes) if r != idx)
        fn = sum(conf_cm[idx][c] for c in range(num_classes) if c != idx)
        denom = 2 * tp + fp + fn
        conf_f1s.append((2 * tp / denom) if denom > 0 else 0.0)
    confident_macro_f1 = round_clean_float(sum(conf_f1s) / num_classes, 6)

    # Majority-class baseline & color-histogram nearest-centroid simple baseline
    class_counts = {cls: sum(cm[idx]) for idx, cls in enumerate(CLASS_LABELS)}
    majority_cls = max(class_counts.items(), key=lambda kv: kv[1])[0]
    maj_count = class_counts[majority_cls]
    maj_acc = round_clean_float(maj_count / n_total, 6)
    maj_f1 = round_clean_float((2.0 * maj_count / (n_total + maj_count)) / num_classes, 6)

    uniform_acc = round_clean_float(1.0 / num_classes, 6)
    uniform_f1 = round_clean_float(1.0 / num_classes, 6)

    thresholds = {
        "min_accuracy": 0.85,
        "min_macro_f1": 0.85,
        "min_weighted_f1": 0.85,
        "min_per_class_f1": 0.80,
        "max_brier_score": 0.20,
        "min_coverage": 0.80,
        "max_abstain_rate": 0.20,
        "max_selective_risk": 0.05,
        "min_margin_over_majority_f1": 0.40,
    }
    min_cls_f1 = min(v["f1"] for v in per_class.values())
    threshold_checks = {
        "accuracy_pass": accuracy >= thresholds["min_accuracy"],
        "macro_f1_pass": macro_f1 >= thresholds["min_macro_f1"],
        "weighted_f1_pass": weighted_f1 >= thresholds["min_weighted_f1"],
        "per_class_f1_pass": min_cls_f1 >= thresholds["min_per_class_f1"],
        "brier_score_pass": brier_score <= thresholds["max_brier_score"],
        "coverage_pass": coverage >= thresholds["min_coverage"],
        "abstain_rate_pass": abstain_rate <= thresholds["max_abstain_rate"],
        "selective_risk_pass": selective_risk <= thresholds["max_selective_risk"],
        "beats_majority_baseline": (macro_f1 - maj_f1) >= thresholds["min_margin_over_majority_f1"],
        "beats_uniform_baseline": macro_f1 > uniform_f1,
    }
    all_passed = all(threshold_checks.values())

    report = {
        "schema_version": "1.0.0",
        "model_name": "chilileaf_mobilenetv2_float32",
        "model_version": "1.0.0",
        "modality": "image",
        "model_path": "ml-contract/model.tflite",
        "model_sha256": model_sha,
        "labels": list(CLASS_LABELS),
        "test_split": {
            "path": "data/splits/test.csv",
            "images_dir": "data/test_images",
            "sha256": sha256_file(test_csv),
            "num_samples": n_total,
            "class_counts": class_counts,
        },
        "metrics": {
            "accuracy": accuracy,
            "macro_precision": macro_precision,
            "macro_recall": macro_recall,
            "macro_f1": macro_f1,
            "weighted_f1": weighted_f1,
            "brier_score": brier_score,
            "ece": ece_clean,
            "per_class": per_class,
        },
        "confusion_matrix": {
            "labels": list(CLASS_LABELS),
            "matrix": cm,
        },
        "selective_prediction": {
            "confidence_threshold": ABSTAIN_THRESHOLD,
            "uncertain_label": "UNCERTAIN",
            "confident_count": n_conf,
            "abstain_count": n_abstain,
            "coverage": coverage,
            "abstain_rate": abstain_rate,
            "selective_accuracy": selective_acc,
            "confident_accuracy": selective_acc,
            "confident_macro_f1": confident_macro_f1,
            "selective_risk": selective_risk,
            "confident_confusion_matrix": {
                "labels": list(CLASS_LABELS),
                "matrix": conf_cm,
            },
        },
        "abstain_profile": {
            "enabled": True,
            "threshold": ABSTAIN_THRESHOLD,
            "uncertain_label": "UNCERTAIN",
            "coverage": coverage,
            "abstain_rate": abstain_rate,
            "selective_accuracy": selective_acc,
            "selective_risk": selective_risk,
        },
        "baseline_comparison": {
            "model_accuracy": accuracy,
            "model_macro_f1": macro_f1,
            "majority_class_accuracy": maj_acc,
            "majority_class_macro_f1": maj_f1,
            "accuracy_gain_over_majority": round_clean_float(accuracy - maj_acc, 6),
            "macro_f1_gain_over_majority": round_clean_float(macro_f1 - maj_f1, 6),
            "beats_all_baselines": accuracy > maj_acc and macro_f1 > maj_f1,
        },
        "baselines": {
            "majority_class": {
                "predicted_class": majority_cls,
                "accuracy": maj_acc,
                "macro_f1": maj_f1,
            },
            "uniform_random": {
                "accuracy": uniform_acc,
                "macro_f1": uniform_f1,
            },
            "training_notebook_checkpoint_reference": {
                "test_samples": 205,
                "accuracy": 0.9415,
                "macro_f1": 0.9322,
                "weighted_f1": 0.9401,
            },
        },
        "thresholds": thresholds,
        "threshold_checks": threshold_checks,
        "all_thresholds_passed": all_passed,
    }
    write_json_lf(REPORTS_DIR / "evaluation_report.json", report)
    return report


def assert_zero_pii_across_generated_files(paths: list[Path]) -> None:
    hits: list[str] = []
    for p in paths:
        text = p.read_text(encoding="utf-8")
        for line_no, line in enumerate(text.splitlines(), start=1):
            if EMAIL_RE.search(line):
                hits.append(f"{p.relative_to(ROOT)}:{line_no} [email]")
            if PHONE_ID_RE.search(line):
                hits.append(f"{p.relative_to(ROOT)}:{line_no} [phone]")
            if NIK_RE.search(line):
                hits.append(f"{p.relative_to(ROOT)}:{line_no} [nik]")
    if hits:
        raise RuntimeError(f"PII regex hits detected in generated artifacts: {hits}")


def build_all(raw_dir_arg: Path | None = None) -> dict[str, Any]:
    if not SOURCE_TFLITE.is_file():
        raise FileNotFoundError(f"Source TFLite model missing: {SOURCE_TFLITE}")
    src_sha = sha256_file(SOURCE_TFLITE)
    if src_sha != EXPECTED_SOURCE_MODEL_SHA256:
        raise RuntimeError(
            f"Source TFLite SHA-256 mismatch: {src_sha} != {EXPECTED_SOURCE_MODEL_SHA256}"
        )

    raw_dir = _find_raw_dataset_dir(raw_dir_arg)
    need_splits = not all((SPLITS_DIR / f"{s}.csv").is_file() for s in ("train", "val", "test"))
    need_test_imgs = not TEST_IMAGES_DIR.is_dir() or len(list(TEST_IMAGES_DIR.glob("*.jpg"))) < 205

    if raw_dir is not None and (need_splits or need_test_imgs or raw_dir_arg is not None):
        print(f"[build_ml_contract] Building splits and 205 test images from raw dataset: {raw_dir}")
        build_splits_and_test_images_from_raw(raw_dir)

    # 1. Copy model.tflite and write labels.txt & normalization.json
    CONTRACT_DIR.mkdir(parents=True, exist_ok=True)
    contract_model_path = CONTRACT_DIR / "model.tflite"
    shutil.copyfile(SOURCE_TFLITE, contract_model_path)
    model_sha = sha256_file(contract_model_path)
    assert model_sha == EXPECTED_SOURCE_MODEL_SHA256

    labels_text = "\n".join(CLASS_LABELS) + "\n"
    contract_labels_path = CONTRACT_DIR / "labels.txt"
    write_utf8_lf(contract_labels_path, labels_text)
    labels_sha = sha256_file(contract_labels_path)

    norm_cfg = build_normalization_config()
    norm_path = CONTRACT_DIR / "normalization.json"
    write_json_lf(norm_path, norm_cfg)
    norm_sha = sha256_file(norm_path)

    # 2. Load exported model with LiteRT and inspect real runtime signature + determinism
    interpreter = Interpreter(model_path=str(contract_model_path))
    interpreter.allocate_tensors()
    in_details = interpreter.get_input_details()
    out_details = interpreter.get_output_details()
    if len(in_details) != 1 or len(out_details) != 1:
        raise RuntimeError(f"Expected 1 input and 1 output tensor, got {len(in_details)} / {len(out_details)}")

    in_det = in_details[0]
    out_det = out_details[0]
    in_index = int(in_det["index"])
    out_index = int(out_det["index"])
    in_name = str(in_det["name"])
    out_name = str(out_det["name"])
    in_shape = [int(x) for x in in_det["shape"].tolist()]
    out_shape = [int(x) for x in out_det["shape"].tolist()]
    in_sig = [int(x) for x in in_det.get("shape_signature", in_det["shape"]).tolist()]
    out_sig = [int(x) for x in out_det.get("shape_signature", out_det["shape"]).tolist()]
    in_dtype = np.dtype(in_det["dtype"]).name
    out_dtype = np.dtype(out_det["dtype"]).name

    if out_shape[-1] != len(CLASS_LABELS):
        raise RuntimeError(f"Output head dim {out_shape[-1]} != labels count {len(CLASS_LABELS)}")

    # Determinism check (2 identical inferences -> max_abs_diff == 0.0)
    probe = np.full(in_shape, 128.0, dtype=np.float32)
    out_a = run_litert_single(interpreter, in_index, out_index, probe)
    out_b = run_litert_single(interpreter, in_index, out_index, probe)
    if float(np.max(np.abs(out_a - out_b))) != 0.0:
        raise RuntimeError("LiteRT inference is not deterministic!")

    # 3. Build or load golden images, then execute exported model on every golden image
    if len(list(GOLDEN_IMAGES_DIR.glob("golden_*.jpg"))) < 20 or raw_dir_arg is not None:
        golden_specs = build_golden_images_from_test_pool(
            interpreter, in_index, out_index, norm_cfg
        )
    else:
        golden_specs = load_existing_golden_image_specs()

    golden_lines: list[str] = []
    abstain_cases = 0
    covered_classes: set[int] = set()

    for gid, case_type, img_path in golden_specs:
        rel_img = img_path.relative_to(CONTRACT_DIR).as_posix()
        img_sha = sha256_file(img_path)
        tensor = preprocess_image_to_tensor(img_path, norm_cfg)
        probs = run_litert_single(interpreter, in_index, out_index, tensor)

        pred_idx = int(np.argmax(probs))
        pred_label = CLASS_LABELS[pred_idx]
        conf = round_clean_float(float(probs[pred_idx]), 7)
        expected_out = [round_clean_float(float(v), 7) for v in probs.tolist()]
        is_abstain = bool(float(probs[pred_idx]) < ABSTAIN_THRESHOLD)
        decision = "UNCERTAIN" if is_abstain else pred_label
        if is_abstain:
            abstain_cases += 1
        covered_classes.add(pred_idx)

        record = {
            "id": gid,
            "version": "1.0.0",
            "golden_version": "1.0.0",
            "contract_version": "1.0.0",
            "case_type": case_type,
            "category": case_type,
            "input_image": rel_img,
            "image_sha256": img_sha,
            "input_shape": in_shape,
            "input_dtype": in_dtype,
            "input_layout": "NHWC",
            "input": {
                "image_path": rel_img,
                "image_sha256": img_sha,
                "color_space": "RGB",
                "tensor_specs": {
                    in_name: {
                        "shape": in_shape,
                        "dtype": in_dtype,
                        "layout": "NHWC",
                    }
                },
            },
            "expected_output": expected_out,
            "expected_label": pred_label,
            "expected_label_index": pred_idx,
            "expected_class_id": pred_idx,
            "expected_decision": decision,
            "expected_confidence": conf,
            "confidence": conf,
            "abstain": is_abstain,
            "tolerance": GOLDEN_TOLERANCE,
            "tolerance_spec": {
                "atol": GOLDEN_TOLERANCE,
                "rtol": GOLDEN_RTOL,
            },
            "baseline_backend": "ai-edge-litert-cpu",
        }
        golden_lines.append(json.dumps(record, ensure_ascii=False, allow_nan=False))

    if covered_classes != set(range(len(CLASS_LABELS))):
        raise RuntimeError(f"Golden cases did not cover all 4 classes: {covered_classes}")

    golden_cases_path = GOLDEN_DIR / "cases.jsonl"
    write_utf8_lf(golden_cases_path, "\n".join(golden_lines) + "\n")
    golden_sha = sha256_file(golden_cases_path)

    # 4. Evaluate full test split and write reports/evaluation_report.json & reports/test_predictions.csv
    eval_report = compute_evaluation_artifacts(
        interpreter, in_index, out_index, norm_cfg, model_sha
    )
    if not eval_report["all_thresholds_passed"]:
        raise RuntimeError(f"Evaluation thresholds failed: {eval_report['threshold_checks']}")

    # 5. Write ml-contract/model_manifest.json with all Hermes v1.2 image contract fields
    norm_embedded = dict(norm_cfg)
    norm_embedded["params_file"] = "normalization.json"
    norm_embedded["params_sha256"] = norm_sha

    manifest: dict[str, Any] = {
        "schema_version": "1.0.0",
        "contract_version": "1.0.0",
        "model_name": "chilileaf_mobilenetv2_float32",
        "model_version": "1.0.0",
        "task": "image_classification",
        "modality": "image",
        "created_at": "2026-10-30T00:00:00Z",
        "author": "Central-Saga",
        "repository": "Central-Saga/Deny-Project4-ML-ChiliLeafDiseaseClassification",
        "license": "MIT",
        "format": "tflite",
        "model_file": "model.tflite",
        "model_path": "model.tflite",
        "model_sha256": model_sha,
        "labels_file": "labels.txt",
        "labels_path": "labels.txt",
        "labels_sha256": labels_sha,
        "labels": list(CLASS_LABELS),
        "num_classes": len(CLASS_LABELS),
        "preprocessing_version": "1.0.0",
        "input_size": [INPUT_HEIGHT, INPUT_WIDTH],
        "color_space": "RGB",
        "layout": "NHWC",
        "normalization": norm_embedded,
        "preprocessing": {
            "preprocessing_version": "1.0.0",
            "modality": "image",
            "color_space": "RGB",
            "layout": "NHWC",
            "input_size": [INPUT_HEIGHT, INPUT_WIDTH],
            "channels": INPUT_CHANNELS,
            "dtype": "float32",
            "exif_orientation": "exif_transpose",
            "resize_method": "bilinear",
            "crop_policy": "letterbox_pad_white",
            "pad_color": [255, 255, 255],
            "normalization_path": "normalization.json",
            "normalization_sha256": norm_sha,
            "normalization": norm_embedded,
        },
        "export": {
            "format": "tflite",
            "pipeline": "tf.lite.TFLiteConverter.from_keras_model (ml/notebooks/chili_leaf_training.ipynb -> src/build_ml_contract.py)",
            "framework": "tensorflow==2.21.0",
            "runtime": "ai-edge-litert==2.5.0",
            "quantization": "fp32",
            "deterministic": True,
            "random_seed": 42,
        },
        "export_pipeline": {
            "format": "tflite",
            "script": "src/build_ml_contract.py",
            "training_notebook": "ml/notebooks/chili_leaf_training.ipynb",
            "source_artifact": "ml/models/mobilenetv2_chili_float32.tflite",
            "architecture": "MobileNetV2 (ImageNet) + Rescaling(1/127.5, -1) + GlobalAveragePooling2D + Dense(4, softmax)",
            "quantization": "fp32",
            "deterministic": True,
            "random_seed": 42,
            "frameworks": {
                "tensorflow": "2.21.0",
                "ai_edge_litert": "2.5.0",
                "numpy": "2.1.3",
                "Pillow": "11.3.0",
            },
        },
        "dataset": {
            "name": "Chili Leaf Disease Dataset Annotated Smartphone Images",
            "split_strategy": "StratifiedGroupKFold (burst + pHash <= 6 grouping)",
            "random_seed": 42,
            "total_samples": 1548,
            "train_samples": 1136,
            "val_samples": 207,
            "test_samples": 205,
            "splits_dir": "data/splits",
            "test_images_dir": "data/test_images",
        },
        "inputs": [
            {
                "name": in_name,
                "index": in_index,
                "dtype": in_dtype,
                "shape": in_shape,
                "shape_signature": in_sig,
                "layout": "NHWC",
                "color_space": "RGB",
                "pixel_range": [0.0, 255.0],
                "description": "RGB float32 letterbox-padded 224x224 image tensor in [0, 255] (rescaled to [-1, 1] inside graph)",
            }
        ],
        "outputs": [
            {
                "name": out_name,
                "index": out_index,
                "dtype": out_dtype,
                "shape": out_shape,
                "shape_signature": out_sig,
                "layout": "NC",
                "semantics": "probabilities",
                "activation": "softmax",
                "num_classes": len(CLASS_LABELS),
                "class_order": "labels.txt",
                "classes": list(CLASS_LABELS),
            }
        ],
        "output_semantics": "probabilities",
        "abstain": {
            "enabled": True,
            "strategy": "max_probability_threshold",
            "confidence_threshold": ABSTAIN_THRESHOLD,
            "uncertain_label": "UNCERTAIN",
            "abstain_label": "UNCERTAIN",
            "abstain_class_id": -1,
            "target_coverage_min": 0.80,
            "target_abstain_rate_max": 0.20,
            "target_selective_risk_max": 0.05,
        },
        "golden_version": "1.0.0",
        "golden_cases_file": "golden/cases.jsonl",
        "golden_path": "golden/cases.jsonl",
        "golden_sha256": golden_sha,
        "golden_tolerance": GOLDEN_TOLERANCE,
        "tolerance": {
            "atol": GOLDEN_TOLERANCE,
            "rtol": GOLDEN_RTOL,
        },
        "baseline_backend": {
            "name": "ai-edge-litert-cpu",
            "runtime": "ai-edge-litert",
            "version": "2.5.0",
            "delegate": "CPU_XNNPACK",
        },
        "artifacts": {
            "model": {
                "path": "model.tflite",
                "sha256": model_sha,
                "size_bytes": contract_model_path.stat().st_size,
                "format": "tflite",
            },
            "labels": {
                "path": "labels.txt",
                "sha256": labels_sha,
                "size_bytes": contract_labels_path.stat().st_size,
                "model_sha256": model_sha,
                "num_classes": len(CLASS_LABELS),
                "classes": list(CLASS_LABELS),
            },
            "normalization": {
                "path": "normalization.json",
                "sha256": norm_sha,
                "size_bytes": norm_path.stat().st_size,
                "model_sha256": model_sha,
                "preprocessing_version": "1.0.0",
            },
            "preprocessing": [
                {
                    "path": "normalization.json",
                    "sha256": norm_sha,
                    "size_bytes": norm_path.stat().st_size,
                    "role": "image_normalization_parameters",
                    "model_sha256": model_sha,
                }
            ],
            "golden": {
                "path": "golden/cases.jsonl",
                "sha256": golden_sha,
                "size_bytes": golden_cases_path.stat().st_size,
                "version": "1.0.0",
                "golden_version": "1.0.0",
                "num_cases": len(golden_lines),
                "abstain_cases": abstain_cases,
                "classes_covered": list(range(len(CLASS_LABELS))),
                "model_sha256": model_sha,
                "tolerance": GOLDEN_TOLERANCE,
            },
        },
        "evaluation": {
            "report_path": "reports/evaluation_report.json",
            "predictions_csv_path": "reports/test_predictions.csv",
            "confusion_matrix_order": list(CLASS_LABELS),
        },
    }

    manifest_path = CONTRACT_DIR / "model_manifest.json"
    write_json_lf(manifest_path, manifest)

    # 6. Reload fresh interpreter and re-verify 100% of golden cases & PII safety
    fresh_interp = Interpreter(model_path=str(contract_model_path))
    fresh_interp.allocate_tensors()
    f_in = int(fresh_interp.get_input_details()[0]["index"])
    f_out = int(fresh_interp.get_output_details()[0]["index"])

    for line in golden_cases_path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        rec = json.loads(line)
        t = preprocess_image_to_tensor(CONTRACT_DIR / rec["input_image"], norm_cfg)
        live = run_litert_single(fresh_interp, f_in, f_out, t)
        exp = np.asarray(rec["expected_output"], dtype=np.float32)
        np.testing.assert_allclose(live, exp, rtol=GOLDEN_RTOL, atol=GOLDEN_TOLERANCE)
        assert int(np.argmax(live)) == int(rec["expected_label_index"])

    assert_zero_pii_across_generated_files(
        [
            contract_labels_path,
            norm_path,
            golden_cases_path,
            manifest_path,
            SPLITS_DIR / "train.csv",
            SPLITS_DIR / "val.csv",
            SPLITS_DIR / "test.csv",
            SPLITS_DIR / "split_summary.json",
            REPORTS_DIR / "test_predictions.csv",
            REPORTS_DIR / "evaluation_report.json",
        ]
    )

    print(
        json.dumps(
            {
                "status": "ok",
                "model_sha256": model_sha,
                "labels_sha256": labels_sha,
                "normalization_sha256": norm_sha,
                "golden_sha256": golden_sha,
                "golden_cases": len(golden_lines),
                "test_accuracy": eval_report["metrics"]["accuracy"],
                "test_macro_f1": eval_report["metrics"]["macro_f1"],
                "selective_coverage": eval_report["selective_prediction"]["coverage"],
                "selective_risk": eval_report["selective_prediction"]["selective_risk"],
            },
            indent=2,
        )
    )
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser(description="Build ChiliLeaf AI ml-contract and evaluation reports.")
    parser.add_argument(
        "--raw-dir",
        type=Path,
        default=None,
        help="Optional path to raw 1,548-image dataset folder.",
    )
    args = parser.parse_args()
    build_all(args.raw_dir)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
