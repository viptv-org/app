@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

@JsFun("(text) => URL.createObjectURL(new Blob([text], {type:'text/vtt;charset=utf-8'}))")
internal external fun subtitleBlob(text: String): String

@JsFun("(url) => URL.revokeObjectURL(url)")
internal external fun revokeSubtitleBlob(url: String)

// A resume can show the frame at 0:00 before the player reaches its place.
@JsFun("""(video, callback) => {
  const shown = () => { if (video.seeking) video.addEventListener('seeked', shown, { once: true }); else callback(); };
  const watch = () => {
    if (video.requestVideoFrameCallback) { video.requestVideoFrameCallback(shown); return; }
    // Chromium before 83 and Firefox before 132 lack requestVideoFrameCallback; a
    // decoded first frame still means the browser compositor is presenting, so watch
    // the media elements that fire once dimensions are known.
    const decoded = () => {
      if (!(video.videoWidth > 0)) return;
      video.removeEventListener('loadeddata', decoded);
      video.removeEventListener('playing', decoded);
      shown();
    };
    video.addEventListener('loadeddata', decoded);
    video.addEventListener('playing', decoded);
  };
  if (video.readyState > 0) watch(); else video.addEventListener('loadedmetadata', watch, { once: true });
}""")
internal external fun observeBrowserFrame(video: org.w3c.dom.HTMLVideoElement, callback: () -> Unit)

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
