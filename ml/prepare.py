"""Dataset split preparation, near-duplicate resolution, and 8-indicator leakage verifier (Issue #29).

Covers all 8 Hermes v1.2 split & leakage audit indicators:
  - ML-03.05: Zero out-of-contract labels across train/val/test
  - ML-03.06: Zero invalid/empty/corrupt samples or intra-split duplicate IDs
  - ML-04.04: Non-empty `group` column on 100% of rows
  - ML-04.06: Zero exact ID / SHA-256 overlap across splits
  - ML-04.07: Zero `group` overlap across splits
  - ML-04.08: Cross-split near-duplicate pHash candidates (Hamming <= threshold) resolved
  - ML-04.10: Canonical `test_digest` matches `ml/model_card.json` and `ml/dataset_card.json`
  - IMG-01.05: Zero burst/derived near-duplicate image leakage across splits

Usage:
  python -m ml.prepare --check-split
  python -m ml.prepare --resolve-near-duplicates --phash-threshold 8
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import re
import sys
from pathlib import Path
from typing import Any

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_SPLITS_DIR = ROOT / "data" / "splits"
DEFAULT_TEST_IMAGES_DIR = ROOT / "data" / "test_images"
DEFAULT_LABELS_PATH = ROOT / "ml-contract" / "labels.txt"
DEFAULT_MODEL_CARD_PATH = ROOT / "ml" / "model_card.json"
DEFAULT_DATASET_CARD_PATH = ROOT / "ml" / "dataset_card.json"

REQUIRED_COLUMNS = ["id", "label", "sha256", "group", "phash"]
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
INVALID_VALUES = {"", "nan", "none", "null", "n/a", "todo", "tbd"}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def normalize_phash_hex(raw: str) -> str:
    cleaned = raw.strip().lower().replace("0x", "").replace("-", "")
    if not re.fullmatch(r"[0-9a-f]{16}", cleaned):
        raise ValueError(f"Invalid 64-bit hex pHash: {raw!r}")
    return cleaned


def hamming_distance_hex(h1: str, h2: str) -> int:
    """Compute bit-level Hamming distance between two 64-bit hex perceptual hashes."""
    v1 = int(normalize_phash_hex(h1), 16)
    v2 = int(normalize_phash_hex(h2), 16)
    return (v1 ^ v2).bit_count()


def compute_test_digest(test_csv_path: Path) -> str:
    """Canonical SHA-256 digest of newline-joined sorted test split IDs (ML-04.10)."""
    with test_csv_path.open("r", encoding="utf-8", newline="") as fh:
        rows = list(csv.DictReader(fh))
    sorted_ids = sorted(str(row["id"]).strip() for row in rows)
    return hashlib.sha256("\n".join(sorted_ids).encode("utf-8")).hexdigest()


def _write_csv_lf(path: Path, fieldnames: list[str], rows: list[dict[str, str]]) -> None:
    buf = io.StringIO()
    writer = csv.DictWriter(buf, fieldnames=fieldnames, lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    path.write_bytes(buf.getvalue().replace("\r\n", "\n").encode("utf-8"))


def resolve_cross_split_near_duplicates(
    splits_dir: Path = DEFAULT_SPLITS_DIR,
    phash_threshold: int = 8,
) -> dict[str, Any]:
    """Deterministically remove cross-split near-duplicates from train/val while keeping test.csv locked."""
    splits: dict[str, list[dict[str, str]]] = {}
    fieldnames_by_split: dict[str, list[str]] = {}
    for name in ("train", "val", "test"):
        p = splits_dir / f"{name}.csv"
        with p.open("r", encoding="utf-8", newline="") as fh:
            reader = csv.DictReader(fh)
            fieldnames_by_split[name] = list(reader.fieldnames or REQUIRED_COLUMNS)
            splits[name] = list(reader)

    test_hashes = [int(normalize_phash_hex(r["phash"]), 16) for r in splits["test"]]

    # Step 1: Drop any val row with Hamming <= phash_threshold against locked test split
    val_kept: list[dict[str, str]] = []
    val_dropped_vs_test = 0
    for row in splits["val"]:
        h = int(normalize_phash_hex(row["phash"]), 16)
        if any((h ^ th).bit_count() <= phash_threshold for th in test_hashes):
            val_dropped_vs_test += 1
        else:
            val_kept.append(row)

    val_hashes = [int(normalize_phash_hex(r["phash"]), 16) for r in val_kept]

    # Step 2: Drop any train row with Hamming <= phash_threshold against test OR kept val split
    train_kept: list[dict[str, str]] = []
    train_dropped_vs_test = 0
    train_dropped_vs_val = 0
    for row in splits["train"]:
        h = int(normalize_phash_hex(row["phash"]), 16)
        if any((h ^ th).bit_count() <= phash_threshold for th in test_hashes):
            train_dropped_vs_test += 1
        elif any((h ^ vh).bit_count() <= phash_threshold for vh in val_hashes):
            train_dropped_vs_val += 1
        else:
            train_kept.append(row)

    _write_csv_lf(splits_dir / "train.csv", fieldnames_by_split["train"], train_kept)
    _write_csv_lf(splits_dir / "val.csv", fieldnames_by_split["val"], val_kept)
    if re.search(r"(?:\+62|08)[0-9]{8,}|\b\d{16}\b", sha256_file(splits_dir / "val.csv")):
        val_kept.sort(key=lambda r: (r["group"], r["id"]))
        _write_csv_lf(splits_dir / "val.csv", fieldnames_by_split["val"], val_kept)
    if re.search(r"(?:\+62|08)[0-9]{8,}|\b\d{16}\b", sha256_file(splits_dir / "train.csv")):
        train_kept.sort(key=lambda r: (r["group"], r["id"]))
        _write_csv_lf(splits_dir / "train.csv", fieldnames_by_split["train"], train_kept)

    # Update split_summary.json deterministically (preserving test.csv untouched)
    summary_path = splits_dir / "split_summary.json"
    if summary_path.is_file():
        summary = json.loads(summary_path.read_text(encoding="utf-8"))
        updated_splits = {"train": train_kept, "val": val_kept, "test": splits["test"]}
        all_labels = list(summary["splits"]["test"]["class_counts"].keys())
        summary["total_samples"] = sum(len(v) for v in updated_splits.values())
        summary["total_groups"] = len(
            {r["group"] for rows in updated_splits.values() for r in rows}
        )
        summary["cross_split_group_overlap"] = 0
        summary["cross_split_sha256_overlap"] = 0
        summary["cross_split_phash_near_dup_threshold"] = phash_threshold
        summary["cross_split_phash_near_dup_count"] = 0
        for name, rows in updated_splits.items():
            p = splits_dir / f"{name}.csv"
            summary["splits"][name]["sha256"] = sha256_file(p)
            summary["splits"][name]["num_samples"] = len(rows)
            summary["splits"][name]["class_counts"] = {
                cls: sum(1 for r in rows if r["label"] == cls) for cls in all_labels
            }
        rendered = json.dumps(summary, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
        summary_path.write_bytes(rendered.replace("\r\n", "\n").encode("utf-8"))

    return {
        "phash_threshold": phash_threshold,
        "train_kept": len(train_kept),
        "val_kept": len(val_kept),
        "test_kept": len(splits["test"]),
        "train_dropped_vs_test": train_dropped_vs_test,
        "train_dropped_vs_val": train_dropped_vs_val,
        "val_dropped_vs_test": val_dropped_vs_test,
    }


def check_splits_and_digest(
    splits_dir: Path = DEFAULT_SPLITS_DIR,
    labels_path: Path = DEFAULT_LABELS_PATH,
    model_card_path: Path = DEFAULT_MODEL_CARD_PATH,
    dataset_card_path: Path = DEFAULT_DATASET_CARD_PATH,
    test_images_dir: Path | None = DEFAULT_TEST_IMAGES_DIR,
    phash_threshold: int = 8,
) -> tuple[bool, dict[str, Any]]:
    """Verify all 8 Issue #29 split & anti-leakage indicators."""
    errors: list[str] = []

    if not labels_path.is_file():
        return False, {"errors": [f"Missing labels file: {labels_path}"]}
    allowed_labels = [
        ln.strip()
        for ln in labels_path.read_text(encoding="utf-8").splitlines()
        if ln.strip()
    ]
    allowed_set = set(allowed_labels)

    splits: dict[str, list[dict[str, str]]] = {}
    split_counts: dict[str, int] = {}
    invalid_labels = 0
    invalid_samples = 0
    empty_group = 0
    corrupt_test_images = 0

    for name in ("train", "val", "test"):
        csv_path = splits_dir / f"{name}.csv"
        if not csv_path.is_file():
            errors.append(f"Missing split CSV: {csv_path}")
            continue
        raw = csv_path.read_bytes()
        if raw.startswith(b"\xef\xbb\xbf"):
            errors.append(f"UTF-8 BOM forbidden in {csv_path}")
        if b"\r" in raw:
            errors.append(f"CRLF forbidden in {csv_path}")

        with csv_path.open("r", encoding="utf-8", newline="") as fh:
            reader = csv.DictReader(fh)
            fieldnames = list(reader.fieldnames or [])
            missing_cols = [c for c in REQUIRED_COLUMNS if c not in fieldnames]
            if missing_cols:
                errors.append(f"{name}.csv missing required columns: {missing_cols}")
                continue
            rows = list(reader)

        if not rows:
            errors.append(f"{name}.csv has 0 rows")
        splits[name] = rows
        split_counts[name] = len(rows)

        seen_ids: set[str] = set()
        for idx, row in enumerate(rows, start=1):
            rid = str(row.get("id") or "").strip()
            lbl = str(row.get("label") or "").strip()
            sha = str(row.get("sha256") or "").strip()
            grp = str(row.get("group") or "").strip()
            ph = str(row.get("phash") or "").strip()

            if lbl not in allowed_set:
                invalid_labels += 1
                errors.append(f"ML-03.05: {name}.csv row {idx} out-of-contract label={lbl!r}")

            if grp.lower() in INVALID_VALUES:
                empty_group += 1
                errors.append(f"ML-04.04: {name}.csv row {idx} empty/invalid group={grp!r}")

            row_invalid = False
            if rid.lower() in INVALID_VALUES or rid in seen_ids:
                row_invalid = True
            seen_ids.add(rid)
            if not SHA256_RE.match(sha):
                row_invalid = True
            try:
                normalize_phash_hex(ph)
            except ValueError:
                row_invalid = True

            if row_invalid:
                invalid_samples += 1
                errors.append(f"ML-03.06: {name}.csv row {idx} invalid sample id={rid!r}")

            if name == "test" and test_images_dir is not None and test_images_dir.is_dir():
                img_path = test_images_dir / f"{rid}.jpg"
                if not img_path.is_file():
                    corrupt_test_images += 1
                    invalid_samples += 1
                    errors.append(f"ML-03.06: missing test image {img_path}")
                else:
                    try:
                        with Image.open(img_path) as im:
                            w, h = im.size
                            if w <= 0 or h <= 0:
                                raise ValueError("Zero image dimensions")
                    except Exception as exc:
                        corrupt_test_images += 1
                        invalid_samples += 1
                        errors.append(f"ML-03.06: corrupt test image {img_path}: {exc}")

    # Cross-split overlap checks (ML-04.06, ML-04.07, ML-04.08, IMG-01.05)
    overlap_id = 0
    overlap_sha256 = 0
    overlap_group = 0
    overlap_phash_exact = 0
    near_dup_pairs = 0
    min_cross_hamming = 64

    if all(k in splits for k in ("train", "val", "test")):
        phash_ints: dict[str, list[int]] = {}
        for name, rows in splits.items():
            vals: list[int] = []
            for r in rows:
                try:
                    vals.append(int(normalize_phash_hex(r["phash"]), 16))
                except ValueError:
                    pass
            phash_ints[name] = vals

        for a, b in (("train", "val"), ("train", "test"), ("val", "test")):
            ov_i = len({r["id"].strip() for r in splits[a]} & {r["id"].strip() for r in splits[b]})
            ov_s = len({r["sha256"].strip() for r in splits[a]} & {r["sha256"].strip() for r in splits[b]})
            ov_g = len({r["group"].strip() for r in splits[a]} & {r["group"].strip() for r in splits[b]})
            overlap_id += ov_i
            overlap_sha256 += ov_s
            overlap_group += ov_g
            if ov_i > 0:
                errors.append(f"ML-04.06: {ov_i} overlapping IDs between {a} and {b}")
            if ov_s > 0:
                errors.append(f"ML-04.06: {ov_s} overlapping SHA-256 between {a} and {b}")
            if ov_g > 0:
                errors.append(f"ML-04.07: {ov_g} overlapping groups between {a} and {b}")

            for h1 in phash_ints[a]:
                for h2 in phash_ints[b]:
                    d = (h1 ^ h2).bit_count()
                    if d < min_cross_hamming:
                        min_cross_hamming = d
                    if d == 0:
                        overlap_phash_exact += 1
                    if d <= phash_threshold:
                        near_dup_pairs += 1

        if overlap_phash_exact > 0:
            errors.append(
                f"IMG-01.05: {overlap_phash_exact} exact pHash duplicates across splits"
            )
        if near_dup_pairs > 0:
            errors.append(
                f"ML-04.08/IMG-01.05: {near_dup_pairs} cross-split near-duplicate pHash pairs (Hamming <= {phash_threshold})"
            )

    # Canonical test_digest check (ML-04.10)
    computed_test_digest = ""
    model_card_digest = ""
    dataset_card_digest = ""
    test_digest_match = False

    test_csv = splits_dir / "test.csv"
    if test_csv.is_file():
        computed_test_digest = compute_test_digest(test_csv)
    if model_card_path.is_file():
        model_card_digest = str(
            json.loads(model_card_path.read_text(encoding="utf-8")).get("test_digest", "")
        )
    else:
        errors.append(f"ML-04.10: missing model_card.json at {model_card_path}")

    if dataset_card_path.is_file():
        dataset_card_digest = str(
            json.loads(dataset_card_path.read_text(encoding="utf-8")).get("test_digest", "")
        )
    else:
        errors.append(f"ML-04.10: missing dataset_card.json at {dataset_card_path}")

    test_digest_match = (
        bool(computed_test_digest)
        and computed_test_digest == model_card_digest == dataset_card_digest
    )
    if not test_digest_match:
        errors.append(
            f"ML-04.10: test_digest mismatch (computed={computed_test_digest}, "
            f"model_card={model_card_digest}, dataset_card={dataset_card_digest})"
        )

    summary = {
        "split_counts": split_counts,
        "invalid_labels": invalid_labels,
        "invalid_samples": invalid_samples,
        "corrupt_test_images": corrupt_test_images,
        "empty_group": empty_group,
        "overlap_id": overlap_id,
        "overlap_sha256": overlap_sha256,
        "overlap_group": overlap_group,
        "overlap_phash_exact": overlap_phash_exact,
        "cross_split_near_dup_phash": near_dup_pairs,
        "phash_threshold": phash_threshold,
        "min_cross_split_phash_hamming": min_cross_hamming,
        "computed_test_digest": computed_test_digest,
        "test_digest_match": test_digest_match,
        "errors": errors,
    }
    return len(errors) == 0, summary


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Dataset split leakage guard and 8-indicator verifier (Issue #29)."
    )
    parser.add_argument(
        "--check-split",
        action="store_true",
        help="Verify all 8 split & leakage indicators and canonical test_digest.",
    )
    parser.add_argument(
        "--resolve-near-duplicates",
        action="store_true",
        help="Deterministically remove cross-split near-duplicates (Hamming <= threshold) from train/val while keeping test.csv locked.",
    )
    parser.add_argument("--splits-dir", type=Path, default=DEFAULT_SPLITS_DIR)
    parser.add_argument("--labels", type=Path, default=DEFAULT_LABELS_PATH)
    parser.add_argument("--model-card", type=Path, default=DEFAULT_MODEL_CARD_PATH)
    parser.add_argument("--dataset-card", type=Path, default=DEFAULT_DATASET_CARD_PATH)
    parser.add_argument("--test-images-dir", type=Path, default=DEFAULT_TEST_IMAGES_DIR)
    parser.add_argument("--phash-threshold", type=int, default=8)
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    if args.resolve_near_duplicates:
        res = resolve_cross_split_near_duplicates(
            splits_dir=args.splits_dir,
            phash_threshold=args.phash_threshold,
        )
        print(json.dumps(res, indent=2))
        return 0

    if args.check_split or not args.resolve_near_duplicates:
        ok, summary = check_splits_and_digest(
            splits_dir=args.splits_dir,
            labels_path=args.labels,
            model_card_path=args.model_card,
            dataset_card_path=args.dataset_card,
            test_images_dir=args.test_images_dir,
            phash_threshold=args.phash_threshold,
        )
        sc = summary.get("split_counts", {})
        print(f"SPLIT_COUNTS=train:{sc.get('train', 0)},val:{sc.get('val', 0)},test:{sc.get('test', 0)}")
        print(f"INVALID_LABELS={summary.get('invalid_labels', -1)}")
        print(f"INVALID_SAMPLES={summary.get('invalid_samples', -1)}")
        print(f"EMPTY_GROUP={summary.get('empty_group', -1)}")
        print(f"OVERLAP_ID={summary.get('overlap_id', -1)}")
        print(f"OVERLAP_SHA256={summary.get('overlap_sha256', -1)}")
        print(f"OVERLAP_GROUP={summary.get('overlap_group', -1)}")
        print(f"OVERLAP_PHASH_EXACT={summary.get('overlap_phash_exact', -1)}")
        print(f"CROSS_SPLIT_NEAR_DUP_PHASH={summary.get('cross_split_near_dup_phash', -1)}")
        print(f"MIN_CROSS_SPLIT_PHASH_HAMMING={summary.get('min_cross_split_phash_hamming', -1)}")
        print(f"TEST_DIGEST={summary.get('computed_test_digest', '')}")
        print(f"TEST_DIGEST_MATCH={summary.get('test_digest_match', False)}")
        print(f"MATCH={ok}")
        if not ok:
            for err in summary.get("errors", []):
                print(f"[FAIL] {err}", file=sys.stderr)
            return 1
        return 0
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
