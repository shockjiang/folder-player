package com.shock.folderplayer

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

object FolderScanner {
    private const val TAG = "FolderScanner"
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "ogg", "wav", "opus")

    /**
     * Recursively scan a tree URI for audio files. Uses raw DocumentsContract for speed —
     * DocumentFile.listFiles() builds a wrapper object per child and is too slow on big trees.
     */
    fun scan(ctx: Context, treeUri: Uri): List<Song> {
        val results = mutableListOf<Song>()
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        walk(ctx, treeUri, rootDocId, results)
        results.sortBy { it.displayName.lowercase() }
        return results
    }

    private fun walk(ctx: Context, treeUri: Uri, parentDocId: String, out: MutableList<Song>) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        ctx.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val docId = c.getString(0)
                val name = c.getString(1) ?: continue
                val mime = c.getString(2) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(ctx, treeUri, docId, out)
                } else if (isAudio(name, mime)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(readMetadata(ctx, docUri, name))
                }
            }
        }
    }

    private fun isAudio(name: String, mime: String): Boolean {
        if (mime.startsWith("audio/")) return true
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in AUDIO_EXT
    }

    private fun readMetadata(ctx: Context, uri: Uri, fallbackName: String): Song {
        val r = MediaMetadataRetriever()
        var title = fallbackName.substringBeforeLast('.')
        var artist = ""
        var duration = 0L
        try {
            r.setDataSource(ctx, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.let { if (it.isNotBlank()) title = it }
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.let { artist = it }
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { duration = it }
        } catch (e: Exception) {
            Log.w(TAG, "metadata fail $fallbackName: $e")
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
        return Song(uri = uri, displayName = fallbackName, title = title, artist = artist, durationMs = duration)
    }
}
