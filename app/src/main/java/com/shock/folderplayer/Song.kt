package com.shock.folderplayer

import android.net.Uri

data class Song(
    val uri: Uri,
    val displayName: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
)
