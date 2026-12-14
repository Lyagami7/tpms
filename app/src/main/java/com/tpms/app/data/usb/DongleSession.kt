package com.tpms.app.data.usb

import android.hardware.usb.UsbRequest
import com.tpms.app.domain.model.DongleProtocol
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer

/**
 * One open dongle. The only reader of its connection: a dedicated thread waits on a queued
 * [UsbRequest] (interruptible, unlike a blocking bulkTransfer) and hands chunks to a channel.
 * Not reused: a reconnect creates a new session, so parser state never outlives a connection.
 */
class DongleSession(
    private val link: UsbLink,
    val decoder: FrameDecoder,
    private val debugLog: UsbDebugLog,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Experiment (service menu): acknowledge every AA55 tyre frame, so the receiver may stop
     * repeating its cache; such a session is not closed for a quiet spell.
     */
    val ackFrames: Boolean = false
) {
    val protocol: DongleProtocol get() = decoder.protocol
    val deviceName: String get() = link.deviceName
    val vidPid: String get() = link.vidPid
    val openedAtMs: Long = clock()

    /** See [DongleProtocol.streamsContinuously]. */
    val streamsContinuously: Boolean get() = protocol.streamsContinuously

    @Volatile
    var lastBytesAtMs: Long = openedAtMs
        private set

    /** At least one byte arrived; a session that dies without any counts as silent. */
    @Volatile
    var hasReceivedBytes: Boolean = false
        private set

    @Volatile
    var closeReason: String? = null
        private set

    val isClosed: Boolean get() = closeReason != null

    private val chunks = Channel<ByteArray>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The reader's queued request; set and cleared by the reader, cancelled by [close]. Under [requestLock]. */
    private var request: UsbRequest? = null
    private val requestLock = Any()

    /**
     * Serialises [close] with [start] and [send], so no write runs on a connection being closed.
     * The reader thread never takes it, so [close] may hold it while it waits for the reader.
     */
    private val closeLock = Any()
    private var closeResult: Boolean? = null
    private val reader = Thread({ readLoop() }, "tpms-usb-reader").apply { isDaemon = true }

    /** Sends the handshake and starts the reader; does nothing once the session is closed. */
    fun start() {
        synchronized(closeLock) {
            if (isClosed) return
            decoder.handshakeFrames().forEach { frame ->
                val ok = link.write(frame)
                debugLog.raw(TAG, "TX ${if (ok) "OK" else "FAIL"} ${frame.size}b: ${frame.toHexPreview()}")
            }
            reader.start()
        }
    }

    /** Writes [frame] to the dongle (an acknowledgement); false when it could not be sent or the session is closed. */
    fun send(frame: ByteArray): Boolean {
        synchronized(closeLock) {
            if (isClosed) return false
            return runCatching { link.write(frame) }.getOrDefault(false)
        }
    }

    /** Next chunk, or null on timeout or once the reader has stopped (check [isClosed]). */
    suspend fun receive(timeoutMs: Long): ByteArray? =
        withTimeoutOrNull(timeoutMs) { chunks.receiveCatching().getOrNull() }

    fun silentForMs(now: Long = clock()): Long = now - lastBytesAtMs

    /**
     * Stops the reader step by step, each step with its own deadline: cancel the queued request,
     * then release the interfaces (aborts the transfer in the kernel), and close the connection
     * only once the reader thread has exited. Returns false if the reader is still stuck.
     * Idempotent: later calls wait for the first one and return its result.
     */
    fun close(reason: String): Boolean = synchronized(closeLock) {
        closeResult ?: stop(reason).also { closeResult = it }
    }

    private fun stop(reason: String): Boolean {
        markClosed(reason)
        synchronized(requestLock) { runCatching { request?.cancel() } }
        if (awaitReader()) {
            link.releaseInterfaces()
            link.close()
            return true
        }
        debugLog.warn(TAG, "Reader did not stop after cancel — releasing interfaces")
        link.releaseInterfaces()
        if (awaitReader()) {
            link.close()
            return true
        }
        // Closing under a blocked read risks use-after-free in usbfs; leave the fd to the process.
        debugLog.error(TAG, "Reader thread stuck in kernel — connection left open")
        return false
    }

    private fun awaitReader(): Boolean {
        if (!reader.isAlive) return true
        runCatching { reader.join(STOP_STEP_TIMEOUT_MS) }
        return !reader.isAlive
    }

    private fun markClosed(reason: String) {
        synchronized(this) {
            if (closeReason == null) closeReason = reason
        }
    }

    private fun readLoop() {
        val connection = link.connection
        val endpoint = link.inEndpoint
        val usbRequest = UsbRequest()
        try {
            if (!usbRequest.initialize(connection, endpoint)) {
                markClosed("request init failed")
                return
            }
            synchronized(requestLock) { request = usbRequest }
            val buffer = ByteBuffer.allocateDirect(endpoint.maxPacketSize.coerceAtLeast(64))
            while (!isClosed) {
                buffer.clear()
                if (!usbRequest.queue(buffer)) {
                    markClosed("request queue failed")
                    break
                }
                // close() may have cancelled between the loop check and the queue (a no-op on a
                // request not queued yet): cancel the queued one ourselves so requestWait returns.
                if (isClosed) runCatching { usbRequest.cancel() }
                val completed = connection.requestWait()
                if (isClosed) break
                if (completed == null) {
                    markClosed("read failed")
                    break
                }
                val size = buffer.position()
                if (size > 0) {
                    val data = ByteArray(size)
                    buffer.flip()
                    buffer.get(data)
                    lastBytesAtMs = clock()
                    hasReceivedBytes = true
                    chunks.trySend(data)
                }
            }
        } catch (t: Throwable) {
            markClosed("read error: ${t.message}")
        } finally {
            synchronized(requestLock) {
                request = null
                runCatching { usbRequest.close() }
            }
            chunks.close()
        }
    }

    companion object {
        private const val TAG = "TPMS_RAW"
        private const val STOP_STEP_TIMEOUT_MS = 1_000L
    }
}
