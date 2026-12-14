package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.FileResult
import jp.ydog.herdr.kt.rpc.generated.FileWriteRpc
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.PutResult
import jp.ydog.herdr.kt.rpc.generated.TerminalPutAbortRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutBeginRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutFinishRpc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64
import kotlin.random.Random

/** Raw bytes one chunked upload may carry, from the pinned `terminal.put_begin` `bytes` parameter. */
public const val MAX_TRANSFER_BYTES: Int = 8 * 1024 * 1024

/** Raw bytes one chunked upload piece may carry, from the pinned `terminal.put_chunk` `data` parameter. */
public const val MAX_TRANSFER_PIECE_BYTES: Int = 1024 * 1024

private const val MIN_TRANSFER_HANDLE_LENGTH: Int = 16
private const val MAX_TRANSFER_HANDLE_LENGTH: Int = 64
private const val HEX_DIGITS: String = "0123456789abcdefABCDEF"

/**
 * A file transfer that breaks the pinned contract. The SDK refused a request before sending it, or a Core
 * reply contradicted the bytes sent so far or the size begun with.
 *
 * A refusal sent nothing. A reply that contradicts the bytes sent or the size begun after the begin sent
 * requests, so [putFile] aborts that begun transfer before it throws and the pinned Core removes its
 * part. An abort that itself fails is suppressed on this exception. Nothing here is retried.
 */
public class FileTransferException(
    message: String,
) : SessionException(message)

/**
 * Uploads [bytes] to [name] beside [terminal] through the pinned chunked put:
 * [TerminalPutBeginRpc], then [TerminalPutChunkRpc] at the exact offset received so far, then
 * [TerminalPutFinishRpc]. Returns the completed [PutResult], whose `bytes` must equal [bytes] size.
 *
 * The four upload methods are framed-mode only; a plain session is refused here rather than told
 * `needs_framed` by Core. A transfer is at most [MAX_TRANSFER_BYTES] raw bytes and each piece at most
 * [MAX_TRANSFER_PIECE_BYTES]. [transfer] names the whole upload and is 16 to 64 hex digits; a caller can
 * reuse its own value to correlate attempts, and the default random value keeps concurrent uploads apart.
 * Every piece is checked against Core's cumulative acknowledgement, so a short or reordered Core reply
 * fails the call instead of landing a wrong file. Nothing is retried. A failure or cancellation after the
 * begin gives the transfer up through `terminal.put_abort` before it rethrows, so Core removes the part it
 * had begun. A begin whose own outcome is unknown, because its caller was cancelled or its request went
 * unanswered after it was written, is given up the same way, since Core may already hold the part. That
 * abort runs uncancellably and is bounded by the session request timeout, and its own failure is
 * suppressed on the original failure. A begin Core answered with a refusal, or with another handle than
 * the one asked for, sends no abort: Core holds no part under [transfer] then. Past this call, a transfer
 * a caller holds only by handle is given up with [TerminalPutAbortRpc.putAbort].
 *
 * @throws FileTransferException before any request when the session is not framed, or the handle, size,
 * or limits break the pinned contract; after sending, when Core acknowledges fewer bytes than were sent or
 * reports another finished size. A Core refusal arrives as [RpcException]. A cancelled call throws the
 * [kotlinx.coroutines.CancellationException] it was given, after aborting.
 */
@Suppress("TooGenericExceptionCaught")
public suspend fun HerdrSession.putFile(
    terminal: String,
    name: String,
    bytes: ByteArray,
    transfer: String = randomTransferHandle(),
): PutResult {
    requireFramedUpload()
    requireTransferHandle(transfer)
    requireUploadSize(bytes.size)
    try {
        beginTransfer(terminal, name, bytes.size, transfer)
    } catch (failure: Throwable) {
        // A begin whose answer never came may have begun a part: a cancelled caller, or a request left
        // unanswered after it was written, cannot tell, and Core keeps what it began.
        if (failure is RpcOutcomeUnknownException || failure is CancellationException) {
            abandonTransfer(transfer, failure)
        }
        throw failure
    }
    return completeTransfer(bytes, transfer)
}

@Suppress("TooGenericExceptionCaught")
private suspend fun HerdrSession.completeTransfer(
    bytes: ByteArray,
    transfer: String,
): PutResult =
    try {
        sendPieces(bytes, transfer)
        requireCompletion(TerminalPutFinishRpc.putFinish(this, transfer = transfer), bytes.size)
    } catch (failure: Throwable) {
        abandonTransfer(transfer, failure)
        throw failure
    }

/**
 * Gives up a begun transfer so Core removes the part it kept, whatever ended the upload. It runs
 * uncancellably, because a caller that walked away is the case it exists for, and its own failure is
 * suppressed on [failure] so the reason the upload ended stays the one reported.
 */
@Suppress("TooGenericExceptionCaught")
private suspend fun HerdrSession.abandonTransfer(
    transfer: String,
    failure: Throwable,
) {
    try {
        withContext(NonCancellable) { TerminalPutAbortRpc.putAbort(this@abandonTransfer, transfer = transfer) }
    } catch (abandonFailure: Throwable) {
        if (abandonFailure !== failure) failure.addSuppressed(abandonFailure)
    }
}

private suspend fun HerdrSession.beginTransfer(
    terminal: String,
    name: String,
    size: Int,
    transfer: String,
) {
    val begun =
        TerminalPutBeginRpc.putBegin(
            this,
            bytes = size.toULong(),
            name = name,
            terminal = terminal,
            transfer = transfer,
        )
    if (begun.transfer != transfer) {
        throw FileTransferException("Core began put '${begun.transfer}', not the '$transfer' asked for")
    }
}

private suspend fun HerdrSession.sendPieces(
    bytes: ByteArray,
    transfer: String,
) {
    var offset = 0
    while (offset < bytes.size) {
        val end = minOf(offset + MAX_TRANSFER_PIECE_BYTES, bytes.size)
        val piece =
            TerminalPutChunkRpc.putChunk(
                this,
                data = Base64.Default.encode(bytes.copyOfRange(offset, end)),
                offset = offset.toULong(),
                transfer = transfer,
            )
        if (piece.bytes != end.toULong()) {
            throw FileTransferException(
                "Core acknowledged " + piece.bytes + " bytes for the piece ending at $end",
            )
        }
        offset = end
    }
}

private fun requireCompletion(
    finished: PutResult,
    size: Int,
): PutResult {
    if (finished.bytes != size.toULong()) {
        throw FileTransferException("Core finished the put at ${finished.bytes} bytes, not the $size begun")
    }
    return finished
}

/**
 * Writes [bytes] through [FileWriteRpc], which carries the whole content base64 in one request. The raw
 * size must be at most [MAX_TRANSFER_BYTES]; its result reports the path and bytes written.
 *
 * [path] goes out as given: absolute, or relative to [cwd] as Core resolves it. The SDK never joins,
 * normalizes, or relocates the path; Core resolves it, and follows a symlink to its target, so a write
 * lands where the request names or at that link's target. It never runs what it wrote either; a
 * transferred file is a file, and starting one is a separate `terminal.run` the caller asks for.
 *
 * @throws FileTransferException before any request when [bytes] is above the pinned write bound.
 */
public suspend fun HerdrSession.writeFile(
    path: String,
    bytes: ByteArray,
    cwd: OptionalNullable<String> = OptionalNullable.Omitted,
    on: OptionalNullable<String> = OptionalNullable.Omitted,
): FileResult {
    if (bytes.size > MAX_TRANSFER_BYTES) {
        throw FileTransferException("A file write carries at most $MAX_TRANSFER_BYTES raw bytes, not ${bytes.size}")
    }
    return FileWriteRpc.write(
        this,
        data = Base64.Default.encode(bytes),
        path = path,
        cwd = cwd,
        on = on,
    )
}

private fun HerdrSession.requireFramedUpload() {
    if (!HelloRpc.result(this).framed) {
        throw FileTransferException("A chunked put needs framed mode: connect with framed = true")
    }
}

private fun requireTransferHandle(transfer: String) {
    val valid = transfer.length in MIN_TRANSFER_HANDLE_LENGTH..MAX_TRANSFER_HANDLE_LENGTH
    if (!valid || transfer.any { it !in HEX_DIGITS }) {
        throw FileTransferException(
            "A transfer handle is $MIN_TRANSFER_HANDLE_LENGTH to $MAX_TRANSFER_HANDLE_LENGTH " +
                "hex digits, not '$transfer'",
        )
    }
}

private fun requireUploadSize(size: Int) {
    if (size > MAX_TRANSFER_BYTES) {
        throw FileTransferException("A chunked put carries at most $MAX_TRANSFER_BYTES raw bytes, not $size")
    }
}

private const val HEX_BYTE_MASK: Int = 0xFF
private const val HEX_RADIX: Int = 16

private fun randomTransferHandle(): String =
    Random.nextBytes(MIN_TRANSFER_HANDLE_LENGTH).joinToString("") { byte ->
        (byte.toInt() and HEX_BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
    }
