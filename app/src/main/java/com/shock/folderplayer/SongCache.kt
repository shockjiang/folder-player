package com.shock.folderplayer

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object SongCache {
    private const val TAG = "SongCache"

    private fun fileFor(ctx: Context, folderUri: Uri): File {
        // Hash the folder URI to a safe filename
        val key = folderUri.toString().hashCode().toString().replace('-', 'n')
        return File(ctx.filesDir, "songs_$key.json")
    }

    fun load(ctx: Context, folderUri: Uri): List<Song>? {
        val f = fileFor(ctx, folderUri)
        if (!f.exists()) return null
        return try {
            val arr = JSONArray(f.readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Song(
                    uri = Uri.parse(o.getString("uri")),
                    displayName = o.getString("displayName"),
                    title = o.getString("title"),
                    artist = o.optString("artist", ""),
                    durationMs = o.optLong("durationMs", 0L),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "load failed: $e"); null
        }
    }

    fun save(ctx: Context, folderUri: Uri, songs: List<Song>) {
        val arr = JSONArray()
        for (s in songs) {
            val o = JSONObject()
            o.put("uri", s.uri.toString())
            o.put("displayName", s.displayName)
            o.put("title", s.title)
            o.put("artist", s.artist)
            o.put("durationMs", s.durationMs)
            arr.put(o)
        }
        try { fileFor(ctx, folderUri).writeText(arr.toString()) }
        catch (e: Exception) { Log.w(TAG, "save failed: $e") }
    }
}
