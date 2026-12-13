package dev.herdr.sdk.session

import dev.herdr.sdk.rpc.generated.FileResult
import dev.herdr.sdk.rpc.generated.FileWriteRpc
import dev.herdr.sdk.rpc.generated.HelloRpc
import dev.herdr.sdk.rpc.generated.OptionalNullable
import dev.herdr.sdk.rpc.generated.PutResult
import dev.herdr.sdk.rpc.generated.TerminalPutBeginRpc
import dev.herdr.sdk.rpc.generated.TerminalPutChunkRpc
import dev.herdr.sdk.rpc.generated.TerminalPutFinishRpc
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
 * A refusal sent nothing. A contradicting reply sent requests, so Core may still hold an open part for
 * the transfer; the pinned Core drops an unfinished part when its connection or terminal goes, and giving
 * up explicitly is `terminal.put_abort`. Nothing here is retried.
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
 * fails the call instead of landing a wrong file. Nothing is retried: a failed call leaves the outcome to
 * the caller, and the pinned Core drops an unfinished part with its connection or terminal.
 *
 * @throws FileTransferException before any request when the session is not framed, or the handle, size,
 * or limits break the pinned contract; after sending, when Core echoes another handle, acknowledges
 * fewer bytes than were sent, or reports another finished size. A Core refusal arrives as [RpcException].
 */
public suspend fun HerdrSession.putFile(
    terminal: String,
    name: String,
    bytes: ByteArray,
    transfer: String = randomTransferHandle(),
): PutResult {
    requireFramedUpload()
    requireTransferHandle(transfer)
    requireUploadSize(bytes.size)
    beginTransfer(terminal, name, bytes.size, transfer)
    sendPieces(bytes, transfer)
    return requireCompletion(TerminalPutFinishRpc.putFinish(this, transfer = transfer), bytes.size)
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
 * size must be at most [MAX_TRANSFER_BYTES]; its result reports the absolute path and bytes written.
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
