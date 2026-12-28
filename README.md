# Chili Leaf Disease Classification — ChiliLeaf AI

[![Android & ML CI](https://github.com/Central-Saga/Deny-Project4-ML-ChiliLeafDiseaseClassification/actions/workflows/android-ci.yml/badge.svg?branch=main)](https://github.com/Central-Saga/Deny-Project4-ML-ChiliLeafDiseaseClassification/actions/workflows/android-ci.yml)

Aplikasi Android **offline-first** berbasis Kotlin, Jetpack Compose, dan LiteRT (TensorFlow Lite) untuk mengklasifikasikan penyakit daun cabai menjadi 4 kelas: **Anthracnose**, **Cercospora Leaf Spot**, **Fresh Leaf**, dan **Leaf Curl Disease**.

## Prasyarat

Untuk menjalankan proyek dari nol (pipeline ML Python dan aplikasi Android):

- **Java Development Kit (JDK):** JDK 17 (`jvmToolchain(17)` pada Gradle; kompatibel juga dengan JDK 21 di CI)
- **Android Toolchain:** Android Studio (disarankan Ladybug/Meerkat+), Android SDK (`compileSdk = 36`, `minSdk = 24`, `targetSdk = 36`), Gradle Wrapper (`android-app/gradlew` / `android-app/gradlew.bat`), AGP `9.1.1`, Kotlin `2.2.10`, KSP `2.3.4`, Hilt `2.59.2`
- **Python Environment:** Python `3.10+` (CI memakai Python `3.12`) dengan `pip` dan `venv`
  - Instalasi penuh pipeline ML: `requirements.txt` (seluruh dependensi di-pin `==`)
  - Instalasi ringan evaluasi & kontrak ML (tanpa TensorFlow): `ml/requirements-eval.txt`
- **Perangkat / Emulator (opsional untuk Demo & Instrumented Test):** Perangkat Android fisik dengan USB Debugging aktif atau Android Emulator (API 30+)
- **Koneksi Internet:** Hanya dibutuhkan saat instalasi dependensi awal (`pip` dan Gradle). Setelah APK terpasang, seluruh inferensi ML berjalan **100% offline** tanpa izin `INTERNET`.

## Arsitektur & Struktur Proyek

Aplikasi Android menerapkan Clean Architecture MVVM 6 paket (`ui/`, `domain/`, `data/`, `ml/`, `di/`, `core/`):

- `ml-contract/` — Satu sumber kebenaran kontrak ML (`model.tflite`, `labels.txt`, `normalization.json`, `model_manifest.json`, `golden/`)
- `ml/` — Pipeline ML & dokumentasi model:
  - `ml/prepare.py` — Verifikasi split & anti-leakage 8 indikator (`--check-split`)
  - `ml/train.py` — Entrypoint pelatihan MobileNetV2 deterministik (`--seed`, `--dry-run`)
  - `ml/evaluate.py` — Evaluator LiteRT ringan (`--model`, `--split`, `--out`, `--verify-only`)
  - `ml/export.py` — Entrypoint ekspor TFLite & verifikasi SHA-256 kontrak (`--verify-only`)
  - `ml/model_card.json` & `ml/dataset_card.json` — Model card & dataset card terstruktur
  - `ml/notebooks/` — Notebook eksperimen & reproduksi pelatihan
  - `ml/models/` & `ml/results/` — Artefak model & hasil evaluasi
- `data/splits/` — Daftar partisi `train.csv`, `val.csv`, `test.csv`, dan `split_summary.json`
- `reports/` — Laporan evaluasi resmi (`evaluation_report.json`)
- `android-app/` — Aplikasi Android Kotlin modern (100% Jetpack Compose, Hilt + KSP, `ktlint`, `detekt`, `allWarningsAsErrors = true`)
  - `android-app/app/src/main/java/com/example/chilileafdisease/{ui,domain,data,ml,di,core}/`
- `tests/` & `ml/tests/` — Suite pengujian kontrak ML, model card, dataset card, split leakage, PII hygiene, dan entrypoint
- `docs/` — Dokumentasi teknis & tangkapan layar aplikasi

## Build

### 1. Setup Environment Python & Pipeline ML

Buat virtual environment dan pasang dependensi yang telah di-pin `==`:

```bash
python -m venv .venv
# Linux / macOS:
source .venv/bin/activate
# Windows PowerShell:
# .\.venv\Scripts\Activate.ps1

# Instalasi ringan untuk evaluasi, kontrak, dan test:
pip install -r ml/requirements-eval.txt pandas==2.2.3

# Atau instalasi penuh termasuk TensorFlow untuk training/ekspor:
pip install -r requirements.txt
```

Jalankan empat entrypoint pipeline ML (mode aman/verifikasi):

```bash
# 1. Verifikasi split & anti-leakage
python -m ml.prepare --check-split

# 2. Verifikasi konfigurasi training deterministik (dry-run)
python -m ml.train --dry-run --seed 42

# 3. Evaluasi model ekspor pada split test
python -m ml.evaluate --model ml-contract/model.tflite --split test --out reports/pred_test.csv

# 4. Verifikasi ekspor & integritas SHA-256 kontrak ML
python -m ml.export --verify-only
```

### 2. Build Aplikasi Android (Debug & Release)

Task Gradle `:app:syncMlAssets` otomatis menyalin `model.tflite`, `labels.txt`, `normalization.json`, dan `model_manifest.json` dari `ml-contract/` ke aset APK saat build tanpa mengunduh apa pun dari internet.

**Linux / macOS / Git Bash:**

```bash
cd android-app
./gradlew :app:syncMlAssets :app:assembleDebug
```

**Windows PowerShell:**

```powershell
cd android-app
.\gradlew.bat :app:syncMlAssets :app:assembleDebug
```

Output Debug APK: `android-app/app/build/outputs/apk/debug/app-debug.apk`

**Build Signed Release APK (R8 Minify + Resource Shrinking):**

1. Salin `android-app/keystore.properties.example` menjadi `android-app/keystore.properties` (tidak di-track Git) dan isi path keystore, alias, serta password.
2. Jika `keystore.properties` tidak ada, Gradle otomatis memakai debug signing fallback agar CI tetap berjalan.
3. Jalankan:

```bash
cd android-app
./gradlew :app:assembleRelease
```

Output Release APK: `android-app/app/build/outputs/apk/release/app-release.apk`

## Test

### 1. Pengujian Python (Kontrak ML, Split, Card, PII Hygiene, & Entrypoint)

```bash
python -m unittest discover -s tests -p "test_*.py" -v
python -m unittest discover -s ml/tests -p "test_*.py" -v
python -m ml.prepare --check-split
```

### 2. Quality Gate & Unit Test Android (ktlint, detekt, JVM Unit Test + 69 Audit Contract Tests)

**Linux / macOS / Git Bash:**

```bash
cd android-app
./gradlew :app:syncMlAssets ktlintCheck detekt :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest --no-daemon
```

**Windows PowerShell:**

```powershell
cd android-app
.\gradlew.bat :app:syncMlAssets ktlintCheck detekt :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest --no-daemon
```

### 3. Instrumented Test pada Emulator / Perangkat

```bash
cd android-app
./gradlew connectedDebugAndroidTest --stacktrace
```

Ringkasan CI otomatis di `.github/workflows/android-ci.yml`:

| CI Job | Perintah Utama | Cakupan Verifikasi |
|---|---|---|
| **`unit`** | `./gradlew ktlintCheck detekt testDebugUnitTest assembleDebug assembleRelease` | `ktlintCheck` (0 pelanggaran), `detekt` (0 pelanggaran, 0 baseline), `107` JVM unit test (termasuk `69/69` `audit_*`), serta build APK debug & release |
| **`instrumented`** | `./gradlew connectedDebugAndroidTest` *(API 30 `google_apis` `x86_64`)* | Inferensi LiteRT nyata di perangkat/emulator dan paritas orientasi EXIF `Bitmap`/`Matrix` |
| **`ml`** | `python -m ml.evaluate ...` & `unittest discover` (`ml/tests` + `tests`) | Evaluasi standalone LiteRT, reproduksibilitas notebook, kontrak ML, model/dataset card, split leakage, PII hygiene, dan entrypoint |

## Demo

Panduan menjalankan demo aplikasi **ChiliLeaf AI** secara end-to-end dan **100% offline**:

1. **Pasang & Jalankan Aplikasi:**
   - Buka folder `android-app/` di Android Studio atau pasang APK hasil build (`adb install android-app/app/build/outputs/apk/debug/app-debug.apk`).
   - Aktifkan **Airplane Mode** pada perangkat/emulator untuk membuktikan inferensi berjalan sepenuhnya offline.
2. **Beranda (`HomeScreen`):**
   - Tampilkan ringkasan aplikasi dan 4 kondisi daun cabai yang didukung.
3. **Deteksi Daun (`InspectionScreen`):**
   - Pilih gambar daun cabai dari galeri (Photo Picker tanpa izin penyimpanan legacy) atau ambil foto langsung menggunakan kamera.
   - Tunggu indikator pemrosesan (inferensi dijalankan di luar main thread via `@DefaultDispatcher` / `withContext`).
   - Amati hasil prediksi kelas, skor probabilitas Softmax per kelas, rekomendasi penanganan awal, atau status **`UNCERTAIN` (abstain)** bila tingkat keyakinan berada di bawah ambang kebijakan.
4. **Riwayat (`HistoryScreen`):**
   - Buka tab Riwayat untuk melihat hasil pemindaian yang tersimpan secara lokal beserta waktu deteksi dan foto daun.
5. **Panduan Penyakit (`GuideScreen`):**
   - Buka tab Panduan untuk melihat ciri visual dan langkah penanganan awal keempat kondisi daun cabai.
6. **Penanganan Error:**
   - Uji pembatalan pemilihan galeri/kamera untuk memastikan aplikasi tetap stabil dan menampilkan umpan balik yang jelas.

### Tangkapan Layar Aplikasi

| 1. Home Screen | 2. Detection & Classification |
|---|---|
| ![ChiliLeaf AI Home](docs/screenshots/01-home.jpeg) | ![ChiliLeaf AI Detection](docs/screenshots/02-detection.jpeg) |

| 3. Detection History | 4. Disease Guide |
|---|---|
| ![ChiliLeaf AI History](docs/screenshots/03-history.jpeg) | ![ChiliLeaf AI Disease Guide](docs/screenshots/04-guide.jpeg) |

## Spesifikasi Model & Evaluasi

| Properti | Nilai |
|---|---|
| File model kontrak | `ml-contract/model.tflite` (sinkron dengan `ml/models/mobilenetv2_chili_float32.tflite`) |
| Arsitektur | MobileNetV2 (pretrained ImageNet, fine-tuned 4 kelas) |
| Format & Dtype | TensorFlow Lite (`.tflite`), `float32`, layout `NHWC` |
| Ukuran input | `224 × 224` RGB (`letterbox_pad_white`, rentang `[0, 255]`, `Rescaling(1/127.5, offset=-1)` di dalam model) |
| Jumlah kelas | 4 (`Anthracnose`, `Cercospora Leaf Spot`, `Fresh Leaf`, `Leaf Curl Disease`) |
| SHA-256 model | `989f6ce8af959779c524ba7e85254e6de957d4145ad51ece341a3a3fdea47159` |
| Runtime Android | LiteRT (CPU, 100% offline) |

### Hasil Evaluasi Test Set (`205` Citra, `data/splits/test.csv`)

| Metrik | Hasil |
|---|---|
| Test Accuracy | 94.15% |
| Macro Precision | 95.04% |
| Macro Recall | 92.72% |
| Macro F1-score | 93.22% |
| Weighted F1-score | 94.01% |

### Batasan

- Prediksi bergantung pada kualitas foto, pencahayaan, dan latar belakang daun.
- Hasil klasifikasi merupakan alat bantu awal dan bukan diagnosis agronomi definitif; untuk hasil `UNCERTAIN`, ulangi pemotretan daun tunggal yang fokus dan berkonsultasilah dengan penyuluh pertanian.

## Lisensi

Proyek ini dirilis sebagai perangkat lunak sumber terbuka di bawah [MIT License](LICENSE).
