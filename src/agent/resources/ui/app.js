const token = document.querySelector('meta[name="primebackup-token"]').content;
const appVersion = document.querySelector('meta[name="primebackup-version"]')?.content || "";
const repositoryUrl = document.querySelector('meta[name="primebackup-repository"]')?.content || "";
const guideStorageKey = "primebackup.guide.v1";
const guideCookieKey = "primebackup_guide";
const pageReloadStorageKey = "primebackup.page-reload-at";
const api = async (path, options = {}) => {
	const response = await fetch(path, {
		...options,
		headers: {
			"Content-Type": "application/json",
			"X-PrimeBackup-Token": token,
			...(options.headers || {}),
		},
	});
	const text = await response.text();
	const payload = text ? JSON.parse(text) : {};
	if (!response.ok) {
		throw new Error(payload.message || payload.error || `HTTP ${response.status}`);
	}
	return payload;
};

const post = (path, body = {}) => api(path, { method: "POST", body: JSON.stringify(body) });
const $ = (selector) => document.querySelector(selector);
const $$ = (selector) => [...document.querySelectorAll(selector)];
const configFieldLabels = {
	host: "管理监听地址",
	port: "Manager 端口",
	bridgePort: "MCDR Bridge 端口",
	publicUrl: "外部访问 URL",
	mode: "运行模式",
	runtimeBackend: "Python 运行时",
	workspaceDirectory: "工作区目录",
	serverDirectory: "服务器目录",
	serverJar: "服务器 JAR",
	pythonCommand: "系统 Python 命令",
	memoryMb: "Java 内存上限",
	minecraftVersion: "Minecraft 版本",
	instanceName: "实例名称",
	eulaAccepted: "Minecraft EULA",
	autoStartServer: "启动时自动启动 Minecraft",
	trustedNetworkAdmin: "内网玩家自动管理员",
	remoteLoginEnabled: "外部用户登录",
	language: "MCDR 语言",
	handler: "服务端 Handler",
	encoding: "输入编码",
	decoding: "输出解码",
	environment_inherit: "继承环境变量",
	advanced_console: "高级控制台",
	check_update: "检查 MCDR 更新",
	telemetry: "匿名遥测",
	disable_console_thread: "禁用控制台输入线程",
	disable_console_color: "禁用控制台颜色",
	watchdog_threshold: "Watchdog 阈值",
	handler_detection: "自动检测 Handler",
	write_server_output_to_log_file: "服务端输出写入 MCDR 日志",
	"rcon.enable": "启用 RCON",
	"rcon.address": "RCON 地址",
	"rcon.port": "RCON 端口",
	"rcon.password": "RCON 密码",
};

const viewTitles = {
	overview: "运行概览",
	messages: "消息中心",
	backups: "备份快照",
	players: "玩家与访问控制",
	permissions: "MCDR 权限",
	console: "服务器控制台",
	audit: "命令审计",
	plugins: "MCDR 插件",
	mods: "Fabric Mod",
	database: "数据库维护",
	settings: "服务设置",
};

let status = null;
let backupCache = [];
let temporaryBackupCache = [];
let showTemporaryBackups = false;
let restoreTarget = null;
let consoleSource = "mcdr";
let consoleLinesBySource = { mcdr: [], minecraft: [] };
let consoleClearMarkers = { mcdr: null, minecraft: null };
let consoleCounts = { mcdr: 0, minecraft: 0 };
let consoleRequestId = 0;
let statusLoading = false;
let logsLoading = false;
let lastStatusError = "";
let lastProcessError = "";
let lastPortStatus = null;
let eventSocket = null;
let eventReconnectTimer = null;
let activeView = "overview";
let activeViewRefreshRunning = false;
let lastActiveViewRefresh = 0;
let backupRefreshTimer = null;
let settingsDirty = false;
let settingsConfirmResolver = null;
let mcdrConfigSnapshot = null;
let authUsersState = {
	remoteLoginEnabled: false,
	authorizedKeysPath: "",
	users: [],
	currentUser: null,
};
let editingAuthUsername = null;
let pluginCatalogueState = {
	items: [],
	page: 1,
	perPage: 12,
	total: 0,
	totalAvailable: 0,
	totalPages: 1,
	query: "",
	source: "",
	fetchedAt: "",
	stale: false,
	warning: "",
	loaded: false,
	loading: false,
};
let pluginCatalogueRequestId = 0;
let selectedCataloguePlugin = null;
let messageState = {
	items: [],
	unreadCount: 0,
	total: 0,
	filter: "all",
	loading: false,
	selectedId: null,
	selectedDetail: null,
};
let managerConnectionLost = false;
let pageReloading = false;
let managerShutdownRequested = false;

function formatBytes(value) {
	const bytes = Number(value || 0);
	if (bytes < 1024) return `${bytes} B`;
	const units = ["KiB", "MiB", "GiB", "TiB"];
	let number = bytes;
	let index = -1;
	do {
		number /= 1024;
		index++;
	} while (number >= 1024 && index < units.length - 1);
	return `${number.toFixed(number >= 100 ? 0 : number >= 10 ? 1 : 2)} ${units[index]}`;
}

function escapeHtml(value) {
	return String(value ?? "").replace(/[&<>"']/g, (character) => ({
		"&": "&amp;",
		"<": "&lt;",
		">": "&gt;",
		'"': "&quot;",
		"'": "&#39;",
	}[character]));
}

function releaseChannel(version = appVersion) {
	const value = String(version || "").toLowerCase();
	if (value.includes("alpha") || value.includes("阿尔法")) return "alpha";
	if (value.includes("beta") || value.includes("β")) return "beta";
	return "stable";
}

function releaseChannelLabel(version = appVersion) {
	const channel = releaseChannel(version);
	if (channel === "alpha") return "ALPHA 测试版";
	if (channel === "beta") return "BETA 测试版";
	return "稳定版";
}

function applyVersionPresentation() {
	const channel = releaseChannel();
	const versionText = `v${appVersion}`;
	const badge = $("#app-version-badge");
	if (badge) {
		badge.textContent = versionText;
		badge.className = `brand-version ${channel}`;
	}
	const sidebarVersion = $("#sidebar-version");
	if (sidebarVersion) sidebarVersion.textContent = versionText;
	const currentVersion = $("#update-current-version");
	if (currentVersion) currentVersion.textContent = versionText;
	const channelLabel = $("#update-channel");
	if (channelLabel) {
		channelLabel.textContent = releaseChannelLabel();
		channelLabel.className = `release-${channel}`;
	}
	const banner = $("#prerelease-banner");
	if (banner && channel !== "stable") {
		banner.classList.remove("hidden");
		banner.classList.toggle("beta", channel === "beta");
		$("#prerelease-title").textContent = releaseChannelLabel();
		$("#prerelease-text").textContent = channel === "alpha"
			? `${versionText} 为早期阿尔法测试版本，功能、接口与数据格式仍可能调整，请先备份世界和配置。`
			: `${versionText} 为贝塔测试版本，仍可能包含兼容性调整，请先备份世界和配置。`;
	}
}

function reloadPageForFreshContent(reason) {
	if (pageReloading) return true;
	let lastReload = 0;
	try {
		lastReload = Number(sessionStorage.getItem(pageReloadStorageKey) || 0);
	} catch {
		// Storage may be unavailable in hardened browsers.
	}
	if (Date.now() - lastReload < 10000) {
		return false;
	}
	try {
		sessionStorage.setItem(pageReloadStorageKey, String(Date.now()));
		sessionStorage.setItem("primebackup.page-reload-reason", reason);
	} catch {
		// Continue with reload even when session storage is unavailable.
	}
	pageReloading = true;
	location.reload();
	return true;
}

function notify(message, error = false) {
	const notice = $("#notice");
	notice.textContent = message;
	notice.classList.toggle("error", error);
	notice.classList.remove("hidden");
	clearTimeout(notify.timer);
	notify.timer = setTimeout(() => notice.classList.add("hidden"), 6000);
}

function setActiveView(view) {
	activeView = view;
	if (viewTitles[view]) {
		history.replaceState(null, "", `#${view}`);
	}
	$$(".nav-item").forEach((item) => item.classList.toggle("active", item.dataset.view === view));
	$$(".view").forEach((panel) => panel.classList.toggle("active", panel.dataset.panel === view));
	$("#view-title").textContent = viewTitles[view] || view;
	if (view === "messages") loadMessages();
	if (view === "backups") loadBackups();
	if (view === "players") loadPlayers();
	if (view === "permissions") loadPermissions();
	if (view === "console") {
		loadLogs();
		loadCommandCatalog();
		loadRconStatus();
	}
	if (view === "audit") loadAudit();
	if (view === "plugins") {
		loadPlugins();
		loadPluginCatalogue();
	}
	if (view === "mods") loadMods();
	if (view === "database") loadDatabase();
	if (view === "settings") {
		if (status && !settingsDirty) fillSettings(status.config);
		loadPortStatus();
		loadMcdrConfig();
		loadMcdrStatus();
		loadPreferences();
		loadAuthUsers();
		loadUpdateStatus();
	}
}

async function loadPortStatus() {
	const target = $("#port-status-note");
	if (!target) return;
	try {
		const ports = await api("/api/v1/ports");
		lastPortStatus = ports;
		const minecraftInput = $("#minecraft-server-port");
		const minecraftButton = $("#save-minecraft-port");
		if (minecraftInput && document.activeElement !== minecraftInput) {
			minecraftInput.value = ports.minecraftPort;
		}
		if (minecraftInput) minecraftInput.disabled = Boolean(ports.minecraftOnline);
		if (minecraftButton) {
			minecraftButton.disabled = Boolean(ports.minecraftOnline || status?.process?.lifecyclePending);
		}
		const conflicts = [];
		if (!ports.managerPortAvailable) {
			conflicts.push(`Manager 端口 ${ports.managerPort} 已被占用，请修改 <code>${escapeHtml(ports.managerConfigPath)}</code> 中的 <code>port</code> 后重启`);
		}
		if (!ports.bridgePortAvailable) {
			conflicts.push(`MCDR Bridge 端口 ${ports.bridgePort} 已被占用，请修改 <code>${escapeHtml(ports.managerConfigPath)}</code> 中的 <code>bridgePort</code> 后重启`);
		}
		if (!ports.minecraftPortAvailable) {
			conflicts.push(`Minecraft 端口 ${ports.minecraftPort} 已被占用，请在下方修改，或编辑 <code>${escapeHtml(ports.serverPropertiesPath)}</code> 中的 <code>server-port</code>`);
		}
		const notes = ports.minecraftOnline
			? ["Minecraft 正在运行，停止服务端后才能修改游戏端口"]
			: [];
		target.classList.toggle("warning", conflicts.length > 0);
		target.innerHTML = `
			<div>管理端口 ${escapeHtml(ports.managerPort)} · Bridge 端口 ${escapeHtml(ports.bridgePort)} · Minecraft 端口 ${escapeHtml(ports.minecraftPort)}</div>
			<div>Manager 配置：<code>${escapeHtml(ports.managerConfigPath)}</code></div>
			<div>Minecraft 配置：<code>${escapeHtml(ports.serverPropertiesPath)}</code></div>
			${conflicts.length ? `<div>${conflicts.map((item) => `<div>${item}</div>`).join("")}</div>` : ""}
			${notes.map((item) => `<div>${escapeHtml(item)}</div>`).join("")}
			${!conflicts.length ? '<div>当前端口配置可用，配置端口不会自动改写。</div>' : ""}
			<div>127.0.0.1 管理后台独立运行，MCDR 或 Minecraft 离线时仍可修改这些配置。</div>
		`;
	} catch (error) {
		target.textContent = error.message;
	}
}

const activeViewRefreshIntervals = {
	overview: 5000,
	messages: 4000,
	backups: 2500,
	players: 5000,
	permissions: 5000,
	console: 2000,
	audit: 5000,
	plugins: 5000,
	mods: 5000,
	database: 7000,
	settings: 0,
};

async function refreshActiveView(force = false) {
	if (document.hidden || activeViewRefreshRunning) return;
	const interval = activeViewRefreshIntervals[activeView] ?? 5000;
	if (!force && (interval === 0 || Date.now() - lastActiveViewRefresh < interval)) return;
	activeViewRefreshRunning = true;
	lastActiveViewRefresh = Date.now();
	try {
		switch (activeView) {
			case "overview": await loadBackups(); break;
			case "messages": await loadMessages(); break;
			case "backups": await loadBackups(); break;
			case "players": await loadPlayers(); break;
			case "permissions": await loadPermissions(); break;
			case "console": await loadLogs(); break;
			case "audit": await loadAudit(); break;
			case "plugins": await loadPlugins(); break;
			case "mods": await loadMods(); break;
			case "database": await loadDatabase(); break;
			default: break;
		}
	} finally {
		activeViewRefreshRunning = false;
	}
}

function scheduleBackupRefresh() {
	clearTimeout(backupRefreshTimer);
	backupRefreshTimer = setTimeout(() => {
		if (activeView === "backups" || activeView === "overview") refreshActiveView(true);
	}, 900);
}

function fillSettings(config) {
	const form = $("#settings-form");
	for (const [key, value] of Object.entries(config)) {
		const input = form.elements[key];
		if (!input) continue;
		if (input.type === "checkbox") input.checked = Boolean(value);
		else input.value = value ?? "";
	}
}

function settingDisplayValue(value) {
	if (value === null || value === undefined || value === "") return "（空）";
	if (typeof value === "boolean") return value ? "开启" : "关闭";
	if (value === true || value === "true") return "开启";
	if (value === false || value === "false") return "关闭";
	return String(value);
}

function showSettingsSaveStatus(message, error = false) {
	const target = $("#settings-save-status");
	if (!target) return;
	target.textContent = message;
	target.classList.remove("hidden");
	target.classList.toggle("error", Boolean(error));
}

function confirmImportantSettings(validation) {
	const dialog = $("#settings-confirm-dialog");
	const changes = $("#settings-confirm-changes");
	const warnings = $("#settings-confirm-warnings");
	const restart = $("#settings-confirm-restart");
	changes.innerHTML = (validation.changes || []).map((change) => `
		<div class="confirm-change-row">
			<strong>${escapeHtml(configFieldLabels[change.field] || change.field)}</strong>
			<span><code>${escapeHtml(settingDisplayValue(change.before))}</code> → <code>${escapeHtml(settingDisplayValue(change.after))}</code></span>
		</div>
	`).join("") || '<div class="empty">没有字段变更</div>';
	const warningList = validation.warnings || [];
	warnings.classList.toggle("hidden", warningList.length === 0);
	warnings.innerHTML = warningList.map((item) => `<div>${escapeHtml(item)}</div>`).join("");
	const restartNotes = [];
	if (validation.requiresRestart) restartNotes.push("需要重启 Manager 后生效");
	if (validation.requiresServiceRestart) restartNotes.push("需要重启 MCDR 与 Minecraft 后生效");
	restart.classList.toggle("hidden", restartNotes.length === 0);
	restart.textContent = restartNotes.join("；");
	if (dialog.open) dialog.close("cancel");
	if (settingsConfirmResolver) {
		const previous = settingsConfirmResolver;
		settingsConfirmResolver = null;
		previous(false);
	}
	return new Promise((resolve) => {
		settingsConfirmResolver = resolve;
		dialog.returnValue = "";
		dialog.showModal();
		renderIcons();
	});
}

async function loadStatus() {
	if (statusLoading) return;
	statusLoading = true;
	try {
		const nextStatus = await api("/api/v1/status");
		const serverVersion = String(nextStatus.version || "");
		if (serverVersion && appVersion && serverVersion !== appVersion) {
			if (reloadPageForFreshContent(`version:${appVersion}->${serverVersion}`)) return;
		}
		const reconnected = managerConnectionLost;
		managerConnectionLost = false;
		status = nextStatus;
		if (reconnected && reloadPageForFreshContent("manager-reconnected")) return;
		const bridgeOnline = status.bridgeOnline;
		const mcdrOnline = Boolean(status.mcdrOnline ?? status.process.running);
		const minecraftOnline = Boolean(status.minecraftOnline ?? status.serverOnline);
		const minecraftStarting = Boolean(status.minecraftStarting);
		const lifecyclePending = Boolean(status.process.lifecyclePending);
		$("#bridge-dot").className = `status-dot ${bridgeOnline ? "online" : "offline"}`;
		$("#bridge-label").textContent = bridgeOnline ? "隔离服务已连接" : "隔离服务未就绪";
		$("#instance-label").textContent = `${status.config.instanceName || "Minecraft Server"} · Fabric 26.3`;
		$("#metric-server").textContent = minecraftStarting ? "启动中" : minecraftOnline ? "运行中" : "已停止";
		const attachedBootstrap = Boolean(status.attachedBootstrap);
		$("#bootstrap-mode-banner")?.classList.toggle("hidden", !attachedBootstrap);
		$("#metric-mode").textContent = attachedBootstrap
			? "首次接入保护 · 旁挂模式（不会重复启动 Minecraft）"
			: `${status.config.mode === "MANAGED" ? "MCDR 托管模式" : "旁挂模式"} · MCDR ${mcdrOnline ? "运行中" : "已停止"}`;
		$("#metric-runtime").textContent = backendLabel(status.config.runtimeBackend);
		$("#metric-python").textContent = status.runtime.pythonCommand || "运行时未安装";
		$("#detail-url").textContent = status.config.publicUrl || location.origin;
		$("#detail-server").textContent = status.config.serverDirectory;
		$("#detail-world").textContent = status.worldDirectory || "等待 Fabric 模组上报";
		$("#detail-workspace").textContent = status.config.workspaceDirectory;
		$("#detail-startup-source").textContent = startupSourceLabel(status.runtime?.startupDiscovery);
		if (status.unreadMessages !== undefined && status.unreadMessages !== null) {
			updateMessageBadge(Number(status.unreadMessages) || 0);
		}
		$("#accept-eula").disabled = status.config.eulaAccepted;
		$("#accept-eula").textContent = status.config.eulaAccepted ? "EULA 已接受" : "确认已接受 EULA";
		updateServiceControls(status);
		renderNetworkNote(status.config);
		renderConsoleStatus();
		if (activeView === "settings" && !settingsDirty) {
			fillSettings(status.config);
		}
		lastStatusError = "";
		const processError = status.process?.lastError || "";
		if (processError && processError !== lastProcessError) {
			notify(processError, true);
		}
		lastProcessError = processError;
		if (status.lastStartupError) notify(status.lastStartupError, true);
	} catch (error) {
		managerConnectionLost = true;
		$("#bridge-dot").className = "status-dot offline";
		if (managerShutdownRequested) {
			$("#bridge-label").textContent = "管理服务已关闭";
			showManagerShutdownOverlay(
				"管理服务已关闭",
				"Minecraft、MCDR 与管理后台均已停止，可以安全关闭此页面。",
			);
		} else {
			$("#bridge-label").textContent = "管理服务连接失败";
			if (error.message !== lastStatusError) {
				notify(error.message, true);
				lastStatusError = error.message;
			}
		}
	} finally {
		statusLoading = false;
	}
}

function updateServiceControls(currentStatus = status) {
	const mcdrOnline = Boolean(currentStatus?.mcdrOnline ?? currentStatus?.process?.running);
	const minecraftOnline = Boolean(currentStatus?.minecraftOnline ?? currentStatus?.serverOnline);
	const minecraftStarting = Boolean(currentStatus?.minecraftStarting);
	const minecraftActive = Boolean(currentStatus?.minecraftActive ?? (minecraftOnline || minecraftStarting));
	const lifecyclePending = Boolean(currentStatus?.process?.lifecyclePending);
	const pendingOperation = String(currentStatus?.process?.pendingOperation || "");
	const attachedBootstrap = Boolean(currentStatus?.attachedBootstrap);
	const toggle = $("#service-toggle");
	const restart = $("#service-restart");
	if (!toggle || !restart) return;

	let label;
	let icon;
	let buttonClass;
	let action = attachedBootstrap ? "" : "toggle_all";
	let title;
	if (attachedBootstrap) {
		label = "旁挂保护中";
		icon = "shield-alert";
		buttonClass = "button secondary";
		title = "首次接入保护模式：请先停止当前 Minecraft，关闭管理服务后运行 PrimeBackup 启动脚本切换为 MCDR 托管";
	} else if (lifecyclePending) {
		const pendingLabels = {
			start: "正在启动",
			stop: "正在停止 Minecraft",
			restart: "正在重启 Minecraft",
			stop_all: "正在停止全部",
			restart_all: "正在重启全部",
		};
		label = pendingLabels[pendingOperation] || "处理中";
		icon = "loader-circle";
		buttonClass = "button secondary";
		title = label;
	} else if (mcdrOnline && minecraftActive) {
		label = "停止全部";
		icon = "square";
		buttonClass = "button danger";
		title = "一键停止 Minecraft 与 MCDR";
	} else {
		label = "启动全部";
		icon = "play";
		buttonClass = "button primary";
		title = "一键启动 MCDR 与 Minecraft";
	}
	const renderKey = `${attachedBootstrap}:${lifecyclePending}:${pendingOperation}:${mcdrOnline}:${minecraftActive}:${minecraftStarting}`;
	const stateChanged = toggle.dataset.renderKey !== renderKey;
	toggle.dataset.action = action;
	toggle.className = buttonClass;
	toggle.disabled = lifecyclePending || attachedBootstrap;
	toggle.title = title;
	if (stateChanged) {
		toggle.dataset.renderKey = renderKey;
		toggle.innerHTML = `<i data-lucide="${icon}"></i><span id="service-toggle-label">${label}</span>`;
	}

	restart.disabled = lifecyclePending || attachedBootstrap || (!mcdrOnline && !minecraftActive);
	restart.title = "一键重启 MCDR 与 Minecraft";

	const toggleMinecraft = $("#service-toggle-minecraft");
	const restartMinecraft = $("#service-restart-minecraft");
	const toggleMcdr = $("#service-toggle-mcdr");
	if (toggleMinecraft) {
		toggleMinecraft.disabled = lifecyclePending || attachedBootstrap || !mcdrOnline;
		toggleMinecraft.dataset.action = "toggle_minecraft";
		$("#service-toggle-minecraft-label").textContent = !mcdrOnline
			? "先启动 MCDR"
			: minecraftActive ? "仅停止 Minecraft" : "仅启动 Minecraft";
	}
	if (restartMinecraft) {
		restartMinecraft.disabled = lifecyclePending || attachedBootstrap || !mcdrOnline;
	}
	if (toggleMcdr) {
		toggleMcdr.disabled = lifecyclePending || attachedBootstrap;
		toggleMcdr.dataset.action = mcdrOnline ? "stop_mcdr" : "start_mcdr";
		$("#service-toggle-mcdr-label").textContent = mcdrOnline
			? "关闭 MCDR 与 Minecraft"
			: "启动 MCDR 与 Minecraft";
	}
	if (stateChanged) renderIcons();
}

function renderNetworkNote(config) {
	const note = $("#network-listener-note");
	if (!note) return;
	const host = String(config.host || "").toLowerCase();
	const loopback = host === "localhost"
		|| host === "::1"
		|| host === "[::1]"
		|| host.startsWith("127.");
	note.classList.toggle("warning", !loopback);
	if (loopback) {
		note.textContent = "管理服务当前只接受本机连接。若 Minecraft 运行在另一台机器，请在服务器主机上设置私有网卡 IP 或 0.0.0.0，并填写外部访问 URL。";
	} else {
		note.textContent = `管理服务正在监听 ${config.host}，外部访问地址为 ${config.publicUrl}。请使用防火墙限制为可信内网，并妥善保护访问令牌。监听地址、端口与 Bridge 端口修改后需要重启管理服务。`;
	}
}

function backendLabel(value) {
	return {
		BUNDLED_CPYTHON: "内置 CPython venv",
		SYSTEM_PYTHON: "系统 Python",
		GRAALPY: "GraalPy",
	}[value] || value;
}

function formatDuration(milliseconds) {
	const totalSeconds = Math.max(0, Math.floor(milliseconds / 1000));
	const days = Math.floor(totalSeconds / 86400);
	const hours = Math.floor((totalSeconds % 86400) / 3600);
	const minutes = Math.floor((totalSeconds % 3600) / 60);
	const seconds = totalSeconds % 60;
	if (days > 0) return `${days}天 ${hours}小时`;
	if (hours > 0) return `${hours}小时 ${minutes}分`;
	if (minutes > 0) return `${minutes}分 ${seconds}秒`;
	return `${seconds}秒`;
}

function setLiveState(dot, label, online, text) {
	dot.className = `status-dot ${online ? "online" : "offline"}`;
	label.textContent = text;
}

function renderConsoleStatus() {
	const managerDot = $("#console-manager-dot");
	const managerLabel = $("#console-manager-state");
	const serverDot = $("#console-server-dot");
	const serverLabel = $("#console-server-state");
	const bridgeDot = $("#console-bridge-dot");
	const bridgeLabel = $("#console-bridge-state");
	if (!managerDot || !serverDot || !bridgeDot) return;

	const mcdrOnline = Boolean(status?.mcdrOnline ?? status?.process?.running);
	const minecraftOnline = Boolean(status?.minecraftOnline ?? status?.serverOnline);
	const minecraftStarting = Boolean(status?.minecraftStarting);
	const bridgeOnline = Boolean(status?.bridgeOnline);
	const startedAt = Number(status?.process?.startedAt || 0);
	const uptime = mcdrOnline && startedAt > 0
		? formatDuration(Date.now() - startedAt)
		: "未运行";

	setLiveState(managerDot, managerLabel, mcdrOnline, mcdrOnline ? "运行中" : "已停止");
	if (minecraftStarting) {
		serverDot.className = "status-dot starting";
		serverLabel.textContent = "启动中";
	} else {
		setLiveState(serverDot, serverLabel, minecraftOnline, minecraftOnline ? "在线" : "离线");
	}
	setLiveState(
		bridgeDot,
		bridgeLabel,
		bridgeOnline,
		bridgeOnline
			? status.heartbeatAgeMs == null
				? "已连接"
				: `${Math.max(0, Math.round(status.heartbeatAgeMs / 1000))} 秒前`
			: "未连接"
	);
	$("#console-uptime").textContent = uptime;
}

async function loadBackups() {
	const tbody = $("#backup-rows");
	try {
		const payload = await api("/api/v1/backups");
		backupCache = payload.backups || [];
		temporaryBackupCache = payload.temporaryBackups || [];
		$("#metric-backups").textContent = backupCache.length;
		if (backupCache[0]) $("#metric-last-backup").textContent = backupCache[0].date;
		const displayedBackups = (showTemporaryBackups
			? [...backupCache, ...temporaryBackupCache]
			: [...backupCache]).sort((a, b) => Number(b.timestamp || 0) - Number(a.timestamp || 0));
		$("#metric-storage").textContent = formatBytes(
			[...backupCache, ...temporaryBackupCache]
				.reduce((sum, backup) => sum + Number(backup.storedSize || 0), 0)
		);
		$("#toggle-temporary-backups").innerHTML = showTemporaryBackups
			? '<i data-lucide="eye-off"></i>隐藏临时备份'
			: '<i data-lucide="eye"></i>显示临时备份';
		if (!displayedBackups.length) {
			tbody.innerHTML = `<tr><td colspan="7" class="empty">${temporaryBackupCache.length ? "没有普通备份，临时备份已隐藏" : "还没有备份"}</td></tr>`;
			renderIcons();
			return;
		}
		tbody.innerHTML = displayedBackups.map((backup) => `
			<tr>
				<td>#${escapeHtml(backup.id)}</td>
				<td>${escapeHtml(backup.date)}</td>
				<td>${escapeHtml(backup.comment || "无备注")}${backup.tags?.temporary ? ' <span class="identity-badge warning">临时</span>' : ""}</td>
				<td>${Number(backup.fileCount || 0).toLocaleString()}</td>
				<td>${formatBytes(backup.rawSize)}</td>
				<td>${formatBytes(backup.storedSize)}</td>
				<td class="align-right">
					<div class="row-actions">
						<button class="icon-button restore-button" data-id="${backup.id}" title="恢复备份" aria-label="恢复备份">
							<i data-lucide="history"></i>
						</button>
						<button class="icon-button danger delete-button" data-id="${backup.id}" title="删除备份" aria-label="删除备份">
							<i data-lucide="trash-2"></i>
						</button>
					</div>
				</td>
			</tr>
		`).join("");
		renderIcons();
	} catch (error) {
		tbody.innerHTML = `<tr><td colspan="7" class="empty">${escapeHtml(error.message)}</td></tr>`;
	}
}

async function loadLogs() {
	const requestedSource = consoleSource;
	const requestId = ++consoleRequestId;
	logsLoading = true;
	try {
		const payload = await api(`/api/v1/logs?source=${encodeURIComponent(requestedSource)}`);
		if (requestId !== consoleRequestId) return;
		const lines = payload.lines || [];
		let visible = lines;
		const marker = consoleClearMarkers[requestedSource];
		if (marker) {
			const markerIndex = lines.lastIndexOf(marker);
			visible = markerIndex >= 0 ? lines.slice(markerIndex + 1) : lines;
		}
		const previous = consoleLinesBySource[requestedSource] || [];
		if (visible.length !== previous.length || visible.at(-1) !== previous.at(-1)) {
			consoleLinesBySource[requestedSource] = visible;
		}
		if (payload.counts) {
			consoleCounts.mcdr = Number(payload.counts.mcdr ?? consoleCounts.mcdr);
			consoleCounts.minecraft = Number(payload.counts.minecraft ?? consoleCounts.minecraft);
		}
		updateConsoleCounts();
		if (requestedSource === consoleSource) {
			renderConsole();
		}
		markConsoleSynced();
	} catch (error) {
		if (requestId === consoleRequestId) {
			notify(error.message, true);
		}
	} finally {
		if (requestId === consoleRequestId) {
			logsLoading = false;
		}
	}
}

function markConsoleSynced() {
	const target = $("#console-last-update");
	if (target) target.textContent = new Date().toLocaleTimeString();
}

async function loadCommandCatalog() {
	try {
		const catalog = await api("/api/v1/commands/catalog");
		const commands = [
			...(catalog.builtinMcDrCommands || []),
			...(catalog.mcdrRoots || []).map((root) => ({
				command: root,
				description: "插件注册的 MCDR 命令",
			})),
			...(catalog.serverCommands || []),
		];
		const unique = [...new Map(commands.map((item) => [item.command, item])).values()];
		$("#command-suggestions").innerHTML = unique.map((item) =>
			`<option value="${escapeHtml(item.command)}">${escapeHtml(item.description)}</option>`
		).join("");
		$("#command-catalog").innerHTML = unique.slice(0, 30).map((item) => `
			<button class="command-chip" data-command="${escapeHtml(item.command)}" title="${escapeHtml(item.description)}">
				${escapeHtml(item.command)}
			</button>
		`).join("");
	} catch (error) {
		notify(error.message, true);
	}
}

function renderConsole() {
	const output = $("#console-output");
	const lines = consoleLinesBySource[consoleSource] || [];
	output.textContent = lines.length
		? lines.slice(-1500).join("\n")
		: consoleSource === "minecraft"
			? "Minecraft 服务端暂无控制台输出"
			: "MCDR 控制台暂无日志";
	output.dataset.source = consoleSource;
	$$(".console-source-tab").forEach((tab) => {
		const active = tab.dataset.consoleSource === consoleSource;
		tab.classList.toggle("active", active);
		tab.setAttribute("aria-selected", active ? "true" : "false");
	});
	updateConsoleCounts();
	output.scrollTop = output.scrollHeight;
}

function updateConsoleCounts() {
	const mcdrCount = Number(consoleCounts.mcdr || consoleLinesBySource.mcdr?.length || 0);
	const minecraftCount = Number(consoleCounts.minecraft || consoleLinesBySource.minecraft?.length || 0);
	const mcdrTarget = $("#console-mcdr-count");
	const minecraftTarget = $("#console-minecraft-count");
	if (mcdrTarget) mcdrTarget.textContent = mcdrCount;
	if (minecraftTarget) minecraftTarget.textContent = minecraftCount;
}

function setConsoleSource(source) {
	if (source !== "mcdr" && source !== "minecraft") return;
	consoleSource = source;
	renderConsole();
	loadLogs();
}

async function loadAudit() {
	const tbody = $("#audit-rows");
	try {
		const payload = await api("/api/v1/audit/events");
		const events = payload.events || [];
		$("#audit-metrics").innerHTML = [
			["当前记录", events.length],
			["数据库总数", payload.total ?? events.length],
			["保留上限", payload.retention ?? 5000],
		].map(([label, value]) => `
			<div class="metric"><span>${escapeHtml(label)}</span><strong>${escapeHtml(value)}</strong><small>command-audit.sqlite3</small></div>
		`).join("");
		if (!events.length) {
			tbody.innerHTML = '<tr><td colspan="7" class="empty">还没有重要命令记录</td></tr>';
			return;
		}
		const categoryLabels = {
			prime_backup: "PB 备份",
			mcdr: "MCDR",
			player_control: "玩家控制",
			server: "服务器",
		};
		tbody.innerHTML = events.map((event) => {
			const time = event.timestampUtc ? new Date(event.timestampUtc).toLocaleString() : "-";
			const dimension = event.dimension ? String(event.dimension).replace("minecraft:", "") : "";
			const position = Boolean(event.dimension)
				&& event.x !== null && event.x !== ""
				&& event.y !== null && event.y !== ""
				&& event.z !== null && event.z !== ""
				? `${escapeHtml(dimension)} (${Math.round(Number(event.x))}, ${Math.round(Number(event.y))}, ${Math.round(Number(event.z))})`
				: "-";
			return `
				<tr>
					<td>${escapeHtml(time)}</td>
					<td>${escapeHtml(event.actor || "-")}</td>
					<td>${escapeHtml(event.source || "-")}</td>
					<td>${escapeHtml(categoryLabels[event.category] || event.category || "-")}</td>
					<td><code>${escapeHtml(event.command || "")}</code></td>
					<td>${position}</td>
					<td>${escapeHtml(event.result || "-")}</td>
				</tr>
			`;
		}).join("");
	} catch (error) {
		tbody.innerHTML = `<tr><td colspan="7" class="empty">${escapeHtml(error.message)}</td></tr>`;
	}
}

async function loadPlayers() {
	try {
		const data = await api("/api/v1/players");
		$("#online-count").textContent = data.online?.length ?? 0;
		$("#online-mode-state").textContent = data.onlineMode ? "已开启" : "已关闭";
		$("#whitelist-state").textContent = data.whitelistEnabled ? "已启用" : "已关闭";
		$("#whitelist-enforce").textContent = data.enforceWhitelist ? "强制白名单已启用" : "强制白名单关闭";
		$("#ban-count").textContent = data.bannedPlayers?.length ?? 0;

		const online = $("#online-player-list");
		const onlineIdentities = data.onlineIdentities || (data.online || []).map((name) => ({ name, kind: "unverified" }));
		online.innerHTML = onlineIdentities.length ? onlineIdentities.map((identity) => `
			<div class="player-row">
				<div>
					<div><strong>${escapeHtml(identity.name)}</strong> ${identityBadge(identity)}</div>
					${identityDetails(identity)}
				</div>
				<div class="player-actions">
					<button class="button secondary player-action" data-action="op" data-player="${escapeHtml(identity.name)}">OP</button>
					<button class="button secondary player-action" data-action="gamemode" data-player="${escapeHtml(identity.name)}">游戏模式</button>
					<button class="button secondary player-action" data-action="whitelist_add" data-player="${escapeHtml(identity.name)}">加入白名单</button>
					<button class="button secondary player-action" data-action="kick" data-player="${escapeHtml(identity.name)}">踢出</button>
					<button class="button danger player-action" data-action="ban" data-player="${escapeHtml(identity.name)}">封禁</button>
				</div>
			</div>
		`).join("") : '<div class="empty">当前没有在线玩家</div>';

		renderEntityList("#whitelist-list", data.whitelist, "whitelist_remove", "白名单为空");
		renderEntityList("#operator-list", data.operators, "deop", "没有 OP");
		renderEntityList("#ban-list", data.bannedPlayers, "pardon", "没有封禁玩家");
	} catch (error) {
		notify(error.message, true);
	}
}

function identityLabel(identity) {
	switch (identity?.kind) {
		case "premium": return ["正版已验证", "premium"];
		case "premium_name_changed": return ["UUID 已验证 · 昵称已变更", "warning"];
		case "premium_profile": return ["Mojang 档案已找到", "warning"];
		case "carpet_fake_or_offline": return ["疑似 Carpet / 离线 UUID", "danger"];
		case "offline": return ["离线模式身份", "warning"];
		default: return ["身份未验证", "warning"];
	}
}

function identityBadge(identity) {
	const [label, style] = identityLabel(identity);
	const carpet = identity?.possibleCarpet && style !== "danger"
		? ' <span class="identity-badge danger">疑似假人</span>'
		: "";
	return `<span class="identity-badge ${style}">${escapeHtml(label)}</span>${carpet}`;
}

function identityDetails(identity) {
	if (!identity) return "";
	const pieces = [];
	if (identity.uuid) pieces.push(`UUID ${escapeHtml(identity.uuid)}`);
	if (identity.mojangName) pieces.push(`Mojang 当前昵称 ${escapeHtml(identity.mojangName)}`);
	if (identity.kind === "carpet_fake_or_offline") {
		pieces.push("在线模式下出现离线 UUID，常见于 Carpet 假人或未认证连接");
	}
	if (identity.kind === "unverified") {
		pieces.push("未能从本次登录日志和 Mojang 档案确认身份");
	}
	return pieces.length
		? `<div class="identity-line">${pieces.map((piece) => `<span>${piece}</span>`).join("")}</div>`
		: "";
}

function renderEntityList(selector, entries, removeAction, emptyText) {
	const target = $(selector);
	if (!entries?.length) {
		target.innerHTML = `<div class="empty">${escapeHtml(emptyText)}</div>`;
		return;
	}
	target.innerHTML = entries.map((entry) => {
		const name = entry.name || entry;
		const extra = entry.reason ? `封禁原因：${escapeHtml(entry.reason)}` : entry.level ? `OP 等级 ${escapeHtml(entry.level)}` : "";
		return `
			<div class="entity-row">
				<div>
					<div><strong>${escapeHtml(name)}</strong> ${identityBadge(entry.identity)}</div>
					${extra ? `<p>${extra}</p>` : ""}
					${identityDetails(entry.identity)}
				</div>
				<div class="player-actions">
					<button class="button secondary player-action" data-action="${escapeHtml(removeAction)}" data-player="${escapeHtml(name)}">移除</button>
				</div>
			</div>
		`;
	}).join("");
}

function renderIdentityResult(payload) {
	const target = $("#identity-result");
	const identity = payload.identity || {};
	target.className = `identity-result ${identity.verified ? "verified" : identity.possibleCarpet ? "danger" : "warning"}`;
	const rows = [
		`${identityBadge(identity)} ${escapeHtml(identity.name || "未知玩家")}`,
	];
	if (payload.profile) rows.push(`Mojang 当前昵称：${escapeHtml(payload.profile.name)}`);
	if (payload.profile) rows.push(`UUID：${escapeHtml(payload.profile.uuid)}`);
	if (!payload.profile) rows.push("没有找到对应的 Mojang 正版档案。离线模式或 Carpet 假人可能没有公开档案。");
	if (payload.profile && !payload.pairMatches) rows.push("输入昵称与 UUID 当前对应的 Mojang 昵称不一致。UUID 可用于确认玩家改名，但不要把它当作同一昵称的证明。");
	if (identity.kind === "carpet_fake_or_offline") rows.push("检测到在线模式下的离线 UUID，需要重点核对是否为 Carpet 假人或未认证连接。");
	target.innerHTML = rows.map((row) => `<div>${row}</div>`).join("");
}

async function performPlayerAction(action, player, extra = {}) {
	try {
		await post("/api/v1/players/action", { action, player, ...extra });
		notify(`玩家操作已提交：${action} ${player}`);
		setTimeout(loadPlayers, 700);
	} catch (error) {
		notify(error.message, true);
	}
}

async function loadPermissions() {
	try {
		const data = await api("/api/v1/mcdr/permissions");
		$("#default-permission").value = data.defaultLevel || "user";
		$("#permission-groups").innerHTML = (data.levels || []).map((level) => `
			<div class="permission-group">
				<div class="permission-group-head">
					<strong>${escapeHtml(level.name)} <small>(${level.level})</small></strong>
					<span>${level.players.length} 名玩家</span>
				</div>
				<div class="permission-players">
					${level.players.length ? level.players.map((player) => `
						<span class="entity-tag">${escapeHtml(player)}
							<button class="permission-remove" data-player="${escapeHtml(player)}" title="移除">×</button>
						</span>
					`).join("") : '<span class="empty">无玩家</span>'}
				</div>
			</div>
		`).join("");
	} catch (error) {
		$("#permission-groups").innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
	}
}

async function loadMods() {
	const list = $("#mod-list");
	try {
		const data = await api("/api/v1/mods");
		const mods = data.mods || [];
		if (!mods.length) {
			list.innerHTML = '<div class="empty">mods 目录中没有 Fabric Mod</div>';
			return;
		}
		list.innerHTML = mods.map((mod) => `
			<div class="plugin-row">
				<div>
					<strong>${escapeHtml(mod.name)} <small>${escapeHtml(mod.version)}</small></strong>
					<p>${escapeHtml(mod.description || mod.id)} · ${mod.enabled ? "已启用" : "已禁用"} · ${escapeHtml(mod.file)}</p>
				</div>
				<button class="button ${mod.enabled ? "danger" : "secondary"} toggle-mod"
					data-file="${escapeHtml(mod.file)}"
					data-enabled="${mod.enabled}"
					${mod.protected || data.serverOnline ? "disabled" : ""}>
					${mod.protected ? "受保护" : mod.enabled ? "禁用（需重启）" : "启用（需重启）"}
				</button>
			</div>
		`).join("");
	} catch (error) {
		list.innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
	}
}

async function loadMcdrConfig() {
	try {
		const config = await api("/api/v1/mcdr/config");
		const form = $("#mcdr-config-form");
		for (const [key, value] of Object.entries(config)) {
			const input = form.elements[key];
			if (!input) continue;
			if (input.type === "checkbox") input.checked = Boolean(value);
			else input.value = value ?? "";
		}
		const rcon = config.rcon || {};
		if (form.elements["rcon.enable"]) form.elements["rcon.enable"].checked = Boolean(rcon.enable);
		if (form.elements["rcon.address"]) form.elements["rcon.address"].value = rcon.address ?? "";
		if (form.elements["rcon.port"]) form.elements["rcon.port"].value = rcon.port ?? "";
		if (form.elements["rcon.password"]) form.elements["rcon.password"].value = "";
		for (const [name, value] of Object.entries(config.debug || {})) {
			const input = form.elements[`debug.${name}`];
			if (input) input.checked = Boolean(value);
		}
		mcdrConfigSnapshot = config;
	} catch (error) {
		notify(error.message, true);
	}
}

async function loadMcdrStatus() {
	try {
		const data = await api("/api/v1/mcdr/status");
		const values = [
			["MCDR", data.version || "-"],
			["MCDR 状态", mcdrStateLabel(data.mcdrState)],
			["服务端状态", mcdrStateLabel(data.serverState)],
			["RCON", data.rconOnline ? "在线" : "离线"],
			["服务端 PID", data.serverPid || "-"],
			["插件数量", data.pluginCount ?? "-"],
		];
		$("#mcdr-status-metrics").innerHTML = values.map(([label, value]) => `
			<div class="metric"><span>${escapeHtml(label)}</span><strong>${escapeHtml(value)}</strong><small>MCDR 2.16.3</small></div>
		`).join("");
	} catch (error) {
		$("#mcdr-status-metrics").innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
	}
}

function mcdrStateLabel(value) {
	const state = String(value || "").split(".").pop();
	return {
		running: "运行中",
		initializing: "初始化",
		initialized: "已初始化",
		pre_stopped: "正在停止",
		stopped: "已停止",
		stopping: "正在停止",
		startup: "正在启动",
	}[state] || value || "-";
}

async function loadRconStatus() {
	try {
		const data = await api("/api/v1/mcdr/status");
		const panel = $("#rcon-panel");
		panel.classList.toggle("disabled", !data.rconOnline);
		$("#rcon-state").textContent = data.rconOnline ? "在线，可直接查询" : "未启用或未连接";
		$("#rcon-command").disabled = !data.rconOnline;
		$("#rcon-send").disabled = !data.rconOnline;
	} catch (error) {
		$("#rcon-state").textContent = error.message;
	}
}

async function loadPreferences() {
	try {
		const data = await api("/api/v1/mcdr/preferences");
		const form = $("#mcdr-preference-form");
		if (data.default?.language) form.elements.consoleLanguage.value = data.default.language;
	} catch (error) {
		notify(error.message, true);
	}
}

function findAuthUser(username) {
	return (authUsersState.users || []).find((user) => user.username.toLowerCase() === String(username || "").toLowerCase());
}

function renderAuthUsers() {
	const target = $("#auth-user-list");
	const users = authUsersState.users || [];
	const enabledUsers = users.filter((user) => user.enabled).length;
	const currentUser = authUsersState.currentUser;
	const currentLabel = currentUser
		? `${currentUser.displayName || currentUser.username}${currentUser.local ? "（本机免登录）" : "（远程会话）"}`
		: "未登录";
	$("#auth-status-note").innerHTML = `
		<span>外部登录：<strong>${authUsersState.remoteLoginEnabled ? "已开放" : "已关闭"}</strong> · 启用账号 ${enabledUsers}/${users.length} · 当前：${escapeHtml(currentLabel)}</span>
		<span>SSH 公钥合并文件：<code>${escapeHtml(authUsersState.authorizedKeysPath || "-")}</code></span>
	`;
	if (!users.length) {
		target.innerHTML = '<div class="empty">尚未创建登录用户。外部登录关闭时，本机仍可免登录管理。</div>';
		renderIcons();
		return;
	}
	target.innerHTML = users.map((user) => {
		const keys = user.publicKeys || [];
		const keyBadges = keys.slice(0, 3).map((key) =>
			`<span class="tag" title="${escapeHtml(key.fingerprint)}">${escapeHtml(key.label || key.algorithm)}</span>`
		);
		if (keys.length > 3) keyBadges.push(`<span class="tag">+${keys.length - 3}</span>`);
		const lastLogin = user.lastLoginAt ? formatPluginDate(user.lastLoginAt) : "从未登录";
		return `
			<article class="auth-user-row">
				<div class="auth-user-main">
					<div class="auth-user-title">
						<strong>${escapeHtml(user.displayName || user.username)}</strong>
						<code>${escapeHtml(user.username)}</code>
						<span class="tag ${user.enabled ? "success" : "warning"}">${user.enabled ? "已启用" : "已禁用"}</span>
						<span class="tag">${escapeHtml(user.role === "admin" ? "管理员" : user.role)}</span>
					</div>
					<div class="auth-user-meta">
						<span>上次登录：${escapeHtml(lastLogin)}</span>
						<span>活跃会话：${Number(user.activeSessions || 0)}</span>
						<span>SSH 公钥：${keys.length}</span>
					</div>
					${keyBadges.length ? `<div class="auth-key-summary">${keyBadges.join("")}</div>` : ""}
				</div>
				<div class="player-actions">
					<button class="button secondary auth-user-edit" data-username="${escapeHtml(user.username)}">编辑 / 密钥</button>
					<button class="button secondary auth-user-revoke" data-username="${escapeHtml(user.username)}" ${Number(user.activeSessions || 0) > 0 ? "" : "disabled"}>撤销会话</button>
				</div>
			</article>
		`;
	}).join("");
	renderIcons();
}

async function loadAuthUsers() {
	try {
		const [data, auth] = await Promise.all([
			api("/api/v1/auth/users"),
			api("/api/v1/auth/status"),
		]);
		authUsersState = {
			remoteLoginEnabled: Boolean(data.remoteLoginEnabled),
			authorizedKeysPath: data.authorizedKeysPath || "",
			users: data.users || [],
			currentUser: auth.user || null,
		};
		const toggle = $("#remote-login-enabled");
		if (toggle) toggle.checked = authUsersState.remoteLoginEnabled;
		renderAuthUsers();
		const dialog = $("#user-dialog");
		if (dialog?.open && editingAuthUsername) {
			const editing = findAuthUser(editingAuthUsername);
			if (editing) updateUserDialogState(editing);
			else closeUserDialog();
		}
	} catch (error) {
		$("#auth-user-list").innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
	}
}

function renderUserPublicKeys(user) {
	const target = $("#user-public-keys");
	const keys = user?.publicKeys || [];
	$("#user-key-count").textContent = keys.length;
	if (!keys.length) {
		target.innerHTML = '<div class="empty">尚未上传 SSH 公钥</div>';
		renderIcons();
		return;
	}
	target.innerHTML = keys.map((key) => `
		<div class="key-row">
			<div>
				<strong>${escapeHtml(key.label || "SSH 公钥")}</strong>
				<code>${escapeHtml(key.fingerprint)}</code>
				<small>${escapeHtml(key.algorithm)} · ${escapeHtml(formatPluginDate(key.createdAt))}</small>
			</div>
			<button class="icon-button danger auth-key-remove" data-username="${escapeHtml(user.username)}" data-key-id="${escapeHtml(key.id)}" title="删除 SSH 公钥" aria-label="删除 SSH 公钥">
				<i data-lucide="trash-2"></i>
			</button>
		</div>
	`).join("");
	renderIcons();
}

function updateUserDialogState(user) {
	if (!user) return;
	const enabledCount = (authUsersState.users || []).filter((item) => item.enabled).length;
	const locked = authUsersState.remoteLoginEnabled && user.enabled && enabledCount <= 1;
	const currentRemote = authUsersState.currentUser
		&& !authUsersState.currentUser.local
		&& authUsersState.currentUser.username.toLowerCase() === user.username.toLowerCase();
	const enabledInput = $("#user-enabled");
	enabledInput.checked = Boolean(user.enabled);
	enabledInput.disabled = locked || Boolean(currentRemote && user.enabled);
	enabledInput.title = locked
		? "外部登录开启时至少保留一个启用账号"
		: currentRemote ? "不能在当前远程会话中禁用自己" : "";
	const deleteButton = $("#user-delete");
	deleteButton.disabled = locked || Boolean(currentRemote);
	deleteButton.title = locked
		? "外部登录开启时无法删除最后一个启用账号"
		: currentRemote ? "不能在当前远程会话中删除自己" : "";
	$("#user-session-info").textContent = `活跃会话 ${Number(user.activeSessions || 0)} · 上次登录 ${user.lastLoginAt ? formatPluginDate(user.lastLoginAt) : "从未"}`;
	$("#user-revoke-sessions").disabled = Number(user.activeSessions || 0) <= 0;
	renderUserPublicKeys(user);
}

function openUserDialog(username = null) {
	const user = username ? findAuthUser(username) : null;
	const dialog = $("#user-dialog");
	const form = $("#user-form");
	form.reset();
	editingAuthUsername = user ? user.username : null;
	const usernameInput = $("#user-username");
	usernameInput.disabled = Boolean(user);
	usernameInput.value = user?.username || "";
	$("#user-display-name").value = user?.displayName || "";
	$("#user-password").value = "";
	$("#user-key-file").value = "";
	$("#user-key-text").value = "";
	$("#user-key-label").value = "";
	$("#user-dialog-title").textContent = user ? "编辑用户" : "新增用户";
	$("#user-dialog-eyebrow").textContent = user ? "远程账号 · 账号与密钥" : "远程账号 · 新建";
	$("#user-password-label").textContent = user ? "重置密码（留空不修改）" : "初始密码（至少 10 位）";
	$("#user-password").required = !user;
	$("#user-edit-section").classList.toggle("hidden", !user);
	$("#user-delete").classList.toggle("hidden", !user);
	$("#user-save-label").textContent = user ? "保存账号" : "创建账号";
	if (user) {
		updateUserDialogState(user);
	} else {
		$("#user-public-keys").innerHTML = "";
		$("#user-key-count").textContent = "0";
	}
	if (!dialog.open) dialog.showModal();
	renderIcons();
}

function closeUserDialog() {
	const dialog = $("#user-dialog");
	if (dialog?.open) dialog.close();
	editingAuthUsername = null;
}

async function refreshAuthAfterMutation() {
	const auth = await api("/api/v1/auth/status");
	if (!auth.local && !auth.authenticated) {
		location.replace("/login");
		return false;
	}
	await loadAuthUsers();
	return true;
}

function pluginPersonNames(people) {
	const entries = Array.isArray(people) ? people : people ? [people] : [];
	return entries
		.map((person) => typeof person === "string" ? person : person?.name || "")
		.filter(Boolean)
		.join("、");
}

function pluginFileBase(path) {
	const parts = String(path || "").split(/[\\/]/).filter(Boolean);
	return parts[parts.length - 1] || "";
}

function safeHttpUrl(value) {
	const raw = String(value || "").trim();
	if (!/^https?:\/\//i.test(raw)) return "";
	try {
		const parsed = new URL(raw);
		if (parsed.protocol === "http:" || parsed.protocol === "https:") {
			return parsed.href;
		}
	} catch {
		// Ignore malformed or non-web links from third-party metadata.
	}
	return "";
}

function pluginLinkHtml(url, label) {
	const safe = safeHttpUrl(url);
	if (!safe) return "";
	return `<a href="${escapeHtml(safe)}" target="_blank" rel="noopener noreferrer">${escapeHtml(label)}</a>`;
}

function formatPluginDate(value) {
	if (!value) return "";
	const parsed = new Date(value);
	return Number.isNaN(parsed.getTime()) ? String(value) : parsed.toLocaleString();
}

function dependencyEntries(value) {
	return Object.entries(value || {}).filter(([id]) => id);
}

function dependencyChips(entries) {
	if (!entries.length) return '<span class="tag">无</span>';
	return entries.map(([id, requirement]) => `
		<span class="dependency-chip">${escapeHtml(id)}${requirement ? ` ${escapeHtml(requirement)}` : ""}</span>
	`).join("");
}

function renderLoadedPlugin(plugin) {
	const authors = pluginPersonNames(plugin.authors);
	const maintainers = pluginPersonNames(plugin.maintainers);
	const repository = safeHttpUrl(plugin.repository || plugin.links?.source || plugin.links?.homepage);
	const documentation = safeHttpUrl(plugin.links?.documentation);
	const dependencies = dependencyEntries(plugin.dependencies);
	const fileName = plugin.fileName || pluginFileBase(plugin.file);
	const description = plugin.description || Object.values(plugin.descriptionByLanguage || {})[0] || "";
	const tags = ['<span class="tag success">已加载</span>'];
	if (plugin.builtin) tags.push('<span class="tag">内置</span>');
	if (plugin.license) tags.push(`<span class="tag">${escapeHtml(plugin.license)}</span>`);
	const metaItems = [];
	metaItems.push(`<span>ID: <code>${escapeHtml(plugin.id)}</code></span>`);
	if (authors) metaItems.push(`<span>作者：${escapeHtml(authors)}</span>`);
	if (maintainers) metaItems.push(`<span>维护：${escapeHtml(maintainers)}</span>`);
	if (fileName) metaItems.push(`<span>文件：<code>${escapeHtml(fileName)}</code></span>`);
	if (repository) metaItems.push(`<span>${pluginLinkHtml(repository, "仓库")}</span>`);
	if (documentation) metaItems.push(`<span>${pluginLinkHtml(documentation, "文档")}</span>`);
	const actions = plugin.builtin ? "" : `
		<div class="player-actions">
			<button class="button secondary plugin-action" data-action="reload" data-id="${escapeHtml(plugin.id)}">重载</button>
			<button class="button secondary plugin-action" data-action="disable" data-id="${escapeHtml(plugin.id)}">禁用</button>
			<button class="button danger plugin-action" data-action="unload" data-id="${escapeHtml(plugin.id)}">卸载</button>
		</div>
	`;
	return `
		<article class="plugin-row">
			<div class="plugin-info">
				<div class="plugin-title">
					<strong>${escapeHtml(plugin.name || plugin.id)}</strong>
					<small>${escapeHtml(plugin.version)}</small>
					${tags.join("")}
				</div>
				${description ? `<p class="plugin-description">${escapeHtml(description)}</p>` : ""}
				<div class="plugin-meta">${metaItems.join("")}</div>
				${dependencies.length ? `<div class="plugin-dependencies">${dependencies.map(([id, requirement]) => `<span class="dependency-chip">${escapeHtml(id)} ${escapeHtml(requirement)}</span>`).join("")}</div>` : ""}
			</div>
			${actions}
		</article>
	`;
}

async function loadPlugins() {
	const list = $("#plugin-list");
	try {
		const payload = await api("/api/v1/mcdr/plugins");
		const loaded = payload.loaded || [];
		const disabled = payload.disabled || [];
		const unloaded = payload.unloaded || [];
		const sections = loaded.map(renderLoadedPlugin);
		disabled.forEach((plugin) => sections.push(`
			<article class="plugin-row">
				<div class="plugin-info">
					<div class="plugin-title"><strong>${escapeHtml(plugin.name)}</strong><span class="tag warning">已禁用</span></div>
					<p>${escapeHtml(pluginFileBase(plugin.file) || plugin.name)}</p>
				</div>
				<div class="player-actions">
					<button class="button secondary plugin-action" data-action="enable" data-file="${escapeHtml(plugin.file)}">启用</button>
				</div>
			</article>
		`));
		unloaded.forEach((plugin) => sections.push(`
			<article class="plugin-row">
				<div class="plugin-info">
					<div class="plugin-title"><strong>${escapeHtml(plugin.name)}</strong><span class="tag">未加载</span></div>
					<p>${escapeHtml(pluginFileBase(plugin.file) || plugin.name)}</p>
				</div>
				<div class="player-actions">
					<button class="button secondary plugin-action" data-action="load" data-file="${escapeHtml(plugin.file)}">加载</button>
				</div>
			</article>
		`));
		const countLabel = $("#plugin-count-label");
		if (countLabel) {
			countLabel.textContent = `已加载 ${loaded.length} · 已禁用 ${disabled.length} · 未加载 ${unloaded.length}`;
		}
		list.innerHTML = sections.length ? sections.join("") : '<div class="empty">托管模式启动后会显示插件列表</div>';
		renderIcons();
	} catch (error) {
		list.innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
	}
}

function renderPluginCatalogueStatus() {
	const statusTarget = $("#plugin-catalogue-status");
	if (!statusTarget) return;
	const sourceUrl = safeHttpUrl(pluginCatalogueState.source);
	const sourceLabel = sourceUrl ? pluginLinkHtml(sourceUrl, "MCDR 官方插件目录") : "MCDR 官方插件目录";
	const countText = pluginCatalogueState.query
		? `匹配 ${pluginCatalogueState.total} / ${pluginCatalogueState.totalAvailable}`
		: `共 ${pluginCatalogueState.totalAvailable} 个插件`;
	const updatedText = pluginCatalogueState.fetchedAt
		? ` · 目录时间 ${escapeHtml(formatPluginDate(pluginCatalogueState.fetchedAt))}`
		: "";
	const stateTags = [];
	if (pluginCatalogueState.loading) stateTags.push('<span class="tag">正在读取</span>');
	if (pluginCatalogueState.stale) stateTags.push('<span class="tag warning">使用本地缓存</span>');
	if (pluginCatalogueState.warning) stateTags.push(`<span class="tag warning">${escapeHtml(pluginCatalogueState.warning)}</span>`);
	statusTarget.innerHTML = `
		<span>${sourceLabel} · ${escapeHtml(countText)}${updatedText}</span>
		<span>${stateTags.join("")}</span>
	`;
}

function renderCatalogueCard(plugin) {
	const release = plugin.latestRelease || (plugin.releases || [])[0] || {};
	const authors = pluginPersonNames(plugin.authors);
	const repository = safeHttpUrl(plugin.repoUrl || plugin.links?.source);
	const dependencies = dependencyEntries(plugin.dependencies);
	const requirements = plugin.requirements || [];
	const badges = [];
	if (plugin.builtin) badges.push('<span class="tag">内置</span>');
	if (plugin.installed) {
		badges.push(`<span class="tag success">已安装${plugin.installedVersion ? ` v${escapeHtml(plugin.installedVersion)}` : ""}</span>`);
	}
	if (plugin.updateAvailable) badges.push(`<span class="tag warning">有更新 v${escapeHtml(plugin.latestVersion)}</span>`);
	if (plugin.repositoryArchived) badges.push('<span class="tag danger">仓库已归档</span>');
	const metaItems = [];
	if (authors) metaItems.push(`<span><i data-lucide="user"></i>${escapeHtml(authors)}</span>`);
	if (plugin.license) {
		const licenseText = plugin.licenseName || plugin.license;
		metaItems.push(`<span><i data-lucide="scale"></i>${escapeHtml(licenseText)}</span>`);
	}
	if (repository) {
		metaItems.push(`<span><i data-lucide="github"></i>${pluginLinkHtml(repository, plugin.repository || "GitHub 仓库")}</span>`);
	}
	const tagChips = [];
	(plugin.labels || []).slice(0, 4).forEach((label) => tagChips.push(`<span class="tag">${escapeHtml(label)}</span>`));
	if (dependencies.length) tagChips.push(`<span class="tag">插件依赖 ${dependencies.length}</span>`);
	if (requirements.length) tagChips.push(`<span class="tag">Python 依赖 ${requirements.length}</span>`);
	const description = plugin.description || Object.values(plugin.descriptionByLanguage || {})[0] || "暂无描述";
	const versionText = plugin.latestVersion ? `v${plugin.latestVersion}` : "无发布版本";
	const releaseCount = Number(plugin.releaseCount || 0);
	const releaseText = releaseCount
		? `${releaseCount} 个版本${release.fileSize ? ` · ${formatBytes(release.fileSize)}` : ""}`
		: "官方目录暂无发布文件";
	return `
		<article class="catalogue-card">
			<div class="catalogue-card-head">
				<div class="catalogue-card-title">
					<h4>${escapeHtml(plugin.name || plugin.id)}</h4>
					<code class="catalogue-id">${escapeHtml(plugin.id)}</code>
				</div>
				<span class="tag">${escapeHtml(versionText)}</span>
			</div>
			<p class="catalogue-description">${escapeHtml(description)}</p>
			${metaItems.length ? `<div class="catalogue-meta">${metaItems.join("")}</div>` : ""}
			${badges.length || tagChips.length ? `<div class="catalogue-tags">${badges.join("")}${tagChips.join("")}</div>` : ""}
			<div class="catalogue-card-footer">
				<span>${escapeHtml(releaseText)}</span>
				<button class="button secondary catalogue-open" data-plugin-id="${escapeHtml(plugin.id)}">查看 / 安装</button>
			</div>
		</article>
	`;
}

function renderPluginCatalogue() {
	renderPluginCatalogueStatus();
	const target = $("#plugin-catalogue-list");
	if (!target) return;
	if (pluginCatalogueState.loading && !pluginCatalogueState.loaded) {
		target.innerHTML = '<div class="empty">正在读取 MCDR 官方插件目录</div>';
	} else if (!pluginCatalogueState.loaded && pluginCatalogueState.warning) {
		target.innerHTML = `<div class="empty">${escapeHtml(pluginCatalogueState.warning)}</div>`;
	} else if (!pluginCatalogueState.items.length) {
		target.innerHTML = `<div class="empty">${pluginCatalogueState.query ? "没有匹配的官方插件" : "官方目录中没有可安装的插件"}</div>`;
	} else {
		target.innerHTML = pluginCatalogueState.items.map(renderCatalogueCard).join("");
	}
	const previous = $("#catalogue-prev");
	const next = $("#catalogue-next");
	const label = $("#catalogue-page-label");
	if (label) label.textContent = `第 ${pluginCatalogueState.page} / ${pluginCatalogueState.totalPages} 页`;
	if (previous) previous.disabled = pluginCatalogueState.loading || pluginCatalogueState.page <= 1;
	if (next) next.disabled = pluginCatalogueState.loading || pluginCatalogueState.page >= pluginCatalogueState.totalPages;
	const refreshButton = $("#plugin-catalogue-refresh");
	if (refreshButton) refreshButton.disabled = pluginCatalogueState.loading;
	renderIcons();
}

async function loadPluginCatalogue({ force = false, page = null, query = null } = {}) {
	const requestId = ++pluginCatalogueRequestId;
	if (query !== null) pluginCatalogueState.query = String(query || "").trim();
	if (page !== null) pluginCatalogueState.page = Math.max(1, Number(page) || 1);
	pluginCatalogueState.loading = true;
	renderPluginCatalogue();
	const params = new URLSearchParams({
		q: pluginCatalogueState.query,
		page: String(pluginCatalogueState.page),
		perPage: String(pluginCatalogueState.perPage),
	});
	if (force) params.set("refresh", "1");
	try {
		const data = await api(`/api/v1/mcdr/plugins/catalogue?${params.toString()}`);
		if (requestId !== pluginCatalogueRequestId) return;
		pluginCatalogueState.items = data.items || [];
		pluginCatalogueState.page = Number(data.page || 1);
		pluginCatalogueState.total = Number(data.total || 0);
		pluginCatalogueState.totalAvailable = Number(data.totalAvailable || 0);
		pluginCatalogueState.totalPages = Math.max(1, Number(data.totalPages || 1));
		pluginCatalogueState.source = data.source || "";
		pluginCatalogueState.fetchedAt = data.fetchedAt || "";
		pluginCatalogueState.stale = Boolean(data.stale);
		pluginCatalogueState.warning = data.warning || "";
		pluginCatalogueState.loaded = true;
		pluginCatalogueState.loading = false;
		renderPluginCatalogue();
	} catch (error) {
		if (requestId !== pluginCatalogueRequestId) return;
		pluginCatalogueState.loading = false;
		pluginCatalogueState.warning = error.message;
		if (!pluginCatalogueState.loaded) {
			$("#plugin-catalogue-list").innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
		}
		renderPluginCatalogue();
	}
}

function updatePluginDetailRelease() {
	const plugin = selectedCataloguePlugin;
	const versionSelect = $("#plugin-detail-version");
	if (!plugin || !versionSelect) return;
	const release = (plugin.releases || []).find((entry) => entry.version === versionSelect.value) || plugin.latestRelease;
	if (!release) {
		$("#plugin-detail-description").textContent = plugin.description || Object.values(plugin.descriptionByLanguage || {})[0] || "暂无描述";
		$("#plugin-detail-release-meta").innerHTML = '<span class="tag warning">官方目录暂无发布文件</span>';
		$("#plugin-detail-dependencies").innerHTML = dependencyChips(dependencyEntries(plugin.dependencies));
		$("#plugin-detail-requirements").innerHTML = dependencyChips(
			(plugin.requirements || []).map((requirement) => [requirement, ""]),
		);
		$("#plugin-detail-install").disabled = true;
		$("#plugin-detail-install-label").textContent = "暂无可用版本";
		return;
	}
	const description = release.description || plugin.description || Object.values(plugin.descriptionByLanguage || {})[0] || "暂无描述";
	$("#plugin-detail-description").textContent = description;
	const releaseFacts = [];
	if (release.fileSize) releaseFacts.push(`<span>大小 ${escapeHtml(formatBytes(release.fileSize))}</span>`);
	if (release.createdAt) releaseFacts.push(`<span>发布 ${escapeHtml(formatPluginDate(release.createdAt))}</span>`);
	if (release.downloadCount) releaseFacts.push(`<span>下载 ${escapeHtml(release.downloadCount)}</span>`);
	if (release.fileName) releaseFacts.push(`<span>文件 <code>${escapeHtml(release.fileName)}</code></span>`);
	if (release.sha256) releaseFacts.push(`<span>SHA-256 <code>${escapeHtml(release.sha256)}</code></span>`);
	$("#plugin-detail-release-meta").innerHTML = releaseFacts.join("") || '<span class="tag">无发布信息</span>';
	$("#plugin-detail-dependencies").innerHTML = dependencyChips(dependencyEntries(release.dependencies || plugin.dependencies));
	$("#plugin-detail-requirements").innerHTML = dependencyChips(
		(release.requirements || plugin.requirements || []).map((requirement) => [requirement, ""]),
	);
	const installButton = $("#plugin-detail-install");
	const installLabel = $("#plugin-detail-install-label");
	const sameVersion = Boolean(plugin.installedVersion && plugin.installedVersion === release.version);
	const canInstall = Boolean(release && !plugin.builtin && !sameVersion);
	installButton.disabled = !canInstall || installButton.dataset.pending === "true";
	if (installLabel) {
		installLabel.textContent = plugin.builtin
			? "内置插件无需安装"
			: sameVersion
				? "当前版本已安装"
				: "安装所选版本";
	}
}

function openPluginDetail(pluginId) {
	const plugin = pluginCatalogueState.items.find((item) => item.id === pluginId);
	if (!plugin) return;
	selectedCataloguePlugin = plugin;
	$("#plugin-detail-id").textContent = `MCDR 插件 · ${plugin.id}`;
	$("#plugin-detail-title").textContent = plugin.name || plugin.id;
	const repository = safeHttpUrl(plugin.repoUrl || plugin.links?.source);
	const licenseText = plugin.licenseName || plugin.license || "";
	const licenseLink = pluginLinkHtml(plugin.licenseUrl, licenseText);
	const authors = pluginPersonNames(plugin.authors) || "未知";
	const maintainers = pluginPersonNames(plugin.maintainers) || "未提供";
	const metaRows = [
		["插件 ID", `<code>${escapeHtml(plugin.id)}</code>`],
		["最新版本", escapeHtml(plugin.latestVersion || "-")],
		["作者", escapeHtml(authors)],
		["维护者", escapeHtml(maintainers)],
		["许可证", licenseLink || escapeHtml(licenseText || "未提供")],
		["仓库", repository ? pluginLinkHtml(repository, plugin.repository || repository) : "未提供"],
		["标签", (plugin.labels || []).length ? escapeHtml(plugin.labels.join("、")) : "未提供"],
	];
	$("#plugin-detail-meta").innerHTML = metaRows.map(([label, value]) => `<dt>${escapeHtml(label)}</dt><dd>${value}</dd>`).join("");
	const releases = plugin.releases?.length ? plugin.releases : plugin.latestRelease ? [plugin.latestRelease] : [];
	const versionSelect = $("#plugin-detail-version");
	if (releases.length) {
		versionSelect.innerHTML = releases.map((release) => {
			const suffixes = [];
			if (release.version === plugin.latestVersion) suffixes.push("最新");
			if (release.version === plugin.installedVersion) suffixes.push("已安装");
			if (release.prerelease) suffixes.push("预发布");
			return `<option value="${escapeHtml(release.version)}">v${escapeHtml(release.version)}${suffixes.length ? ` · ${escapeHtml(suffixes.join(" · "))}` : ""}</option>`;
		}).join("");
		versionSelect.value = releases.some((release) => release.version === plugin.latestVersion)
			? plugin.latestVersion
			: releases[0]?.version || "";
	} else {
		versionSelect.innerHTML = '<option value="">暂无可用版本</option>';
		versionSelect.value = "";
	}
	const installButton = $("#plugin-detail-install");
	delete installButton.dataset.pending;
	updatePluginDetailRelease();
	const dialog = $("#plugin-detail-dialog");
	if (!dialog.open) dialog.showModal();
	renderIcons();
}

function closePluginDetail() {
	const dialog = $("#plugin-detail-dialog");
	if (dialog?.open) dialog.close();
}

function schedulePluginRefreshAfterInstall() {
	[1500, 4000, 8000].forEach((delay) => {
		setTimeout(() => {
			if (activeView !== "plugins") return;
			loadPlugins();
			loadPluginCatalogue();
		}, delay);
	});
}

async function installSelectedCataloguePlugin() {
	const plugin = selectedCataloguePlugin;
	const button = $("#plugin-detail-install");
	const label = $("#plugin-detail-install-label");
	if (!plugin || !button || button.dataset.pending === "true") return;
	const version = $("#plugin-detail-version").value;
	if (!version) return;
	button.dataset.pending = "true";
	button.disabled = true;
	if (label) label.textContent = "提交安装任务中...";
	try {
		const result = await post("/api/v1/mcdr/plugins/catalogue/install", {
			id: plugin.id,
			version,
		});
		if (result.alreadyInstalled) {
			notify(`${plugin.name || plugin.id} ${version} 已安装`);
		} else {
			notify(`已提交 ${plugin.name || plugin.id} ${version}，MCDR 将校验 SHA-256 后安装`);
		}
		closePluginDetail();
		schedulePluginRefreshAfterInstall();
	} catch (error) {
		delete button.dataset.pending;
		updatePluginDetailRelease();
		notify(error.message, true);
	}
}

async function loadDatabase() {
	const target = $("#database-metrics");
	try {
		const data = await api("/api/v1/database/overview");
		const values = [
			["备份", data.backup_count],
			["文件对象", data.file_object_count],
			["Blob", data.blob_count],
			["Chunk", data.chunk_count],
			["Pack", data.pack_count],
			["数据库大小", formatBytes(data.db_file_size)],
		];
		target.innerHTML = values.map(([label, value]) => `
			<div class="metric"><span>${escapeHtml(label)}</span><strong>${escapeHtml(value ?? "-")}</strong><small>Prime Backup</small></div>
		`).join("");
	} catch (error) {
		target.innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
	}
}

function renderPendingUpdateBanner(pending) {
	const banner = $("#pending-update-banner");
	if (!banner) return;
	if (!pending || !pending.version) {
		banner.classList.add("hidden");
		return;
	}
	const staged = pending.status === "staged";
	banner.classList.remove("hidden");
	banner.classList.toggle("staged", staged);
	$("#pending-update-title").textContent = staged
		? `更新已暂存：v${pending.version}`
		: `更新已下载：v${pending.version}`;
	$("#pending-update-text").textContent = staged
		? "请重新运行 PrimeBackup 启动脚本（启动PrimeBackup.bat / Start-PrimeBackup.ps1），启动时会自动替换 Manager Agent 并加载最新模组。"
		: `安装包已下载到 ${pending.jarPath || "当前实例 updates 目录"}。点击“停止服务并应用更新”后可完成版本切换准备。`;
	const applyButton = $("#apply-pending-update");
	if (applyButton) {
		applyButton.classList.toggle("hidden", staged);
		applyButton.disabled = false;
		applyButton.innerHTML = '<i data-lucide="package-check"></i>停止服务并应用更新';
	}
	const link = $("#pending-update-release-link");
	const releaseUrl = safeHttpUrl(pending.releaseUrl);
	if (link) {
		link.classList.toggle("hidden", !releaseUrl);
		if (releaseUrl) link.href = releaseUrl;
	}
	renderIcons();
}

function renderUpdateStatus(result) {
	const target = $("#update-result");
	if (!target) return;
	const repo = safeHttpUrl(result?.repositoryUrl || repositoryUrl);
	if (repo) {
		const repoLink = $("#update-repository-link");
		if (repoLink) {
			repoLink.href = repo;
			repoLink.textContent = repo;
		}
	}
	const pending = result?.pendingUpdate || result?.download?.pendingUpdate || null;
	renderPendingUpdateBanner(pending);
	if (!result || result.checked === false) {
		target.className = "update-result";
		if (pending) {
			target.innerHTML = `
				<strong><i data-lucide="download"></i>更新包已准备好：v${escapeHtml(pending.version)}</strong>
				<span>${pending.status === "staged" ? "已暂存到 mods 目录并准备好新 Agent，请重新运行启动脚本。" : "已自动下载并校验，可停止服务并应用更新。"}</span>
				${pending.status === "staged"
					? ""
					: '<button class="button primary apply-update-action" type="button"><i data-lucide="package-check"></i>停止服务并应用更新</button>'}
			`;
		} else {
			target.textContent = result?.message || "点击“检查更新”访问 GitHub Release 获取最新版本信息。";
		}
		renderIcons();
		return;
	}
	const latest = result.latestVersion ? `v${result.latestVersion}` : "";
	const releaseUrl = safeHttpUrl(result.htmlUrl);
	const hasError = Boolean(result.error) || /无法|不存在|私有|令牌|拒绝|失败|中断/.test(String(result.message || ""));
	const downloadFailed = result.download && result.download.success === false;
	if (result.updateAvailable) {
		target.className = `update-result ${downloadFailed ? "warning" : "available"}`;
		target.innerHTML = `
			<strong><i data-lucide="${downloadFailed ? "triangle-alert" : "sparkles"}"></i>${downloadFailed ? "发现新版本，但自动下载失败" : `发现新版本 ${escapeHtml(latest)} 并已自动下载`}</strong>
			<span>${result.prerelease ? "预发布版本" : "正式版本"} · ${result.authenticated ? "已通过 GitHub 令牌认证" : "公开接口检查"}</span>
			${downloadFailed ? `<span>${escapeHtml(result.download.message || "更新包下载失败")}</span><button class="button secondary retry-download-action" type="button"><i data-lucide="download"></i>重试下载更新</button>` : ""}
			${pending && pending.status === "staged"
				? `<span>更新已暂存到 ${escapeHtml(pending.modPath || "mods 目录")}，请重新运行启动脚本。</span>`
				: pending
					? `<span>安装包：<code>${escapeHtml(pending.jarPath || "")}</code></span><button class="button primary apply-update-action" type="button"><i data-lucide="package-check"></i>停止服务并应用更新</button>`
					: ""}
			${releaseUrl ? `<a href="${escapeHtml(releaseUrl)}" target="_blank" rel="noreferrer">打开 GitHub Release 发布页</a>` : ""}
			${result.notes ? `<pre>${escapeHtml(result.notes)}</pre>` : ""}
		`;
	} else if (hasError) {
		target.className = "update-result warning";
		target.innerHTML = `
			<strong><i data-lucide="triangle-alert"></i>更新检查未完成</strong>
			<span>${escapeHtml(result.message || "无法访问 GitHub")}</span>
			<span>私有仓库需要设置环境变量 <code>GITHUB_TOKEN</code> 或 <code>PRIMEBACKUP_GITHUB_TOKEN</code>；公开仓库无需令牌。</span>
		`;
	} else {
		target.className = "update-result current";
		target.innerHTML = `
			<strong><i data-lucide="circle-check"></i>${escapeHtml(result.message || "当前已是最新版本")}</strong>
			<span>当前：v${escapeHtml(result.currentVersion || appVersion)}${latest ? ` · 最新：${escapeHtml(latest)}` : ""}</span>
			${releaseUrl ? `<a href="${escapeHtml(releaseUrl)}" target="_blank" rel="noreferrer">查看 GitHub Release</a>` : ""}
		`;
	}
	renderIcons();
}

async function loadUpdateStatus() {
	try {
		renderUpdateStatus(await api("/api/v1/update"));
	} catch (error) {
		renderUpdateStatus({ checked: true, error: "request_failed", message: error.message });
	}
}

async function checkForUpdate() {
	const button = $("#check-update");
	if (!button || button.disabled) return;
	const original = button.innerHTML;
	button.disabled = true;
	button.innerHTML = '<i data-lucide="loader-circle"></i>正在检查并下载...';
	renderIcons();
	const target = $("#update-result");
	if (target) {
		target.className = "update-result";
		target.textContent = "正在检查 GitHub Release 并自动下载可用更新...";
	}
	try {
		const result = await post("/api/v1/update/check");
		renderUpdateStatus(result);
		if (result.updateAvailable && result.download?.success) {
			notify(`发现新版本 v${result.latestVersion}，更新包已自动下载`);
		} else if (result.updateAvailable) {
			notify(`发现新版本 v${result.latestVersion}，但下载失败`, true);
		} else if (result.error || /无法|私有|不存在|拒绝|令牌/.test(String(result.message || ""))) {
			notify(result.message || "更新检查未完成", true);
		} else {
			notify(result.message || "当前已是最新版本");
		}
	} catch (error) {
		renderUpdateStatus({ checked: true, error: "request_failed", message: error.message });
		notify(error.message, true);
	} finally {
		button.disabled = false;
		button.innerHTML = original;
		renderIcons();
	}
}

async function retryDownloadUpdate() {
	const buttons = $$(".retry-download-action");
	buttons.forEach((button) => {
		button.disabled = true;
		button.innerHTML = '<i data-lucide="loader-circle"></i>正在下载...';
	});
	renderIcons();
	try {
		const result = await post("/api/v1/update/download");
		renderUpdateStatus(result);
		notify(`更新包 v${result.latestVersion || ""} 已下载并校验`);
	} catch (error) {
		notify(error.message, true);
		await loadUpdateStatus();
	}
}

async function applyPendingUpdate() {
	const button = $("#apply-pending-update");
	const actionButtons = $$("#apply-pending-update, .apply-update-action");
	if (actionButtons.some((item) => item.disabled)) return;
	if (!confirm("将停止 Minecraft 与 MCDR，并应用已下载的更新包。确认继续？")) return;
	actionButtons.forEach((item) => {
		item.disabled = true;
		item.innerHTML = '<i data-lucide="loader-circle"></i>正在停止服务并应用...';
	});
	renderIcons();
	try {
		const result = await post("/api/v1/update/apply");
		renderPendingUpdateBanner(result.pendingUpdate);
		notify(result.message || "更新已暂存，请重新运行 PrimeBackup 启动脚本");
		await loadUpdateStatus();
		await loadStatus();
	} catch (error) {
		notify(error.message, true);
		await loadUpdateStatus();
		if (button) button.disabled = false;
	} finally {
		renderIcons();
	}
}

function renderActivity(message) {
	const list = $("#activity-list");
	list.querySelector(".empty")?.remove();
	const item = document.createElement("li");
	item.textContent = `${new Date().toLocaleTimeString()} · ${message}`;
	list.prepend(item);
	while (list.children.length > 8) list.lastElementChild.remove();
}

const messageCategoryLabels = {
	startup: "启动初始化",
	server: "服务器",
	backup: "备份",
	security: "安全",
	config: "配置",
	port: "端口",
	system: "系统",
};

const messageSeverityLabels = {
	info: "通知",
	warning: "警告",
	error: "错误",
};

function startupSourceLabel(discovery) {
	if (!discovery || !discovery.scriptPath) return "默认 Java 参数（未发现原启动脚本）";
	const script = String(discovery.scriptPath).split(/[\\/]/).pop() || discovery.scriptPath;
	if (discovery.used) return `原脚本：${script}（已采用）`;
	return `原脚本：${script}（现有配置未改写）`;
}

function formatMessageTime(value) {
	const timestamp = Number(value || 0);
	if (!timestamp) return "-";
	return new Date(timestamp).toLocaleString("zh-CN", {
		year: "numeric",
		month: "2-digit",
		day: "2-digit",
		hour: "2-digit",
		minute: "2-digit",
		second: "2-digit",
		hour12: false,
	});
}

function messageCategoryLabel(category) {
	return messageCategoryLabels[category] || category || "系统";
}

function messageSeverityLabel(severity) {
	return messageSeverityLabels[severity] || "通知";
}

function updateMessageBadge(count) {
	messageState.unreadCount = Math.max(0, Number(count) || 0);
	const badge = $("#message-unread-badge");
	if (badge) {
		badge.textContent = messageState.unreadCount > 99 ? "99+" : String(messageState.unreadCount);
		badge.classList.toggle("hidden", messageState.unreadCount === 0);
	}
	const markAll = $("#mark-all-messages-read");
	if (markAll) markAll.disabled = messageState.unreadCount === 0;
}

function renderMessages() {
	const target = $("#message-list");
	if (!target) return;
	const items = messageState.filter === "unread"
		? messageState.items.filter((item) => !item.readAt)
		: messageState.items;
	$$(".message-filter").forEach((button) => {
		button.classList.toggle("active", button.dataset.messageFilter === messageState.filter);
	});
	if (!items.length) {
		target.innerHTML = `<div class="empty">${messageState.filter === "unread" ? "没有未读消息" : "暂无消息"}</div>`;
		return;
	}
	target.innerHTML = items.map((item) => {
		const unread = !item.readAt;
		const severity = ["info", "warning", "error"].includes(item.severity) ? item.severity : "info";
		return `
			<button class="message-item ${unread ? "unread" : ""}" type="button" data-message-id="${escapeHtml(item.id)}">
				<span class="message-unread-dot" aria-hidden="true"></span>
				<span class="message-item-main">
					<span class="message-item-head">
						<span class="message-item-title">${escapeHtml(item.title)}</span>
						<span class="message-item-tags">
							<span class="tag severity-${severity}">${escapeHtml(messageSeverityLabel(severity))}</span>
							<span class="tag">${escapeHtml(messageCategoryLabel(item.category))}</span>
						</span>
					</span>
					<span class="message-item-summary">${escapeHtml(item.summary || "点击查看消息详情")}</span>
				</span>
				<time class="message-item-time">${escapeHtml(formatMessageTime(item.createdAt))}</time>
			</button>
		`;
	}).join("");
}

async function loadMessages() {
	if (messageState.loading) return;
	messageState.loading = true;
	try {
		const payload = await api("/api/v1/messages?limit=200");
		messageState.items = Array.isArray(payload.messages) ? payload.messages : [];
		messageState.total = Number(payload.total || messageState.items.length);
		updateMessageBadge(payload.unreadCount);
		renderMessages();
	} catch (error) {
		const target = $("#message-list");
		if (target && activeView === "messages") {
			target.innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
		}
	} finally {
		messageState.loading = false;
	}
}

function renderMessageDialog(detail) {
	const severity = ["info", "warning", "error"].includes(detail.severity) ? detail.severity : "info";
	$("#message-dialog-meta").textContent =
		`${messageSeverityLabel(severity)} · ${messageCategoryLabel(detail.category)} · ${formatMessageTime(detail.createdAt)}`;
	$("#message-dialog-title").textContent = detail.title || "消息详情";
	$("#message-dialog-summary").textContent = detail.summary || "";
	$("#message-dialog-summary").classList.toggle("hidden", !detail.summary);
	$("#message-dialog-body").textContent = detail.body || "";
	$("#message-dialog-body").classList.toggle("hidden", !detail.body);
	const grid = $("#message-detail-grid");
	const details = Array.isArray(detail.details) ? detail.details : [];
	grid.classList.toggle("hidden", details.length === 0);
	grid.innerHTML = details.map((item) => `
		<div><dt>${escapeHtml(item.label || "")}</dt><dd>${escapeHtml(item.value || "")}</dd></div>
	`).join("");
	const deleteButton = $("#message-dialog-delete");
	deleteButton.dataset.messageId = detail.id || "";
	deleteButton.disabled = !detail.id;
}

async function openMessage(id) {
	let item = messageState.items.find((entry) => entry.id === id);
	try {
		let detail;
		if (item && !item.readAt) {
			const response = await post("/api/v1/messages/read", { id });
			detail = response.message;
			updateMessageBadge(response.unreadCount);
			messageState.items = messageState.items.map((entry) => (
				entry.id === id ? { ...entry, readAt: detail?.readAt || Date.now() } : entry
			));
			renderMessages();
		} else {
			detail = await api(`/api/v1/messages/detail?id=${encodeURIComponent(id)}`);
		}
		if (!detail) throw new Error("消息不存在");
		messageState.selectedId = id;
		messageState.selectedDetail = detail;
		renderMessageDialog(detail);
		const dialog = $("#message-dialog");
		if (!dialog.open) dialog.showModal();
		renderIcons();
	} catch (error) {
		notify(error.message, true);
		await loadMessages();
	}
}

function closeMessageDialog() {
	const dialog = $("#message-dialog");
	if (dialog?.open) dialog.close();
}

async function markAllMessagesRead() {
	if (messageState.unreadCount === 0) return;
	try {
		const result = await post("/api/v1/messages/read-all");
		updateMessageBadge(result.unreadCount);
		await loadMessages();
		notify("全部消息已标为已读");
	} catch (error) {
		notify(error.message, true);
	}
}

async function deleteSelectedMessage() {
	const id = $("#message-dialog-delete")?.dataset.messageId || "";
	if (!id) return;
	if (!confirm("删除这条消息？删除后无法恢复。")) return;
	try {
		const result = await post("/api/v1/messages/delete", { id });
		updateMessageBadge(result.unreadCount);
		closeMessageDialog();
		await loadMessages();
		notify("消息已删除");
	} catch (error) {
		notify(error.message, true);
	}
}

function connectEvents() {
	if (eventSocket && (
		eventSocket.readyState === WebSocket.OPEN ||
		eventSocket.readyState === WebSocket.CONNECTING
	)) {
		return;
	}
	const protocol = location.protocol === "https:" ? "wss:" : "ws:";
	const socket = new WebSocket(`${protocol}//${location.host}/api/v1/events?token=${encodeURIComponent(token)}`);
	eventSocket = socket;
	socket.addEventListener("open", () => {
		clearTimeout(eventReconnectTimer);
		loadStatus();
		if ($('[data-panel="console"]').classList.contains("active")) loadLogs();
	});
	socket.addEventListener("message", (event) => {
		try {
			const payload = JSON.parse(event.data);
			if (payload.type === "log") {
				const source = payload.source === "minecraft" ? "minecraft" : "mcdr";
				const lines = consoleLinesBySource[source] || (consoleLinesBySource[source] = []);
				lines.push(payload.line);
				consoleLinesBySource[source] = lines.slice(-2000);
				consoleCounts[source] = Number(consoleCounts[source] || 0) + 1;
				markConsoleSynced();
				if (
					$('[data-panel="console"]').classList.contains("active")
					&& source === consoleSource
				) {
					renderConsole();
				} else {
					updateConsoleCounts();
				}
				if (/backup|restore|备份|恢复|删除/i.test(payload.line || "")) {
					scheduleBackupRefresh();
				}
			} else if (payload.type === "server-state") {
				renderActivity(`服务器状态：${payload.state}`);
				loadStatus();
				refreshActiveView(true);
				if ($('[data-panel="console"]').classList.contains("active")) loadLogs();
			} else if (payload.type === "message") {
				loadMessages();
				const incoming = payload.message;
				if (incoming && (incoming.severity === "warning" || incoming.severity === "error")) {
					notify(incoming.title || "收到新的重要消息", incoming.severity === "error");
				}
			} else if (payload.type === "connected") {
				renderActivity("管理事件通道已连接");
			}
		} catch {
			// Ignore malformed event frames.
		}
	});
	socket.addEventListener("close", () => {
		if (eventSocket === socket) eventSocket = null;
		clearTimeout(eventReconnectTimer);
		eventReconnectTimer = setTimeout(connectEvents, 1000);
	});
}

function renderIcons() {
	if (!window.lucide) return;
	window.lucide.createIcons({ attrs: { "stroke-width": 1.8 } });
}

function guideWasSeen() {
	try {
		if (localStorage.getItem(guideStorageKey) === "seen") return true;
	} catch {
		// Fall through to the cookie-backed marker.
	}
	return document.cookie.split(";").some((item) => item.trim() === `${guideCookieKey}=seen`);
}

function markGuideSeen() {
	try {
		localStorage.setItem(guideStorageKey, "seen");
	} catch {
		// The guide remains available from the toolbar when storage is unavailable.
	}
	document.cookie = `${guideCookieKey}=seen; Max-Age=31536000; SameSite=Lax; Path=/`;
}

const guidePages = [
	{ id: "catalog", label: "文档目录" },
	{ id: "quickstart", label: "快速上手" },
	{ id: "prime-backup", label: "Prime Backup 插件" },
	{ id: "permissions", label: "MCDR 权限" },
	{ id: "notes", label: "安全与兼容" },
];

function setGuidePage(page) {
	const target = $(`.guide-page[data-guide-page="${page}"]`);
	if (!target) return;

	$$(".guide-page").forEach((node) => node.classList.remove("is-active"));
	target.classList.add("is-active");

	$$(".guide-nav-item").forEach((node) => node.classList.toggle("is-active", node.dataset.guidePage === page));
	$("#guide-back-to-catalog").classList.toggle("hidden", page === "catalog");

	const pageIndex = guidePages.findIndex((item) => item.id === page);
	if (pageIndex >= 0) {
		$("#guide-page-indicator").textContent = `${guidePages[pageIndex].label} · ${pageIndex + 1} / ${guidePages.length}`;
		$("#guide-prev").disabled = pageIndex === 0;
		$("#guide-next").disabled = pageIndex === guidePages.length - 1;
	}

	const dialog = $("#guide-dialog");
	if (dialog.open) dialog.scrollTo({ top: 0, behavior: "smooth" });
}

function stepGuidePage(offset) {
	const current = $(".guide-page.is-active")?.dataset.guidePage || guidePages[0].id;
	const currentIndex = guidePages.findIndex((item) => item.id === current);
	const next = guidePages[currentIndex + offset];
	if (next) setGuidePage(next.id);
}

function openGuide(page = "catalog") {
	const dialog = $("#guide-dialog");
	setGuidePage(page);
	if (!dialog.open) dialog.showModal();
}

function openFirstRunGuide() {
	if (!guideWasSeen()) openGuide("quickstart");
}

document.addEventListener("click", async (event) => {
	const shutdownAction = event.target.closest("#shutdown-manager, #shutdown-manager-settings");
	if (shutdownAction) {
		await shutdownManagerService();
		return;
	}
	const applyUpdateAction = event.target.closest("#apply-pending-update, .apply-update-action");
	if (applyUpdateAction) {
		await applyPendingUpdate();
		return;
	}
	const retryDownloadAction = event.target.closest(".retry-download-action");
	if (retryDownloadAction) {
		await retryDownloadUpdate();
		return;
	}
	const nav = event.target.closest(".nav-item");
	if (nav) {
		setActiveView(nav.dataset.view);
		return;
	}
	const messageItem = event.target.closest(".message-item");
	if (messageItem) {
		openMessage(messageItem.dataset.messageId);
		return;
	}
	const authUserEdit = event.target.closest(".auth-user-edit");
	if (authUserEdit) {
		openUserDialog(authUserEdit.dataset.username);
		return;
	}
	const authUserRevoke = event.target.closest(".auth-user-revoke");
	if (authUserRevoke) {
		const username = authUserRevoke.dataset.username;
		if (!confirm(`撤销 ${username} 的全部登录会话？`)) return;
		try {
			const result = await post("/api/v1/auth/users/action", {
				action: "revoke-sessions",
				username,
			});
			notify(`已撤销 ${Number(result.revoked || 0)} 个会话`);
			await refreshAuthAfterMutation();
		} catch (error) {
			notify(error.message, true);
		}
		return;
	}
	const commandChip = event.target.closest(".command-chip");
	if (commandChip) {
		$("#console-command").value = commandChip.dataset.command;
		$("#command-kind").value = commandChip.dataset.command.startsWith("!!") ? "mcdr" : "server";
		$("#command-player").hidden = true;
		$("#console-command").focus();
		return;
	}
	const playerAction = event.target.closest(".player-action");
	if (playerAction) {
		const action = playerAction.dataset.action;
		const player = playerAction.dataset.player;
		const extra = {};
		if (action === "gamemode") {
			const value = prompt("游戏模式：survival / creative / adventure / spectator", "survival");
			if (!value) return;
			extra.value = value;
		}
		if (action === "kick" || action === "ban") {
			const reason = prompt("原因（可留空）", "");
			if (reason === null) return;
			extra.reason = reason;
		}
		await performPlayerAction(action, player, extra);
		return;
	}
	const permissionRemove = event.target.closest(".permission-remove");
	if (permissionRemove) {
		try {
			await post("/api/v1/mcdr/permissions/action", {
				action: "remove",
				player: permissionRemove.dataset.player,
			});
			notify("已移除玩家权限");
			loadPermissions();
		} catch (error) {
			notify(error.message, true);
		}
		return;
	}
	const pluginAction = event.target.closest(".plugin-action");
	if (pluginAction) {
		try {
			await post("/api/v1/mcdr/plugins/action", {
				action: pluginAction.dataset.action,
				id: pluginAction.dataset.id || "",
				file: pluginAction.dataset.file || "",
			});
			notify("插件操作已提交");
			setTimeout(loadPlugins, 1000);
		} catch (error) {
			notify(error.message, true);
		}
		return;
	}
	const catalogueOpen = event.target.closest(".catalogue-open");
	if (catalogueOpen) {
		openPluginDetail(catalogueOpen.dataset.pluginId);
		return;
	}
	const toggleMod = event.target.closest(".toggle-mod");
	if (toggleMod) {
		const enabled = toggleMod.dataset.enabled === "true";
		try {
			await post("/api/v1/mods/toggle", {
				file: toggleMod.dataset.file,
				enabled: !enabled,
			});
			notify("Mod 状态已修改，重启 Minecraft 后生效");
			loadMods();
		} catch (error) {
			notify(error.message, true);
		}
		return;
	}
	const restore = event.target.closest(".restore-button");
	if (restore) {
		restoreTarget = restore.dataset.id;
		$("#restore-id").textContent = `#${restoreTarget}`;
		$("#restore-confirm").checked = false;
		$("#confirm-restore").disabled = true;
		$("#restore-dialog").showModal();
		return;
	}
	const deleteButton = event.target.closest(".delete-button");
	if (deleteButton) {
		const id = deleteButton.dataset.id;
		if (!confirm(`删除备份 #${id}？此操作不可撤销。`)) return;
		try {
			await post("/api/v1/backups/delete", { id });
			notify(`已请求删除备份 #${id}`);
			scheduleBackupRefresh();
		} catch (error) {
			notify(error.message, true);
		}
		return;
	}
});

$("#create-backup").addEventListener("click", async () => {
	const comment = prompt("备份备注（可留空）", "手动备份");
	if (comment === null) return;
	try {
		await post("/api/v1/backups/create", { comment });
		notify("备份任务已提交");
		renderActivity("提交手动备份任务");
		scheduleBackupRefresh();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#toggle-temporary-backups").addEventListener("click", () => {
	showTemporaryBackups = !showTemporaryBackups;
	loadBackups();
});

$("#pb-command").addEventListener("click", async () => {
	const command = prompt("输入 !!pb 之后的命令，例如：diff 1 2 或 tag 3 protected true");
	if (!command) return;
	try {
		await post("/api/v1/pb/command", { command });
		notify(`已提交 PB 命令：${command}`);
		renderActivity(`提交 PB 命令：${command}`);
		scheduleBackupRefresh();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#restore-confirm").addEventListener("change", (event) => {
	$("#confirm-restore").disabled = !event.target.checked;
});

$("#confirm-restore").addEventListener("click", async (event) => {
	event.preventDefault();
	if (!restoreTarget) return;
	try {
		await post("/api/v1/backups/restore", { id: restoreTarget });
		$("#restore-dialog").close();
		notify(`备份 #${restoreTarget} 的恢复任务已提交`);
		renderActivity(`提交恢复任务 #${restoreTarget}`);
		scheduleBackupRefresh();
	} catch (error) {
		notify(error.message, true);
	}
});

function showManagerShutdownOverlay(title, text) {
	const overlay = $("#manager-shutdown-overlay");
	if (!overlay) return;
	$("#manager-shutdown-title").textContent = title;
	$("#manager-shutdown-text").textContent = text;
	overlay.classList.remove("hidden");
	renderIcons();
}

function hideManagerShutdownOverlay() {
	$("#manager-shutdown-overlay")?.classList.add("hidden");
}

async function shutdownManagerService() {
	if (!confirm(
		"将先安全停止 Minecraft 与 MCDR，然后关闭 PrimeBackup 管理服务，网页将无法继续使用。确认关闭？",
	)) {
		return;
	}
	closeServiceMenu();
	managerShutdownRequested = true;
	showManagerShutdownOverlay(
		"正在关闭管理服务",
		status?.attachedBootstrap
			? "正在关闭旁挂 Bridge 与管理服务，请稍候..."
			: "正在安全停止 Minecraft 与 MCDR，请稍候...",
	);
	try {
		const result = await post("/api/v1/manager/shutdown", { confirm: "shutdown" });
		showManagerShutdownOverlay(
			"管理服务正在关闭",
			result.message || "请稍候，网页连接即将断开。",
		);
	} catch (error) {
		managerShutdownRequested = false;
		hideManagerShutdownOverlay();
		notify(error.message, true);
	}
}

function closeServiceMenu() {
	const menu = $("#service-menu");
	const toggle = $("#service-menu-toggle");
	if (menu) menu.classList.add("hidden");
	if (toggle) toggle.setAttribute("aria-expanded", "false");
}

async function submitServiceAction(action, message) {
	try {
		await post("/api/v1/services/action", { action });
		notify(message);
		closeServiceMenu();
		setTimeout(loadStatus, 500);
	} catch (error) {
		notify(error.message, true);
	}
}

$("#service-toggle").addEventListener("click", async () => {
	const action = $("#service-toggle").dataset.action || "toggle_all";
	const stopping = Boolean(status?.mcdrOnline && status?.minecraftOnline);
	await submitServiceAction(
		action,
		stopping ? "已请求停止 Minecraft 与 MCDR" : "已请求启动 MCDR 与 Minecraft",
	);
});

$("#service-restart").addEventListener("click", async () => {
	await submitServiceAction("restart_all", "已请求一键重启 MCDR 与 Minecraft");
});

$("#service-menu-toggle").addEventListener("click", () => {
	const menu = $("#service-menu");
	const toggle = $("#service-menu-toggle");
	const open = menu.classList.toggle("hidden") === false;
	toggle.setAttribute("aria-expanded", open ? "true" : "false");
});

$("#service-toggle-minecraft").addEventListener("click", async () => {
	const stopping = Boolean(status?.minecraftOnline);
	await submitServiceAction(
		"toggle_minecraft",
		stopping ? "已请求仅停止 Minecraft" : "已请求仅启动 Minecraft",
	);
});

$("#service-restart-minecraft").addEventListener("click", async () => {
	await submitServiceAction("restart_minecraft", "已请求仅重启 Minecraft");
});

$("#service-toggle-mcdr").addEventListener("click", async () => {
	const action = $("#service-toggle-mcdr").dataset.action || "stop_mcdr";
	if (action === "stop_mcdr"
			&& !confirm("将先停止 Minecraft 并等待存档退出，然后关闭 MCDR。管理网页会继续运行。确认关闭？")) {
		closeServiceMenu();
		return;
	}
	await submitServiceAction(
		action,
		action === "stop_mcdr" ? "已请求关闭 MCDR 与 Minecraft" : "已请求启动 MCDR 与 Minecraft",
	);
});

document.addEventListener("click", (event) => {
	if (!event.target.closest("#service-control")) closeServiceMenu();
});
document.addEventListener("keydown", (event) => {
	if (event.key === "Escape") closeServiceMenu();
});

$("#console-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const input = $("#console-command");
	if (!input.value.trim()) return;
	const selected = $("#command-kind").value;
	const kind = selected === "server" ? "server" : "mcdr";
	const source = selected === "mcdr-player" ? "player" : "console";
	try {
		await post("/api/v1/commands/execute", {
			kind,
			source,
			player: $("#command-player").value.trim(),
			command: input.value.trim(),
		});
		input.value = "";
	} catch (error) {
		notify(error.message, true);
	}
});

$("#command-kind").addEventListener("change", (event) => {
	$("#command-player").hidden = event.target.value !== "mcdr-player";
});

$$(".console-source-tab").forEach((tab) => {
	tab.addEventListener("click", () => setConsoleSource(tab.dataset.consoleSource));
});

$("#clear-console").addEventListener("click", () => {
	const lines = consoleLinesBySource[consoleSource] || [];
	consoleClearMarkers[consoleSource] = lines.at(-1) || null;
	consoleLinesBySource[consoleSource] = [];
	renderConsole();
});
$("#refresh-console").addEventListener("click", loadLogs);
$("#open-guide").addEventListener("click", openGuide);
$("#close-guide").addEventListener("click", () => $("#guide-dialog").close());
$("#accept-guide").addEventListener("click", () => $("#guide-dialog").close());
$("#guide-dialog").addEventListener("close", markGuideSeen);
$("#guide-back-to-catalog").addEventListener("click", () => setGuidePage("catalog"));
$("#guide-prev").addEventListener("click", () => stepGuidePage(-1));
$("#guide-next").addEventListener("click", () => stepGuidePage(1));
$$(".guide-nav-item, .guide-catalog-item").forEach((node) => {
	node.addEventListener("click", () => setGuidePage(node.dataset.guidePage));
});

$("#refresh-messages").addEventListener("click", loadMessages);
$("#mark-all-messages-read").addEventListener("click", markAllMessagesRead);
$("#check-update").addEventListener("click", checkForUpdate);
$$(".message-filter").forEach((button) => {
	button.addEventListener("click", () => {
		messageState.filter = button.dataset.messageFilter || "all";
		renderMessages();
	});
});
$("#message-dialog-close").addEventListener("click", closeMessageDialog);
$("#message-dialog-ok").addEventListener("click", closeMessageDialog);
$("#message-dialog-delete").addEventListener("click", deleteSelectedMessage);
$("#message-dialog").addEventListener("click", (event) => {
	if (event.target === $("#message-dialog")) closeMessageDialog();
});
$("#message-dialog").addEventListener("close", () => {
	messageState.selectedId = null;
	messageState.selectedDetail = null;
});

$("#refresh-plugins").addEventListener("click", async () => {
	await loadPlugins();
	await loadPluginCatalogue();
});
$("#plugin-catalogue-focus").addEventListener("click", () => {
	$(".plugin-catalogue-panel")?.scrollIntoView({ behavior: "smooth", block: "start" });
	$("#plugin-catalogue-query")?.focus();
	if (!pluginCatalogueState.loaded && !pluginCatalogueState.loading) {
		loadPluginCatalogue();
	}
});
$("#plugin-catalogue-search").addEventListener("submit", (event) => {
	event.preventDefault();
	loadPluginCatalogue({
		page: 1,
		query: $("#plugin-catalogue-query").value,
	});
});
$("#plugin-catalogue-refresh").addEventListener("click", () => {
	loadPluginCatalogue({
		force: true,
		page: 1,
		query: $("#plugin-catalogue-query").value,
	});
});
$("#catalogue-prev").addEventListener("click", () => {
	if (pluginCatalogueState.page > 1) {
		loadPluginCatalogue({ page: pluginCatalogueState.page - 1 });
	}
});
$("#catalogue-next").addEventListener("click", () => {
	if (pluginCatalogueState.page < pluginCatalogueState.totalPages) {
		loadPluginCatalogue({ page: pluginCatalogueState.page + 1 });
	}
});
$("#plugin-detail-version").addEventListener("change", updatePluginDetailRelease);
$("#plugin-detail-close").addEventListener("click", closePluginDetail);
$("#plugin-detail-cancel").addEventListener("click", closePluginDetail);
$("#plugin-detail-install").addEventListener("click", installSelectedCataloguePlugin);
$("#plugin-detail-dialog").addEventListener("click", (event) => {
	if (event.target === $("#plugin-detail-dialog")) closePluginDetail();
});
$("#plugin-detail-dialog").addEventListener("close", () => {
	selectedCataloguePlugin = null;
});
$("#plugin-check-update").addEventListener("click", async () => {
	try {
		await post("/api/v1/commands/execute", {
			kind: "mcdr",
			source: "console",
			command: "!!MCDR plugin checkupdate",
		});
		notify("已提交插件更新检查");
	} catch (error) {
		notify(error.message, true);
	}
});
$("#reload-all-plugins").addEventListener("click", async () => {
	try {
		await post("/api/v1/mcdr/plugins/action", { action: "reloadall" });
		notify("已请求重载全部插件");
		setTimeout(loadPlugins, 1200);
	} catch (error) {
		notify(error.message, true);
	}
});
$("#refresh-audit").addEventListener("click", loadAudit);
$("#refresh-players").addEventListener("click", loadPlayers);
$("#whitelist-add-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const player = $("#whitelist-player").value.trim();
	const playerUuid = $("#whitelist-uuid").value.trim();
	if (!player) {
		notify("请输入玩家 ID", true);
		return;
	}
	try {
		const result = await post("/api/v1/players/action", {
			action: "whitelist_add",
			player,
			uuid: playerUuid,
		});
		notify(result.alreadyPresent ? `${player} 已在白名单中` : `已添加白名单：${player}`);
		$("#whitelist-player").value = "";
		$("#whitelist-uuid").value = "";
		setTimeout(loadPlayers, 800);
	} catch (error) {
		notify(error.message, true);
	}
});
async function verifyIdentity(event) {
	event?.preventDefault();
	const player = $("#identity-player").value.trim();
	const playerUuid = $("#identity-uuid").value.trim();
	if (!player && !playerUuid) {
		notify("请输入玩家昵称或 UUID", true);
		return;
	}
	const target = $("#identity-result");
	target.className = "identity-result";
	target.textContent = "正在查询 Mojang 公开档案...";
	try {
		const result = await post("/api/v1/players/verify", { player, uuid: playerUuid });
		renderIdentityResult(result);
	} catch (error) {
		target.className = "identity-result danger";
		target.textContent = error.message;
	}
}
$("#identity-verify-form").addEventListener("submit", verifyIdentity);
$("#verify-identity").addEventListener("click", verifyIdentity);
$("#toggle-online-mode").addEventListener("click", async () => {
	try {
		const data = await api("/api/v1/players");
		const enabled = !data.onlineMode;
		const message = enabled
			? "开启正版验证后，离线 UUID 玩家和 Carpet 假人将无法使用正版登录身份通过验证。设置将在 Minecraft 重启后生效。继续？"
			: "关闭正版验证会允许离线客户端使用任意未认证昵称，安全风险显著增加。设置将在 Minecraft 重启后生效。继续？";
		if (!confirm(message)) return;
		const result = await post("/api/v1/players/online-mode", { enabled });
		notify(`${enabled ? "已开启" : "已关闭"}正版验证，重启 Minecraft 后生效`);
		if (result.serverRunning) notify("Minecraft 正在运行，请重启服务端后再确认 online-mode 实际状态", true);
		loadPlayers();
	} catch (error) {
		notify(error.message, true);
	}
});
$("#refresh-mods").addEventListener("click", loadMods);
$("#toggle-whitelist").addEventListener("click", async () => {
	try {
		const data = await api("/api/v1/players");
		await post("/api/v1/whitelist/toggle", { enabled: !data.whitelistEnabled });
		notify(data.whitelistEnabled ? "白名单已关闭" : "白名单已启用");
		loadPlayers();
	} catch (error) {
		notify(error.message, true);
	}
});
$("#set-permission").addEventListener("click", async () => {
	const player = $("#permission-player").value.trim();
	const level = $("#permission-level").value;
	if (!player) {
		notify("请输入玩家 ID", true);
		return;
	}
	try {
		await post("/api/v1/mcdr/permissions/action", { action: "set", player, level });
		notify(`已将 ${player} 设置为 ${level}`);
		$("#permission-player").value = "";
		loadPermissions();
	} catch (error) {
		notify(error.message, true);
	}
});
$("#reload-permissions").addEventListener("click", async () => {
	try {
		await post("/api/v1/mcdr/permissions/action", { action: "reload" });
		notify("permission.yml 已重新加载");
		loadPermissions();
	} catch (error) {
		notify(error.message, true);
	}
});
$("#default-permission").addEventListener("change", async (event) => {
	try {
		await post("/api/v1/mcdr/permissions/action", {
			action: "setdefault",
			level: event.target.value,
		});
		notify("默认权限已更新");
	} catch (error) {
		notify(error.message, true);
	}
});
$("#mcdr-config-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const form = event.target;
	const data = {};
	for (const name of ["language", "handler", "encoding", "decoding", "watchdog_threshold"]) {
		if (form.elements[name]) data[name] = form.elements[name].value;
	}
	for (const name of [
		"check_update", "telemetry", "advanced_console", "environment_inherit",
		"handler_detection", "write_server_output_to_log_file",
		"disable_console_thread", "disable_console_color",
	]) {
		data[name] = form.elements[name].checked;
	}
	for (const name of [
		"all", "mcdr", "process", "handler", "reactor",
		"plugin", "permission", "command", "task_executor", "telemetry",
	]) {
		const input = form.elements[`debug.${name}`];
		if (input) data[`debug.${name}`] = input.checked;
	}
	data["rcon.enable"] = form.elements["rcon.enable"].checked;
	data["rcon.address"] = form.elements["rcon.address"].value;
	data["rcon.port"] = Number(form.elements["rcon.port"].value || 25575);
	if (form.elements["rcon.password"].value) {
		data["rcon.password"] = form.elements["rcon.password"].value;
	}
	const rconPort = Number(data["rcon.port"]);
	if (!Number.isInteger(rconPort) || rconPort < 1 || rconPort > 65535) {
		showSettingsSaveStatus("MCDR 配置校验失败：RCON 端口必须在 1-65535 之间。", true);
		notify("RCON 端口必须在 1-65535 之间", true);
		return;
	}
	if (data["rcon.enable"] && !String(data["rcon.address"] || "").trim()) {
		showSettingsSaveStatus("MCDR 配置校验失败：启用 RCON 时地址不能为空。", true);
		notify("启用 RCON 时地址不能为空", true);
		return;
	}
	const changes = [];
	const snapshot = mcdrConfigSnapshot || {};
	for (const field of [
		"language", "handler", "encoding", "decoding", "watchdog_threshold",
		"check_update", "telemetry", "advanced_console", "environment_inherit",
		"handler_detection", "write_server_output_to_log_file",
		"disable_console_thread", "disable_console_color",
	]) {
		if (String(data[field] ?? "") !== String(snapshot[field] ?? "")) {
			changes.push({
				field,
				before: snapshot[field],
				after: data[field],
				changed: true,
				important: true,
			});
		}
	}
	for (const field of ["enable", "address", "port"]) {
		const key = `rcon.${field}`;
		const before = snapshot.rcon?.[field];
		if (String(data[key] ?? "") !== String(before ?? "")) {
			changes.push({ field: key, before, after: data[key], changed: true, important: true });
		}
	}
	if (data["rcon.password"]) {
		changes.push({
			field: "rcon.password",
			before: "未修改",
			after: "将更新密码",
			changed: true,
			important: true,
		});
	}
	if (changes.length) {
		const warningList = [];
		if (changes.some((change) => change.field === "handler")) {
			warningList.push("切换服务端 Handler 可能影响控制台解析和命令发送，建议重启 MCDR 后验证");
		}
		if (changes.some((change) => change.field === "rcon.enable" && change.after === true)) {
			warningList.push("启用 RCON 后请确认端口、密码和网络访问范围");
		}
		const confirmed = await confirmImportantSettings({
			changes,
			warnings: warningList,
			requiresRestart: false,
			requiresServiceRestart: true,
			important: true,
		});
		if (!confirmed) {
			showSettingsSaveStatus("已取消保存，MCDR 配置未修改。", false);
			return;
		}
	}
	try {
		await api("/api/v1/mcdr/config", { method: "POST", body: JSON.stringify(data) });
		showSettingsSaveStatus(
			`MCDR 配置保存成功（${new Date().toLocaleTimeString()}）。部分变更需重启 MCDR 后生效。`,
			false,
		);
		notify("MCDR 配置保存成功", false);
		form.elements["rcon.password"].value = "";
		await loadMcdrConfig();
	} catch (error) {
		showSettingsSaveStatus(`MCDR 配置保存失败：${error.message}`, true);
		notify(error.message, true);
	}
});
$("#mcdr-check-update").addEventListener("click", async () => {
	try {
		await post("/api/v1/mcdr/action", { action: "checkupdate" });
		notify("已提交 MCDR 更新检查");
	} catch (error) {
		notify(error.message, true);
	}
});
$("#mcdr-diagnostics").addEventListener("click", async () => {
	const output = $("#mcdr-diagnostics-output");
	output.classList.remove("hidden");
	output.textContent = "正在采集 MCDR 线程、命令树和事件监听信息...";
	try {
		const diagnostics = await api("/api/v1/mcdr/diagnostics");
		output.textContent = JSON.stringify(diagnostics, null, 2);
		notify("MCDR 诊断信息已更新");
	} catch (error) {
		output.textContent = error.message;
		notify(error.message, true);
	}
});
for (const [id, action] of [
	["mcdr-reload-config", "reloadconfig"],
	["mcdr-reload-plugins", "reloadplugins"],
	["mcdr-refresh-meta", "reloadplugins"],
]) {
	document.getElementById(id).addEventListener("click", async () => {
		try {
			if (id === "mcdr-refresh-meta") {
				await post("/api/v1/commands/execute", {
					kind: "mcdr",
					source: "console",
					command: "!!MCDR plugin refreshmeta",
				});
			} else {
				await post("/api/v1/mcdr/action", { action });
			}
			notify("MCDR 操作已提交");
		} catch (error) {
			notify(error.message, true);
		}
	});
}
$("#mcdr-server-kill").addEventListener("click", async () => {
	if (!confirm("强制结束 Minecraft 服务端进程？未保存的数据可能丢失。")) return;
	try {
		await post("/api/v1/mcdr/server/action", { action: "kill" });
		notify("已请求强制结束服务端");
	} catch (error) {
		notify(error.message, true);
	}
});
$("#mcdr-exit").addEventListener("click", async () => {
	if (!confirm("将先停止 Minecraft，再关闭 MCDR。管理网页会继续运行。确认关闭？")) return;
	try {
		await post("/api/v1/mcdr/server/action", { action: "shutdown" });
		notify("已请求依次关闭 Minecraft 和 MCDR");
	} catch (error) {
		notify(error.message, true);
	}
});
$("#rcon-send").addEventListener("click", async () => {
	const command = $("#rcon-command").value.trim();
	if (!command) return;
	try {
		const data = await post("/api/v1/mcdr/rcon", { command });
		$("#rcon-response").textContent = data.response || "(无返回内容)";
	} catch (error) {
		$("#rcon-response").textContent = error.message;
	}
});
$("#save-console-preference").addEventListener("click", async () => {
	try {
		await post("/api/v1/mcdr/preferences/action", {
			source: "console",
			language: $("#mcdr-preference-form").elements.consoleLanguage.value,
		});
		notify("控制台语言偏好已保存");
	} catch (error) {
		notify(error.message, true);
	}
});
$("#save-player-preference").addEventListener("click", async () => {
	const form = $("#mcdr-preference-form");
	const player = form.elements.player.value.trim();
	if (!player) {
		notify("请输入玩家 ID", true);
		return;
	}
	try {
		await post("/api/v1/mcdr/preferences/action", {
			source: "player",
			player,
			language: form.elements.playerLanguage.value,
		});
		notify(`已保存 ${player} 的语言偏好`);
	} catch (error) {
		notify(error.message, true);
	}
});

async function resetPreference(source) {
	const form = $("#mcdr-preference-form");
	const player = form.elements.player.value.trim();
	if (source === "player" && !player) {
		notify("请输入玩家 ID", true);
		return;
	}
	try {
		await post("/api/v1/mcdr/preferences/action", { action: "reset", source, player });
		notify(source === "console" ? "控制台语言偏好已恢复默认" : `${player} 的语言偏好已恢复默认`);
		loadPreferences();
	} catch (error) {
		notify(error.message, true);
	}
}

$("#reset-console-preference").addEventListener("click", () => resetPreference("console"));
$("#reset-player-preference").addEventListener("click", () => resetPreference("player"));

$("#validate-db").addEventListener("click", async () => {
	try {
		await post("/api/v1/database/validate");
		notify("数据库验证任务已提交");
	} catch (error) {
		notify(error.message, true);
	}
});

$("#settings-confirm-cancel").addEventListener("click", () => {
	const dialog = $("#settings-confirm-dialog");
	if (dialog.open) dialog.close("cancel");
});
$("#settings-confirm-save").addEventListener("click", () => {
	const dialog = $("#settings-confirm-dialog");
	if (dialog.open) dialog.close("confirm");
});
$("#settings-confirm-dialog").addEventListener("close", () => {
	const resolver = settingsConfirmResolver;
	settingsConfirmResolver = null;
	if (resolver) {
		resolver($("#settings-confirm-dialog").returnValue === "confirm");
	}
});

$("#settings-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const saveButton = $("#save-settings");
	if (saveButton?.disabled) return;
	const data = Object.fromEntries(new FormData(event.target).entries());
	data.autoStartServer = event.target.elements.autoStartServer.checked;
	data.trustedNetworkAdmin = event.target.elements.trustedNetworkAdmin.checked;
	if (saveButton) saveButton.disabled = true;
	try {
		const validation = await post("/api/v1/config/validate", data);
		if (!validation.valid) {
			const errors = validation.errors || ["配置校验失败"];
			showSettingsSaveStatus(`保存失败：${errors.join("；")}`, true);
			notify(errors[0], true);
			return;
		}
		if (validation.important) {
			const confirmed = await confirmImportantSettings(validation);
			if (!confirmed) {
				showSettingsSaveStatus("已取消保存，配置未修改", false);
				return;
			}
		}
		await api("/api/v1/config", { method: "POST", body: JSON.stringify(data) });
		settingsDirty = false;
		const restartNotes = [];
		if (validation.requiresRestart) restartNotes.push("需重启 Manager");
		if (validation.requiresServiceRestart) restartNotes.push("需重启 MCDR 与 Minecraft");
		const warningText = (validation.warnings || []).length
			? ` 注意：${validation.warnings.join("；")}`
			: "";
		showSettingsSaveStatus(
			`设置保存成功（${new Date().toLocaleTimeString()}）。${restartNotes.join("，")}${restartNotes.length ? "。" : ""}${warningText}`,
			false,
		);
		notify("设置保存成功", false);
		await loadStatus();
		await loadPortStatus();
	} catch (error) {
		showSettingsSaveStatus(`保存失败：${error.message}`, true);
		notify(error.message, true);
	} finally {
		if (saveButton) saveButton.disabled = false;
	}
});
$("#settings-form").addEventListener("input", () => {
	settingsDirty = true;
});
$("#settings-form").addEventListener("change", () => {
	settingsDirty = true;
});

$("#save-minecraft-port").addEventListener("click", async () => {
	const port = Number($("#minecraft-server-port").value);
	if (!Number.isInteger(port) || port < 1 || port > 65535) {
		notify("端口必须是 1-65535 之间的整数", true);
		return;
	}
	const currentPort = Number(lastPortStatus?.minecraftPort || 0);
	if (currentPort && port === currentPort) {
		showSettingsSaveStatus("Minecraft 服务端端口没有变化。", false);
		notify("Minecraft 服务端端口没有变化");
		return;
	}
	if (!confirm(
		`将 Minecraft 服务端端口从 ${currentPort || "未知"} 修改为 ${port}。\n`
		+ `保存前会备份：${lastPortStatus?.serverPropertiesPath || "server.properties"}\n确认继续？`,
	)) {
		return;
	}
	try {
		const result = await post("/api/v1/ports/minecraft", { port });
		showSettingsSaveStatus(
			`Minecraft 服务端端口保存成功：${result.minecraftPort}。配置文件 ${result.path} 已备份。`,
			false,
		);
		notify("Minecraft 服务端端口保存成功", false);
		await loadPortStatus();
		await loadStatus();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#auth-add-user").addEventListener("click", () => openUserDialog());
$("#save-remote-login").addEventListener("click", async () => {
	const remoteLoginEnabled = $("#remote-login-enabled").checked;
	if (remoteLoginEnabled && !confirm(
		"开放外部用户登录后，非本机连接可使用已启用账号的密码登录。确认开放？",
	)) {
		$("#remote-login-enabled").checked = authUsersState.remoteLoginEnabled;
		return;
	}
	try {
		await post("/api/v1/auth/settings", { remoteLoginEnabled });
		showSettingsSaveStatus(
			remoteLoginEnabled
				? "外部用户登录开放成功，配置已保存。"
				: "外部用户登录关闭成功，相关远程会话已失效。",
			false,
		);
		notify(remoteLoginEnabled ? "外部用户登录已开放" : "外部用户登录已关闭");
		if (await refreshAuthAfterMutation()) {
			await loadStatus();
		}
	} catch (error) {
		$("#remote-login-enabled").checked = authUsersState.remoteLoginEnabled;
		notify(error.message, true);
	}
});

$("#user-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const username = ($("#user-username").value || editingAuthUsername || "").trim();
	const displayName = $("#user-display-name").value.trim();
	const password = $("#user-password").value;
	if (!editingAuthUsername) {
		if (!/^[A-Za-z0-9_.-]{1,64}$/.test(username)) {
			notify("用户名必须为 1-64 位字母、数字、点、下划线或连字符", true);
			return;
		}
		if (password.length < 10) {
			notify("初始密码至少需要 10 个字符", true);
			return;
		}
		try {
			await post("/api/v1/auth/users/action", {
				action: "create",
				username,
				displayName,
				password,
			});
			notify(`用户 ${username} 已创建`);
			closeUserDialog();
			await refreshAuthAfterMutation();
		} catch (error) {
			notify(error.message, true);
		}
		return;
	}
	if (password && password.length < 10) {
		notify("新密码至少需要 10 个字符", true);
		return;
	}
	try {
		await post("/api/v1/auth/users/action", {
			action: "update",
			username,
			displayName,
			enabled: $("#user-enabled").checked,
		});
		if (password) {
			await post("/api/v1/auth/users/action", {
				action: "password",
				username,
				password,
			});
		}
		notify(`用户 ${username} 已保存`);
		closeUserDialog();
		await refreshAuthAfterMutation();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#user-dialog-close").addEventListener("click", closeUserDialog);
$("#user-cancel").addEventListener("click", closeUserDialog);
$("#user-dialog").addEventListener("click", async (event) => {
	const removeKey = event.target.closest(".auth-key-remove");
	if (removeKey) {
		if (!confirm("删除这个 SSH 公钥？")) return;
		try {
			await post("/api/v1/auth/users/action", {
				action: "remove-key",
				username: removeKey.dataset.username,
				keyId: removeKey.dataset.keyId,
			});
			notify("SSH 公钥已删除");
			await loadAuthUsers();
		} catch (error) {
			notify(error.message, true);
		}
		return;
	}
	if (event.target === $("#user-dialog")) closeUserDialog();
});
$("#user-dialog").addEventListener("close", () => {
	editingAuthUsername = null;
});

$("#user-key-file").addEventListener("change", async (event) => {
	const file = event.target.files?.[0];
	if (!file) return;
	try {
		$("#user-key-text").value = await file.text();
	} catch (error) {
		notify(`读取公钥文件失败：${error.message}`, true);
	}
});

$("#user-key-upload").addEventListener("click", async () => {
	if (!editingAuthUsername) return;
	let keyText = $("#user-key-text").value.trim();
	const file = $("#user-key-file").files?.[0];
	if (!keyText && file) {
		try {
			keyText = (await file.text()).trim();
		} catch (error) {
			notify(`读取公钥文件失败：${error.message}`, true);
			return;
		}
	}
	if (!keyText) {
		notify("请选择公钥文件或粘贴 OpenSSH 公钥", true);
		return;
	}
	try {
		await post("/api/v1/auth/users/action", {
			action: "add-key",
			username: editingAuthUsername,
			label: $("#user-key-label").value.trim(),
			keyText,
		});
		$("#user-key-file").value = "";
		$("#user-key-text").value = "";
		$("#user-key-label").value = "";
		notify("SSH 公钥已上传并更新合并公钥文件");
		await loadAuthUsers();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#user-revoke-sessions").addEventListener("click", async () => {
	if (!editingAuthUsername || !confirm(`撤销 ${editingAuthUsername} 的全部登录会话？`)) return;
	try {
		const result = await post("/api/v1/auth/users/action", {
			action: "revoke-sessions",
			username: editingAuthUsername,
		});
		notify(`已撤销 ${Number(result.revoked || 0)} 个会话`);
		await refreshAuthAfterMutation();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#user-delete").addEventListener("click", async () => {
	if (!editingAuthUsername || !confirm(`删除用户 ${editingAuthUsername}？此操作不可撤销。`)) return;
	try {
		await post("/api/v1/auth/users/action", {
			action: "delete",
			username: editingAuthUsername,
		});
		notify(`用户 ${editingAuthUsername} 已删除`);
		closeUserDialog();
		await refreshAuthAfterMutation();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#logout-admin").addEventListener("click", async () => {
	try {
		await post("/api/v1/auth/logout");
		const auth = await api("/api/v1/auth/status");
		if (auth.local) {
			notify("本机访问无需登录");
		} else {
			location.replace("/login");
		}
	} catch (error) {
		notify(error.message, true);
	}
});

$("#accept-eula").addEventListener("click", async () => {
	if (!confirm("确认你已阅读并接受 Minecraft 最终用户许可协议？")) return;
	try {
		await post("/api/v1/setup/eula");
		notify("EULA 已记录");
		await loadStatus();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#install-runtime").addEventListener("click", async () => {
	const path = $("#runtime-pack-path").value.trim();
	if (!path) {
		notify("请填写运行时包路径", true);
		return;
	}
	const backend = $("#settings-form").elements.runtimeBackend.value;
	try {
		await post("/api/v1/runtime/install", { path, backend });
		notify("运行时包已安装");
		await loadStatus();
	} catch (error) {
		notify(error.message, true);
	}
});

const requestedView = location.hash.replace(/^#/, "");
if (requestedView && viewTitles[requestedView]) {
	setActiveView(requestedView);
}

applyVersionPresentation();
renderIcons();
connectEvents();
loadStatus();
loadBackups();
loadMessages();
loadUpdateStatus();
setTimeout(openFirstRunGuide, 250);

setInterval(renderConsoleStatus, 1000);
setInterval(refreshActiveView, 1000);
setInterval(() => {
	if (document.hidden) return;
	loadStatus();
	if ($('[data-panel="console"]').classList.contains("active")) loadLogs();
}, 2000);
setInterval(() => {
	if (!document.hidden) loadUpdateStatus();
}, 15000);

document.addEventListener("visibilitychange", () => {
	if (!document.hidden) {
		loadStatus();
		loadUpdateStatus();
		refreshActiveView(true);
		if ($('[data-panel="console"]').classList.contains("active")) loadLogs();
	}
});

