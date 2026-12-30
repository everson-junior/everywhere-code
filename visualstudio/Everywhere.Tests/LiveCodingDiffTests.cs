using System;
using System.Collections.Generic;
using System.Linq;
using Everywhere.LiveCoding;
using Xunit;

// Mesmos casos de vscode/tests/liveCoding/diff.test.js.
public class LiveCodingDiffTests
{
    /// <summary>Reconstrói o texto antigo a partir do novo, desfazendo as edições.</summary>
    private static string Undo(string newText, List<LiveCodingEdit> edits)
    {
        var output = newText;
        foreach (var e in Enumerable.Reverse(edits))
            output = output.Substring(0, e.Start) + e.RemovedText + output.Substring(e.End);
        return output;
    }

    [Fact]
    public void TextosIguaisNaoGeramEdicoes()
    {
        Assert.Empty(LiveCodingDiff.ComputeEdits("a\nb\n", "a\nb\n"));
    }

    [Fact]
    public void ArquivoNovoAnimaTudo()
    {
        var edits = LiveCodingDiff.ComputeEdits("", "linha 1\nlinha 2\n");
        Assert.Equal(new[] { (0, 16) }, edits.Select(e => (e.Start, e.End)).ToArray());
    }

    [Fact]
    public void MudancaDentroDeUmaLinhaAnimaSoOTrechoAlterado()
    {
        var newText = "const x = 42;\n";
        var edits = LiveCodingDiff.ComputeEdits("const x = 1;\n", newText);
        Assert.Single(edits);
        Assert.Equal("42", newText.Substring(edits[0].Start, edits[0].End - edits[0].Start));
    }

    [Fact]
    public void VariosBlocosERemocoes()
    {
        var oldText = "a\nb\nc\nd\ne\nf\n";
        var newText = "a\nB\nc\ne\nf\ng\n";
        var edits = LiveCodingDiff.ComputeEdits(oldText, newText);
        Assert.Equal(oldText, Undo(newText, edits));
        Assert.Contains(edits, e => e.RemovedLines == 1);
    }

    [Fact]
    public void Crlf()
    {
        var oldText = "a\r\nb\r\nc\r\n";
        var newText = "a\r\nx\r\ny\r\nc\r\n";
        Assert.Equal(oldText, Undo(newText, LiveCodingDiff.ComputeEdits(oldText, newText)));
    }

    [Fact]
    public void AleatorioEdicoesSempreReconstroemOTextoAntigo()
    {
        var words = new[] { "foo", "bar", "baz", "", "  x", "qux" };
        var random = new Random(12345);
        string Gen() => string.Join("\n", Enumerable.Range(0, random.Next(12)).Select(_ => words[random.Next(6)]));
        for (var k = 0; k < 300; k++)
        {
            var oldText = Gen();
            var newText = Gen();
            Assert.Equal(oldText, Undo(newText, LiveCodingDiff.ComputeEdits(oldText, newText)));
        }
    }

    [Fact]
    public void AcimaDoLimiteDeCelulasViraUmBloco()
    {
        // 2100 x 2100 linhas distintas > 4.000.000 células: um único bloco cobrindo o miolo.
        var oldText = string.Concat(Enumerable.Range(0, 2100).Select(i => $"a{i}\n"));
        var newText = string.Concat(Enumerable.Range(0, 2100).Select(i => $"b{i}\n"));
        var hunks = LiveCodingDiff.DiffLines(LiveCodingDiff.SplitLines(oldText), LiveCodingDiff.SplitLines(newText));
        Assert.Single(hunks);
        Assert.Equal(oldText, Undo(newText, LiveCodingDiff.ComputeEdits(oldText, newText)));
    }
}
