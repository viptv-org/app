@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

@JsFun("(text) => URL.createObjectURL(new Blob([text], {type:'text/vtt;charset=utf-8'}))")
internal external fun subtitleBlob(text: String): String

@JsFun("(url) => URL.revokeObjectURL(url)")
internal external fun revokeSubtitleBlob(url: String)

@JsFun("""(video, callback) => {
  if (video.requestVideoFrameCallback) { video.requestVideoFrameCallback(() => callback()); return; }
  // Chromium before 83 and Firefox before 132 lack requestVideoFrameCallback; a
  // decoded first frame still means the browser compositor is presenting, so watch
  // the media elements that fire once dimensions are known.
  let reported = false;
  const report = () => {
    if (reported || !(video.videoWidth > 0)) return;
    reported = true;
    video.removeEventListener('loadeddata', report);
    video.removeEventListener('playing', report);
    callback();
  };
  if (video.videoWidth > 0) { report(); return; }
  video.addEventListener('loadeddata', report);
  video.addEventListener('playing', report);
}""")
internal external fun observeBrowserFrame(video: org.w3c.dom.HTMLVideoElement, callback: () -> Unit)

// Snapped provider cues are lifted above the canvas toolbar; explicit WebVTT line settings stay the provider's.
@JsFun("(element, offset, line) => { for (const cue of Array.from(element.track.cues || [])) { if (cue.endTime <= offset) { element.track.removeCue(cue); continue; } cue.startTime = Math.max(0, cue.startTime - offset); cue.endTime -= offset; if (cue.line === 'auto') { cue.viptvLifted = true; cue.line = line; } } }")
internal external fun placeProviderCues(element: org.w3c.dom.HTMLTrackElement, offset: Double, line: Int)

// hls.js adds the cues of an embedded track as it loads them, so each one is lifted when it comes up.
@JsFun("""(video, line) => {
  const lift = (cues) => { for (const cue of Array.from(cues || [])) {
    if (cue.line === 'auto') cue.viptvLifted = true;
    if (cue.viptvLifted && cue.line !== video.viptvCueLine) cue.line = video.viptvCueLine;
  } };
  const follow = (track) => {
    lift(track.cues);
    if (track.viptvFollowed) return;
    track.viptvFollowed = true;
    track.addEventListener('cuechange', () => lift(track.activeCues));
  };
  if (video.viptvCueLine === undefined) video.textTracks.addEventListener('addtrack', (event) => follow(event.track));
  video.viptvCueLine = line;
  Array.from(video.textTracks).forEach(follow);
}""")
internal external fun liftCues(video: org.w3c.dom.HTMLVideoElement, line: Int)
