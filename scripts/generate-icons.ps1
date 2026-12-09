param(
    [string]$Source = "D:\code\QQRobot\LuckyLillia\LuckyLillia.Bot\logo.jpg",
    [string]$ResDir = "$PSScriptRoot\..\app\src\main\res"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

Add-Type -AssemblyName System.Drawing

if (-not (Test-Path $Source)) {
    throw "Logo source not found: $Source"
}

$src = [System.Drawing.Image]::FromFile($Source)
try {
    # Center-crop logo to a square (favoring top-center slightly since logo is 543x612)
    $side = [Math]::Min($src.Width, $src.Height)
    $cropX = [int](($src.Width - $side) / 2)
    $cropY = [int](($src.Height - $side) / 3)

    function Save-ResizedPng {
        param(
            [string]$OutPath,
            [int]$Size,
            [double]$InsetRatio = 0.0,
            [bool]$CircleClip = $false
        )
        $dir = Split-Path -Parent $OutPath
        if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }

        $bmp = New-Object System.Drawing.Bitmap($Size, $Size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
        $g = [System.Drawing.Graphics]::FromImage($bmp)
        try {
            $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
            $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
            $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
            $g.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
            $g.Clear([System.Drawing.Color]::Transparent)

            $pad = [int][Math]::Round($Size * $InsetRatio)
            $drawSize = $Size - ($pad * 2)
            $destRect = New-Object System.Drawing.Rectangle($pad, $pad, $drawSize, $drawSize)
            $srcRect = New-Object System.Drawing.Rectangle($cropX, $cropY, $side, $side)

            if ($CircleClip) {
                $path = New-Object System.Drawing.Drawing2D.GraphicsPath
                $path.AddEllipse($destRect)
                $g.SetClip($path)
                $g.DrawImage($src, $destRect, $srcRect, [System.Drawing.GraphicsUnit]::Pixel)
                $path.Dispose()
            } else {
                $g.DrawImage($src, $destRect, $srcRect, [System.Drawing.GraphicsUnit]::Pixel)
            }

            $bmp.Save($OutPath, [System.Drawing.Imaging.ImageFormat]::Png)
        } finally {
            $g.Dispose()
            $bmp.Dispose()
        }
    }

    $densities = @{
        "mdpi"    = @{ legacy = 48;  adaptive = 108 }
        "hdpi"    = @{ legacy = 72;  adaptive = 162 }
        "xhdpi"   = @{ legacy = 96;  adaptive = 216 }
        "xxhdpi"  = @{ legacy = 144; adaptive = 324 }
        "xxxhdpi" = @{ legacy = 192; adaptive = 432 }
    }

    foreach ($density in $densities.Keys) {
        $d = $densities[$density]
        $dir = Join-Path $ResDir "mipmap-$density"
        # Legacy square (slight rounded-friendly full bleed) and round icons
        Save-ResizedPng -OutPath (Join-Path $dir "ic_launcher.png") -Size $d.legacy -InsetRatio 0.04 -CircleClip $false
        Save-ResizedPng -OutPath (Join-Path $dir "ic_launcher_round.png") -Size $d.legacy -InsetRatio 0.02 -CircleClip $true
        # Adaptive foreground: keep inside 66% safe zone (~18% inset) and circle-clipped cleanly
        Save-ResizedPng -OutPath (Join-Path $dir "ic_launcher_foreground.png") -Size $d.adaptive -InsetRatio 0.17 -CircleClip $true
    }

    # High-res square logo drawable for in-app Home placeholder UI
    Save-ResizedPng -OutPath (Join-Path $ResDir "drawable-nodpi\llbot_logo.png") -Size 384 -InsetRatio 0.0 -CircleClip $false

    Write-Output "Generated launcher icons and llbot_logo.png in $ResDir from $Source ($($src.Width)x$($src.Height))."
} finally {
    $src.Dispose()
}
