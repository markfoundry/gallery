package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.ModelLoadException

/** Why a cut-out could not be made, as far as the person needs to know. */
enum class CutoutFailure {
    /** The model file or the runtime could not be loaded on this phone. */
    MODEL,

    /** The photo could not be read or decoded. */
    UNREADABLE,

    /** The picture is animated (several frames). */
    ANIMATED,

    /** Not enough memory for a photo this large. */
    MEMORY,
    ;

    companion object {
        fun of(t: Throwable): CutoutFailure = when {
            t is AnimatedPictureException -> ANIMATED
            t is ModelLoadException -> MODEL
            t is OutOfMemoryError -> MEMORY
            t is LinkageError -> MODEL
            else -> UNREADABLE
        }
    }
}

/** The decoder says the file has more than one frame. */
class AnimatedPictureException : Exception("The picture is animated")
