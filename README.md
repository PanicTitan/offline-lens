# OfflineLens

**100% On-Device Visual Lens Scanner, Privacy Redactor, Object Cutout, and Photo Translator for Android**

OfflineLens is a private, offline-first visual lens studio for Android. Pick a photo, capture a full-resolution picture, or share an image from any app to detect and copy text, trigger instant smart actions (Wi-Fi, links, phones, emails, addresses, dates), decode and automatically repair damaged QR codes, redact sensitive PII, turns objects into transparent PNG cutouts, crop and rotate, search images on the web, or translate text right back onto the photo while keeping the original background, typography, and layout (almost) intact. Once your preferred language packs or optional local AI models are downloaded, every visual, redaction, and translation feature runs locally on your device without uploading images or text to external servers.

---

## Download APK

Pre-built Android APKs are generated automatically via **GitHub Actions** ([`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)):

- **GitHub Releases**: Open the repository's **Releases** page to download `OfflineLens-latest.apk` (updated automatically on pushes to `main`/`master`) or any versioned `OfflineLens-v*.apk` release, along with its `.sha256` checksum file.

> **Installing on Android**: Transfer or download the `.apk` on your Android 7.0+ device, tap it in your file manager, and allow **"Install unknown apps"** when prompted.

---

## Visual Showcase

### Detect-First OCR, Offline Photo Translation, and Interactive Object Cutout

<table>
  <tr>
    <th align="center">Detect Text &amp; Lens Toolbar</th>
    <th align="center">Offline Photo Translation (LaMa + Gemma)</th>
    <th align="center">Interactive Object Cutout (MagicTouch)</th>
  </tr>
  <tr>
    <td align="center"><img src="showcase/detect_ocr_boxes.png" width="240" alt="OfflineLens Detect mode highlighting OCR text lines over a photo" /></td>
    <td align="center"><img src="showcase/translate_photo_result.png" width="240" alt="Offline photo translation replacing English text with Portuguese while preserving the background windshield" /></td>
    <td align="center"><img src="showcase/object_cutout_magictouch.png" width="240" alt="Interactive MagicTouch object cutout lifting the subject with a glowing border for transparent PNG export" /></td>
  </tr>
</table>

### Compact QR Code Scanning and Native Text Selection Sheet (EN / PT-BR)

<table>
  <tr>
    <th align="center">In-Box QR Copy &amp; Open Link</th>
    <th align="center">Native Text Selection Sheet (Português BR)</th>
  </tr>
  <tr>
    <td align="center"><img src="showcase/qr_detection_overlay.png" width="260" alt="QR code detected with compact Copy and Open Link controls inside the QR bounding box" /></td>
    <td align="center"><img src="showcase/text_selection_sheet_ptbr.png" width="260" alt="Native Android text selection bottom sheet displayed in Brazilian Portuguese" /></td>
  </tr>
</table>

---

## Core Features

### Detect-First Visual Lens Workflow
- **Zero-Permission Photo Intake & Quick Settings Tile**: Pick photos with the system Android Photo Picker (`PickVisualMedia`), capture full-resolution pictures by delegating to the device camera app via `TakePicture`, share any image directly into OfflineLens from your gallery/browser/messaging apps, or launch straight from the Android **Quick Settings Tile**.
- **Multi-Script Offline OCR**: Bundled Google ML Kit recognizers cover Latin, Chinese, Japanese, Korean, and Devanagari scripts with majority-script voting and spatial paragraph grouping.
- **Two Configurable Text Selection Modes**: Use **Tap & Sheet** (default) to tap highlighted lines directly on the photo or open a full-text selection sheet, or switch to **Lens Direct Select** in Settings to place an invisible text layer over the image for native Android long-press and drag handles.
- **Smart Action Bar**: Automatically extracts and deduplicates actionable entities from OCR text and QR payloads-presenting quick action pills for **Wi-Fi credentials**, **Web Links**, **Phone Numbers**, **Email Addresses**, **Street Addresses**, and **Dates**.
- **QR Code Detection with Silent Auto-Repair**: Scans QR codes using official ML Kit and OpenCV preprocessing. When a code is blurry, skewed, low-contrast, or partially damaged, OfflineLens automatically runs multi-pass contrast, sharpening, and perspective recovery and places a compact action badge right inside the QR bounding box so nearby text stays unobstructed.
- **Interactive Crop & Rotate**: Rotate images in 90-degree steps, drag crop corners to isolate a region of interest, and automatically re-scan the cropped result.
- **Visual Web Search Shortcut**: Send the current photo or cropped selection straight to Chrome (or a compatible browser chooser) when you want an optional online visual search.

### Privacy Redact Mode
- **Optional Decision Maker AI**: Download the optional **Privacy Decision AI (EmbeddingGemma 2)** model to add semantic detection of personal names, physical addresses, and IDs completely offline.
- **Flexible Redaction & Export**: Tap any text line on the photo to hide or reveal it manually, choose between **Blur**, **Black Bar**, or **Pixelate** styles, and copy the redacted PNG to the clipboard or save/share it cleanly.

### Interactive Object Cutout (MagicTouch)
- **On-Device Subject Isolation**: Powered by the optional MediaPipe Tasks Vision Interactive Segmenter (`MagicTouch`), letting you tap or brush across any object to isolate it from the background completely offline.
- **Add & Erase Refinement Brushes**: Switch between positive Add strokes and negative Erase strokes, undo individual strokes, and preview the lifted subject with a glowing edge highlight over the darkened photo.
- **Tightly Cropped Transparent PNG Export**: Copy the transparent PNG cutout directly to the Android clipboard, save it to `Downloads` via scoped `MediaStore`, or share it with other apps.

### On-Demand Offline Photo Translation
- **5-Stage Local Translation Pipeline**: Translating an image runs whole-paragraph language detection and translation, erases original text while preserving textures, matches font style, and re-renders translated lines directly onto the photo.
- **Interactive Split-Wipe & Block Inspector**: Drag the split comparison slider to inspect the original photo against the translated result, tap any translated text block to copy original or translated paragraphs or refine them with Gemma LiteRT-LM, and save or share the final PNG.
- **Bilingual Interface & Clean HUD**: Full English and Brazilian Portuguese (`pt-BR`) UI localization that follows your system language by default and updates live when changed in Settings. The processing stats bar is hidden by default for a clean canvas and can be toggled on in Settings at any time.

### Visual Translation Pipeline Architecture

```text
[1. Image Ingestion]     Android Photo Picker, System Camera TakePicture, QS Tile, or Share Intent
         │
         ▼
[2. Multi-Script OCR, Paragraph Grouping & QR Auto-Repair]
         ├─ ML Kit Multi-Script OCR (Latin, Chinese, Japanese, Korean, Devanagari)
         ├─ Majority-script voting and spatial paragraph clustering with alignment detection
         └─ Parallel ML Kit + OpenCV multi-pass QR detection and automatic repair
         │
         ▼
[3. Auto Language Identification & Contextual Offline Translation]
         ├─ ML Kit Language ID with optional MediaPipe Language Detector backup (110+ languages)
         ├─ Translates complete paragraphs together so grammar and idioms stay coherent
         └─ Redistributes translated text across the original line geometry on clean word boundaries
         │
         ▼
[4. Hybrid 3-Tier Background Erasure, Otsu Color & OpenCV Text Style Analysis]
         ├─ Ink-aware polygon expansion to remove clipped glyphs and descenders cleanly
         ├─ OpenCV TextStyleAnalyzer: Distance Transform weight, Sobel + shear slant, font family
         ├─ Otsu luminance thresholding with perimeter sampling and paragraph ink harmonization
         ├─ Tier 1 (Flat/Uniform): Solid-Fill Fast (< 5 ms with zero ghosting)
         ├─ Tier 2 (Textured): Native C++ OpenCL GPU bridge or OpenCV 4.14.0 Telea
         └─ Tier 3 (Complex Textured Photos): Optional LiteRT GPU LaMa 512x512 neural inpainting
         │
         ▼
[5. Seamless Perspective Typography & Scoped Export]
         ├─ Baseline-angle alignment on tilted surfaces with matched font family, weight, and slant
         └─ Interactive Split-Wipe preview, Block Inspector, and scoped MediaStore PNG export
```

---

## Offline Models & Settings Manager

OfflineLens works **100% offline** out of the box using bundled ML Kit OCR, ML Kit Barcode Scanning, OpenCV 4.14.0 Telea inpainting, regex PII detection, and downloadable ML Kit Translate language packs (59+ languages). Inside **Settings & Offline AI**, you can download optional local models with one tap, import model files locally through Storage Access Framework, and enable or disable each downloaded model individually to free RAM without deleting the file.

| Model / Engine | File & Approximate Size | Activation Behavior | Role in App |
| :--- | :--- | :--- | :--- |
| **ML Kit OCR, QR & Translate** | Bundled + ~30 MB per language | **Always Active (Base)** | 5-script OCR, QR scanning, and fast offline translation (~150 ms) |
| **MediaPipe Language Detector** | `language_detector.tflite` (~315 KB) | **Toggleable once downloaded** | Ensemble backup for Language ID when ML Kit confidence is below 0.75 (110+ languages) |
| **LaMa Neural Inpainting (LiteRT)** | `lama_512_fp16.tflite` (~104 MB) | **Toggleable once downloaded** | High-precision 512x512 neural background reconstruction on textured photos with automatic GPU to CPU XNNPACK fallback |
| **Interactive Object Cutout (MagicTouch)** | `interactive_segmentation.task` (~17 MB) | **Toggleable once downloaded** | Tap or draw to lift subjects and copy, save, or share tightly trimmed transparent PNG cutouts |
| **Privacy Decision AI (EmbeddingGemma 2)** | `embeddinggemma-2-text-270m.litertlm` (~165 MB) | **Toggleable once downloaded** | On-device MediaPipe Decision Maker semantic PII detection for names, addresses, IDs, and secrets in Privacy Redact mode |
| **Gemma LiteRT-LM (Nuance Mode)** | `gemma-4-E2B-it.litertlm` (~1.6 GB) | **Toggleable once downloaded** | Replaces ML Kit Translate with on-device LLM translation for menus, idioms, and multi-line context, lazy-loaded on demand |

---

## Privacy, Permissions & Compatibility

- **Local-First Processing**: OCR, QR decoding, PII redaction, object cutouts, background inpainting, and translation all execute locally on your phone. Network access is only used when you choose to download language packs or optional AI models, or when you explicitly tap Visual Web Search or open a detected link.
- **Minimal Permissions**: Uses the zero-permission Android Photo Picker (`PickVisualMedia`), system camera capture via `TakePicture`, Storage Access Framework (`OpenDocument`), and scoped `MediaStore` exports. It never requests `CAMERA`, `READ_EXTERNAL_STORAGE`, or `READ_MEDIA_*` permissions.
- **Broad Android Support**: Supports **Android 7.0 (API 24) through Android 16 (API 36)**, with Material 3 Dynamic Color on Android 12+ and an adaptive fallback theme on older versions.

---

## Tech Stack & Project Structure

- **Application ID**: `io.github.panictitan.offlinelens`
- **UI**: Kotlin, Jetpack Compose, Material 3 (Dynamic Color with fallback theme), Edge-to-Edge `WindowInsets`, live EN / PT-BR localization
- **Vision & OCR**: Google ML Kit Text Recognition (5 scripts), ML Kit Barcode Scanning, OpenCV 4.14.0 Android SDK, optional CMake/JNI OpenCL bridge
- **On-Device AI**: ML Kit Language ID & Translate, MediaPipe Tasks (`tasks-vision`, `tasks-decision`, `tasks-text`), Google AI Edge LiteRT (`litert`, `litert-gpu`), LiteRT-LM (`litertlm-android`)
- **Storage & Networking**: Jetpack DataStore Preferences, OkHttp streaming model downloader, FileProvider clipboard and share export

```text
app/src/main/java/io/github/panictitan/offlinelens/
├── MainActivity.kt                      # Edge-to-edge Compose host and Share/View intent receiver
├── data/
│   ├── LocalModelManager.kt             # Streaming model downloads and SAF local file import
│   └── PreferencesRepository.kt         # DataStore settings (language, selection mode, stats bar, model toggles)
├── domain/model/
│   └── VisionModels.kt                  # Pipeline data classes, optional model catalog, and diagnostics
├── qs/
│   └── OfflineLensTileService.kt        # Android Quick Settings tile launcher
├── vision/
│   ├── ArTranslationPipeline.kt         # 5-stage visual translation orchestrator
│   ├── FrameSourceManager.kt            # Upright RGBA_8888 photo ingestion and EXIF normalization
│   ├── TextDetectorEngine.kt            # Multi-script ML Kit OCR with majority-script voting
│   ├── ParagraphContextGrouper.kt       # Spatial line clustering, alignment detection, and line splitting
│   ├── qr/
│   │   └── QrDetectionEngine.kt         # ML Kit + OpenCV multi-pass QR scanner and auto-repair engine
│   ├── redact/
│   │   ├── DecisionMakerPrivacyEngine.kt # MediaPipe Decision Maker AI semantic PII detector
│   │   ├── PrivacyRedactionRenderer.kt  # Blur, Black Bar, and Pixelate bitmap redaction renderer
│   │   └── RegexPiiDetector.kt          # Offline regex + checksum (Luhn / CPF) PII detector
│   ├── segment/
│   │   └── InteractiveSegmenterEngine.kt # MediaPipe MagicTouch interactive cutout and glow preview engine
│   ├── smart/
│   │   ├── SmartEntityExtractor.kt      # Entity parser for Wi-Fi, URLs, phones, emails, addresses, dates
│   │   └── SmartIconPlacementSolver.kt  # Collision-free overlay placement solver
│   ├── translation/
│   │   └── AutoTranslationEngine.kt     # ML Kit + MediaPipe LangID + lazy Gemma LiteRT-LM coordinator
│   ├── inpaint/
│   │   ├── InpaintEngine.kt             # Ink-aware solid erasure, Otsu color sampling, and 3-tier dispatcher
│   │   ├── LiteRtInpaintEngine.kt       # LaMa 512x512 LiteRT GPU/XNNPACK neural inpainting
│   │   └── OpenClNativeBridge.kt        # Optional native C++ OpenCL GPU JNI bridge
│   ├── style/
│   │   └── TextStyleAnalyzer.kt         # OpenCV font family, weight, and italic slant detector
│   ├── render/
│   │   └── ArOverlayCompositor.kt       # Perspective typography renderer matching family, weight, and color
│   └── export/
│       └── MediaExportEngine.kt         # Scoped MediaStore PNG export and FileProvider URI helper
└── ui/
    ├── AppLocaleHelper.kt               # Live EN / PT-BR locale provider across screens and modal sheets
    ├── TranslatorViewModel.kt           # Non-blocking offline initialization, Lens, Translate, Redact & Cutout state
    ├── TranslatorScreen.kt              # Top HUD, layered Back handling, intents, and modal sheet host
    └── components/
        ├── ImageModeView.kt             # Detect, Translate, Crop & Rotate, Redact, and Cutout studio container
        ├── ImageLensViewport.kt         # Interactive OCR overlays (Tap & Sheet and Lens Direct Select) & QR chips
        ├── ImageCropRotateView.kt       # Interactive crop rectangle and 90-degree rotation editor
        ├── ImageRedactView.kt           # Privacy Redact canvas, auto-detect controls, and PNG export bar
        ├── ImageSegmentView.kt          # MagicTouch brush canvas, glowing cutout preview, and PNG export bar
        ├── SmartActionOverlay.kt        # Smart Action Bar pills for detected entities
        ├── ViewportTransformMath.kt     # Safe-frame fit, zoom/pan clamping, and screen-to-image coordinate math
        ├── ArSplitViewport.kt           # Translated image canvas with interactive Split-Wipe comparison slider
        ├── LanguagePickerSheet.kt       # Target language selector and offline language pack downloads
        ├── ModelManagerSheet.kt         # Preferences, live pipeline diagnostics, and optional AI model cards
        ├── TextSelectionSheet.kt        # Native SelectionContainer full-text copy sheet
        └── BlockInspectorSheet.kt       # Per-paragraph copy and Gemma Nuance refinement sheet
```

Sample test images for verifying OCR, QR auto-repair, Privacy Redact, MagicTouch, and AR translation are included in [`test/`](test/README.md).

---

## Building Locally

### Prerequisites
- **JDK 21** (required by AGP 9.1.1 and Gradle 9.3.1)
- **Gradle 9.3.1** (or Android Studio)
- **Android SDK** with `platforms;android-36.1` (`compileSdk = 36`, `minorApiLevel = 1`)

### Commands
1. Build a debug or installable release APK:
   ```bash
   gradle :app:assembleDebug
   # or
   gradle :app:assembleRelease
   ```
2. Install **OfflineLens** on an Android device (ARM64 is recommended for LiteRT and OpenCV acceleration). Open the **Target Language** pill to download offline translation packs, and open **Settings & Offline AI** to optionally fetch **MediaPipe Language Detector**, **LaMa Inpainting**, **MagicTouch Object Cutout**, **Privacy Decision AI**, or **Gemma LiteRT-LM**.

### GitHub Actions Release Signing (Optional)

The [`build-apk.yml`](.github/workflows/build-apk.yml) workflow works out of the box without any secrets by falling back to debug-key signing so every CI APK is immediately installable on Android.

To sign CI release APKs with your own persistent upload/release keystore (recommended before distributing updates, since switching from a debug-signed APK to a release-signed APK requires uninstalling the earlier build first), add these four repository secrets under **Settings → Secrets and variables → Actions**:

| Secret | Description |
| :--- | :--- |
| `KEYSTORE_BASE64` | Base64-encoded `.jks` / `.keystore` file (`base64 -w 0 release.jks`) |
| `STORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | Key alias inside the keystore |
| `KEY_PASSWORD` | Key password |
