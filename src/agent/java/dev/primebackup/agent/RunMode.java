/*
 * PrimeBackup Porting - Defines managed and attached operating modes.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

enum RunMode {
	MANAGED,
	ATTACHED;

	static RunMode parse(String value) {
		try {
			return valueOf(value == null ? "MANAGED" : value.toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException ignored) {
			return MANAGED;
		}
	}
}

