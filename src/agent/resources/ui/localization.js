/*
 * PrimeBackup Porting - Runtime localization loader, exact/pattern text translator, and mutation observer.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

(function () {
	"use strict";

	const state = {
		bundle: null,
		text: new Map(),
		messages: new Map(),
		patterns: [],
		initialized: false,
		initPromise: null,
		observer: null,
		applying: false,
		scheduled: 0,
		pendingRecords: [],
	};
	const textOriginals = new WeakMap();
	const attributeOriginals = new WeakMap();
	const translatableAttributes = ["placeholder", "title", "aria-label", "alt"];
	const idBindingAttributes = [
		"data-i18n",
		"data-i18n-placeholder",
		"data-i18n-title",
		"data-i18n-aria-label",
		"data-i18n-alt",
	];
	const idAttributeMap = [
		["data-i18n-placeholder", "placeholder"],
		["data-i18n-title", "title"],
		["data-i18n-aria-label", "aria-label"],
		["data-i18n-alt", "alt"],
	];
	const idSelector = idBindingAttributes
		.map((attribute) => `[${attribute}]`)
		.join(", ");
	const skippedSelector = "script, style, code, pre, textarea, [data-no-localize], .notranslate";

	function normalizeBundle(bundle) {
		state.bundle = bundle || null;
		state.text = new Map(
			Object.entries(bundle?.text && typeof bundle.text === "object" ? bundle.text : {})
				.map(([key, value]) => [String(key), String(value)]),
		);
		state.messages = new Map(
			Object.entries(bundle?.messages && typeof bundle.messages === "object" ? bundle.messages : {})
				.map(([key, value]) => [String(key), String(value)]),
		);
		state.patterns = (Array.isArray(bundle?.patterns) ? bundle.patterns : [])
			.map((rule) => {
				try {
					const flags = String(rule.flags || "").replace(/[^ims]/g, "");
					return {
						regex: new RegExp(String(rule.pattern || ""), flags),
						replacement: String(rule.replacement ?? ""),
					};
				} catch {
					return null;
				}
			})
			.filter(Boolean);
	}

	function translateText(input) {
		const original = String(input ?? "");
		if (!original || (!state.text.size && !state.patterns.length)) return original;
		const leading = original.match(/^\s*/)?.[0] || "";
		const trailing = original.match(/\s*$/)?.[0] || "";
		const core = original.trim();
		if (!core) return original;
		let translated;
		if (state.text.has(core)) {
			translated = state.text.get(core);
		} else {
			translated = core;
			for (const rule of state.patterns) {
				rule.regex.lastIndex = 0;
				if (rule.regex.test(translated)) {
					rule.regex.lastIndex = 0;
					translated = translated.replace(rule.regex, rule.replacement);
				}
			}
		}
		return leading + translated + trailing;
	}

	function interpolate(template, variables) {
		if (!variables || typeof variables !== "object") return template;
		return String(template).replace(/\{([A-Za-z0-9_]+)\}/g, (match, name) => (
			Object.prototype.hasOwnProperty.call(variables, name) ? String(variables[name]) : match
		));
	}

	function t(key, variables, fallback) {
		const template = state.messages.has(String(key))
			? state.messages.get(String(key))
			: String(fallback ?? key);
		return interpolate(template, variables);
	}

	function has(key) {
		return state.messages.has(String(key));
	}

	function shouldSkip(parent) {
		return Boolean(parent?.closest?.(skippedSelector));
	}

	function elementVariables(element) {
		const raw = element?.dataset?.i18nVars;
		if (!raw) return null;
		try {
			const parsed = JSON.parse(raw);
			return parsed && typeof parsed === "object" ? parsed : null;
		} catch {
			return null;
		}
	}

	function applyIdToElement(element) {
		if (!element?.matches) return;
		const variables = elementVariables(element);
		if (element.matches("[data-i18n]")) {
			const key = element.getAttribute("data-i18n");
			if (key) {
				const translated = t(key, variables, element.textContent);
				if (element.textContent !== translated) element.textContent = translated;
			}
		}
		for (const [selectorAttribute, targetAttribute] of idAttributeMap) {
			const key = element.getAttribute(selectorAttribute);
			if (!key) continue;
			const translated = t(key, variables, element.getAttribute(targetAttribute) || "");
			if (element.getAttribute(targetAttribute) !== translated) {
				element.setAttribute(targetAttribute, translated);
			}
		}
	}

	function applyIdTranslations(root) {
		if (!root) return;
		if (root.nodeType === Node.ELEMENT_NODE) applyIdToElement(root);
		root.querySelectorAll?.(idSelector).forEach(applyIdToElement);
	}

	function legacyEnabled() {
		return state.text.size > 0 || state.patterns.length > 0;
	}

	function translateTextNode(node) {
		const current = node.nodeValue || "";
		if (!current.trim() || shouldSkip(node.parentElement)) return;
		const previous = textOriginals.get(node);
		const original = !previous || current !== previous.translated
			? current
			: previous.original;
		const translated = translateText(original);
		textOriginals.set(node, { original, translated });
		if (current !== translated) node.nodeValue = translated;
	}

	function translateAttributes(element) {
		const currentState = attributeOriginals.get(element) || {};
		for (const attribute of translatableAttributes) {
			const current = element.getAttribute(attribute);
			if (current === null || current === "") continue;
			const previous = currentState[attribute];
			const original = !previous || current !== previous.translated
				? current
				: previous.original;
			const translated = translateText(original);
			currentState[attribute] = { original, translated };
			if (current !== translated) element.setAttribute(attribute, translated);
		}
		attributeOriginals.set(element, currentState);
	}

	function applyLocalization() {
		if (!document.body) return;
		const observer = state.observer;
		state.applying = true;
		try {
			document.documentElement.lang = state.bundle?.htmlLang
				|| String(state.bundle?.locale || "zh_cn").replace(/_/g, "-");
			applyIdTranslations(document.body);
			if (legacyEnabled()) {
				translateAttributes(document.body);
				const elements = document.body.querySelectorAll("*");
				for (const element of elements) translateAttributes(element);
				const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
				let node;
				while ((node = walker.nextNode())) translateTextNode(node);
			}
			observer?.takeRecords();
		} finally {
			state.applying = false;
		}
	}

	function processNode(node) {
		if (!node || !node.isConnected) return;
		if (node.nodeType === Node.TEXT_NODE) {
			if (legacyEnabled()) translateTextNode(node);
			return;
		}
		if (node.nodeType !== Node.ELEMENT_NODE) return;
		applyIdTranslations(node);
		if (!legacyEnabled() || shouldSkip(node)) return;
		translateAttributes(node);
		node.querySelectorAll?.("*").forEach(translateAttributes);
		const walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT);
		let textNode;
		while ((textNode = walker.nextNode())) translateTextNode(textNode);
	}

	function flushMutations() {
		const records = state.pendingRecords.splice(0);
		if (!records.length || !document.body) return;
		const observer = state.observer;
		state.applying = true;
		try {
			for (const record of records) {
				if (record.type === "childList") {
					for (const node of record.addedNodes) processNode(node);
				} else if (record.type === "characterData") {
					if (legacyEnabled()) translateTextNode(record.target);
				} else if (record.type === "attributes") {
					processNode(record.target);
				}
			}
			observer?.takeRecords();
		} finally {
			state.applying = false;
		}
	}

	function scheduleApply() {
		if (state.applying || state.scheduled) return;
		state.scheduled = window.setTimeout(() => {
			state.scheduled = 0;
			flushMutations();
		}, 20);
	}

	function observeDom() {
		if (state.observer || !document.documentElement || !("MutationObserver" in window)) return;
		state.observer = new MutationObserver((records) => {
			if (state.applying) return;
			state.pendingRecords.push(...records);
			scheduleApply();
		});
		state.observer.observe(document.documentElement, {
			subtree: true,
			childList: true,
			characterData: true,
			attributes: true,
			attributeFilter: [...translatableAttributes, ...idBindingAttributes],
		});
	}

	async function fetchBundle() {
		const response = await fetch(`/api/v1/localization?t=${Date.now()}`, {
			cache: "no-store",
			credentials: "same-origin",
			headers: { Accept: "application/json" },
		});
		if (!response.ok) throw new Error(`localization HTTP ${response.status}`);
		return response.json();
	}

	async function init() {
		if (state.initialized) return state.bundle;
		if (state.initPromise) return state.initPromise;
		state.initPromise = (async () => {
			try {
				normalizeBundle(await fetchBundle());
			} catch {
				normalizeBundle({
					locale: "zh_cn",
					htmlLang: "zh-CN",
					text: {},
					messages: {},
					patterns: [],
				});
			}
			state.initialized = true;
			observeDom();
			applyLocalization();
			return state.bundle;
		})();
		return state.initPromise;
	}

	async function reload() {
		normalizeBundle(await fetchBundle());
		state.initialized = true;
		observeDom();
		applyLocalization();
		return state.bundle;
	}

	window.PrimeBackupI18n = {
		init,
		reload,
		apply: applyLocalization,
		t,
		has,
		translateText,
		getBundle: () => state.bundle,
		getLocale: () => state.bundle?.locale || "zh_cn",
	};
})();
