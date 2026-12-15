package io.github.ioannes78.voica

import org.junit.Assert.*
import org.junit.Test

class CoreQaPolicyTest {
    @Test fun exactIdentityAndDefaultExportIsolation() {
        val id = CoreQaPolicy.PACKAGE
        assertTrue(CoreQaPolicy.isCoreQa(id))
        assertEquals("WENZHI-CoreQA", CoreQaPolicy.exportDirectory(id))
        for (other in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "$id.qa", "example.coreqa")) {
            assertFalse(CoreQaPolicy.isCoreQa(other))
            assertEquals("WENZHI", CoreQaPolicy.exportDirectory(other))
        }
    }

    @Test fun coreQaNeverEntersLegacyExperimentGates() {
        val id = CoreQaPolicy.PACKAGE
        assertFalse(stage17P0LocalLlmEntryVisible(id))
        assertFalse(stage17P1LocalLlmEntryVisible(id))
        assertFalse(Stage17P2LMockContract.allowPackage(id))
        assertFalse(Stage17P2M4BContract.allowPackage(id))
        assertFalse(Stage17P2M4BContract.isLabPackage(id))
        assertFalse(Stage17P2M4BContract.IPC_ADMISSION_ENABLED)
        assertFalse(Stage17P2M4BContract.FAULT_INJECTION_ENABLED)
        assertFalse(Stage17P2LMockContract.NATIVE_EXECUTION_ENABLED)
    }

    @Test fun manifestTamperFailsBeforeDecode() {
        for (text in listOf("", "{}", "not pinned", CoreQaPolicy.MANIFEST_SHA256)) {
            try {
                CoreQaPolicy.requirePinnedManifestText(text)
                fail("Unpinned content accepted")
            } catch (_: IllegalArgumentException) {
                // exact asset digest is mandatory
            }
        }
    }
}
