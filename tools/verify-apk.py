#!/usr/bin/env python3
"""Check packaged native libraries for Android's 16 KB memory-page requirement."""
from pathlib import Path
import struct
import sys
import zipfile

path = Path(sys.argv[1] if len(sys.argv) > 1 else 'app/build/outputs/apk/debug/app-debug.apk')
checked = 0
with zipfile.ZipFile(path) as archive, path.open('rb') as raw:
    for entry in archive.infolist():
        if not entry.filename.startswith(('lib/arm64-v8a/', 'lib/x86_64/')) or not entry.filename.endswith('.so'):
            continue
        data = archive.read(entry)
        if data[:6] != b'\x7fELF\x02\x01':
            raise ValueError('Unexpected ELF format: ' + entry.filename)
        phoff, = struct.unpack_from('<Q', data, 32)
        size, count = struct.unpack_from('<HH', data, 54)
        for index in range(count):
            header = struct.unpack_from('<IIQQQQQQ', data, phoff + size * index)
            if header[0] == 1 and header[7] < 16384:
                raise ValueError('Native library needs 16 KB rebuild: ' + entry.filename)
        raw.seek(entry.header_offset + 26)
        name_size, extra_size = struct.unpack('<HH', raw.read(4))
        if entry.compress_type != zipfile.ZIP_STORED or (entry.header_offset + 30 + name_size + extra_size) % 16384:
            raise ValueError('Native library not 16 KB ZIP aligned: ' + entry.filename)
        checked += 1
if not checked:
    raise ValueError('No native SIP libraries found')
print(str(checked) + ' native libraries passed ELF and ZIP 16 KB alignment checks.')
