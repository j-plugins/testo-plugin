package com.github.xepozz.testo.config

import com.github.xepozz.testo.php.TestoPhp
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet

/**
 * Keeps files out of completion in an `exclude` path, as the issue's behaviour asks. The PHP plugin completes file
 * paths in any string literal on its own, with lookup elements of its own making, so a file is told by its name in
 * the folder under the typed prefix rather than by what the element carries.
 */
class TestoConfigPathCompletion : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val php = TestoPhp.getInstance()
        val path = generateSequence(parameters.position) { it.parent }.take(3).firstNotNullOfOrNull(php::configPathAt)
        if (path?.kind != TestoConfigPathKind.EXCLUDE) return

        val caret = parameters.offset - path.literal.textRange.startOffset - path.valueRange.startOffset
        val typed = path.value.substring(0, caret.coerceIn(0, path.value.length))
        val folder = TestoConfigPathReferences.folderOfPrefix(path, typed) ?: return
        val files = folder.children.filterNot { it.isDirectory }.mapTo(HashSet()) { it.name }

        result.runRemainingContributors(parameters) { completion ->
            if (completion.lookupElement.lookupString !in files) result.passResult(completion)
        }
        result.stopHere()
    }
}
