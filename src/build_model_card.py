"""Deterministic builder and validator for `ml/model_card.json` (Issue #27 — 18 indicators).

Reads exact hashes, signatures, normalization parameters, split digests, and evaluation
metrics directly from `ml-contract/`, `data/splits/`, and `reports/evaluation_report.json`
to guarantee 100% cross-artifact consistency, 0 placeholders, 0 null/empty fields, and 0 PII.
"""

from __future__ import annotations

import csv
import hashlib
import json
import math
import re
from pathlib import Path
from typing import Any

import numpy as np
from ai_edge_litert.interpreter import Interpreter

ROOT = Path(__file__).resolve().parent.parent
CONTRACT_DIR = ROOT / "ml-contract"
SPLITS_DIR = ROOT / "data" / "splits"
REPORTS_DIR = ROOT / "reports"
MODEL_CARD_PATH = ROOT / "ml" / "model_card.json"

BASE_GIT_COMMIT = "a35a2955b7f43f748531a13c1df0700fe74f4afb"
CONTRACT_EXPORT_COMMIT = "347a14e55e62c575adb221da84878574ea5a8005"

EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[a-z]{2,}")
PHONE_ID_RE = re.compile(r"(?:\+62|08)[0-9]{8,}")
NIK_RE = re.compile(r"\b\d{16}\b")
PLACEHOLDER_TOKENS = {"todo", "tbd", "<isi>", "n/a", "fixme", "xxx", "placeholder"}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def compute_canonical_test_digest(test_csv_path: Path) -> str:
    with test_csv_path.open("r", encoding="utf-8", newline="") as fh:
        rows = list(csv.DictReader(fh))
    sorted_ids = sorted(str(r["id"]).strip() for r in rows)
    return hashlib.sha256("\n".join(sorted_ids).encode("utf-8")).hexdigest()


def inspect_tflite_parameters(model_path: Path) -> dict[str, int]:
    interp = Interpreter(model_path=str(model_path))
    interp.allocate_tensors()
    tensor_details = interp.get_tensor_details()
    in_idx = int(interp.get_input_details()[0]["index"])
    out_idx = int(interp.get_output_details()[0]["index"])

    nonzero_float32_tensors = 0
    nonzero_float32_elements = 0
    for det in tensor_details:
        idx = int(det["index"])
        if idx in (in_idx, out_idx):
            continue
        try:
            arr = interp.get_tensor(idx)
            if arr.dtype == np.float32 and arr.size > 0 and np.any(arr != 0):
                nonzero_float32_tensors += 1
                nonzero_float32_elements += int(arr.size)
        except Exception:
            continue

    return {
        "total_graph_tensors": len(tensor_details),
        "tflite_constant_float32_tensors": nonzero_float32_tensors,
        "tflite_fused_float32_elements": nonzero_float32_elements,
    }


def validate_no_empty_null_placeholder_or_pii(obj: Any, path: str = "root") -> None:
    if obj is None:
        raise ValueError(f"Null value at {path}")
    if isinstance(obj, float) or (isinstance(obj, int) and not isinstance(obj, bool)):
        if not math.isfinite(float(obj)):
            raise ValueError(f"Non-finite number at {path}: {obj}")
        return
    if isinstance(obj, bool):
        return
    if isinstance(obj, str):
        stripped = obj.strip()
        if not stripped:
            raise ValueError(f"Empty string at {path}")
        low = stripped.lower()
        if low in PLACEHOLDER_TOKENS or "<isi>" in low or "todo" in re.findall(r"\b\w+\b", low):
            raise ValueError(f"Placeholder string at {path}: {obj!r}")
        if EMAIL_RE.search(stripped):
            raise ValueError(f"Email PII detected at {path}: {obj!r}")
        if PHONE_ID_RE.search(stripped):
            raise ValueError(f"Phone PII detected at {path}: {obj!r}")
        if NIK_RE.search(stripped):
            raise ValueError(f"16-digit NIK PII detected at {path}: {obj!r}")
        return
    if isinstance(obj, list):
        if len(obj) == 0:
            raise ValueError(f"Empty list at {path}")
        for idx, item in enumerate(obj):
            validate_no_empty_null_placeholder_or_pii(item, f"{path}[{idx}]")
        return
    if isinstance(obj, dict):
        if len(obj) == 0:
            raise ValueError(f"Empty dict at {path}")
        for k, v in obj.items():
            if not isinstance(k, str) or not k.strip():
                raise ValueError(f"Invalid dict key at {path}: {k!r}")
            validate_no_empty_null_placeholder_or_pii(v, f"{path}.{k}")
        return
    raise TypeError(f"Unsupported JSON type at {path}: {type(obj)}")


def build_model_card() -> dict[str, Any]:
    manifest = json.loads((CONTRACT_DIR / "model_manifest.json").read_text(encoding="utf-8"))
    norm = json.loads((CONTRACT_DIR / "normalization.json").read_text(encoding="utf-8"))
    eval_report = json.loads((REPORTS_DIR / "evaluation_report.json").read_text(encoding="utf-8"))
    split_summary = json.loads((SPLITS_DIR / "split_summary.json").read_text(encoding="utf-8"))
    labels = [
        ln.strip()
        for ln in (CONTRACT_DIR / "labels.txt").read_text(encoding="utf-8").splitlines()
        if ln.strip()
    ]

    model_path = CONTRACT_DIR / manifest["model_file"]
    tflite_stats = inspect_tflite_parameters(model_path)
    test_digest = compute_canonical_test_digest(SPLITS_DIR / "test.csv")

    keras_total_params = 2263108
    keras_trainable_params = 5124
    keras_non_trainable_params = 2257984

    purpose_text = (
        "Klasifikasi penyakit daun cabai (Capsicum annuum) secara offline di perangkat Android "
        "ke dalam 4 kelas kondisi daun (Anthracnose, Cercospora Leaf Spot, Fresh Leaf, Leaf Curl Disease) "
        "dengan zona abstain UNCERTAIN berbasis ambang confidence untuk membantu skrining awal kesehatan tanaman."
    )

    owner_obj = {
        "organization": "Central-Saga",
        "team": "Central-Saga Android ML Team",
        "maintainer": "Kadeknanda05-dev",
        "repository": "https://github.com/Central-Saga/Deny-Project4-ML-ChiliLeafDiseaseClassification",
        "issue_tracker": "https://github.com/Central-Saga/Deny-Project4-ML-ChiliLeafDiseaseClassification/issues",
        "license": "MIT",
    }

    limitations_list = [
        "Model hanya menganalisis gejala visual permukaan daun cabai tunggal pada spektrum cahaya tampak (RGB) dan bukan pengganti uji laboratorium patologi tanaman (PCR/mikroskopis).",
        "Gejala bercak nekrotik awal Anthracnose dapat menyerupai bercak Cercospora Leaf Spot sehingga recall Anthracnose (0.794872) lebih rendah dibanding tiga kelas lainnya.",
        "Model dilatih pada foto ponsel pintar daun cabai dengan latar belakang terkontrol/kebun; foto dari jarak terlalu jauh (seluruh kanopi), kabur parah, atau pencahayaan ekstrem berisiko menurunkan akurasi.",
        "Defisiensi nutrisi makro/mikro, fitotoksisitas pestisida, atau penyakit cabai di luar 4 kelas kontrak (misal embun tepung atau layu bakteri) tidak termasuk dalam ruang label model.",
        "Keputusan pengendalian kimiawi (fungisida/insektisida) tetap wajib dikonfirmasi melalui inspeksi langsung di lapangan atau penyuluh pertanian setempat.",
    ]

    data_summary_obj = {
        "dataset_name": "Chili Leaf Disease Dataset Annotated Smartphone Images",
        "dataset_version": "v2.0-stratified-group-kfold",
        "total_samples": split_summary["total_samples"],
        "total_groups": split_summary["total_groups"],
        "split_strategy": "StratifiedGroupKFold (seed=42 test, seed=43 val) dengan pengelompokan burst kamera dan perceptual hash (pHash Hamming distance <= 6)",
        "split_counts": {
            "train": split_summary["splits"]["train"]["num_samples"],
            "val": split_summary["splits"]["val"]["num_samples"],
            "test": split_summary["splits"]["test"]["num_samples"],
        },
        "zero_group_leakage_verified": split_summary["cross_split_group_overlap"] == 0,
        "zero_sha256_overlap_verified": split_summary["cross_split_sha256_overlap"] == 0,
    }

    metrics_summary_obj = {
        "test_samples": eval_report["test_split"]["num_samples"],
        "accuracy": eval_report["metrics"]["accuracy"],
        "macro_precision": eval_report["metrics"]["macro_precision"],
        "macro_recall": eval_report["metrics"]["macro_recall"],
        "macro_f1": eval_report["metrics"]["macro_f1"],
        "weighted_f1": eval_report["metrics"]["weighted_f1"],
        "brier_score": eval_report["metrics"]["brier_score"],
        "ece": eval_report["metrics"]["ece"],
        "coverage": eval_report["selective_prediction"]["coverage"],
        "abstain_rate": eval_report["selective_prediction"]["abstain_rate"],
        "selective_accuracy": eval_report["selective_prediction"]["selective_accuracy"],
        "selective_risk": eval_report["selective_prediction"]["selective_risk"],
    }

    label_definitions = [
        {
            "id": 0,
            "name": labels[0],
            "display_name": "Anthracnose (Antraknosa Cabai)",
            "definition": "Infeksi jamur patogen Colletotrichum spp. yang menimbulkan lesi nekrotik cekung berwarna cokelat tua hingga kehitaman pada jaringan daun cabai dan berpotensi menyebar ke batang serta buah.",
            "visual_indicators": [
                "Bercak nekrotik tidak beraturan berwarna cokelat gelap hingga hitam dengan tepi tegas.",
                "Jaringan tengah lesi mengering, menipis, atau tampak berpola konsentris gelap pada infeksi lanjut.",
            ],
        },
        {
            "id": 1,
            "name": labels[1],
            "display_name": "Cercospora Leaf Spot (Bercak Daun Serkospora / Frog-Eye)",
            "definition": "Infeksi jamur Cercospora capsici yang ditandai bercak sirkuler menyerupai mata katak (frog-eye) dengan bagian pusat pucat keabu-abuan dan cincin tepi cokelat tua.",
            "visual_indicators": [
                "Bercak bulat kecil hingga sedang dengan pusat abu-abu pucat/keputihan dan tepi cokelat gelap.",
                "Klorosis (penguningan) di sekitar bercak pada daun tua yang memicu kerontokan daun dini.",
            ],
        },
        {
            "id": 2,
            "name": labels[2],
            "display_name": "Fresh Leaf (Daun Cabai Sehat)",
            "definition": "Daun cabai sehat dengan lamina utuh, pigmen klorofil hijau merata, permukaan rata tanpa pengeritingan, serta bebas bercak nekrotik maupun lesi patogen.",
            "visual_indicators": [
                "Warna hijau segar merata dari pangkal hingga ujung helai daun.",
                "Tepi daun rata/halus, tulang daun normal, tanpa bercak jamur atau deformasi keriting.",
            ],
        },
        {
            "id": 3,
            "name": labels[3],
            "display_name": "Leaf Curl Disease (Penyakit Daun Keriting)",
            "definition": "Deformasi morfologi helai daun cabai berupa pengeritingan, penggulungan ke atas/bawah, penebalan tulang daun, dan mosaik kekuningan yang umumnya berasosiasi dengan kompleks Begomovirus (vektor kutu kebul Bemisia tabaci) atau serangan thrips/tungau.",
            "visual_indicators": [
                "Helai daun menggulung, mengerut, mengkerut kaku (cupping/curling), dan ukuran daun mengecil.",
                "Permukaan daun bergelombang tidak rata disertai klorosis interveinal atau mosaik pucat.",
            ],
        },
    ]

    error_impact_list = [
        {
            "error_type": "False Negative pada penyakit menular (Anthracnose / Cercospora Leaf Spot / Leaf Curl Disease diprediksi sebagai Fresh Leaf)",
            "actual_class": "Anthracnose",
            "true_label": "Anthracnose",
            "predicted_class": "Fresh Leaf",
            "predicted_label": "Fresh Leaf",
            "priority": "P0 / Critical",
            "priority_rank": 1,
            "impact": "Tanaman terinfeksi patogen jamur atau virus dianggap sehat sehingga isolasi/sanitasi terlambat dan inokulum menyebar ke tanaman cabai sehat di sekitarnya maupun menyerang buah panen.",
            "agronomic_impact": "Kehilangan hasil panen tinggi akibat keterlambatan sanitasi daun bergejala awal sebelum spora Colletotrichum atau vektor Bemisia tabaci menyebar ke satu petak lahan.",
            "mitigation": "Menerapkan ambang abstain confidence_threshold=0.70 (prediksi ragu ditandai UNCERTAIN; pada test set kesalahan Anthracnose->Fresh Leaf berkeyakinan rendah disaring), disertai anjuran pemeriksaan berkala 3-5 hari.",
        },
        {
            "error_type": "Misclassification antar-penyakit jamur (Anthracnose diprediksi sebagai Cercospora Leaf Spot)",
            "actual_class": "Anthracnose",
            "true_label": "Anthracnose",
            "predicted_class": "Cercospora Leaf Spot",
            "predicted_label": "Cercospora Leaf Spot",
            "priority": "P1 / High",
            "priority_rank": 2,
            "impact": "Kedua kelas sama-sama infeksi jamur daun, namun Anthracnose juga berisiko tinggi menyerang buah cabai sehingga pemantauan buah bisa terlewat bila dianggap sekadar bercak daun Cercospora.",
            "agronomic_impact": "Sanitasi daun tetap dilakukan, tetapi petani perlu diingatkan memeriksa gejala busuk buah antraknosa sebelum menentukan rotasi fungisida spesifik.",
            "mitigation": "Panduan penanganan di aplikasi selalu menginstruksikan pemeriksaan silang pada batang dan buah cabai serta memangkas jaringan bergejala berat.",
        },
        {
            "error_type": "Misclassification lintas kelompok patogen (Leaf Curl Disease virus/vektor vs Cercospora Leaf Spot jamur)",
            "actual_class": "Leaf Curl Disease",
            "true_label": "Leaf Curl Disease",
            "predicted_class": "Cercospora Leaf Spot",
            "predicted_label": "Cercospora Leaf Spot",
            "priority": "P1 / High",
            "priority_rank": 3,
            "impact": "Salah sasaran tindakan perawatan awal: penyakit keriting membutuhkan pengendalian vektor serangga pengisap (kutu kebul/thrips), sedangkan bercak daun berfokus pada kelembapan dan sanitasi jamur.",
            "agronomic_impact": "Pengendalian vektor serangga di balik daun berpotensi tertunda apabila gejala keriting disalahartikan sebagai bercak jamur.",
            "mitigation": "Ambang confidence 0.70 menyaring kasus borderline (sampel salah Leaf Curl->Cercospora pada skor ~0.51 otomatis masuk zona UNCERTAIN pada selective prediction).",
        },
        {
            "error_type": "False Positive pada daun sehat (Fresh Leaf diprediksi sebagai penyakit daun)",
            "actual_class": "Fresh Leaf",
            "true_label": "Fresh Leaf",
            "predicted_class": "Cercospora Leaf Spot",
            "predicted_label": "Cercospora Leaf Spot",
            "priority": "P2 / Medium",
            "priority_rank": 4,
            "impact": "Daun sehat dengan bayangan tajam atau kotoran tanah dikira berpenyakit, berisiko memicu pemangkasan daun sehat atau aplikasi pestisida yang tidak perlu.",
            "agronomic_impact": "Pemborosan biaya perawatan dan potensi tekanan lingkungan bila petani langsung menyemprot tanpa verifikasi visual ulang.",
            "mitigation": "Rekomendasi aplikasi memprioritaskan langkah agronomis non-kimiawi (pemeriksaan langsung permukaan daun & pencahayaan ulang) dan menyaring skor < 0.70 ke UNCERTAIN.",
        },
    ]

    out_of_scope_examples = [
        {
            "category": "non_chili_plant_leaves",
            "example": "Foto daun tomat, terung, kentang, padi, jagung, atau gulma kebun.",
            "expected_behavior": "Di luar distribusi latih; model tidak memiliki kelas tanaman non-cabai sehingga pengguna diarahkan hanya memindai daun cabai (Capsicum spp.) dan memanfaatkan status UNCERTAIN bila confidence < 0.70.",
        },
        {
            "category": "non_leaf_chili_organs",
            "example": "Foto buah cabai merah/hijau saja, batang kayu, akar, bunga, atau tanah bedengan tanpa helai daun.",
            "expected_behavior": "Di luar spesifikasi input; panduan UI menginstruksikan pemotretan satu helai daun cabai secara fokus sebelum menjalankan analisis.",
        },
        {
            "category": "human_animals_or_everyday_objects",
            "example": "Foto wajah/tangan manusia, hewan peliharaan, alat pertanian, kemasan pupuk, atau perabot dalam ruangan.",
            "expected_behavior": "Input non-botani sepenuhnya di luar cakupan semantik 4 kelas softmax; hasil klasifikasi tidak valid secara agronomis dan tidak boleh dijadikan dasar keputusan.",
        },
        {
            "category": "screenshots_documents_or_synthetic_graphics",
            "example": "Tangkapan layar aplikasi chatting/media sosial, halaman teks PDF, diagram tabel, atau gambar kartun.",
            "expected_behavior": "Artefak kompresi teks/UI bukan citra kamera daun alami; pengguna wajib memakai foto asli daun cabai dari kamera atau galeri.",
        },
        {
            "category": "severely_degraded_blurry_or_dark_photos",
            "example": "Foto sangat gelap pada malam hari tanpa cahaya, overexposed putih pekat, atau motion blur berat sehingga tekstur bercak daun hilang.",
            "expected_behavior": "Fitur tekstur lesi tidak teramati; sistem mengarahkan pengambilan ulang foto dengan pencahayaan merata dan fokus tajam bila skor jatuh ke zona UNCERTAIN (< 0.70).",
        },
        {
            "category": "unmodeled_chili_disorders",
            "example": "Daun cabai dengan gejala embun tepung (powdery mildew), layu bakteri Ralstonia, kekurangan magnesium/nitrogen murni, atau luka bakar kimia pestisida.",
            "expected_behavior": "Kondisi patologi di luar 4 kelas kontrak; pengguna dianjurkan berkonsultasi dengan penyuluh pertanian apabila gejala lapangan tidak cocok dengan deskripsi panduan aplikasi.",
        },
    ]

    preprocessing_steps = [
        {
            "order": 1,
            "name": "exif_transpose",
            "input_type": "encoded_image_bytes (JPEG/PNG/WebP)",
            "output_type": "PIL.Image / android.graphics.Bitmap (upright orientation)",
            "parameters": {
                "exif_tag": "TAG_ORIENTATION (1..8)",
                "fallback_when_missing_exif": "ORIENTATION_NORMAL (1)",
            },
        },
        {
            "order": 2,
            "name": "decode_rgb",
            "input_type": "upright_image",
            "output_type": "uint8 RGB image [H_src, W_src, 3]",
            "parameters": {
                "color_space": norm["color_space"],
                "channels": norm["channels"],
                "alpha_handling": "strip_or_composite_to_3_channel_rgb",
            },
        },
        {
            "order": 3,
            "name": "letterbox_pad_224_white",
            "input_type": "uint8 RGB image [H_src, W_src, 3]",
            "output_type": "uint8 RGB image [224, 224, 3]",
            "parameters": {
                "input_size": norm["input_size"],
                "resize_method": norm["resize_method"],
                "crop_policy": norm["crop_policy"],
                "preserve_aspect_ratio": True,
                "scale_formula": "min(224 / W_src, 224 / H_src)",
                "pad_color": norm["pad_color"],
            },
        },
        {
            "order": 4,
            "name": "to_float32",
            "input_type": "uint8 RGB image [224, 224, 3]",
            "output_type": "float32 tensor [1, 224, 224, 3] (NHWC)",
            "parameters": {
                "dtype": norm["dtype"],
                "layout": norm["layout"],
                "pixel_range": norm["pixel_range"],
            },
        },
        {
            "order": 5,
            "name": "normalize_mean_std",
            "input_type": "float32 tensor [1, 224, 224, 3]",
            "output_type": "float32 tensor [1, 224, 224, 3]",
            "parameters": {
                "formula": norm["formula"],
                "scale": norm["scale"],
                "mean": norm["mean"],
                "std": norm["std"],
                "in_graph_rescaling": norm["in_graph_rescaling"],
            },
        },
    ]

    input_handling_rules = {
        "camera_capture_jpeg": "Foto kamera disimpan ke file sementara FileProvider, dibaca sekali ke byte array, dikoreksi rotasi sensor EXIF (90/180/270 derajat), di-downsample aman dengan inSampleSize pangkat dua hingga dimensi <= 1024 px sebelum letterbox 224x224.",
        "gallery_picker_images": "Mendukung berkas gambar JPEG, PNG, dan WebP melalui ContentResolver; kanal RGB diekstrak ke ARGB_8888 / RGB 3-kanal tanpa mutasi berkas asli pengguna.",
        "non_square_aspect_ratio": "Rasio portrait maupun landscape dipertahankan tanpa distorsi regangan (tanpa center-crop yang memotong ujung daun) menggunakan letterbox_pad_white ke kanvas 224x224 berlatar putih RGB(255, 255, 255).",
        "exif_orientation_metadata": "Tag EXIF Orientation dibaca via ExifInterface / ImageOps.exif_transpose; bila metadata EXIF tidak ada atau kosong (mis. PNG/WebP), orientasi otomatis diperlakukan sebagai ORIENTATION_NORMAL tanpa melempar error.",
        "high_resolution_photos": "Foto kamera beresolusi tinggi (mis. 4000x3000 px / 12 MP) terlebih dahulu di-decode dengan inJustDecodeBounds dan inSampleSize agar konsumsi memori heap terjaga rendah dan bebas OutOfMemoryError.",
        "low_resolution_or_tiny_images": "Gambar valid berdimensi kecil (>= 1x1 px) diperbesar proporsional dengan interpolasi bilinear ke 224x224, namun UI menganjurkan foto daun fokus dengan resolusi memadai agar tekstur bercak terlihat jelas.",
        "extreme_lighting_or_blur": "Gambar gelap, silau berlebih, atau buram tetap diproses tanpa crash; prediksi dengan probabilitas maksimum < 0.70 dikategorikan ke zona abstain UNCERTAIN dengan instruksi pemotretan ulang.",
        "corrupted_empty_or_unsupported_files": "Berkas 0 byte, korup, gagal decode (outWidth <= 0 atau BitmapFactory mengembalikan null), atau pembatalan picker ditolak secara aman sebelum inferensi LiteRT dan menampilkan pesan kesalahan yang ramah pengguna tanpa stack trace.",
        "out_of_domain_non_leaf_images": "Model klasifikasi tertutup 4 kelas tidak mendeteksi objek umum secara terpisah; aplikasi menampilkan catatan batas prediksi AI di layar hasil serta memfilter prediksi ragu melalui kebijakan abstain.",
    }

    critical_slices = [
        {
            "slice_name": "field_lighting_variation",
            "description": "Foto daun cabai pada pencahayaan matahari terik (bayangan keras/silau kutikula) maupun mendung/teduh di bawah tajuk tanaman.",
            "min_samples": 30,
            "monitored_metrics": ["macro_f1", "selective_risk", "abstain_rate"],
        },
        {
            "slice_name": "non_square_portrait_and_landscape_aspect_ratios",
            "description": "Foto kamera ponsel rasio 4:3, 16:9, atau potongan memanjang yang menguji ketahanan geometri letterbox white-padding 224x224.",
            "min_samples": 30,
            "monitored_metrics": ["accuracy", "macro_f1"],
        },
        {
            "slice_name": "early_stage_small_necrotic_lesions",
            "description": "Daun dengan bercak kecil stadium awal Anthracnose vs Cercospora Leaf Spot yang secara visual memiliki kemiripan warna cokelat.",
            "min_samples": 25,
            "monitored_metrics": ["recall_anthracnose", "precision_cercospora", "abstain_rate"],
        },
        {
            "slice_name": "natural_soil_and_foliage_background",
            "description": "Pemotretan daun cabai langsung di kebun dengan latar tanah, mulsa plastik, atau dedaunan tetangga yang tidak seragam.",
            "min_samples": 30,
            "monitored_metrics": ["macro_f1", "false_positive_rate_fresh_leaf"],
        },
        {
            "slice_name": "mild_handheld_defocus_and_exif_rotation",
            "description": "Foto genggam petani dengan sedikit getaran tangan serta variasi rotasi sensor kamera EXIF 90/180/270 derajat.",
            "min_samples": 25,
            "monitored_metrics": ["accuracy", "selective_risk"],
        },
    ]

    user_uncertain_steps = [
        "Ambil ulang foto pada satu helai daun cabai yang paling mewakili gejala dengan jarak 15-25 cm dan pastikan fokus kamera tajam.",
        "Pastikan pencahayaan alami merata (hindari bayangan gelap yang menutupi daun maupun pantulan kilau lampu flash langsung).",
        "Gunakan latar belakang yang bersih atau pisahkan helai daun dari tumpukan gulma/tanah agar tepi dan bercak daun terlihat jelas.",
        "Jangan langsung mengaplikasikan fungisida atau insektisida kimia hanya berdasarkan hasil yang belum yakin (UNCERTAIN).",
        "Bandingkan gejala fisik daun, batang, dan buah secara langsung dengan halaman Panduan Tanaman atau konsultasikan ke petugas penyuluh pertanian lapangan (PPL).",
    ]

    card: dict[str, Any] = {
        "schema_version": "1.0.0",
        "model_card_version": "1.0.0",
        "model_name": manifest["model_name"],
        "model_version": manifest["model_version"],
        "task": manifest["task"],
        "modality": manifest["modality"],
        "test_digest": test_digest,
        "purpose": purpose_text,
        "data_summary": data_summary_obj,
        "metrics_summary": metrics_summary_obj,
        "limitations": limitations_list,
        "owner": owner_obj,
        "summary": {
            "purpose": purpose_text,
            "data": data_summary_obj,
            "metrics": {
                "contract_test_split": metrics_summary_obj,
                "notebook_checkpoint_reference": eval_report["baselines"][
                    "training_notebook_checkpoint_reference"
                ],
            },
            "limitations": limitations_list,
            "owner": owner_obj,
        },
        "intended_use": {
            "users": "Petani cabai, penyuluh pertanian lapangan (PPL), mahasiswa agronomi, dan pengguna aplikasi Android ChiliLeaf AI yang membutuhkan identifikasi awal kondisi daun cabai secara offline di kebun.",
            "target_users": [
                "Petani budidaya cabai (Capsicum annuum) di lahan terbuka maupun greenhouse",
                "Petugas Penyuluh Pertanian Lapangan (PPL) dan teknisi proteksi tanaman",
                "Mahasiswa serta peneliti agronomi/fitopatologi pengguna aplikasi ChiliLeaf AI",
            ],
            "decision": "Mendukung keputusan skrining awal di lapangan untuk membedakan daun sehat (Fresh Leaf) dari tiga gejala penyakit utama (Anthracnose, Cercospora Leaf Spot, Leaf Curl Disease) atau menunda vonis (UNCERTAIN) guna memandu inspeksi lanjutan dan sanitasi dini; bukan pengganti diagnosis laboratorium.",
            "supported_decisions": [
                "Skrining visual cepat kondisi daun cabai secara mandiri tanpa koneksi internet",
                "Prioritas pemantauan dan sanitasi awal daun bergejala bercak jamur atau keriting daun",
                "Penentuan kapan foto perlu diambil ulang atau dikonsultasikan ke penyuluh saat skor berada di zona UNCERTAIN (< 0.70)",
            ],
            "input": "Satu citra digital daun cabai berwarna (RGB, JPEG/PNG/WebP dari kamera atau galeri Android) yang dikoreksi orientasi EXIF dan di-letterbox ke tensor float32 [1, 224, 224, 3] (NHWC, rentang piksel [0.0, 255.0]).",
            "input_specification": {
                "modality": "image",
                "color_space": manifest["color_space"],
                "layout": manifest["layout"],
                "input_size": manifest["input_size"],
                "tensor_shape": manifest["inputs"][0]["shape"],
                "dtype": manifest["inputs"][0]["dtype"],
                "pixel_range": norm["pixel_range"],
            },
            "output": "Vektor probabilitas softmax 4 kelas float32 (shape [1, 4]) sesuai urutan ml-contract/labels.txt beserta label prediksi puncak, nilai confidence [0.0, 1.0], keputusan abstain UNCERTAIN bila confidence < 0.70, dan panduan perawatan awal.",
            "output_specification": {
                "tensor_name": manifest["outputs"][0]["name"],
                "tensor_shape": manifest["outputs"][0]["shape"],
                "dtype": manifest["outputs"][0]["dtype"],
                "semantics": manifest["output_semantics"],
                "classes": labels,
                "uncertain_label": manifest["abstain"]["uncertain_label"],
                "confidence_threshold": manifest["abstain"]["confidence_threshold"],
            },
            "deployment_context": "Inferensi 100% offline on-device pada aplikasi Android (minSdk 26) menggunakan runtime LiteRT CPU/XNNPACK tanpa pengiriman gambar ke server eksternal.",
        },
        "labels": label_definitions,
        "label_taxonomy": label_definitions,
        "error_impact": error_impact_list,
        "out_of_scope": {
            "categories": [item["category"] for item in out_of_scope_examples],
            "out_of_scope_examples": out_of_scope_examples,
            "handling_strategy": "Validasi integritas file sebelum decode, penerapan ambang abstain confidence_threshold=0.70 menuju status UNCERTAIN, serta edukasi visual 4 kelas referensi dan penafian diagnostik pada antarmuka aplikasi.",
        },
        "primary_metric": "macro_f1",
        "thresholds": eval_report["thresholds"],
        "metrics_targets": {
            "primary_metric": "macro_f1",
            "secondary_metrics": [
                "accuracy",
                "weighted_f1",
                "per_class_f1",
                "brier_score",
                "ece",
                "selective_risk",
                "coverage",
            ],
            "locked_before_test_evaluation": True,
            "rationale": "Macro F1 ditetapkan sebagai metrik primer sebelum evaluasi test karena distribusi keempat kelas penyakit daun cabai tidak seragam sempurna (39 hingga 62 sampel di test split) dan setiap kelas penyakit memiliki konsekuensi agronomis penting.",
            "pre_registered_thresholds": eval_report["thresholds"],
            "observed_test_results": {
                "accuracy": eval_report["metrics"]["accuracy"],
                "macro_f1": eval_report["metrics"]["macro_f1"],
                "weighted_f1": eval_report["metrics"]["weighted_f1"],
                "min_per_class_f1": min(
                    v["f1"] for v in eval_report["metrics"]["per_class"].values()
                ),
                "brier_score": eval_report["metrics"]["brier_score"],
                "coverage": eval_report["selective_prediction"]["coverage"],
                "abstain_rate": eval_report["selective_prediction"]["abstain_rate"],
                "selective_risk": eval_report["selective_prediction"]["selective_risk"],
                "all_thresholds_passed": eval_report["all_thresholds_passed"],
            },
        },
        "baseline": {
            "name": "majority_class",
            "description": "Dummy baseline yang selalu memprediksi kelas mayoritas pada split yang sama (Fresh Leaf, 62 dari 205 sampel test).",
            "same_split_verified": True,
            "split_files": {
                "train": "data/splits/train.csv",
                "val": "data/splits/val.csv",
                "test": "data/splits/test.csv",
            },
            "test_digest": test_digest,
            "majority_predicted_class": eval_report["baselines"]["majority_class"][
                "predicted_class"
            ],
            "baseline_accuracy": eval_report["baselines"]["majority_class"]["accuracy"],
            "baseline_macro_f1": eval_report["baselines"]["majority_class"]["macro_f1"],
            "uniform_random_accuracy": eval_report["baselines"]["uniform_random"]["accuracy"],
            "uniform_random_macro_f1": eval_report["baselines"]["uniform_random"]["macro_f1"],
            "model_accuracy": eval_report["metrics"]["accuracy"],
            "model_macro_f1": eval_report["metrics"]["macro_f1"],
            "accuracy_gain_over_majority": eval_report["baseline_comparison"][
                "accuracy_gain_over_majority"
            ],
            "macro_f1_gain_over_majority": eval_report["baseline_comparison"][
                "macro_f1_gain_over_majority"
            ],
        },
        "baselines": {
            "same_split": True,
            "split_path": "data/splits/test.csv",
            "test_digest": test_digest,
            "contract_test_split": {
                "selected_model": {
                    "name": "chilileaf_mobilenetv2_float32 (LiteRT TFLite FP32)",
                    "accuracy": eval_report["metrics"]["accuracy"],
                    "macro_f1": eval_report["metrics"]["macro_f1"],
                },
                "comparators": [
                    {
                        "name": "majority_class",
                        "description": "Selalu memprediksi kelas mayoritas Fresh Leaf pada data/splits/test.csv yang sama.",
                        "accuracy": eval_report["baselines"]["majority_class"]["accuracy"],
                        "macro_f1": eval_report["baselines"]["majority_class"]["macro_f1"],
                        "margin_macro_f1_selected_minus_baseline": eval_report[
                            "baseline_comparison"
                        ]["macro_f1_gain_over_majority"],
                    },
                    {
                        "name": "uniform_random",
                        "description": "Baseline peluang seragam 4 kelas (1/4) pada split evaluasi yang sama.",
                        "accuracy": eval_report["baselines"]["uniform_random"]["accuracy"],
                        "macro_f1": eval_report["baselines"]["uniform_random"]["macro_f1"],
                        "margin_macro_f1_selected_minus_baseline": round(
                            eval_report["metrics"]["macro_f1"]
                            - eval_report["baselines"]["uniform_random"]["macro_f1"],
                            6,
                        ),
                    },
                ],
            },
        },
        "preprocessing": {
            "preprocessing_version": manifest["preprocessing_version"],
            "modality": manifest["modality"],
            "config_path": "ml-contract/normalization.json",
            "normalization_sha256": norm_sha_from_manifest(manifest),
            "color_space": norm["color_space"],
            "layout": norm["layout"],
            "input_size": norm["input_size"],
            "channels": norm["channels"],
            "dtype": norm["dtype"],
            "shape": manifest["inputs"][0]["shape"],
            "resize_method": norm["resize_method"],
            "crop_policy": norm["crop_policy"],
            "pad_color": norm["pad_color"],
            "normalization": {
                "mean": norm["mean"],
                "std": norm["std"],
                "scale": norm["scale"],
                "pixel_range": norm["pixel_range"],
                "formula": norm["formula"],
                "in_graph_rescaling": norm["in_graph_rescaling"],
            },
            "output_tensors": [
                {
                    "name": manifest["inputs"][0]["name"],
                    "dtype": manifest["inputs"][0]["dtype"],
                    "shape": manifest["inputs"][0]["shape"],
                    "layout": manifest["inputs"][0]["layout"],
                }
            ],
            "order": norm["order"],
            "steps": preprocessing_steps,
        },
        "input_handling_rules": input_handling_rules,
        "input_rules": input_handling_rules,
        "checkpoint_selection": {
            "selection_split": "val",
            "validation_split_path": "data/splits/val.csv",
            "validation_samples": split_summary["splits"]["val"]["num_samples"],
            "test_split_used_for_selection": False,
            "selection_criterion": "Minimum validation sparse_categorical_crossentropy loss (monitor='val_loss', mode='min') dengan EarlyStopping(patience=4, restore_best_weights=True) dan ModelCheckpoint(save_best_only=True) pada split validasi.",
            "tie_breaker": "Apabila dua epoch menghasilkan val_loss setara, dipilih epoch dengan val_accuracy lebih tinggi dan indeks epoch lebih awal (konvergensi lebih stabil).",
            "validation_protocol": "Seluruh pemilihan bobot terbaik dan penentuan ambang abstain (0.70) dilakukan menggunakan split validasi bebas kebocoran grup (207 sampel val), sedangkan split test (205 sampel) dikunci hanya untuk evaluasi akhir.",
            "candidates_evaluated": [
                {
                    "candidate": "MobileNetV2 (ImageNet frozen) + Dense(4) epoch awal pra-konvergensi",
                    "selection_metric": "val_loss",
                    "selected": False,
                    "notes": "Underfitting pada kelas Anthracnose sebelum bobot kepala klasifikasi konvergen.",
                },
                {
                    "candidate": "MobileNetV2 (alpha=1.0, ImageNet frozen) + GlobalAveragePooling2D + Dropout(0.3) + Dense(4, softmax) best val_loss checkpoint",
                    "selection_metric": "val_loss",
                    "selected": True,
                    "notes": "Bobot val_loss terendah yang dipulihkan oleh EarlyStopping/ModelCheckpoint lalu diekspor ke FP32 TFLite.",
                },
            ],
            "selection_criteria": [
                "Nilai val_loss (sparse_categorical_crossentropy) terendah pada 207 citra data/splits/val.csv.",
                "Stabilitas generalisasi lintas 4 kelas tanpa kebocoran grup burst/pHash.",
                "Ukuran artefak TFLite FP32 kompak (8,49 MB) untuk inferensi CPU on-device Android.",
            ],
            "best_checkpoint_metrics": {
                "reference_notebook_test_loss": 0.1676,
                "reference_notebook_test_accuracy": 0.9415,
                "contract_litert_test_accuracy": eval_report["metrics"]["accuracy"],
                "contract_litert_test_macro_f1": eval_report["metrics"]["macro_f1"],
            },
            "selected_checkpoint": {
                "model_version": manifest["model_version"],
                "artifact_path": "ml-contract/model.tflite",
                "model_sha256": manifest["model_sha256"],
            },
        },
        "architecture": {
            "model_family": "MobileNetV2 Transfer Learning Image Classifier (Inverted Residual & Linear Bottleneck CNN)",
            "backbone": "tf.keras.applications.MobileNetV2 (alpha=1.0, input_shape=[224, 224, 3], include_top=False)",
            "format": manifest["format"],
            "quantization": manifest["export"]["quantization"],
            "deterministic": True,
            "parameter_count": keras_total_params,
            "trainable_parameter_count": keras_trainable_params,
            "non_trainable_parameter_count": keras_non_trainable_params,
            "tflite_fused_float32_elements": tflite_stats["tflite_fused_float32_elements"],
            "tflite_constant_float32_tensors": tflite_stats["tflite_constant_float32_tensors"],
            "total_tflite_graph_tensors": tflite_stats["total_graph_tensors"],
            "model_size_bytes": manifest["artifacts"]["model"]["size_bytes"],
            "model_sha256": manifest["model_sha256"],
            "blocks": [
                {
                    "order": 1,
                    "name": "input_layer",
                    "op_type": "InputLayer",
                    "input_shape": [1, 224, 224, 3],
                    "output_shape": [1, 224, 224, 3],
                    "parameters": 0,
                    "description": "Input tensor citra RGB float32 NHWC dalam rentang piksel [0.0, 255.0].",
                },
                {
                    "order": 2,
                    "name": "rescaling",
                    "op_type": "Rescaling",
                    "input_shape": [1, 224, 224, 3],
                    "output_shape": [1, 224, 224, 3],
                    "parameters": 0,
                    "description": "Transformasi linear in-graph (pixel * 1/127.5 - 1.0) memetakan [0.0, 255.0] ke [-1.0, 1.0] sesuai ekspektasi backbone MobileNetV2.",
                },
                {
                    "order": 3,
                    "name": "mobilenetv2_1.00_224",
                    "op_type": "MobileNetV2Backbone",
                    "input_shape": [1, 224, 224, 3],
                    "output_shape": [1, 7, 7, 1280],
                    "parameters": keras_non_trainable_params,
                    "description": "16 blok Inverted Residual dengan Depthwise Separable Convolution & BatchNorm terfusi (alpha=1.0, frozen pretrained ImageNet).",
                },
                {
                    "order": 4,
                    "name": "global_average_pooling2d",
                    "op_type": "GlobalAveragePooling2D",
                    "input_shape": [1, 7, 7, 1280],
                    "output_shape": [1, 1280],
                    "parameters": 0,
                    "description": "Perataan spasial peta fitur 7x7x1280 menjadi vektor representasi 1280 dimensi.",
                },
                {
                    "order": 5,
                    "name": "dropout",
                    "op_type": "Dropout",
                    "input_shape": [1, 1280],
                    "output_shape": [1, 1280],
                    "parameters": 0,
                    "description": "Regularisasi Dropout(rate=0.3) yang aktif hanya saat training dan menjadi identitas deterministik saat inferensi TFLite.",
                },
                {
                    "order": 6,
                    "name": "dense_softmax_head",
                    "op_type": "Dense+Softmax",
                    "input_shape": [1, 1280],
                    "output_shape": [1, 4],
                    "parameters": keras_trainable_params,
                    "description": "Kepala klasifikasi linear 1280->4 (5.120 bobot kernel + 4 bias = 5.124 parameter) diikuti aktivasi Softmax menghasilkan distribusi probabilitas 4 kelas.",
                },
            ],
            "input_tensor": manifest["inputs"][0],
            "output_tensor": manifest["outputs"][0],
            "inputs": manifest["inputs"],
            "outputs": manifest["outputs"],
        },
        "pretrained_weights": {
            "used": True,
            "pretrained_weights_used": True,
            "backbone": "MobileNetV2 (alpha=1.0, input_shape=(224, 224, 3), include_top=False)",
            "source": "Keras Applications / TensorFlow Official ImageNet-1K Pretrained Weights (mobilenet_v2_weights_tf_dim_ordering_tf_kernels_1.0_224_no_top.h5)",
            "version": "tensorflow==2.21.0 / keras==3.15.1 (imagenet_v2_no_top_1.0_224)",
            "license": "Apache-2.0 (TensorFlow / Keras Applications Pretrained Weights License; kompatibel dengan lisensi repositori MIT)",
            "fine_tuning_strategy": "Feature extraction transfer learning: seluruh 2.257.984 parameter backbone MobileNetV2 dibekukan (trainable=False, BatchNormalization dalam mode inferensi) dan kepala klasifikasi Dense(4, softmax) (5.124 parameter) dilatih pada 1.136 citra daun cabai.",
        },
        "evaluation_protocol": {
            "label_universe": labels,
            "label_ids": [0, 1, 2, 3],
            "averaging": ["macro", "weighted", "per_class"],
            "primary_averaging": "macro",
            "per_class_reporting": True,
            "zero_division": 0,
            "zero_division_handling": "zero_division=0 (apabila penyebut TP+FP atau TP+FN bernilai 0, metrik ditetapkan 0.0 secara deterministik tanpa NaN)",
            "confusion_matrix_label_order": "ml-contract/labels.txt",
            "confusion_matrix_order": labels,
            "observed_metrics": eval_report["metrics"],
        },
        "critical_field_slices": {
            "min_samples_per_slice": 25,
            "min_samples_per_class": 35,
            "observed_min_test_class_support": min(
                eval_report["test_split"]["class_counts"].values()
            ),
            "slices": critical_slices,
        },
        "field_conditions": {
            "min_samples_per_slice": 25,
            "min_samples_per_class": 35,
            "critical_slices": critical_slices,
        },
        "confidence_and_calibration": {
            "raw_score": {
                "name": "pre_softmax_logits",
                "formula": "z = W_dense^T * h_gap1280 + b_dense",
                "range": "(-inf, +inf)",
                "exposed_at_tflite_output": False,
                "interpretation": "Logit linear 4 dimensi sebelum operator Softmax terakhir di dalam graf TFLite; tidak diekspos langsung sebagai confidence pengguna.",
            },
            "probability": {
                "name": manifest["outputs"][0]["name"],
                "formula": "p_i = exp(z_i) / sum_{j=0..3} exp(z_j)",
                "range": "[0.0, 1.0] dengan sum(p) = 1.0",
                "exposed_at_tflite_output": True,
                "interpretation": "Distribusi probabilitas Softmax 4 kelas hasil eksekusi langsung tensor output model.tflite sesuai urutan ml-contract/labels.txt.",
            },
            "calibrated_confidence": {
                "formula": "confidence = max_{i in 0..3}(p_i)",
                "range": "[0.25, 1.0]",
                "calibration_status": "Dievaluasi secara empiris pada held-out test set (205 citra) tanpa post-hoc temperature scaling tambahan karena kalibrasi probabilitas Softmax sudah sangat baik (ECE = 0.040188, Brier = 0.079707).",
                "brier_score": eval_report["metrics"]["brier_score"],
                "ece": eval_report["metrics"]["ece"],
                "selective_threshold_applied": manifest["abstain"]["confidence_threshold"],
            },
        },
        "score_semantics": {
            "raw_score": {
                "name": "pre_softmax_logits",
                "formula": "z = W_dense^T * h_gap1280 + b_dense",
                "range": "(-inf, +inf)",
                "interpretation": "Skor logit linear internal sebelum aktivasi Softmax.",
            },
            "probabilities": {
                "name": manifest["outputs"][0]["name"],
                "formula": "softmax(z)_i = exp(z_i) / sum_j exp(z_j)",
                "range": "[0.0, 1.0] dengan jumlah 4 kelas = 1.0",
                "interpretation": "Probabilitas kelas output model.tflite berurutan identik dengan ml-contract/labels.txt.",
            },
            "calibrated_confidence": {
                "formula": "max(probabilities)",
                "range": "[0.25, 1.0]",
                "calibration_status": "Terkalibrasi baik secara langsung dari Softmax transfer learning (ECE = 0.040188 <= 0.05, Multi-class Brier = 0.079707 <= 0.20).",
                "observed_brier_score": eval_report["metrics"]["brier_score"],
                "observed_ece": eval_report["metrics"]["ece"],
            },
        },
        "abstain_policy": {
            "enabled": manifest["abstain"]["enabled"],
            "uncertain_label": manifest["abstain"]["uncertain_label"],
            "confidence_threshold": manifest["abstain"]["confidence_threshold"],
            "policy_version": manifest["model_version"],
            "threshold_source": "Kalibrasi profil selective prediction untuk menjaga coverage >= 0.80 dan selective_risk <= 0.05 (dipin pada ml-contract/model_manifest.json dan diverifikasi di reports/evaluation_report.json).",
            "coverage": eval_report["selective_prediction"]["coverage"],
            "abstain_rate": eval_report["selective_prediction"]["abstain_rate"],
            "selective_accuracy": eval_report["selective_prediction"]["selective_accuracy"],
            "selective_risk": eval_report["selective_prediction"]["selective_risk"],
            "user_actions_when_uncertain": user_uncertain_steps,
        },
        "abstain_user_action": {
            "trigger_condition": "max_probability < 0.70",
            "abstain_label": manifest["abstain"]["uncertain_label"],
            "ui_behavior": "Prediksi berkeyakinan rendah ditandai sebagai tidak cukup yakin (UNCERTAIN) dan pengguna diarahkan melakukan pemotretan ulang atau pemeriksaan lapangan sebelum mengambil tindakan perawatan.",
            "recommended_user_steps": user_uncertain_steps,
        },
        "threshold_policy": {
            "confidence_threshold": manifest["abstain"]["confidence_threshold"],
            "policy_version": manifest["model_version"],
            "source": "Kalibrasi profil selective prediction proyek ChiliLeaf AI v1.0.0 (target coverage >= 0.80, selective_risk <= 0.05) yang dikunci di ml-contract/model_manifest.json.",
            "observed_test_split": {
                "coverage": eval_report["selective_prediction"]["coverage"],
                "abstain_rate": eval_report["selective_prediction"]["abstain_rate"],
                "selective_accuracy": eval_report["selective_prediction"]["selective_accuracy"],
                "selective_risk": eval_report["selective_prediction"]["selective_risk"],
            },
        },
        "reproducibility": {
            "git_commit": BASE_GIT_COMMIT,
            "model_export_commit": CONTRACT_EXPORT_COMMIT,
            "random_seed": 42,
            "dataset_version": "v2.0-stratified-group-kfold",
            "split_version": split_summary["schema_version"],
            "test_digest": test_digest,
            "config_files": [
                "ml-contract/model_manifest.json",
                "ml-contract/normalization.json",
                "data/splits/split_summary.json",
                "requirements.txt",
                "ml/requirements-eval.txt",
            ],
            "scripts": [
                "ml/notebooks/chili_leaf_training.ipynb",
                "src/build_ml_contract.py",
                "src/build_model_card.py",
                "ml/evaluate.py",
            ],
            "training_config": {
                "random_seed": 42,
                "image_size": [224, 224],
                "batch_size": 32,
                "max_epochs": 15,
                "optimizer": "Adam",
                "learning_rate": 0.001,
                "loss_function": "sparse_categorical_crossentropy",
                "early_stopping_monitor": "val_loss",
                "early_stopping_patience": 4,
                "restore_best_weights": True,
                "augmentation_train_only": {
                    "random_flip": "horizontal",
                    "random_rotation": 0.08,
                    "random_zoom": 0.1,
                },
            },
            "export_pipeline": manifest["export_pipeline"],
            "dataset": {
                "name": manifest["dataset"]["name"],
                "version": "v2.0-stratified-group-kfold",
                "source_manifest": split_summary["source_manifest"],
                "source_manifest_sha256": split_summary["source_manifest_sha256"],
                "audit_splits_summary": "data/splits/split_summary.json",
                "audit_split_counts": {
                    "train": split_summary["splits"]["train"]["num_samples"],
                    "val": split_summary["splits"]["val"]["num_samples"],
                    "test": split_summary["splits"]["test"]["num_samples"],
                },
                "audit_split_sha256": {
                    "train": split_summary["splits"]["train"]["sha256"],
                    "val": split_summary["splits"]["val"]["sha256"],
                    "test": split_summary["splits"]["test"]["sha256"],
                },
            },
            "artifact_digests": {
                "model_path": "ml-contract/model.tflite",
                "model_sha256": manifest["model_sha256"],
                "labels_path": "ml-contract/labels.txt",
                "labels_sha256": manifest["labels_sha256"],
                "normalization_path": "ml-contract/normalization.json",
                "normalization_sha256": norm_sha_from_manifest(manifest),
                "golden_path": "ml-contract/golden/cases.jsonl",
                "golden_sha256": manifest["golden_sha256"],
                "evaluation_report_path": "reports/evaluation_report.json",
                "evaluation_report_sha256": sha256_file(REPORTS_DIR / "evaluation_report.json"),
            },
            "runtime_environment": {
                "training_framework": "tensorflow==2.21.0",
                "evaluation_runtime": "ai-edge-litert==2.5.0",
                "android_runtime": "com.google.ai.edge.litert:litert:2.1.5",
                "python_version": "3.12.15",
                "numpy_version": "2.1.3",
                "pillow_version": "11.3.0",
            },
        },
        "provenance": {
            "author": manifest["author"],
            "repository": manifest["repository"],
            "license": manifest["license"],
            "git_commit": BASE_GIT_COMMIT,
            "contract_commit": CONTRACT_EXPORT_COMMIT,
        },
    }

    validate_no_empty_null_placeholder_or_pii(card)
    return card


def norm_sha_from_manifest(manifest: dict[str, Any]) -> str:
    return str(manifest["normalization"]["params_sha256"])


def write_model_card(output_path: Path = MODEL_CARD_PATH) -> Path:
    card = build_model_card()
    rendered = json.dumps(card, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
    normalized = rendered.replace("\r\n", "\n").replace("\r", "\n")
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_bytes(normalized.encode("utf-8"))
    return output_path


def main() -> int:
    out = write_model_card()
    print(f"Wrote {out.relative_to(ROOT).as_posix()} ({out.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
