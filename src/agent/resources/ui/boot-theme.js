/*
 * PrimeBackup Porting
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Applies saved appearance preferences before first paint to prevent theme flashes.
 */

(() => {
	const core = window.PrimeBackupTheme;
	if (!core) return;
	const preferences = core.readPreferences(window);
	const appearance = core.resolveAppearance(preferences);
	core.applyDocument(document.documentElement, appearance, preferences.reduceMotion);
})();
