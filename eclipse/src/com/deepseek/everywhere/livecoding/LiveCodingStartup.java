package com.deepseek.everywhere.livecoding;

import org.eclipse.ui.IStartup;
import org.eclipse.ui.PlatformUI;

/** Inicia o Live Coding junto com o workbench (extensão org.eclipse.ui.startup). */
public class LiveCodingStartup implements IStartup {
    @Override
    public void earlyStartup() {
        PlatformUI.getWorkbench().getDisplay().asyncExec(() -> LiveCodingService.getInstance().start());
    }
}