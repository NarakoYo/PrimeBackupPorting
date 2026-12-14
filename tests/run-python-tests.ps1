# PrimeBackup Porting - Runs the Python Bridge test suite with the configured interpreter.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

$ErrorActionPreference = 'Stop'
py -3.13 -m unittest discover -s tests -p 'test_*.py' -v

