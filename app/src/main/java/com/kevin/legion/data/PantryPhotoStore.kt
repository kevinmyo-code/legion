package com.kevin.legion.data

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream

/**
 * Filesystem-backed store for grocery receipt photos, pending ingestion.
 * Replaces the old `PhotoAlbumStore` (named albums, cover art) per the
 * 2026-07-31 carry-over decision - pantry has no browsable album, this is
 * ingestion-only storage: a photo is saved here and handed to
 * [com.kevin.legion.pantry.PantryReceiptAgent] for extraction. The file is
 * kept in every outcome: since #514 no copy of it exists anywhere else.
 */
object PantryPhotoStore {
    private fun receiptsDir(context: Context) = File(context.filesDir, "pantry_receipts").apply { mkdirs() }

    /** Saves [source] (downscaled) as a new receipt photo, returns the file. */
    fun save(context: Context, source: Bitmap): File {
        val file = File(receiptsDir(context), "${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { source.scaledTo(1600).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file
    }

    private fun Bitmap.scaledTo(maxDim: Int): Bitmap {
        val longest = maxOf(width, height)
        if (longest <= maxDim) return this
        val scale = maxDim.toFloat() / longest
        return Bitmap.createScaledBitmap(this, (width * scale).toInt(), (height * scale).toInt(), true)
    }
}
