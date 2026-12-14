/*
 * PrimeBackup Porting - Defines bundled CPython, system Python, and experimental GraalPy runtime backends.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

enum RuntimeBackend {
	BUNDLED_CPYTHON,
	SYSTEM_PYTHON,
	GRAALPY;

	static RuntimeBackend parse(String value) {
		try {
			return valueOf(value == null ? "BUNDLED_CPYTHON" : value.toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException ignored) {
			return BUNDLED_CPYTHON;
		}
	}
}

