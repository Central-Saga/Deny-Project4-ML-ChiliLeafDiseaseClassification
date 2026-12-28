"""Model TFLite export and ML contract integrity verifier CLI (ML-10.09).

Usage:
  python -m ml.export --verify-only
  python -m ml.export --model-path ml/models/mobilenetv2_chili_trained.keras --contract-dir ml-contract
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import sys
from pathlib import Path
from typing import Any


ROOT = Path(__file__).resolve().parent.parent
DEFAULT_CONTRACT_DIR = ROOT / "ml-contract"
REQUIRED_CONTRACT_FILES = (
    "model.tflite",
    "labels.txt",
    "normalization.json",
    "model_manifest.json",
    "golden/cases.jsonl",
)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 16), b""):
            digest.update(chunk)
    return digest.hexdigest()


def verify_contract_export(
    contract_dir: Path = DEFAULT_CONTRACT_DIR,
    android_assets_dir: Path | None = None,
) -> tuple[bool, dict[str, Any]]:
    errors: list[str] = []
    file_hashes: dict[str, str] = {}

    for rel in REQUIRED_CONTRACT_FILES:
        file_path = contract_dir / rel
        if not file_path.is_file():
            errors.append(f"Missing contract artifact: {file_path}")
        else:
            file_hashes[rel] = sha256_file(file_path)

    manifest_path = contract_dir / "model_manifest.json"
    manifest_model_sha = ""
    actual_model_sha = file_hashes.get("model.tflite", "")
    model_sha_match = False

    if manifest_path.is_file():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        manifest_model_sha = str(manifest.get("model_sha256", "")).strip().lower()
        model_sha_match = bool(manifest_model_sha) and manifest_model_sha == actual_model_sha
        if not model_sha_match:
            errors.append(
                f"model_sha256 mismatch: manifest={manifest_model_sha}, actual={actual_model_sha}"
            )
    else:
        errors.append(f"Missing manifest: {manifest_path}")

    assets_parity = True
    if android_assets_dir is not None and android_assets_dir.is_dir():
        for rel in ("model.tflite", "labels.txt", "normalization.json", "model_manifest.json"):
            target = android_assets_dir / rel
            if not target.is_file():
                assets_parity = False
                errors.append(f"Missing synced Android asset: {target}")
            elif sha256_file(target) != file_hashes.get(rel):
                assets_parity = False
                errors.append(f"SHA-256 mismatch for Android asset: {target}")

    summary = {
        "mode": "verify_only",
        "contract_dir": str(contract_dir),
        "model_sha256": actual_model_sha,
        "manifest_model_sha256": manifest_model_sha,
        "model_sha256_match": model_sha_match,
        "android_assets_parity": assets_parity,
        "verified_files": sorted(file_hashes.keys()),
        "errors": errors,
        "ok": len(errors) == 0,
    }
    return len(errors) == 0, summary


def export_keras_to_tflite(
    model_path: Path,
    contract_dir: Path,
    android_assets_dir: Path | None = None,
) -> dict[str, Any]:
    if not model_path.exists():
        raise FileNotFoundError(f"Source model not found: {model_path}")

    try:
        import tensorflow as tf
    except ImportError as exc:
        raise RuntimeError(
            "Converting a Keras/SavedModel to TFLite requires TensorFlow (`pip install -r requirements.txt`). "
            "Use `--verify-only` to validate existing ml-contract artifacts without TensorFlow."
        ) from exc

    contract_dir.mkdir(parents=True, exist_ok=True)
    target_tflite = contract_dir / "model.tflite"

    if model_path.is_dir():
        converter = tf.lite.TFLiteConverter.from_saved_model(str(model_path))
    else:
        keras_model = tf.keras.models.load_model(str(model_path))
        converter = tf.lite.TFLiteConverter.from_keras_model(keras_model)

    tflite_bytes = converter.convert()
    target_tflite.write_bytes(tflite_bytes)
    new_sha = sha256_file(target_tflite)

    manifest_path = contract_dir / "model_manifest.json"
    if manifest_path.is_file():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        manifest["model_sha256"] = new_sha
        manifest["model_size_bytes"] = len(tflite_bytes)
        rendered = json.dumps(manifest, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
        manifest_path.write_bytes(rendered.replace("\r\n", "\n").encode("utf-8"))

    if android_assets_dir is not None:
        android_assets_dir.mkdir(parents=True, exist_ok=True)
        for rel in ("model.tflite", "labels.txt", "normalization.json", "model_manifest.json"):
            src = contract_dir / rel
            if src.is_file():
                shutil.copy2(src, android_assets_dir / rel)

    ok, summary = verify_contract_export(contract_dir=contract_dir, android_assets_dir=android_assets_dir)
    summary["mode"] = "export"
    summary["source_model"] = str(model_path)
    summary["ok"] = ok
    return summary


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Export Keras/SavedModel to TFLite and verify ml-contract SHA-256 integrity (ML-10.09)."
    )
    parser.add_argument(
        "--model-path",
        type=Path,
        default=None,
        help="Optional Keras (.keras/.h5) or SavedModel path to convert into TFLite.",
    )
    parser.add_argument("--contract-dir", type=Path, default=DEFAULT_CONTRACT_DIR)
    parser.add_argument("--android-assets-dir", type=Path, default=None)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument(
        "--verify-only",
        action="store_true",
        help="Verify ml-contract artifacts and SHA-256 checksums without overwriting model.tflite.",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Alias for --verify-only to safely check contract integrity.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    if args.verify_only or args.dry_run or args.model_path is None:
        ok, summary = verify_contract_export(
            contract_dir=args.contract_dir,
            android_assets_dir=args.android_assets_dir,
        )
        print(json.dumps(summary, indent=2, ensure_ascii=False))
        return 0 if ok else 1

    result = export_keras_to_tflite(
        model_path=args.model_path,
        contract_dir=args.contract_dir,
        android_assets_dir=args.android_assets_dir,
    )
    print(json.dumps(result, indent=2, ensure_ascii=False))
    return 0 if result.get("ok") else 1


if __name__ == "__main__":
    raise SystemExit(main())
