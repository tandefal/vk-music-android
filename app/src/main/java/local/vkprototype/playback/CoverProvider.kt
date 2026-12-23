package local.vkprototype.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.runBlocking
import local.vkprototype.data.downloadsFolder
import local.vkprototype.data.loadTrackArtwork
import java.io.File
import java.io.FileNotFoundException

/**
 * Covers for the lists of Android Auto, which reads pictures only from content: links. A web cover comes through
 * the shared loader, which fetches only from the hosts of the music services; a saved one is the cover of a «Загрузки» folder.
 */
internal class CoverProvider : ContentProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException()
        val saved = uri.getQueryParameter("download")?.takeIf { it.isNotEmpty() && '/' !in it && !it.startsWith('.') }
            ?.let { File(downloadsFolder(context), "$it/cover") }
        // Android Auto asks on its own binder threads, so waiting for the download here holds up nothing else.
        val bitmap = runBlocking { loadTrackArtwork(uri.getQueryParameter("url").takeIf { saved == null }, saved, 256) }
            ?: throw FileNotFoundException("No cover")
        val file = File.createTempFile("cover", ".jpg", context.cacheDir)
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            // The open descriptor keeps the picture readable after its name is gone, so covers do not pile up on disk.
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            file.delete()
        }
    }

    override fun onCreate() = true

    override fun getType(uri: Uri) = "image/jpeg"

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
}
