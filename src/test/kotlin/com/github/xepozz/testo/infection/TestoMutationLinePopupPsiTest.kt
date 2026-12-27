package com.github.xepozz.testo.infection

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files

/** The gutter's "Mutants on Line N" popup: what each mutant of the line offers. */
class TestoMutationLinePopupPsiTest : BasePlatformTestCase() {
    private val code = "<?php\n\nfunction f(\$a)\n{\n    return \$a > 1;\n}\n"
    private val original = "    return \$a > 1;\n}\n"

    fun testEachMutantOfABusyLineCarriesItsOwnActions() {
        val line = lineWith(
            mutant("m1", MutantStatus.ESCAPED, "Infection\\Mutator\\ConditionalBoundary\\GreaterThan", withCode = true),
            mutant("m2", MutantStatus.KILLED, "Infection\\Mutator\\Number\\DecrementInteger", withCode = false),
        )
        val run = line.run
        val (escaped, killed) = line.mutants

        val top = TestoMutationEditorMarks.linePopupGroup(project, run, listOf(killed, escaped)).childActionsOrStubs.toList()

        assertEquals(
            listOf("Escaped · ${escaped.mutator}", "Killed · ${killed.mutator}", "-", "Rerun These Mutants (2)"),
            top.map(::label),
        )
        assertEquals(
            listOf("Show in Mutations", "Rerun This Mutant", "Apply Mutation", "Ignore This Statement"),
            children(top[0]),
        )
        // Without its code a mutant cannot be written into the file, nor its statement told.
        assertEquals(listOf("Show in Mutations", "Rerun This Mutant"), children(top[1]))
    }

    fun testALoneMutantKeepsItsActionsBesideTheRerun() {
        val line = lineWith(mutant("m1", MutantStatus.ESCAPED, "Infection\\Mutator\\ConditionalBoundary\\GreaterThan", withCode = true))
        val run = line.run
        val escaped = line.mutants.single()

        val top = TestoMutationEditorMarks.linePopupGroup(project, run, listOf(escaped)).childActionsOrStubs.toList()

        assertEquals(
            listOf("Escaped · ${escaped.mutator}", "-", "Rerun These Mutants (1)", "Apply Mutation", "Ignore This Statement"),
            top.map(::label),
        )
        assertFalse(top[0] is ActionGroup)
    }

    private fun label(action: AnAction): String = if (action is Separator) "-" else action.templatePresentation.text

    private fun children(action: AnAction): List<String> {
        val group = action as DefaultActionGroup
        assertTrue(group.isPopup)
        return group.childActionsOrStubs.map(::label)
    }

    private class Spec(val id: String, val status: MutantStatus, val mutator: String, val withCode: Boolean)

    private fun mutant(id: String, status: MutantStatus, mutator: String, withCode: Boolean) = Spec(id, status, mutator, withCode)

    private class Line(val run: TestoMutationRun, val mutants: List<Mutant>)

    /** A run whose mutants all sit on line 5 of a file in the project. */
    private fun lineWith(vararg specs: Spec): Line {
        val dir = Files.createTempDirectory("testo-mutation")
        VfsRootAccess.allowRootAccess(testRootDisposable, dir.toString())
        val source = dir.resolve("A.php")
        Files.writeString(source, code)
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(source)!!
        PsiTestUtil.addContentRoot(module, virtual.parent)
        myFixture.configureFromExistingVirtualFile(virtual)

        val run = TestoMutationRun("t", dir, dir) { it }
        val file = MutatedFile("f1", "A.php", source.toString())
        val mutants = specs.map { spec ->
            Mutant(spec.id, file, spec.mutator, "h-${spec.id}", null, null).apply {
                status = spec.status
                finished = true
                firstLine = 5
                lines = 5..5
                if (spec.withCode) {
                    original = this@TestoMutationLinePopupPsiTest.original
                    mutated = this@TestoMutationLinePopupPsiTest.original.replace("\$a > 1", "\$a >= 1")
                }
            }
        }
        file.mutants += mutants
        run.files += file
        return Line(run, mutants)
    }
}
