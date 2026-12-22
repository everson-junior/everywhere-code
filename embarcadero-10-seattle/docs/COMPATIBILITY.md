# RAD Studio 10 Seattle (BDS 17.0)

Este pacote corresponde apenas à IDE Win32, inclusive para projetos que geram executáveis Win64. Não misture BPL, DCP ou DCU de versões diferentes.

Antes de aprovar uma distribuição:

1. Compile com o Delphi Seattle e execute ProtocolTests, RuntimeTests e WebView2SmokeTests.
2. Confirme o carregamento da BPL com o loader WebView2 x86 na mesma pasta.
3. Abra um projeto salvo, teste início automático ligado e desligado e verifique que a falta da CLI não inicia uma instalação automática.
4. Confira a seleção e o cancelamento de npm e PowerShell, depois valide a navegação, o acoplamento, a troca de projeto e o encerramento do painel dentro da IDE.

Os testes independentes de WebView2 não substituem a validação dentro da IDE.