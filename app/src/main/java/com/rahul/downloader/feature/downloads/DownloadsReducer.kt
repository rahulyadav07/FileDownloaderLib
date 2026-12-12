package com.rahul.downloader.feature.downloads

/** Pure function: (State, Result) → State. No Android, no coroutines → trivially unit-testable. */
object DownloadsReducer {

    fun reduce(state: DownloadsState, result: DownloadsResult): DownloadsState = when (result) {
        is DownloadsResult.UrlChanged -> state.copy(urlInput = result.value, inputError = null)
        is DownloadsResult.FileNameChanged -> state.copy(fileNameInput = result.value)
        is DownloadsResult.WifiOnlyChanged -> state.copy(wifiOnly = result.enabled)
        is DownloadsResult.InputInvalid -> state.copy(inputError = result.message)
        DownloadsResult.EnqueueStarted -> state.copy(isEnqueuing = true, inputError = null)
        DownloadsResult.EnqueueSucceeded -> state.copy(
            isEnqueuing = false,
            urlInput = "",
            fileNameInput = "",
        )
        is DownloadsResult.EnqueueFailed -> state.copy(isEnqueuing = false, inputError = result.message)
        is DownloadsResult.ItemsLoaded -> state.copy(isLoading = false, items = result.items)
    }
}
