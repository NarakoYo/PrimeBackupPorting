/*
 * PrimeBackup Porting
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Applies saved appearance preferences before first paint to prevent theme flashes.
 */

(() => {
	let theme = "system";
	let reduceMotion = false;
	try {
		const savedTheme = localStorage.getItem("primebackup.theme");
		if (savedTheme === "light" || savedTheme === "dark" || savedTheme === "system") {
			theme = savedTheme;
		}
		reduceMotion = localStorage.getItem("primebackup.reduceMotion") === "true";
	} catch {
		// Storage can be unavailable in hardened browsers.
	}
	const resolved = theme === "dark"
		|| (theme === "system" && window.matchMedia?.("(prefers-color-scheme: dark)").matches)
		? "dark"
		: "light";
	document.documentElement.dataset.theme = resolved;
	if (reduceMotion) {
		document.documentElement.classList.add("reduce-motion");
	}
})();
