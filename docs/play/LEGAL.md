# Legal: licences, the face-model question, our own licence, names and words

Tags: **CONFIRMED (URL, read 25 Dec 2026)** means the page text said it. **UNVERIFIED** means memory, a search summary, a page that was blocked or unreadable, or my inference. Copyright lines and licence names are given exactly as written in the licence files (they are facts the notices need). Prose from web pages is quoted as one short phrase per page at most; the rest is paraphrased. This is research, not legal advice. Where a law is involved, ask a lawyer before shipping People in any region that has a biometric law.

Code state read: main aa92dc7, plus branch `feat/livetext` for the OCR notices. **Owner decisions of 25 Dec 2026 are recorded in section 1 and in the sections it points to.**

## 1. What needs deciding, and what was decided

| Question | Decision (owner, 25 Dec 2026) | Where |
|---|---|---|
| Does People (face grouping) ship in the Play build? | **Yes, in release 1, opt-in, with the seven conditions** (option A) | Sections 3.5 and 3.6 |
| What do users read about our licence in the Play build? | **Option A**: reword About, keep PolyForm Strict for the code | Section 5.3 has the exact sentences |
| Which legal owner publishes the app? | **A person** (personal account) | Section 5.4 |
| What is the store name? | **Not decided.** A names agent is choosing; `docs/brand/NAMES.md` will land on main. None of the six candidates in section 6 is clear | Section 6; the files to change are listed in `README.md` |
| Cutout and Live Text models: bundled or downloaded? | **Downloaded on request** through the catalogue, with the same consent flow as Smart search. Only the two People face models are inside the APK | Section 2 tables; `DATA-SAFETY.md`, `PERMISSIONS.md` |

## 2. (a) Everything inside the app: licence, duty, and whether the notices cover it

How the in-app licence screen works: `settings/OpenSourceLicences.kt` lists libraries and models with their licence; unit tests check that every library group on the release classpath is covered and that each licence has its full text in `res/raw`. `NOTICE` and `licenses/` carry the same list for the repository. The release classpath has 192 artifact lines (`app/src/test/resources/shipped-artifacts.txt`).

### Libraries

Licences are what the project's own `NOTICE` and `OpenSourceLicences` state. "Upstream" is what I read in each project's repository on 25 Dec 2026 (the LICENSE file and the repository root, for a NOTICE file). Apache-2.0 section 4(d) only requires reproducing a NOTICE file if the project ships one.

| Library (Maven groups) | Licence in the app | Upstream LICENSE read | NOTICE file upstream | Copyright line seen | Covered in app screen and NOTICE? |
|---|---|---|---|---|---|
| AndroidX and Jetpack Compose (`androidx.*`, including `heifwriter`, `work`, `emoji2`) | Apache-2.0 | CONFIRMED (https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/LICENSE.txt): generic Apache text, no copyright line. Per-file headers carry the holder (heifwriter: "Copyright 2018 Google Inc.") | None at the root | Per file; holders differ by module | Yes, one entry |
| Media3 (`androidx.media3`) | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/androidx/media/release/LICENSE) | None | Not read | Yes |
| Material icons | Apache-2.0 | CONFIRMED for `google/material-design-icons` (README: "under the Apache License Version 2.0"). Whether the app's artifact is built from that repo: UNVERIFIED | None | Not read | Yes |
| Compose Multiplatform parts | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/JetBrains/compose-multiplatform/master/LICENSE.txt): "Copyright 2020-2021 JetBrains s.r.o. and and respective authors and developers." (the doubled word is in the file) | None | As quoted | Yes |
| Kotlin | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/JetBrains/kotlin/master/license/LICENSE.txt) | **Yes**: `license/NOTICE.txt`, "NOTICE file corresponding to the section 4 d ... for the Kotlin Compiler distribution", "Copyright 2010-2024 JetBrains s.r.o and respective authors and developers". It is for the compiler distribution; whether the stdlib artifact needs it: UNVERIFIED | As quoted | Yes (licence only) |
| kotlinx.coroutines | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/Kotlin/kotlinx.coroutines/master/LICENSE.txt): "Copyright 2000-2020 JetBrains s.r.o. and Kotlin Programming Language contributors." | **Yes**: `license/NOTICE.txt`, "Copyright 2016-2025 JetBrains s.r.o and contributors" | As quoted | Yes (licence only) |
| kotlinx.serialization | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/Kotlin/kotlinx.serialization/master/LICENSE.txt) | **Yes**: `license/NOTICE.txt`, "Copyright 2017-2019 JetBrains s.r.o and respective authors and developers" | As quoted | Yes (licence only) |
| Coil (core, compose, gif) | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/coil-kt/coil/main/LICENSE.txt): "Copyright 2026 Coil Contributors" | None | As quoted | Yes |
| Okio | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/square/okio/master/LICENSE.txt); README: "Copyright 2013 Square, Inc." | None | As quoted | Yes |
| Accompanist Drawable Painter | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/google/accompanist/main/LICENSE); README: "Copyright 2020 The Android Open Source Project" | None (its `ASSETS_LICENSE.txt` covers sample fonts in the repo, which are not in the library artifact: my inference) | As quoted | Yes |
| Guava, failureaccess, ListenableFuture | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/google/guava/master/LICENSE) | None | Not found | Yes |
| Gson | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/google/gson/main/LICENSE); README: "Copyright 2008 Google Inc." | None | As quoted | Yes |
| Error Prone annotations | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/google/error-prone/master/COPYING) | None | Not found | Yes |
| JSpecify | Apache-2.0 | CONFIRMED (https://raw.githubusercontent.com/jspecify/jspecify/main/LICENSE) | None | Not found | Yes |
| **JSR 305 annotations** (`com.google.code.findbugs:jsr305` 3.0.2) | Apache-2.0 | **Conflict.** The Maven POM says "The Apache Software License, Version 2.0" (CONFIRMED, https://repo1.maven.org/maven2/com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.pom). The licence file distributed with the JSR-305 reference implementation, in two mirrors (https://android.googlesource.com/platform/prebuilts/misc/+/b2b163b841fa8fb36bc34eb060f8d4d77e779a5c/common/jsr305/LICENSE and an Apache Hadoop copy), opens "distributed under the terms of the New BSD license". The original project site is gone | Not found | Not found | Listed as Apache-2.0 in the app. **Gap, small:** if it is BSD, the BSD notice should be listed instead or as well. UNVERIFIED which is right |
| Tink (`com.google.crypto.tink`, 1.24.0) | Apache-2.0 | CONFIRMED (https://github.com/tink-crypto/tink-java LICENSE and the Maven POM) | None | Not found | Yes |
| Protocol Buffers (shaded inside Tink: the jar rule relocates `com.google.protobuf` into `com.google.crypto.tink.shaded.protobuf`; CONFIRMED, https://raw.githubusercontent.com/tink-crypto/tink-java/main/jar_jar_rules.txt) | BSD-3-Clause | CONFIRMED (https://raw.githubusercontent.com/protocolbuffers/protobuf/main/LICENSE): "Copyright 2008 Google Inc.  All rights reserved." | None | As quoted | Yes (`licenses/BSD-3-Clause-Protocol-Buffers.txt`) |
| ONNX Runtime (`com.microsoft.onnxruntime` 1.22.0) | MIT | CONFIRMED (https://raw.githubusercontent.com/microsoft/onnxruntime/main/LICENSE): "Copyright (c) Microsoft Corporation" | None. Its `ThirdPartyNotices.txt` (334,780 characters) lists components under BSD-3, Apache-2.0, MIT, MPL-2.0 (Eigen), BSL-1.0 and others | As quoted | Yes (`licenses/MIT-ONNX-Runtime.txt`). **Gap, see below** |
| Bouncy Castle (`org.bouncycastle`, 1.79) | "Bouncy Castle Licence" | CONFIRMED (https://www.bouncycastle.org/licence.html): "to be read the same way as the MIT license"; "Copyright (c) 2000 - 2026 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org)" (year as shown on the live page; the app's text carries the holder line) | None | As quoted | Yes (`licenses/Bouncy-Castle.txt`) |

### Models and data

| Item | Where it lives | Licence and copyright line | Duty | Covered today? | Gap |
|---|---|---|---|---|---|
| YuNet face detector `face_detection_yunet_2023mar.onnx` | In the APK (`assets/models/`) | MIT, "Copyright (c) 2020 Shiqi Yu" (the file also carries a contact address, left out here). CONFIRMED: https://raw.githubusercontent.com/opencv/opencv_zoo/main/models/face_detection_yunet/LICENSE, and the app's `licence_mit_yunet.txt` is the same text (compared 25 Dec 2026). The zoo directory README says "All files in this directory are licensed under MIT License" | Keep notice and licence | Yes | None found. Note: the zoo now also has `face_detection_yunet_2026may.onnx` (a re-export of the 2023 model, per the README as read) |
| SFace recogniser `face_recognition_sface_2021dec_int8.onnx` | In the APK | Apache-2.0 **as stated by the OpenCV Zoo directory** ("All files in this directory are licensed under Apache 2.0 License."). CONFIRMED (https://raw.githubusercontent.com/opencv/opencv_zoo/main/models/face_recognition_sface/LICENSE): the licence text has **no named copyright holder** (only the unfilled placeholder "Copyright [yyyy] [name of copyright owner]"). The README names the contributor "Yaoyao Zhong" and the converter "Chengrui Wang" but gives no copyright line. The upstream SFace repository (https://github.com/zhongyy/SFace, read 25 Dec 2026) **states no licence at all** | Keep the Apache text | Partly: the app lists "OpenCV Zoo" as the author | **Gap:** the credit "OpenCV Zoo" is not a copyright holder named in any file. Credit it as "SFace by Yaoyao Zhong and others, via the OpenCV Zoo (Apache-2.0)". The licence of the upstream code or weights by their authors is not stated anywhere I could read: UNVERIFIED |
| U-2-Net small `u2netp.onnx` | Decision 25 Dec 2026: downloaded on request from the rembg project's GitHub release (the catalogue, `ml/ModelCatalog.kt`). The file is not in the APK (`assets/models/cutout_u2netp.onnx` was removed on `feat/cutoutdl`) | The U-2-Net repository LICENSE is Apache-2.0 with **no filled copyright line** (only "Copyright [yyyy] [name of copyright owner]"; CONFIRMED, https://raw.githubusercontent.com/xuebinqin/U-2-Net/master/LICENSE). The ONNX file is hosted by rembg (MIT, "Copyright (c) 2020 Daniel Gatis"; CONFIRMED, https://raw.githubusercontent.com/danielgatis/rembg/main/LICENSE.txt). rembg's README says "Model weights carry their own licenses, independent of rembg's MIT license" and does not state a licence for u2netp | Keep the Apache text | Yes (Apache, author "Xuebin Qin and the U-2-Net authors") | **Gap:** the author name is a citation, not a copyright line, and the licence of the converted weights is inferred from the U-2-Net repo (UNVERIFIED) |
| CLIP ViT-B/32 int8 (`vision_model_quantized.onnx`, `text_model_quantized.onnx`) plus `vocab.json`, `merges.txt`, `preprocessor_config.json` | Downloaded on consent (`huggingface.co/Xenova/...`), not in the APK | MIT, "Copyright (c) 2021 OpenAI". CONFIRMED: https://raw.githubusercontent.com/openai/CLIP/main/LICENSE, and the app's `licence_mit_clip.txt` and `licenses/MIT-OpenAI-CLIP.txt` match it (compared 25 Dec 2026; this closes the NOTICE note "has not yet been compared"). The Xenova repository's card says "License: mit" as metadata and ships no licence file | Keep notice | Yes | **Read this:** the base model card (https://huggingface.co/openai/clip-vit-base-patch32, read 25 Dec 2026) says "Any deployed use case of the model - whether commercial or not - is currently out of scope." and that "surveillance and facial recognition" uses "are always out-of-scope". It states no licence field. This is intended-use text, not a licence term, and the code is MIT. It is the kind of line a cautious reviewer will quote. See section 4 |
| PP-OCRv4 detector and recogniser (`ch_PP-OCRv4_det_infer.onnx`, `ch_PP-OCRv4_rec_infer.onnx`) | Decision 25 Dec 2026: downloaded on request from `huggingface.co/SWHL/RapidOCR` (the catalogue, `ml/ModelCatalog.kt`). `feat/livetext` still bundles them in the APK: a builder changes that before it merges | PaddleOCR: Apache-2.0, "Copyright (c) 2016 PaddlePaddle Authors. All Rights Reserved." in the appendix (CONFIRMED, https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/LICENSE). RapidOCR: Apache-2.0, "Copyright (c) 2021 RapidOCR Authors. All rights reserved." (CONFIRMED, https://raw.githubusercontent.com/RapidAI/RapidOCR/main/LICENSE). The Hugging Face repo front matter says "license: apache-2.0". RapidOCR's `MODEL_LICENSES.md` says registered models are Apache-2.0 and "copyright Baidu and/or the applicable PaddleOCR rights holders", but its registry uses other file names than the SWHL files, so for these two files the evidence is the repo tag plus that notice by analogy (inferred). No NOTICE file in either repo (CONFIRMED) | Keep notices and licence | `feat/livetext` adds `licence_apache_2_paddleocr.txt`, `licence_apache_2_rapidocr.txt`, `licenses/Apache-2.0-PaddleOCR.txt`, `licenses/Apache-2.0-RapidOCR.txt` and both models in `OpenSourceLicences.models` | The character dictionary is not a separate download for the ONNX models (UNVERIFIED: not read from the model); RapidOCR says dictionaries and fonts "are not model artifacts and are not covered by" its Apache-2.0 declaration. No licence for the PaddleOCR dictionary file `ppocr_keys_v1.txt` is stated anywhere I could read. UNVERIFIED |
| Land mask `assets/map/land_0p25.bin`, made from Natural Earth 110m land | In the APK | Public domain. CONFIRMED (https://www.naturalearthdata.com/about/terms-of-use/): the terms put all Natural Earth raster and vector data in the public domain and say "Crediting the authors is unnecessary." Optional credit line: "Made with Natural Earth. Free vector and raster map data @ naturalearthdata.com." | None required | Not listed anywhere | **Gap, optional:** add one courtesy line to NOTICE and About. Not a legal duty |
| GeoNames `cities15000` place names | **Not in the APK.** `docs/places.md` says it is "Not bundled yet" | CC BY 4.0. CONFIRMED (https://download.geonames.org/export/dump/readme.txt): "This work is licensed under a Creative Commons Attribution 4.0 License". The CC deed says give credit, link the licence and "indicate if changes were made" | Credit if bundled | n/a | If it is ever bundled: add "Place names: GeoNames (geonames.org), CC BY 4.0, modified (filtered to places with population > 15000)" (my wording, not GeoNames') to About and NOTICE. GeoNames prescribes no verbatim credit line (CONFIRMED, https://www.geonames.org/export/) |
| The app's own four looks, dot-matrix glyphs | In the APK | Our own work. The dot font is our own 5 by 7 glyph table (`DotFont.kt`), no font file | None | n/a | None. Third-party font files: none found in `res/font` or assets |

### Gaps to fix, in order of weight

1. **ONNX Runtime third-party notices.** ONNX Runtime's `ThirdPartyNotices.txt` lists components that carry their own notices (BSD-3, Apache-2.0, MPL-2.0 for Eigen, and others). I found no primary statement that these must be shipped with a binary redistribution, and I did not open the published AAR to see whether it already carries them (UNVERIFIED). The BSD-3 and Apache-2.0 licences themselves do require notices in binary redistributions, so the safe course is to include `ThirdPartyNotices.txt` (as a licence page in the app and in `licenses/`) for the version in use. This is the biggest open licensing item. ONNX Runtime 1.22.0 is also not the latest: Maven Central metadata read on 25 Dec 2026 shows 1.32.0 as the latest release (CONFIRMED, https://central.sonatype.com/artifact/com.microsoft.onnxruntime/onnxruntime-android).
2. **SFace credit line.** Reword as in the table.
3. **Live Text licence screen** and `NOTICE`: already added on the branch; confirm after merge, and check the wording says the models are downloaded, not bundled.
4. **Apache-2.0 NOTICE files.** Of the Apache libraries above, Kotlin, kotlinx.coroutines and kotlinx.serialization have a `license/NOTICE.txt` (CONFIRMED, listed in the table). Apache-2.0 section 4(d) says to reproduce a NOTICE's contents if the work ships one. Whether the published artifacts (not the source repositories) carry those NOTICE files was not checked: UNVERIFIED. The safe course is to add the three NOTICE texts to the app's licence page.
5. **JSR 305** licence (Apache or New BSD): resolve it, see the table.
6. **Natural Earth credit**: optional.
7. **Licence text from upstream.** The CLIP and YuNet texts in the app were compared with upstream. The Apache-2.0 text in the app (`licence_apache_2_0.txt`) is described by `NOTICE` as the standard text without the unfilled "How to apply" appendix. Not re-compared in this pass.
8. **OCR character dictionary** (`feat/livetext`): RapidOCR says dictionaries and fonts are outside its Apache-2.0 declaration, and no licence for the PaddleOCR dictionary file was found. Whether the ONNX files embed their character list was not checked (UNVERIFIED). Ask the Live Text builder which dictionary file is downloaded or built in, if any, and find its licence before release.

## 3. (b) People: the training-data question and the biometric laws

The app ships two face models inside the APK: YuNet (finds faces) and SFace (turns a face into a list of numbers so similar faces can be grouped). Both come from the OpenCV Zoo. The licences cover the files (section 2). They do not say what pictures the models learned from. This section is what is publicly known about that, what Play and biometric laws say about face grouping that never leaves the phone, and the options.

### 3.1 What is known about the training data

| Item | What a primary page says | What it does not say |
|---|---|---|
| YuNet (`face_detection_yunet_2023mar`) | CONFIRMED: the zoo README points to `libfacedetection.train` for training; that repo says "YuNet face detection training on WIDER Face." (https://github.com/ShiqiYu/libfacedetection.train, read 25 Dec 2026). The zoo reports accuracy on the WIDER Face validation set | No primary page says the released zoo weights were trained on the WIDER Face training split. The YuNet paper pages returned an error (HTTP 503 three times), so I could not read its training-set sentence. "Trained on WIDER FACE" is strongly implied, not stated. UNVERIFIED whether other data was used |
| WIDER FACE | CONFIRMED (the paper, via https://ar5iv.labs.arxiv.org/html/1511.06523): images were selected from the public WIDER dataset, "retrieved using search engines like Google and Bing", 32,203 images | The dataset's official terms page (http://shuoyang1213.me/WIDERFACE/) failed with a certificate error, and I did not work around it. The paper has no licence statement. A Hugging Face loader labels the dataset "CC BY-NC-ND 4.0" (CONFIRMED on https://huggingface.co/datasets/CUHK-CSE/wider_face), but that is a third party's label: UNVERIFIED as the authors' terms |
| SFace (`face_recognition_sface_2021dec_int8`) | CONFIRMED (https://raw.githubusercontent.com/opencv/opencv_zoo/main/models/face_recognition_sface/README.md): "Model files encode MobileFaceNet instances trained on the SFace loss function". The paper (https://arxiv.org/abs/2205.12010) trains ResNet models on CASIA-WebFace, VGGFace2 and MS1MV2; its abstract names the same three databases | **No primary page says which dataset the zoo's MobileFaceNet weights used.** The README names no dataset. Any statement that the app's SFace file was trained on MS-Celeb-1M, VGGFace2 or CASIA-WebFace is UNVERIFIED. The earlier note in `docs/models.md` section 2 ("UNVERIFIED: which of them the zoo weights were trained on") stands |
| MS-Celeb-1M (and MS1MV2, a refinement of it) | News (secondary): Microsoft took the dataset down in 2019; it told the Financial Times "the research challenge is over" (VICE, https://www.vice.com/en/article/microsoft-deleted-a-facial-recognition-database-but-its-not-dead/, 6 Jun 2019). A watchdog site (https://exposing.ai/msceleb/) says the original page described it as for "non-commercial research purpose only" and that msceleb.org has been terminated. CONFIRMED (the SFace paper): "MS1MV2 database is a refined version of MS-Celeb-1M database" | No primary Microsoft statement found |
| VGGFace2 | CONFIRMED (https://www.robots.ox.ac.uk/~vgg/data/vgg_face2/): the download links are "no longer available from this website", and the page says the images come from Google Image Search | No reason, date, licence or consent statement on that page |
| CASIA-WebFace | CONFIRMED (the dataset paper, https://ar5iv.labs.arxiv.org/html/1411.7923): crawled from IMDb celebrity pages, 10,575 subjects, 494,414 images | The official terms page timed out. A copy of its text in a search snippet (secondary) says "released for research and educational purposes" and needs a signed agreement from a department head. UNVERIFIED |
| Other models trained on such sets | CONFIRMED (https://github.com/deepinsight/insightface): InsightFace states that its training data and the models trained with it are "available for non-commercial research purposes only". That is InsightFace's own licence for its own models; it is why the plan lists InsightFace weights as not allowed | It says nothing about OpenCV Zoo or SFace |

### 3.2 Has anyone ruled on the weights?

Nothing found (an absence in my searches, not proof). The FTC "algorithmic disgorgement" orders were against the companies that collected the data without proper consent, each a settlement: Everalbum/Paravision (the Ever app's own users' photos; https://www.ftc.gov/news-events/news/press-releases/2021/01/california-company-settles-ftc-allegations-it-deceived-consumers-about-use-facial-recognition-photo, 2021), WW/Kurbo (children under 13, 2022), Cambridge Analytica (2019) and Rite Aid (a proposed order, 2023). Clearview AI was fined EUR 30.5 million by the Dutch authority in 2024 (https://www.edpb.europa.eu/news/national-news/2024/dutch-supervisory-authority-imposes-fine-clearview-because-illegal-data_en) over its own scraping service. None of these is about a third party that downloads a public model file. All CONFIRMED as press releases read 25 Dec 2026, except the Clearview settlement details, which are news (secondary).

### 3.3 Is there a cleaner model?

No ready replacement was found for the recogniser with both a permissive licence and a primary page that states consented or synthetic training data (CONFIRMED absences in the pages below, read 25 Dec 2026):

- **A detector**: Google's MediaPipe BlazeFace short-range model card (https://storage.googleapis.com/mediapipe-assets/MediaPipe%20BlazeFace%20Model%20Card%20(Short%20Range).pdf, dated 9 June 2021) says it "was trained and evaluated on consented images of people using a mobile AR application" under the Apache License 2.0, and rules out surveillance and identity recognition as uses. It could replace YuNet, not SFace.
- **Recognisers**: dlib's ResNet was trained on "about 3 million faces" scraped from the internet (public-domain files, but the data is not consented: https://github.com/davisking/dlib-models). InsightFace models are non-commercial. A small MIT model on Hugging Face (VirtuoTuring) says it was trained on 23,660 face images from sources with "permissive reuse terms and/or explicit permission", but has no accuracy numbers (so grouping quality is UNVERIFIED). A synthetic-face model described in a blog reports 91 percent on LFW (the zoo reports 0.994 for SFace on an evaluation whose dataset it does not name), with no named licence. Microsoft's DigiFace-1M synthetic dataset is "for non-commercial research". Qualcomm's CavaFace was seen only as a search snippet: UNVERIFIED.

So swapping the model means trading quality for provenance, or training one from a clearly licensed dataset, which is a project of its own.

### 3.4 What the biometric and privacy laws say

Short version: the laws were written for companies that collect and keep face data. The app keeps face data only on the phone and sends it nowhere. Whether a software maker whose program runs on the user's own phone counts as "collecting" or "controlling" anything is **not settled in the texts I read**. The sources below say what they say; none addresses a photo app that groups faces on the device and has no server.

#### European Union (GDPR)

All CONFIRMED from the Regulation text (https://eur-lex.europa.eu/legal-content/EN/TXT/?uri=CELEX:32016R0679, read 25 Dec 2026; the page tool returns short fragments):

- **Art. 4(14), biometric data**: personal data from specific technical processing of a person's physical characteristics that allows or confirms unique identification, with facial images as the example.
- **Art. 9(1)**: processing biometric data to identify a person uniquely is prohibited unless an Art. 9(2) condition applies. (From memory, UNVERIFIED: explicit consent is one of those conditions. I did not read 9(2).)
- **Art. 2(2)(c)**: the Regulation does not apply to processing by a natural person "in the course of a purely personal or household activity".
- **Recital 18**: the exemption is for activity with no link to a professional or commercial activity, but the Regulation still applies to those who provide the means for such processing.
- **Art. 4(7), controller**: whoever determines the purposes and means of the processing.

What the European Data Protection Board (EDPB) guidance adds (all read 25 Dec 2026, from the PDFs):

- Guidelines 07/2020 (controller and processor, v2.1): a controller need not have access to the data (para 45); a provider of a system can be a joint controller if it takes part in setting the purposes and means, otherwise a processor (fn 29). **Silent** on a developer whose app runs only on the user's device and sends nothing to the developer.
- Guidelines 3/2019 (video devices, v2.0): footage is not biometric data under Art. 9 unless it has been specifically technically processed to help identify a person (para 74); Art. 9 needs the purpose of unique identification, and sorting people into categories without identifying anyone "does not fall under Article 9" (para 80). **Silent** on photo-library grouping and on processing that stays on a device.
- Guidelines 02/2021 (voice assistants, v2.0): the designer may act as a data controller (para 42), and footnote 12 says that if devices provide some service locally, the e-Privacy position would need to be reassessed. The EDPB itself did not assess the purely local case.
- CJEU Rynes (C-212/13, under the old 1995 directive): a camera that also films a public space is not "purely personal or household". That concerns a user, not a software maker.

My reading (UNVERIFIED, not legal advice): People groups faces to tell people apart in a library, which is distinguishing people and arguably identifying the same person across photos. It is therefore sensible to treat it as biometric processing for the user's own purposes. The user's own use is household. Whether the software maker is a controller of something that never reaches the maker is the open point. The risk goes up if any face data, name or vector leaves the phone (for example in a backup or a crash report). The app is built so it does not: the vectors and names are encrypted, excluded from backups and never sent (see `DATA-SAFETY.md`).

One caution the sources do not settle: the phone owner's opt-in is not consent from the other people whose faces appear in the photos. The EDPB video-device guidance (3/2019, around paras 77 to 79, a surveillance setting) discusses templates of people who have not consented. I found no source that applies it to photo-library grouping. A short consent screen that says what People does, before the first scan, is the safe companion in any case. The app has one: `ui/people/ConsentScreen.kt` (button "Turn on People"; text that face data is stored only on the phone, never backed up or shared, and that face vectors and names are encrypted).

#### United States

The US has no federal face-data law. Three states matter most, because their laws name face data or because they have a private right to sue. Statute texts for Illinois, Texas and California are from convenience copies (the official sites did not load for me), so they are secondary: UNVERIFIED against the official text. Washington's text is from the legislature's own site.

**Illinois (BIPA, 740 ILCS 14).** The one with the money attached: anyone aggrieved can sue for $1,000 (negligent) or $5,000 (intentional or reckless) per violation, or actual damages if higher (CONFIRMED on a FindLaw copy of 14/20, https://codes.findlaw.com/il/chapter-740-civil-liabilities/il-st-sect-740-14-20/, read 25 Dec 2026; the official ilga.gov pages timed out six times and Justia answered 403, so I did not read the official text). Definitions (same source, section 14/10): a "biometric identifier" includes a scan of face geometry; photographs are excluded; a "private entity" includes "any individual", so a solo developer counts. Section 14/15: an entity in possession of biometric data must publish a retention and destruction policy, and none may collect, capture or otherwise obtain it without written notice and a written release.

The key point for this app is whether the developer "possesses" or "collects" data that stays on the user's own phone. Courts have so far said no, in cases that match closely:

- **Barnett v. Apple Inc., 2022 IL App (1st) 220187** (Illinois Appellate Court, 23 Dec 2022; CONFIRMED, I read the full opinion from the Illinois courts' own PDF, 25 Dec 2026). Touch ID and Face ID data stayed on the user's device, Apple had no copy, and the features were optional. The court found Apple did not "possess" or "collect" the data: "we cannot find that Apple possesses plaintiffs' biometric information." Limits: decided on the plaintiffs' claims as written (the "pleadings"), by an appeals court below the Illinois Supreme Court; it distinguished cases where data went to the company's servers.
- **G.T. v. Samsung Electronics America (N.D. Ill., 24 July 2024)** (CONFIRMED text, read from a copy of the opinion hosted by a law school; the hosting is secondary, the words are the court's). The phone's pre-installed **Gallery app** groups faces on the device (face clustering, face vectors, pictures stacked together). The court dismissed: possession depends on control of the biometric data, "not whether it exercised control over the technology generating the Biometrics"; there was no allegation that the data went to Samsung; and an app that only groups unidentified faces, while the user decides whether to add names, is not capable of identifying a person. The Seventh Circuit upheld the dismissal on 7 Aug 2026 (No. 25-1120). I could NOT read that opinion directly (the host site answered 403). What I know of it is from a FindLaw page that quotes it, plus two law-firm and trade write-ups: it assumed without deciding that the data are biometric identifiers, held that possession, collection and capture all need some degree of control by the company over the data, and decided on the pleadings. UNVERIFIED in detail.
- **Rivera v. Google** (N.D. Ill.): face grouping in Google Photos, with templates held on Google's servers, got past a first motion in 2017 and failed in 2018 for lack of concrete injury. Secondary sources only (news and blog snippets): UNVERIFIED. It shows that server-side grouping is the risky shape.

What it means (my reading, not legal advice): the cases protect a design where the data stays on the device and the maker cannot reach it. This app fits that shape better than Apple's or Samsung's own apps, since the maker has no server and no access. They are rulings on the facts alleged, from lower courts, and the Illinois Supreme Court has not ruled on this point as far as I found. They do not carve out small developers. If any face data or names ever left the phone (cloud backup, a crash report that includes names, a future sync), the cases would not help.

**Texas (Business and Commerce Code 503.001).** A person may not "capture a biometric identifier" for a commercial purpose without informing the person and getting consent; a biometric identifier includes a record of face geometry. Only the attorney general enforces it; the penalty is up to $25,000 per violation. The text I read (a convenience copy, https://texas.public.law/statutes/tex._bus._and_com._code_section_503.001; the official site returned only a navigation page) does not define "commercial purpose", "capture" or "possesses", and I found no court decision on on-device processing: **unsettled** (UNVERIFIED).

**Washington (RCW 19.375, CONFIRMED on https://app.leg.wa.gov/RCW/default.aspx?cite=19.375.010, read 25 Dec 2026).** A person may not enroll a biometric identifier in a database for a commercial purpose without notice, consent, or a way to stop later use. "Commercial purpose" is defined around "the sale or disclosure to a third party" of the identifier for marketing; the definition of biometric identifier excludes photographs and recordings and data generated from them. Only the attorney general enforces it. On its text an app that sells or discloses nothing does not fit the definition, and a face vector made from a photograph is arguably data generated from a photograph. No case found either way: **text suggests no, unsettled** (my reading).

**California (CCPA/CPRA, Civil Code 1798.140).** The duties fall on a "business". The thresholds in the copy I read (FindLaw, https://codes.findlaw.com/ca/civil-code/civ-sect-1798-140/, secondary): revenue over $25 million (the inflation-adjusted figure: UNVERIFIED), or buying, selling or sharing the data of 100,000 or more consumers, or 50 percent of revenue from selling or sharing data. A free app with no sale or sharing is below all three on the text. "Sensitive personal information" includes "biometric information for the purpose of uniquely identifying a consumer". Whether a developer who never receives the data collects it: not answered by the text I read; no guidance found. **Unsettled, but the thresholds likely exclude a small free app** (UNVERIFIED).

#### India (Digital Personal Data Protection Act, 2023)

The Act applies to digital personal data processed in India and does not apply to data an individual processes for a personal or domestic purpose (s.3). A "Data Fiduciary" (the party with the duties) is whoever "determines the purpose and means of processing" (s.2). The version I could read is PRS India's copy of the Bill as introduced (https://prsindia.org/files/bills_acts/bills_parliament/2023/Digital%20Personal%20Data%20Protection%20Bill,%202023.pdf, read 25 Dec 2026). The enacted wording of s.3 matches on a third-party site (dpdpa.com), but I could not open the Gazette copy (the government site answered 403 or redirected): treat the section wording as CONFIRMED for the Bill and UNVERIFIED for the Act. The Bill has no special category for biometric data. The government's press note of 17 Nov 2025 says the DPDP Rules, 2025 were notified on 14 Nov 2025 with an 18-month phase-in (CONFIRMED, https://static.pib.gov.in/WriteReadData/specificdocs/documents/2025/nov/doc20251117695301.pdf, read 25 Dec 2026); the date the main duties start, around May 2027, is from search snippets only: UNVERIFIED. Whether a developer who ships the algorithm but never receives the data is a Data Fiduciary is **not answered** by the text, and I found no guidance. If the owner or the users are in India, this is the law most likely to apply.

#### Google Play and what Google and Apple say to users

- **Play policy.** The User Data policy page (https://support.google.com/googleplay/android-developer/answer/10144311, read 25 Dec 2026) contained no sentence about face recognition or biometric data in the text I got. The page tool summarises, so this is "not found", not "does not exist". Other policy pages (Photo/Video permissions, AI content) were read for other documents in this folder, not for this question. UNVERIFIED that Play has no face-data rule.
- **Data safety definition.** "Collect" is defined as transmitting data off the device, and data "only processed locally" is not declared (CONFIRMED, https://support.google.com/googleplay/android-developer/answer/10787469). That is the Play form's view; it does not decide the legal question above.
- **Google Photos does it, with limits.** The Help page for Face Groups (https://support.google.com/photos/answer/6128838, read 25 Dec 2026) says the feature "isn't available in all geographic regions" or all account types, that face models, groups and labels are kept until you delete them or the account is inactive for two years, and that the user can turn it off. It names no US state. A different Google page about a screensaver album that depends on face groups says "This feature isn't available in Europe, Illinois, or Texas" (https://support.google.com/chromecast/answer/6080931). That is the only primary page I found that names those states in this context. I found no primary Google page saying face grouping is off by default there: UNVERIFIED.
- **Apple Photos.** Apple's own privacy page says Photos uses on-device analysis to recognise faces and that Apple "does not access your photos or videos" (https://www.apple.com/legal/privacy/data/en/photos/, read 25 Dec 2026). The design this app uses is the same shape.

#### Summary: does the law reach on-device-only processing the maker never sees?

This table is neutral. It says where each source stands, not what a court would do.

| Law | Where it stands | Basis |
|---|---|---|
| GDPR (EU) | Unsettled | The household exemption protects the user. Whether the software maker is a controller depends on who determines the purposes and means. The EDPB guidance read does not cover purely local software, and says local processing would need to be reassessed |
| Illinois BIPA | Courts so far say no, on the pleadings; the state supreme court has not ruled | Barnett (read in full), G.T. v. Samsung N.D. Ill. (read in full), G.T. v. Samsung 7th Cir. (secondary sources only). They turn on control of the data. A server copy changes the answer |
| Texas CUBI | Unknown | "Commercial purpose" is not defined; no case found; attorney general only |
| Washington | Text suggests no; no case | The prohibition needs a "commercial purpose" built around sale or disclosure to a third party; attorney general only |
| California CCPA/CPRA | Unknown, small-business thresholds likely exclude a free app | Thresholds and "collects" definition from a secondary copy |
| India DPDP | Unsettled | Individual's personal use is exempt; developer status as "Data Fiduciary" not answered; main duties start later (about May 2027, UNVERIFIED) |

Not examined at all: other US states (for example Colorado, Connecticut, Virginia), the UK, Canada, Brazil, and the Play Photo and Video policy for face data. **This is not legal advice. Ask a lawyer before shipping People in any region with a biometric law.**

### 3.5 Options and recommendation

| | A. Ship People, opt-in, with conditions | B. Leave People out of the first Play release | C. Swap the face model |
|---|---|---|---|
| What changes | Nothing in the app. Doc and wording conditions below | The integrator hides or removes People for the Play build; the face models leave the APK (smaller download) | Replace YuNet and SFace with models whose training data is stated |
| Training-data risk | Remains. No ruling or primary statement found either way (section 3.1 and 3.2) | None for the first release | Not solved: no recogniser with both a permissive licence and a stated consented or synthetic training set exists in what I read (section 3.3). A detector swap only fixes half |
| Biometric-law risk | The on-device cases above fit this design. Not settled; no case is a safe harbour | None for the first release | Same as A |
| Cost | A lawyer's check before launch (an hour or two in the owner's country, UNVERIFIED estimate) | Work to gate the feature, one lost headline feature, and People becomes a later update that needs its own Data safety and consent review | A project: collect or find data, train, evaluate, then re-do licences |
| Reversibility | Can add B later by an update | Can add People back by an update | Can be done later in any case |

**Recommendation: A, with all of these conditions, or B if the owner wants no open legal question at launch.**

Conditions for A (each is true in the code today unless marked):

1. People stays off until the user taps "Turn on People" on the consent screen. No face code runs before that (`ml/PeopleRuntime.kt`, `ml/Consent.kt`).
2. Face vectors and names never leave the phone: encrypted, excluded from backup, no sync, and the log lines I read in `ml/` and `ui/people/` name no face, vector or person. The cloud backup (`docs/CLOUD_BACKUP.md`) carries photos, their thumbnails and an index of file metadata, and nothing in `backup/` reads face data. Keep it that way: any change that sends face vectors or names through it, and any sync or support upload that touches faces, turns the on-device reasoning above upside down. This needs a note in the project rules.
3. "Delete all face data" and "Turn off People" stay in the app (they exist, `ui/people/PeopleSettings.kt`).
4. The privacy policy keeps the "Faces (People)" section, including what is stored, where, how to delete, and that the data is never sent (it does).
5. Words: say "face grouping" and "People". Do not say "face recognition", "identify", "verify" or "match people" in the app, listing or screenshots.
6. Get a one-time lawyer check in the owner's jurisdiction before the production release, and before any release that adds face data leaving the phone.
7. Tell no one the training data is "clean". It is unknown (section 3.1).

Why A over B: Apple's Photos does this grouping on the device, Samsung's Gallery app does it on the device (the G.T. case above), the court cases that exist favour on-device designs, and the two model files carry stated licences (MIT for YuNet, Apache-2.0 for SFace as the OpenCV Zoo states it; the upstream SFace project states none, section 2). Why B is still a fair choice: it is the only option with no unknown for the first review, and People can arrive in an update. The cost is a lost feature and some integrator work.

**Decision (owner, 25 Dec 2026): A. People ships in release 1, opt-in.**

### 3.6 Checklist for A (the seven conditions)

"Type" says what kind of work it is: **code** and **copy** are for the builders, **owner** is for the owner alone. State is read from main aa92dc7 on 25 Dec 2026.

| # | Condition | Type | Who | State today | Done when |
|---|---|---|---|---|---|
| 1 | People stays off until the user taps "Turn on People". No face code runs before | code | builders | In code: `ml/Consent.kt`, `ml/PeopleRuntime.kt` (comment: "No face code runs before this"). `ml/EngineTest.kt` turns consent on; whether a test covers "consent off, no scan": UNVERIFIED | A test fails if a scan or the background pass can start while consent is off |
| 2 | Face vectors, names and crops never leave the phone: encrypted, no backup, no sync, no logs, no network | code, then copy | builders | In code: encrypted with a Keystore key, kept in `no_backup`, backup rules exclude it (`vault/BackupExclusionTest.kt`, `ReleaseHygieneTest.kt`), one network file (`NetworkOnlyInNetTest`), no log line in `ml/` or `ui/people/` names a face, vector or person. No written rule yet | One sentence in `docs/DEVELOPING.md`: "No face vector, name or crop leaves the device by any route (backup, share, log, crash report, sync). Changing that reopens `docs/play/LEGAL.md` section 3.4." |
| 3 | "Delete all face data" and "Turn off People" stay in the app | code | builders | Both exist (`ui/people/PeopleSettings.kt`, `ui/people/PeopleStates.kt`) | Keep them. Do not remove in a redesign |
| 4 | The privacy policy keeps the "Faces (People)" section | copy, then owner | builders, owner | Written (`PRIVACY-POLICY.md`, `site/privacy.html`). Not online yet | The owner hosts the page and pastes its URL in the Console and the app |
| 5 | Words: "face grouping" and "People"; never "face recognition", "identify", "verify" | copy | builders | The policy, listing and screenshot plan comply. **Two app strings do not**: `ui/people/PeopleStates.kt` line 73 shows "Face recognizer" for the SFace row, and `settings/OpenSourceLicences.kt` line 66 says "SFace face recognizer (People)" | Both say "face grouping model" or similar. A search for "recogni" in user-visible text then finds only words about Smart search (`SettingsRegistry.kt`, `SearchResults.kt`) |
| 6 | A one-time lawyer check in the owner's jurisdiction | owner | owner | Not done | Done before the production release. My suggestion: also before the closed test if a tester lives in Illinois, Texas or Washington. Again before any release that lets face data leave the phone |
| 7 | Never say the training data is "clean" | copy | builders, owner | No such claim in the app, the policy or the listing (I searched `app/src/main` for "trained on": no hit) | Keep it so. `docs/models.md` keeps its UNVERIFIED note on the SFace training data |

One extra the sources suggest, not part of the seven: the consent text could say that the people in the photos have not agreed (section 3.4, the caution about third persons). It is a one-sentence copy change; the body text is the constant `CONSENT_STAYS_BODY` in `ui/people/PeopleLogic.kt`.

## 4. (c) Model-card statements and attribution notes

### 4.1 CLIP: the "out of scope" text

CONFIRMED (https://huggingface.co/openai/clip-vit-base-patch32, read 25 Dec 2026): the base model's card says any deployed use of the model, commercial or not, is "currently out of scope". It also lists surveillance and facial recognition uses as always out of scope. The card states no licence in its metadata. The code repository is MIT, "Copyright (c) 2021 OpenAI" (section 2). The Xenova ONNX conversion that the app downloads carries `license: mit` as card metadata only (CONFIRMED, read 25 Dec 2026).

What this means:

- It is a statement of intended use by the researchers, not a licence condition. The licence that governs copying and use is the MIT text.
- The app uses CLIP to match a typed phrase to photos on the phone. It does not do facial recognition with it and does not run on any server.
- A reviewer who reads the card may still quote the line. If Google or a user asks, the answer is: "The model runs on the phone to rank the user's own photos for a typed phrase. It does not identify people and nothing is sent anywhere."
- Do not put CLIP's research-use caveats in the listing. Do not call the feature "recognition". Say "search your photos by describing them".

Not checked: any research paper statement on CLIP bias for search tasks. Not needed for the licence question.

### 4.2 People: the same kind of text

The MediaPipe BlazeFace short-range card (section 3.3) lists identity recognition as out of scope. If the owner swaps the detector, that card's out-of-scope line is the opposite problem: it says grouping faces by identity is not an intended use of that detector, even though it was trained on consented images. Check the card text again before relying on it.

### 4.3 Attribution texts to use

These are suggestions for the in-app licence page. They are not legal wording.

| Item | Suggested line | Basis |
|---|---|---|
| YuNet | "YuNet face detector. MIT licence. Copyright (c) 2020 Shiqi Yu. Via the OpenCV Zoo." | Licence text read, section 2 |
| SFace | "SFace face recogniser, by Yaoyao Zhong and others, via the OpenCV Zoo. Apache-2.0." | The upstream licence file names no holder; the README names a contributor. UNVERIFIED who holds the copyright |
| U-2-Net small (Cutout) | "U-2-Net by Xuebin Qin and others. Apache-2.0. ONNX file as hosted by rembg (MIT, Copyright (c) 2020 Daniel Gatis)." | Upstream licence file has no holder; rembg's does. The author names come from the U-2-Net project and are UNVERIFIED on a primary page I read |
| CLIP | "CLIP by OpenAI. MIT licence. Copyright (c) 2021 OpenAI. ONNX files by Xenova." | Section 2 |
| PP-OCRv4 (Live Text, `feat/livetext`) | "PaddleOCR models by PaddlePaddle Authors (Apache-2.0), converted and distributed by RapidOCR (Apache-2.0)." | Section 2 |
| Natural Earth | "Made with Natural Earth. Free vector and raster map data @ naturalearthdata.com." Optional: the terms say crediting is unnecessary. | CONFIRMED, section 2 |
| GeoNames | Only if bundled: "Place names from GeoNames (geonames.org), CC BY 4.0, changed: reduced to cities over 15,000 people." | CONFIRMED licence; the credit wording is mine |

## 5. (d) Our own licence (PolyForm Strict) and Google Play

### 5.1 What our licence says

The repository `LICENSE` is the PolyForm Strict License 1.0.0. CONFIRMED text (https://raw.githubusercontent.com/polyformproject/polyform-licenses/1.0.0/PolyForm-Strict-1.0.0.md, read 25 Dec 2026): the copyright licence is for any permitted purpose, "other than distributing the software or making changes or new works based on the software". Any noncommercial purpose is a permitted purpose. The licensee may not sublicense or transfer the licence, and the terms do not stop the licensor from licensing anyone else.

Plain English: other people may read the code and use the software for noncommercial purposes. They may not hand out copies, and they may not make changed versions. Only the copyright holder can do those things. It is a source-available licence, not an open-source one, so the app and the listing must not call it "open source".

(The official page https://polyformproject.org/licenses/strict/1.0.0/ with a trailing slash answered 404 on 25 Dec 2026. The text above is from the project's tagged raw file, which is the licence itself.)

### 5.2 Does it stop us from publishing on Play?

No, as far as I can find. This is the reasoning, with what is confirmed and what is my reading.

| Point | Finding |
|---|---|
| The licence restrains the licensee. Does it restrain the copyright holder? | CONFIRMED text: every grant and limit is written to the licensee ("you"). The licensor is the party offering the terms, and the terms say they do not stop the licensor from granting other licences. Nothing restricts the holder's own use or publishing. This is a reading of the text, not a statement by the project (UNVERIFIED as a ruling). Caveat: it only works for code the owner holds the rights to. Third-party libraries and models keep their own licences (section 2) |
| Does Play have a rule on the licence of your own repository? | The IP policy (https://support.google.com/googleplay/android-developer/answer/9888072, read 25 Dec 2026) says all content in the app and listing must be your own original work or used with the "necessary licenses and/or permissions". It does not mention open source or source-available licences. The Developer Program Policy main pages were NOT read for an open-source rule: UNVERIFIED beyond the IP policy |
| What does the Developer Distribution Agreement ask? | CONFIRMED (https://play.google/developer-distribution-agreement.html, page showed an effective date of 15 Sept 2025, read 25 Dec 2026). s5.1: you authorise Google, non-exclusively, worldwide and royalty-free, to reproduce, display and use your Product for operating Play, hosting, compliance checks and similar. s11.2: if you use third-party materials, you warrant that you have the right to distribute them in the Product. s14.1(b): you indemnify Google for IP claims about your Product. The page does not use the words "open source". The owner, as holder, can give Google that authority. A public repository licence given to other people does not limit what the holder authorises Google to do (my reading) |
| What licence do Play users get? | CONFIRMED (s5.3 of the same agreement, read 25 Dec 2026): users receive a non-exclusive, worldwide, perpetual licence that covers using the Product. You may include a separate end-user licence agreement, but if they conflict "this Agreement will supersede the EULA". The EULA is only between you and the user |

### 5.3 The real mismatch: what users are told they may do

The app tells users on Settings > About (`AboutPage.kt`): "PolyForm Strict 1.0.0. Free for personal and other noncommercial use. Sharing copies and making changed versions are not allowed." The repository README says the same in more words.

Two problems for a Play release:

1. **"Noncommercial only" does not fit a store app.** A Play user who installs the app is licensed by the Play agreement (s5.3) to use it. A person who uses a gallery app for their paid photography work is a commercial user. The PolyForm text would not cover that, and the Play agreement says it wins over a conflicting EULA. I cannot say how a court would read this (UNVERIFIED, a lawyer question), but the screen should not promise less or more than the owner means.
2. **"Sharing copies not allowed" next to "install from Play" is confusing.** It is true for the code. It is not what a Play user needs to know.

Options (owner decision, none needs code beyond a string and a file):

- **A. Keep PolyForm Strict for the repository only and change the About text for the Play build.** Say: "The app is free to use. The source code is under PolyForm Strict 1.0.0 (source available, not open source). Libraries and models keep their own licences." Lowest effort, closest to the facts. **Recommended.**
- **B. Add a short end-user licence agreement** (the Play agreement allows one, s5.3). It would say what a user may do with the app: use it for any lawful purpose, no reverse engineering or resale. This needs a lawyer, because it must not conflict with the Play agreement, which wins.
- **C. Change the repository licence** (for example to an open-source licence). It would make the "open source" label true, but it cannot be undone for code already published, and PLAN.md chose PolyForm on purpose. Not recommended for the Play launch.

**Decision (owner, 25 Dec 2026): A.** The exact replacement text follows. The owner holds the copyright on the app's own code, so this is the owner's call. Third-party parts do not change.

**Settings > About, the "Licence" row** (`ui/settings/AboutPage.kt`; it now reads "PolyForm Strict 1.0.0. Free for personal and other noncommercial use. Sharing copies and making changed versions are not allowed."). New text, using the `name` variable the file already has:

> `"$name is free to use. Its source code is under the PolyForm Strict License 1.0.0: source available, not open source. Others may read the code but may not copy it or make changed versions. The libraries and models the app uses keep their own licences, listed under Licences."`

If a paid version is ever added, "is free to use" must be reworded first.

**Settings > About, the "Network" row** (same file): it now says "The only connection Photos makes...". New text, so a rename does not touch it:

> `"No links, no update checks, no account. The only connection $name makes is a model download you allowed."`

**Update, 28 Dec 2026:** the cloud backup (merged 27 Dec) is a second connection, so that sentence stopped being true. The row now reads (`PrivacyLinksTest` pins it):

> `"No links, no update checks, no account. The only connections $name makes are a model download you allowed and, only if you set one up and allow it, a cloud backup to a bucket of your own."`

**Update, 29 Dec 2026:** share links (`sealed-bucket/spec/WEB_SHARING.md`) can register and cancel links with a share service of the owner's own, a third connection. The row now reads (`PrivacyLinksTest` pins it), with "No links" made "No web links", since it means links to the web and the app now makes share links:

> `"No web links, no update checks, no account. The only connections $name makes are a model download you allowed and, only if you set them up and allow them, a cloud backup to a bucket of your own and a share service of your own."`

**Settings > About, the "Working name" row**: delete it when the final name is chosen (it says the name is a working name).

**`README.md`, section "Licence"** (the repository file, builders): keep the PolyForm summary, but make it about the code ("read the code", "share copies of the code"), and add one line: "The app on Google Play is free to use." Do not call the project "open source" anywhere, including the listing.

**Play Console:** do not add a custom end-user agreement. The Play agreement's licence to users applies (section 5.2).

### 5.4 The copyright line in the app

`LICENSE` and the About page carry the owner's legal name (the repository is under a personal name). On a personal Play developer account the legal name and country are shown on the public listing anyway (see `ACCOUNT-AND-RELEASE.md`). On an organisation account the app would show an individual's name under an organisation's listing. **Decision (owner, 25 Dec 2026): a personal account.** The copyright line and the grant to Google then come from the owner as a person, which is what the app already says. The legal name and country appear on the public listing (`ACCOUNT-AND-RELEASE.md` section 2.1). If the owner later moves to an organisation, the code and the Play listing both need an assignment or licence to it: a lawyer or accountant question, not settled here.

### 5.5 Contributions

`README.md` says contributions are not accepted. Keep it so until there is a contributor agreement. Without it, other people's code in the repo could make the owner's "I hold all rights" statement (DDA s11.1) untrue.

## 6. (e) The store name

The working name "Photos" is not usable as a store name (below). The owner has not chosen a replacement. The icon is being redrawn, so a name does not need to match any picture. The six candidates were checked on 25 Dec 2026 with web search and page reads only. **No candidate is clear.** I did not read any trademark register: four of them (USPTO, WIPO, EUIPO, IP India) were JavaScript-only, empty or failing, and I did not work around them. Every trademark statement below that is not marked "BLOCKED" comes from a search tool's summary of third-party sites that I did not open, so it is UNVERIFIED. Not a lawyer.

How to repeat the checks on the final name (public pages only, 25 Dec 2026 patterns): Play search `https://play.google.com/store/search?q=<name>&c=apps`; the Apple search interface `https://itunes.apple.com/search?term=<name>&entity=software&country=us&limit=15`; domain registries `https://rdap.verisign.com/com/v1/domain/<name>.com` and `https://pubapi.registry.google/rdap/domain/<name>.app` (a 404 means not registered at that moment).

### 6.1 Evidence table

Play and iOS lists are partial: the Play search pages were readable but truncated, and Apple's search API fuzzy-matches. "Photo-space hit" means an app in the same category (gallery, album, camera, vault) with the same or a near-identical name.

| Name | Play Store | Apple App Store | Photo-space hit? | Trademark (UNVERIFIED, search summaries) | .com and .app (public registry lookups) | Meaning | Risk |
|---|---|---|---|---|---|---|---|
| Kaki | 10 or more apps with Kaki in the name (a mahjong community, a gaming companion, an HR app, flashcards, a POS, a travel app, diabetes, a quiz app), mostly Southeast Asia. None is a photo or gallery app | "Kaki: Spanish Flashcards", "BUS KAKI", a mahjong app. None photo. A similar-sounding camera app "Kaka Cam" | No | A summary said no live KAKI mark in class 9 or 42 was found (UNVERIFIED) | kaki.com registered (created 1997, registrar Atom.com Domains). kaki.app registered (created 2020-01-27) | Persimmon in Japanese (also French, Italian, Czech, Finnish, Polish). Malay and Indonesian: leg or foot. Singlish: a close friend. Hindi, Marathi, Gujarati: aunt (neutral). **Hungarian: an informal, often childish word for faeces; Esperanto informal verb "to defecate"** (CONFIRMED on https://en.wiktionary.org/wiki/kaki, read 25 Dec 2026). Several Malay compounds are derogatory, but they need the compound | Medium-high |
| Kaki Gallery | No app with that name | None | No | Same as Kaki. "Gallery" is descriptive, so the protectable part is "Kaki" | kakigallery.com and kakigallery.app: not registered at this moment (registry answered "not found"). That is not "safe to buy" | Same as Kaki | Medium |
| Shoebox | 3 non-photo apps now. Old photo apps by 1000memories and Couch Labs (the second closed in 2019) | "Shoebox: Sort your memories" and "Shoebox: Photo Scanner", both in Photo and Video | **Yes, on iOS** | A pending US application for SHOEBOX covering photo and video software, filed 26 Feb 2026 (a summary of a third-party site; UNVERIFIED). Older SHOEBOX marks in classes 9 and 38 | shoebox.com (1996) and shoebox.app (2018) registered | Where old photos are kept. Descriptive | High |
| Keepsake | Dozens of Keepsake apps, **including "KeepSake: AI Photo Gallery", "Keepsake: Life Vault" and "Keepsake - Albums & Memories"**. "Keepsafe", a photo-vault brand, is one letter away | "Keepsake Cam", "Keepsake Frames" | **Yes** | A class 9 photo-organising mark and a UK class 9 filing from July 2026 (UNVERIFIED) | keepsake.com (1995) and keepsake.app (2018) registered | A memento. Generic for memory products | High |
| Loupe | Magnifier and utility apps named Loupe. None is a gallery | "Photo Loupe" (a photo viewer with a magnifier), "Loupe - Sports Trading Cards" and others | **Near**: GNOME's default image viewer is called Loupe (app id `org.gnome.Loupe`, on Flathub, Linux only; CONFIRMED https://flathub.org/apps/org.gnome.Loupe, read 25 Dec 2026). No Android port found | Several LOUPE marks in classes 9 and 42 held by different owners (UNVERIFIED) | loupe.com (1998) and loupe.app (2019) registered | A magnifier. "Loupe view" is a photographer's word | High |
| Folio | 18 or more apps (readers, wallets, scanners). None is a gallery. F-Droid has "Folio: Doc Scanner & Photo PDF" | "Folio Cam" (Photo and Video) and others | Near | FOLIO font software in classes 9 and 42, live (UNVERIFIED) | folio.com (1993) and folio.app (2018) registered | A sheet or folder. Generic | Medium-high |
| Photos | Google Photos, Amazon Photos and others | Apple's "Photos" (exact name), Google Photos, Amazon Photos | **Yes, exact** | Not checked | photos.com (1995), photos.app (2018) registered | Generic | **Not usable**: a bare "Photos" will not be findable and invites an impersonation or trademark complaint |

### 6.2 What this means

- **On the evidence I could read, Kaki Gallery and Kaki have the fewest same-category collisions.** That is a statement about what I found, not a recommendation: the persimmon icon that gave the name its picture was dropped, the word has an unfortunate sense in Hungarian, Kaki alone has no free .com or .app, and I could not read any trademark register. The owner decides.
- **Shoebox and Keepsake have direct photo-space apps** on the stores. Do not choose them.
- **Loupe** shares a name with a real image viewer; **Folio** is crowded and has a photo camera app of the same name.
- None of the six is safe until the owner runs the registers below. I could not.

### 6.3 What the owner must still do (BLOCKED sources, with the page to open)

1. USPTO: https://tmsearch.uspto.gov. Search the exact word, look at classes 9 and 42, include dead and pending.
2. EUIPO: https://euipo.europa.eu/eSearch/ (the connection was reset for me).
3. WIPO Global Brand Database: https://branddb.wipo.int (empty page without JavaScript).
4. IP India: https://ipindiaonline.gov.in/tmrpublicsearch/frmmain.aspx (HTTP 500 for me).
5. Search the exact final string in the Play Store and the App Store the day before paying for anything.
6. Check the domains (.com and .app) at a registrar. A "not found" answer from the registry is not a purchase.
7. If the name is tied to a trademark in another country the owner cares about, take advice. The Play trademark rules are in section 7.

A different route: since every candidate has a snag, ask for a second round of candidates that are made-up words, not dictionary words, then repeat the checks on those. A coined word is easier to protect and to find in search.

## 7. Words and claims to keep out of the listing, the app and the screenshots

Play rules (CONFIRMED, all read 25 Dec 2026): do not use a brand's logo or a celebrity's name without permission (https://support.google.com/googleplay/android-developer/answer/9898842); do not use "app titles and icons that are so similar to those of existing products or services that users may be misled" (https://support.google.com/googleplay/android-developer/answer/9888374); "We don't allow apps that infringe on others' trademarks" (https://support.google.com/googleplay/android-developer/answer/9888072); no ranking, price or promo claims in the title or icon, no unattributed testimonials, no emoji, no ALL CAPS (9898842). The effect on wording:

| Avoid | Why |
|---|---|
| Google Photos, Apple Photos, iCloud, Microsoft Photos, Samsung Gallery, Amazon Photos and any app or product name of a competitor, including in comparisons ("better than ...", "alternative to ...") | Trademarks; comparison data is a listed violation (CONFIRMED, 9898842: "Data comparison of apps or brands") |
| Samsung, Galaxy, Pixel, Xiaomi and other phone makers' names | Implies a relationship or compatibility claim you cannot prove. Say "Android" |
| The name of the dot-matrix phone maker, and its product or OS names | Same. The "Dot" look is our own glyphs; do not describe it by naming the maker. (The word is also avoided in this repository's docs by the owner's rule.) Also avoid "inspired by" lines about it |
| "Android" outside "for Android" | Google's trademark. Google's Android brand guidelines were not read: UNVERIFIED how they allow use |
| OpenAI, CLIP, ChatGPT, Hugging Face, GitHub, Baidu, PaddleOCR in marketing text | The listing does not need them. Credit them in Settings > About (done) and in the privacy policy where hosts are named. Using them as selling points implies endorsement |
| "Best", "No. 1", "fastest", "most secure", "top rated", "Editor's Choice", "Popular" | Banned as ranking or unverifiable claims (CONFIRMED, 9898842) |
| "100% private", "secure", "safe", "unhackable", "military-grade", "encrypted so nobody can ever open it" | Unverifiable. The Vault can be opened with the PIN or recovery code. Say what is true: "encrypted on the phone" |
| "Works without internet" or "no internet permission" | False now: the app declares INTERNET for model downloads |
| "AI-powered", "smart" as a quality claim | Allowed as plain description ("Smart search finds photos by what is in them") but do not promise accuracy: the models have not been tuned on real photos (`docs/SMART-SEARCH.md`, `docs/models.md`) |
| "Face recognition" | Say "face grouping" and "People", on the phone, opt-in. "Recognition" invites the surveillance reading of the CLIP card and of biometric laws |
| "Free forever", "no ads ever", prices, discounts | Price and promo claims; a promise you may not keep |
| "Kids", "family", "for all ages" | Child-appeal wording (TARGET-AUDIENCE.md) |
| Real people's names, faces, home addresses in screenshots | Privacy; synthetic photos only |
| "Official" | Impersonation rule |
| "Photos" alone as the name, and "Gallery" alone | Collision (section 6) |
