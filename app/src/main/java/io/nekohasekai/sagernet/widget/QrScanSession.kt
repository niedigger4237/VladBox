package io.nekohasekai.sagernet.widget

import java.util.concurrent.atomic.AtomicReference

/** One camera or gallery session owns import until completion. */
internal class QrScanSession(pickerPending: Boolean = false) {
    enum class State { READY, PICKER, IMPORTING, RETRY, CLOSED }

    private val state = AtomicReference(if (pickerPending) State.PICKER else State.READY)
    val current: State get() = state.get()

    fun openPicker() = state.compareAndSet(State.READY, State.PICKER)
    fun cancelPicker() = state.compareAndSet(State.PICKER, State.READY)
    fun acceptGallery() = state.compareAndSet(State.PICKER, State.IMPORTING)
    fun acceptCamera() = state.compareAndSet(State.READY, State.IMPORTING)
    fun fail() = state.compareAndSet(State.IMPORTING, State.RETRY)
    fun retry() = state.compareAndSet(State.RETRY, State.READY)
    fun close() { state.set(State.CLOSED) }
}
