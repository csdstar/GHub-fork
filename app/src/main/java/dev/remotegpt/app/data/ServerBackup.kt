package dev.remotegpt.app.data

import dev.remotegpt.client.AuthKind
import dev.remotegpt.client.Credential
import dev.remotegpt.client.HostProfile
import dev.remotegpt.client.SshEndpoint
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A plan never reuses local IDs supplied by a file. Credentials are staged before the Room commit. */
internal class RestorePlan(
    val hosts: List<HostProfile>, val secrets: Map<String, Credential>,
    val retiredIds: Set<String>, val replacements: Set<String>, val skipped: Int,
)

// Keep credentials out of HostProfile, Room, Intent extras and saved state.
@Serializable private class PortableSecret(val key: String, val password: String, val passphrase: String) {
    fun forEndpoint(endpoint: SshEndpoint) = when (endpoint.auth) {
        AuthKind.PASSWORD -> Credential(password = password)
        AuthKind.PRIVATE_KEY -> Credential(privateKey = key, passphrase = passphrase)
        AuthKind.INTERACTIVE -> Credential()
    }
}

@Serializable private class Payload(val settings: String, val credentials: List<List<PortableSecret>>)

internal class ServerBackup private constructor(
    private val profiles: List<HostProfile>, private val credentials: List<List<PortableSecret>>?,
) {
    private fun HostProfile.route() = (jumps + endpoint).map { it.copy(credentialId = "") }
    private fun HostProfile.identity() = name to route()
    private fun HostProfile.settings() = copy(id = "", jumps = route().dropLast(1), endpoint = endpoint.copy(credentialId = ""))

    fun plan(existing: List<HostProfile>, overwrite: Boolean): RestorePlan {
        val known = existing.mapTo(mutableSetOf()) { it.settings() }
        val byRoute = existing.groupBy { it.identity() }
        val seen = mutableSetOf<HostProfile>()
        val replacements = mutableSetOf<String>()
        val writes = mutableMapOf<String, Credential>()
        val hosts = mutableListOf<HostProfile>()
        profiles.forEachIndexed { index, incoming ->
            val settings = incoming.settings()
            if (!seen.add(settings)) return@forEachIndexed
            if (!overwrite && settings in known) return@forEachIndexed
            val matches = byRoute[incoming.identity()].orEmpty()
            val old = if (overwrite) {
                val exact = matches.filter { it.settings() == settings }
                val candidates = exact.ifEmpty { matches }
                require(candidates.size <= 1) { "Ambiguous existing route" }
                candidates.singleOrNull()
            } else null
            if (old != null) require(replacements.add(old.id)) { "Ambiguous incoming route" }
            val prior = old?.let { it.jumps + it.endpoint }
            val endpoints = (incoming.jumps + incoming.endpoint).mapIndexed { i, endpoint ->
                val credential = credentials?.get(index)?.get(i)?.forEndpoint(endpoint)
                if (credential == null || credential == Credential()) prior?.get(i) ?: endpoint
                else endpoint.also { writes[it.credentialId] = credential }
            }
            hosts += incoming.copy(id = old?.id ?: incoming.id, endpoint = endpoints.last(), jumps = endpoints.dropLast(1))
        }
        fun ids(list: List<HostProfile>) = list.flatMap { it.jumps + it.endpoint }.mapTo(mutableSetOf()) { it.credentialId }
        val retired = ids(existing) - ids(existing.filterNot { it.id in replacements } + hosts)
        return RestorePlan(hosts, writes, retired, replacements, profiles.size - hosts.size)
    }

    companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        // V1 fixes the KDF, work factor and field lengths. No parameters are trusted from storage.
        private val magic = "GHUBSSH".encodeToByteArray()
        private val header = magic + 1.toByte()
        private const val SALT = 16
        private const val NONCE = 12
        private val random = SecureRandom()

        fun encrypted(file: ByteArray) = file.size >= magic.size && file.copyOfRange(0, magic.size).contentEquals(magic)

        private fun cipher(mode: Int, password: CharArray, salt: ByteArray, iv: ByteArray): Cipher {
            require(password.size in 10..512)
            val spec = PBEKeySpec(password, salt, 600_000, 256)
            val bytes = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
                finally { spec.clearPassword() }
            return try {
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(mode, SecretKeySpec(bytes, "AES"), GCMParameterSpec(128, iv))
                    updateAAD(header)
                }
            } finally { bytes.fill(0) }
        }

        fun encrypt(profiles: List<HostProfile>, password: CharArray, read: (String) -> Credential): ByteArray {
            val salt = ByteArray(SALT).also(random::nextBytes)
            val iv = ByteArray(NONCE).also(random::nextBytes)
            val payload = Payload(HostProfileBackup.encode(profiles).decodeToString(), profiles.map { host ->
                (host.jumps + host.endpoint).map { endpoint ->
                    val secret = if (endpoint.auth == AuthKind.INTERACTIVE) Credential() else read(endpoint.credentialId)
                    val key = endpoint.auth == AuthKind.PRIVATE_KEY
                    PortableSecret(if (key) secret.privateKey else "", if (key) "" else secret.password, if (key) secret.passphrase else "")
                }
            })
            val plain = Json.encodeToString(payload).encodeToByteArray()
            return try {
                require(plain.size + header.size + SALT + NONCE + 16 <= MAX_BYTES)
                header + salt + iv + cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(plain)
            } finally { plain.fill(0) }
        }

        fun decode(file: ByteArray, password: CharArray?): ServerBackup {
            require(file.size <= MAX_BYTES)
            if (!encrypted(file)) {
                require(password == null)
                return ServerBackup(HostProfileBackup.decode(file.inputStream()).allProfiles(), null)
            }
            val nonceStart = header.size + SALT
            val start = nonceStart + NONCE
            require(file.size >= start + 16 && file.copyOfRange(0, header.size).contentEquals(header))
            val plain = cipher(Cipher.DECRYPT_MODE, requireNotNull(password),
                file.copyOfRange(header.size, nonceStart), file.copyOfRange(nonceStart, start))
                .doFinal(file, start, file.size - start)
            try {
                val payload = Json.decodeFromString<Payload>(plain.decodeToString(throwOnInvalidSequence = true))
                val profiles = HostProfileBackup.decode(payload.settings.byteInputStream()).allProfiles()
                require(payload.credentials.size == profiles.size)
                profiles.forEachIndexed { i, profile -> require(payload.credentials[i].size == profile.jumps.size + 1) }
                return ServerBackup(profiles, payload.credentials)
            } finally { plain.fill(0) }
        }
    }
}
