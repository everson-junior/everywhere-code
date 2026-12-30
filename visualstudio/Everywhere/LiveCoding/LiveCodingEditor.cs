using System;
using System.Collections.Generic;
using System.ComponentModel.Composition;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Shapes;
using Microsoft.VisualStudio.Text;
using Microsoft.VisualStudio.Text.Classification;
using Microsoft.VisualStudio.Text.Editor;
using Microsoft.VisualStudio.Text.Formatting;
using Microsoft.VisualStudio.Text.Tagging;
using Microsoft.VisualStudio.Utilities;

// Componentes MEF do editor que desenham o estado publicado em LiveCodingBufferState.
// O buffer nunca é alterado: o texto ainda não "digitado" fica invisível por classificação.
namespace Everywhere.LiveCoding
{
    internal static class LiveCodingClassifications
    {
        public const string Hidden = "LiveCoding.Hidden";
        public const string Typed = "LiveCoding.Typed";

        // Mesmos tons de verde de diffEditor.inserted*Background do VS Code; funcionam em temas claros e escuros.
        public static readonly Color InsertedColor = Color.FromRgb(0x9B, 0xB9, 0x55);
        public static readonly Color RemovedColor = Color.FromRgb(0xE0, 0x4F, 0x4F);

#pragma warning disable CS0649, CS8618 // preenchidos pelo MEF
        [Export(typeof(ClassificationTypeDefinition))]
        [Name(Hidden)]
        internal static ClassificationTypeDefinition HiddenType;

        [Export(typeof(ClassificationTypeDefinition))]
        [Name(Typed)]
        internal static ClassificationTypeDefinition TypedType;
#pragma warning restore CS0649, CS8618
    }

    [Export(typeof(EditorFormatDefinition))]
    [ClassificationType(ClassificationTypeNames = LiveCodingClassifications.Hidden)]
    [Name(LiveCodingClassifications.Hidden)]
    [UserVisible(false)]
    [Order(After = Priority.High)]
    internal sealed class LiveCodingHiddenFormat : ClassificationFormatDefinition
    {
        public LiveCodingHiddenFormat()
        {
            DisplayName = "Live Coding: texto oculto";
            ForegroundColor = Colors.Transparent;
            ForegroundOpacity = 0;
        }
    }

    [Export(typeof(EditorFormatDefinition))]
    [ClassificationType(ClassificationTypeNames = LiveCodingClassifications.Typed)]
    [Name(LiveCodingClassifications.Typed)]
    [UserVisible(false)]
    [Order(After = Priority.High)]
    internal sealed class LiveCodingTypedFormat : ClassificationFormatDefinition
    {
        public LiveCodingTypedFormat()
        {
            DisplayName = "Live Coding: texto inserido";
            BackgroundColor = LiveCodingClassifications.InsertedColor;
            BackgroundOpacity = 0.4;
        }
    }

    [Export(typeof(ITaggerProvider))]
    [ContentType("text")]
    [TagType(typeof(ClassificationTag))]
    internal sealed class LiveCodingTaggerProvider : ITaggerProvider
    {
#pragma warning disable CS0649, CS8618
        [Import]
        internal IClassificationTypeRegistryService Registry;
#pragma warning restore CS0649, CS8618

        public ITagger<T>? CreateTagger<T>(ITextBuffer buffer) where T : ITag =>
            buffer.Properties.GetOrCreateSingletonProperty(typeof(LiveCodingTagger), () => new LiveCodingTagger(buffer, Registry)) as ITagger<T>;
    }

    internal sealed class LiveCodingTagger : ITagger<ClassificationTag>
    {
        private readonly ITextBuffer _buffer;
        private readonly LiveCodingBufferState _state;
        private readonly ClassificationTag _hidden;
        private readonly ClassificationTag _typed;

        public LiveCodingTagger(ITextBuffer buffer, IClassificationTypeRegistryService registry)
        {
            _buffer = buffer;
            _state = LiveCodingBufferState.For(buffer);
            _hidden = new ClassificationTag(registry.GetClassificationType(LiveCodingClassifications.Hidden));
            _typed = new ClassificationTag(registry.GetClassificationType(LiveCodingClassifications.Typed));
            _state.Changed += OnStateChanged;
        }

        public event EventHandler<SnapshotSpanEventArgs>? TagsChanged;

        private void OnStateChanged(object sender, LiveCodingHighlight? previous)
        {
            var snapshot = _buffer.CurrentSnapshot;
            Span? area = null;
            foreach (var h in new[] { previous, _state.Current })
            {
                if (h?.Extent is Span extent)
                {
                    var s = LiveCodingHighlight.Translate(h.Snapshot, extent, snapshot).Span;
                    area = area is Span a ? Span.FromBounds(Math.Min(a.Start, s.Start), Math.Max(a.End, s.End)) : s;
                }
            }
            if (area is Span changed) TagsChanged?.Invoke(this, new SnapshotSpanEventArgs(new SnapshotSpan(snapshot, changed)));
        }

        public IEnumerable<ITagSpan<ClassificationTag>> GetTags(NormalizedSnapshotSpanCollection spans)
        {
            var h = _state.Current;
            if (h == null || spans.Count == 0) yield break;
            var snapshot = spans[0].Snapshot;
            if (snapshot.TextBuffer != h.Snapshot.TextBuffer) yield break;
            foreach (var span in h.Hidden)
            {
                var s = LiveCodingHighlight.Translate(h.Snapshot, span, snapshot);
                if (spans.IntersectsWith(s)) yield return new TagSpan<ClassificationTag>(s, _hidden);
            }
            foreach (var span in h.Typed)
            {
                var s = LiveCodingHighlight.Translate(h.Snapshot, span, snapshot);
                if (spans.IntersectsWith(s)) yield return new TagSpan<ClassificationTag>(s, _typed);
            }
        }
    }

    [Export(typeof(IWpfTextViewCreationListener))]
    [ContentType("text")]
    [TextViewRole(PredefinedTextViewRoles.Document)]
    internal sealed class LiveCodingAdornmentFactory : IWpfTextViewCreationListener
    {
        public const string LinesLayer = "LiveCodingLines";
        public const string MarkersLayer = "LiveCodingMarkers";

#pragma warning disable CS0649, CS8618, IDE0051
        /// <summary>Fundo das linhas alteradas: atrás do texto.</summary>
        [Export(typeof(AdornmentLayerDefinition))]
        [Name(LinesLayer)]
        [Order(After = PredefinedAdornmentLayers.Selection, Before = PredefinedAdornmentLayers.Text)]
        internal AdornmentLayerDefinition LinesLayerDefinition;

        /// <summary>Cursor "▌" e avisos de texto removido: na frente do texto.</summary>
        [Export(typeof(AdornmentLayerDefinition))]
        [Name(MarkersLayer)]
        [Order(After = PredefinedAdornmentLayers.Text, Before = PredefinedAdornmentLayers.Caret)]
        internal AdornmentLayerDefinition MarkersLayerDefinition;
#pragma warning restore CS0649, CS8618, IDE0051

        public void TextViewCreated(IWpfTextView textView)
        {
            textView.Properties.GetOrCreateSingletonProperty(typeof(LiveCodingAdornment), () => new LiveCodingAdornment(textView));
        }
    }

    internal sealed class LiveCodingAdornment
    {
        private static readonly Brush LineBrush = Freeze(new SolidColorBrush(Color.FromArgb(0x33,
            LiveCodingClassifications.InsertedColor.R, LiveCodingClassifications.InsertedColor.G, LiveCodingClassifications.InsertedColor.B)));
        private static readonly Brush RemovedBrush = Freeze(new SolidColorBrush(LiveCodingClassifications.RemovedColor));

        private readonly IWpfTextView _view;
        private readonly LiveCodingBufferState _state;
        private readonly IAdornmentLayer _lines;
        private readonly IAdornmentLayer _markers;

        public LiveCodingAdornment(IWpfTextView view)
        {
            _view = view;
            _state = LiveCodingBufferState.For(view.TextBuffer);
            _lines = view.GetAdornmentLayer(LiveCodingAdornmentFactory.LinesLayer);
            _markers = view.GetAdornmentLayer(LiveCodingAdornmentFactory.MarkersLayer);
            _state.Changed += OnStateChanged;
            _view.LayoutChanged += OnLayoutChanged;
            _view.Closed += OnClosed;
        }

        private static Brush Freeze(Brush brush)
        {
            brush.Freeze();
            return brush;
        }

        private void OnClosed(object sender, EventArgs e)
        {
            _state.Changed -= OnStateChanged;
            _view.LayoutChanged -= OnLayoutChanged;
            _view.Closed -= OnClosed;
        }

        private void OnLayoutChanged(object sender, TextViewLayoutChangedEventArgs e) => Redraw();

        private void OnStateChanged(object sender, LiveCodingHighlight? previous)
        {
            if (_view.IsClosed || _view.InLayout) return; // o LayoutChanged seguinte redesenha
            Redraw();
        }

        private void Redraw()
        {
            _lines.RemoveAllAdornments();
            _markers.RemoveAllAdornments();
            var h = _state.Current;
            if (h == null || _view.IsClosed || h.Snapshot.TextBuffer != _view.TextBuffer) return;

            ITextViewLineCollection lines;
            try
            {
                lines = _view.TextViewLines;
            }
            catch (InvalidOperationException)
            {
                return;
            }
            if (lines == null) return;
            var snapshot = _view.TextSnapshot;
            if (snapshot.TextBuffer != h.Snapshot.TextBuffer) return;

            var textProps = _view.FormattedLineSource?.DefaultTextProperties;
            var fontFamily = textProps?.Typeface.FontFamily ?? new FontFamily("Consolas");
            var fontSize = textProps?.FontRenderingEmSize ?? 13.0;
            var foreground = textProps?.ForegroundBrush ?? Brushes.Gray;

            // Linhas alteradas: fundo de "linha inserida" em toda a largura.
            var painted = new HashSet<ITextViewLine>();
            foreach (var span in h.Typed)
            {
                var s = LiveCodingHighlight.Translate(h.Snapshot, span, snapshot);
                if (!s.IntersectsWith(lines.FormattedSpan)) continue;
                foreach (var line in lines.GetTextViewLinesIntersectingSpan(s))
                {
                    if (!painted.Add(line)) continue;
                    var rect = new Rectangle { Width = Math.Max(_view.ViewportWidth, line.Width), Height = line.Height, Fill = LineBrush };
                    Canvas.SetLeft(rect, _view.ViewportLeft);
                    Canvas.SetTop(rect, line.Top);
                    _lines.AddAdornment(AdornmentPositioningBehavior.TextRelative, line.Extent, null, rect, null);
                }
            }

            // Cursor da animação.
            if (h.Cursor is int cursor)
            {
                var p = LiveCodingHighlight.Translate(h.Snapshot, cursor, snapshot);
                var line = FindVisibleLine(lines, p);
                if (line != null)
                {
                    var left = p.Position >= line.End.Position ? line.TextRight : line.GetCharacterBounds(p).Left;
                    var marker = new TextBlock
                    {
                        Text = "\u258C",
                        FontFamily = fontFamily,
                        FontSize = fontSize,
                        Foreground = foreground,
                        IsHitTestVisible = false,
                    };
                    Canvas.SetLeft(marker, left);
                    Canvas.SetTop(marker, line.TextTop);
                    _markers.AddAdornment(AdornmentPositioningBehavior.TextRelative, line.Extent, null, marker, null);
                }
            }

            // Avisos de texto removido, no fim da linha onde a edição começa.
            foreach (var removed in h.Removed)
            {
                var p = LiveCodingHighlight.Translate(h.Snapshot, removed.Position, snapshot);
                var line = FindVisibleLine(lines, p);
                if (line == null) continue;
                var hint = new TextBlock
                {
                    Text = removed.Label,
                    FontFamily = fontFamily,
                    FontSize = fontSize,
                    FontStyle = FontStyles.Italic,
                    Foreground = RemovedBrush,
                    IsHitTestVisible = false,
                };
                Canvas.SetLeft(hint, line.TextRight + 2 * fontSize);
                Canvas.SetTop(hint, line.TextTop);
                _markers.AddAdornment(AdornmentPositioningBehavior.TextRelative, line.Extent, null, hint, null);
            }
        }

        private static ITextViewLine? FindVisibleLine(ITextViewLineCollection lines, SnapshotPoint point)
        {
            var line = lines.GetTextViewLineContainingBufferPosition(point);
            return line != null && line.VisibilityState != VisibilityState.Unattached && line.VisibilityState != VisibilityState.Hidden ? line : null;
        }
    }
}
