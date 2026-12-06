/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import android.os.Handler
import android.os.HandlerThread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * One thread that owns the OpenGL context and the [MultiFrameProcessor] (which must always be used
 * from the same thread). The context and compiled shaders live as long as the engine, so only the
 * first photo pays for them.
 */
class ArcoEngine {
    private val thread = HandlerThread("arco-gpu").apply { start() }
    private val handler = Handler(thread.looper)
    private var processor: MultiFrameProcessor? = null // GPU thread only

    /** Runs [block] on the GPU thread and returns its result (or rethrows what it threw). */
    suspend fun <T> run(block: (MultiFrameProcessor) -> T): T = suspendCancellableCoroutine { cont ->
        handler.post {
            try {
                val p = processor ?: MultiFrameProcessor().also { processor = it }
                cont.resume(block(p))
            } catch (t: Throwable) {
                cont.resumeWithException(t)
            }
        }
    }

    /** Posts [block] to the GPU thread without waiting; [done] completes when it has run (or fails with what it threw). */
    fun runAsync(done: CompletableDeferred<Unit>, block: (MultiFrameProcessor) -> Unit) {
        handler.post {
            try {
                block(processor ?: MultiFrameProcessor().also { processor = it })
                done.complete(Unit)
            } catch (t: Throwable) {
                done.completeExceptionally(t)
            }
        }
    }

    /** Drops GL resources and stops the thread. The engine cannot be used afterwards. */
    fun release() {
        handler.post {
            processor?.release()
            processor = null
            thread.quitSafely()
        }
    }
}
