$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$root = Split-Path $PSScriptRoot
$image = [System.Drawing.Image]::FromFile((Join-Path $root 'assets/icon/icon-new.png'))
try {
    $targets = @{
        'assets/icon/icon.png' = 256
        'vscode/assets/icon/icon.png' = 256
        'vscode/media/icon.png' = 256
        'visualstudio/Everywhere/Resources/Icon.png' = 256
        'eclipse/icons/deepseek.png' = 256
        'eclipse/icons/deepseek_16.png' = 16
        'eclipse/icons/deepseek_16@2x.png' = 32
    }
    foreach ($target in $targets.GetEnumerator()) {
        $size = $target.Value
        $scale = $size / [Math]::Max($image.Width, $image.Height)
        $width = [int]($image.Width * $scale)
        $height = [int]($image.Height * $scale)
        $bitmap = [System.Drawing.Bitmap]::new($size, $size)
        $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
        try {
            $graphics.InterpolationMode = 'HighQualityBicubic'
            $graphics.PixelOffsetMode = 'HighQuality'
            $graphics.DrawImage($image, [int](($size-$width)/2), [int](($size-$height)/2), $width, $height)
            $bitmap.Save((Join-Path $root $target.Key), [System.Drawing.Imaging.ImageFormat]::Png)
        } finally {
            $graphics.Dispose()
            $bitmap.Dispose()
        }
    }
} finally {
    $image.Dispose()
}

function Export-Icon($source, $destination, $size) {
    $svg = [xml](Get-Content (Join-Path $root "assets/icon/$source.svg") -Raw)
    $svg.svg.width = "$size"
    $svg.svg.height = "$size"
    $svg.Save((Join-Path $root $destination))
}

foreach ($folder in 'assets/icon', 'vscode/assets/icon', 'vscode/media') {
    Export-Icon icon-new "$folder/cone_vs_code_colorido.svg" 512
    Export-Icon icon-bar-monocromatico-new "$folder/cone_vs_code_monocrom.svg" 512
}
Export-Icon icon-bar-monocromatico-new vscode/media/everywhere.svg 24
Export-Icon icon-bar-monocromatico-new eclipse/icons/toolWindow.svg 16
Export-Icon icon-bar-monocromatico-new intellij/src/main/resources/icons/toolWindow.svg 16
Export-Icon icon-new intellij/src/main/resources/META-INF/pluginIcon.svg 80