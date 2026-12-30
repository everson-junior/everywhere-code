package com.deepseek.everywhere.service;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * Acompanha a pasta que {@link DshManager#resolveWorkspaceDirectory()} escolhe (projeto selecionado,
 * projeto do editor ativo, primeiro projeto aberto ou raiz do workspace) e avisa quando ela muda.
 * Usado pela view (contrato 2) e pelo Live Coding (contrato 3). Todos os métodos rodam na thread de UI.
 */
public final class WorkspaceFolderTracker {

    private static final WorkspaceFolderTracker INSTANCE = new WorkspaceFolderTracker();
    private static final int RECOMPUTE_DELAY_MS = 200;

    /** Último projeto vindo de uma seleção ou editor ativo; evita trocar de pasta ao focar a view do DSH. */
    private static volatile IProject lastProject;

    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private boolean installed;
    private boolean scheduled;
    private String current;

    private final ISelectionListener selectionListener = (IWorkbenchPart part, ISelection selection) -> {
        if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
            IResource resource = Adapters.adapt(structured.getFirstElement(), IResource.class);
            if (resource != null && resource.getProject() != null) remember(resource.getProject());
        }
    };

    private final IPartListener2 partListener = new IPartListener2() {
        @Override
        public void partActivated(IWorkbenchPartReference ref) {
            if (ref.getPart(false) instanceof IEditorPart editor) {
                IResource resource = Adapters.adapt(editor.getEditorInput(), IResource.class);
                if (resource != null && resource.getProject() != null) remember(resource.getProject());
            }
        }
    };

    private final IWindowListener windowListener = new IWindowListener() {
        @Override public void windowOpened(IWorkbenchWindow window) { hook(window); }
        @Override public void windowActivated(IWorkbenchWindow window) { schedule(); }
        @Override public void windowDeactivated(IWorkbenchWindow window) {}
        @Override public void windowClosed(IWorkbenchWindow window) {}
    };

    private final IResourceChangeListener resourceListener = (IResourceChangeEvent event) -> {
        IResourceDelta delta = event.getDelta();
        if (delta == null) return;
        for (IResourceDelta child : delta.getAffectedChildren()) {
            int kind = child.getKind();
            int flags = child.getFlags();
            if (kind == IResourceDelta.ADDED || kind == IResourceDelta.REMOVED
                    || (flags & (IResourceDelta.OPEN | IResourceDelta.MOVED_FROM | IResourceDelta.MOVED_TO
                            | IResourceDelta.DESCRIPTION)) != 0) {
                Display display = PlatformUI.getWorkbench().getDisplay();
                if (!display.isDisposed()) display.asyncExec(this::schedule);
                return;
            }
        }
    };

    private WorkspaceFolderTracker() {}

    public static WorkspaceFolderTracker getInstance() {
        return INSTANCE;
    }

    /** Projeto lembrado da última seleção/editor, se ainda estiver aberto. */
    public static IProject getLastProject() {
        IProject p = lastProject;
        return p != null && p.isAccessible() && p.getLocation() != null ? p : null;
    }

    /** Instala os listeners do workbench (idempotente). Thread de UI. */
    public void install() {
        if (installed || !PlatformUI.isWorkbenchRunning()) return;
        installed = true;
        IWorkbench workbench = PlatformUI.getWorkbench();
        workbench.addWindowListener(windowListener);
        for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) hook(window);
        ResourcesPlugin.getWorkspace().addResourceChangeListener(resourceListener, IResourceChangeEvent.POST_CHANGE);
        current = DshManager.getInstance().resolveWorkspaceDirectory();
    }

    public void uninstall() {
        if (!installed) return;
        installed = false;
        try {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(resourceListener);
            if (PlatformUI.isWorkbenchRunning()) {
                IWorkbench workbench = PlatformUI.getWorkbench();
                workbench.removeWindowListener(windowListener);
                for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                    window.getSelectionService().removePostSelectionListener(selectionListener);
                    window.getPartService().removePartListener(partListener);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** Pasta atual. Thread de UI. */
    public String getCurrentFolder() {
        if (current == null) current = DshManager.getInstance().resolveWorkspaceDirectory();
        return current;
    }

    public void addListener(Consumer<String> listener) {
        listeners.add(listener);
    }

    public void removeListener(Consumer<String> listener) {
        listeners.remove(listener);
    }

    private void hook(IWorkbenchWindow window) {
        window.getSelectionService().addPostSelectionListener(selectionListener);
        window.getPartService().addPartListener(partListener);
    }

    private void remember(IProject project) {
        if (!project.equals(lastProject)) {
            lastProject = project;
        }
        schedule();
    }

    private void schedule() {
        if (scheduled) return;
        Display display = Display.getCurrent();
        if (display == null) return;
        scheduled = true;
        display.timerExec(RECOMPUTE_DELAY_MS, () -> {
            scheduled = false;
            recompute();
        });
    }

    private void recompute() {
        String folder = DshManager.getInstance().resolveWorkspaceDirectory();
        if (Objects.equals(folder, current)) return;
        current = folder;
        for (Consumer<String> l : listeners) {
            try {
                l.accept(folder);
            } catch (Exception ignored) {
            }
        }
    }
}
