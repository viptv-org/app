"""Regenerate the synthetic fixtures used by the desktop runtime checks.

Needs an ffmpeg with libx265, eac3 and libx264; the output is committed so the
checks never need an encoder. The HLS, DASH, SRT and HDR fixtures live in
tools/linux-mpv.
"""
from pathlib import Path
import argparse
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "tools/playback-fixtures"


def run(command, cwd=None, ffmpeg="ffmpeg"):
    command = [ffmpeg, "-hide_banner", "-y", *command]
    print("+ " + " ".join(str(part) for part in command), flush=True)
    subprocess.run([str(part) for part in command], cwd=cwd, check=True)


def segment(pts_ms, kind, payload):
    header = b"PG" + struct.pack(">II", int(pts_ms * 90), int(pts_ms * 90)) + bytes([kind]) + len(payload).to_bytes(2, "big")
    return header + payload


def pgs(width, height, colour=(235, 128, 128, 255), start_ms=500, end_ms=2500):
    palette = bytearray([0x00, 0x00])
    palette += bytes([0x00, 0, 128, 128, 0])
    palette += bytes([0x01, *colour])
    rle = bytearray()
    for _ in range(height):
        remaining = width
        while remaining:
            run_length = min(remaining, 4095)
            if run_length > 0x3F:
                rle += bytes([0x00, 0xC0 | (run_length >> 8), run_length & 0xFF, 0x01])
            else:
                rle += bytes([0x00, 0x80 | run_length, 0x01])
            remaining -= run_length
        rle += b"\x00\x00"
    object_data = struct.pack(">HH", width, height) + bytes(rle)
    ods = struct.pack(">HBB", 0, 0, 0xC0) + len(object_data).to_bytes(3, "big") + bytes(object_data)
    pcs_show = struct.pack(">HHBHBBBB", width, height, 0x10, 0, 0x00, 0x00, 0x00, 1) + \
        struct.pack(">HBBHH", 0, 1, 0x00, 0, 0)
    pcs_clear = struct.pack(">HHBHBBBB", width, height, 0x10, 1, 0x00, 0x00, 0x00, 0)
    wds = struct.pack(">BBHHHH", 1, 1, 0, 0, width, height)
    return b"".join([
        segment(start_ms, 0x16, pcs_show),
        segment(start_ms, 0x17, wds),
        segment(start_ms, 0x14, bytes(palette)),
        segment(start_ms, 0x15, ods),
        segment(start_ms, 0x80, b""),
        segment(end_ms, 0x16, pcs_clear),
        segment(end_ms, 0x80, b""),
    ])


def _reverse8(value):
    return int(f"{value & 0xFF:08b}"[::-1], 2)


def _ham8(value):
    d1, d2, d3, d4 = [(value >> index) & 1 for index in range(4)]
    p1 = 1 ^ d1 ^ d3 ^ d4
    p2 = 1 ^ d1 ^ d2 ^ d4
    p3 = 1 ^ d1 ^ d2 ^ d3
    p4 = 1 ^ p1 ^ d1 ^ p2 ^ d2 ^ p3 ^ d3 ^ d4
    return p1 | (d1 << 1) | (p2 << 2) | (d2 << 3) | (p3 << 4) | (d3 << 5) | (p4 << 6) | (d4 << 7)


def _ham16(value):
    return bytes([_ham8(value & 0xF), _ham8((value >> 4) & 0xF)])


def _par8(value):
    value &= 0x7F
    if bin(value).count("1") % 2 == 0:
        value |= 0x80
    return value


def _teletext_line(magazine, packet, data):
    mag0 = 0 if magazine == 8 else magazine
    pmag = (packet << 3) | (mag0 & 7)
    line = bytearray(42)
    line[0:2] = _ham16(pmag)
    line[2:42] = bytes(data[:40]) + bytes([_par8(0x20)]) * (40 - min(len(data), 40))
    return bytes(_reverse8(value) for value in line)


def _teletext_page(page, rows):
    magazine = page >> 8
    header = bytearray(40)
    header[0:2] = _ham16(page & 0xFF)
    header[2:4] = _ham16(0)
    header[4] = _ham8(0)
    header[5] = _ham8(0x08)
    header[6] = _ham8(0x01)
    header[7] = _ham8(0)
    lines = [_teletext_line(magazine, 0, header)]
    for row_number in range(1, 25):
        text = rows.get(row_number, "")
        row = bytearray([_par8(0x20)] * 40)
        if text:
            row[0] = row[1] = _par8(0x0B)
            for index, character in enumerate(text):
                row[index + 2] = _par8(ord(character))
        lines.append(_teletext_line(magazine, row_number, row))
    blank = bytearray(40)
    blank[0:8] = _ham16(0x52) + _ham16(0) + _ham16(0) + _ham16(0)
    lines.append(_teletext_line(magazine, 0, blank))
    return lines


def _teletext_pes(lines, pts):
    units = bytearray([0x10])
    position = 0
    while len(units) < 1 + 31 * 46:
        line = lines[position] if position < len(lines) else lines[-1]
        position += 1
        units += bytes([0x02, 0x2C, 0x00, 0xE4]) + line
    pts &= (1 << 33) - 1
    pts_bytes = bytes([
        0x21 | ((pts >> 29) & 0x0E),
        (pts >> 22) & 0xFF,
        0x01 | ((pts >> 14) & 0xFE),
        (pts >> 7) & 0xFF,
        0x01 | ((pts << 1) & 0xFE),
    ])
    header = bytes([0, 0, 1, 0xBD]) + struct.pack(">H", 1466) + bytes([0x84, 0x80, 0x24]) + pts_bytes
    header += bytes([0xFF]) * 31
    pes = header + bytes(units)
    assert len(pes) == 1472
    return pes


def _ts_packets(pid, payload, counter, start):
    packets = []
    offset = 0
    first = True
    while offset < len(payload):
        chunk = payload[offset:offset + 184]
        offset += len(chunk)
        if len(chunk) < 184:
            stuff = 184 - len(chunk)
            adaptation = bytes([0]) if stuff == 1 else bytes([stuff - 1, 0]) + bytes([0xFF]) * (stuff - 2)
            control = 3
            body = adaptation + chunk
        else:
            control = 1
            body = chunk
        prefix = ((1 if first and start else 0) << 6) | ((pid >> 8) & 0x1F)
        packets.append(b"\x47" + bytes([prefix, pid & 0xFF, (control << 4) | (counter & 0x0F)]) + body)
        counter = (counter + 1) & 0x0F
        first = False
    return packets, counter


def _crc32(data):
    crc = 0xFFFFFFFF
    for byte in data:
        crc ^= byte << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7) & 0xFFFFFFFF if crc & 0x80000000 else (crc << 1) & 0xFFFFFFFF
    return crc


def _psi(table_id, extension, body):
    length = 5 + len(body) + 4
    section = bytes([table_id]) + struct.pack(">H", 0xB000 | length) + struct.pack(">H", extension)
    section += bytes([0xC1, 0, 0]) + body
    return section + struct.pack(">I", _crc32(section))


def _pat(pmt_pid):
    return _psi(0x00, 1, struct.pack(">HH", 1, 0xE000 | pmt_pid))


def _pmt(video_pid, teletext_pid, pcr_pid):
    descriptor = bytes([0x56, 5]) + b"eng" + bytes([(0x02 << 3) | 0, 0x88])
    body = struct.pack(">HH", 0xE000 | pcr_pid, 0xF000)
    body += bytes([0x1B, 0xE0 | (video_pid >> 8), video_pid & 0xFF, 0xF0, 0x00])
    body += bytes([0x06, 0xE0 | (teletext_pid >> 8), teletext_pid & 0xFF, 0xF0, len(descriptor)]) + descriptor
    return _psi(0x02, 1, body)



def _pcr_packet(pid, counter, base):
    base &= (1 << 33) - 1
    pcr = bytes([
        (base >> 25) & 0xFF, (base >> 17) & 0xFF, (base >> 9) & 0xFF, (base >> 1) & 0xFF,
        ((base & 1) << 7) | 0x7E, 0,
    ])
    adaptation = bytes([183, 0x10]) + pcr + bytes([0xFF]) * 176
    return b"\x47" + bytes([(pid >> 8) & 0x1F, pid & 0xFF, 0x20 | (counter & 0x0F)]) + adaptation

def _pts(payload):
    if payload[:3] != b"\x00\x00\x01" or len(payload) < 14 or not payload[7] & 0x80:
        return None
    data = payload[9:14]
    return ((data[0] >> 1) & 7) << 30 | (data[1] << 22) | ((data[2] >> 1) << 15) | (data[3] << 7) | (data[4] >> 1)


def teletext(ffmpeg, directory, seconds=3, fps=25):
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="viptv-teletext-") as temporary:
        base = Path(temporary) / "base.ts"
        run(["-f", "lavfi", "-i", f"color=c=black:size=320x180:rate={fps}:duration={seconds}",
             "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-bf", "0", "-g", str(fps),
             "-f", "mpegts", base], ffmpeg=ffmpeg)
        raw = base.read_bytes()
    packets = [raw[offset:offset + 188] for offset in range(0, len(raw), 188)]
    video_pid = next(((packet[1] & 0x1F) << 8) | packet[2] for packet in packets
                     if ((packet[1] & 0x1F) << 8) | packet[2] not in (0, 0x11, 0x1000))
    frames, current = [], []
    for packet in packets:
        pid = ((packet[1] & 0x1F) << 8) | packet[2]
        if pid != video_pid:
            continue
        if packet[1] & 0x40:
            if current:
                frames.append(current)
            current = [packet]
        else:
            current.append(packet)
    if current:
        frames.append(current)
    page = _teletext_page(0x888, {
        3: "VIPTV TELETEXT PAGE",
        8: "BLACK VIDEO WITH TELETEXT",
        12: "SUBTITLE CHECK",
    })
    pmt_pid, teletext_pid, pcr_pid = 0x1000, 0x200, 0x1FF
    pat, pmt = _pat(pmt_pid), _pmt(video_pid, teletext_pid, pcr_pid)
    counters = {}
    output = bytearray()

    def add_section(pid, section):
        payload = b"\x00" + section
        sent, counters[pid] = _ts_packets(pid, payload, counters.get(pid, 0), True)
        output.extend(b"".join(sent))

    def add_payload(pid, payload):
        sent, counters[pid] = _ts_packets(pid, payload, counters.get(pid, 0), True)
        output.extend(b"".join(sent))

    add_section(0, pat)
    add_section(pmt_pid, pmt)
    for index, group in enumerate(frames):
        first = group[0]
        offset = 4
        if (first[3] >> 4) & 2:
            offset += 1 + first[4]
        pts = _pts(first[offset:])
        if pts is None:
            pts = index * (90000 // fps)
        output.extend(_pcr_packet(pcr_pid, index, pts))
        output.extend(b"".join(group))
        if index % fps == 0:
            add_section(0, pat)
            add_section(pmt_pid, pmt)
        add_payload(teletext_pid, _teletext_pes(page, pts))
    (directory / "teletext.ts").write_bytes(bytes(output))


def build(directory):
    directory.mkdir(parents=True, exist_ok=True)
    source = ["-f", "lavfi", "-i", "testsrc2=size=320x180:rate=25", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000"]
    sup = directory / "captions.sup"
    sup.write_bytes(pgs(320, 180))
    video = directory / "video.h265.mkv"
    run([*source, "-t", "4", "-c:v", "libx265", "-preset", "veryfast", "-x265-params", "log-level=error",
         "-pix_fmt", "yuv420p", "-tag:v", "hvc1", "-c:a", "eac3", "-b:a", "96k", video])
    run(["-i", video, "-f", "sup", "-i", sup, "-map", "0:v", "-map", "0:a", "-map", "1:s",
         "-c", "copy", "-metadata:s:s:0", "language=eng", directory / "hevc-eac3-pgs.mkv"])
    for stale in (sup, video):
        stale.unlink()


def software_decoder_fixtures(directory):
    directory.mkdir(parents=True, exist_ok=True)
    captions = directory / "hi10-flac.srt"
    captions.write_text("1\n00:00:00,000 --> 00:00:02,000\nVIPTV local subtitle\n", encoding="utf-8")
    for name, codec, audio_options in (
        ("dts", "dca", ["-b:a", "768k"]),
        ("truehd", "truehd", []),
        ("flac", "flac", []),
        ("eac3", "eac3", ["-b:a", "192k"]),
    ):
        subtitle_input = ["-i", captions, "-map", "2:s", "-c:s", "srt", "-disposition:s:0", "default"] if name == "eac3" else []
        run(["-v", "error", "-f", "lavfi", "-i", "testsrc2=size=160x90:rate=20",
             "-f", "lavfi", "-i", "aevalsrc=0|0|0.25*sin(2*PI*440*t)|0|0|0:s=48000:c=5.1",
             *subtitle_input, "-map", "0:v", "-map", "1:a", "-t", "2",
             "-c:v", "libx264", "-profile:v", "high10", "-pix_fmt", "yuv420p10le", "-preset", "veryfast",
             "-threads", "1", "-c:a", codec, "-strict", "experimental", *audio_options,
             directory / f"hi10-{name}.mkv"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--teletext", action="store_true")
    parser.add_argument("--software-decoders", action="store_true")
    args = parser.parse_args()
    if args.software_decoders:
        software_decoder_fixtures(args.output)
    elif args.teletext:
        teletext("ffmpeg", args.output)
    else:
        build(args.output)
        teletext("ffmpeg", args.output)
        software_decoder_fixtures(args.output)
    for path in sorted(args.output.rglob("*")):
        if path.is_file():
            print(f"{path.relative_to(ROOT)} {path.stat().st_size}")


if __name__ == "__main__":
    main()
