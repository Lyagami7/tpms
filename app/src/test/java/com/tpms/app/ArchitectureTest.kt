package com.tpms.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The domain layer stays pure Kotlin: no Android framework and no app layer above it, so its rules
 * run as plain JVM tests and the layers depend on it, never the other way round.
 */
class ArchitectureTest {

    @Test
    fun domain_importsNoAndroidAndNoOuterLayer() {
        val domainDir = File(sourceRoot(), "domain")
        val sources = domainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("no Kotlin sources found in $domainDir", sources.isNotEmpty())

        val violations = sources.flatMap { file ->
            file.readLines()
                .map { it.trim() }
                .filter { it.startsWith("import ") }
                .filter { line -> FORBIDDEN_IN_DOMAIN.any { line.removePrefix("import ").startsWith(it) } }
                .map { "${file.relativeTo(domainDir)}: $it" }
        }
        assertTrue(
            "domain/ must not import ${FORBIDDEN_IN_DOMAIN.joinToString()}:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    /** Gradle runs unit tests in the module directory; the IDE may use the project root instead. */
    private fun sourceRoot(): File {
        val candidates = listOf(File(SOURCE_PATH), File("app", SOURCE_PATH))
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError(
                "source root $SOURCE_PATH not found from working dir ${File(".").absoluteFile}; " +
                    "tried ${candidates.joinToString { it.absolutePath }}"
            )
    }

    private companion object {
        const val SOURCE_PATH = "src/main/java/com/tpms/app"
        val FORBIDDEN_IN_DOMAIN = listOf(
            "android.",
            "androidx.",
            "com.tpms.app.data",
            "com.tpms.app.service",
            "com.tpms.app.ui",
            "com.tpms.app.startup",
        )
    }
}
