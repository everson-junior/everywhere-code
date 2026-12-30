using System;
using System.ComponentModel.Design;
using Microsoft.VisualStudio.Shell;
using Everywhere.LiveCoding;
using Task = System.Threading.Tasks.Task;

namespace Everywhere.Commands
{
    /// <summary>Ferramentas > Live Coding: Ligar/Desligar, Pular animação, Recarregar estado.</summary>
    internal static class LiveCodingCommands
    {
        public const int ToggleCommandId = 0x0102;
        public const int SkipCommandId = 0x0103;
        public const int RebuildCommandId = 0x0104;

        public static async Task InitializeAsync(AsyncPackage package)
        {
            await ThreadHelper.JoinableTaskFactory.SwitchToMainThreadAsync(package.DisposalToken);
            if (!(await package.GetServiceAsync(typeof(IMenuCommandService)) is OleMenuCommandService commandService)) return;

            var toggle = new OleMenuCommand((s, e) => Run(package, service => service.ToggleAsync()),
                new CommandID(EverywhereCommands.CommandSet, ToggleCommandId));
            toggle.BeforeQueryStatus += (s, e) =>
            {
                var service = LiveCodingService.Instance;
                toggle.Enabled = service != null;
                toggle.Checked = service?.Enabled == true;
            };
            commandService.AddCommand(toggle);

            var skip = new OleMenuCommand((s, e) => LiveCodingService.Instance?.Skip(),
                new CommandID(EverywhereCommands.CommandSet, SkipCommandId));
            skip.BeforeQueryStatus += (s, e) => skip.Enabled = LiveCodingService.Instance != null;
            commandService.AddCommand(skip);

            var rebuild = new OleMenuCommand((s, e) => Run(package, service => service.RebuildAsync()),
                new CommandID(EverywhereCommands.CommandSet, RebuildCommandId));
            rebuild.BeforeQueryStatus += (s, e) => rebuild.Enabled = LiveCodingService.Instance != null;
            commandService.AddCommand(rebuild);
        }

        private static void Run(AsyncPackage package, Func<LiveCodingService, Task> action)
        {
            var service = LiveCodingService.Instance;
            if (service == null) return;
            package.JoinableTaskFactory.RunAsync(() => action(service)).FileAndForget("Everywhere/LiveCoding/Command");
        }
    }
}
