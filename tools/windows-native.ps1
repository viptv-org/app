$ErrorActionPreference = 'Stop'
$build = (Resolve-Path "$PSScriptRoot/../composeApp/build").Path
$inputDir = Join-Path $build 'native-image-input'
$jar = (Resolve-Path "$inputDir/viptv.jar").Path
$config = (Resolve-Path "$inputDir/VIPTV.cfg").Path
$main = 'org.viptv.app.MainKt'
$stage = (New-Item -ItemType Directory (Join-Path $build "native-image-$PID")).FullName
$output = Join-Path $build 'native-image'
New-Item -ItemType Directory "$stage/out", "$stage/trace" | Out-Null

function Trace-App($id, $variable, $value, $entryPoint = $main) {
    $before = Get-Item -LiteralPath "Env:$variable" -ErrorAction SilentlyContinue
    try {
        if ($null -eq $value) {
            Remove-Item -LiteralPath "Env:$variable" -ErrorAction SilentlyContinue
        } else {
            Set-Item -LiteralPath "Env:$variable" -Value $value
        }
        java "-agentlib:native-image-agent=config-output-dir=$stage/trace/$id" "-Djava.awt.headless=false" --enable-native-access=ALL-UNNAMED -cp ".;$jar" $entryPoint
        if ($LASTEXITCODE) { throw "Native Image tracing failed for $id ($LASTEXITCODE)" }
    } finally {
        if ($null -eq $before) {
            Remove-Item -LiteralPath "Env:$variable" -ErrorAction SilentlyContinue
        } else {
            Set-Item -LiteralPath "Env:$variable" -Value $before.Value
        }
    }
}

Push-Location $stage
try {
    Trace-App engine VIPTV_ENGINE_SMOKE_TEST '1'
    Trace-App mpv VIPTV_MPV_SMOKE_TEST "$stage/mpv.txt"
    Trace-App torrent VIPTV_TORRENT_SMOKE_TEST "$stage/torrent.txt"
    javac -proc:none -cp $jar -d . "$PSScriptRoot/WindowTrace.java"
    if ($LASTEXITCODE) { throw 'Window tracer compilation failed' }
    Trace-App ui SKIKO_RENDER_API 'SOFTWARE' WindowTrace
    Trace-App gpu SKIKO_RENDER_API $null WindowTrace
    $dirs = (Get-ChildItem trace -Directory).FullName -join ','
    native-image.cmd --no-fallback -Os -march=compatibility --parallelism=4 -J-Xmx8g `
        "-Djava.awt.headless=false" --enable-native-access=ALL-UNNAMED `
        "-H:ConfigurationFileDirectories=$dirs" -cp "$inputDir;$jar" -o out/VIPTV $main
    if ($LASTEXITCODE) { throw 'Native Image failed' }
    editbin /SUBSYSTEM:WINDOWS out\VIPTV.exe
    if ($LASTEXITCODE) { throw 'GUI subsystem failed' }
    New-Item -ItemType Directory out/bin, out/app | Out-Null
    Copy-Item "$env:JAVA_HOME/bin/jawt.dll" out/bin/
    Copy-Item $config out/app/
    if (Test-Path $output) { Remove-Item -Recurse -Force $output }
    Move-Item out $output
} finally {
    Pop-Location
    Remove-Item -Recurse -Force $stage
}
