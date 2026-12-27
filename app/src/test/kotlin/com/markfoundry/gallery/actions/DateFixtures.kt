package com.markfoundry.gallery.actions

/** JPEGs with the EXIF date tags laid out as cameras write them (DateTime in IFD0, the rest in the Exif IFD, out-of-line ASCII values). */
object DateFixtures {
    /** The Exif IFD's date tags, in tag order. */
    private val EXIF_CODES = linkedMapOf(
        ExifDateTags.ORIGINAL to 0x9003, ExifDateTags.DIGITIZED to 0x9004,
        ExifDateTags.OFFSET to 0x9010, ExifDateTags.OFFSET_ORIGINAL to 0x9011, ExifDateTags.OFFSET_DIGITIZED to 0x9012,
    )

    /** What a camera writes: the three dates equal, and the three offsets. */
    val CAMERA = linkedMapOf(
        ExifDateTags.ORIGINAL to "2019:07:14 18:42:05", ExifDateTags.DIGITIZED to "2019:07:14 18:42:05", ExifDateTags.DATE_TIME to "2019:07:14 18:42:05",
        ExifDateTags.OFFSET_ORIGINAL to "+01:00", ExifDateTags.OFFSET_DIGITIZED to "+01:00", ExifDateTags.OFFSET to "+01:00",
    )

    /**
     * A TIFF block: IFD0 with Make, DateTime (when [tags] has it) and the Exif IFD pointer, the Exif IFD with the other date tags of [tags]
     * (tag name to value). [dateCount] overrides the 20-byte count of the three dates.
     */
    fun tiff(little: Boolean, tags: Map<String, String> = CAMERA, dateCount: Int = 20): ByteArray {
        val o = MetadataFixtures.Out()
        val entries = EXIF_CODES.mapNotNull { (name, code) -> tags[name]?.let { code to it } }
        val dateTime = tags[ExifDateTags.DATE_TIME]
        fun count(tag: Int, value: String) = if (tag < 0x9010) dateCount else value.length + 1
        fun value(tag: Int, value: String) = value.padEnd(count(tag, value), '\u0000').take(count(tag, value))
        o.ascii(if (little) "II" else "MM").u16(42, little).u32(8, little)
        val make = "Pixel\u0000"
        val ifd0Count = if (dateTime != null) 3 else 2
        val makeAt = 8 + 2 + 12 * ifd0Count + 4
        val dateTimeAt = makeAt + make.length
        val exifAt = dateTimeAt + (dateTime?.let { count(0x0132, it) } ?: 0)
        val exifEnd = exifAt + 2 + 12 * entries.size + 4
        o.u16(ifd0Count, little)
        o.u16(0x010F, little).u16(2, little).u32(make.length.toLong(), little).u32(makeAt.toLong(), little)
        if (dateTime != null) o.u16(0x0132, little).u16(2, little).u32(count(0x0132, dateTime).toLong(), little).u32(dateTimeAt.toLong(), little)
        o.u16(0x8769, little).u16(4, little).u32(1, little).u32(exifAt.toLong(), little)
        o.u32(0, little)
        o.ascii(make)
        if (dateTime != null) o.ascii(value(0x0132, dateTime))
        o.u16(entries.size, little)
        var valueAt = exifEnd
        for ((tag, v) in entries) {
            o.u16(tag, little).u16(2, little).u32(count(tag, v).toLong(), little).u32(valueAt.toLong(), little)
            valueAt += count(tag, v)
        }
        o.u32(0, little)
        for ((tag, v) in entries) o.ascii(value(tag, v))
        return o.toByteArray()
    }

    /** A JPEG with [tags]; the image data and what follows it (a stand-in Motion Photo video) never change. */
    fun jpeg(tags: Map<String, String> = CAMERA, little: Boolean = false, dateCount: Int = 20): ByteArray =
        MetadataFixtures.jpeg(exif = tiff(little, tags, dateCount), xmp = MetadataFixtures.XMP_PLAIN, tail = ByteArray(500) { 7 })
}
