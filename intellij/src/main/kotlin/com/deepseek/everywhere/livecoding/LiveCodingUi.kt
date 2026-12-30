package com.deepseek.everywhere.livecoding

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Consumer
import java.awt.Component
import java.awt.event.MouseEvent

/** Inicia o Live Coding quando o projeto abre. */
class LiveCodingStartupActivity : ProjectActivity, DumbAware {
    override suspend fun execute(project: Project) {
        LiveCodingService.getInstance(project).start()
    }
}

class LiveCodingToggleAction : AnAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
        e.presentation.text = if (LiveCodingService.settings.enabled) "Live Coding: Desligar" else "Live Coding: Ligar"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        LiveCodingService.getInstance(project).toggle()
    }
}

class LiveCodingSkipAction : AnAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isVisible = project != null
        e.presentation.isEnabled = project != null && LiveCodingService.getInstance(project).isAnimating
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        LiveCodingService.getInstance(project).skip()
    }
}

class LiveCodingRebuildCacheAction : AnAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        LiveCodingService.getInstance(project).rebuildCache()
    }
}

/** Item "Live Coding" na barra de status; clique liga/desliga. */
class LiveCodingStatusBarWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = ID
    override fun getDisplayName(): String = "Live Coding"
    override fun isAvailable(project: Project): Boolean = true
    override fun createWidget(project: Project): StatusBarWidget = LiveCodingStatusBarWidget(project)
    override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true

    companion object {
        const val ID = "ConnectEverywhere.LiveCoding"
    }
}

private class LiveCodingStatusBarWidget(private val project: Project) : StatusBarWidget, StatusBarWidget.TextPresentation {
    override fun ID(): String = LiveCodingStatusBarWidgetFactory.ID
    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this
    override fun install(statusBar: StatusBar) {}
    override fun dispose() {}

    override fun getText(): String {
        val service = if (project.isDisposed) null else LiveCodingService.getInstance(project)
        service?.statusText?.let { return "Live Coding $it" }
        return if (LiveCodingService.settings.enabled) "✦ Live Coding" else "⊘ Live Coding"
    }

    override fun getAlignment(): Float = Component.CENTER_ALIGNMENT

    override fun getTooltipText(): String =
        if (LiveCodingService.settings.enabled) {
            "Live Coding ativo: arquivos alterados fora do editor serão abertos e animados. Clique para desligar."
        } else {
            "Live Coding desligado. Clique para ligar."
        }

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer {
        if (!project.isDisposed) LiveCodingService.getInstance(project).toggle()
    }
}
