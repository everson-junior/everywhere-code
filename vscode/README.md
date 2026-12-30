<div align="center">

<img src="./media/everdock-banner.jpg" alt="Everywhere - Conectando suas IDEs ao EveryWhere" width="100%" />

# Connect EveryWhere for Visual Studio Code

[English](#-english) • [Português](#-português)

</div>

---

## 🇺🇸 English

Run the official **Connect EveryWhere** autonomous AI agent everywhere directly inside Visual Studio Code.

**Everywhere** embeds and manages the authentic Connect EveryWhere agent engine (`ewh` / `dsh`) bound to your current workspace, providing the full web interface, autonomous tool pipeline, file inspection/editing, and session history directly within your IDE.

### Features

#### 1. Embedded Connect EveryWhere Webview
- **Sidebar Panel (Activity Bar)**: Open the Connect EveryWhere interface at any time from the Activity Bar icon.
- **Full Editor Tab (`Connect EveryWhere: Open in Editor Tab`)**: Maximize your workspace by running the full Harness UI inside an editor tab.
- **Autonomous Agent Tools**: Full access to all Harness capabilities:
  - File reading, searching (ripgrep/glob), and editing.
  - Subprocess and terminal execution.
  - Session history, branching, and multi-turn planning.
  - Model switching and reasoning tokens.

#### 2. Lifecycle & Workspace Process Management
- **Automatic Workspace Binding**: Harness starts with your open VS Code workspace folder as its working directory.
- **Status Bar Integration**:
  - `$(hubot) Connect EveryWhere: Active` — Shows current status and active port.
  - Quick access to start, stop, restart, or view logs.
- **Dedicated Output Channel**:
  - Live stdout/stderr logs from the Harness process available under the `Connect EveryWhere` output channel.

#### 3. Flexible Launch Modes
- Detects an installed `ewh` or `dsh` command from your system `PATH` or the extension's private storage.
- Configurable custom command/path (e.g. `ewh`, `dsh`, `pnpm dsh`).
- Configurable port and startup flags.

### Configuration

Open VS Code Settings (`Ctrl+,` or `Cmd+,`) and search for **EveryWhere**:

| Setting | Type | Default | Description |
|---|---|---|---|
| `everywhere.dshPath` | `string` | `""` | Custom command or path to harness executable (e.g. `ewh`, `dsh`, `pnpm dsh`). Auto-detects if empty. |
| `everywhere.projectPath` | `string` | `""` | Working directory for Connect EveryWhere. |
| `everywhere.port` | `number` | `0` | Port for the Harness Web server (0 assigns a random available port). |
| `everywhere.profile` | `string` | `"web"` | Profile to boot (e.g. `web`). |
| `everywhere.autoStart` | `boolean` | `true` | Automatically boot the Harness runtime when the view is opened. |
| `everywhere.apiKey` | `string` | `""` | EveryWhere API key. Reads `EVERYWHERE_API_KEY` or `DEEPSEEK_API_KEY` from environment or `.env` if blank. |
| `everywhere.baseUrl` | `string` | `https://api.deepseek.com` | EveryWhere API endpoint base URL. |

### Build & Install

```sh
# 1. Build extension bundle
node scripts/build.mjs

# 2. Package into .vsix
node scripts/package.mjs

# 3. Install into VS Code
code --install-extension everywhere-1.2.6.vsix
```

---

## 🇧🇷 Português

Execute o agente autônomo oficial **Connect EveryWhere** em qualquer lugar diretamente no Visual Studio Code.

O **Everywhere** incorpora e gerencia o motor autêntico do Connect EveryWhere (`ewh` / `dsh`) vinculado ao seu workspace atual, fornecendo interface web completa, pipeline de ferramentas autônomas, inspeção e edição de arquivos e histórico contínuo de sessões diretamente na sua IDE.

### Funcionalidades

#### 1. Webview Embutido do Connect EveryWhere
- **Painel na Barra Lateral (Activity Bar)**: Abra a interface do Connect EveryWhere a qualquer momento clicando no ícone da Activity Bar.
- **Aba Dedicada no Editor (`Connect EveryWhere: Open in Editor Tab`)**: Maximize sua área de trabalho executando a interface completa do Harness em uma aba do editor.
- **Ferramentas do Agente Autônomo**: Acesso irrestrito a todos os recursos do Harness:
  - Leitura, busca (ripgrep/glob) e edição de arquivos em tempo real.
  - Execução de comandos no terminal e subprocessos.
  - Histórico de sessões, ramificações e planejamento multi-turn.
  - Alternância de modelos e tokens de raciocínio.

#### 2. Gerenciamento do Ciclo de Vida e Workspace
- **Vínculo Automático com o Workspace**: O Harness inicia automaticamente com a pasta aberta no VS Code como diretório raiz de trabalho.
- **Integração com a Barra de Status**:
  - `$(hubot) Connect EveryWhere: Active` — Exibe o status atual e a porta em uso.
  - Acesso rápido para iniciar, parar, reiniciar ou exibir logs.
- **Canal de Saída Dedicado**:
  - Logs em tempo real de stdout/stderr disponíveis no canal de saída `Connect EveryWhere`.

#### 3. Modos Flexíveis de Inicialização
- Detecta automaticamente o comando `ewh` ou `dsh` instalado no `PATH` do sistema ou no armazenamento privado da extensão.
- Permite configurar comando/caminho personalizado (ex: `ewh`, `dsh`, `pnpm dsh`).
- Permite personalizar porta e parâmetros de inicialização.

#### 4. Pasta do VS Code como Workspace do DSH
- A extensão informa à página do DSH qual pasta está aberta: a configuração `everywhere.projectPath` ou, se vazia, a primeira pasta do workspace.
- A pasta vai no parâmetro `dsh-ide-folder` da URL da página embutida. Quando as pastas do workspace ou `everywhere.projectPath` mudam, a extensão envia a nova pasta à página sem recarregar (`{ type: 'dsh-ide/folder', path }`) e também responde ao aviso `dsh-ide/ready` da página.
- O plugin `@local/dsh-ide-sync`, instalado no perfil do DSH, registra essa pasta como Workspace e abre a conversa mais recente dela.

#### 5. Live Coding
- Quando um arquivo do projeto muda no disco fora do editor (o agente do DSH, scripts, git), o VS Code abre o arquivo sem tirar o foco e revela o texto alterado com uma animação de digitação. Linhas removidas aparecem como `− N linhas removidas`.
- O buffer não é alterado: a animação usa só decorações. Arquivos com alterações não salvas não são tocados, e editar ou fechar o arquivo cancela a animação.
- Antes era a extensão separada "Live Coding Reveal"; desinstale-a para não registrar os mesmos comandos duas vezes. As configurações `liveCoding.*` continuam valendo.
- Comandos: `Live Coding: Ligar/Desligar`, `Live Coding: Pular animação atual`, `Live Coding: Recarregar estado dos arquivos`, `Live Coding: Conectar ao DeepSeek Harness` e `Live Coding: Sincronizar pastas com o DeepSeek Harness`. O item `Live Coding` na barra de status liga e desliga.
- Com o DSH iniciado pelo Connect EveryWhere, o Live Coding usa o mesmo endereço e token, sem pedir o link.
- Principais configurações: `liveCoding.enabled`, `liveCoding.charsPerSecond` (600), `liveCoding.maxDurationPerFileMs` (5000), `liveCoding.highlightDurationMs` (3000), `liveCoding.followCursor`, `liveCoding.preserveFocus`, `liveCoding.animateNewFiles`, `liveCoding.maxFileSizeKB` (512) e `liveCoding.exclude`.

### Configurações

Abra as Configurações do VS Code (`Ctrl+,` ou `Cmd+,`) e pesquise por **EveryWhere**:

| Configuração | Tipo | Padrão | Descrição |
|---|---|---|---|
| `everywhere.dshPath` | `string` | `""` | Comando ou caminho customizado para o executável (ex: `ewh`, `dsh`, `pnpm dsh`). Auto-detecta se vazio. |
| `everywhere.projectPath` | `string` | `""` | Diretório de trabalho para o Connect EveryWhere; também é a pasta enviada ao DSH como Workspace. |
| `everywhere.port` | `number` | `0` | Porta do servidor web do Harness (0 atribui uma porta livre aleatória). |
| `everywhere.profile` | `string` | `"web"` | Perfil a ser iniciado (ex: `web`). |
| `everywhere.autoStart` | `boolean` | `true` | Inicializar automaticamente o runtime ao abrir a visualização. |
| `everywhere.apiKey` | `string` | `""` | Chave de API EveryWhere (também lê `EVERYWHERE_API_KEY` ou `DEEPSEEK_API_KEY` do ambiente ou `.env`). |
| `everywhere.baseUrl` | `string` | `https://api.deepseek.com` | URL base do endpoint da API EveryWhere. |

### Compilação e Instalação

```sh
# 1. Compilar o bundle da extensão
node scripts/build.mjs

# 2. Empacotar no formato .vsix
node scripts/package.mjs

# 3. Instalar no VS Code
code --install-extension everywhere-1.2.6.vsix
```
