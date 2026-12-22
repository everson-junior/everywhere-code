# EveryWhere para RAD Studio 10 Seattle

Projeto independente para BDS 17.0, Delphi 30.0, IDE Win32. Abra `EverywhereRAD.dproj` no Seattle. A unidade `Everywhere.WebView2.Seattle` usa o WebView2 Loader x86 sem depender de `vcledge`. Nunca use a BPL do Florence nesta IDE.

## Build e pacote

Na raiz do projeto Seattle, use Delphi licenciado, Microsoft Edge WebView2 Runtime Evergreen e o pacote NuGet Microsoft.Web.WebView2 no perfil do desenvolvedor. O build procura o loader em `%USERPROFILE%\.nuget\packages\microsoft.web.webview2`.

```powershell
.\scripts\build.ps1 -Bds 'C:\Program Files (x86)\Embarcadero\Studio\17.0' -Platform Win32 -RunTests -RunWebView2SmokeTests
.\scripts\package-extension.ps1
```

O ZIP fica em `build/artifacts/everywhere-embarcadero-10-seattle-win32.zip`. Com a IDE fechada, extraia o ZIP e execute `install.ps1` conforme a política local. Para instalar manualmente, mantenha `EverywhereRAD.bpl` e `WebView2Loader.dll` juntos em uma pasta exclusiva do Seattle e adicione a BPL em **Component > Install Packages**.

## Uso

Abra um projeto salvo e o painel EveryWhere. O início automático vem ativado e tenta usar `dsh` ou uma instalação gerenciada existente. Se ambos estiverem ausentes, **Instalar** oferece npm ou um `.ps1` da pasta do usuário. O botão **Iniciar** manual preserva o comportamento do Seattle: pode instalar via npm quando necessário. O modo Debug exige um checkout separado do Harness com `apps/cli/src/bin.ts`.

Consulte [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) antes de distribuir.