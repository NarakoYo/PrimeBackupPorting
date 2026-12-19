/*
 * PrimeBackup Porting - Shared appearance preferences, automatic holiday calendar, and pre-paint theme resolution.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

(function (root, factory) {
	const api = factory();
	if (typeof module === "object" && module.exports) module.exports = api;
	if (root) root.PrimeBackupTheme = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
	"use strict";

	const MODES = Object.freeze(["system", "light", "dark", "holiday"]);
	const STORAGE_KEYS = Object.freeze({
		mode: "primebackup.theme",
		holidayScheme: "primebackup.holidayScheme",
		holidayDismissed: "primebackup.holidayDismissed",
		reduceMotion: "primebackup.reduceMotion",
	});

	function normalizeMode(value) {
		return MODES.includes(value) ? value : "system";
	}

	function normalizeScheme(value) {
		return value === "light" || value === "dark" ? value : null;
	}

	function validDate(value) {
		const date = value instanceof Date ? new Date(value.getTime()) : new Date(value ?? Date.now());
		return Number.isNaN(date.getTime()) ? new Date() : date;
	}

	// The fifteen-day window is December 18 through January 1, inclusive, in local time.
	function isHolidaySeason(value) {
		const date = validDate(value);
		const month = date.getMonth() + 1;
		const day = date.getDate();
		return (month === 12 && day >= 18) || (month === 1 && day === 1);
	}

	function seasonKey(value) {
		const date = validDate(value);
		const year = date.getMonth() === 0 ? date.getFullYear() - 1 : date.getFullYear();
		return String(year);
	}

	function nextHolidayTransition(value) {
		const date = validDate(value);
		const year = date.getFullYear();
		const month = date.getMonth();
		if (month === 0 && date.getDate() === 1) {
			return new Date(year, 0, 2, 0, 0, 0, 0);
		}
		if (month === 11 && date.getDate() >= 18) {
			return new Date(year + 1, 0, 2, 0, 0, 0, 0);
		}
		const start = new Date(year, 11, 18, 0, 0, 0, 0);
		return date < start ? start : new Date(year + 1, 11, 18, 0, 0, 0, 0);
	}

	function systemPrefersDark(view) {
		try {
			return Boolean(view?.matchMedia?.("(prefers-color-scheme: dark)")?.matches);
		} catch {
			return false;
		}
	}

	function readPreferences(view) {
		let mode = "system";
		let holidayScheme = null;
		let holidayDismissed = "";
		let reduceMotion = false;
		try {
			const storage = view?.localStorage;
			mode = normalizeMode(storage?.getItem(STORAGE_KEYS.mode));
			holidayScheme = normalizeScheme(storage?.getItem(STORAGE_KEYS.holidayScheme));
			holidayDismissed = storage?.getItem(STORAGE_KEYS.holidayDismissed) || "";
			reduceMotion = storage?.getItem(STORAGE_KEYS.reduceMotion) === "true";
		} catch {
			// Storage can be unavailable in hardened browsers.
		}
		return {
			mode,
			holidayScheme,
			holidayDismissed,
			reduceMotion,
			prefersDark: systemPrefersDark(view),
		};
	}

	function resolveAppearance(input, date) {
		const options = input && typeof input === "object" ? input : {};
		const mode = normalizeMode(options.mode);
		const holidayScheme = normalizeScheme(options.holidayScheme);
		const resolvedDate = validDate(options.date ?? date);
		const prefersDark = Boolean(options.prefersDark);
		const season = seasonKey(resolvedDate);
		const dismissedSeason = String(options.holidayDismissed || "");
		const seasonal = isHolidaySeason(resolvedDate) && dismissedSeason !== season;
		const holiday = mode === "holiday" || seasonal;
		const systemTheme = prefersDark ? "dark" : "light";
		const baseTheme = holiday && holidayScheme
			? holidayScheme
			: mode === "light"
				? "light"
				: mode === "dark"
					? "dark"
					: systemTheme;
		return {
			mode,
			theme: baseTheme,
			holiday,
			holidaySource: mode === "holiday" ? "manual" : holiday ? "seasonal" : "off",
			seasonal,
			seasonKey: season,
			date: resolvedDate,
			nextTransition: nextHolidayTransition(resolvedDate),
		};
	}

	function applyDocument(element, appearance, reduceMotion) {
		if (!element) return;
		element.dataset.theme = appearance?.theme === "dark" ? "dark" : "light";
		element.dataset.holiday = appearance?.holiday ? "true" : "false";
		element.dataset.holidaySource = appearance?.holidaySource || "off";
		if (typeof reduceMotion === "boolean") {
			element.classList.toggle("reduce-motion", reduceMotion);
		}
	}

	function writeMode(view, value) {
		const mode = normalizeMode(value);
		try {
			const storage = view?.localStorage;
			if (mode === "system") {
				storage?.removeItem(STORAGE_KEYS.mode);
			} else {
				storage?.setItem(STORAGE_KEYS.mode, mode);
			}
		} catch {
			// Theme still applies for this page session.
		}
		return mode;
	}

	function writeHolidayScheme(view, value) {
		const scheme = normalizeScheme(value);
		try {
			const storage = view?.localStorage;
			if (scheme) {
				storage?.setItem(STORAGE_KEYS.holidayScheme, scheme);
			} else {
				storage?.removeItem(STORAGE_KEYS.holidayScheme);
			}
		} catch {
			// Theme still applies for this page session.
		}
		return scheme;
	}

	function writeHolidayDismissed(view, value) {
		const season = value == null ? "" : String(value).trim();
		try {
			const storage = view?.localStorage;
			if (season) {
				storage?.setItem(STORAGE_KEYS.holidayDismissed, season);
			} else {
				storage?.removeItem(STORAGE_KEYS.holidayDismissed);
			}
		} catch {
			// Appearance still applies for this page session.
		}
		return season;
	}

	return Object.freeze({
		MODES,
		STORAGE_KEYS,
		normalizeMode,
		normalizeScheme,
		isHolidaySeason,
		seasonKey,
		nextHolidayTransition,
		systemPrefersDark,
		readPreferences,
		resolveAppearance,
		applyDocument,
		writeMode,
		writeHolidayScheme,
		writeHolidayDismissed,
	});
});
