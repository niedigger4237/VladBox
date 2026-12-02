#!/usr/bin/env python3
"""Match the Android SRS envelope policy; not a semantic rule parser."""
import pathlib
import sys
import zlib

MAX_FILE = 32 * 1024 * 1024
MAX_EXPANDED = 64 * 1024 * 1024

def valid(path, expanded_limit=MAX_EXPANDED):
    try:
        with path.open("rb") as stream:
            header = stream.read(4)
            if len(header) != 4 or header[:3] != b"SRS" or header[3] not in range(1, 6):
                return False
            decoder = zlib.decompressobj()
            total_in, total_out = 4, 0
            while not decoder.eof:
                chunk = stream.read(8192)
                if not chunk:
                    return False
                total_in += len(chunk)
                if total_in > MAX_FILE:
                    return False
                while chunk:
                    output = decoder.decompress(chunk, 8192)
                    total_out += len(output)
                    if total_out > expanded_limit or decoder.unused_data:
                        return False
                    tail = decoder.unconsumed_tail
                    if not output and tail == chunk:
                        return False
                    chunk = tail
            return total_out > 0 and not decoder.unused_data and not stream.read(1)
    except (OSError, zlib.error):
        return False

def self_test():
    import tempfile
    with tempfile.TemporaryDirectory() as directory:
        path = pathlib.Path(directory) / "test.srs"
        payload = b"SRS\x05" + zlib.compress(b"abc")
        for content, expected in [
            (payload, True), (payload[:-1], False), (payload + b"x", False),
            (b"SRS\x06" + payload[4:], False), (b"SRS\x00" + payload[4:], False),
            (payload[:-1] + bytes([payload[-1] ^ 1]), False),
            (b"SRS\x05" + zlib.compress(b""), False),
        ]:
            path.write_bytes(content)
            assert valid(path) == expected, repr(content)
        path.write_bytes(b"SRS\x05" + zlib.compress(b"x" * 16384))
        assert valid(path, 16384)
        assert not valid(path, 16383)
    print("SRS envelope regression passed")

if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    else:
        files = [pathlib.Path(arg) for arg in sys.argv[1:]]
        if not files:
            sys.exit("No SRS files to validate")
        for file in files:
            if not valid(file):
                sys.exit(f"Invalid or unsupported SRS: {file.name}")
        print(f"Validated {len(files)} SRS envelopes")
