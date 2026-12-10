#!/usr/bin/env python3
"""Download the official Android emulator for local Fonado UI verification."""
import os
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parent.parent
sdk = root / '.toolchain/android-sdk'
env = dict(os.environ, JAVA_HOME=str(root / '.toolchain/jdk'))
subprocess.run([str(sdk / 'cmdline-tools/latest/bin/sdkmanager'), '--sdk_root=' + str(sdk),
                'emulator', 'system-images;android-36;google_apis;arm64-v8a'], env=env, check=True)
