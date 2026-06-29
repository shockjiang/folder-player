package com.shock.folderplayer

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.shock.folderplayer.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var adapter: SongAdapter
    private var songs: List<Song> = emptyList()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val handler = Handler(Looper.getMainLooper())
    private var sleepTimerEndAt: Long = 0L
    private val sleepTick = object : Runnable {
        override fun run() {
            updateSleepLabel()
            if (sleepTimerEndAt != 0L) {
                if (System.currentTimeMillis() >= sleepTimerEndAt) {
                    triggerSleepPause()
                    sleepTimerEndAt = 0L
                    prefs.edit().remove(KEY_SLEEP_END).apply()
                    updateSleepLabel()
                } else handler.postDelayed(this, 1000L)
            }
        }
    }

    private fun triggerSleepPause() {
        // Try controller first (instant if Activity is foreground), then fall back to
        // a service intent so playback pauses even if the controller has been released.
        runCatching { controller?.pause() }
        runCatching {
            startService(Intent(this, PlaybackService::class.java).apply {
                action = PlaybackService.ACTION_SLEEP_PAUSE
            })
        }
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        contentResolver.takePersistableUriPermission(uri, flags)
        contentResolver.persistedUriPermissions
            .filter { it.uri != uri }
            .forEach { runCatching { contentResolver.releasePersistableUriPermission(it.uri, flags) } }
        prefs.edit().putString(KEY_FOLDER, uri.toString()).apply()
        loadFolder(uri)
    }

    private val askNotifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* ignore */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = getSharedPreferences("player", MODE_PRIVATE)

        adapter = SongAdapter(this) { idx -> playFromIndex(idx) }
        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = adapter

        b.pickFolderBtn.setOnClickListener { pickFolder.launch(null) }
        b.changeFolderBtn.setOnClickListener { pickFolder.launch(null) }
        b.sleepBtn.setOnClickListener { showSleepDialog() }
        b.shuffleBtn.setOnClickListener { toggleShuffle() }
        b.playPauseBtn.setOnClickListener { togglePlayPause() }
        b.nextBtn.setOnClickListener { controller?.seekToNextMediaItem() }
        b.prevBtn.setOnClickListener { controller?.seekToPreviousMediaItem() }
        updateShuffleLabel()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }

        // Restore sleep timer across process death
        val savedSleepEnd = prefs.getLong(KEY_SLEEP_END, 0L)
        if (savedSleepEnd > System.currentTimeMillis()) {
            sleepTimerEndAt = savedSleepEnd
            handler.removeCallbacks(sleepTick)
            handler.post(sleepTick)
        } else if (savedSleepEnd != 0L) {
            // expired while process was dead — make sure music is paused
            triggerSleepPause()
            prefs.edit().remove(KEY_SLEEP_END).apply()
        }

        // Restore last folder
        val saved = prefs.getString(KEY_FOLDER, null)
        if (saved != null) {
            val uri = Uri.parse(saved)
            if (hasPermission(uri)) {
                loadFolder(uri)
            } else {
                showEmpty("Stored folder access lost. Pick again.")
            }
        } else {
            showEmpty("Tap “Pick folder” to choose your music folder.")
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also {
            it.addListener({
                controller = it.get()
                attachControllerListeners()
                refreshNowPlayingUi()
            }, MoreExecutors.directExecutor())
        }
    }

    override fun onStop() {
        super.onStop()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        // Keep sleepTick running in background — it will fire triggerSleepPause()
        // via the service even when the controller is gone.
    }

    private fun attachControllerListeners() {
        val c = controller ?: return
        // Apply persisted shuffle preference
        c.shuffleModeEnabled = prefs.getBoolean(KEY_SHUFFLE, false)
        updateShuffleLabel()
        c.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { refreshNowPlayingUi() }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { refreshNowPlayingUi() }
            override fun onShuffleModeEnabledChanged(enabled: Boolean) { updateShuffleLabel() }
        })
    }

    private fun toggleShuffle() {
        val on = !prefs.getBoolean(KEY_SHUFFLE, false)
        prefs.edit().putBoolean(KEY_SHUFFLE, on).apply()
        controller?.shuffleModeEnabled = on
        updateShuffleLabel()
    }

    private fun updateShuffleLabel() {
        val on = prefs.getBoolean(KEY_SHUFFLE, false)
        b.shuffleBtn.text = if (on) "Shuffle" else "Order"
    }

    private fun hasPermission(uri: Uri): Boolean =
        contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private fun loadFolder(uri: Uri) {
        b.folderText.text = displayPath(uri)
        b.emptyText.visibility = View.GONE

        // Try cache first — show instantly while we re-scan in background.
        val cached = SongCache.load(this, uri)
        if (cached != null && cached.isNotEmpty()) {
            songs = cached
            adapter.submitList(cached)
            b.recycler.visibility = View.VISIBLE
            b.loadingBar.visibility = View.GONE
            b.songCount.text = "${cached.size} songs"
        } else {
            b.recycler.visibility = View.GONE
            b.loadingBar.visibility = View.VISIBLE
        }

        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { FolderScanner.scan(this@MainActivity, uri) }
            b.loadingBar.visibility = View.GONE
            // Only refresh UI if the scan result differs from what we already show
            val sameAsCached = cached != null && cached.size == list.size &&
                cached.zip(list).all { (a, b) -> a.uri == b.uri && a.title == b.title }
            if (!sameAsCached) {
                songs = list
                adapter.submitList(list)
                if (list.isEmpty()) {
                    showEmpty("No audio files in this folder.")
                } else {
                    b.recycler.visibility = View.VISIBLE
                    b.songCount.text = "${list.size} songs"
                }
                withContext(Dispatchers.IO) { SongCache.save(this@MainActivity, uri, list) }
            }
        }
    }

    private fun showEmpty(msg: String) {
        b.emptyText.text = msg
        b.emptyText.visibility = View.VISIBLE
        b.recycler.visibility = View.GONE
        b.loadingBar.visibility = View.GONE
        b.songCount.text = ""
    }

    private fun displayPath(uri: Uri): String {
        val docId = runCatching {
            if (uri.toString().contains("/tree/")) android.provider.DocumentsContract.getTreeDocumentId(uri) else uri.lastPathSegment ?: uri.toString()
        }.getOrDefault(uri.toString())
        return docId.replace("primary:", "/sdcard/")
    }

    private fun playFromIndex(index: Int) {
        val ctrl = controller ?: return
        if (songs.isEmpty()) return
        val items = songs.map { s ->
            MediaItem.Builder()
                .setUri(s.uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(s.title)
                        .setArtist(s.artist)
                        .build()
                )
                .build()
        }
        ctrl.setMediaItems(items, index, 0L)
        ctrl.prepare()
        ctrl.play()
    }

    private fun togglePlayPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else { if (c.mediaItemCount == 0 && songs.isNotEmpty()) playFromIndex(0) else c.play() }
    }

    private fun refreshNowPlayingUi() {
        val c = controller
        if (c == null || c.mediaItemCount == 0) {
            b.miniPlayer.visibility = View.GONE
            adapter.setNowPlaying(null)
            return
        }
        b.miniPlayer.visibility = View.VISIBLE
        val cur = c.currentMediaItem
        b.npTitle.text = cur?.mediaMetadata?.title ?: "—"
        b.npArtist.text = cur?.mediaMetadata?.artist ?: ""
        b.playPauseBtn.setImageResource(if (c.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        adapter.setNowPlaying(cur?.localConfiguration?.uri)
    }

    private fun showSleepDialog() {
        val options = arrayOf("Off", "15 min", "30 min", "45 min", "60 min", "90 min")
        val mins = arrayOf(0, 15, 30, 45, 60, 90)
        MaterialAlertDialogBuilder(this)
            .setTitle("Sleep timer")
            .setItems(options) { _, which ->
                val m = mins[which]
                if (m == 0) {
                    sleepTimerEndAt = 0L
                    handler.removeCallbacks(sleepTick)
                    prefs.edit().remove(KEY_SLEEP_END).apply()
                } else {
                    sleepTimerEndAt = System.currentTimeMillis() + m * 60_000L
                    prefs.edit().putLong(KEY_SLEEP_END, sleepTimerEndAt).apply()
                    handler.removeCallbacks(sleepTick)
                    handler.post(sleepTick)
                }
                updateSleepLabel()
            }
            .show()
    }

    private fun updateSleepLabel() {
        if (sleepTimerEndAt == 0L) {
            b.sleepBtn.text = "Timer"
        } else {
            val left = (sleepTimerEndAt - System.currentTimeMillis()).coerceAtLeast(0L) / 1000
            b.sleepBtn.text = "%d:%02d".format(left / 60, left % 60)
        }
    }

    companion object {
        const val KEY_FOLDER = "last_folder_uri"
        const val KEY_SLEEP_END = "sleep_end_at"
        const val KEY_SHUFFLE = "shuffle_enabled"
    }
}
