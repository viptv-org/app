# Android audio decoding

This module contains AndroidX Media3's FFmpeg audio extension at 1.11.1, pinned to
8c6678b657ede1e7883fc164ef73ed483c7796c3. Java/JNI source hashes are in upstream.json.
The experimental video renderer is retained as upstream source but excluded from compilation.

The native libraries contain FFmpeg 6.0.1 with fourteen audio decoders, no software
video decoders, and no GPL/nonfree configuration. native.json records the archive hash,
NDK/API versions, decoder set, 16 KiB page alignment and the three binary hashes.
The source and native libraries retain their Apache 2.0/LGPL 2.1 notices in packaged assets.

Android's player factory runs this audio extension after the platform renderers. The
platform path comes first: MediaCodec decodes the codec when the device has a decoder,
and the sink bitstreams AC3/E-AC3 (Atmos included), DTS and TrueHD when the output
reports the encoding over HDMI/ARC/eARC. The extension only handles a codec the device
can neither decode nor pass through. Video remains MediaCodec/SurfaceView.

Passthrough needs 1x speed and full volume. At any other speed or volume, or after the
output refuses the encoded track, `Media3PassthroughSink` reports encoded formats as
unsupported and the player selects tracks again, so the audio is decoded to PCM. A
refusal lasts for that playback session.

The playback diagnostics line carries `audio_decoder`, `audio_sink_format` and
`audio_passthrough`. tools/qa_16k_format_run.py passes on a platform decoder, a
passthrough sink or this extension, whichever the device uses for the fixture.
Physical Onn 4K Pro QA confirmed Amlogic hardware AVC video and 59.99–60.00 compositor
FPS at 1920×1080p60 with zero reported decoder drops.

The rebuild source is tools/build_media3_audio.py; integrity and APK verification are in
tools/check_media3_audio.py. Native static archives and JNI source remain available for relinking.
