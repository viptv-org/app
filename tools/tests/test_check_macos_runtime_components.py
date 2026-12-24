import importlib.util
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location("check_macos_runtime_components", Path(__file__).parents[1] / "check_macos_runtime_components.py")
checker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(checker)

DECODERS = """Decoders:
 V..... = Video
 A..... = Audio
 ------
 V....D h264                 H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (codec h264)
 A....D aac                  AAC (Advanced Audio Coding)
 S..... pgssub               HDMV Presentation Graphic Stream subtitles (codec hdmv_pgs_subtitle)
"""

DEMUXERS = """File formats:
 D. = Demuxing supported
 .E = Muxing supported
 --
  D   mov,mp4,m4a,3gp,3g2,mj2  QuickTime / MOV
  D   hls                      Apple HTTP Live Streaming
"""

PROTOCOLS = """Supported file protocols:
Input:
  file
  https
Output:
  file
  rtmp
"""

FILTERS = """Filters:
 T.. = Timeline support
 TSC acompressor    A->A       Audio compressor.
 ..C scale          V->V       Scale the input video size.
 ..C zscale         V->V       Apply resizing, colorspace and bit depth conversion.
"""

BSFS = """Bitstream filters:
aac_adtstoasc
extract_extradata
"""


class ComponentListingTest(unittest.TestCase):
    def test_names_skips_legends_headers_and_separators(self):
        self.assertEqual({"h264", "aac", "pgssub"}, checker.names(DECODERS))
        self.assertEqual({"mov", "mp4", "m4a", "3gp", "3g2", "mj2", "hls"}, checker.names(DEMUXERS))
        self.assertEqual({"file", "https", "rtmp"}, checker.names(PROTOCOLS))
        self.assertEqual({"acompressor", "scale", "zscale"}, checker.names(FILTERS))
        self.assertEqual({"aac_adtstoasc", "extract_extradata"}, checker.names(BSFS))

    def test_missing_components_are_reported(self):
        required = ("h264", "hevc", "pgssub")
        missing = checker.report("decoders", required, checker.names(DECODERS))
        self.assertEqual(["hevc"], missing)

    def test_teletext_decoder_is_shared_required(self):
        self.assertIn("libzvbi_teletextdec", checker.REQUIRED["decoders"])
        for platform in ("Windows", "Darwin", "Linux"):
            self.assertNotIn("libzvbi_teletextdec", checker.components.PLATFORM_REQUIRED[platform]["decoders"])

    def test_required_lists_only_name_known_components(self):
        for kind, required in checker.REQUIRED.items():
            self.assertIn(kind, checker.FLAGS)
            self.assertEqual(len(required), len(set(required)), kind)
            for name in required:
                self.assertRegex(name, checker.NAME, kind)


if __name__ == "__main__":
    unittest.main()
