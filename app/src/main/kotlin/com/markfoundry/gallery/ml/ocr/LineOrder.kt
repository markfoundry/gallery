package com.markfoundry.gallery.ml.ocr

/** Reading order for the lines of a photo: rows from the top, and each row left to right. */
object LineOrder {
    /**
     * Sorts by the box centre's height, then groups into rows: a line joins the current row when its centre is within half
     * of the smaller box height of the row's centre (PaddleOCR's `sorted_boxes` uses a fixed 10 px). A row is read left to
     * right. Columns of a page come out row by row, which is the best a box list can do.
     */
    fun sort(lines: List<OcrLine>): List<OcrLine> {
        if (lines.size < 2) return lines
        val byHeight = lines.sortedBy { it.quad.centre.y }
        val rows = ArrayList<MutableList<OcrLine>>()
        var rowY = 0f
        var rowH = 0f
        for (line in byHeight) {
            val cy = line.quad.centre.y
            val h = line.quad.height
            if (rows.isNotEmpty() && kotlin.math.abs(cy - rowY) < 0.5f * minOf(h, rowH)) {
                val row = rows.last()
                row += line
                rowY = (rowY * (row.size - 1) + cy) / row.size
                rowH = minOf(rowH, h)
            } else {
                rows += mutableListOf(line)
                rowY = cy
                rowH = h
            }
        }
        return rows.flatMap { row -> row.sortedBy { it.quad.centre.x } }
    }
}
