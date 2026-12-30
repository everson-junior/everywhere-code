using System;
using System.Collections.Generic;
using Microsoft.VisualStudio.Text;

namespace Everywhere.LiveCoding
{
    /// <summary>Marca de texto removido: posição no texto novo e o rótulo ("− 3 linhas removidas").</summary>
    internal readonly struct RemovedMarker
    {
        public RemovedMarker(int position, string label)
        {
            Position = position;
            Label = label;
        }

        public int Position { get; }
        public string Label { get; }
    }

    /// <summary>
    /// Estado visual de uma animação num buffer. Imutável: cada tick publica um novo.
    /// Os offsets valem para <see cref="Snapshot"/>; quem desenha traduz para o snapshot atual.
    /// </summary>
    internal sealed class LiveCodingHighlight
    {
        public LiveCodingHighlight(object owner, ITextSnapshot snapshot, IReadOnlyList<Span> hidden, IReadOnlyList<Span> typed,
            int? cursor, IReadOnlyList<RemovedMarker> removed)
        {
            Owner = owner;
            Snapshot = snapshot;
            Hidden = hidden;
            Typed = typed;
            Cursor = cursor;
            Removed = removed;
        }

        /// <summary>A animação que publicou este estado (para não apagar o destaque de outra).</summary>
        public object Owner { get; }
        public ITextSnapshot Snapshot { get; }
        /// <summary>Parte ainda não revelada: texto invisível.</summary>
        public IReadOnlyList<Span> Hidden { get; }
        /// <summary>Parte já revelada: fundo de "texto inserido"; suas linhas ganham o fundo de "linha inserida".</summary>
        public IReadOnlyList<Span> Typed { get; }
        /// <summary>Posição do cursor "▌" da animação.</summary>
        public int? Cursor { get; }
        public IReadOnlyList<RemovedMarker> Removed { get; }

        /// <summary>Menor intervalo que cobre tudo o que este estado desenha.</summary>
        public Span? Extent
        {
            get
            {
                int start = int.MaxValue, end = -1;
                void Add(int s, int e)
                {
                    start = Math.Min(start, s);
                    end = Math.Max(end, e);
                }
                foreach (var s in Hidden) Add(s.Start, s.End);
                foreach (var s in Typed) Add(s.Start, s.End);
                if (Cursor.HasValue) Add(Cursor.Value, Cursor.Value);
                foreach (var r in Removed) Add(r.Position, r.Position);
                return end < 0 ? (Span?)null : Span.FromBounds(start, end);
            }
        }

        public static SnapshotSpan Translate(ITextSnapshot from, Span span, ITextSnapshot to)
        {
            var s = new SnapshotSpan(from, span);
            return from == to ? s : s.TranslateTo(to, SpanTrackingMode.EdgeExclusive);
        }

        public static SnapshotPoint Translate(ITextSnapshot from, int position, ITextSnapshot to)
        {
            var p = new SnapshotPoint(from, position);
            return from == to ? p : p.TranslateTo(to, PointTrackingMode.Negative);
        }
    }

    /// <summary>Estado do Live Coding guardado nas propriedades de cada <see cref="ITextBuffer"/>.</summary>
    internal sealed class LiveCodingBufferState
    {
        public static LiveCodingBufferState For(ITextBuffer buffer) =>
            buffer.Properties.GetOrCreateSingletonProperty(typeof(LiveCodingBufferState), () => new LiveCodingBufferState());

        public LiveCodingHighlight? Current { get; private set; }

        /// <summary>Disparado com o estado anterior (para invalidar a área que ele ocupava).</summary>
        public event EventHandler<LiveCodingHighlight?>? Changed;

        public void Set(LiveCodingHighlight? highlight)
        {
            var previous = Current;
            Current = highlight;
            Changed?.Invoke(this, previous);
        }

        /// <summary>Apaga o destaque só se ele ainda for da animação <paramref name="owner"/>.</summary>
        public void Clear(object owner)
        {
            if (Current != null && ReferenceEquals(Current.Owner, owner)) Set(null);
        }
    }
}
