package dev.remotegpt.client

import java.net.SocketException
import kotlin.test.*

class SshFailureTest {
    @Test fun resetBeforeHostKeyIsNotARejectedFingerprint() {
        val wrapped = Exception(SocketException("Connection reset"))
        assertTrue(isConnectionReset(wrapped))
        assertFalse(isConnectionReset(SocketException("Socket closed")))
        assertEquals("ssh_handshake_reset", connectionDiagnostic(SshHandshakeReset(wrapped)))
        assertEquals("host_key_rejected", connectionDiagnostic(Exception(HostKeyRejected())))
    }
}
