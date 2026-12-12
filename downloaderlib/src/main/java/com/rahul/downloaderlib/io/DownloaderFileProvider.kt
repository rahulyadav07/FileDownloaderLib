package com.rahul.downloaderlib.io

import androidx.core.content.FileProvider

/** Own subclass so it never collides with a FileProvider the host app declares. */
internal class DownloaderFileProvider : FileProvider()
