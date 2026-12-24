package com.markfoundry.gallery.settings

/**
 * The libraries inside the app and their licences, for Settings > About > Open source licences. [Library.groups] are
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
    )

    fun covers(group: String): Boolean = all.any { lib -> lib.groups.any { group == it || group.startsWith("$it.") } }

    /** The libraries under each licence, Apache first (most of them), in [Licence] order. */
    fun byLicence(): List<Pair<Licence, List<Library>>> =
        Licence.entries.map { licence -> licence to all.filter { it.licence == licence } }.filter { it.second.isNotEmpty() }
}
