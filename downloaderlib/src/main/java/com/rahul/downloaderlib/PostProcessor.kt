package com.rahul.downloaderlib

import java.io.File

/** Runs after integrity verification and before publishing (unzip, decrypt…). Returns the file to publish. */
public interface PostProcessor {
    public suspend fun process(file: File, info: DownloadInfo): File
}
