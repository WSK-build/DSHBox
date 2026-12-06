package com.dshbox.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NodeBaseRequirementsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun node26MissingAtomicOnOldBase() {
        val base = tmp.newFolder("base")
        assertEquals(
            listOf("libatomic.so.1"),
            NodeBaseRequirements.missingLibraries(base, "26.14.0"),
        )
    }

    @Test
    fun node26SatisfiedWhenAtomicExistsInUsrLib() {
        val base = tmp.newFolder("base")
        File(base, "usr/lib/aarch64-linux-gnu").mkdirs()
        File(base, "usr/lib/aarch64-linux-gnu/libatomic.so.1").writeText("")
        assertEquals(
            emptyList<String>(),
            NodeBaseRequirements.missingLibraries(base, "26.14.0"),
        )
    }

    @Test
    fun node26SatisfiedWhenAtomicExistsInLib() {
        val base = tmp.newFolder("base")
        File(base, "lib/aarch64-linux-gnu").mkdirs()
        File(base, "lib/aarch64-linux-gnu/libatomic.so.1").writeText("")
        assertEquals(
            emptyList<String>(),
            NodeBaseRequirements.missingLibraries(base, "26.14.0"),
        )
    }

    @Test
    fun node24DoesNotRequireAtomic() {
        val base = tmp.newFolder("base")
        assertEquals(
            emptyList<String>(),
            NodeBaseRequirements.missingLibraries(base, "24.23.0"),
        )
        assertEquals(
            emptyList<String>(),
            NodeBaseRequirements.missingLibraries(base, "24.19.0"),
        )
    }
}
