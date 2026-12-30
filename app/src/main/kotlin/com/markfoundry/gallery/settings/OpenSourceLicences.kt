package com.markfoundry.gallery.settings

/**
 * The libraries inside the app and their licences, for Settings > About > Licences. [Library.groups] are
 * the Maven group ids a library covers; unit tests check every `implementation` line of the build file and every
 * group on the release classpath (transitive ones too) is covered, and that each [Licence] has its full text in
 * `res/raw`, so the page cannot drift from what ships.
 */
object OpenSourceLicences {
    /** A licence and its text file in `res/raw` ([file] without `.txt`). [marker] is a line its text must contain. */
    enum class Licence(val title: String, val file: String, val marker: String) {
        APACHE_2("Apache License 2.0", "licence_apache_2_0", "Apache License"),
        MIT("MIT License", "licence_mit_onnxruntime", "Permission is hereby granted, free of charge"),
        BSD_3("BSD 3-Clause License", "licence_bsd_3_protobuf", "Neither the name of Google Inc."),
        BOUNCY_CASTLE("Bouncy Castle Licence (MIT)", "licence_bouncy_castle", "The Legion of the Bouncy Castle Inc."),
        /** OpenAI CLIP's own MIT licence (its copyright line), for the Smart search model the app downloads after the user agrees, or the user adds. */
        MIT_CLIP("MIT License (OpenAI CLIP)", "licence_mit_clip", "Copyright (c) 2021 OpenAI"),
        /** YuNet's own MIT licence (its copyright line): the face detector People ships in the APK. */
        MIT_YUNET("MIT License (YuNet)", "licence_mit_yunet", "Copyright (c) 2020 Shiqi Yu"),
        /** PaddleOCR's own Apache-2.0 file (its copyright line), from upstream: the PP-OCRv4 models Live Text uses (downloaded on request). */
        APACHE_2_PADDLEOCR("Apache License 2.0 (PaddleOCR)", "licence_apache_2_paddleocr", "Copyright (c) 2016 PaddlePaddle Authors"),
        /** RapidOCR's own Apache-2.0 file (its copyright line), from upstream: the ONNX conversion of those models. */
        APACHE_2_RAPIDOCR("Apache License 2.0 (RapidOCR)", "licence_apache_2_rapidocr", "Copyright (c) 2021 RapidAI"),
        /** UniFFI's licence: file by file, so its crates and the bindings file the same version generated are named with it (NOTICE says where the source is). */
        MPL_2("Mozilla Public License 2.0", "licence_mpl_2_uniffi", "Mozilla Public License Version 2.0"),
        /** The `bytes` crate's MIT text with its own copyright line, inside the Rust library. */
        MIT_BYTES("MIT License (bytes)", "licence_mit_bytes", "Copyright (c) 2018 Carl Lerche"),
        /** The `subtle` crate's BSD text, with its own holders, inside the Rust library. */
        BSD_3_SUBTLE("BSD 3-Clause License (subtle)", "licence_bsd_3_subtle", "Isis Agora Lovecruft"),
    }

    data class Library(val name: String, val by: String, val licence: Licence, val groups: List<String>)

    val all = listOf(
        Library(
            "AndroidX and Jetpack Compose", "The Android Open Source Project", Licence.APACHE_2,
            listOf(
                "androidx.compose", "androidx.activity", "androidx.core", "androidx.lifecycle", "androidx.navigation", "androidx.navigationevent",
                "androidx.exifinterface", "androidx.work", "androidx.room", "androidx.sqlite", "androidx.savedstate", "androidx.annotation",
                "androidx.collection", "androidx.arch.core", "androidx.concurrent", "androidx.startup", "androidx.tracing", "androidx.profileinstaller",
                "androidx.emoji2", "androidx.autofill", "androidx.appcompat", "androidx.customview", "androidx.interpolator", "androidx.recyclerview",
                "androidx.vectordrawable", "androidx.versionedparcelable", "androidx.graphics", "androidx.window",
                "androidx.heifwriter", // heicconv: Cleanup "Save space: JPG to HEIC"
            ),
        ),
        Library("Media3 (video playback)", "The Android Open Source Project", Licence.APACHE_2, listOf("androidx.media3")),
        Library("Material icons", "Google", Licence.APACHE_2, listOf("androidx.compose.material")),
        Library("Compose Multiplatform parts", "JetBrains", Licence.APACHE_2, listOf("org.jetbrains.compose", "org.jetbrains.androidx")),
        Library(
            "Kotlin, kotlinx.coroutines and kotlinx.serialization", "JetBrains", Licence.APACHE_2,
            listOf("org.jetbrains.kotlin", "org.jetbrains.kotlinx", "org.jetbrains"),
        ),
        Library("Coil (image loading)", "Coil Contributors", Licence.APACHE_2, listOf("io.coil-kt")),
        Library("Okio", "Square, Inc.", Licence.APACHE_2, listOf("com.squareup.okio")),
        Library("Accompanist Drawable Painter", "Google", Licence.APACHE_2, listOf("com.google.accompanist")),
        Library("Guava, failureaccess and ListenableFuture", "Google", Licence.APACHE_2, listOf("com.google.guava")),
        Library("Gson", "Google", Licence.APACHE_2, listOf("com.google.code.gson")),
        Library("Error Prone annotations", "Google", Licence.APACHE_2, listOf("com.google.errorprone")),
        Library("JSR 305 annotations", "FindBugs", Licence.APACHE_2, listOf("com.google.code.findbugs")),
        Library("JSpecify annotations", "The JSpecify Authors", Licence.APACHE_2, listOf("org.jspecify")),
        Library("Tink (Vault encryption)", "Google", Licence.APACHE_2, listOf("com.google.crypto.tink")),
        // Tink carries its own copy of the protobuf runtime (com.google.crypto.tink.shaded.protobuf).
        Library("Protocol Buffers (inside Tink)", "Google", Licence.BSD_3, emptyList()),
        Library("ONNX Runtime (People, on the phone)", "Microsoft", Licence.MIT, listOf("com.microsoft.onnxruntime")),
        Library("Bouncy Castle (Vault PIN key)", "The Legion of the Bouncy Castle", Licence.BOUNCY_CASTLE, listOf("org.bouncycastle")),
        // The cloud backup's format layer is Rust, in one native library (libgcb_ffi.so): not Maven artifacts, so no groups.
        Library("The Rust format library: the Rust standard library, RustCrypto (AES-GCM, HKDF, HMAC, SHA-2) and its other crates", "The Rust Project and the RustCrypto developers", Licence.APACHE_2, emptyList()),
        Library("JNA (Java Native Access), the bridge to the Rust library", "The JNA Development Team", Licence.APACHE_2, listOf("net.java.dev.jna")),
        Library("UniFFI (the bridge to the Rust library)", "Mozilla and the UniFFI contributors", Licence.MPL_2, emptyList()),
        Library("bytes (inside the Rust library)", "Carl Lerche and the Tokio contributors", Licence.MIT_BYTES, emptyList()),
        Library("subtle (inside the Rust library)", "Isis Agora Lovecruft and Henry de Valence", Licence.BSD_3_SUBTLE, emptyList()),
    )

    /**
     * Model files, not libraries. Smart search's is not in the APK (downloaded after the user agrees, or added by the user, docs/models.md section 10); People's two
     * face models are in the APK (`assets/models/`, docs/models.md); Live Text's two OCR models and the cut-out's U-2-Net are downloaded like Smart search's (docs/LIVE-TEXT.md, docs/CUTOUT.md). Their licences are listed with the app's notices too,
     * in a group of their own.
     */
    val models = listOf(
        Library("CLIP ViT-B/32, image and text models (Smart search)", "OpenAI; int8 ONNX export by Xenova on Hugging Face", Licence.MIT_CLIP, emptyList()),
        Library("YuNet face detector (People)", "Shiqi Yu, via the OpenCV Zoo", Licence.MIT_YUNET, emptyList()),
        Library("SFace face model (People)", "OpenCV Zoo", Licence.APACHE_2, emptyList()),
        Library("PP-OCRv4 text detector and recognizer (Live Text)", "PaddlePaddle authors (PaddleOCR)", Licence.APACHE_2_PADDLEOCR, emptyList()),
        Library("PP-OCRv4 ONNX conversion (Live Text)", "RapidOCR (RapidAI)", Licence.APACHE_2_RAPIDOCR, emptyList()),
        Library("U-2-Net small, subject cut-out (Cut out subject)", "Xuebin Qin and the U-2-Net authors; ONNX file by the rembg project", Licence.APACHE_2, emptyList()),
    )

    fun covers(group: String): Boolean = all.any { lib -> lib.groups.any { group == it || group.startsWith("$it.") } }

    /** The libraries under each licence, Apache first (most of them), in [Licence] order. */
    fun byLicence(): List<Pair<Licence, List<Library>>> =
        Licence.entries.map { licence -> licence to all.filter { it.licence == licence } }.filter { it.second.isNotEmpty() }

    /**
     * A licence text hard-wrapped at 80 columns, as paragraphs that wrap to the phone's width: the lines of a paragraph
     * are joined, a `*` item starts its own line, and a centred heading (every line indented [CENTRED_INDENT] or more)
     * keeps its lines. Indents and repeated spaces go; every word stays.
     */
    fun reflow(text: String): String = text.replace("\r\n", "\n")
        .split(Regex("\n[ \t]*\n"))
        .map { paragraph -> paragraph.lines().filter { it.isNotBlank() } }
        .filter { it.isNotEmpty() }
        .joinToString("\n\n") { lines ->
            val centred = lines.all { line -> line.length - line.trimStart().length >= CENTRED_INDENT }
            val out = StringBuilder()
            for (line in lines) {
                val words = line.trim().replace(Regex("\\s+"), " ")
                if (out.isNotEmpty()) out.append(if (centred || words.startsWith("* ")) '\n' else ' ')
                out.append(words)
            }
            out.toString()
        }

    private const val CENTRED_INDENT = 12
}
