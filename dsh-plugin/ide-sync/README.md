# @local/dsh-ide-sync (plugin do DSH)

Metade "lado DSH" da sincronização de pasta da IDE (contrato 2 em [`UNIFIED.md`](../../UNIFIED.md)).

As extensões Connect EveryWhere informam à página do DSH qual pasta a IDE tem aberta:

- parâmetro de URL `dsh-ide-folder=<caminho absoluto>` em toda navegação;
- mensagem `{ type: 'dsh-ide/folder', path }` (iframe do VS Code / WebView2 do Visual Studio);
- `window.__dshIdeSetFolder(path)` (JCEF do IntelliJ / SWT Browser do Eclipse).

Este plugin de cliente recebe a pasta, registra-a como Workspace do DSH e abre a conversa mais recente dela.

## Instalação

Copie esta pasta para o perfil do DSH (ou instale como bundle local) e habilite o plugin
`@local/dsh-ide-sync` em Configurações > Plugins. Requer DSH `^2.0.6`.
