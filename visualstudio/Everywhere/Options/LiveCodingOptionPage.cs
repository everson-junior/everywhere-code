using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Linq;
using System.Runtime.InteropServices;
using Microsoft.VisualStudio.Shell;

namespace Everywhere.Options
{
    /// <summary>Ferramentas > Opções > Everywhere > Live Coding. Mesmos nomes e padrões da extensão do VS Code.</summary>
    [Guid("5d0b6c3e-8f4a-4b39-9d55-2c1e7a6f0b41")]
    [ComVisible(true)]
    public class LiveCodingOptionPage : DialogPage
    {
        public const string DefaultExclude =
            "node_modules, .git, dist, out, build, .next, .nuxt, coverage, target, bin, obj, .venv, venv, __pycache__, .vscode-test, .gradle, .idea, .vs, .metadata";

        [Category("Live Coding")]
        [DisplayName("Ativado (enabled)")]
        [Description("Abre e anima no editor os arquivos do projeto alterados fora do Visual Studio.")]
        [DefaultValue(true)]
        public bool Enabled { get; set; } = true;

        [Category("Live Coding")]
        [DisplayName("Caracteres por segundo (charsPerSecond)")]
        [Description("Velocidade da animação de digitação.")]
        [DefaultValue(600)]
        public int CharsPerSecond { get; set; } = 600;

        [Category("Live Coding")]
        [DisplayName("Duração máxima por arquivo, ms (maxDurationPerFileMs)")]
        [Description("Limite da animação de um arquivo, em milissegundos.")]
        [DefaultValue(5000)]
        public int MaxDurationPerFileMs { get; set; } = 5000;

        [Category("Live Coding")]
        [DisplayName("Duração do destaque, ms (highlightDurationMs)")]
        [Description("Por quanto tempo o texto alterado continua destacado depois da animação.")]
        [DefaultValue(3000)]
        public int HighlightDurationMs { get; set; } = 3000;

        [Category("Live Coding")]
        [DisplayName("Seguir o cursor (followCursor)")]
        [Description("Rola o editor para acompanhar o ponto que está sendo digitado.")]
        [DefaultValue(true)]
        public bool FollowCursor { get; set; } = true;

        [Category("Live Coding")]
        [DisplayName("Preservar o foco (preserveFocus)")]
        [Description("Mostra o arquivo sem tirar o foco da janela atual.")]
        [DefaultValue(true)]
        public bool PreserveFocus { get; set; } = true;

        [Category("Live Coding")]
        [DisplayName("Animar arquivos novos (animateNewFiles)")]
        [Description("Anima também arquivos criados fora do editor.")]
        [DefaultValue(true)]
        public bool AnimateNewFiles { get; set; } = true;

        [Category("Live Coding")]
        [DisplayName("Tamanho máximo do arquivo, KB (maxFileSizeKB)")]
        [Description("Arquivos maiores são ignorados.")]
        [DefaultValue(512)]
        public int MaxFileSizeKB { get; set; } = 512;

        [Category("Live Coding")]
        [DisplayName("Pastas ignoradas (exclude)")]
        [Description("Nomes separados por vírgula. Um caminho é ignorado quando qualquer parte dele, relativa à pasta do projeto, está na lista.")]
        [DefaultValue(DefaultExclude)]
        public string Exclude { get; set; } = DefaultExclude;

        internal HashSet<string> GetExcludeSet() =>
            new HashSet<string>(
                (Exclude ?? string.Empty)
                    .Split(new[] { ',', ';', '\n', '\r' }, StringSplitOptions.RemoveEmptyEntries)
                    .Select(s => s.Trim())
                    .Where(s => s.Length > 0),
                StringComparer.OrdinalIgnoreCase);

        protected override void OnApply(PageApplyEventArgs e)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            base.OnApply(e);
            if (e.ApplyBehavior == ApplyKind.Apply) LiveCoding.LiveCodingService.Instance?.OnOptionsChanged();
        }
    }
}
