package com.rahul.downloader.feature.downloads

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.rahul.downloader.DownloaderApp
import com.rahul.downloader.core.mvi.MviViewModel
import com.rahul.downloader.data.DownloadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

class DownloadsViewModel(
    private val repository: DownloadRepository,
    private val mapper: DownloadUiMapper = DownloadUiMapper(),
) : MviViewModel<DownloadsState, DownloadsIntent, DownloadsEffect>(DownloadsState()) {

    init {
        // State lives in the library's Room DB, not here. After rotation or process death
        // the ViewModel simply re-subscribes and gets the current truth.
        repository.observeDownloads()
            .map { list -> list.map(mapper::map) }
            .distinctUntilChanged()
            .onEach { reduce(DownloadsResult.ItemsLoaded(it)) }
            .catch { e ->
                reduce(DownloadsResult.ItemsLoaded(emptyList()))
                sendEffect(DownloadsEffect.ShowMessage(e.message ?: "Couldn't load downloads"))
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: DownloadsIntent) {
        when (intent) {
            is DownloadsIntent.UrlChanged -> reduce(DownloadsResult.UrlChanged(intent.value))
            is DownloadsIntent.FileNameChanged -> reduce(DownloadsResult.FileNameChanged(intent.value))
            is DownloadsIntent.WifiOnlyChanged -> reduce(DownloadsResult.WifiOnlyChanged(intent.enabled))
            DownloadsIntent.StartDownload -> startDownload()
            is DownloadsIntent.ActionClicked -> onAction(intent.id, intent.action)
        }
    }

    private fun reduce(result: DownloadsResult) = setState { DownloadsReducer.reduce(this, result) }

    private fun startDownload() {
        val state = currentState
        if (!state.canSubmit) return

        when (val input = DownloadInputValidator.validate(state.urlInput, state.fileNameInput)) {
            is DownloadInputValidator.Result.Invalid -> reduce(DownloadsResult.InputInvalid(input.message))
            is DownloadInputValidator.Result.Valid -> {
                reduce(DownloadsResult.EnqueueStarted)
                sendEffect(DownloadsEffect.RequestNotificationPermission)
                viewModelScope.launch {
                    try {
                        repository.startDownload(input.url, input.fileName, state.wifiOnly)
                        reduce(DownloadsResult.EnqueueSucceeded)
                        sendEffect(DownloadsEffect.ShowMessage("Added ${input.fileName}"))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reduce(DownloadsResult.EnqueueFailed(e.message ?: "Couldn't start download"))
                    }
                }
            }
        }
    }

    private fun onAction(id: String, action: DownloadAction) {
        if (action == DownloadAction.OPEN) {
            val uri = currentState.items.firstOrNull { it.id == id }?.fileUri
            sendEffect(
                if (uri != null) DownloadsEffect.OpenFile(uri)
                else DownloadsEffect.ShowMessage("File is not available")
            )
            return
        }
        viewModelScope.launch {
            try {
                when (action) {
                    DownloadAction.PAUSE -> repository.pause(id)
                    DownloadAction.RESUME -> repository.resume(id)
                    DownloadAction.CANCEL -> repository.cancel(id)
                    DownloadAction.RETRY -> repository.retry(id)
                    DownloadAction.DELETE -> repository.delete(id)
                    DownloadAction.OPEN -> Unit
                }
                // No manual state change: the library emits the new state through observeByTag.
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendEffect(DownloadsEffect.ShowMessage(e.message ?: "Action failed"))
            }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as DownloaderApp
                DownloadsViewModel(app.container.downloadRepository)
            }
        }
    }
}
