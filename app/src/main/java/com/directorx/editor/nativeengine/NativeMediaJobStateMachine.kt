package com.directorx.editor.nativeengine

import java.util.concurrent.atomic.AtomicReference

enum class NativeMediaJobState { CREATED, QUEUED, RUNNING, CANCELLING, SUCCEEDED, FAILED, CANCELLED }

internal class NativeMediaJobStateMachine {
    private val current = AtomicReference(NativeMediaJobState.CREATED)
    val state: NativeMediaJobState get() = current.get()
    val isTerminal: Boolean get() = state in TERMINAL

    fun transition(next: NativeMediaJobState): Boolean {
        while (true) {
            val previous = current.get()
            if (previous in TERMINAL || next !in ALLOWED[previous].orEmpty()) return false
            if (current.compareAndSet(previous, next)) return true
        }
    }

    private companion object {
        val TERMINAL = setOf(NativeMediaJobState.SUCCEEDED, NativeMediaJobState.FAILED, NativeMediaJobState.CANCELLED)
        val ALLOWED = mapOf(
            NativeMediaJobState.CREATED to setOf(NativeMediaJobState.QUEUED, NativeMediaJobState.CANCELLED, NativeMediaJobState.FAILED),
            NativeMediaJobState.QUEUED to setOf(NativeMediaJobState.RUNNING, NativeMediaJobState.CANCELLING, NativeMediaJobState.CANCELLED, NativeMediaJobState.FAILED),
            NativeMediaJobState.RUNNING to setOf(NativeMediaJobState.CANCELLING, NativeMediaJobState.SUCCEEDED, NativeMediaJobState.FAILED, NativeMediaJobState.CANCELLED),
            NativeMediaJobState.CANCELLING to setOf(NativeMediaJobState.CANCELLED, NativeMediaJobState.FAILED),
        )
    }
}
