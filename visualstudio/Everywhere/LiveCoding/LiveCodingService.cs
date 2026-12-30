using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using Community.VisualStudio.Toolkit;
using Microsoft.VisualStudio;
using Microsoft.VisualStudio.ComponentModelHost;
using Microsoft.VisualStudio.Editor;
using Microsoft.VisualStudio.Shell;
using Microsoft.VisualStudio.Shell.Interop;
using Microsoft.VisualStudio.Text;
using Microsoft.VisualStudio.Text.Editor;
using Microsoft.VisualStudio.TextManager.Interop;
using Microsoft.VisualStudio.Threading;
using Everywhere.Options;
using Task = System.Threading.Tasks.Task;

namespace Everywhere.LiveCoding
{
    /// <summary>
    /// Live Coding (contrato 3 de UNIFIED.md, porta de vscode/src/liveCoding/extension.js): quando um arquivo
    /// do projeto muda no disco por fora do editor, abre o arquivo e revela o texto alterado com uma animação
    /// de digitação. O buffer nunca é modificado; a animação é só visual (ver LiveCodingEditor.cs).
    /// </summary>
    internal sealed class LiveCodingService : IVsRunningDocTableEvents3, IDisposable
    {
        private const int CacheFileLimit = 5000;
        private const int DebounceMs = 150;
        private const int SelfSaveWindowMs = 2000;
        private const int TickMs = 25;
        private const int ReloadTimeoutMs = 2000;

        public static LiveCodingService? Instance { get; private set; }

        private static readonly Stopwatch Clock = Stopwatch.StartNew();

        private readonly AsyncPackage _package;
        private readonly LiveCodingOptionPage _options;
        private readonly IVsRunningDocumentTable _rdt;
        private readonly IVsEditorAdaptersFactoryService _adapters;
        private readonly uint _rdtCookie;

        /// <summary>Último conteúdo conhecido de cada arquivo (caminho -> texto). É a base do diff.</summary>
        private readonly ConcurrentDictionary<string, string> _cache = new ConcurrentDictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        /// <summary>Arquivos salvos pelo próprio Visual Studio há pouco tempo (caminho -> instante em ms).</summary>
        private readonly ConcurrentDictionary<string, long> _recentlySaved = new ConcurrentDictionary<string, long>(StringComparer.OrdinalIgnoreCase);
        /// <summary>Debounce de eventos do watcher.</summary>
        private readonly Dictionary<string, PendingEvent> _pending = new Dictionary<string, PendingEvent>(StringComparer.OrdinalIgnoreCase);
        /// <summary>Fila de animações (só na thread de UI).</summary>
        private readonly List<Job> _queue = new List<Job>();
        /// <summary>Animação em andamento (só na thread de UI).</summary>
        private Running? _running;

        private FileSystemWatcher? _watcher;
        private volatile string? _root;
        private int _generation;
        private string? _lastStatus;
        private bool _disposed;

        private sealed class PendingEvent
        {
            public PendingEvent(CancellationTokenSource cts, bool created)
            {
                Cts = cts;
                Created = created;
            }

            public CancellationTokenSource Cts { get; }
            public bool Created { get; }
        }

        private sealed class Job
        {
            public Job(string path, string? oldText, string newText)
            {
                Path = path;
                OldText = oldText;
                NewText = newText;
            }

            public string Path { get; }
            public string? OldText { get; }
            public string NewText { get; set; }
        }

        private sealed class Running
        {
            public Running(string path) => Path = path;
            public string Path { get; }
            public volatile bool Cancelled;
            public volatile bool Skipped;
        }

        private LiveCodingService(AsyncPackage package, LiveCodingOptionPage options, IVsRunningDocumentTable rdt, IVsEditorAdaptersFactoryService adapters)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            _package = package;
            _options = options;
            _rdt = rdt;
            _adapters = adapters;
            ErrorHandler.ThrowOnFailure(_rdt.AdviseRunningDocTableEvents(this, out _rdtCookie));

            VS.Events.SolutionEvents.OnAfterOpenSolution += OnSolutionChanged;
            VS.Events.SolutionEvents.OnAfterCloseSolution += OnSolutionClosed;
            VS.Events.SolutionEvents.OnAfterOpenFolder += OnFolderChanged;
            VS.Events.SolutionEvents.OnAfterCloseFolder += OnFolderChanged;
        }

        public static async Task InitializeAsync(AsyncPackage package)
        {
            await ThreadHelper.JoinableTaskFactory.SwitchToMainThreadAsync(package.DisposalToken);
            var options = (LiveCodingOptionPage)package.GetDialogPage(typeof(LiveCodingOptionPage));
            var rdt = await package.GetServiceAsync(typeof(SVsRunningDocumentTable)) as IVsRunningDocumentTable;
            var componentModel = await package.GetServiceAsync(typeof(SComponentModel)) as IComponentModel;
            var adapters = componentModel?.GetService<IVsEditorAdaptersFactoryService>();
            if (rdt == null || adapters == null) return;
            await ThreadHelper.JoinableTaskFactory.SwitchToMainThreadAsync(package.DisposalToken);
            Instance = new LiveCodingService(package, options, rdt, adapters);
            Instance.RefreshRoot();
        }

        public bool Enabled => _options.Enabled;

        // -------------------------------------------------------------------
        // Pasta do projeto e watcher
        // -------------------------------------------------------------------

        private void OnSolutionChanged(Solution? _)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            RefreshRoot();
        }

        private void OnFolderChanged(string? _)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            RefreshRoot();
        }

        private void OnSolutionClosed()
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            RefreshRoot();
        }

        /// <summary>Recalcula a pasta observada (pasta da solution ou Open Folder) e recria o watcher se mudou.</summary>
        public void RefreshRoot()
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            if (_disposed) return;
            var root = Services.DshManager.ResolveIdeFolder();
            if (root != null) root = Path.GetFullPath(root).TrimEnd('\\', '/');
            if (string.Equals(root, _root, StringComparison.OrdinalIgnoreCase)) return;

            _watcher?.Dispose();
            _watcher = null;
            _root = root;
            Interlocked.Increment(ref _generation);
            lock (_pending)
            {
                foreach (var p in _pending.Values) p.Cts.Cancel();
                _pending.Clear();
            }
            _cache.Clear();
            _queue.Clear();
            if (_running != null) _running.Cancelled = true;
            if (root == null) return;

            try
            {
                var watcher = new FileSystemWatcher(root)
                {
                    IncludeSubdirectories = true,
                    InternalBufferSize = 64 * 1024,
                    NotifyFilter = NotifyFilters.FileName | NotifyFilters.DirectoryName | NotifyFilters.LastWrite | NotifyFilters.Size | NotifyFilters.CreationTime,
                };
                watcher.Changed += (s, e) => OnFsEvent(e.FullPath, false);
                watcher.Created += (s, e) => OnFsEvent(e.FullPath, true);
                watcher.Deleted += (s, e) => OnDeleted(e.FullPath);
                watcher.Renamed += (s, e) =>
                {
                    OnDeleted(e.OldFullPath);
                    OnFsEvent(e.FullPath, true);
                };
                watcher.EnableRaisingEvents = true;
                _watcher = watcher;
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"[live-coding] watcher: {ex}");
            }
            _ = RebuildCacheAsync();
        }

        private bool IsExcluded(string path, string? root)
        {
            if (root == null) return true;
            if (path.Length <= root.Length || !path.StartsWith(root, StringComparison.OrdinalIgnoreCase)) return true;
            var sep = path[root.Length];
            if (sep != '\\' && sep != '/') return true;
            var excluded = _options.GetExcludeSet();
            return path.Substring(root.Length + 1).Split('\\', '/').Any(excluded.Contains);
        }

        /// <summary>Lê um arquivo de texto. Retorna null para pastas, binários ou arquivos grandes demais.</summary>
        private string? ReadText(string path)
        {
            try
            {
                var info = new FileInfo(path);
                if (!info.Exists) return null;
                if (info.Length > (long)Math.Max(0, _options.MaxFileSizeKB) * 1024) return null;
                byte[] bytes;
                using (var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
                using (var memory = new MemoryStream())
                {
                    stream.CopyTo(memory);
                    bytes = memory.ToArray();
                }
                var probe = Math.Min(bytes.Length, 8000);
                for (var i = 0; i < probe; i++) if (bytes[i] == 0) return null;
                return Decode(bytes);
            }
            catch
            {
                return null;
            }
        }

        /// <summary>UTF-8 (com ou sem BOM); se não for UTF-8 válido, a página de código ANSI, como o editor do VS.</summary>
        private static string Decode(byte[] bytes)
        {
            var offset = bytes.Length >= 3 && bytes[0] == 0xEF && bytes[1] == 0xBB && bytes[2] == 0xBF ? 3 : 0;
            try
            {
                return new UTF8Encoding(false, true).GetString(bytes, offset, bytes.Length - offset);
            }
            catch (DecoderFallbackException)
            {
                return Encoding.Default.GetString(bytes);
            }
        }

        public async System.Threading.Tasks.Task<int> RebuildCacheAsync()
        {
            var root = _root;
            var generation = Volatile.Read(ref _generation);
            if (root == null) return 0;
            await Task.Run(() =>
            {
                _cache.Clear();
                var excluded = _options.GetExcludeSet();
                var count = 0;
                var dirs = new Stack<string>();
                dirs.Push(root);
                while (dirs.Count > 0 && count < CacheFileLimit)
                {
                    if (generation != Volatile.Read(ref _generation) || _disposed) return;
                    var dir = dirs.Pop();
                    try
                    {
                        foreach (var sub in Directory.EnumerateDirectories(dir))
                        {
                            var info = new DirectoryInfo(sub);
                            if (excluded.Contains(info.Name) || (info.Attributes & FileAttributes.ReparsePoint) != 0) continue;
                            dirs.Push(sub);
                        }
                        foreach (var file in Directory.EnumerateFiles(dir))
                        {
                            if (count >= CacheFileLimit) break;
                            if (excluded.Contains(Path.GetFileName(file))) continue;
                            count++;
                            if (_cache.ContainsKey(file)) continue; // pode ter sido atualizado por um evento durante a carga
                            var text = ReadText(file);
                            if (text != null) _cache.TryAdd(file, text);
                        }
                    }
                    catch (Exception ex) when (ex is IOException || ex is UnauthorizedAccessException || ex is System.Security.SecurityException)
                    {
                        // pasta inacessível: ignora
                    }
                }
            });
            return _cache.Count;
        }

        // -------------------------------------------------------------------
        // Eventos do sistema de arquivos (threads do pool)
        // -------------------------------------------------------------------

        private void OnDeleted(string path)
        {
            _cache.TryRemove(path, out _);
        }

        private void OnFsEvent(string path, bool created)
        {
            if (_disposed || !_options.Enabled) return;
            var root = _root;
            if (IsExcluded(path, root)) return;
            var generation = Volatile.Read(ref _generation);
            CancellationTokenSource cts;
            bool wasCreated;
            lock (_pending)
            {
                wasCreated = created;
                if (_pending.TryGetValue(path, out var previous))
                {
                    previous.Cts.Cancel();
                    wasCreated |= previous.Created;
                }
                cts = new CancellationTokenSource();
                _pending[path] = new PendingEvent(cts, wasCreated);
            }

            _package.JoinableTaskFactory.RunAsync(async () =>
            {
                try
                {
                    await Task.Delay(DebounceMs, cts.Token);
                }
                catch (OperationCanceledException)
                {
                    return;
                }
                lock (_pending)
                {
                    if (_pending.TryGetValue(path, out var current) && current.Cts == cts) _pending.Remove(path);
                }
                try
                {
                    await HandleChangeAsync(path, wasCreated, generation);
                }
                catch (Exception ex)
                {
                    Debug.WriteLine($"[live-coding] {ex}");
                }
            }).FileAndForget("Everywhere/LiveCoding/OnFsEvent");
        }

        private async Task HandleChangeAsync(string path, bool created, int generation)
        {
            await System.Threading.Tasks.TaskScheduler.Default;
            var newText = ReadText(path);
            if (newText == null || generation != Volatile.Read(ref _generation)) return;

            if (_recentlySaved.TryGetValue(path, out var savedAt) && Clock.ElapsedMilliseconds - savedAt < SelfSaveWindowMs)
            {
                // Alteração feita pelo próprio usuário no Visual Studio: só atualiza a base.
                _cache[path] = newText;
                return;
            }

            string? oldText = _cache.TryGetValue(path, out var cached) ? cached : null;
            if (oldText == null && created && _options.AnimateNewFiles) oldText = string.Empty;
            _cache[path] = newText;
            if (oldText == newText) return;

            await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
            if (_disposed || generation != Volatile.Read(ref _generation) || !_options.Enabled) return;

            // Junta com uma animação ainda na fila para o mesmo arquivo.
            var queued = _queue.FirstOrDefault(j => string.Equals(j.Path, path, StringComparison.OrdinalIgnoreCase));
            if (queued != null)
            {
                queued.NewText = newText;
                return;
            }
            if (_running != null && string.Equals(_running.Path, path, StringComparison.OrdinalIgnoreCase)) _running.Cancelled = true;

            _queue.Add(new Job(path, oldText, newText));
            Pump();
        }

        private void Pump()
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            if (_running != null || _queue.Count == 0 || _disposed) return;
            var job = _queue[0];
            _queue.RemoveAt(0);
            var running = new Running(job.Path);
            _running = running;
            _package.JoinableTaskFactory.RunAsync(async () =>
            {
                try
                {
                    await AnimateAsync(job, running);
                }
                catch (Exception ex)
                {
                    Debug.WriteLine($"[live-coding] {ex}");
                }
                finally
                {
                    await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
                    _running = null;
                    await ClearStatusAsync();
                    Pump();
                }
            }).FileAndForget("Everywhere/LiveCoding/Pump");
        }

        // -------------------------------------------------------------------
        // Animação (thread de UI)
        // -------------------------------------------------------------------

        private async Task AnimateAsync(Job job, Running handle)
        {
            await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
            var name = Path.GetFileName(job.Path);

            if (GetDocData(job.Path) is IVsPersistDocData openDoc && IsDirty(openDoc))
            {
                // O usuário tem alterações não salvas: não mexe no editor dele.
                await ShowStatusAsync($"Live Coding: {name} tem alterações não salvas");
                return;
            }

            var frame = OpenFrame(job.Path);
            if (frame == null) return;
            if (_options.PreserveFocus) frame.ShowNoActivate();
            else frame.Show();

            // Sem base conhecida: apenas abre o arquivo.
            if (job.OldText == null) return;

            var view = await GetWpfTextViewAsync(frame);
            if (view == null || handle.Cancelled) return;
            var buffer = view.TextBuffer;
            if (!await WaitForTextAsync(job.Path, buffer, job.NewText)) return;
            if (handle.Cancelled || view.IsClosed) return;

            var snapshot = buffer.CurrentSnapshot;
            var text = snapshot.GetText();
            var edits = LiveCodingDiff.ComputeEdits(job.OldText, text);
            if (edits.Count == 0) return;

            var totalChars = edits.Sum(e => e.End - e.Start);
            var cps = Math.Max(10, _options.CharsPerSecond);
            var speedup = 1 + _queue.Count; // fila grande: anima mais rápido
            var duration = Math.Min(totalChars / (double)cps * 1000, Math.Max(0, _options.MaxDurationPerFileMs)) / speedup;
            var followCursor = _options.FollowCursor;

            void OnBufferChanged(object sender, TextContentChangedEventArgs e) => handle.Cancelled = true;
            void OnViewClosed(object sender, EventArgs e) => handle.Cancelled = true;
            buffer.Changed += OnBufferChanged;
            view.Closed += OnViewClosed;

            var removed = edits
                .Where(e => e.RemovedLines > 0 || (e.End == e.Start && e.RemovedText.Length > 0))
                .Select(e => new RemovedMarker(e.Start, e.RemovedLines > 0
                    ? $"\u2212 {e.RemovedLines} linha{(e.RemovedLines > 1 ? "s" : "")} removida{(e.RemovedLines > 1 ? "s" : "")}"
                    : "\u2212 trecho removido"))
                .ToList();

            var state = LiveCodingBufferState.For(buffer);
            var owner = new object();
            IReadOnlyList<Microsoft.VisualStudio.Text.Span> typed = Array.Empty<Microsoft.VisualStudio.Text.Span>();
            await ShowStatusAsync($"Live Coding: digitando {name}\u2026");

            var start = Clock.ElapsedMilliseconds;
            var lastCursorLine = -1;
            try
            {
                while (!handle.Cancelled)
                {
                    var progress = handle.Skipped || duration <= 0 ? 1 : Math.Min(1, (Clock.ElapsedMilliseconds - start) / duration);
                    var budget = (int)Math.Floor(totalChars * progress + 0.5);
                    var hidden = new List<Microsoft.VisualStudio.Text.Span>();
                    var shownSpans = new List<Microsoft.VisualStudio.Text.Span>();
                    int? cursor = null;

                    foreach (var e in edits)
                    {
                        var len = e.End - e.Start;
                        var shown = Math.Min(len, budget);
                        budget -= shown;
                        if (shown > 0) shownSpans.Add(new Microsoft.VisualStudio.Text.Span(e.Start, shown));
                        if (shown < len)
                        {
                            hidden.Add(Microsoft.VisualStudio.Text.Span.FromBounds(e.Start + shown, e.End));
                            if (cursor == null) cursor = e.Start + shown;
                        }
                    }

                    typed = shownSpans;
                    state.Set(new LiveCodingHighlight(owner, snapshot, hidden, typed, cursor, removed));

                    if (followCursor && cursor is int c)
                    {
                        var point = new SnapshotPoint(snapshot, c);
                        var line = point.GetContainingLine().LineNumber;
                        if (line != lastCursorLine)
                        {
                            lastCursorLine = line;
                            RevealIfOutsideViewport(view, point);
                        }
                    }

                    if (progress >= 1) break;
                    await Task.Delay(TickMs);
                    await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
                }
            }
            finally
            {
                buffer.Changed -= OnBufferChanged;
                view.Closed -= OnViewClosed;
            }

            // Mantém o destaque (sem texto oculto nem cursor) por um tempo depois de terminar.
            var keep = handle.Cancelled ? 0 : Math.Max(0, _options.HighlightDurationMs);
            if (keep == 0)
            {
                state.Clear(owner);
                return;
            }
            state.Set(new LiveCodingHighlight(owner, snapshot, Array.Empty<Microsoft.VisualStudio.Text.Span>(), typed, null, removed));
            _package.JoinableTaskFactory.RunAsync(async () =>
            {
                await Task.Delay(keep);
                await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
                state.Clear(owner);
            }).FileAndForget("Everywhere/LiveCoding/ClearHighlight");
        }

        private static void RevealIfOutsideViewport(IWpfTextView view, SnapshotPoint point)
        {
            try
            {
                if (view.IsClosed || view.InLayout) return;
                var line = view.TextViewLines?.GetTextViewLineContainingBufferPosition(point);
                if (line != null && line.VisibilityState == Microsoft.VisualStudio.Text.Formatting.VisibilityState.FullyVisible) return;
                view.ViewScroller.EnsureSpanVisible(new SnapshotSpan(point, 0), EnsureSpanVisibleOptions.AlwaysCenter);
            }
            catch (InvalidOperationException)
            {
                // layout em andamento: tenta de novo na próxima linha
            }
        }

        /// <summary>Abre (ou encontra) a janela do documento no editor de texto, sem mostrá-la.</summary>
        private IVsWindowFrame? OpenFrame(string path)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            try
            {
                var openDoc = Package.GetGlobalService(typeof(SVsUIShellOpenDocument)) as IVsUIShellOpenDocument;
                if (openDoc == null) return null;
                var logicalView = VSConstants.LOGVIEWID.TextView_guid;
                var hr = openDoc.OpenDocumentViaProject(path, ref logicalView, out _, out _, out _, out var frame);
                return ErrorHandler.Succeeded(hr) ? frame : null;
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"[live-coding] open {path}: {ex}");
                return null;
            }
        }

        private async System.Threading.Tasks.Task<IWpfTextView?> GetWpfTextViewAsync(IVsWindowFrame frame)
        {
            var deadline = Clock.ElapsedMilliseconds + ReloadTimeoutMs;
            while (true)
            {
                await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
                IVsTextView? vsView = null;
                try
                {
                    vsView = VsShellUtilities.GetTextView(frame);
                }
                catch (Exception ex) when (ex is COMException || ex is InvalidOperationException)
                {
                }
                var view = vsView != null ? _adapters.GetWpfTextView(vsView) : null;
                if (view != null) return view;
                if (Clock.ElapsedMilliseconds > deadline) return null;
                await Task.Delay(50);
            }
        }

        /// <summary>
        /// Espera o editor refletir o conteúdo novo do disco (até 2 s). Pede ao VS para processar a mudança
        /// do arquivo e, se o documento não tiver alterações pendentes, recarrega-o explicitamente.
        /// </summary>
        private async System.Threading.Tasks.Task<bool> WaitForTextAsync(string path, ITextBuffer buffer, string expected)
        {
            var started = Clock.ElapsedMilliseconds;
            var synced = false;
            var reloaded = false;
            while (true)
            {
                await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
                if (buffer.CurrentSnapshot.GetText() == expected) return true;
                var docData = GetDocData(path) as IVsPersistDocData;
                if (docData != null && IsDirty(docData))
                {
                    await ShowStatusAsync($"Live Coding: {Path.GetFileName(path)} tem alterações não salvas");
                    return false;
                }
                var elapsed = Clock.ElapsedMilliseconds - started;
                if (elapsed > ReloadTimeoutMs) return false;
                if (!synced)
                {
                    synced = true;
                    try
                    {
                        (Package.GetGlobalService(typeof(SVsFileChangeEx)) as IVsFileChangeEx)?.SyncFile(path);
                    }
                    catch (COMException)
                    {
                    }
                }
                else if (!reloaded && elapsed > 250 && docData != null)
                {
                    reloaded = true;
                    try
                    {
                        docData.ReloadDocData(0);
                    }
                    catch (COMException)
                    {
                    }
                }
                await Task.Delay(50);
            }
        }

        private object? GetDocData(string path)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            var hr = _rdt.FindAndLockDocument((uint)_VSRDTFLAGS.RDT_NoLock, path, out _, out _, out var punk, out _);
            if (ErrorHandler.Failed(hr) || punk == IntPtr.Zero) return null;
            try
            {
                return Marshal.GetObjectForIUnknown(punk);
            }
            finally
            {
                Marshal.Release(punk);
            }
        }

        private static bool IsDirty(IVsPersistDocData docData)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            return ErrorHandler.Succeeded(docData.IsDocDataDirty(out var dirty)) && dirty != 0;
        }

        // -------------------------------------------------------------------
        // Comandos e status
        // -------------------------------------------------------------------

        public async Task ToggleAsync()
        {
            await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
            _options.Enabled = !_options.Enabled;
            _options.SaveSettingsToStorage();
            OnOptionsChanged();
            await ShowStatusAsync(_options.Enabled
                ? "Live Coding ligado: arquivos alterados fora do editor serão abertos e animados."
                : "Live Coding desligado.");
        }

        public void Skip()
        {
            if (_running != null) _running.Skipped = true;
        }

        public async Task RebuildAsync()
        {
            await _package.JoinableTaskFactory.SwitchToMainThreadAsync();
            if (_root == null)
            {
                RefreshRoot();
                if (_root == null)
                {
                    await ShowStatusAsync("Live Coding: nenhuma solution ou pasta aberta.");
                    return;
                }
            }
            var count = await RebuildCacheAsync();
            await ShowStatusAsync($"Live Coding: {count} arquivos indexados");
        }

        public void OnOptionsChanged()
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            if (_options.Enabled) return;
            _queue.Clear();
            if (_running != null) _running.Cancelled = true;
        }

        private async Task ShowStatusAsync(string text)
        {
            _lastStatus = text;
            await VS.StatusBar.ShowMessageAsync(text);
        }

        private async Task ClearStatusAsync()
        {
            var last = _lastStatus;
            if (last == null) return;
            var current = await VS.StatusBar.GetMessageAsync();
            if (current == last)
            {
                _lastStatus = null;
                await VS.StatusBar.ClearAsync();
            }
        }

        // -------------------------------------------------------------------
        // Saves do próprio Visual Studio (Running Document Table)
        // -------------------------------------------------------------------

        private string? GetMoniker(uint docCookie)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            var hr = _rdt.GetDocumentInfo(docCookie, out _, out _, out _, out var moniker, out _, out _, out var punk);
            if (punk != IntPtr.Zero) Marshal.Release(punk);
            if (ErrorHandler.Failed(hr) || string.IsNullOrEmpty(moniker) || !Path.IsPathRooted(moniker)) return null;
            try
            {
                return Path.GetFullPath(moniker);
            }
            catch
            {
                return null;
            }
        }

        public int OnBeforeSave(uint docCookie)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            var path = GetMoniker(docCookie);
            if (path != null) _recentlySaved[path] = Clock.ElapsedMilliseconds;
            return VSConstants.S_OK;
        }

        public int OnAfterSave(uint docCookie)
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            var path = GetMoniker(docCookie);
            if (path == null) return VSConstants.S_OK;
            _recentlySaved[path] = Clock.ElapsedMilliseconds;
            if (!IsExcluded(path, _root))
            {
                var text = ReadText(path);
                if (text != null) _cache[path] = text;
            }
            return VSConstants.S_OK;
        }

        public int OnAfterFirstDocumentLock(uint docCookie, uint dwRDTLockType, uint dwReadLocksRemaining, uint dwEditLocksRemaining) => VSConstants.S_OK;
        public int OnBeforeLastDocumentUnlock(uint docCookie, uint dwRDTLockType, uint dwReadLocksRemaining, uint dwEditLocksRemaining) => VSConstants.S_OK;
        public int OnAfterAttributeChange(uint docCookie, uint grfAttribs) => VSConstants.S_OK;
        public int OnBeforeDocumentWindowShow(uint docCookie, int fFirstShow, IVsWindowFrame pFrame) => VSConstants.S_OK;
        public int OnAfterDocumentWindowHide(uint docCookie, IVsWindowFrame pFrame) => VSConstants.S_OK;
        public int OnAfterAttributeChangeEx(uint docCookie, uint grfAttribs, IVsHierarchy pHierOld, uint itemidOld, string pszMkDocumentOld, IVsHierarchy pHierNew, uint itemidNew, string pszMkDocumentNew) => VSConstants.S_OK;

        public void Dispose()
        {
            ThreadHelper.ThrowIfNotOnUIThread();
            if (_disposed) return;
            _disposed = true;
            VS.Events.SolutionEvents.OnAfterOpenSolution -= OnSolutionChanged;
            VS.Events.SolutionEvents.OnAfterCloseSolution -= OnSolutionClosed;
            VS.Events.SolutionEvents.OnAfterOpenFolder -= OnFolderChanged;
            VS.Events.SolutionEvents.OnAfterCloseFolder -= OnFolderChanged;
            _watcher?.Dispose();
            _watcher = null;
            _queue.Clear();
            if (_running != null) _running.Cancelled = true;
            try
            {
                _rdt.UnadviseRunningDocTableEvents(_rdtCookie);
            }
            catch (COMException)
            {
            }
            if (Instance == this) Instance = null;
        }
    }
}
