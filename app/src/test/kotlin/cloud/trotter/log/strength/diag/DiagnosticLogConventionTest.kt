package cloud.trotter.log.strength.diag

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class DiagnosticLogConventionTest {
    @Test fun `warnings and errors go through DiagLog`() {
        val repository = sequenceOf(File(System.getProperty("user.dir")), File(System.getProperty("user.dir")).parentFile)
            .first { File(it, "app/src/main").isDirectory }
        val call = Regex("""\bLog\s*\.\s*[we]\s*\(""")
        val diagPackage = Regex("""(?m)^package\s+[\w.]+\.diag(?:[.\s;]|$)""")
        val violations = listOf("app", "data", "transfer").flatMap { module ->
            val source = File(repository, "$module/src/main")
            assertTrue(source.isDirectory, "Missing $source")
            source.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.flatMap { file ->
                val text = file.readText()
                if (diagPackage.containsMatchIn(text)) emptySequence()
                else call.findAll(text).map { match ->
                    val line = text.take(match.range.first).count { it == '\n' } + 1
                    "${file.relativeTo(repository)}:$line"
                }
            }.toList()
        }
        assertTrue(violations.isEmpty(), "Use DiagLog.error:\n${violations.joinToString("\n")}")
    }
}
