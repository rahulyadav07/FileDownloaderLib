package com.rahul.downloader.feature.downloads

import com.rahul.downloader.core.mvi.UiEffect
import com.rahul.downloader.core.mvi.UiIntent
import com.rahul.downloader.core.mvi.UiState

// ───────────────────────────── State ─────────────────────────────

data class DownloadsState(
    val urlInput: String = "",
    val fileNameInput: String = "",
    val wifiOnly: Boolean = false,
    val inputError: String? = null,
    val isEnqueuing: Boolean = false,
    val isLoading: Boolean = true,
    val items: List<DownloadItemUi> = emptyList(),
) : UiState {
    val canSubmit: Boolean get() = urlInput.isNotBlank() && !isEnqueuing
    val isEmpty: Boolean get() = !isLoading && items.isEmpty()
}

data class DownloadItemUi(
    val id: String,
    val title: String,
    val status: DownloadStatusUi,
    /** 0f..1f, or null for indeterminate (unknown total / verifying / queued). */
    val progress: Float?,
    val statusText: String,
    val detailText: String?,
    val actions: Set<DownloadAction>,
    /** Set only when completed; kept as String so the UI model stays JVM-pure. */
    val fileUri: String? = null,
)

enum class DownloadStatusUi { QUEUED, WAITING, RUNNING, PAUSED, RETRYING, VERIFYING, COMPLETED, FAILED, CANCELLED }

enum class DownloadAction { PAUSE, RESUME, CANCEL, RETRY, DELETE, OPEN }

// ───────────────────────────── Intent ────────────────────────────

sealed interface DownloadsIntent : UiIntent {
    data class UrlChanged(val value: String) : DownloadsIntent
    data class FileNameChanged(val value: String) : DownloadsIntent
    data class WifiOnlyChanged(val enabled: Boolean) : DownloadsIntent
    data object StartDownload : DownloadsIntent
    data class ActionClicked(val id: String, val action: DownloadAction) : DownloadsIntent
}

// ─────────────────────── Result (partial state) ──────────────────

/** Output of intent processing / data streams; the only input to the reducer. */
sealed interface DownloadsResult {
    data class UrlChanged(val value: String) : DownloadsResult
    data class FileNameChanged(val value: String) : DownloadsResult
    data class WifiOnlyChanged(val enabled: Boolean) : DownloadsResult
    data class InputInvalid(val message: String) : DownloadsResult
    data object EnqueueStarted : DownloadsResult
    data object EnqueueSucceeded : DownloadsResult
    data class EnqueueFailed(val message: String) : DownloadsResult
    data class ItemsLoaded(val items: List<DownloadItemUi>) : DownloadsResult
}

// ───────────────────────────── Effect ────────────────────────────

sealed interface DownloadsEffect : UiEffect {
    data class ShowMessage(val message: String) : DownloadsEffect
    data class OpenFile(val uri: String) : DownloadsEffect
    /** Host app (not the library) asks for POST_NOTIFICATIONS at a meaningful moment. */
    data object RequestNotificationPermission : DownloadsEffect
}
