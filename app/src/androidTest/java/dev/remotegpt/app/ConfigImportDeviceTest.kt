package dev.remotegpt.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.remotegpt.app.data.OpenSshConfig
import dev.remotegpt.app.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ConfigImportDeviceTest {
    @get:Rule val compose = createComposeRule()
    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @Test fun documentReaderRejectsPublicKeysAndNormalizesWindowsNewlines() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File.createTempFile("test-config-import", ".fixture", app.cacheDir)
        try {
            val uri = android.net.Uri.fromFile(file)
            file.writeText("ssh-ed25519 synthetic-public-value")
            assertThrows(IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking { readPrivateKeyDocument(app, uri) }
            }
            val kind = "OPENSSH PRIVATE KEY"
            val content = "-----BEGIN $kind-----\nsynthetic test data\n-----END $kind-----\n"
            file.writeText(content.replace("\n", "\r\n"))
            val result = kotlinx.coroutines.runBlocking { readPrivateKeyDocument(app, uri) }
            assertTrue(content == result)
        } finally { file.delete() }
    }

    @Test fun chooseAliasesAndReviewOneSharedIdentityWithoutReadingLocalFiles() {
        val config = OpenSshConfig.parse("""
            Host primary
              HostName first.example
            Host secondary
              HostName second.example
              ProxyJump primary
            Host *
              User demo
              IdentityFile ~/.ssh/demo-key
        """.trimIndent())
        var result = emptySet<String>()
        compose.setContent { WorkbenchTheme {
            SshConfigDialog(config, {}) { names, keys, _ ->
                assertTrue(keys.isEmpty())
                result = names
            }
        } }
        compose.onNodeWithText(label(R.string.ssh_config_next)).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.chat_select_all)).performClick()
        compose.onNodeWithText(label(R.string.ssh_config_next)).performClick()
        compose.onNodeWithText(label(R.string.ssh_link_folder)).assertIsEnabled()
        compose.onAllNodesWithText("~/.ssh/demo-key").assertCountEquals(1)
        compose.onNodeWithText(label(R.string.ssh_config_save)).performClick()
        compose.runOnIdle { assertEquals(setOf("primary", "secondary"), result) }
    }
}
