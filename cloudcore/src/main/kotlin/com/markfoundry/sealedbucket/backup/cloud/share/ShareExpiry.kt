package com.markfoundry.sealedbucket.backup.cloud.share

/**
 * How long a link works (docs/WEB_SHARING.md sections 7 and 10): 1 hour, 8 hours, 1 day (the default), 7 days or a custom time for both tiers; with the
 * share service also 30 days, 90 days, 1 year or no end. A custom time is 1 minute to 7 days in tier 1 (the presigned limit) and 2 minutes to 365 days in
 * tier 2 (the service takes an end at least a minute ahead of its own clock, and the end is counted from the second the link is made).
 */
sealed interface ShareExpiry {
    /** How long, or null for no end. */
    val durationMs: Long?

    /** Whether a link of [tier] may last this long. */
    fun allows(tier: ShareTier): Boolean

    /** When a link made at [nowMs] ends: that second (milliseconds dropped, as a signature's date has none) plus [durationMs]; 0 for no end. */
    fun endMs(nowMs: Long): Long = durationMs?.let { second(nowMs) + it } ?: 0L

    enum class Fixed(override val durationMs: Long?, private val serviceOnly: Boolean) : ShareExpiry {
        HOUR_1(HOUR, false),
        HOURS_8(8 * HOUR, false),
        DAY_1(DAY, false),
        DAYS_7(7 * DAY, false),
        DAYS_30(30 * DAY, true),
        DAYS_90(90 * DAY, true),
        YEAR_1(365 * DAY, true),
        NEVER(null, true),
        ;

        override fun allows(tier: ShareTier): Boolean = !serviceOnly || tier == ShareTier.SERVICE
    }

    /** [minutes] of the owner's choosing ([custom] makes one for a tier). */
    data class Custom internal constructor(val minutes: Long) : ShareExpiry {
        override val durationMs: Long get() = minutes * MINUTE

        override fun allows(tier: ShareTier): Boolean = minutes in minMinutes(tier)..maxMinutes(tier)
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val DAY = 24 * HOUR

        /** One day (a getter: the enum and this companion would otherwise wait on each other as they are made). */
        val DEFAULT: ShareExpiry get() = Fixed.DAY_1

        /** The sheet's fixed choices for [tier], in its order (Custom comes after them). */
        fun choices(tier: ShareTier): List<Fixed> = Fixed.entries.filter { it.allows(tier) }

        /** The shortest custom time of [tier], in minutes. */
        fun minMinutes(tier: ShareTier): Long = if (tier == ShareTier.PRESIGNED) 1 else 2

        /** The longest custom time of [tier], in minutes. */
        fun maxMinutes(tier: ShareTier): Long = if (tier == ShareTier.PRESIGNED) 7 * DAY / MINUTE else 365 * DAY / MINUTE

        /** [minutes] for a link of [tier], or null when it is outside [minMinutes] to [maxMinutes] of that tier. */
        fun custom(minutes: Long, tier: ShareTier): Custom? = Custom(minutes).takeIf { it.allows(tier) }

        internal fun second(ms: Long): Long = ms - Math.floorMod(ms, 1000L)
    }
}
