package com.rahul.downloader.core.mvi

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Marker types for the MVI contract of a screen. */
interface UiState
interface UiIntent
interface UiEffect

/**
 * Minimal MVI base:
 *
 *   View ──Intent──► ViewModel ──Result──► Reducer ──State──► View
 *                        └──────────────Effect (one-shot)──────► View
 *
 * - [state] is the single, immutable source of truth for the UI.
 * - [effects] carries one-shot events (snackbar, navigation, permission requests)
 *   that must not be replayed on configuration change.
 */
abstract class MviViewModel<S : UiState, I : UiIntent, E : UiEffect>(
    initialState: S,
) : ViewModel() {

    private val _state = MutableStateFlow(initialState)
    val state: StateFlow<S> = _state.asStateFlow()

    private val _effects = Channel<E>(Channel.BUFFERED)
    val effects: Flow<E> = _effects.receiveAsFlow()

    protected val currentState: S get() = _state.value

    /** The only entry point from the View. */
    fun onIntent(intent: I) = handleIntent(intent)

    protected abstract fun handleIntent(intent: I)

    /** Apply a state transition atomically. Subclasses pass their pure reducer here. */
    protected fun setState(reducer: S.() -> S) = _state.update(reducer)

    protected fun sendEffect(effect: E) {
        viewModelScope.launch { _effects.send(effect) }
    }
}
