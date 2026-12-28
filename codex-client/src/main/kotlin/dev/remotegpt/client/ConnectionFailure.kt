package dev.remotegpt.client

/** Fixed diagnostic categories: never include server messages, addresses or credentials. */
enum class ClientErrorCode {
    INVALID_SSH_ENDPOINT,
    MISSING_PRIVATE_KEY,
    PROXY_CONNECT_FAILED,
    CONNECTION_CLOSED,
    REQUEST_EXPIRED,
    UNSUPPORTED_APPROVAL,
    APPROVAL_ALREADY_SUBMITTED,
    UNSUPPORTED_QUESTION,
    INCOMPLETE_ANSWERS,
    INVALID_OPTION_ANSWER,
    ANSWER_ALREADY_SUBMITTED,
    THREAD_ID_MISMATCH,
    INVALID_REMOTE_DIRECTORY,
    PATH_OCCUPIED_BY_FILE,
    TEXT_TOO_LARGE_TO_EDIT,
    NOT_EDITABLE_TEXT,
    UNSUPPORTED_TEXT_ENCODING,
    TEXT_EXCEEDS_SAVE_LIMIT,
    PREVIEW_TOO_LARGE,
    REPEATED_MODEL_CURSOR,
}

class ClientArgumentException(val code: ClientErrorCode, message: String) : IllegalArgumentException(message)
class ClientStateException(val code: ClientErrorCode, message: String) : IllegalStateException(message)

class EventBacklog : Exception("Client event backlog exceeded; resynchronizing session.")
class ProxyClosed(val code: Int, val remote: Boolean, val heartbeat: Boolean) : Exception("Proxy WebSocket closed ($code)")
class HostKeyRejected : Exception("Host key fingerprint was not trusted.")
class DaemonNotRunning : Exception("Codex App Server daemon is not running.")
class RemoteCommandFailed : Exception("Remote Codex command exited with an error.")
class SshHandshakeReset(cause: Throwable) : java.io.IOException("Connection reset before SSH host verification", cause)

internal fun isConnectionReset(error: Throwable) =
    generateSequence(error) { it.cause }.take(8).any {
        it is java.net.SocketException && (it.message.orEmpty().contains("connection reset", true) ||
            it.message.orEmpty().contains("ECONNRESET", true))
    }

class RemoteCommandTimeout : Exception("Remote Codex command timed out.")

fun connectionDiagnostic(error: Throwable?): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val proxy = causes.filterIsInstance<ProxyClosed>().firstOrNull()
    return when {
        causes.any { it is EventBacklog } -> "event_backlog"
        causes.any { it is HostKeyRejected } -> "host_key_rejected"
        causes.any { it is SshHandshakeReset } -> "ssh_handshake_reset"
        causes.any { it is UnsupportedServer } -> "incompatible_version"
        causes.any { it is DaemonNotRunning } -> "daemon_not_running"
        causes.any { it.javaClass.simpleName == "UserAuthException" } -> "ssh_authentication"
        proxy != null -> "websocket_close code=${proxy.code} remote=${proxy.remote} heartbeat=${proxy.heartbeat}"
        causes.any { it is RemoteCommandFailed } -> "remote_command_failed"
        causes.any { it is RemoteCommandTimeout || it is java.net.SocketTimeoutException || it is kotlinx.coroutines.TimeoutCancellationException } -> "timeout"
        causes.any { it.javaClass.simpleName == "TransportException" } -> "ssh_transport"
        causes.any { it is kotlinx.serialization.SerializationException } -> "protocol_decode"
        error == null -> "closed"
        else -> error.javaClass.simpleName
    }
}

enum class RestoreFailure { WRITER, NETWORK, SERVER, MISSING, PROTOCOL, OTHER }

fun restoreFailure(error: Throwable): RestoreFailure {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val rpc = causes.filterIsInstance<RpcException>().firstOrNull()
    val message = rpc?.message.orEmpty().lowercase()
    return when {
        causes.any { it is ThreadUnavailable } -> RestoreFailure.MISSING
        rpc?.method == "thread/resume" && ("already has an active writer" in message ||
            "open in another app" in message) -> RestoreFailure.WRITER
        rpc != null && ("thread not found" in message || "thread does not exist" in message ||
            "no rollout found for thread" in message || "thread has been deleted" in message) -> RestoreFailure.MISSING
        causes.any { it is UnsupportedServer || it is kotlinx.serialization.SerializationException ||
            it is ClientStateException && it.code == ClientErrorCode.THREAD_ID_MISMATCH } ||
            rpc?.code in setOf(-32600, -32601, -32602, -32700) -> RestoreFailure.PROTOCOL
        causes.any { it is DaemonNotRunning || it is RemoteCommandFailed || it is RemoteCommandTimeout ||
            it is ClientStateException && it.code == ClientErrorCode.PROXY_CONNECT_FAILED } -> RestoreFailure.SERVER
        causes.any { it is java.io.IOException || it is ProxyClosed || it is kotlinx.coroutines.TimeoutCancellationException ||
            it is ClientStateException && it.code == ClientErrorCode.CONNECTION_CLOSED ||
            it.javaClass.simpleName in setOf("TransportException", "UserAuthException") } -> RestoreFailure.NETWORK
        else -> RestoreFailure.OTHER
    }
}
