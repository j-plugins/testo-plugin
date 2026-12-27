package com.github.xepozz.testo.openide.config

import com.github.xepozz.testo.config.TestoConfigPathReferences
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import ru.openide.openphp.lang.psi.PhpStringReferenceContributor

/**
 * Hands out [TestoConfigPathReferences] from PHP for OpenIDE's string literals. Its PHP strings take references only
 * from this extension point; a platform reference contributor is never asked for them.
 */
class TestoConfigPathReferenceContributor : PhpStringReferenceContributor {
    override val id: String = "testo.configPath"

    // The first contributor with an answer wins, and this one answers only inside Testo's config classes.
    override val order: Int = 0

    override fun referencesFor(element: PsiElement): Array<PsiReference> = TestoConfigPathReferences.of(element)
}
