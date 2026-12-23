$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' } | Select-Object -First 1
function Await($operation, $type) {
    $task = $asTask.MakeGenericMethod($type).Invoke($null, @($operation))
    if (-not $task.Wait(10000)) { throw 'timed out' }
    $task.Result
}
$asStream = [IO.WindowsRuntimeStreamExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsStreamForRead' -and $_.GetParameters().Count -eq 1 } | Select-Object -First 1
function ReadStream($stream) {
    $copy = [IO.MemoryStream]::new()
    $asStream.Invoke($null, @($stream)).CopyTo($copy)
    [Convert]::ToBase64String($copy.ToArray())
}
$managerType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType=WindowsRuntime]
$propertiesType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties, Windows.Media.Control, ContentType=WindowsRuntime]
$streamType = [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType=WindowsRuntime]
$manager = Await ($managerType::RequestAsync()) $managerType
[Console]::Out.WriteLine('ready')
while ($null -ne ($line = [Console]::In.ReadLine())) {
    try {
        $session = $manager.GetSessions() | Where-Object { $_.SourceAppUserModelId -match 'java|viptv' } | Select-Object -First 1
        $name, $argument = $line -split ' ', 2
        if ($null -eq $session) { $answer = 'none' }
        elseif ($name -eq 'show') {
            $media = Await ($session.TryGetMediaPropertiesAsync()) $propertiesType
            $playback = $session.GetPlaybackInfo()
            $controls = $playback.Controls
            $timeline = $session.GetTimelineProperties()
            $offered = 'Play', 'Pause', 'Stop', 'Next', 'Previous', 'FastForward', 'Rewind', 'PlaybackPosition' | Where-Object { $controls."Is${_}Enabled" }
            $picture = ''
            if ($null -ne $media.Thumbnail) {
                $picture = ReadStream (Await ($media.Thumbnail.OpenReadAsync()) $streamType)
            }
            $answer = $media.Title, $media.Subtitle, $playback.PlaybackStatus, $playback.PlaybackType, ($offered -join ','),
                [long]$timeline.Position.TotalSeconds, [long]$timeline.EndTime.TotalSeconds, [long]$timeline.MaxSeekTime.TotalSeconds, $picture -join '|'
        }
        elseif ($name -eq 'TryChangePlaybackPositionAsync') { $answer = Await ($session.TryChangePlaybackPositionAsync([long]$argument)) ([bool]) }
        else { $answer = Await ($session.$name()) ([bool]) }
    } catch { $answer = 'failed ' + $_.Exception.Message }
    [Console]::Out.WriteLine($answer)
}
