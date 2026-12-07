package cloud.trotter.log.strength.playtest

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeTestRule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class Selectors(private val nodes: ComposeTestRule, private val density: Float) {
    var lastMatches: JsonArray = JsonArray(emptyList())
        private set

    fun clear() {
        lastMatches = JsonArray(emptyList())
    }

    fun matcher(selector: Selector, typing: Boolean = false, deadline: StepDeadline? = null): SemanticsMatcher = SemanticsMatcher(selector.json.toString()) { node ->
        deadline?.checkTime()
        val texts = node.selectorTexts(typing)
        (selector.text("text")?.let { wanted -> texts.any { it.trim() == wanted.trim() } } ?: true) &&
            (selector.text("textContains")?.let { wanted -> texts.any { wanted in it } } ?: true) &&
            (selector.text("desc")?.let { it in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() } ?: true) &&
            (selector.text("tag")?.let { it == node.config.getOrNull(SemanticsProperties.TestTag) } ?: true) &&
            (selector.text("role")?.let { it == node.config.getOrNull(SemanticsProperties.Role)?.toString() } ?: true) &&
            (selector.flag("enabled")?.let { it != node.config.contains(SemanticsProperties.Disabled) } ?: true) &&
            (!(typing || selector.flag("editable") == true) || node.config.contains(SemanticsProperties.EditableText)) &&
            (selector.flag("inDialog")?.let { wanted ->
                wanted == generateSequence(node) { it.parent }.any { isDialog().matches(it) }
            } ?: true)
    }

    data class Target(val interaction: SemanticsNodeInteraction, val node: SemanticsNode)

    fun await(
        selector: Selector,
        deadline: StepDeadline,
        typing: Boolean = false,
        absent: Boolean = false,
        requireEnabled: Boolean = false,
        requireVisible: Boolean = false,
        search: (() -> Boolean)? = null,
        scope: SemanticsMatcher? = null,
    ): Target? {
        var lastFailure: PlaytestError? = PlaytestError(
            if (absent) "ambiguous" else "not-found",
            "No resolved selection for ${selector.json}",
        )
        return deadline.selecting({ lastFailure }) {
            awaitSelection(selector, deadline, typing, absent, requireEnabled, requireVisible, search, scope) {
                lastFailure = it
            }
        }
    }

    private fun awaitSelection(
        selector: Selector,
        deadline: StepDeadline,
        typing: Boolean,
        absent: Boolean,
        requireEnabled: Boolean,
        requireVisible: Boolean,
        search: (() -> Boolean)?,
        scope: SemanticsMatcher?,
        failed: (PlaytestError?) -> Unit,
    ): Target? {
        var hiddenFrames = 0
        while (true) {
            deadline.checkTime()
            val collectionMatcher = matcher(selector, typing, deadline).let { if (scope == null) it else it and scope }
            val collection = nodes.onAllNodes(collectionMatcher, useUnmergedTree = typing)
            val all = deadline.call {
                nodes.onAllNodes(SemanticsMatcher("all nodes") { true }, useUnmergedTree = typing)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false)
            }
            val match = matcher(selector, typing).let { if (scope == null) it else it and scope }
            val matches = all.filter { match.matches(it) }
            lastMatches = describe(matches)
            val index = selector.index ?: 0
            val present = index < matches.size
            val unique = present && (selector.index != null || matches.size == 1)
            val disabled = unique && requireEnabled && matches[index].config.contains(SemanticsProperties.Disabled)
            // A sheet or page sliding in has its node before its bounds reach the window; a node still
            // off-screen after the settle frames is genuinely off-screen and needs scrollTo.
            val hidden = unique && !disabled && requireVisible && !matches[index].visibleForTouch()
            hiddenFrames = if (hidden) hiddenFrames + 1 else 0
            if (absent && !present) return null
            if (!absent && unique && !disabled && !hidden) {
                return Target(collection[index], matches[index])
            }
            val failure = when {
                absent -> PlaytestError("ambiguous", "Expected no matches for ${selector.json}", buildJsonObject {
                    put("matches", lastMatches)
                })
                disabled -> PlaytestError("disabled", "Matching node is disabled", buildJsonObject {
                    put("matches", lastMatches)
                })
                hidden -> PlaytestError("not-visible", "Node has empty or off-screen bounds; use scrollTo first", buildJsonObject {
                    put("matches", lastMatches)
                })
                present -> PlaytestError("ambiguous", "${matches.size} matches for ${selector.json}; add index or narrow the selector", buildJsonObject {
                    put("matches", lastMatches)
                })
                else -> {
                    val nonEditable = typing && all.any { matcher(selector).matches(it) }
                    if (nonEditable) PlaytestError("not-editable", "Use type on a text field with EditableText semantics")
                    else PlaytestError("not-found", "No match at index $index for ${selector.json}", buildJsonObject {
                        put("candidates", candidates(selector, typing, all))
                    })
                }
            }
            failed(failure)
            if (hidden && hiddenFrames > SETTLE_FRAMES) throw failure
            if (!present && !absent && search?.invoke() == true) {
                failed(null)
                continue
            }
            if (!deadline.pause(nodes)) throw failure
        }
    }

    fun describe(matches: List<SemanticsNode>): JsonArray = JsonArray(matches.map { node ->
        val bounds = node.boundsInRoot
        buildJsonObject {
            put("text", node.selectorTexts(false).joinToString("\n"))
            put("role", node.config.getOrNull(SemanticsProperties.Role)?.toString())
            put("tag", node.config.getOrNull(SemanticsProperties.TestTag))
            put("disabled", node.config.contains(SemanticsProperties.Disabled))
            put("bounds", buildJsonObject {
                put("left", bounds.left / density)
                put("top", bounds.top / density)
                put("width", bounds.width / density)
                put("height", bounds.height / density)
            })
            put("ancestorText", generateSequence(node.parent) { it.parent }
                .map { it.selectorTexts(false).joinToString("\n") }.firstOrNull { it.isNotBlank() })
        }
    })

    private fun candidates(selector: Selector, typing: Boolean, all: List<SemanticsNode>): JsonArray {
        val words = (selector.text("text") ?: selector.text("textContains") ?: selector.text("desc")).orEmpty()
            .split(Regex("\\s+")).filter { it.isNotBlank() }
        return describe(all.filter { it.selectorTexts(typing).isNotEmpty() }.sortedByDescending { node ->
            words.count { word -> node.selectorTexts(typing).any { it.contains(word, ignoreCase = true) } }
        }.distinctBy { it.selectorTexts(typing) }.take(15))
    }
}

private fun SemanticsNode.ownTexts(): List<String> =
    config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
        listOfNotNull(config.getOrNull(SemanticsProperties.EditableText)?.text)

private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }

private fun SemanticsNode.selectorTexts(typing: Boolean): List<String> {
    if (!typing) return ownTexts()
    // OutlinedTextField can put its floating label beside the editable child.
    // Never borrow labels from a form containing several editable fields.
    val parentField = parent?.takeIf { parent ->
        parent.descendants().count { it.config.contains(SemanticsProperties.EditableText) } == 1
    }
    return (ownTexts() + descendants().flatMap { it.ownTexts() } +
        parent?.ownTexts().orEmpty() + parentField?.descendants().orEmpty().flatMap { it.ownTexts() }).distinct()
}

/** About a second of frames: longer than an M3 sheet or page transition. */
private const val SETTLE_FRAMES = 60
