package dev.remotegpt.app.data

import dev.remotegpt.client.*
import org.junit.Assert.*
import org.junit.Test

class OpenSshConfigTest {
    @Test fun onlyDirectUnambiguousPrivateKeyNamesCanBeLinked() {
        assertEquals("example_identity", identityFileName("~/.ssh/example_identity"))
        assertEquals("test key", identityFileName("""~\.ssh\test key"""))
        for (path in listOf("/tmp/key", "../key", "~/.ssh/", "~/.ssh/../key", "~/.ssh/sub/key",
            "~/.ssh/config.example", "~/.ssh/id.pub", "~/.ssh/known_hosts", "~/.ssh/%r", "~/.ssh/authorized_keys")) {
            assertNull(path, identityFileName(path))
        }
    }

    @Test fun aliasesAndDefaultsUseOpenSshFirstMatchAndNeverLoadLocalPaths() {
        val config = OpenSshConfig.parse("""
            Host train demo # this is a comment
              HostName=compute.example
              User gpu
              Port 2223
              IdentityFile "~/.ssh/example identity#1"
              IdentitiesOnly yes
            Host * !demo
              User fallback
              Port 2022
            Host pass
              HostName private
              PreferredAuthentications password
        """.trimIndent())
        assertEquals(listOf("train", "demo", "pass"), config.entries.map { it.profile.name })
        val first = config.entries.first()
        assertEquals("gpu", first.profile.endpoint.username)
        assertEquals("compute.example", first.profile.endpoint.host)
        assertEquals(2223, first.profile.endpoint.port)
        assertEquals("~/.ssh/example identity#1", first.keys.values.single())
        assertEquals(AuthKind.PRIVATE_KEY, first.profile.endpoint.auth)
        assertEquals(2022, config.entries.last().profile.endpoint.port)
        assertEquals(AuthKind.PASSWORD, config.entries.last().profile.endpoint.auth)
        val plain = HostProfileBackup.encode(config.entries.map { it.profile }).decodeToString()
        assertFalse(plain.contains("server key"))
    }

    @Test fun jumpAliasesAndExplicitOverridesPreserveRouteAndShareOnlyExplicitlyMappedKeys() {
        val config = OpenSshConfig.parse("""
            Host train
                HostName training.example
                ProxyJump alice@gateway:10022,bob@[2001:db8::1]:2222
            Host gateway
                HostName jump.example
                Port 9922
            Host *
                User me
                IdentityFile ~/.ssh/key
        """.trimIndent())
        val train = config.entries.first()
        val jumps = train.profile.jumps
        assertEquals(listOf("jump.example", "2001:db8::1"), jumps.map { it.host })
        assertEquals(listOf("alice", "bob"), jumps.map { it.username })
        assertEquals(listOf(10022, 2222), jumps.map { it.port })
        assertEquals(3, train.keys.size)
        val mapped = mapOf("~/.ssh/key" to Credential(privateKey = "synthetic-test-value"))
        val plan = config.plan(setOf("train"), mapped, emptyList(), "")
        assertEquals(3, plan.secrets.size)
        assertTrue(config.plan(setOf("train"), emptyMap(), emptyList(), "").secrets.isEmpty())
        assertTrue(config.plan(setOf("train"), mapped, listOf(train.profile.copy(defaultCwd = "/custom")), "").hosts.isEmpty())
    }

    @Test fun unsupportedCommandsAndCyclesCannotBecomeDirectConnections() {
        val config = OpenSshConfig.parse("""
            Include other.conf
            Host unsafe
                ProxyCommand command %h
            Host a
                ProxyJump b
            Host b
                ProxyJump a
            Host invalid
                Port 65536
            Host safe
                User alice
                HostName %h.example.org
                RemoteCommand command
            Match exec "never-run"
                User ignored
        """.trimIndent())
        assertEquals("safe.example.org", config.entries.single().profile.endpoint.host)
        assertEquals("alice", config.entries.single().profile.endpoint.username)
        assertEquals(4, config.skipped)
        assertTrue(config.partial)
    }

    @Test fun usernameFallbackAndMultipleIdentityFilesRequireReview() {
        val config = OpenSshConfig.parse("""
            Host prod
                IdentityFile ~/.ssh/one
                IdentityFile ~/.ssh/two
                ProxyJump gateway
            Host gateway
                User hop
                IdentityFile none
        """.trimIndent())
        assertTrue(config.partial)
        val plan = config.plan(setOf("prod"), emptyMap(), emptyList(), "gpu")
        val profile = plan.hosts.single()
        assertEquals("gpu", profile.endpoint.username)
        assertEquals("hop", profile.jumps.single().username)
        assertEquals("~/.ssh/one", config.entries.first().keys.values.single())
    }

    @Test fun invalidFilesDoNotProduceAliases() {
        assertThrows(IllegalArgumentException::class.java) { OpenSshConfig.parse("Host test\nPort 0") }
        assertThrows(IllegalArgumentException::class.java) { OpenSshConfig.parse("Host *\nUser x") }
        assertThrows(IllegalArgumentException::class.java) { OpenSshConfig.parse("Host test\u0000") }
    }
}
