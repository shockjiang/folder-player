package com.shock.folderplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.shock.folderplayer.databinding.ItemSongBinding
import java.util.concurrent.Executors

class SongAdapter(
    private val ctx: Context,
    private val onClick: (Int) -> Unit,
) : ListAdapter<Song, SongAdapter.VH>(DIFF) {

    private val artCache = LruCache<String, Bitmap>(64)
    private val ioExec = Executors.newFixedThreadPool(2)
    private var nowPlayingUri: Uri? = null

    fun setNowPlaying(uri: Uri?) {
        if (uri == nowPlayingUri) return
        nowPlayingUri = uri
        notifyDataSetChanged()
    }

    inner class VH(val b: ItemSongBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.setOnClickListener {
                if (bindingAdapterPosition != RecyclerView.NO_POSITION) onClick(bindingAdapterPosition)
            }
        }
        fun bind(s: Song) {
            b.title.text = s.title
            b.artist.text = s.artist.ifBlank { "—" }
            b.duration.text = formatDuration(s.durationMs)
            val highlight = s.uri == nowPlayingUri
            b.nowPlayingDot.visibility = if (highlight) android.view.View.VISIBLE else android.view.View.GONE

            // Album art: cache + async decode
            val key = s.uri.toString()
            val cached = artCache.get(key)
            if (cached != null) {
                b.cover.setImageBitmap(cached)
            } else {
                b.cover.setImageResource(R.drawable.ic_default_album)
                ioExec.execute {
                    val bmp = extractArt(ctx, s.uri)
                    if (bmp != null) artCache.put(key, bmp)
                    b.cover.post {
                        // only set if still bound to same item
                        if (bindingAdapterPosition != RecyclerView.NO_POSITION &&
                            getItem(bindingAdapterPosition).uri == s.uri && bmp != null) {
                            b.cover.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }
    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<Song>() {
            override fun areItemsTheSame(a: Song, b: Song) = a.uri == b.uri
            override fun areContentsTheSame(a: Song, b: Song) = a == b
        }
        fun formatDuration(ms: Long): String {
            if (ms <= 0) return ""
            val s = ms / 1000
            return "%d:%02d".format(s / 60, s % 60)
        }
        fun extractArt(ctx: Context, uri: Uri): Bitmap? {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(ctx, uri)
                val bytes = r.embeddedPicture ?: return null
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            } catch (_: Exception) { null }
            finally { try { r.release() } catch (_: Exception) {} }
        }
    }
}
