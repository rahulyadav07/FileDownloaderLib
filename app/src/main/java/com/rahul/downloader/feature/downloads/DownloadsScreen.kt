package com.rahul.downloader.feature.downloads

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rahul.downloader.ui.theme.DownloaderTheme

/** Stateful entry: wires ViewModel state + effects to the stateless screen. */
@Composable
fun DownloadsRoute(
    viewModel: DownloadsViewModel = viewModel(factory = DownloadsViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Downloads run either way; only the progress notification depends on this. */ }

    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.effects.collect { effect ->
                when (effect) {
                    is DownloadsEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
                    is DownloadsEffect.OpenFile -> if (!context.openFile(effect.uri)) {
                        snackbarHostState.showSnackbar("No app can open this file")
                    }
                    DownloadsEffect.RequestNotificationPermission -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            }
        }
    }

    DownloadsScreen(state = state, onIntent = viewModel::onIntent, snackbarHostState = snackbarHostState)
}

private fun Context.openFile(uri: String): Boolean {
    val parsed = uri.toUri()
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(parsed, contentResolver.getType(parsed) ?: "*/*")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** Stateless: renders [state], reports user actions as [DownloadsIntent]s. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    state: DownloadsState,
    onIntent: (DownloadsIntent) -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("Downloads") }) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "form") { NewDownloadForm(state, onIntent) }

            when {
                state.isLoading -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.isEmpty -> item(key = "empty") {
                    Text(
                        "No downloads yet",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                }
                else -> items(state.items, key = { it.id }) { item ->
                    DownloadRow(item = item, onAction = { onIntent(DownloadsIntent.ActionClicked(item.id, it)) })
                }
            }
        }
    }
}

@Composable
private fun NewDownloadForm(state: DownloadsState, onIntent: (DownloadsIntent) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = state.urlInput,
                onValueChange = { onIntent(DownloadsIntent.UrlChanged(it)) },
                label = { Text("File URL") },
                singleLine = true,
                isError = state.inputError != null,
                supportingText = state.inputError?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.fileNameInput,
                onValueChange = { onIntent(DownloadsIntent.FileNameChanged(it)) },
                label = { Text("File name (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Wi-Fi only", Modifier.weight(1f))
                Switch(
                    checked = state.wifiOnly,
                    onCheckedChange = { onIntent(DownloadsIntent.WifiOnlyChanged(it)) },
                )
            }
            Button(
                onClick = { onIntent(DownloadsIntent.StartDownload) },
                enabled = state.canSubmit,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.isEnqueuing) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("Download")
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(item: DownloadItemUi, onAction: (DownloadAction) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(item.statusText, style = MaterialTheme.typography.bodySmall)
            item.detailText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

            if (item.status != DownloadStatusUi.COMPLETED &&
                item.status != DownloadStatusUi.FAILED &&
                item.status != DownloadStatusUi.CANCELLED
            ) {
                Spacer(Modifier.height(8.dp))
                val progress = item.progress
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            if (item.actions.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    // Stable ordering regardless of Set iteration.
                    DownloadAction.entries.filter { it in item.actions }.forEach { action ->
                        TextButton(onClick = { onAction(action) }) { Text(action.label()) }
                    }
                }
            }
        }
    }
}

private fun DownloadAction.label(): String = when (this) {
    DownloadAction.PAUSE -> "Pause"
    DownloadAction.RESUME -> "Resume"
    DownloadAction.CANCEL -> "Cancel"
    DownloadAction.RETRY -> "Retry"
    DownloadAction.DELETE -> "Delete"
    DownloadAction.OPEN -> "Open"
}

@Preview(showBackground = true)
@Composable
private fun DownloadsScreenPreview() {
    DownloaderTheme {
        DownloadsScreen(
            state = DownloadsState(
                isLoading = false,
                items = listOf(
                    DownloadItemUi(
                        "1", "lecture-42.mp4", DownloadStatusUi.RUNNING, 0.42f,
                        "Downloading · 2.1 MB/s", "300.0 MB / 700.0 MB",
                        setOf(DownloadAction.PAUSE, DownloadAction.CANCEL),
                    ),
                    DownloadItemUi(
                        "2", "notes.pdf", DownloadStatusUi.COMPLETED, 1f,
                        "Completed", "4.2 MB", setOf(DownloadAction.OPEN, DownloadAction.DELETE),
                    ),
                ),
            ),
            onIntent = {},
        )
    }
}
