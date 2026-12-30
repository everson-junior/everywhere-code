package com.deepseek.everywhere.livecoding;

import java.util.Map;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.ui.commands.IElementUpdater;
import org.eclipse.ui.menus.UIElement;

/** Handlers dos comandos do Live Coding (menu Everywhere e barra de status). */
public final class LiveCodingHandlers {

    private LiveCodingHandlers() {}

    private static LiveCodingService service() {
        LiveCodingService service = LiveCodingService.getInstance();
        service.start(); // caso o startup antecipado esteja desativado nas preferências
        return service;
    }

    /** Ligar/Desligar Live Coding (item de menu com marca de seleção). */
    public static class Toggle extends AbstractHandler implements IElementUpdater {
        @Override
        public Object execute(ExecutionEvent event) {
            service().toggle();
            return null;
        }

        @Override
        public void updateElement(UIElement element, @SuppressWarnings("rawtypes") Map parameters) {
            element.setChecked(LiveCodingService.getInstance().isEnabled());
        }
    }

    /** Item da barra de status: mostra o estado e liga/desliga ao clicar. */
    public static class Status extends AbstractHandler implements IElementUpdater {
        @Override
        public Object execute(ExecutionEvent event) {
            service().toggle();
            return null;
        }

        @Override
        public void updateElement(UIElement element, @SuppressWarnings("rawtypes") Map parameters) {
            LiveCodingService service = LiveCodingService.getInstance();
            element.setText(service.statusText());
            element.setTooltip(service.statusTooltip());
        }
    }

    /** Pular animação: revela tudo de uma vez. */
    public static class Skip extends AbstractHandler {
        @Override
        public Object execute(ExecutionEvent event) {
            service().skip();
            return null;
        }
    }

    /** Recarregar estado: relê a base de comparação do disco. */
    public static class RebuildCache extends AbstractHandler {
        @Override
        public Object execute(ExecutionEvent event) {
            service().rebuildCacheCommand();
            return null;
        }
    }
}