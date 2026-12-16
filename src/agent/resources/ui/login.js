/*
 * PrimeBackup Porting - Client-side password login, SSH tunnel command guidance, theme loading, and error states.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

const form = document.getElementById("login-form");
const errorBox = document.getElementById("login-error");
const usernameInput = document.getElementById("login-username");
const passwordInput = document.getElementById("login-password");
const submitButton = document.getElementById("login-submit");
const versionMeta = document.querySelector('meta[name="primebackup-version"]')?.content || "";
const versionChannel = document.getElementById("login-version-channel");
const appearanceCore = window.PrimeBackupTheme;
window.PrimeBackupI18n?.init?.();

function applySavedTheme() {
	if (!appearanceCore) return;
	const preferences = appearanceCore.readPreferences(window);
	const appearance = appearanceCore.resolveAppearance(preferences);
	appearanceCore.applyDocument(document.documentElement, appearance, preferences.reduceMotion);
}
applySavedTheme();

if (appearanceCore) {
	window.matchMedia?.("(prefers-color-scheme: dark)")?.addEventListener?.("change", () => {
		const current = appearanceCore.readPreferences(window);
		if (current.mode === "system" || (current.mode === "holiday" && !current.holidayScheme)) {
			applySavedTheme();
		}
	});
	window.addEventListener("storage", (event) => {
		if (event.key === appearanceCore.STORAGE_KEYS.mode
				|| event.key === appearanceCore.STORAGE_KEYS.holidayScheme
				|| event.key === appearanceCore.STORAGE_KEYS.reduceMotion) {
			applySavedTheme();
		}
	});
	const scheduleRefresh = () => {
		const now = new Date();
		const next = appearanceCore.nextHolidayTransition(now);
		const delay = Math.min(Math.max(next.getTime() - now.getTime() + 500, 1000), 2147483647);
		window.setTimeout(() => {
			applySavedTheme();
			scheduleRefresh();
		}, delay);
	};
	scheduleRefresh();
}

if (versionChannel && versionMeta) {
	const lower = versionMeta.toLowerCase();
	const channel = lower.includes("alpha")
		? "早期测试版"
		: lower.includes("beta") || lower.includes("β")
			? "公开测试版"
			: "稳定版";
	versionChannel.textContent = `v${versionMeta} · ${channel}`;
	versionChannel.classList.toggle("alpha", channel === "早期测试版");
	versionChannel.classList.toggle("beta", channel === "公开测试版");
}

if (window.lucide) window.lucide.createIcons({ attrs: { "stroke-width": 1.8 } });

function setFormEnabled(enabled) {
	usernameInput.disabled = !enabled;
	passwordInput.disabled = !enabled;
	submitButton.disabled = !enabled;
}

function setLoginTab(tab) {
	const selected = tab === "ssh" ? "ssh" : "password";
	document.querySelectorAll("[data-login-tab]").forEach((button) => {
		const active = button.dataset.loginTab === selected;
		button.classList.toggle("active", active);
		button.setAttribute("aria-selected", active ? "true" : "false");
	});
	document.querySelectorAll("[data-login-panel]").forEach((panel) => {
		panel.classList.toggle("active", panel.dataset.loginPanel === selected);
	});
}

document.querySelectorAll("[data-login-tab]").forEach((button) => {
	button.addEventListener("click", () => setLoginTab(button.dataset.loginTab));
});

function shellQuote(value) {
	const text = String(value || "").trim();
	if (!text) return "";
	if (/^[A-Za-z0-9_./:@%~-]+$/.test(text)) return text;
	return "'" + text.replace(/'/g, "'\"'\"'") + "'";
}

function updateSshCommand() {
	const port = location.port || "25580";
	const key = shellQuote(document.getElementById("login-ssh-key").value || "~/.ssh/id_ed25519");
	const user = shellQuote(document.getElementById("login-ssh-user").value || "user");
	const host = shellQuote(document.getElementById("login-ssh-host").value || location.hostname || "server");
	document.getElementById("login-ssh-command").textContent =
		`ssh -i ${key} -L ${port}:127.0.0.1:${port} ${user}@${host}`;
}

for (const id of ["login-ssh-user", "login-ssh-host", "login-ssh-key"]) {
	document.getElementById(id).addEventListener("input", updateSshCommand);
}
updateSshCommand();

document.getElementById("login-ssh-copy").addEventListener("click", async () => {
	const command = document.getElementById("login-ssh-command").textContent;
	try {
		await navigator.clipboard.writeText(command);
		errorBox.classList.add("hidden");
		document.getElementById("login-ssh-copy").innerHTML = '<i data-lucide="check"></i>已复制';
		if (window.lucide) window.lucide.createIcons({ attrs: { "stroke-width": 1.8 } });
		setTimeout(() => {
			const button = document.getElementById("login-ssh-copy");
			if (button) {
				button.innerHTML = '<i data-lucide="copy"></i>复制 SSH 命令';
				if (window.lucide) window.lucide.createIcons({ attrs: { "stroke-width": 1.8 } });
			}
		}, 1600);
	} catch {
		errorBox.textContent = "复制失败，请手动选择上方命令文本复制";
		errorBox.classList.remove("hidden");
	}
});

fetch("/api/v1/auth/status")
	.then((response) => response.json())
	.then((status) => {
		if (status.authenticated) {
			location.replace("/");
			return;
		}
		if (!status.remoteLoginEnabled) {
			setFormEnabled(false);
			errorBox.textContent = "外部账号密码登录未开放。请从服务器本机访问，或使用 SSH 私钥登录页建立本地隧道。";
			errorBox.classList.remove("hidden");
		} else if (!status.configured) {
			setFormEnabled(false);
			errorBox.textContent = "尚未创建可登录用户，请先在服务器本机管理后台添加账号。";
			errorBox.classList.remove("hidden");
		}
	})
	.catch(() => {});

form.addEventListener("submit", async (event) => {
	event.preventDefault();
	errorBox.classList.add("hidden");
	const payload = {
		username: usernameInput.value.trim(),
		password: passwordInput.value,
	};
	try {
		const response = await fetch("/api/v1/auth/login", {
			method: "POST",
			headers: { "Content-Type": "application/json" },
			body: JSON.stringify(payload),
		});
		const result = await response.json();
		if (!response.ok) {
			throw new Error(result.message || result.error || "登录失败");
		}
		location.replace("/");
	} catch (error) {
		errorBox.textContent = error.message || "登录失败";
		errorBox.classList.remove("hidden");
	}
});
