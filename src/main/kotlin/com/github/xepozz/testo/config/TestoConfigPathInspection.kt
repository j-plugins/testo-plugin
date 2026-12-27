package com.github.xepozz.testo.config

import com.github.xepozz.testo.TestoBundle
import com.github.xepozz.testo.php.TestoPhp
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor

/**
 * A path of a Testo config's file system scope that does not exist: Testo stops on it before running anything, with
 * the message this inspection repeats.
 */
class TestoConfigPathInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
        object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val path = TestoPhp.getInstance().configPathAt(element) ?: return
                val resolved = TestoConfigPathReferences.resolvedPath(path) ?: return
                if (TestoConfigPathReferences.fileOf(path, resolved) != null) return
                holder.registerProblem(
                    path.literal,
                    path.valueRange,
                    TestoBundle.message("inspection.config.path.not.found", resolved),
                )
            }
        }
}
