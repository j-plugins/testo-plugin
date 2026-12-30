package com.github.xepozz.testo.config

import com.github.xepozz.testo.TestoBundle
import com.github.xepozz.testo.php.TestoPhp
import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.psi.PsiManager
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil

/** The project's switch for [TestoTestRootMarker], and the locations it has handled. */
object TestoTestRootSettings {
    private const val ENABLED_KEY = "testo.testRoots.markAutomatically"
    private const val HANDLED_KEY = "testo.testRoots.handled"

    fun isEnabled(project: Project): Boolean = PropertiesComponent.getInstance(project).getBoolean(ENABLED_KEY, true)

    fun setEnabled(project: Project, enabled: Boolean) =
        PropertiesComponent.getInstance(project).setValue(ENABLED_KEY, enabled, true)

    fun handled(project: Project): Set<String> =
        PropertiesComponent.getInstance(project).getList(HANDLED_KEY)?.toSet().orEmpty()

    fun setHandled(project: Project, handled: Set<String>) =
        PropertiesComponent.getInstance(project).setList(HANDLED_KEY, handled.sorted().ifEmpty { null })
}

/**
 * Marks the folders a suite's `location` names in `testo.php` as test source roots, as [planTestRoots] decides:
 * once the project is indexed, and again a moment after a `testo.php` changes. Each pass that marks something says
 * so in one notification, with Undo.
 */
@Service(Service.Level.PROJECT)
class TestoTestRootMarker(private val project: Project) : Disposable {
    private val alarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (events.any { it.path.substringAfterLast('/') == CONFIG_NAME }) schedule()
            }
        })
    }

    /** A pass, a moment from now: the alarm folds a burst of saves into one. */
    fun schedule() {
        // A test drives passes itself, through [collect] and [apply].
        if (ApplicationManager.getApplication().isUnitTestMode || !TestoTestRootSettings.isEnabled(project)) return
        alarm.cancelAllRequests()
        alarm.addRequest(::runPass, DELAY_MS)
    }

    private fun runPass() {
        ReadAction.nonBlocking<Pass> { collect() }
            .inSmartMode(project)
            .expireWith(this)
            .coalesceBy(this)
            .finishOnUiThread(ModalityState.nonModal()) { pass ->
                if (TestoTestRootSettings.isEnabled(project)) apply(pass)
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** A pass's decision and the folders it names. */
    class Pass(val plan: TestoTestRootPlan, val folders: Map<String, VirtualFile>)

    /** Reads every `testo.php` of the project's content and decides; needs a read action in smart mode. */
    fun collect(): Pass {
        val folders = mutableMapOf<String, VirtualFile?>()
        val php = TestoPhp.getInstance()
        val psiManager = PsiManager.getInstance(project)
        val index = ProjectFileIndex.getInstance(project)
        for (config in FilenameIndex.getVirtualFilesByName(CONFIG_NAME, GlobalSearchScope.projectScope(project))) {
            if (isOfAPackage(config, index)) continue
            val file = psiManager.findFile(config) ?: continue
            SyntaxTraverser.psiTraverser(file)
                .mapNotNull(php::configPathAt)
                .filter { it.testLocation && it.kind == TestoConfigPathKind.INCLUDE }
                .forEach { path ->
                    // A path the interpreter's mapping does not cover cannot be placed here: skipped.
                    val resolved = TestoConfigPathReferences.resolvedPath(path) ?: return@forEach
                    folders.getOrPut(resolved) { TestoConfigPathReferences.fileOf(path, resolved) }
                }
        }
        val plan = planTestRoots(folders.keys, TestoTestRootSettings.handled(project)) { rootStateOf(folders[it], index) }
        return Pass(plan, folders.mapNotNull { (path, file) -> file?.let { path to it } }.toMap())
    }

    /**
     * Whether [config] belongs to an installed package rather than to the project: in a library, or in the vendor
     * directory of a Composer project it sits in. A vendor directory left in content still holds other people's suites.
     */
    private fun isOfAPackage(config: VirtualFile, index: ProjectFileIndex): Boolean {
        if (index.isInLibrary(config)) return true
        val contentRoot = index.getContentRootForFile(config) ?: return false
        var directory = config.parent
        while (directory != null && VfsUtilCore.isAncestor(contentRoot, directory, false)) {
            val composer = directory.findChild(COMPOSER_JSON)
            if (composer != null) {
                val text = runCatching { VfsUtilCore.loadText(composer) }.getOrDefault("")
                if (isAtOrUnder(config.path, composerVendorDir(directory.path, text))) return true
            }
            directory = directory.parent
        }
        return false
    }

    /** Marks what [pass] decided, remembers what it handled, and tells the user; on the EDT. */
    fun apply(pass: Pass): List<VirtualFile> {
        val marked = pass.plan.toMark.filter { path -> pass.folders[path]?.let(::markAsTests) == true }
        TestoTestRootSettings.setHandled(project, pass.plan.handledAfter(marked))
        val folders = marked.mapNotNull { pass.folders[it] }
        if (folders.isNotEmpty()) notifyMarked(folders)
        return folders
    }

    private fun markAsTests(folder: VirtualFile): Boolean {
        val index = ProjectFileIndex.getInstance(project)
        // The roots may have changed while the pass was read.
        if (rootStateOf(folder, index) != TestoTestRootState.MARKABLE) return false
        val module = index.getModuleForFile(folder) ?: return false
        var marked = false
        ModuleRootModificationUtil.updateModel(module) { model ->
            val entry = model.contentEntries
                .filter { entry -> entry.file?.let { VfsUtilCore.isAncestor(it, folder, false) } == true }
                .maxByOrNull { it.url.length }
            if (entry != null) {
                entry.addSourceFolder(folder, true)
                marked = true
            }
        }
        return marked
    }

    /** Takes back exactly the test roots a pass added; they stay handled, so no pass marks them again. */
    fun unmark(folders: List<VirtualFile>) {
        val index = ProjectFileIndex.getInstance(project)
        for (folder in folders.filter { it.isValid }) {
            val module = index.getModuleForFile(folder) ?: continue
            ModuleRootModificationUtil.updateModel(module) { model ->
                for (entry in model.contentEntries) {
                    entry.sourceFolders
                        .filter { it.isTestSource && it.url == folder.url }
                        .forEach(entry::removeSourceFolder)
                }
            }
        }
    }

    private fun notifyMarked(marked: List<VirtualFile>) {
        val base = project.guessProjectDir()
        val list = marked.joinToString("<br>") { folder ->
            StringUtil.escapeXmlEntities(base?.let { VfsUtilCore.getRelativePath(folder, it) } ?: folder.presentableUrl)
        }
        NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
            .createNotification(
                TestoBundle.message("testRoots.notification.title"),
                TestoBundle.message("testRoots.notification.content", list),
                NotificationType.INFORMATION,
            )
            .addAction(NotificationAction.createSimpleExpiring(TestoBundle.message("testRoots.notification.undo")) {
                unmark(marked)
            })
            .addAction(NotificationAction.createSimpleExpiring(TestoBundle.message("testRoots.notification.disable")) {
                TestoTestRootSettings.setEnabled(project, false)
            })
            .notify(project)
    }

    override fun dispose() = Unit

    companion object {
        const val CONFIG_NAME = "testo.php"
        const val NOTIFICATION_GROUP = "Testo.TestRoots"
        private const val COMPOSER_JSON = "composer.json"
        private const val DELAY_MS = 1000

        fun getInstance(project: Project): TestoTestRootMarker = project.service()

        /** What the project's roots say about [folder]. */
        fun rootStateOf(folder: VirtualFile?, index: ProjectFileIndex): TestoTestRootState = when {
            folder == null || !folder.isValid || !folder.isDirectory -> TestoTestRootState.UNAVAILABLE
            // Excluded folders are not in content either.
            !index.isInContent(folder) -> TestoTestRootState.UNAVAILABLE
            index.isInTestSourceContent(folder) -> TestoTestRootState.TEST
            index.isInSourceContent(folder) -> TestoTestRootState.OTHER_ROOT
            else -> TestoTestRootState.MARKABLE
        }
    }
}

/** Starts the first pass once the project is open; [TestoTestRootMarker] waits for indexing itself. */
class TestoTestRootStartup : ProjectActivity {
    override suspend fun execute(project: Project) = TestoTestRootMarker.getInstance(project).schedule()
}

/** `Tools | Testo`: the project's switch for marking suite folders as test sources. */
class TestoMarkTestRootsAction : ToggleAction(TestoBundle.message("action.testo.markTestRoots.text")), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun isSelected(e: AnActionEvent): Boolean = e.project?.let(TestoTestRootSettings::isEnabled) ?: false

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabled = e.project != null
    }

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val project = e.project ?: return
        TestoTestRootSettings.setEnabled(project, state)
        if (state) TestoTestRootMarker.getInstance(project).schedule()
    }
}
