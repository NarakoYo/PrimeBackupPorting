/*
 * PrimeBackup Porting
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Shared authenticated JSON client for the management web interface.
 */

export const token = document.querySelector('meta[name="primebackup-token"]')?.content || "";
export const appVersion = document.querySelector('meta[name="primebackup-version"]')?.content || "";
export const repositoryUrl = document.querySelector('meta[name="primebackup-repository"]')?.content || "";
const instanceStorageKey = "primebackup.instance";
let activeInstanceId = (() => {
	const requested = new URLSearchParams(location.search).get("instance");
	if (requested) return requested;
	try {
		return localStorage.getItem(instanceStorageKey) || "";
	} catch {
		return "";
	}
})();

export function getActiveInstanceId() {
	return activeInstanceId;
}

export function setActiveInstanceId(value, options = {}) {
	activeInstanceId = String(value || "").trim();
	if (options.persist !== false) {
		try {
			if (activeInstanceId) localStorage.setItem(instanceStorageKey, activeInstanceId);
			else localStorage.removeItem(instanceStorageKey);
		} catch {
			// Storage can be unavailable in hardened browsers.
		}
	}
	return activeInstanceId;
}

export async function api(path, options = {}) {
	const response = await fetch(path, {
		...options,
		credentials: "same-origin",
		headers: {
			"Content-Type": "application/json",
			"X-PrimeBackup-Token": token,
			...(activeInstanceId ? { "X-PrimeBackup-Instance": activeInstanceId } : {}),
			...(options.headers || {}),
		},
	});
	const text = await response.text();
	let payload = {};
	if (text) {
		try {
			payload = JSON.parse(text);
		} catch {
			payload = { message: text };
		}
	}
	if (response.status === 401) {
		location.replace("/login");
		throw new Error("登录会话已失效，请重新登录");
	}
	if (!response.ok) {
		const rawCode = String(payload.code || "").trim();
		const errorField = String(payload.error || "").trim();
		const code = rawCode || (/^E_[A-Z0-9_]+$/.test(errorField) ? errorField : "");
		const message = String(payload.message || payload.error || `HTTP ${response.status}`);
		const error = new Error(
			code && !message.includes(code) ? `${message} [${code}]` : message,
		);
		error.code = code;
		error.params = payload.params && typeof payload.params === "object" ? payload.params : {};
		error.status = response.status;
		throw error;
	}
	return payload;
}

export function post(path, body = {}) {
	return api(path, { method: "POST", body: JSON.stringify(body) });
}
