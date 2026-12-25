package com.markfoundry.gallery.actions

/** JPEGs with the EXIF capture-date tags laid out as cameras write them (Exif IFD, out-of-line ASCII values). */
object DateFixtures {
    private val CODES = linkedMapOf(
        ExifDateTags.ORIGINAL to 0x9003, ExifDateTags.DIGITIZED to 0x9004,
        ExifDateTags.OFFSET_ORIGINAL to 0x9011, ExifDateTags.OFFSET_DIGITIZED to 0x9012,
    )

    val CAMERA = linkedMapOf(
        ExifDateTags.ORIGINAL to "2019:07:14 18:42:05", ExifDateTags.DIGITIZED to "2019:07:14 18:42:05",
        ExifDateTags.OFFSET_ORIGINAL to "+01:00", ExifDateTags.OFFSET_DIGITIZED to "+01:00",
    )

    /**
     * A TIFF block: IFD0 with Make and the Exif IFD pointer, the Exif IFD with [tags] (tag name to value, in
     * [ExifDateTags.ALL] order). [dateCount] overrides the 20-byte count of the two dates.
     */
    fun tiff(little: Boolean, tags: Map<String, String> = CAMERA, dateCount: Int = 20): ByteArray {
        val o = MetadataFixtures.Out()
        val entries = ExifDateTags.ALL.mapNotNull { name -> tags[name]?.let { CODES.getValue(name) to it } }
        fun count(tag: Int, value: String) = if (tag < 0x9010) dateCount else value.length + 1
        o.ascii(if (little) "II" else "MM").u16(42, little).u32(8, little)
        val make = "Pixel\u0000"
        val makeAt = 8 + 2 + 12 * 2 + 4
        val exifAt = makeAt + make.length
        val exifEnd = exifAt + 2 + 12 * entries.size + 4
        o.u16(2, little)
        o.u16(0x010F, little).u16(2, little).u32(make.length.toLong(), little).u32(makeAt.toLong(), little)
        o.u16(0x8769, little).u16(4, little).u32(1, little).u32(exifAt.toLong(), little)
        o.u32(0, little)
        o.ascii(make)
        o.u16(entries.size, little)
        var valueAt = exifEnd
        for ((tag, value) in entries) {
            o.u16(tag, little).u16(2, little).u32(count(tag, value).toLong(), little).u32(valueAt.toLong(), little)
            valueAt += count(tag, value)
        }
        o.u32(0, little)
        for ((tag, value) in entries) o.ascii(value.padEnd(count(tag, value), '\u0000').take(count(tag, value)))
        return o.toByteArray()
    }

    /** A JPEG with [tags]; the image data and what follows it (a stand-in Motion Photo video) never change. */
    fun jpeg(tags: Map<String, String> = CAMERA, little: Boolean = false, dateCount: Int = 20): ByteArray =
        MetadataFixtures.jpeg(exif = tiff(little, tags, dateCount), xmp = MetadataFixtures.XMP_PLAIN, tail = ByteArray(500) { 7 })
}
