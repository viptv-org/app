$ErrorActionPreference = 'Stop'
$stage = Join-Path $env:RUNNER_TEMP 'vip'
New-Item -Type Directory $stage, "$stage\out", "$stage\meta", "$stage\trace" | Out-Null
Copy-Item composeApp/graalvm/* "$stage\meta" -Recurse
$out = (New-Item -Type Directory native-out).FullName
Set-Location $stage
Invoke-WebRequest 'https://github.com/viptv-org/app/releases/download/prerelease-2026-12-29-2e50108/viptv-desktop-windows-x64-0.1.5401%2B2e50108.msi' -OutFile input.msi
if ((Get-FileHash input.msi).Hash -ne '6bc6948c57728b81ff49a63476ff3c628d955d90f27c70824280eccd5e29d707') { throw 'Wrong release digest' }
$setup = Start-Process msiexec.exe -ArgumentList "/a $stage\input.msi /qn TARGETDIR=$stage\unpack" -PassThru -Wait
if ($setup.ExitCode) { throw "Extract failed $($setup.ExitCode)" }
$cfg = Get-ChildItem unpack -Recurse -Filter VIPTV.cfg | Select-Object -First 1
$app = $cfg.Directory.FullName
$jars = @(Get-ChildItem "$app\*.jar")
if (!$jars.Count) { throw 'No Windows jars' }
Write-Host "$app - $($jars.Count) jars"
$skiko = Get-ChildItem unpack -Recurse -Filter 'skiko-windows-x64.dll' | Select-Object -First 1
Get-ChildItem unpack -Recurse -Filter '*skiko*' | ForEach-Object { Write-Host $_.Name }
if ($skiko) {
  Copy-Item $skiko.FullName .
  Copy-Item "$app\icudtl.dat" .
  (Get-FileHash $skiko.FullName).Hash.ToLower() | Set-Content -NoNewline skiko-windows-x64.dll.sha256
  jar cf "$app\skiko-runtime.jar" skiko-windows-x64.dll skiko-windows-x64.dll.sha256 icudtl.dat
}
$cp = (Get-ChildItem "$app\*.jar").FullName -join ';'
$main = 'org.viptv.app.MainKt'
$env:SKIKO_RENDER_API = 'SOFTWARE'
function Trace-App($id) {
  java "-agentlib:native-image-agent=config-output-dir=$stage\trace\$id" --enable-native-access=ALL-UNNAMED -cp "$app\*" $main
  if ($LASTEXITCODE) { throw "Trace $id failed" }
}
$env:VIPTV_ENGINE_SMOKE_TEST = '1'
Trace-App engine
Remove-Item Env:VIPTV_ENGINE_SMOKE_TEST
$env:VIPTV_MPV_SMOKE_TEST = "$stage\mpv.txt"
Trace-App mpv
Remove-Item Env:VIPTV_MPV_SMOKE_TEST
@'
public class WindowTrace {
 public static void main(String[] args) throws Exception {
  new Thread(() -> {
   for(int i=0;i<75;i++) {
   try {Thread.sleep(1000);}catch(Exception e){}
   if(i<10)continue;
   for(java.awt.Window w:java.awt.Window.getWindows()) if(w.isShowing()) System.exit(0);
   }
   Thread.getAllStackTraces().forEach((t,st)->{System.out.println(t.getName()); for(var f:st)System.out.println(f);});
   System.exit(2);
  }).start();
  org.viptv.app.MainKt.main();
 }
}
'@ | Set-Content WindowTrace.java
javac -proc:none -cp "$app\*" WindowTrace.java
java "-Djava.awt.headless=false" "-Dskiko.library.path=$app" "-agentlib:native-image-agent=config-output-dir=$stage\trace\ui" --enable-native-access=ALL-UNNAMED -cp ".;$app\*" WindowTrace
Write-Host "Window trace exit $LASTEXITCODE"
Remove-Item Env:SKIKO_RENDER_API
java "-Djava.awt.headless=false" "-Dskiko.library.path=$app" "-agentlib:native-image-agent=config-output-dir=$stage\trace\gpu" --enable-native-access=ALL-UNNAMED -cp ".;$app\*" WindowTrace
Write-Host "GPU trace exit $LASTEXITCODE"
if ($LASTEXITCODE -and $LASTEXITCODE -ne 2) { throw 'JVM window trace failed' }
$global:LASTEXITCODE = 0
@'
{"resources":[{"glob":"icudtl.dat"},{"glob":"*.dll"},{"glob":"*.dll.sha256"},{"glob":"**/*.dll"},{"glob":"mpv-runtime/**"},{"glob":"torrent-runtime/**"},{"glob":"win32-x86-64/**"},{"glob":"windows-x86-64/**"}]}
'@ | Set-Content reachability-metadata.json
$dirs = @($stage,"$stage\meta\agent","$stage\meta\payload","$stage\trace\ui","$stage\trace\gpu","$stage\trace\engine","$stage\trace\mpv") -join ','
@"
--no-fallback
-Ob
-march=compatibility
--parallelism=4
-J-Xmx8g
-Djava.awt.headless=false
-Dviptv.version.code=6401
-Dviptv.version.name=0.1.5401+2e50108
--enable-native-access=ALL-UNNAMED
-H:ConfigurationFileDirectories=$($dirs.Replace('\','/'))
-cp
"$($cp.Replace('\','/'))"
-o
out/VIPTV
$main
"@ | Set-Content native.args
native-image.cmd '@native.args'
if ($LASTEXITCODE) { throw 'Native Image failed' }
New-Item -Type Directory out/bin | Out-Null
Copy-Item "$env:JAVA_HOME\bin\jawt.dll" out/bin/
$env:VIPTV_ENGINE_SMOKE_TEST = '1'
& .\out\VIPTV.exe
if ($LASTEXITCODE) { throw 'Native engine failed' }
Remove-Item Env:VIPTV_ENGINE_SMOKE_TEST
$env:VIPTV_MPV_SMOKE_TEST = "$stage\native-mpv.txt"
& .\out\VIPTV.exe
if ($LASTEXITCODE -or !(Test-Path native-mpv.txt)) { throw 'Native playback failed' }
Remove-Item Env:VIPTV_MPV_SMOKE_TEST
Copy-Item "$app\icudtl.dat" out/
Copy-Item "$app\skiko-windows-x64.dll" out/
Copy-Item "$app\skiko-windows-x64.dll.sha256" out/
Copy-Item -Recurse out "$env:RUNNER_TEMP\native-diagnostics"
function Confirm-Window($mode) {
  $p = Start-Process "$stage\out\VIPTV.exe" -PassThru -RedirectStandardError "$mode.err" -RedirectStandardOutput "$mode.log"
  for ($n=0; $n -lt 35; $n++) {
    Start-Sleep 1
    $p.Refresh()
    if ($p.HasExited) {break}
    if ($p.MainWindowHandle -ne 0 -and $n -gt 6) {break}
  }
  Get-Content "$mode.err","$mode.log" -Tail 80 | Out-Host
  if ($p.HasExited) {Write-Host "Exit $($p.ExitCode)";return $false}
  $ok = $p.MainWindowHandle -ne 0
  $p.CloseMainWindow() | Out-Null
  if (!$p.WaitForExit(6000)) { $p.Kill() }
  return $ok
}
if (!(Confirm-Window default)) {
  $env:SKIKO_RENDER_API = 'SOFTWARE'
  Confirm-Window software | Out-Host
  throw 'Native window failed'
}
editbin /SUBSYSTEM:WINDOWS out\VIPTV.exe
if ($LASTEXITCODE) { throw 'GUI subsystem failed' }
if (!(Confirm-Window gui)) {throw 'GUI window failed'}
if (!(Test-Path "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe")) { choco install innosetup -y --no-progress }
@"
[Setup]
AppId=VIPTVNativePreview
AppName=VIPTV Native
AppVersion=0.1.5401
DefaultDirName={localappdata}\Programs\VIPTV Native
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
OutputDir=$out
OutputBaseFilename=VIPTV-Native-Windows-x64
Compression=zip
[Files]
Source: "out\*"; DestDir: "{app}"; Flags: recursesubdirs
[Icons]
Name: "{userprograms}\VIPTV Native"; Filename: "{app}\VIPTV.exe"
"@ | Set-Content package.iss
& "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe" package.iss
if ($LASTEXITCODE) { throw 'Installer creation failed' }
