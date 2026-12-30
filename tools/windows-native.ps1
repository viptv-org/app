$ErrorActionPreference = 'Stop'
$build = (Resolve-Path "$PSScriptRoot/../composeApp/build").Path
$inputDir = Join-Path $build 'native-image-input'
$jar = (Resolve-Path "$inputDir/viptv.jar").Path
$config = (Resolve-Path "$inputDir/VIPTV.cfg").Path
$main = 'org.viptv.app.MainKt'
$stage = (New-Item -ItemType Directory (Join-Path $build "native-image-$PID")).FullName
$output = Join-Path $build 'native-image'
New-Item -ItemType Directory "$stage/out", "$stage/trace" | Out-Null

function Trace-App($id, $entryPoint = $main) {
    java "-agentlib:native-image-agent=config-output-dir=$stage/trace/$id" "-Djava.awt.headless=false" --enable-native-access=ALL-UNNAMED -cp ".;$jar" $entryPoint
    if ($LASTEXITCODE) { throw "Native Image tracing failed for $id ($LASTEXITCODE)" }
}

Push-Location $stage
try {
    $env:VIPTV_ENGINE_SMOKE_TEST = '1'
    Trace-App engine
    Remove-Item Env:VIPTV_ENGINE_SMOKE_TEST
    $env:VIPTV_MPV_SMOKE_TEST = "$stage/mpv.txt"
    Trace-App mpv
    Remove-Item Env:VIPTV_MPV_SMOKE_TEST
    $env:VIPTV_TORRENT_SMOKE_TEST = "$stage/torrent.txt"
    Trace-App torrent
    Remove-Item Env:VIPTV_TORRENT_SMOKE_TEST
    javac -proc:none -cp $jar -d . "$PSScriptRoot/WindowTrace.java"
    if ($LASTEXITCODE) { throw 'Window tracer compilation failed' }
    $env:SKIKO_RENDER_API = 'SOFTWARE'
    Trace-App ui WindowTrace
    Remove-Item Env:SKIKO_RENDER_API
    Trace-App gpu WindowTrace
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
