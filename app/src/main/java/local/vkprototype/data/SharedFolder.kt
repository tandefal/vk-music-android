package local.vkprototype.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import java.io.File
import java.io.IOException

/** The folder for downloads cannot take files: it is deleted, its memory card is out or the access was taken back. */
internal class SaveFolderUnavailable(cause: Exception? = null) : IOException("The folder for downloads is unavailable", cause)

/** The folder the user picked for downloads. The app has no paths into it, only documents, by links that carry the folder. */
internal class SharedFolder(private val resolver: ContentResolver) {
    /** Checked before a download, so nothing is fetched in vain. */
    fun check(folder: String) {
        val open = access { resolver.query(root(folder.toUri()), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } }
        if (open != true) throw SaveFolderUnavailable()
    }

    /** An empty file for a track; the system adds a number to a name that is taken. */
    fun create(folder: String, name: String, extension: String): String {
        // The type must be the one Android itself gives this extension, or it adds a second extension to the name.
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "audio/*"
        return access { DocumentsContract.createDocument(resolver, root(folder.toUri()), type, "$name.$extension") }?.toString()
            ?: throw SaveFolderUnavailable()
    }

    fun write(document: String, audio: File) {
        val output = access { resolver.openOutputStream(document.toUri()) } ?: throw SaveFolderUnavailable()
        output.use { target -> audio.inputStream().use { it.copyTo(target) } }
    }

    fun has(document: String): Boolean = try {
        resolver.openFileDescriptor(document.toUri(), "r")?.use { it.statSize != 0L } == true
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    /**
     * A file already deleted by the user, or closed to the app together with its folder, is no error. Returns whether it is
     * surely gone: with the folder out of reach, as on a memory card that is out, it may come back.
     */
    fun delete(document: String): Boolean = try {
        access { DocumentsContract.deleteDocument(resolver, document.toUri()) }
    } catch (error: SaveFolderUnavailable) {
        if (has(document)) throw error
        runCatching { check(document) }.isSuccess
    }

    /** Sizes of those [documents] that are still there. Each folder is listed once: a request per file is slow. */
    fun sizes(documents: List<String>): Map<String, Long> = buildMap {
        for ((folder, files) in documents.groupBy { it.toUri().let { file -> file.authority to DocumentsContract.getTreeDocumentId(file) } }) {
            val tree = DocumentsContract.buildTreeDocumentUri(folder.first, folder.second)
            val found = HashMap<String, Long>()
            try {
                resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder.second),
                    arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE), null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) found[cursor.getString(0)] = cursor.getLong(1)
                }
            } catch (_: RuntimeException) {
                // A folder that cannot be read now hides its tracks until it can.
            }
            for (file in files) found[DocumentsContract.getDocumentId(file.toUri())]?.let { put(file, it) }
        }
    }

    private fun root(folder: Uri) = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))

    /** Providers of documents fail with exceptions of many kinds, all of which mean the same here. */
    private fun <T> access(block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        throw SaveFolderUnavailable(error)
    } catch (error: RuntimeException) {
        throw SaveFolderUnavailable(error)
    }
}

/** «Исполнитель — Название» without what file systems refuse; 80 characters fit their 255 bytes in any language. */
internal fun trackFileName(artist: String, title: String): String =
    listOf(artist, title).filter(String::isNotBlank).joinToString(" — ").replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
        .trimStart(' ', '.').take(80).trimEnd { it == ' ' || it == '.' || it.isHighSurrogate() }.ifEmpty { "Трек" }

/** The extension other players know the audio by, from the type Android has found in the file. */
internal fun audioExtension(mime: String?): String = when (mime?.substringAfter('/')) {
    "mpeg" -> "mp3"
    "webm", "x-matroska" -> "webm"
    "ogg" -> "ogg"
    "flac" -> "flac"
    "aac", "aac-adts" -> "aac"
    "mp2ts", "mp2t" -> "ts"
    else -> "m4a"
}

/** The place of the picked folder in words, such as "Music/MusicHub". */
internal fun folderName(folder: String): String {
    val id = DocumentsContract.getTreeDocumentId(folder.toUri())
    val name = id.substringAfter(':').trim('/').ifEmpty { "Корневая папка" }
    // Memory cards are volumes named like "1A2B-3C4D".
    return if (Regex("[0-9A-F]{4}-[0-9A-F]{4}").matches(id.substringBefore(':'))) "Карта памяти: $name" else name
}
