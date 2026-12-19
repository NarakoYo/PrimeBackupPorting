/*
 * PrimeBackup Porting - Main management web UI controller for status, settings, backups, players, plugins, audit, and live events.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

import {
	api,
	post,
	appVersion,
	repositoryUrl,
	getActiveInstanceId,
	setActiveInstanceId,
} from "/api-client.js?v=__PRIME_BACKUP_VERSION__";

const i18n = window.PrimeBackupI18n;
await i18n?.init?.();
const t = (key, variables, fallback) => (
	i18n?.t ? i18n.t(key, variables, fallback) : String(fallback ?? key)
);
const translateText = (value) => (
	i18n?.translateText ? i18n.translateText(value) : String(value ?? "")
);
const nativeConfirm = window.confirm.bind(window);
const confirm = (message) => nativeConfirm(translateText(message));
const nativePrompt = window.prompt.bind(window);
const prompt = (message, defaultValue) => nativePrompt(translateText(message), defaultValue);

try {
	const bootUrl = new URL(location.href);
	if (bootUrl.searchParams.has("_pb")) {
		bootUrl.searchParams.delete("_pb");
		history.replaceState(null, "", `${bootUrl.pathname}${bootUrl.search}${bootUrl.hash}`);
	}
} catch {
	// URL cleanup is optional; the reloaded page still loads fresh assets.
}

const guideStorageKey = "primebackup.guide.v1";
const guideCookieKey = "primebackup_guide";
const pageReloadStorageKey = "primebackup.page-reload-at";
const updateTransitionStorageKey = "primebackup.update-transition";
const appearanceCore = window.PrimeBackupTheme;
const themeStorageKey = appearanceCore?.STORAGE_KEYS?.mode || "primebackup.theme";
const holidaySchemeStorageKey = appearanceCore?.STORAGE_KEYS?.holidayScheme || "primebackup.holidayScheme";
const holidayDismissedStorageKey = appearanceCore?.STORAGE_KEYS?.holidayDismissed || "primebackup.holidayDismissed";
const motionStorageKey = "primebackup.reduceMotion";
const animationStorageKey = "primebackup.animationLevel";
const backgroundImageStorageKey = "primebackup.backgroundImage";
const backgroundBlurStorageKey = "primebackup.backgroundBlur";
const backgroundDimStorageKey = "primebackup.backgroundDim";
const glassBlurStorageKey = "primebackup.glassBlur";
const cardStyleStorageKey = "primebackup.cardStyle";
const settingsTabStorageKey = "primebackup.settingsTab";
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
	memoryMb: "Minecraft Java 内存上限",
	minecraftVersion: "Minecraft 版本",
	instanceName: "实例名称",
	eulaAccepted: "Minecraft EULA",
	autoStartServer: "启动时自动启动 Minecraft",
	trustedNetworkAdmin: "内网玩家自动管理员",
	remoteLoginEnabled: "外部用户登录",
	uiLocale: "界面语言",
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
	plugin_directories: "MCDR 插件目录",
	catalogue_meta_cache_ttl: "插件目录缓存 TTL",
	catalogue_meta_fetch_timeout: "插件目录拉取超时",
	catalogue_meta_url: "插件目录元数据 URL",
	plugin_download_url: "插件下载地址 URL",
	plugin_download_timeout: "插件下载超时",
	plugin_pip_install_extra_args: "插件 pip 额外参数",
	custom_handlers: "自定义 Handler",
	custom_info_reactors: "自定义信息反应器",
	motd: "服务器 MOTD",
	difficulty: "难度",
	gamemode: "默认游戏模式",
	"max-players": "最大玩家数",
	"view-distance": "视距",
	"simulation-distance": "模拟距离",
	"spawn-protection": "出生点保护半径",
	"server-ip": "服务端监听地址",
	"level-name": "世界目录名",
	"level-seed": "世界种子",
	"pause-when-empty-seconds": "空服暂停时间",
	"online-mode": "正版验证",
	"white-list": "白名单",
	pvp: "玩家对战",
	"allow-flight": "允许飞行",
	hardcore: "极限模式",
	"enforce-whitelist": "强制白名单",
	extraJvmArgs: "附加 JVM 参数",
	extraServerArgs: "附加服务端参数",
};

const viewTitles = {
	overview: "运行概览",
	instances: "实例总览",
	"instance-manage": "实例管理",
	sync: "跨实例同步",
	messages: "消息中心",
	backups: "备份与定时任务",
	players: "玩家与访问控制",
	permissions: "MCDR 权限",
	console: "服务器控制台",
	audit: "命令审计",
	plugins: "MCDR 插件",
	mods: "Fabric Mod",
	database: "数据库维护",
	settings: "服务设置",
};
const viewTitleKeys = {
	overview: "nav.overview",
	instances: "nav.instances",
	"instance-manage": "nav.instanceManage",
	sync: "nav.sync",
	messages: "nav.messages",
	backups: "nav.backups",
	players: "nav.players",
	permissions: "nav.permissions",
	console: "nav.console",
	audit: "nav.audit",
	plugins: "nav.plugins",
	mods: "nav.mods",
	database: "nav.database",
	settings: "nav.settings",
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
let consoleRenderState = { mcdr: { lines: [] }, minecraft: { lines: [] } };
let consoleViewportState = {
	mcdr: { follow: true, scrollTop: 0, unread: 0 },
	minecraft: { follow: true, scrollTop: 0, unread: 0 },
};
let consoleRenderedSource = "";
let consoleContextSelection = "";
let statusLoading = false;
let logsLoading = false;
let lastStatusError = "";
let lastProcessError = "";
let lastStartupError = "";
let lastPortStatus = null;
let minecraftConfigSnapshot = null;
let minecraftStartupSnapshot = null;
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
let managerRestartRequested = false;
let managerRestartDisconnected = false;
let managerRestartPreviousInstanceId = "";
let managerRestartTimer = null;
let updateRestartRequested = false;
let updateRestartTimer = null;
let updateWatchTimer = null;
let updateTransitionState = null;
let identityState = null;
let systemInfo = null;
let instanceState = {
	supported: false,
	items: [],
	defaultId: "",
	filter: "all",
	loading: false,
	loaded: false,
	operation: null,
};
let instanceTransferDirty = false;
let singleInstancePlugins = null;
let pluginAvailabilityRequestId = 0;
let pluginAvailabilityLastCheckedAt = 0;
let pluginAvailabilityRefreshing = false;
let runtimePluginState = { key: null, loadedIds: null };
let velocityState = null;
let velocityFormDirty = false;
let migrationState = {
	scan: null,
	scanning: false,
	importing: false,
	timer: 0,
};
let directoryPickerState = {
	loading: false,
	requestId: 0,
	data: null,
};
let instanceDeleteState = { id: "", name: "", busy: false };
const lifecycleSnapshots = new Map();
const pendingLifecycleActions = new Map();
let toastSequence = 0;
let activeSettingsTab = "appearance";
let activeInstanceDetailTab = "general";
let instanceStorageLoading = false;
let activeBackupTab = "snapshots";
let backupScheduleState = null;
let backupScheduleLoading = false;
let backupScheduleRequestId = 0;
let settingsKeyPreviewTimer = null;
let auditFilterTimer = null;
let localizationSettingsRequestId = 0;
const appearanceVisualState = {
	backgroundImage: "",
	backgroundBlur: 8,
	backgroundDim: 35,
	glassBlur: 18,
	cardStyle: "crystal-glass",
	animationLevel: "full",
};
const moduleContrastImage = {
	src: "",
	width: 0,
	height: 0,
	pixels: null,
	canvasWidth: 0,
	canvasHeight: 0,
	loading: false,
};
let moduleContrastFrame = 0;
let moduleContrastTimer = 0;
const glassPointerSelector = [
	".topbar",
	".panel",
	".metric",
	".instance-card",
	".settings-nav",
	".overview-banner",
	".appearance-glass-card",
	".instance-detail-panel",
	".velocity-summary-panel",
	".velocity-settings-panel",
	".velocity-backend-panel",
	".audit-instance-stat",
	".access-sync-section",
	".settings-scope-panel",
].join(",");
const moduleContrastSelector = `${glassPointerSelector}, .section-toolbar, .settings-section-head`;
let glassPointerFrame = 0;
let glassPointerElement = null;
let glassPointerClientX = 0;
let glassPointerClientY = 0;
const syncState = {
	activeTab: "access",
	sourceId: "",
	sourceData: null,
	players: [],
	selectedPlayers: new Set(),
	targetIds: new Set(),
	backups: [],
	selectedBackups: new Set(),
	preview: null,
	loading: false,
};
const syncScheduleState = {
	loading: false,
	loaded: false,
	saving: false,
	running: false,
	data: null,
	tasks: [],
	pollTimer: 0,
};
const globalSearchState = {
	open: false,
	query: "",
	scope: "",
	items: [],
	selectedIndex: 0,
	loading: false,
	requestId: 0,
	timer: 0,
	commandCatalogRequested: false,
};
let commandCatalogState = {
	items: [],
	query: "",
	filter: "all",
	collapsed: new Set(),
	loading: false,
	loaded: false,
	signature: "",
	requestId: 0,
};
let databaseValidationState = {
	initialized: false,
	polling: false,
	pollToken: 0,
	jobId: null,
};
let playerAccessState = {
	editable: false,
	serverOnline: false,
};
let permissionAccessState = {
	editable: false,
	mcdrOnline: false,
	defaultLevel: "user",
};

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

function displayPath(value) {
	let text = String(value ?? "").trim().replace(/\\/g, "/");
	if (!text) return "-";
	if (text === ".") return "当前实例目录";
	if (text.startsWith("./")) text = text.slice(2);
	if (text.startsWith("当前实例目录/")) {
		text = text.slice("当前实例目录/".length);
	}
	return text || "当前实例目录";
}

const instanceRoleLabels = {
	survival: "生存服",
	creative: "创造服",
	lobby: "大厅服",
	mirror: "镜像服",
	custom: "自定义",
};

const instanceStateLabels = {
	running: "运行中",
	starting: "启动中",
	idle: "MCDR 在线",
	stopped: "已停止",
	"agent-offline": "代理未运行",
	deleted: "已删除",
};

function instanceById(id) {
	return instanceState.items.find((item) => item.id === id) || null;
}

function primeBackupEnabledFor(item) {
	return Boolean(item?.plugins?.prime_backup?.enabled);
}

function pluginEnabledFrom(availability, pluginId) {
	return Boolean(availability?.[pluginId]?.enabled);
}

function activePluginAvailability() {
	if (instanceState.supported) {
		return instanceById(getActiveInstanceId())?.plugins || null;
	}
	return singleInstancePlugins;
}

function activePluginEnabled(pluginId) {
	if (!pluginEnabledFrom(activePluginAvailability(), pluginId)) return false;
	const runtimeKey = instanceState.supported ? getActiveInstanceId() : "__single__";
	if (runtimePluginState.key === runtimeKey && runtimePluginState.loadedIds) {
		return runtimePluginState.loadedIds.has(pluginId);
	}
	return true;
}

function activePrimeBackupEnabled() {
	return activePluginEnabled("prime_backup");
}

function syncSourcePluginAvailability() {
	return syncState.sourceData?.plugins || instanceById(syncState.sourceId)?.plugins || null;
}

function syncSourcePluginEnabled(pluginId) {
	return pluginEnabledFrom(syncSourcePluginAvailability(), pluginId);
}

function syncSourcePrimeBackupEnabled() {
	return syncSourcePluginEnabled("prime_backup");
}

async function loadPluginAvailability(force = false) {
	const requestId = ++pluginAvailabilityRequestId;
	if (instanceState.supported) {
		if (force) {
			const instanceIds = new Set();
			const activeId = getActiveInstanceId();
			if (activeId) instanceIds.add(activeId);
			if (activeView === "sync" && syncState.sourceId) instanceIds.add(syncState.sourceId);
			if (instanceIds.size) {
				try {
					const entries = await Promise.all([...instanceIds].map(async (id) => [
						id,
						await api(`/api/v1/plugins/availability?instance=${encodeURIComponent(id)}`),
					]));
					if (requestId === pluginAvailabilityRequestId) {
						for (const [id, availability] of entries) {
							const item = instanceById(id);
							if (item) item.plugins = availability;
							if (syncState.sourceId === id && syncState.sourceData) {
								syncState.sourceData.plugins = availability;
							}
						}
						pluginAvailabilityLastCheckedAt = Date.now();
					}
				} catch {
					// Keep the last known availability when a transient refresh fails.
				}
			}
		}
		applyPluginAvailability();
		return;
	}
	try {
		const data = await api("/api/v1/plugins/availability");
		if (requestId === pluginAvailabilityRequestId) {
			singleInstancePlugins = data;
			pluginAvailabilityLastCheckedAt = Date.now();
		}
	} catch {
		// Keep the last known availability during a temporary manager outage.
	}
	applyPluginAvailability();
}

async function refreshPluginAvailabilityIfStale() {
	if (pluginAvailabilityRefreshing) return;
	if (Date.now() - pluginAvailabilityLastCheckedAt < 5000) return;
	pluginAvailabilityRefreshing = true;
	try {
		await loadPluginAvailability(true);
	} finally {
		pluginAvailabilityRefreshing = false;
	}
}

function applyPluginAvailability() {
	const activeAvailability = activePluginAvailability();
	const sourceAvailability = syncSourcePluginAvailability();
	const requiredAvailability = (ids, availability) => ids
		.filter(Boolean)
		.every((pluginId) => pluginEnabledFrom(availability, pluginId));

	$$("[data-plugin-required]").forEach((node) => {
		const required = String(node.dataset.pluginRequired || "").split(/\s+/).filter(Boolean);
		const available = required.length > 0 && requiredAvailability(required, activeAvailability);
		node.dataset.pluginAvailable = available ? "true" : "false";
		node.setAttribute("aria-hidden", available ? "false" : "true");
	});
	$$("[data-plugin-source-required]").forEach((node) => {
		const required = String(node.dataset.pluginSourceRequired || "").split(/\s+/).filter(Boolean);
		const available = required.length > 0 && requiredAvailability(required, sourceAvailability);
		node.dataset.pluginSourceAvailable = available ? "true" : "false";
		node.setAttribute("aria-hidden", available ? "false" : "true");
	});
	$$("option[data-plugin-required]").forEach((option) => {
		const available = option.dataset.pluginAvailable === "true";
		option.disabled = !available;
		const select = option.closest("select");
		if (!available && select?.value === option.value) {
			select.value = select.options[0]?.value || "";
		}
	});
	$$("[data-plugin-container]").forEach((container) => {
		const hasHiddenDependent = [...container.querySelectorAll("[data-plugin-required]")]
			.some((node) => node.dataset.pluginAvailable !== "true");
		container.classList.toggle("has-hidden-plugin-dependent", hasHiddenDependent);
	});

	const pbEnabled = activePrimeBackupEnabled();
	$("#nav-backups")?.classList.toggle("hidden", !pbEnabled);
	$("#nav-database")?.classList.toggle("hidden", !pbEnabled);
	$("#open-backup-sync")?.classList.toggle("hidden", !(instanceState.supported && pbEnabled));
	$$("[data-nav-group]").forEach((group) => {
		const hasVisibleItem = [...group.querySelectorAll(".nav-item")].some((item) => (
			!item.classList.contains("hidden") && item.dataset.pluginAvailable !== "false"
		));
		group.classList.toggle("hidden", !hasVisibleItem);
	});
	const syncPbEnabled = syncSourcePrimeBackupEnabled();
	if (!pbEnabled && (activeView === "backups" || activeView === "database")) {
		setActiveView("overview");
		notify("当前实例未安装或未启用 PrimeBackup 插件，相关页面已隐藏", true);
	}
	if (!syncPbEnabled && syncState.activeTab === "backup") {
		setSyncTab("access");
	}
}

function updateInstanceContextBar(item, statusData = null) {
	const roleNode = $("#context-instance-role");
	const stateNode = $("#context-instance-state");
	const pathNode = $("#context-instance-path");
	const stateDot = $("#sidebar-instance-dot");
	const topbarInstance = $("#topbar-instance-name");
	if (!roleNode || !stateNode || !pathNode) return;
	const online = statusData
		? Boolean(statusData.minecraftOnline || statusData.minecraftActive)
		: Boolean(item?.minecraftOnline || item?.minecraftActive);
	const starting = statusData
		? Boolean(statusData.minecraftStarting)
		: Boolean(item?.minecraftStarting);
	const mcdrOnline = statusData ? Boolean(statusData.mcdrOnline) : Boolean(item?.mcdrOnline);
	const role = item ? (instanceRoleLabels[item.role] || instanceRoleLabels.custom) : "单实例";
	const stateLabel = online ? "运行中" : starting ? "启动中" : mcdrOnline ? "MCDR 在线" : item ? "已停止" : "已停止";
	roleNode.textContent = item?.primary ? `主服 · ${role}` : item ? role : "单实例";
	stateNode.textContent = (!item && !statusData) ? "正在读取" : stateLabel;
	if (stateDot) {
		stateDot.className = `status-dot ${
			online ? "online" : starting ? "starting" : (mcdrOnline || item?.agentOnline) ? "starting" : "offline"
		}`;
	}
	const serverDirectory = item?.serverDirectory || statusData?.config?.serverDirectory || ".";
	const gamePort = item?.gamePort || statusData?.ports?.minecraftPort || lastPortStatus?.minecraftPort;
	pathNode.textContent = gamePort ? `端口 ${gamePort}` : "端口 -";
	pathNode.title = displayPath(serverDirectory);
	if (topbarInstance) {
		topbarInstance.textContent = item?.name || statusData?.config?.instanceName || "PrimeBackup";
	}
	const consoleName = $("#console-scope-name");
	const consoleMeta = $("#console-scope-meta");
	if (consoleName) {
		consoleName.textContent = item
			? `${item.name}（${item.id}）`
			: statusData?.config?.instanceName || "单实例";
	}
	if (consoleMeta) {
		consoleMeta.textContent = item?.gamePort
			? `Minecraft 端口 ${item.gamePort}`
			: statusData?.config?.serverDirectory
				? `目录 ${displayPath(statusData.config.serverDirectory)}`
				: "端口 -";
	}
	const scopeName = item
		? `${item.name}（${item.id}）`
		: statusData?.config?.instanceName || "单实例";
	$$("[data-instance-scope-name]").forEach((node) => {
		node.textContent = scopeName;
	});
}

function instanceStateTone(item) {
	if (item?.deleted) return "offline";
	if (item?.minecraftOnline || item?.minecraftActive) return "online";
	if (item?.minecraftStarting || item?.agentOnline) return "starting";
	return "offline";
}

function renderInstanceRow(item) {
	const current = item.id === getActiveInstanceId();
	const deleted = Boolean(item.deleted);
	const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
	const state = deleted ? "deleted" : (item.state || "agent-offline");
	const stateLabel = instanceStateLabels[state] || state;
	const online = !deleted && Boolean(item.minecraftOnline || item.minecraftActive);
	const starting = !deleted && Boolean(item.minecraftStarting);
	const dot = deleted ? "offline" : online ? "online" : starting ? "starting" : item.agentOnline ? "starting" : "offline";
	const minecraftLabel = deleted
		? (online
			? t("instance.status.minecraftStillRunning", null, "仍运行")
			: t("instance.status.deleted", null, "已删除"))
		: online ? "运行中" : starting ? "启动中" : "已停止";
	const mcdrLabel = deleted
		? (item.mcdrOnline
			? t("instance.status.mcdrStillOnline", null, "仍在线")
			: t("instance.status.deleted", null, "已删除"))
		: item.mcdrOnline ? "在线" : "已停止";
	const agentLabel = deleted
		? (item.agentOnline ? "在线" : t("instance.status.invalidAgent", null, "失效"))
		: item.agentOnline ? "在线" : "离线";
	return `
		<button class="instance-fleet-row ${current ? "current" : ""} ${item.primary ? "primary" : ""} ${deleted ? "deleted" : ""}" type="button"
			role="option" aria-selected="${current ? "true" : "false"}"
			data-instance-select="${escapeHtml(item.id)}">
			<span class="status-dot ${dot}"></span>
			<span class="instance-fleet-main">
				<span class="instance-fleet-title">
					<strong>${escapeHtml(item.name)}</strong>
					${item.primary ? '<span class="tag success">主服</span>' : ""}
					<span class="tag">${escapeHtml(role)}</span>
					<span class="tag ${deleted ? "danger" : online ? "success" : state === "agent-offline" ? "warning" : ""}">${escapeHtml(stateLabel)}</span>
					${!deleted && item.portConflict ? `<span class="tag warning" title="${escapeHtml(item.portConflictReason || "端口配置冲突")}">端口冲突</span>` : ""}
					${!deleted && item.hasFabricProxyMod ? '<span class="tag">Velocity 后端</span>' : ""}
				</span>
				<small>${escapeHtml(deleted ? (item.missingReason || t("instance.missing.fallback", null, "实例文件已不存在或不完整")) : (item.description || "暂无实例说明"))}</small>
			</span>
			<span class="instance-fleet-stats">
				<span><small>Minecraft</small><strong>${minecraftLabel}</strong></span>
				<span><small>MCDR</small><strong>${mcdrLabel}</strong></span>
				<span><small>端口</small><strong>${escapeHtml(deleted ? "-" : (item.gamePort || "-"))}</strong></span>
				<span><small>控制代理</small><strong>${agentLabel}</strong></span>
			</span>
			<span class="instance-fleet-tail">
				<span class="tag ${deleted ? "danger" : current ? "success" : ""}">${deleted ? t("instance.status.cleanupOnly", null, "仅可删除") : current ? "当前管理" : "管理"}</span>
				<i data-lucide="chevron-right"></i>
			</span>
		</button>
	`;
}

function renderInstanceWorkbench(item) {
	const dot = $("#instance-workbench-dot");
	const name = $("#instance-workbench-name");
	const description = $("#instance-workbench-description");
	const tags = $("#instance-workbench-tags");
	const facts = $("#instance-workbench-facts");
	const alerts = $("#instance-workbench-alerts");
	const consoleButton = $("#instance-workbench-console");
	const toggleButton = $("#instance-workbench-toggle");
	const restartButton = $("#instance-workbench-restart");
	const deleteButton = $("#instance-workbench-delete");
	const selectedTag = $("#instance-fleet-selected-tag");
	const detailPanel = $("#instance-detail-panel");
	const detailContent = detailPanel?.querySelector(".instance-detail-content");
	const detailTabs = $$(".instance-detail-tab");
	if (!dot || !name || !description || !tags || !facts || !alerts) return;
	const setDetailInteractive = (interactive) => {
		detailPanel?.classList.toggle("instance-deleted", !interactive);
		if (detailContent) {
			detailContent.inert = !interactive;
			detailContent.setAttribute("aria-disabled", interactive ? "false" : "true");
		}
		detailTabs.forEach((button) => {
			button.disabled = !interactive;
		});
	};
	if (!item) {
		dot.className = "status-dot offline";
		name.textContent = "未选择实例";
		description.textContent = "请从上方实例总览选择一个实例。";
		tags.innerHTML = "";
		facts.innerHTML = "";
		alerts.innerHTML = "";
		if (selectedTag) selectedTag.textContent = "当前：-";
		if (consoleButton) {
			consoleButton.disabled = true;
			delete consoleButton.dataset.instanceEnter;
		}
		if (toggleButton) {
			toggleButton.disabled = true;
			toggleButton.className = "button secondary";
			toggleButton.innerHTML = '<i data-lucide="play"></i><span>启动实例</span>';
			delete toggleButton.dataset.instanceAction;
			delete toggleButton.dataset.instanceId;
		}
		if (restartButton) {
			restartButton.disabled = true;
			delete restartButton.dataset.instanceAction;
			delete restartButton.dataset.instanceId;
		}
		if (deleteButton) {
			deleteButton.disabled = true;
			deleteButton.title = "";
			delete deleteButton.dataset.instanceDelete;
			const label = deleteButton.querySelector("span");
			if (label) label.textContent = "删除实例";
		}
		setDetailInteractive(true);
		return;
	}
	const deleted = Boolean(item.deleted);
	const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
	const state = deleted ? "deleted" : (item.state || "agent-offline");
	const stateLabel = instanceStateLabels[state] || state;
	const online = Boolean(item.minecraftOnline || item.minecraftActive);
	const starting = Boolean(item.minecraftStarting);
	const mcdrOnline = Boolean(item.mcdrOnline);
	const stopping = online || starting || (deleted && mcdrOnline);
	dot.className = `status-dot ${instanceStateTone(item)}`;
	name.textContent = item.name;
	description.textContent = deleted
		? (item.missingReason || t("instance.missing.fallback", null, "实例文件已不存在或不完整"))
		: (item.description || "暂无实例说明");
	tags.innerHTML = [
		item.primary ? '<span class="tag success">主服核心</span>' : "",
		`<span class="tag">${escapeHtml(role)}</span>`,
		`<span class="tag ${deleted ? "danger" : online ? "success" : state === "agent-offline" ? "warning" : ""}">${escapeHtml(stateLabel)}</span>`,
		!deleted && item.portConflict ? '<span class="tag warning">端口冲突</span>' : "",
		!deleted && item.hasFabricProxyMod ? '<span class="tag">Velocity 后端</span>' : "",
	].filter(Boolean).join("");
	if (selectedTag) selectedTag.textContent = `当前：${item.name}`;
	const minecraftLabel = deleted
		? (online
			? t("instance.missing.minecraftStillRunning", null, "仍运行（数据已删除）")
			: t("instance.status.deleted", null, "已删除"))
		: online ? "运行中" : starting ? "启动中" : "已停止";
	const mcdrLabel = deleted
		? (mcdrOnline
			? t("instance.missing.mcdrStillOnline", null, "仍在线（数据已删除）")
			: t("instance.status.deleted", null, "已删除"))
		: mcdrOnline ? "在线" : "已停止";
	facts.innerHTML = `
		<div><small>实例 ID</small><code>${escapeHtml(item.id)}</code></div>
		<div><small>Minecraft</small><strong>${minecraftLabel}</strong></div>
		<div><small>MCDR</small><strong>${mcdrLabel}</strong></div>
		<div><small>端口 / 自动启动</small><strong>${escapeHtml(deleted ? "-" : `${item.gamePort || "-"} · ${item.autoStart ? "自动" : "手动"}`)}</strong></div>
		<div><small>运行环境</small><strong>${deleted ? t("instance.missing.runtimeInvalid", null, "实例登记失效") : item.primary ? "主服核心环境" : item.sharedRuntime ? "复用主服运行时" : "独立运行时"}</strong></div>
		<div class="wide"><small>服务端目录</small><code>${escapeHtml(displayPath(item.serverDirectory || "."))}</code></div>
	`;
	const missingComponents = [];
	if (!deleted && !item.hasServerJar) missingComponents.push("服务端启动 JAR");
	if (!deleted && !item.hasFabricMod) missingComponents.push("PrimeBackup Fabric 模组");
	const portNotice = !deleted && item.portConflict
		? `<div class="field-note warning port-conflict-notice">
				<span><strong>端口冲突：</strong>${escapeHtml(
					friendlyErrorText(
						item.portConflictReason,
						item.portConflictCode,
						item.portConflictParams,
					),
				)}</span>
			</div>`
		: "";
	const deletedNotice = deleted
		? `<div class="field-note warning instance-deleted-notice">
				<span><strong>${escapeHtml(t("instance.missing.label", null, "实例已删除："))}</strong>${escapeHtml(
					item.missingReason || t("instance.missing.fallback", null, "实例文件已不存在或不完整"),
				)}。
				${escapeHtml(t("instance.missing.operationsBlocked", null, "启动、重启、控制台与配置修改操作已屏蔽；"))}${escapeHtml(
					stopping
						? t("instance.missing.runningHint", null, "请先停止仍在运行的服务，再删除实例登记。")
						: t("instance.missing.cleanupHint", null, "可直接删除实例登记，删除前会备份关键文件。"),
				)}</span>
			</div>`
		: "";
	const errorNotice = item.lastStartupError
		? `<div class="field-note warning"><strong>最近错误：</strong>${escapeHtml(
				friendlyErrorText(item.lastStartupError, item.lastErrorCode, item.lastErrorParams),
			)}</div>`
		: "";
	const componentNotice = deleted ? "" : missingComponents.length
		? `<div class="field-note warning component-notice">
				<span><strong>待补齐：</strong>${escapeHtml(missingComponents.join("、"))}。补齐时只复制主服缺失的组件，不覆盖已有文件。</span>
				${item.primary ? "" : `<button class="button secondary" type="button" data-instance-action="prepare_components" data-instance-id="${escapeHtml(item.id)}"><i data-lucide="copy-plus"></i>从主服补齐</button>`}
			</div>`
		: `<div class="component-ready-note"><i data-lucide="circle-check"></i><span>运行组件完整 · MCDR/PB 插件自动准备${item.hasFabricProxyMod ? " · Velocity 后端已就绪" : ""}</span></div>`;
	const operationNotice = instanceState.operation?.active
		? `<div class="sync-operation-banner">
				<i data-lucide="lock"></i>
				<span>控制中心正在执行「${escapeHtml(instanceState.operation.label || "实例或同步操作")}」，期间暂时锁定实例启停与重启。</span>
			</div>`
		: "";
	alerts.innerHTML = `${operationNotice}${deletedNotice}${portNotice}${errorNotice}${componentNotice}`;
	if (consoleButton) {
		consoleButton.disabled = item.enabled === false || deleted;
		consoleButton.dataset.instanceEnter = item.id;
	}
	if (toggleButton) {
		if (deleted) {
			toggleButton.disabled = !stopping || Boolean(instanceState.operation?.active);
			if (stopping) {
				toggleButton.dataset.instanceAction = "stop";
				toggleButton.dataset.instanceId = item.id;
				toggleButton.className = "button secondary danger-quiet";
				toggleButton.innerHTML = `<i data-lucide="square"></i><span>${escapeHtml(t("instance.missing.stopRunning", null, "停止运行中的实例"))}</span>`;
			} else {
				delete toggleButton.dataset.instanceAction;
				delete toggleButton.dataset.instanceId;
				toggleButton.className = "button secondary";
				toggleButton.innerHTML = `<i data-lucide="trash-2"></i><span>${escapeHtml(t("instance.missing.invalidLabel", null, "实例已失效"))}</span>`;
			}
		} else {
			toggleButton.disabled = item.enabled === false || Boolean(instanceState.operation?.active);
			toggleButton.dataset.instanceAction = stopping ? "stop" : "start";
			toggleButton.dataset.instanceId = item.id;
			toggleButton.className = stopping ? "button secondary danger-quiet" : "button secondary";
			toggleButton.innerHTML = stopping
				? '<i data-lucide="square"></i><span>停止实例</span>'
				: '<i data-lucide="play"></i><span>启动实例</span>';
		}
	}
	if (restartButton) {
		restartButton.disabled = deleted || item.enabled === false || Boolean(instanceState.operation?.active);
		if (deleted) {
			delete restartButton.dataset.instanceAction;
			delete restartButton.dataset.instanceId;
		} else {
			restartButton.dataset.instanceAction = "restart";
			restartButton.dataset.instanceId = item.id;
		}
	}
	if (deleteButton) {
		deleteButton.disabled = item.primary || Boolean(instanceState.operation?.active);
		deleteButton.dataset.instanceDelete = item.id;
		deleteButton.title = item.primary
			? t("instance.delete.primaryProtected", null, "主实例受保护，不能删除")
			: deleted
				? t("instance.missing.cleanupTitle", null, "清理实例登记（可选择是否删除全部数据）")
				: t("instance.delete.action", null, "删除实例");
		const label = deleteButton.querySelector("span");
		if (label) {
			label.textContent = deleted
				? t("instance.missing.cleanRegistration", null, "清理实例登记")
				: t("instance.delete.action", null, "删除实例");
		}
	}
	setDetailInteractive(!deleted);
}

function renderInstanceSelector() {
	const card = $("#sidebar-instance-switcher");
	const tabs = $("#instance-tabs");
	const select = $("#instance-switcher");
	const manageSelect = $("#manage-instance-select");
	const groupButton = $("#context-open-instances");
	if (card) card.classList.toggle("single", !instanceState.supported || !instanceState.items.length);
	if (!instanceState.supported || !instanceState.items.length) {
		tabs?.classList.add("hidden");
		groupButton?.classList.add("hidden");
		if (manageSelect) manageSelect.innerHTML = "";
		setActiveInstanceId("");
		updateInstanceContextBar(null, status);
		renderInstanceDetailTabs();
		return;
	}
	tabs?.classList.remove("hidden");
	groupButton?.classList.remove("hidden");
	const active = getActiveInstanceId();
	if (!instanceById(active)) {
		setActiveInstanceId(instanceState.defaultId || instanceState.items[0].id);
	}
	const activeId = getActiveInstanceId();
	if (tabs) {
		tabs.innerHTML = instanceState.items.map((item) => {
			const deleted = Boolean(item.deleted);
			const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
			const online = !deleted && Boolean(item.minecraftOnline || item.minecraftActive);
			const starting = !deleted && Boolean(item.minecraftStarting);
			const dot = deleted ? "offline" : online ? "online" : starting ? "starting" : item.agentOnline ? "starting" : "offline";
			return `
				<button class="instance-tab ${item.id === activeId ? "active" : ""} ${deleted ? "deleted" : ""}" type="button"
					role="tab" aria-selected="${item.id === activeId ? "true" : "false"}"
					data-instance-switch="${escapeHtml(item.id)}"
					title="${escapeHtml(item.primary ? "主服 · " : "")}${escapeHtml(item.name)} · ${deleted ? escapeHtml(t("instance.status.deleted", null, "已删除")) : `端口 ${escapeHtml(item.gamePort || "-")}`}">
					<span class="status-dot ${dot}"></span>
					<span class="instance-tab-copy">
						<strong>${escapeHtml(item.primary ? `主服 · ${item.name}` : item.name)}</strong>
						<small>${escapeHtml(deleted ? t("instance.status.deleted", null, "已删除") : role)} · ${escapeHtml(deleted ? "-" : (item.gamePort || "-"))}</small>
					</span>
				</button>
			`;
		}).join("");
	}
	if (select) {
		select.innerHTML = instanceState.items.map((item) => {
			const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
			const primary = item.primary ? "主服 · " : "";
			const suffix = item.deleted ? ` · ${t("instance.status.deleted", null, "已删除")}` : "";
			return `<option value="${escapeHtml(item.id)}">${escapeHtml(primary + item.name)} (${escapeHtml(role)})${suffix}</option>`;
		}).join("");
		select.value = activeId;
	}
	if (manageSelect) {
		manageSelect.innerHTML = instanceState.items.map((item) => {
			const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
			const primary = item.primary ? "主服 · " : "";
			const suffix = item.deleted ? ` · ${t("instance.status.deleted", null, "已删除")}` : "";
			return `<option value="${escapeHtml(item.id)}">${escapeHtml(primary + item.name)} (${escapeHtml(role)})${suffix}</option>`;
		}).join("");
		manageSelect.value = activeId;
	}
	updateInstanceContextBar(instanceById(activeId));
	renderInstanceDetailTabs();
	syncInstanceTransferAddress();
}

function syncInstanceTransferAddress(force = false) {
	const input = $("#instance-transfer-address");
	if (!input) return;
	if (force) instanceTransferDirty = false;
	const item = instanceState.supported ? instanceById(getActiveInstanceId()) : null;
	if (force || (!instanceTransferDirty && document.activeElement !== input)) {
		input.value = item?.transferAddress || "";
	}
	input.disabled = !instanceState.supported || !item || Boolean(item.deleted);
	const button = $("#save-instance-transfer-address");
	if (button) button.disabled = !instanceState.supported || !item || Boolean(item.deleted);
	const effective = $("#instance-transfer-effective");
	if (effective) {
		effective.textContent = `当前生效地址：${item?.transferTarget || "-"}`;
	}
}

function renderInstanceDetailTabs() {
	const target = $("#instance-detail-tabs");
	if (!target) return;
	if (!instanceState.supported || !instanceState.items.length) {
		target.innerHTML = '<span class="empty">单实例模式</span>';
		return;
	}
	const activeId = getActiveInstanceId();
	target.innerHTML = instanceState.items.map((item) => {
		const deleted = Boolean(item.deleted);
		const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
		const online = !deleted && Boolean(item.minecraftOnline || item.minecraftActive);
		return `
			<button class="instance-detail-instance-tab ${item.id === activeId ? "active" : ""} ${deleted ? "deleted" : ""}" type="button"
				data-instance-switch="${escapeHtml(item.id)}">
				<span class="status-dot ${deleted ? "offline" : online ? "online" : item.agentOnline ? "starting" : "offline"}"></span>
				<span><strong>${escapeHtml(item.name)}</strong><small>${deleted ? escapeHtml(t("instance.status.deleted", null, "已删除")) : escapeHtml(item.primary ? "主服" : role)} · ${escapeHtml(item.id)}</small></span>
			</button>
		`;
	}).join("");
}

function renderInstances() {
	const list = $("#instance-list");
	const fleetCount = $("#instance-fleet-count");
	if (!list) return;
	$$("[data-instance-filter]").forEach((button) => {
		button.classList.toggle("active", button.dataset.instanceFilter === instanceState.filter);
	});
	const total = instanceState.items.length;
	const agents = instanceState.items.filter((item) => item.agentOnline).length;
	const online = instanceState.items.filter((item) => item.minecraftOnline || item.minecraftActive).length;
	const totalNode = $("#instance-total-count");
	const agentNode = $("#instance-agent-count");
	const onlineNode = $("#instance-online-count");
	if (totalNode) totalNode.textContent = String(total);
	if (agentNode) agentNode.textContent = String(agents);
	if (onlineNode) onlineNode.textContent = String(online);
	if (!instanceState.supported) {
		list.innerHTML = '<div class="empty">当前运行的是单实例 Manager，未启用多服控制中心。</div>';
		if (fleetCount) fleetCount.textContent = "单实例模式";
		renderInstanceWorkbench(null);
		renderIcons();
		return;
	}
	if (!instanceState.items.length) {
		list.innerHTML = '<div class="empty">尚未创建实例</div>';
		if (fleetCount) fleetCount.textContent = "0 个实例";
		renderInstanceWorkbench(null);
		renderIcons();
		return;
	}
	const active = instanceById(getActiveInstanceId())
		|| instanceState.items.find((item) => item.primary)
		|| instanceState.items[0];
	renderInstanceWorkbench(active);
	const ordered = [...instanceState.items].sort((left, right) => (
		Number(Boolean(right.primary)) - Number(Boolean(left.primary))
	));
	const filter = instanceState.filter || "all";
	const visible = ordered.filter((item) => (
		filter === "all"
		|| (filter === "primary" ? item.primary : item.role === filter)
	));
	list.innerHTML = visible.length
		? visible.map((item) => renderInstanceRow(item)).join("")
		: '<div class="empty">当前筛选条件下没有实例</div>';
	if (fleetCount) fleetCount.textContent = `显示 ${visible.length} / ${total} 个实例`;
	updateInstanceContextBar(active);
	renderIcons();
	renderOverviewOrchestrator();
	renderVelocityWidgets();
	if (activeView === "instance-manage") applyInstanceAutoStartOverride();
}

function renderOverviewOrchestrator() {
	const root = $("#overview-orchestrator");
	if (!root) return;
	if (!instanceState.supported || !instanceState.items.length) {
		root.classList.add("hidden");
		return;
	}
	root.classList.remove("hidden");
	const items = instanceState.items;
	const primary = items.find((item) => item.primary) || items[0];
	const online = items.filter((item) => item.minecraftOnline || item.minecraftActive).length;
	const agents = items.filter((item) => item.agentOnline).length;
	const summary = $("#orchestrator-summary");
	const proxyPill = $("#orchestrator-proxy-pill");
	const proxy = velocityState;
	if (proxyPill && proxy) {
		if (!proxy.enabled) {
			proxyPill.textContent = "Velocity 未启用";
			proxyPill.className = "tag";
		} else if (proxy.running) {
			proxyPill.textContent = `Velocity 在线 · ${proxy.port}`;
			proxyPill.className = "tag success";
		} else {
			proxyPill.textContent = "Velocity 已配置 · 未运行";
			proxyPill.className = "tag warning";
		}
	}
	if (summary) {
		const proxySummary = proxy?.enabled
			? (proxy.running ? `Velocity 入口 ${proxy.port}` : "Velocity 未运行")
			: "原版 Transfer 切服";
		summary.textContent =
			`主服 ${primary.name} · ${items.length} 个实例 · ${online} 个 Minecraft 在线 · ${agents} 个控制代理在线 · ${proxySummary}`;
	}
	const activeId = getActiveInstanceId();
	const list = $("#orchestrator-instance-list");
	if (list) {
		list.innerHTML = items.map((item) => {
			const deleted = Boolean(item.deleted);
			const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
			const stateLabel = deleted
				? t("instance.status.deleted", null, "已删除")
				: (instanceStateLabels[item.state] || item.state || "未知");
			const onlineItem = !deleted && (item.minecraftOnline || item.minecraftActive);
			const current = item.id === activeId;
			return `
				<button type="button" class="orchestrator-instance ${current ? "current" : ""} ${item.primary ? "primary" : ""} ${deleted ? "deleted" : ""}"
					data-instance-switch="${escapeHtml(item.id)}" aria-pressed="${current ? "true" : "false"}">
					<span class="orchestrator-instance-main">
						<span class="status-dot ${deleted ? "offline" : onlineItem ? "online" : item.agentOnline ? "starting" : "offline"}"></span>
						<span class="orchestrator-instance-copy">
							<strong>${escapeHtml(item.name)} ${item.primary ? '<span class="tag success">主服</span>' : ""}</strong>
							<small>${escapeHtml(role)} · ${escapeHtml(stateLabel)} · ${deleted ? escapeHtml(t("instance.status.registrationOnly", null, "仅可清理登记")) : `端口 ${escapeHtml(item.gamePort || "-")}${item.portConflict ? " · 端口冲突" : ""}${item.sharedRuntime ? " · 复用主服运行时" : ""}`}</small>
						</span>
					</span>
					${current ? '<span class="orchestrator-current-mark"><i data-lucide="check"></i>当前</span>' : ""}
				</button>
			`;
		}).join("");
	}
	renderIcons();
	scheduleModuleContrastRefresh(40, true);
}

async function loadInstances(force = false) {
	if (!instanceState.supported || instanceState.loading) return;
	if (!force && instanceState.loaded && activeView !== "instances" && activeView !== "instance-manage") return;
	instanceState.loading = true;
	try {
		const payload = await api("/api/v1/instances");
		instanceState.items = Array.isArray(payload.instances) ? payload.instances : [];
		instanceState.defaultId = payload.defaultInstanceId || "";
		instanceState.operation = payload.operation || null;
		if (payload.velocity) velocityState = payload.velocity;
		instanceState.loaded = true;
		observeLifecycleItems(instanceState.items);
		renderInstanceSelector();
		renderInstances();
		populateAuditInstanceFilter();
		applyPluginAvailability();
		pluginAvailabilityLastCheckedAt = Date.now();
	} catch (error) {
		if (activeView === "instances" || activeView === "instance-manage") {
			const list = $("#instance-list");
			if (list) list.innerHTML = `<div class="empty">${escapeHtml(friendlyErrorText(error))}</div>`;
		}
	} finally {
		instanceState.loading = false;
	}
}

async function initInstances() {
	try {
		const payload = await api("/api/v1/instances");
		if (!payload?.controlMode) {
			renderInstanceSelector();
			return false;
		}
		instanceState.supported = true;
		instanceState.items = Array.isArray(payload.instances) ? payload.instances : [];
		instanceState.defaultId = payload.defaultInstanceId || "";
		instanceState.operation = payload.operation || null;
		if (payload.velocity) velocityState = payload.velocity;
		instanceState.loaded = true;
		observeLifecycleItems(instanceState.items);
		const activeId = getActiveInstanceId();
		if (activeId && instanceById(activeId)) {
			setActiveInstanceId(activeId);
		} else {
			setActiveInstanceId(instanceState.defaultId || instanceState.items[0]?.id || "");
		}
		renderInstanceSelector();
		renderInstances();
		populateAuditInstanceFilter();
		$("#control-center-restart-card")?.classList.remove("hidden");
		$("#nav-instances")?.classList.remove("hidden");
		$("#nav-instance-manage")?.classList.remove("hidden");
		$("#nav-sync")?.classList.remove("hidden");
		$("#open-backup-sync")?.classList.remove("hidden");
		const shutdown = $("#shutdown-manager");
		if (shutdown) {
			shutdown.title = "安全停止全部实例后关闭控制中心";
			const label = shutdown.querySelector("span");
			if (label) label.textContent = t("topbar.shutdown", null, "关闭控制中心");
		}
		renderVelocityWidgets();
		applyPluginAvailability();
		pluginAvailabilityLastCheckedAt = Date.now();
		return true;
	} catch {
		instanceState.supported = false;
		$("#nav-instances")?.classList.add("hidden");
		$("#nav-instance-manage")?.classList.add("hidden");
		renderInstanceSelector();
		return false;
	}
}

async function switchToInstance(id, targetView = "") {
	if (!id) return;
	if (targetView === "console" && instanceById(id)?.deleted) {
		targetView = "instance-manage";
	}
	const previous = getActiveInstanceId();
	const changed = previous !== id;
	if (changed) {
		setActiveInstanceId(id);
		backupCache = [];
		temporaryBackupCache = [];
		settingsDirty = false;
		instanceTransferDirty = false;
		$("#settings-save-status")?.classList.add("hidden");
		consoleLinesBySource = { mcdr: [], minecraft: [] };
		consoleClearMarkers = { mcdr: null, minecraft: null };
		consoleCounts = { mcdr: 0, minecraft: 0 };
		resetConsoleRenderState();
		commandCatalogState.loaded = false;
		commandCatalogState.items = [];
		const url = new URL(location.href);
		url.searchParams.set("instance", id);
		history.replaceState(null, "", `${url.pathname}${url.search}${url.hash}`);
	}
	closeServiceMenu();
	renderInstanceSelector();
	syncInstanceTransferAddress(true);
	renderInstances();
	applyPluginAvailability();
	if (targetView && targetView !== activeView) {
		setActiveView(targetView);
	} else if (changed) {
		reloadInstanceScopedView();
	}
	if (changed) {
		const active = instanceById(id);
		notify(`已切换到 ${active?.name || id}`);
		await loadStatus();
		await loadVelocityStatus();
		scheduleModuleContrastRefresh(80, true);
	}
}

async function runInstanceAction(id, action) {
	const targetItem = id ? instanceById(id) : null;
	if (targetItem?.deleted && action !== "stop") {
		const detail = friendlyErrorText(
			targetItem.missingReason || t("instance.missing.fallback", null, "实例文件已不存在或不完整"),
			"E_INSTANCE_DELETED",
			{ instance: targetItem.name },
		);
		notify(detail, true);
		pushLifecycleToast(
			targetItem.name,
			t("instance.toast.actionBlocked", null, "操作已屏蔽"),
			detail,
			"warning",
		);
		return;
	}
	const pendingIds = [];
	const pendingAction = action === "restart"
		? "restart"
		: action === "start"
			? "start"
			: action === "stop"
				? "stop"
				: "";
	if (id && pendingAction && beginLifecycleAction(id, pendingAction)) {
		pendingIds.push(id);
	} else if (action === "start_all" || action === "stop_all") {
		const itemAction = action === "start_all" ? "start" : "stop";
		for (const item of instanceState.items) {
			if (!item?.id || item.enabled === false) continue;
			if (action === "start_all" && item.deleted) continue;
			if (beginLifecycleAction(item.id, itemAction)) pendingIds.push(item.id);
		}
	}
	try {
		const result = await post("/api/v1/instances/action", { id, action });
		if (Array.isArray(result?.results)) {
			const failures = result.results
				.filter((item) => !item.ok)
				.map((item) => ({
					...item,
					name: item.name || instanceById(item.id)?.name || item.id,
				}));
			if (result.velocity && result.velocity.ok === false) {
				failures.push({
					id: "velocity",
					name: "Velocity 代理",
					error: result.velocity.error,
					errorCode: result.velocity.errorCode,
					errorParams: result.velocity.errorParams,
				});
			}
			const succeeded = result.results.filter((item) => item.ok).length;
			const actionLabel = action === "start_all"
				? "批量启动"
				: action === "stop_all"
					? "批量停止"
					: "实例操作";
			if (!failures.length) {
				notify(`${actionLabel}完成：成功 ${succeeded} 个实例`);
			} else {
				const details = failures.map((item) => (
					`${item.name}：${friendlyErrorText(item.error || "操作失败", item.errorCode, item.errorParams)}`
				)).join("；");
				notify(
					`${actionLabel}完成：成功 ${succeeded} 个，失败 ${failures.length} 个。${details}`,
					true,
				);
			}
			for (const failure of failures) {
				if (failure.id && failure.id !== "velocity") {
					clearLifecyclePending(failure.id);
				}
				pushToast(
					`${failure.name} · ${actionLabel}失败`,
					friendlyErrorText(
						failure.error || "操作失败",
						failure.errorCode,
						failure.errorParams,
					),
					"error",
				);
			}
		} else {
			notify(result?.message || "实例操作已提交");
		}
		await loadInstances(true);
		if (!id) await loadVelocityStatus();
		await refreshLifecycleStatus(
			id || getActiveInstanceId(),
			action.includes("stop") ? "stopped" : action.includes("start") ? "running" : "restart",
		);
	} catch (error) {
		for (const pendingId of pendingIds) clearLifecyclePending(pendingId);
		const failureName = targetItem?.name || (id ? id : "实例操作");
		const failureTitle = action === "restart"
			? t("instance.toast.restartFailed", null, "重启失败")
			: action === "start"
				? t("instance.toast.startFailed", null, "启动失败")
				: action === "stop"
					? t("instance.toast.stopFailed", null, "停止失败")
					: action === "start_all"
						? t("instance.toast.batchStartFailed", null, "批量启动失败")
						: action === "stop_all"
							? t("instance.toast.batchStopFailed", null, "批量停止失败")
							: t("instance.toast.operationFailed", null, "操作失败");
		pushToast(
			`${failureName} · ${failureTitle}`,
			friendlyErrorText(error),
			"error",
		);
		notify(error, true);
	}
}

async function refreshLifecycleStatus(id, target = "restart") {
	const rounds = target === "restart" || target === "running" ? 12 : 18;
	for (let round = 0; round < rounds; round++) {
		await new Promise((resolve) => setTimeout(resolve, round === 0 ? 300 : 500));
		if (instanceState.supported) await loadInstances(true);
		if (!id || id === getActiveInstanceId()) await loadStatus();
		if (!instanceState.supported) {
			const mcdrOnline = Boolean(status?.mcdrOnline ?? status?.process?.running);
			const minecraftOnline = Boolean(
				status?.minecraftOnline
				|| status?.minecraftActive
				|| status?.minecraftStarting
				|| status?.serverOnline
			);
			if (target === "stopped" && !mcdrOnline && !minecraftOnline) break;
			if (target === "running" && (mcdrOnline || minecraftOnline)) break;
			if (target === "mc_stopped" && !minecraftOnline) break;
			continue;
		}
		const item = id ? instanceById(id) : null;
		if (!item) continue;
		const minecraftRunning = Boolean(item.minecraftOnline || item.minecraftActive || item.minecraftStarting);
		const stopped = !minecraftRunning
			&& !item.minecraftStarting
			&& (target === "mc_stopped" || !item.mcdrOnline);
		if (target === "stopped" && stopped) break;
		if (target === "mc_stopped" && !minecraftRunning) break;
		if (target === "running" && (minecraftRunning || item.mcdrOnline)) break;
	}
	if (!id || id === getActiveInstanceId()) await loadStatus();
	if (instanceState.supported) await loadVelocityStatus();
}

function velocityStatusLabel(v) {
	if (!v) return "正在读取";
	if (v.running) return "运行中";
	if (!v.enabled) return "未启用";
	if (!v.jarPresent) return "已启用 · 缺少 JAR";
	return "已启用 · 未运行";
}

function fillVelocityForm(v) {
	const form = $("#velocity-config-form");
	if (!form || !v || velocityFormDirty) return;
	form.elements.enabled.checked = Boolean(v.enabled);
	form.elements.autoStart.checked = Boolean(v.autoStart);
	form.elements.onlineMode.checked = v.onlineMode !== false;
	form.elements.bindHost.value = v.bindHost || "0.0.0.0";
	form.elements.port.value = v.port || 25565;
	form.elements.memoryMb.value = v.memoryMb || 512;
	form.elements.motd.value = v.motd || "PrimeBackup Multi-Server";
}

function renderVelocityWidgets() {
	const v = velocityState;
	const supported = instanceState.supported;
	$("#instances-velocity-panel")?.classList.toggle("hidden", !supported);
	const velocityNav = $('[data-settings-tab="velocity"]');
	const velocitySection = $('[data-settings-section="velocity"]');
	velocityNav?.classList.toggle("hidden", !supported);
	velocitySection?.classList.toggle("hidden", !supported);
	const proxyPort = $("#instance-proxy-port");
	const proxyMode = $("#instance-proxy-mode");
	if (proxyPort && proxyMode) {
		if (!supported) {
			proxyPort.textContent = "直连";
			proxyMode.textContent = "单实例模式";
		} else if (v?.enabled) {
			proxyPort.textContent = String(v.port);
			proxyMode.textContent = v.running ? "Velocity 在线" : "Velocity 未运行";
		} else {
			proxyPort.textContent = "直连";
			proxyMode.textContent = "原版 Transfer";
		}
	}
	if (!v) return;

	const label = velocityStatusLabel(v);
	const stateClass = v.running ? "tag success" : v.enabled ? "tag warning" : "tag";
	for (const selector of ["#instances-velocity-state", "#velocity-settings-state"]) {
		const node = $(selector);
		if (!node) continue;
		node.textContent = label;
		node.className = stateClass;
	}
	const summary = $("#instances-velocity-summary");
	if (summary) {
		summary.textContent = v.enabled
			? `入口 ${v.bindHost}:${v.port} · ${v.backendCount} 个后端实例 · ${
				v.missingBackendMods?.length ? `${v.missingBackendMods.length} 个缺少 FabricProxy-Lite` : "后端转发模组齐全"
			} · 在线切服由代理控制台执行`
			: "可选启用统一入口、跨服切换和后端转发；关闭时保留原版 Transfer 切服。";
	}
	const state = $("#velocity-metric-state");
	if (state) {
		state.textContent = label;
		state.classList.toggle("warning-text", Boolean(v.enabled && (!v.running || v.portConflict)));
	}
	if ($("#velocity-metric-pid")) {
		$("#velocity-metric-pid").textContent = v.running && v.pid ? `PID ${v.pid}` : "独立 Java 进程";
	}
	if ($("#velocity-metric-address")) {
		$("#velocity-metric-address").textContent = `${v.bindHost}:${v.port}`;
	}
	if ($("#velocity-metric-jar")) {
		$("#velocity-metric-jar").textContent = v.jarPresent ? "已安装" : "未安装";
		$("#velocity-metric-jar").classList.toggle("warning-text", !v.jarPresent);
	}
	if ($("#velocity-metric-version")) {
		$("#velocity-metric-version").textContent = v.jarVersion || (v.jarPresent ? "本地 JAR" : "请先下载或手动放入");
	}
	if ($("#velocity-metric-secret")) {
		$("#velocity-metric-secret").textContent = v.secretConfigured ? "已生成" : "保存后生成";
	}
	for (const [selector, value] of [
		["#velocity-config-path", v.configFile],
		["#velocity-secret-path", v.secretFile],
		["#velocity-log-path", v.logFile],
	]) {
		const node = $(selector);
		if (node) {
			node.textContent = displayPath(value);
			node.title = displayPath(value);
		}
	}
	const warningList = $("#velocity-warning-list");
	if (warningList) {
		const warnings = Array.isArray(v.warnings) ? v.warnings : [];
		warningList.classList.toggle("hidden", warnings.length === 0);
		warningList.innerHTML = warnings.map((item) => (
			`<div><i data-lucide="triangle-alert"></i><span>${escapeHtml(item)}</span></div>`
		)).join("");
	}
	const bodies = $("#instances-velocity-body");
	if (bodies) {
		const backends = Array.isArray(v.backends) ? v.backends : [];
		const rows = backends.map((backend) => `
			<div class="velocity-summary-backend">
				<span class="status-dot ${backend.hasFabricProxyMod ? "online" : "starting"}"></span>
				<div>
					<strong>${escapeHtml(backend.name)} <span class="tag">${escapeHtml(backend.id)}</span>${backend.primary ? ' <span class="tag success">主服</span>' : ""}</strong>
					<small>${escapeHtml(backend.contactHost)}:${escapeHtml(backend.port)} · ${
						backend.hasFabricProxyMod ? "FabricProxy-Lite 已就绪" : "缺少 FabricProxy-Lite"
					}${backend.backendExposed ? " · 后端可被直连" : " · 后端仅本机监听"}</small>
				</div>
			</div>
		`).join("");
		bodies.innerHTML = rows || '<div class="empty">暂无可代理的启用实例</div>';
	}
	const backendList = $("#velocity-backend-list");
	if (backendList) {
		const backends = Array.isArray(v.backends) ? v.backends : [];
		backendList.innerHTML = backends.length ? backends.map((backend) => `
			<div class="velocity-backend-row ${backend.hasFabricProxyMod ? "ready" : "pending"}">
				<div class="velocity-backend-main">
					<span class="status-dot ${backend.hasFabricProxyMod ? "online" : "starting"}"></span>
					<div>
						<strong>${escapeHtml(backend.name)} <code>${escapeHtml(backend.id)}</code></strong>
						<small>连接地址 <code>${escapeHtml(backend.contactHost)}:${escapeHtml(backend.port)}</code> · Minecraft 正版验证 ${backend.onlineMode ? "开启" : "关闭"}</small>
					</div>
				</div>
				<div class="velocity-backend-tags">
					${backend.primary ? '<span class="tag success">主服</span>' : ""}
					<span class="tag ${backend.hasFabricProxyMod ? "success" : "warning"}">${
						backend.hasFabricProxyMod ? "FabricProxy-Lite 已安装" : "缺少 FabricProxy-Lite"
					}</span>
					<span class="tag ${backend.backendExposed ? "warning" : "success"}">${
						backend.backendExposed ? "后端可直连" : "仅本机监听"
					}</span>
				</div>
			</div>
		`).join("") : '<div class="empty">暂无启用实例</div>';
	}
	fillVelocityForm(v);

	const canStart = Boolean(v.enabled && v.jarPresent && !v.running && !v.portConflict);
	const setDisabled = (selector, disabled) => {
		const button = $(selector);
		if (button) button.disabled = Boolean(disabled);
	};
	setDisabled("#velocity-start", !canStart);
	setDisabled("#instances-velocity-start", !canStart);
	setDisabled("#velocity-restart", !(v.enabled && v.jarPresent && v.running));
	setDisabled("#velocity-stop", !v.running);
	setDisabled("#instances-velocity-stop", !v.running);
	setDisabled("#velocity-download", v.running);
	setDisabled("#instances-velocity-download", v.running);
	setDisabled("#velocity-install-mods", !v.backendCount);
	setDisabled("#velocity-prepare-backends", !v.backendCount);
	renderIcons();
}

async function loadVelocityStatus() {
	if (!instanceState.supported) {
		renderVelocityWidgets();
		return;
	}
	try {
		velocityState = await api("/api/v1/control/velocity");
		renderVelocityWidgets();
		renderOverviewOrchestrator();
	} catch (error) {
		if (activeView === "instances" || activeView === "instance-manage" || (activeView === "settings" && activeSettingsTab === "velocity")) {
			showPanelSaveStatus("#velocity-save-status", `读取 Velocity 状态失败：${error.message}`, true);
		}
	}
}

async function runVelocityAction(action, payload = {}) {
	try {
		const result = await post("/api/v1/control/velocity/action", { action, ...payload });
		if (result?.ok === false) {
			notify(result.message || "Velocity 操作部分失败", true);
		} else {
			notify(result?.message || "Velocity 操作已提交");
		}
		await loadVelocityStatus();
		await loadInstances(true);
		if (action === "install_backend_mods" || action === "prepare_backends") {
			setTimeout(loadStatus, 500);
		}
		return result;
	} catch (error) {
		notify(error.message || "Velocity 操作失败", true);
		return null;
	}
}

function openInstanceCreateDialog() {
	const dialog = $("#instance-create-dialog");
	if (!dialog) return;
	$("#instance-create-form")?.reset();
	const autoStart = $("#instance-auto-start");
	if (autoStart) autoStart.checked = false;
	dialog.showModal();
	renderIcons();
	setTimeout(() => $("#instance-id")?.focus(), 40);
}

function openInstanceDeleteDialog(id) {
	const item = instanceById(id);
	if (!item) {
		notify(t("instance.delete.notFound", null, "未找到要删除的实例"), true);
		return;
	}
	if (item.primary) {
		notify(t("instance.delete.primaryProtected", null, "主实例受保护，不能删除"), true);
		return;
	}
	const dialog = $("#instance-delete-dialog");
	if (!dialog) return;
	instanceDeleteState = { id: item.id, name: item.name, busy: false };
	$("#instance-delete-form")?.reset();
	const nameNode = $("#instance-delete-name");
	const idNode = $("#instance-delete-id");
	const hintNode = $("#instance-delete-name-hint");
	const backupNode = $("#instance-delete-backup-path");
	if (nameNode) nameNode.textContent = item.name;
	if (idNode) idNode.textContent = item.id;
	if (hintNode) hintNode.textContent = item.name;
	if (backupNode) {
		backupNode.textContent = t(
			"instance.delete.backupPreview",
			{ id: item.id },
			`PrimeBackupControl/backups/deleted-instances/${item.id}/<时间>/`,
		);
	}
	syncInstanceDeleteDialogState();
	dialog.showModal();
	renderIcons();
	setTimeout(() => $("#instance-delete-confirm-name")?.focus(), 40);
}

function syncInstanceDeleteDialogState() {
	const dialog = $("#instance-delete-dialog");
	const dataToggle = $("#instance-delete-data");
	const dataRow = dialog?.querySelector(".instance-delete-data-row");
	const dataWarning = $("#instance-delete-data-warning");
	const nameInput = $("#instance-delete-confirm-name");
	const confirmToggle = $("#instance-delete-confirm");
	const submit = $("#instance-delete-submit");
	const submitLabel = submit?.querySelector("span");
	const deleteAll = Boolean(dataToggle?.checked);
	dataRow?.classList.toggle("danger-armed", deleteAll);
	dataWarning?.classList.toggle("hidden", !deleteAll);
	const nameMatches = Boolean(
		instanceDeleteState.id
		&& nameInput
		&& nameInput.value.trim() === instanceDeleteState.name
	);
	if (submit) {
		submit.disabled = instanceDeleteState.busy
			|| !confirmToggle?.checked
			|| !nameMatches;
	}
	if (submitLabel) {
		submitLabel.textContent = instanceDeleteState.busy
			? t("instance.delete.submitting", null, "正在备份并删除...")
			: deleteAll
				? t("instance.delete.submitData", null, "永久删除实例与全部数据")
				: t("instance.delete.submit", null, "删除实例");
	}
}

async function submitInstanceDelete() {
	if (instanceDeleteState.busy || !instanceDeleteState.id) return;
	const id = instanceDeleteState.id;
	const name = instanceDeleteState.name;
	const nameInput = $("#instance-delete-confirm-name");
	const confirmToggle = $("#instance-delete-confirm");
	if (nameInput?.value.trim() !== name || !confirmToggle?.checked) {
		syncInstanceDeleteDialogState();
		return;
	}
	const deleteData = Boolean($("#instance-delete-data")?.checked);
	if (deleteData && !confirm(
		t(
			"instance.delete.dataConfirm",
			{ name },
			`你已勾选删除实例“${name}”的全部数据，包括世界、模组、插件、MCDR 工作区和 PrimeBackup 数据。`
				+ "删除后无法恢复。确认继续？",
		),
	)) {
		return;
	}
	const finalMessage = deleteData
		? t(
			"instance.delete.finalConfirmData",
			{ name },
			`最终确认：永久删除实例“${name}”及其全部数据？此操作不可撤销。`,
		)
		: t(
			"instance.delete.finalConfirmKeep",
			{ name },
			`最终确认：从控制中心删除实例“${name}”？实例文件会保留在磁盘，仅移除控制中心登记。`,
		);
	if (!confirm(finalMessage)) return;
	instanceDeleteState.busy = true;
	syncInstanceDeleteDialogState();
	try {
		const result = await post("/api/v1/instances/delete", {
			id,
			confirm: "delete-instance",
			confirmName: name,
			deleteData,
			deleteDataConfirmed: deleteData,
		});
		const dialog = $("#instance-delete-dialog");
		if (dialog?.open) closeDialog(dialog);
		instanceDeleteState = { id: "", name: "", busy: false };
		pushToast(
			t("instance.delete.successTitle", { name }, `实例已删除 · ${name}`),
			t(
				deleteData
					? "instance.delete.successDetailData"
					: "instance.delete.successDetailKeep",
				{ backupPath: result?.backupPath || t("instance.delete.backupDir", null, "实例备份目录") },
				deleteData
					? `关键文件已备份到 ${result?.backupPath || "实例备份目录"}；实例全部数据已永久删除`
					: `关键文件已备份到 ${result?.backupPath || "实例备份目录"}；实例文件已保留`,
			),
			"warning",
		);
		notify(result?.message || t("instance.delete.completedNotice", { name }, "实例已删除"));
		clearLifecyclePending(id);
		lifecycleSnapshots.delete(id);
		await loadInstances(true);
		if (getActiveInstanceId() === id) {
			const fallback = instanceState.items.find((entry) => entry.primary)?.id
				|| instanceState.items[0]?.id
				|| "";
			if (fallback) {
				await switchToInstance(fallback, "instances");
			} else {
				setActiveInstanceId("");
				setActiveView("instances");
			}
		} else if (activeView === "instance-manage") {
			await loadStatus();
		}
	} catch (error) {
		notify(error, true);
		pushToast(t("instance.delete.failedToast", null, "删除实例失败"), friendlyErrorText(error), "error");
	} finally {
		if (instanceDeleteState.id === id) {
			instanceDeleteState.busy = false;
			syncInstanceDeleteDialogState();
		}
	}
}

function openInstanceMigrateDialog() {
	const dialog = $("#instance-migrate-dialog");
	if (!dialog) return;
	clearMigrationImportTimer();
	setMigrationImportBusy(false);
	$("#instance-migrate-form")?.reset();
	migrationState = { scan: null, scanning: false, importing: false, timer: 0 };
	resetMigrationScanPanel();
	dialog.showModal();
	renderIcons();
	setTimeout(() => $("#migration-instance-id")?.focus(), 40);
}

function resetMigrationScanPanel() {
	const target = $("#migration-scan-result");
	if (target) {
		target.className = "migration-scan-panel";
		target.innerHTML = `
			<span class="migration-scan-empty-icon"><i data-lucide="scan-search"></i></span>
			<div>
				<strong>尚未执行只读预检</strong>
				<p>填写实例信息并选择源目录后，点击“只读预检”。预检不会复制或修改任何文件。</p>
			</div>
		`;
	}
	const importButton = $("#migration-import");
	if (importButton) importButton.disabled = true;
	renderIcons();
}

function clearMigrationImportTimer() {
	if (migrationState.timer) {
		window.clearInterval(migrationState.timer);
		migrationState.timer = 0;
	}
}

function setMigrationImportBusy(busy, message = "") {
	const form = $("#instance-migrate-form");
	const progress = $("#migration-import-progress");
	const progressText = $("#migration-import-progress-text");
	const importButton = $("#migration-import");
	if (busy) {
		if (progressText) progressText.textContent = message;
		progress?.classList.remove("hidden");
		form?.setAttribute("aria-busy", "true");
		form?.querySelectorAll("input, select, textarea, button").forEach((control) => {
			control.disabled = true;
		});
		if (importButton) {
			importButton.classList.add("is-busy");
			importButton.innerHTML = '<i data-lucide="loader-circle"></i>正在导入...';
			importButton.disabled = true;
		}
		renderIcons();
		return;
	}
	clearMigrationImportTimer();
	progress?.classList.add("hidden");
	form?.removeAttribute("aria-busy");
	form?.querySelectorAll("input, select, textarea, button").forEach((control) => {
		control.disabled = false;
	});
	if (importButton) {
		importButton.classList.remove("is-busy");
		importButton.innerHTML = '<i data-lucide="folder-input"></i>导入并接管';
		importButton.disabled = Boolean(migrationState.importing) || !migrationState.scan?.canImport;
	}
	const scanButton = $("#migration-scan");
	if (scanButton) scanButton.disabled = Boolean(migrationState.scanning);
	renderIcons();
}

function startMigrationImportProgress(baseMessage) {
	clearMigrationImportTimer();
	const startedAt = Date.now();
	const update = () => {
		const target = $("#migration-import-progress-text");
		if (!target) return;
		const elapsed = Math.max(0, Math.floor((Date.now() - startedAt) / 1000));
		target.textContent = `${baseMessage}（已用 ${elapsed} 秒，源目录较大时可能需要数分钟，请勿关闭页面）`;
	};
	update();
	migrationState.timer = window.setInterval(update, 1000);
}

function invalidateMigrationScan() {
	if (!migrationState.scan) return;
	migrationState.scan = null;
	resetMigrationScanPanel();
}

function renderMigrationScan(scan) {
	const target = $("#migration-scan-result");
	const importButton = $("#migration-import");
	if (!target || !importButton) return;
	const blocked = Boolean(scan.running) || !scan.canImport;
	const warning = !blocked && Boolean(scan.portConflict);
	const tone = blocked ? "blocked" : warning ? "warning" : "ready";
	const statusLabel = blocked
		? t("migration.status.blockedLabel", null, "暂不可导入")
		: warning
			? t("migration.status.warningLabel", null, "可以导入 · 启动前需调整端口")
			: t("migration.status.readyLabel", null, "预检通过 · 可以导入");
	const statusTitle = blocked
		? t("migration.status.blockedTitle", null, "所选源目录中的 Minecraft 仍在运行")
		: warning
			? t("migration.status.warningTitle", null, "源目录可复制，但端口需要调整")
			: t("migration.status.readyTitle", null, "源目录已就绪");
	const facts = [
		["实例 ID", scan.instanceId || "-", ""],
		["目录结构", scan.mcdrRootDetected ? "MCDR 根目录" : "Minecraft 服务端目录", scan.mcdrRootDetected ? "仅复制 server/，原 MCDR 配置不迁移" : "直接复制该服务端目录"],
		["世界目录", scan.worldName || "world", scan.worldExists ? "已检测到世界文件" : "尚未检测到世界文件"],
		["Minecraft 端口", scan.gamePort || "-", scan.portListening ? "端口正被其他进程占用" : scan.existingInstanceConflict ? "与现有实例端口冲突" : "当前未发现监听冲突"],
		["服务端 JAR", scan.hasServerJar ? scan.serverJarName : "未检测到", scan.hasServerJar ? "启动组件可用" : "导入后需要补齐"],
		["PrimeBackup 模组", scan.hasFabricMod ? scan.fabricModName : "未检测到", scan.hasFabricMod ? "Fabric 模组已存在" : "导入后可从主服补齐"],
		["Mod 数量", String(Number(scan.modCount || 0)), "位于副本的 mods/ 目录"],
		["PrimeBackup 数据", scan.primeBackupDatabase ? "已检测到数据库" : "未检测到", "pb_files/prime_backup.db"],
	];
	const warnings = Array.isArray(scan.warnings) ? scan.warnings : [];
	const nextStep = blocked
		? t("migration.next.blocked", null, "停止源目录对应的 Minecraft 后重新预检；仅因端口被其他进程占用不会阻止复制。")
		: warning
			? t("migration.next.warning", null, "可以先导入；实例启动前请在“网络与端口”中为副本设置新的 Minecraft 端口。")
			: t("migration.next.ready", null, "可以导入为独立实例。导入不会自动启动服务器，也不会修改源目录。");
	target.className = `migration-scan-panel ${tone}`;
	target.innerHTML = `
		<div class="migration-scan-head">
			<span class="migration-scan-status-icon"><i data-lucide="${blocked ? "folder-lock" : warning ? "triangle-alert" : "circle-check"}"></i></span>
			<div>
				<span class="tag ${blocked ? "danger" : warning ? "warning" : "success"}">${escapeHtml(statusLabel)}</span>
				<strong>${escapeHtml(statusTitle)}</strong>
				<p>${escapeHtml(scan.message || "")}</p>
			</div>
		</div>
		<div class="migration-fact-grid">
			${facts.map(([label, value, note]) => `
				<div class="migration-fact">
					<span>${escapeHtml(label)}</span>
					<strong>${escapeHtml(value)}</strong>
					<small>${escapeHtml(note)}</small>
				</div>
			`).join("")}
		</div>
		<div class="migration-scan-warnings">
			<div class="migration-next-step">
				<i data-lucide="arrow-right"></i>
				<span><strong>${escapeHtml(t("migration.nextLabel", null, "下一步"))}</strong>${escapeHtml(nextStep)}</span>
			</div>
			${warnings.length ? `
				<ul>
					${warnings.map((warningText) => `<li>${escapeHtml(warningText)}</li>`).join("")}
				</ul>
			` : ""}
		</div>
	`;
	importButton.disabled = !scan.canImport;
	renderIcons();
}

async function scanMigrationSource() {
	if (migrationState.scanning || migrationState.importing) return;
	const id = $("#migration-instance-id")?.value.trim() || "";
	const sourceDirectory = $("#migration-source-directory")?.value.trim() || "";
	if (!id || !sourceDirectory) {
		notify("请填写实例 ID 和原服务器目录", true);
		return;
	}
	const button = $("#migration-scan");
	migrationState.scanning = true;
	migrationState.scan = null;
	if (button) button.disabled = true;
	$("#migration-import") && ($("#migration-import").disabled = true);
	try {
		const scan = await post("/api/v1/instances/migrate/scan", {
			id,
			name: $("#migration-instance-name")?.value.trim() || "",
			role: $("#migration-instance-role")?.value || "custom",
			description: $("#migration-instance-description")?.value.trim() || "",
			sourceDirectory,
		});
		migrationState.scan = scan;
		renderMigrationScan(scan);
		notify(
			scan.running
				? t("migration.notify.blocked", null, "所选源目录仍被占用，请先停止该目录对应的 Minecraft")
				: scan.portConflict
					? t("migration.notify.warning", null, "预检完成：可以导入，但启动副本前需要调整端口")
					: t("migration.notify.ready", null, "只读预检完成，可以导入"),
			Boolean(scan.running),
		);
	} catch (error) {
		const target = $("#migration-scan-result");
		if (target) {
			target.className = "migration-scan-panel blocked";
			target.innerHTML = `
				<div class="migration-scan-head">
					<span class="migration-scan-status-icon"><i data-lucide="circle-x"></i></span>
					<div><span class="tag danger">预检失败</span><strong>无法读取所选目录</strong><p>${escapeHtml(error.message || "预检失败")}</p></div>
				</div>
			`;
			renderIcons();
		}
		notify(error.message || "预检失败", true);
	} finally {
		migrationState.scanning = false;
		if (button) button.disabled = false;
	}
}

async function importMigrationSource() {
	const scan = migrationState.scan;
	if (!scan || !scan.canImport || migrationState.importing) return;
	migrationState.importing = true;
	setMigrationImportBusy(true, "正在复制服务器文件...");
	startMigrationImportProgress("正在复制服务器文件并写入新实例");
	let result;
	try {
		result = await post("/api/v1/instances/migrate/import", {
			migrationId: scan.migrationId,
		});
	} catch (error) {
		migrationState.importing = false;
		setMigrationImportBusy(false);
		notify(error.message || "导入失败", true);
		return;
	}
	migrationState.importing = false;
	setMigrationImportBusy(false);
	notify(result?.message || "平行服务器已导入");
	closeDialog($("#instance-migrate-dialog"));
	migrationState = { scan: null, scanning: false, importing: false, timer: 0 };
	try {
		await loadInstances(true);
		const newInstanceId = String(result?.instance?.id || "");
		if (newInstanceId && instanceById(newInstanceId)) {
			setActiveView("instances");
			await switchToInstance(newInstanceId);
		}
	} catch (error) {
		notify(`实例已导入，但刷新实例列表失败：${error.message}`, true);
	}
}

function openDirectoryPicker(initialPath = "") {
	const dialog = $("#directory-picker-dialog");
	if (!dialog) return;
	const pathInput = $("#directory-picker-path");
	if (pathInput) pathInput.value = initialPath || "";
	directoryPickerState = { loading: false, requestId: 0, data: null };
	dialog.showModal();
	renderIcons();
	loadDirectoryBrowser(initialPath);
	setTimeout(() => pathInput?.focus(), 40);
}

async function loadDirectoryBrowser(path = "") {
	const list = $("#directory-picker-list");
	const selectButton = $("#directory-picker-select");
	if (!list || !selectButton) return;
	const requestId = ++directoryPickerState.requestId;
	directoryPickerState.loading = true;
	selectButton.disabled = true;
	list.innerHTML = '<div class="empty"><i data-lucide="loader-circle"></i>正在读取目录</div>';
	renderIcons();
	try {
		const suffix = path ? `?path=${encodeURIComponent(path)}` : "";
		const data = await api(`/api/v1/control/fs/directories${suffix}`);
		if (requestId !== directoryPickerState.requestId) return;
		directoryPickerState.data = data;
		renderDirectoryBrowser(data);
	} catch (error) {
		if (requestId !== directoryPickerState.requestId) return;
		list.innerHTML = `<div class="empty error">${escapeHtml(error.message || "读取目录失败")}</div>`;
		notify(error.message || "读取目录失败", true);
	} finally {
		if (requestId === directoryPickerState.requestId) {
			directoryPickerState.loading = false;
		}
	}
}

function renderDirectoryBrowser(data) {
	const pathInput = $("#directory-picker-path");
	const list = $("#directory-picker-list");
	const shortcuts = $("#directory-picker-shortcuts");
	const upButton = $("#directory-picker-up");
	const selectButton = $("#directory-picker-select");
	if (!pathInput || !list || !shortcuts || !upButton || !selectButton) return;
	pathInput.value = data.path || "";
	const currentName = $("#directory-picker-current-name");
	const currentPath = $("#directory-picker-current-path");
	if (currentName) currentName.textContent = data.name || "-";
	if (currentPath) currentPath.textContent = data.path || "-";
	upButton.disabled = !data.parent;
	selectButton.disabled = !data.path;
	const shortcutItems = Array.isArray(data.shortcuts) ? data.shortcuts : [];
	shortcuts.innerHTML = shortcutItems.map((item) => `
		<button class="directory-shortcut" type="button" data-directory-enter="${escapeHtml(item.path)}" title="${escapeHtml(item.path)}">
			<i data-lucide="${item.key === "home" ? "house" : item.key === "root" ? "hard-drive" : "folder-clock"}"></i>
			<span>${escapeHtml(t(`directory.shortcut.${item.key}`, null, item.label || item.path))}</span>
		</button>
	`).join("");
	const entries = Array.isArray(data.entries) ? data.entries : [];
	if (!entries.length) {
		list.innerHTML = '<div class="empty">该目录下没有可选择的子目录，可以直接选择当前目录。</div>';
	} else {
		list.innerHTML = entries.map((entry) => {
			const tags = [];
			if (entry.mcdrRoot) tags.push('<span class="tag success">MCDR 根目录</span>');
			else if (entry.serverCandidate) tags.push('<span class="tag success">服务器目录</span>');
			if (entry.hasWorld) tags.push('<span class="tag">世界</span>');
			if (entry.hasMods) tags.push('<span class="tag">Mod</span>');
			if (entry.hasPrimeBackup) tags.push('<span class="tag">PB</span>');
			return `
				<div class="directory-entry-row ${entry.serverCandidate ? "candidate" : ""}">
					<button class="directory-entry-main" type="button" data-directory-enter="${escapeHtml(entry.path)}">
						<span class="directory-entry-icon"><i data-lucide="${entry.serverCandidate ? "server" : "folder"}"></i></span>
						<span class="directory-entry-copy">
							<strong>${escapeHtml(entry.name)}</strong>
							<small>${entry.mcdrRoot ? "包含 server/server.properties" : entry.serverCandidate ? "包含 server.properties" : "文件夹"}</small>
						</span>
						<span class="directory-entry-tags">${tags.join("")}</span>
						<i data-lucide="chevron-right"></i>
					</button>
					<button class="button secondary compact directory-entry-pick" type="button" data-directory-pick="${escapeHtml(entry.path)}">选择</button>
				</div>
			`;
		}).join("") + (data.truncated ? '<div class="directory-picker-truncated">目录内容较多，仅显示前 500 个子目录。可手动输入更具体的路径。</div>' : "");
	}
	renderIcons();
}

function chooseServerDirectory(path) {
	const input = $("#migration-source-directory");
	if (!input || !path) return;
	input.value = path;
	invalidateMigrationScan();
	closeDialog($("#directory-picker-dialog"));
	notify(t("directory.selected", null, "已选择服务器目录，请点击“只读预检”检查目录状态"));
	setTimeout(() => $("#migration-scan")?.focus(), 80);
}

function releaseChannel(version = appVersion) {
	const value = String(version || "").toLowerCase();
	if (value.includes("alpha")) return "alpha";
	if (value.includes("beta") || value.includes("β")) return "beta";
	return "stable";
}

function releaseChannelLabel(version = appVersion) {
	const channel = releaseChannel(version);
	if (channel === "alpha") return t("channel.alpha", null, "早期测试版");
	if (channel === "beta") return t("channel.beta", null, "公开测试版");
	return t("channel.stable", null, "稳定版");
}

function applyVersionPresentation() {
	const channel = releaseChannel();
	const versionText = `v${appVersion}`;
	const badge = $("#app-version-badge");
	if (badge) {
		badge.className = `brand-version ${channel}`;
	}
	const badgeText = $("#app-version-text");
	if (badgeText) badgeText.textContent = versionText;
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
			? `${versionText} 为早期测试版本，功能、接口与数据格式仍可能调整，请先备份世界和配置。`
			: `${versionText} 为公开测试版本，仍可能包含兼容性调整，请先备份世界和配置。`;
	}
}

function reloadPageForFreshContent(reason, force = false, cacheBust = false) {
	if (pageReloading) return true;
	let lastReload = 0;
	if (!force) {
		try {
			lastReload = Number(sessionStorage.getItem(pageReloadStorageKey) || 0);
		} catch {
			// Storage may be unavailable in hardened browsers.
		}
		if (Date.now() - lastReload < 10000) {
			return false;
		}
	}
	try {
		sessionStorage.setItem(pageReloadStorageKey, String(Date.now()));
		sessionStorage.setItem("primebackup.page-reload-reason", reason);
	} catch {
		// Continue with reload even when session storage is unavailable.
	}
	pageReloading = true;
	if (cacheBust) {
		const url = new URL(location.href);
		const token = String(reason || "refresh")
			.replace(/[^a-zA-Z0-9_-]+/g, "-")
			.replace(/^-+|-+$/g, "")
			.slice(0, 36);
		url.searchParams.set("_pb", `${token || "refresh"}-${Date.now()}`);
		location.replace(url.toString());
	} else {
		location.reload();
	}
	return true;
}

function appearancePreferences() {
	if (appearanceCore) return appearanceCore.readPreferences(window);
	let mode = "system";
	let reduceMotion = false;
	try {
		const value = localStorage.getItem(themeStorageKey);
		if (["system", "light", "dark", "holiday"].includes(value)) mode = value;
		reduceMotion = localStorage.getItem(motionStorageKey) === "true";
	} catch {
		// Storage can be unavailable in hardened browsers.
	}
	return {
		mode,
		holidayScheme: null,
		holidayDismissed: "",
		reduceMotion,
		prefersDark: window.matchMedia?.("(prefers-color-scheme: dark)")?.matches || false,
	};
}

function savedThemeMode() {
	return appearancePreferences().mode;
}

function resolveThemeAppearance(mode) {
	const preferences = appearancePreferences();
	const normalized = appearanceCore?.normalizeMode(mode) || (
		["system", "light", "dark", "holiday"].includes(mode) ? mode : "system"
	);
	if (appearanceCore) {
		return appearanceCore.resolveAppearance({
			mode: normalized,
			holidayScheme: preferences.holidayScheme,
			holidayDismissed: preferences.holidayDismissed,
			prefersDark: preferences.prefersDark,
		});
	}
	const resolved = normalized === "dark"
		|| (normalized !== "light" && preferences.prefersDark)
		? "dark"
		: "light";
	const holiday = normalized === "holiday";
	return {
		mode: normalized,
		theme: resolved,
		holiday,
		holidaySource: holiday ? "manual" : "off",
		seasonal: holiday,
		date: new Date(),
	};
}

function updateHolidayThemeStatus(appearance) {
	const card = $("#holiday-theme-status");
	const statusText = $("#holiday-theme-status-text");
	if (!card || !statusText) return;
	card.dataset.active = appearance.holiday ? "true" : "false";
	card.dataset.source = appearance.holidaySource;
	let message;
	if (appearance.holidaySource === "manual") {
		message = appearance.theme === "dark"
			? t("theme.status.manualDark", null, "已手动开启；当前使用深色节日外观。")
			: t("theme.status.manualLight", null, "已手动开启；当前使用浅色节日外观。");
	} else if (appearance.seasonal) {
		const lastDay = appearance.date?.getMonth?.() === 0 && appearance.date?.getDate?.() === 1;
		message = lastDay
			? t("theme.status.seasonalLastDay", null, "圣诞季自动开启中；将在明日自动关闭。")
			: t("theme.status.seasonal", null, "圣诞季自动开启中；将在 1 月 2 日自动关闭。");
	} else {
		message = t("theme.status.scheduled", null, "将在每年 12 月 18 日自动开启，持续 15 天。");
	}
	statusText.textContent = message;
}

function applyTheme(mode) {
	const appearance = resolveThemeAppearance(mode);
	if (appearanceCore) {
		appearanceCore.applyDocument(document.documentElement, appearance);
	} else {
		document.documentElement.dataset.theme = appearance.theme;
		document.documentElement.dataset.holiday = appearance.holiday ? "true" : "false";
		document.documentElement.dataset.holidaySource = appearance.holidaySource;
	}
	const select = $("#theme-mode-select");
	if (select) {
		select.value = appearance.holiday ? "holiday" : appearance.mode;
		const holidayOption = select.querySelector('option[value="holiday"]');
		if (holidayOption) {
			holidayOption.textContent = appearance.holidaySource === "seasonal"
				? t("theme.holidayAutoOption", null, "圣诞节日（自动）")
				: t("theme.holidayManualOption", null, "圣诞节日（手动）");
		}
	}
	updateHolidayThemeStatus(appearance);
	const toggle = $("#theme-toggle");
	if (toggle) {
		toggle.innerHTML = `<i data-lucide="${appearance.theme === "dark" ? "sun" : "moon"}"></i>`;
		toggle.title = appearance.theme === "dark" ? "切换到浅色外观" : "切换到深色外观";
		toggle.setAttribute("aria-label", toggle.title);
	}
	renderIcons();
	scheduleModuleContrastRefresh(40, true);
}

function setTheme(mode) {
	const normalized = appearanceCore?.normalizeMode(mode) || (
		["system", "light", "dark", "holiday"].includes(mode) ? mode : "system"
	);
	if (appearanceCore) {
		if (normalized === "holiday") {
			const current = resolveThemeAppearance(savedThemeMode());
			if (!appearancePreferences().holidayScheme) {
				appearanceCore.writeHolidayScheme(window, current.theme === "dark" ? "dark" : "light");
			}
			appearanceCore.writeHolidayDismissed(window, "");
			appearanceCore.writeMode(window, "holiday");
		} else {
			appearanceCore.writeMode(window, normalized);
			appearanceCore.writeHolidayScheme(window, null);
			if (appearanceCore.isHolidaySeason(new Date())) {
				appearanceCore.writeHolidayDismissed(window, appearanceCore.seasonKey(new Date()));
			}
		}
	} else {
		try {
			if (normalized === "system") {
				localStorage.removeItem(themeStorageKey);
			} else {
				localStorage.setItem(themeStorageKey, normalized);
			}
		} catch {
			// Theme still applies for this page session.
		}
	}
	applyTheme(normalized);
}

function toggleLightDarkTheme() {
	const resolved = document.documentElement.dataset.theme === "dark" ? "dark" : "light";
	if (document.documentElement.dataset.holiday === "true" && appearanceCore) {
		appearanceCore.writeHolidayScheme(window, resolved === "dark" ? "light" : "dark");
		applyTheme(savedThemeMode());
		return;
	}
	setTheme(resolved === "dark" ? "light" : "dark");
}

function clampNumber(value, fallback, min, max) {
	const parsed = Number(value);
	if (!Number.isFinite(parsed)) return fallback;
	return Math.max(min, Math.min(max, parsed));
}

function storedNumber(key, fallback, min, max) {
	try {
		const raw = localStorage.getItem(key);
		if (raw === null || raw === "") return fallback;
		return clampNumber(raw, fallback, min, max);
	} catch {
		return fallback;
	}
}

function loadAppearanceVisualState() {
	let animationLevel = "full";
	let backgroundImage = "";
	let cardStyle = "crystal-glass";
	try {
		const storedLevel = localStorage.getItem(animationStorageKey);
		animationLevel = ["full", "subtle", "off"].includes(storedLevel)
			? storedLevel
			: (localStorage.getItem(motionStorageKey) === "true" ? "off" : "full");
		backgroundImage = localStorage.getItem(backgroundImageStorageKey) || "";
		const storedCardStyle = localStorage.getItem(cardStyleStorageKey);
		if (["crystal-glass", "mist-glass", "classic"].includes(storedCardStyle)) {
			cardStyle = storedCardStyle;
		} else if (typeof storedCardStyle === "string" && storedCardStyle.endsWith("-glass")) {
			cardStyle = /^s/i.test(storedCardStyle) ? "mist-glass" : "crystal-glass";
		}
	} catch {
		animationLevel = appearancePreferences().reduceMotion ? "off" : "full";
	}
	appearanceVisualState.cardStyle = cardStyle;
	appearanceVisualState.animationLevel = animationLevel;
	appearanceVisualState.backgroundImage = backgroundImage;
	appearanceVisualState.backgroundBlur = storedNumber(backgroundBlurStorageKey, 8, 0, 40);
	appearanceVisualState.backgroundDim = storedNumber(backgroundDimStorageKey, 35, 0, 80);
	appearanceVisualState.glassBlur = storedNumber(glassBlurStorageKey, 18, 0, 40);
}

function applyAppearanceVisuals() {
	const root = document.documentElement;
	const visual = appearanceVisualState;
	if (visual.backgroundImage) {
		root.classList.add("has-app-background");
		root.style.setProperty("--app-background-image", `url("${visual.backgroundImage}")`);
	} else {
		root.classList.remove("has-app-background");
		root.style.removeProperty("--app-background-image");
	}
	root.style.setProperty("--app-background-blur", `${visual.backgroundBlur}px`);
	root.style.setProperty("--app-background-dim", String(visual.backgroundDim / 100));
	root.style.setProperty("--glass-blur", `${visual.glassBlur}px`);
	root.dataset.cardStyle = visual.cardStyle;
	root.classList.toggle("reduce-motion", visual.animationLevel === "off");
	root.classList.toggle("subtle-motion", visual.animationLevel === "subtle");
	root.dataset.motion = visual.animationLevel;

	const animationSelect = $("#appearance-animation-level");
	if (animationSelect) animationSelect.value = visual.animationLevel;
	const cardStyleSelect = $("#appearance-card-style");
	if (cardStyleSelect) cardStyleSelect.value = visual.cardStyle;
	for (const [selector, value] of [
		["#appearance-bg-blur", visual.backgroundBlur],
		["#appearance-bg-dim", visual.backgroundDim],
		["#appearance-glass-blur", visual.glassBlur],
	]) {
		const input = $(selector);
		if (input && document.activeElement !== input) input.value = String(value);
	}
	const blurOutput = $("#appearance-bg-blur-value");
	if (blurOutput) blurOutput.textContent = `${visual.backgroundBlur}px`;
	const dimOutput = $("#appearance-bg-dim-value");
	if (dimOutput) dimOutput.textContent = `${visual.backgroundDim}%`;
	const glassOutput = $("#appearance-glass-blur-value");
	if (glassOutput) glassOutput.textContent = `${visual.glassBlur}px`;
	const preview = $("#appearance-bg-preview");
	if (preview) {
		preview.classList.toggle("has-image", Boolean(visual.backgroundImage));
		preview.style.backgroundImage = visual.backgroundImage
			? `url("${visual.backgroundImage}")`
			: "";
		preview.textContent = visual.backgroundImage ? "" : "未设置背景图";
	}
	const clearButton = $("#appearance-bg-clear");
	if (clearButton) clearButton.disabled = !visual.backgroundImage;
	if (visual.animationLevel === "off") {
		resetGlassPointer(glassPointerElement);
		glassPointerElement = null;
	}
	scheduleModuleContrastRefresh(0, true);
}

function linearizeColor(value) {
	const channel = Math.max(0, Math.min(1, value));
	return channel <= 0.04045
		? channel / 12.92
		: Math.pow((channel + 0.055) / 1.055, 2.4);
}

function relativeLuminance(red, green, blue) {
	return 0.2126 * linearizeColor(red)
		+ 0.7152 * linearizeColor(green)
		+ 0.0722 * linearizeColor(blue);
}

function ensureModuleContrastImage() {
	const source = appearanceVisualState.backgroundImage;
	if (!source) {
		moduleContrastImage.src = "";
		moduleContrastImage.pixels = null;
		moduleContrastImage.loading = false;
		return false;
	}
	if (moduleContrastImage.src === source && moduleContrastImage.pixels) return true;
	if (moduleContrastImage.src === source && moduleContrastImage.loading) return false;
	moduleContrastImage.src = source;
	moduleContrastImage.pixels = null;
	moduleContrastImage.loading = true;
	const image = new Image();
	image.onload = () => {
		try {
			const width = 160;
			const height = 90;
			const canvas = document.createElement("canvas");
			canvas.width = width;
			canvas.height = height;
			const context = canvas.getContext("2d", { willReadFrequently: true });
			if (!context) throw new Error("canvas unavailable");
			context.drawImage(image, 0, 0, width, height);
			const pixels = context.getImageData(0, 0, width, height).data;
			if (moduleContrastImage.src !== source) return;
			moduleContrastImage.width = image.naturalWidth || width;
			moduleContrastImage.height = image.naturalHeight || height;
			moduleContrastImage.canvasWidth = width;
			moduleContrastImage.canvasHeight = height;
			moduleContrastImage.pixels = pixels;
			moduleContrastImage.loading = false;
			scheduleModuleContrastRefresh(0, true);
		} catch {
			moduleContrastImage.pixels = null;
			moduleContrastImage.loading = false;
		}
	};
	image.onerror = () => {
		if (moduleContrastImage.src === source) {
			moduleContrastImage.pixels = null;
			moduleContrastImage.loading = false;
		}
	};
	image.src = source;
	return false;
}

function sampleBackgroundLuminance(rect) {
	const image = moduleContrastImage;
	if (!image.pixels || !image.width || !image.height) return null;
	const viewportWidth = window.innerWidth;
	const viewportHeight = window.innerHeight;
	const boxWidth = viewportWidth + 76;
	const boxHeight = viewportHeight + 76;
	const cover = Math.max(boxWidth / image.width, boxHeight / image.height) * 1.05;
	const displayWidth = image.width * cover;
	const displayHeight = image.height * cover;
	const offsetX = viewportWidth / 2 - displayWidth / 2;
	const offsetY = viewportHeight / 2 - displayHeight / 2;
	const columns = 6;
	const rows = 4;
	const canvasWidth = image.canvasWidth;
	const canvasHeight = image.canvasHeight;
	const pixels = image.pixels;
	let total = 0;
	let count = 0;
	for (let row = 0; row < rows; row++) {
		for (let column = 0; column < columns; column++) {
			const cssX = rect.left + ((column + 0.5) / columns) * rect.width;
			const cssY = rect.top + ((row + 0.5) / rows) * rect.height;
			const u = (cssX - offsetX) / displayWidth;
			const v = (cssY - offsetY) / displayHeight;
			if (u < 0 || u > 1 || v < 0 || v > 1) continue;
			const pixelX = Math.min(canvasWidth - 1, Math.max(0, Math.floor(u * canvasWidth)));
			const pixelY = Math.min(canvasHeight - 1, Math.max(0, Math.floor(v * canvasHeight)));
			const index = (pixelY * canvasWidth + pixelX) * 4;
			total += relativeLuminance(
				pixels[index] / 255,
				pixels[index + 1] / 255,
				pixels[index + 2] / 255,
			);
			count++;
		}
	}
	return count ? total / count : null;
}

function resolveModuleContrast(rect) {
	const darkTheme = document.documentElement.dataset.theme === "dark";
	const cardStyle = appearanceVisualState.cardStyle;
	if (cardStyle === "classic") return darkTheme ? "dark" : "light";
	const themeLuminance = darkTheme ? 0.016 : 0.92;
	let backgroundLuminance = themeLuminance;
	if (appearanceVisualState.backgroundImage && ensureModuleContrastImage()) {
		const imageLuminance = sampleBackgroundLuminance(rect);
		if (imageLuminance !== null) {
			const dim = Math.max(0, Math.min(0.8, appearanceVisualState.backgroundDim / 100));
			backgroundLuminance = imageLuminance * (1 - dim) + themeLuminance * dim;
		}
	}
	let overlayLuminance;
	let overlayAlpha;
	if (cardStyle === "mist-glass") {
		overlayLuminance = darkTheme ? 0.045 : 0.96;
		overlayAlpha = darkTheme ? 0.50 : 0.70;
	} else {
		overlayLuminance = darkTheme ? 0.025 : 0.97;
		overlayAlpha = 0.28;
	}
	const effective = backgroundLuminance * (1 - overlayAlpha) + overlayLuminance * overlayAlpha;
	return effective < 0.22 ? "dark" : "light";
}

function applyModuleContrast(element, contrast) {
	const cardStyle = appearanceVisualState.cardStyle;
	const marker = `${cardStyle}:${contrast}`;
	if (element.dataset.contrastMarker === marker) return;
	element.dataset.contrast = contrast;
	element.dataset.contrastMarker = marker;
	const variables = contrast === "light"
		? {
			"--ink": "#141d26",
			"--muted": "#3d4a56",
			"--border": "rgba(23, 32, 42, .16)",
			"--surface": cardStyle === "classic" ? "#ffffff" : "rgba(255, 255, 255, .82)",
			"--surface-muted": cardStyle === "classic" ? "#eef1f4" : "rgba(238, 242, 246, .72)",
			"--surface-raised": cardStyle === "classic" ? "#ffffff" : "rgba(255, 255, 255, .90)",
		}
		: {
			"--ink": "#f7f9fc",
			"--muted": "rgba(242, 247, 252, .86)",
			"--border": "rgba(255, 255, 255, .16)",
			"--surface": cardStyle === "classic" ? "#252526" : "rgba(28, 31, 35, .72)",
			"--surface-muted": cardStyle === "classic" ? "#2a2d2e" : "rgba(42, 46, 51, .58)",
			"--surface-raised": cardStyle === "classic" ? "#303134" : "rgba(45, 49, 54, .74)",
		};
	for (const [name, value] of Object.entries(variables)) {
		element.style.setProperty(name, value);
	}
	element.style.colorScheme = contrast;
}

function refreshModuleContrast() {
	moduleContrastFrame = 0;
	const elements = document.querySelectorAll(moduleContrastSelector);
	if (!elements.length) return;
	const viewportHeight = window.innerHeight;
	if (appearanceVisualState.backgroundImage) ensureModuleContrastImage();
	for (const element of elements) {
		const style = window.getComputedStyle(element);
		if (style.display === "none" || style.visibility === "hidden") continue;
		const rect = element.getBoundingClientRect();
		if (rect.width < 8 || rect.height < 8) continue;
		if (rect.bottom < -80 || rect.top > viewportHeight + 80) continue;
		applyModuleContrast(element, resolveModuleContrast(rect));
	}
}

function scheduleModuleContrastRefresh(delay = 60, force = false) {
	if (force) {
		clearTimeout(moduleContrastTimer);
		moduleContrastTimer = 0;
	} else if (moduleContrastTimer) {
		return;
	} else {
		moduleContrastTimer = window.setTimeout(() => {
			moduleContrastTimer = 0;
			scheduleModuleContrastFrame();
		}, Math.max(16, delay));
		return;
	}
	scheduleModuleContrastFrame();
}

function scheduleModuleContrastFrame() {
	if (moduleContrastFrame) return;
	moduleContrastFrame = requestAnimationFrame(refreshModuleContrast);
}

window.addEventListener("resize", () => scheduleModuleContrastRefresh(80, true), { passive: true });
window.addEventListener("scroll", () => scheduleModuleContrastRefresh(90), { passive: true });

function resetGlassPointer(element = glassPointerElement) {
	if (!element) return;
	element.style.setProperty("--glass-pointer-x", "18%");
	element.style.setProperty("--glass-pointer-y", "0%");
}

function flushGlassPointer() {
	glassPointerFrame = 0;
	const element = glassPointerElement;
	if (!element || !element.isConnected) return;
	const rect = element.getBoundingClientRect();
	if (rect.width <= 0 || rect.height <= 0) return;
	const x = Math.max(0, Math.min(100, ((glassPointerClientX - rect.left) / rect.width) * 100));
	const y = Math.max(0, Math.min(100, ((glassPointerClientY - rect.top) / rect.height) * 100));
	element.style.setProperty("--glass-pointer-x", `${x.toFixed(1)}%`);
	element.style.setProperty("--glass-pointer-y", `${y.toFixed(1)}%`);
}

function initGlassPointerTracking() {
	document.addEventListener("pointermove", (event) => {
		if (event.pointerType === "touch") return;
		if (document.documentElement.classList.contains("reduce-motion")) return;
		const target = event.target instanceof Element ? event.target.closest(glassPointerSelector) : null;
		if (glassPointerElement && glassPointerElement !== target) {
			resetGlassPointer(glassPointerElement);
		}
		if (!target) {
			glassPointerElement = null;
			return;
		}
		glassPointerElement = target;
		glassPointerClientX = event.clientX;
		glassPointerClientY = event.clientY;
		if (!glassPointerFrame) glassPointerFrame = requestAnimationFrame(flushGlassPointer);
	}, { passive: true });
	document.addEventListener("pointerout", (event) => {
		if (!glassPointerElement) return;
		const related = event.relatedTarget;
		if (related instanceof Node && glassPointerElement.contains(related)) return;
		resetGlassPointer(glassPointerElement);
		glassPointerElement = null;
	}, true);
	window.addEventListener("blur", () => {
		resetGlassPointer(glassPointerElement);
		glassPointerElement = null;
	});
}

function persistAppearanceVisuals() {
	try {
		localStorage.setItem(animationStorageKey, appearanceVisualState.animationLevel);
		localStorage.setItem(motionStorageKey, String(appearanceVisualState.animationLevel === "off"));
		localStorage.setItem(backgroundImageStorageKey, appearanceVisualState.backgroundImage);
		localStorage.setItem(backgroundBlurStorageKey, String(appearanceVisualState.backgroundBlur));
		localStorage.setItem(backgroundDimStorageKey, String(appearanceVisualState.backgroundDim));
		localStorage.setItem(glassBlurStorageKey, String(appearanceVisualState.glassBlur));
		localStorage.setItem(cardStyleStorageKey, appearanceVisualState.cardStyle);
		return true;
	} catch (error) {
		notify("浏览器本地存储空间不足，背景图或外观设置未能保存", true);
		return false;
	}
}

function setAnimationLevel(level) {
	if (!["full", "subtle", "off"].includes(level)) return;
	appearanceVisualState.animationLevel = level;
	persistAppearanceVisuals();
	applyAppearanceVisuals();
}

function readImageAsDataUrl(file) {
	return new Promise((resolve, reject) => {
		const reader = new FileReader();
		reader.onload = () => resolve(String(reader.result || ""));
		reader.onerror = () => reject(new Error("读取背景图片失败"));
		reader.readAsDataURL(file);
	});
}

function loadImageElement(source) {
	return new Promise((resolve, reject) => {
		const image = new Image();
		image.onload = () => resolve(image);
		image.onerror = () => reject(new Error("无法解析背景图片"));
		image.src = source;
	});
}

async function compressBackgroundImage(file) {
	if (!file.type.startsWith("image/")) throw new Error("请选择图片文件");
	if (file.size > 12 * 1024 * 1024) throw new Error("背景图片不能超过 12 MiB");
	const original = await readImageAsDataUrl(file);
	const image = await loadImageElement(original);
	for (const [maxWidth, maxHeight, quality] of [
		[1920, 1200, 0.84],
		[1600, 1000, 0.78],
		[1280, 800, 0.72],
	]) {
		const scale = Math.min(1, maxWidth / image.naturalWidth, maxHeight / image.naturalHeight);
		const width = Math.max(1, Math.round(image.naturalWidth * scale));
		const height = Math.max(1, Math.round(image.naturalHeight * scale));
		const canvas = document.createElement("canvas");
		canvas.width = width;
		canvas.height = height;
		const context = canvas.getContext("2d");
		if (!context) throw new Error("浏览器不支持处理背景图片");
		context.drawImage(image, 0, 0, width, height);
		const dataUrl = canvas.toDataURL("image/jpeg", quality);
		if (dataUrl.length < 3_600_000) return dataUrl;
	}
	throw new Error("背景图片压缩后仍然过大，请选择更小的图片");
}

function initAppearancePreferences() {
	const preferences = appearancePreferences();
	loadAppearanceVisualState();
	applyAppearanceVisuals();
	applyTheme(savedThemeMode());
	const media = window.matchMedia("(prefers-color-scheme: dark)");
	media.addEventListener?.("change", () => {
		const current = appearancePreferences();
		if (current.mode === "system" || (current.mode === "holiday" && !current.holidayScheme)) {
			applyTheme(current.mode);
		}
	});
	window.addEventListener("storage", (event) => {
		if ([
			motionStorageKey,
			animationStorageKey,
			backgroundImageStorageKey,
			backgroundBlurStorageKey,
			backgroundDimStorageKey,
			glassBlurStorageKey,
			cardStyleStorageKey,
		].includes(event.key)) {
			loadAppearanceVisualState();
			applyAppearanceVisuals();
		}
		if (event.key === themeStorageKey || event.key === holidaySchemeStorageKey || event.key === holidayDismissedStorageKey) {
			applyTheme(savedThemeMode());
		}
	});
	scheduleThemeCalendarRefresh();
}

let themeCalendarTimer = 0;

function scheduleThemeCalendarRefresh() {
	window.clearTimeout(themeCalendarTimer);
	if (!appearanceCore) return;
	const now = new Date();
	const next = appearanceCore.nextHolidayTransition(now);
	const delay = Math.min(
		Math.max(next.getTime() - now.getTime() + 500, 1000),
		2147483647,
	);
	themeCalendarTimer = window.setTimeout(() => {
		applyTheme(savedThemeMode());
		scheduleThemeCalendarRefresh();
	}, delay);
}

async function loadLocalizationSettings(force = false) {
	const select = $("#ui-locale-select");
	if (!select) return;
	const requestId = ++localizationSettingsRequestId;
	try {
		const suffix = force ? `?refresh=1&_=${Date.now()}` : "";
		const bundle = await api(`/api/v1/localization${suffix}`);
		if (requestId !== localizationSettingsRequestId) return;
		const loadedLocale = select.dataset.loadedLocale || "";
		const pendingUserSelection = loadedLocale && select.value && select.value !== loadedLocale
			? select.value
			: "";
		const available = Array.isArray(bundle.available) ? bundle.available : [];
		const selected = bundle.requestedLocale || bundle.locale || "zh_cn";
		select.innerHTML = available.map((item) => {
			const source = item.builtin ? "" : t("localization.externalTag", null, " · 外置");
			return `<option value="${escapeHtml(item.locale)}">${escapeHtml(item.name || item.locale)}（${escapeHtml(item.locale)}${source}）</option>`;
		}).join("");
		if (selected && ![...select.options].some((option) => option.value === selected)) {
			select.insertAdjacentHTML(
				"beforeend",
				`<option value="${escapeHtml(selected)}">${escapeHtml(selected)}</option>`,
			);
		}
		if (pendingUserSelection && [...select.options].some((option) => option.value === pendingUserSelection)) {
			select.value = pendingUserSelection;
		} else {
			select.value = selected;
		}
		select.dataset.loadedLocale = select.value;
		const current = available.find((item) => item.locale === bundle.locale);
		const warnings = Array.isArray(bundle.warnings) ? bundle.warnings : [];
		const lines = [
			t(
				"localization.current",
				{
					name: escapeHtml(current?.name || bundle.name || bundle.locale || "zh_cn"),
					schema: escapeHtml(bundle.schemaVersion || 1),
					packVersion: escapeHtml(bundle.packVersion || "1"),
				},
				`当前语言包：<strong>{name}</strong>（schema v{schema} · 包版本 {packVersion}）`,
			),
			t(
				"localization.externalDir",
				{ path: "config/primebackup/locales" },
				"外置语言包目录：<code>{path}</code>",
			),
		];
		if (bundle.missingLocale) {
			lines.push(t("localization.fallback", null, "配置的语言包不存在，已回退到简体中文。"));
		}
		if (warnings.length) {
			lines.push(`<span class="warning-text">${t(
				"localization.warning",
				{ warnings: warnings.map((item) => escapeHtml(item)).join("；") },
				"语言包警告：{warnings}",
			)}</span>`);
		}
		const status = $("#localization-status");
		if (status) status.innerHTML = lines.join("<br>");
		renderIcons();
	} catch (error) {
		if (requestId !== localizationSettingsRequestId) return;
		const status = $("#localization-status");
		if (status) status.textContent = `读取语言包失败：${error.message}`;
	}
}

function errorDescriptor(value, code = "", params = null) {
	let text = "";
	let errorCode = String(code || "").trim();
	let errorParams = params && typeof params === "object" ? params : null;
	if (value && typeof value === "object") {
		text = String(value.message ?? value.error ?? "");
		errorCode = String(value.code || value.errorCode || errorCode || "").trim();
		errorParams = value.params || value.errorParams || errorParams;
	} else {
		text = String(value ?? "");
	}
	const suffix = text.match(/\[(E_[A-Z0-9_]+)\]\s*$/);
	if (suffix) {
		if (!errorCode) errorCode = suffix[1];
		text = text.slice(0, suffix.index).trim();
	}
	return {
		text,
		code: errorCode,
		params: errorParams && typeof errorParams === "object" ? errorParams : null,
	};
}

function friendlyErrorText(errorOrMessage, code = "", params = null) {
	const info = errorDescriptor(errorOrMessage, code, params);
	if (/connection refused|getsockopt|econnrefused/i.test(info.text) && !info.code) {
		info.code = "E_AGENT_OFFLINE";
	}
	if (info.code) {
		const key = `error.${info.code}`;
		if (i18n?.has?.(key)) {
			const candidate = t(key, info.params || {}, "");
			const placeholders = [...String(candidate).matchAll(/\{([A-Za-z0-9_]+)\}/g)]
				.map((match) => match[1]);
			const complete = placeholders.length === 0
				|| placeholders.every((name) => (
					info.params
					&& Object.prototype.hasOwnProperty.call(info.params, name)
				));
			if (candidate && complete) {
				return `${candidate} [${info.code}]`;
			}
		}
	}
	if (/connection refused|getsockopt|econnrefused/i.test(info.text)) {
		return `${t("error.E_AGENT_OFFLINE", null, "实例管理代理暂时未响应，正在自动重试")} [E_AGENT_OFFLINE]`;
	}
	const translated = translateText(info.text);
	if (info.code && !translated.includes(info.code)) {
		return `${translated} [${info.code}]`;
	}
	return translated;
}

function notify(message, error = false) {
	const notice = $("#notice");
	notice.textContent = error ? friendlyErrorText(message) : translateText(message);
	notice.classList.toggle("error", error);
	notice.classList.remove("hidden");
	clearTimeout(notify.timer);
	const duration = Math.min(15000, Math.max(6000, notice.textContent.length * 90));
	notify.timer = setTimeout(() => notice.classList.add("hidden"), duration);
}

function toastIconName(tone) {
	if (tone === "success") return "circle-check";
	if (tone === "warning") return "triangle-alert";
	if (tone === "error") return "circle-x";
	return "info";
}

function dismissToast(toast) {
	if (!toast?.isConnected || toast.classList.contains("toast-leaving")) return;
	toast.classList.add("toast-leaving");
	setTimeout(() => toast.remove(), 220);
}

function pushToast(title, message = "", tone = "info", options = {}) {
	const stack = $("#toast-stack");
	if (!stack || !title) return null;
	const maxVisible = options.maxVisible || 4;
	while (stack.children.length >= maxVisible) {
		stack.lastElementChild?.remove();
	}
	const toast = document.createElement("div");
	toast.className = `toast toast-${tone}`;
	toast.dataset.toastId = String(++toastSequence);
	toast.setAttribute("role", tone === "error" ? "alert" : "status");

	const iconWrap = document.createElement("span");
	iconWrap.className = "toast-icon";
	const icon = document.createElement("i");
	icon.dataset.lucide = toastIconName(tone);
	iconWrap.append(icon);

	const copy = document.createElement("div");
	copy.className = "toast-copy";
	const titleNode = document.createElement("strong");
	titleNode.textContent = translateText(String(title));
	copy.append(titleNode);
	if (message) {
		const messageNode = document.createElement("span");
		messageNode.textContent = translateText(String(message));
		copy.append(messageNode);
	}

	const close = document.createElement("button");
	close.type = "button";
	close.className = "toast-close";
	const closeLabel = t("toast.close", null, "关闭提醒");
	close.title = closeLabel;
	close.setAttribute("aria-label", closeLabel);
	const closeIcon = document.createElement("i");
	closeIcon.dataset.lucide = "x";
	close.append(closeIcon);
	close.addEventListener("click", () => dismissToast(toast));

	toast.append(iconWrap, copy, close);
	stack.prepend(toast);
	renderIcons();

	const duration = options.duration
		?? Math.min(9500, Math.max(4500, (String(title).length + String(message).length) * 85));
	toast._dismissTimer = setTimeout(() => dismissToast(toast), duration);
	toast.addEventListener("mouseenter", () => clearTimeout(toast._dismissTimer));
	toast.addEventListener("mouseleave", () => {
		toast._dismissTimer = setTimeout(() => dismissToast(toast), 1800);
	});
	return toast;
}

function pushLifecycleToast(name, title, detail, tone = "info") {
	return pushToast(`${name ? `${name} · ` : ""}${title}`, detail, tone);
}

function lifecycleStateOfItem(item) {
	return {
		name: item?.name || item?.id || "实例",
		deleted: Boolean(item?.deleted),
		mcdrOnline: Boolean(item?.mcdrOnline),
		mcRunning: Boolean(item?.minecraftOnline || item?.minecraftActive),
		mcStarting: Boolean(item?.minecraftStarting),
		error: String(item?.lastStartupError || "").trim(),
	};
}

function lifecycleStateOfStatus(statusData) {
	const current = statusData || status;
	return {
		name: current?.config?.instanceName || "当前实例",
		deleted: false,
		mcdrOnline: Boolean(current?.mcdrOnline ?? current?.process?.running),
		mcRunning: Boolean(current?.minecraftOnline ?? current?.serverOnline),
		mcStarting: Boolean(current?.minecraftStarting),
		error: String(current?.lastStartupError || current?.process?.lastError || "").trim(),
	};
}

function beginLifecycleAction(id, action) {
	if (!id || !action) return false;
	const isSingle = id === "__single__";
	const item = isSingle ? null : instanceById(id);
	if (!isSingle && !item) return false;
	if (!lifecycleSnapshots.has(id)) {
		if (isSingle) {
			lifecycleSnapshots.set(id, lifecycleStateOfStatus(status));
		} else {
			lifecycleSnapshots.set(id, lifecycleStateOfItem(item));
		}
	}
	const current = lifecycleSnapshots.get(id);
	if (action === "start" && current?.mcRunning) return false;
	if (action === "mc_start" && current?.mcRunning) return false;
	if (action === "stop" && !current?.mcRunning && !current?.mcdrOnline) return false;
	if (action === "mc_stop" && !current?.mcRunning) return false;
	const timeout = action.startsWith("stop") || action === "mc_stop" ? 22_000 : 16_000;
	pendingLifecycleActions.set(id, {
		action,
		startedAt: Date.now(),
		deadline: Date.now() + timeout,
		initialError: current?.error || "",
	});
	return true;
}

function clearLifecyclePending(id) {
	if (id) pendingLifecycleActions.delete(id);
}

function failPendingLifecycle(id, pending, detail) {
	const snapshot = lifecycleSnapshots.get(id);
	const actionLabel = pending?.action === "restart" || pending?.action === "restart_mc"
		? t("instance.toast.restartFailed", null, "重启失败")
		: pending?.action === "stop" || pending?.action === "mc_stop"
			? t("instance.toast.stopFailed", null, "停止失败")
			: t("instance.toast.startFailed", null, "启动失败");
	pushLifecycleToast(
		snapshot?.name || id,
		actionLabel,
		detail || t("instance.toast.waitTimeout", null, "等待服务响应超时，请查看消息中心和控制台日志。"),
		"error",
	);
	clearLifecyclePending(id);
}

function observeLifecycleState(id, next) {
	const previous = lifecycleSnapshots.get(id);
	lifecycleSnapshots.set(id, next);
	const pending = pendingLifecycleActions.get(id);
	const now = Date.now();
	if (!previous) {
		if (pending && next.deleted) {
			failPendingLifecycle(
				id,
				pending,
				t("instance.toast.filesMissing", null, "实例文件已不存在或不完整，操作已取消。"),
			);
		}
		return;
	}
	if (next.deleted && !previous.deleted) {
		pushLifecycleToast(
			next.name,
			t("instance.toast.deletedTitle", null, "实例已删除"),
			t(
				"instance.toast.deletedDetail",
				null,
				"检测到实例文件被手动删除或不完整，启动等操作已屏蔽，当前仅可删除实例登记。",
			),
			"warning",
		);
	}
	if (next.deleted) {
		if (pending) {
			failPendingLifecycle(
				id,
				pending,
				t("instance.toast.filesMissing", null, "实例文件已不存在或不完整，操作已取消。"),
			);
		}
		return;
	}
	const restarting = pending && (pending.action === "restart" || pending.action === "restart_mc");
	if (restarting) {
		const restarted = pending.action === "restart_mc"
			? next.mcRunning && !previous.mcRunning
			: next.mcRunning && next.mcdrOnline && !previous.mcRunning;
		if (restarted) {
			pushLifecycleToast(
				next.name,
				t("instance.toast.restartSuccess", null, "重启成功"),
				t("instance.toast.restartSuccessDetail", null, "MCDR 与 Minecraft 已重新启动。"),
				"success",
			);
			clearLifecyclePending(id);
			return;
		}
		if (next.error && next.error !== previous.error && next.error !== pending.initialError) {
			failPendingLifecycle(id, pending, friendlyErrorText(next.error));
			return;
		}
		const fastRecovered = now - pending.startedAt >= 6000
			&& next.mcRunning
			&& (pending.action === "restart_mc" || next.mcdrOnline)
			&& !next.error;
		if (fastRecovered) {
			pushLifecycleToast(
				next.name,
				t("instance.toast.restartSuccess", null, "重启成功"),
				t("instance.toast.restartRecoveredDetail", null, "服务已重新恢复运行。"),
				"success",
			);
			clearLifecyclePending(id);
			return;
		}
		if (now >= pending.deadline) {
			if (next.mcRunning && (pending.action === "restart_mc" || next.mcdrOnline)) {
				pushLifecycleToast(
					next.name,
					t("instance.toast.restartSuccess", null, "重启成功"),
					t("instance.toast.restartRecoveredDetail", null, "服务已重新恢复运行。"),
					"success",
				);
				clearLifecyclePending(id);
			} else {
				failPendingLifecycle(id, pending, next.error
					? friendlyErrorText(next.error)
					: t("instance.toast.waitRestartTimeout", null, "等待重启完成超时。"));
			}
		}
		return;
	}
	if (next.mcdrOnline && !previous.mcdrOnline) {
		pushLifecycleToast(
			next.name,
			t("instance.toast.mcdrStarted", null, "MCDR 启动成功"),
			t("instance.toast.mcdrStartedDetail", null, "MCDR 进程已上线。"),
			"success",
		);
	}
	if (!next.mcdrOnline && previous.mcdrOnline) {
		pushLifecycleToast(
			next.name,
			t("instance.toast.mcdrStopped", null, "MCDR 已关闭"),
			t("instance.toast.mcdrStoppedDetail", null, "MCDR 进程已停止。"),
			"info",
		);
	}
	if (next.mcRunning && !previous.mcRunning) {
		pushLifecycleToast(
			next.name,
			t("instance.toast.minecraftStarted", null, "Minecraft 启动成功"),
			t("instance.toast.minecraftStartedDetail", null, "Minecraft 服务器已启动。"),
			"success",
		);
	}
	if (!next.mcRunning && previous.mcRunning) {
		pushLifecycleToast(
			next.name,
			t("instance.toast.minecraftStopped", null, "Minecraft 已关闭"),
			t("instance.toast.minecraftStoppedDetail", null, "Minecraft 服务器已停止。"),
			"info",
		);
	}
	if (!pending) return;
	if (next.error && next.error !== previous.error && next.error !== pending.initialError) {
		failPendingLifecycle(id, pending, friendlyErrorText(next.error));
		return;
	}
	const completed = pending.action === "start" || pending.action === "mc_start"
		? next.mcRunning
		: pending.action === "mc_stop"
			? !next.mcRunning
			: pending.action === "stop"
				? !next.mcRunning && !next.mcdrOnline
				: false;
	if (completed) {
		clearLifecyclePending(id);
		return;
	}
	if (now >= pending.deadline) {
		const timeoutDetail = next.error
			? friendlyErrorText(next.error)
			: t("instance.toast.waitStopTimeout", null, "等待服务完成操作超时，请查看消息中心和控制台日志。");
		failPendingLifecycle(id, pending, timeoutDetail);
	}
}

function observeLifecycleItems(items) {
	if (!Array.isArray(items)) return;
	for (const item of items) {
		if (!item?.id) continue;
		observeLifecycleState(item.id, lifecycleStateOfItem(item));
	}
}

function closeDialog(dialog, returnValue) {
	if (!dialog?.open || dialog.dataset.closing === "true") return;
	dialog.dataset.closing = "true";
	dialog.classList.add("dialog-closing");
	let fallbackTimer = 0;
	const cleanup = () => {
		clearTimeout(fallbackTimer);
		dialog.removeEventListener("animationend", onAnimationEnd);
		dialog.classList.remove("dialog-closing");
		delete dialog.dataset.closing;
		if (dialog._primeCancelClose === cancel) delete dialog._primeCancelClose;
	};
	const cancel = () => cleanup();
	const finish = () => {
		cleanup();
		if (dialog.open) {
			if (returnValue === undefined) dialog.close();
			else dialog.close(returnValue);
		}
	};
	const onAnimationEnd = (event) => {
		if (event.target === dialog && event.animationName === "dialogOut") {
			finish();
		}
	};
	dialog._primeCancelClose = cancel;
	dialog.addEventListener("animationend", onAnimationEnd);
	fallbackTimer = setTimeout(finish, 260);
}

function resetPageScrollPosition(view) {
	const scrolling = document.scrollingElement || document.documentElement;
	if (scrolling) scrolling.scrollTop = 0;
	document.documentElement.scrollTop = 0;
	if (document.body) document.body.scrollTop = 0;
	window.scrollTo(0, 0);
	const panel = document.querySelector(`.view[data-panel="${view}"]`);
	if (!panel) return;
	panel.scrollTop = 0;
	panel.querySelectorAll("*").forEach((element) => {
		if (element.closest(".console-workspace") || element.id === "console-output") return;
		if (element.scrollTop > 0) element.scrollTop = 0;
	});
}

function setActiveView(view) {
	if ((view === "backups" || view === "database") && !activePrimeBackupEnabled()) {
		notify("当前实例未安装或未启用 PrimeBackup 插件，相关页面已隐藏", true);
		view = "overview";
	}
	activeView = view;
	document.documentElement.classList.toggle("console-workspace-active", view === "console");
	if (viewTitles[view]) {
		history.replaceState(null, "", `#${view}`);
	}
	$$(".nav-item").forEach((item) => item.classList.toggle("active", item.dataset.view === view));
	$$(".view").forEach((panel) => panel.classList.toggle("active", panel.dataset.panel === view));
	resetPageScrollPosition(view);
	requestAnimationFrame(() => resetPageScrollPosition(view));
	$("#view-title").textContent = viewTitleKeys[view]
		? t(viewTitleKeys[view], null, viewTitles[view] || view)
		: (viewTitles[view] || view);
	if (view === "instances") {
		loadInstances(true);
		loadVelocityStatus();
	}
	if (view === "instance-manage") {
		loadInstances(true);
		if (!settingsDirty) loadStatus();
		setInstanceDetailTab(activeInstanceDetailTab);
		applyInstanceAutoStartOverride();
	}
	if (view === "sync") loadSyncView();
	if (view === "messages") loadMessages();
	if (view === "backups") setBackupTab(activeBackupTab);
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
		syncOwnerOnlyAccessControls();
		setSettingsTab(activeSettingsTab);
		if (isLocalOwnerSession()) loadAuthUsers();
		loadUpdateStatus();
		loadLocalizationSettings();
		loadSystemInfo();
		loadIdentityStatus();
		loadVelocityStatus();
	}
	scheduleModuleContrastRefresh(100, true);
}

function reloadInstanceScopedView() {
	switch (activeView) {
		case "overview":
			loadStatus();
			loadBackups();
			loadMessages();
			break;
		case "instances":
			loadInstances(true);
			loadVelocityStatus();
			break;
		case "instance-manage":
			loadInstances(true);
			if (!settingsDirty) loadStatus();
			setInstanceDetailTab(activeInstanceDetailTab);
			applyInstanceAutoStartOverride();
			break;
		case "sync":
			if (instanceById(getActiveInstanceId())) {
				setSyncSource(getActiveInstanceId());
			} else {
				loadSyncView();
			}
			break;
		case "messages":
			loadMessages();
			break;
		case "backups":
			if (activeBackupTab === "schedule") loadBackupSchedule();
			else loadBackups();
			break;
		case "players":
			loadPlayers();
			break;
		case "permissions":
			loadPermissions();
			break;
		case "console":
			loadLogs();
			loadCommandCatalog();
			loadRconStatus();
			break;
		case "audit":
			loadAudit();
			break;
		case "plugins":
			loadPlugins();
			break;
		case "mods":
			loadMods();
			break;
		case "database":
			loadDatabase();
			break;
		case "settings":
			if (!settingsDirty) loadStatus();
			loadVelocityStatus();
			break;
		default:
			break;
	}
}

const settingsTabScopes = {
	localization: {
		badge: "控制中心全局",
		description: "界面语言写入控制中心配置，对登录当前控制中心的浏览器生效；支持导入独立升级的外置 JSON 语言包。",
	},
	appearance: {
		badge: "浏览器本地",
		description: "全局明暗主题、卡片材质、背景图、模糊度和动画偏好只保存在当前浏览器，不写入任何服务器实例。",
	},
	accounts: {
		badge: "控制中心全局",
		description: "用户、会话与 SSH 公钥由控制中心统一管理，对所有实例生效。",
	},
	velocity: {
		badge: "控制中心全局",
		description: "Velocity 代理由控制中心独立管理，统一作为所有启用实例的入口；关闭控制中心时也会安全停止代理。",
	},
	updates: {
		badge: "控制中心全局",
		description: "更新检查由控制中心统一执行；不会用主服版本自动覆盖其他实例的模组或世界配置。",
	},
	service: {
		badge: "控制中心全局",
		description: "重启控制中心会重载管理后台并保留运行中的 Minecraft 与 MCDR；关闭控制中心会先安全停止全部实例、Velocity 和网页服务。",
	},
};

function updateSettingsScope() {
	const scope = settingsTabScopes[activeSettingsTab] || settingsTabScopes.appearance;
	const nameNode = $("#settings-instance-name");
	const badgeNode = $("#settings-scope-badge");
	const descriptionNode = $("#settings-scope-description");
	if (nameNode) {
		nameNode.textContent = activeSettingsTab === "appearance"
			? t("settings.scope.browserName", null, "当前浏览器（仅本机显示偏好）")
			: activeSettingsTab === "localization"
				? t("settings.scope.localizationName", null, "控制中心界面语言")
				: t("settings.scope.globalName", null, "控制中心全局（所有实例）");
	}
	if (badgeNode) {
		badgeNode.textContent = t(`settings.badge.${activeSettingsTab}`, null, scope.badge);
	}
	if (descriptionNode) {
		descriptionNode.textContent = t(`settings.scope.${activeSettingsTab}`, null, scope.description);
	}
	$$(".manager-listener-setting").forEach((field) => {
		field.classList.toggle("hidden", instanceState.supported);
	});
	$("#multi-instance-network-note")?.classList.toggle("hidden", !instanceState.supported);
}

function setSettingsTab(tab) {
	const allowed = ["localization", "appearance", "accounts", "velocity", "updates", "service"];
	let selected = allowed.includes(tab) ? tab : "appearance";
	if (selected === "accounts" && identityState && !isLocalOwnerSession()) selected = "appearance";
	if (selected === "velocity" && !instanceState.supported) selected = "appearance";
	activeSettingsTab = selected;
	try {
		localStorage.setItem(settingsTabStorageKey, selected);
	} catch {
		// Tab still changes for the current page.
	}
	$$(".settings-nav-item").forEach((button) => {
		button.classList.toggle("active", button.dataset.settingsTab === selected);
	});
	$$(".settings-section").forEach((section) => {
		section.classList.toggle("active", section.dataset.settingsSection === selected);
	});
	updateSettingsScope();
	if (selected === "localization") loadLocalizationSettings();
	if (selected === "velocity") loadVelocityStatus();
}

function setInstanceDetailTab(tab) {
	const allowed = ["general", "minecraft", "network", "mcdr", "storage"];
	let selected = allowed.includes(tab) ? tab : "general";
	activeInstanceDetailTab = selected;
	$$(".instance-detail-tab").forEach((button) => {
		button.classList.toggle("active", button.dataset.instanceDetailTab === selected);
	});
	$$(".instance-detail-section").forEach((section) => {
		section.classList.toggle("active", section.dataset.instanceDetailSection === selected);
	});
	if (selected === "network") {
		loadPortStatus();
		syncInstanceTransferAddress();
	}
	if (selected === "minecraft") {
		loadMinecraftConfig();
		loadMinecraftStartup();
	}
	if (selected === "mcdr") {
		loadMcdrConfig();
		loadMcdrStatus();
		loadPreferences();
	}
	if (selected === "storage") loadInstanceStorage();
}

async function loadPortStatus() {
	const target = $("#port-status-note");
	if (!target) return;
	try {
		const ports = await api("/api/v1/ports");
		lastPortStatus = ports;
		renderInstancePortMatrix(ports);
		updateInstanceContextBar(
			instanceState.supported ? instanceById(getActiveInstanceId()) : null,
			status,
		);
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
			conflicts.push(`Manager 端口 ${ports.managerPort} 已被占用，请修改 <code>${escapeHtml(displayPath(ports.managerConfigPath))}</code> 中的 <code>port</code> 后重启`);
		}
		if (!ports.bridgePortAvailable) {
			conflicts.push(`MCDR Bridge 端口 ${ports.bridgePort} 已被占用，请修改 <code>${escapeHtml(displayPath(ports.managerConfigPath))}</code> 中的 <code>bridgePort</code> 后重启`);
		}
		const activeInstance = instanceState.supported ? instanceById(getActiveInstanceId()) : null;
		if (activeInstance?.portConflict && !ports.minecraftOnline) {
			conflicts.push(escapeHtml(friendlyErrorText(
				activeInstance.portConflictReason,
				activeInstance.portConflictCode,
				activeInstance.portConflictParams,
			)));
		}
		if (!ports.minecraftPortAvailable && !activeInstance?.portConflict) {
			conflicts.push(`Minecraft 端口 ${ports.minecraftPort} 已被占用，请在下方修改，或编辑 <code>${escapeHtml(displayPath(ports.serverPropertiesPath))}</code> 中的 <code>server-port</code>`);
		}
		const notes = ports.minecraftOnline
			? ["Minecraft 正在运行，停止服务端后才能修改游戏端口"]
			: [];
		target.classList.toggle("warning", conflicts.length > 0);
		target.innerHTML = `
			<div>管理端口 ${escapeHtml(ports.managerPort)} · Bridge 端口 ${escapeHtml(ports.bridgePort)} · Minecraft 端口 ${escapeHtml(ports.minecraftPort)}</div>
			<div>Manager 配置：<code>${escapeHtml(displayPath(ports.managerConfigPath))}</code></div>
			<div>Minecraft 配置：<code>${escapeHtml(displayPath(ports.serverPropertiesPath))}</code></div>
			${conflicts.length ? `<div>${conflicts.map((item) => `<div>${item}</div>`).join("")}</div>` : ""}
			${notes.map((item) => `<div>${escapeHtml(item)}</div>`).join("")}
			${!conflicts.length ? '<div>当前端口配置可用，配置端口不会自动改写。</div>' : ""}
			<div>127.0.0.1 管理后台独立运行，MCDR 或 Minecraft 离线时仍可修改这些配置。</div>
		`;
	} catch (error) {
		target.textContent = friendlyErrorText(error);
	}
}

function renderInstancePortMatrix(ports) {
	const target = $("#instance-port-matrix");
	if (!target || !ports) return;
	const velocity = velocityState;
	const cards = [
		{
			label: "Minecraft 游戏端口",
			port: ports.minecraftPort,
			meta: ports.minecraftPortAvailable ? "配置可用 · 在 Minecraft 配置中修改" : "端口冲突，请先停止服务后检查",
			warning: !ports.minecraftPortAvailable,
		},
		{
			label: "实例 Manager 代理端口",
			port: ports.managerPort,
			meta: ports.managerPortAvailable ? "控制中心内部通信 · 通常只读" : "端口被占用",
			warning: !ports.managerPortAvailable,
		},
		{
			label: "MCDR Bridge 端口",
			port: ports.bridgePort,
			meta: ports.bridgePortAvailable ? "MCDR 与隔离服务通信" : "端口被占用",
			warning: !ports.bridgePortAvailable,
		},
	];
	if (velocity?.enabled) {
		cards.push({
			label: "Velocity 共享入口",
			port: velocity.port,
			meta: velocity.running ? "运行中 · 所有代理后端共用" : "已配置 · 当前未运行",
			warning: !velocity.running,
		});
	}
	target.innerHTML = cards.map((item) => `
		<div class="port-matrix-item ${item.warning ? "warning" : ""}">
			<small>${escapeHtml(item.label)}</small>
			<strong>${escapeHtml(item.port ?? "-")}</strong>
			<span>${escapeHtml(item.meta)}</span>
		</div>
	`).join("");
}

function renderInstanceStorage(data) {
	const world = data.world || {};
	const backups = data.backups || {};
	const setText = (selector, value) => {
		const node = $(selector);
		if (node) node.textContent = value;
	};
	const worldExists = Boolean(world.exists);
	setText("#instance-storage-world-name", worldExists ? world.worldName || "world" : "未找到");
	setText("#instance-storage-world-path", displayPath(world.relativePath || "-"));
	setText("#instance-storage-world-size", worldExists ? formatBytes(world.totalBytes || 0) : "-");
	setText(
		"#instance-storage-world-files",
		worldExists
			? `${Number(world.fileCount || 0).toLocaleString()} 个文件${Number(world.symlinkCount || 0) > 0 ? ` · ${world.symlinkCount} 个符号链接` : ""}`
			: "尚未生成世界目录",
	);
	setText("#instance-storage-backup-count", backups.available ? String(backups.total ?? 0) : "-");
	setText(
		"#instance-storage-backup-raw",
		backups.available ? `原始 ${formatBytes(backups.totalRawSize || 0)}` : "数据库尚未生成",
	);
	setText("#instance-storage-backup-stored", backups.available ? formatBytes(backups.totalStoredSize || 0) : "-");
	setText(
		"#instance-storage-backup-state",
		backups.available ? "PrimeBackup 数据库可用" : (backups.error || "PrimeBackup 数据库不可用"),
	);
	const worldTag = $("#instance-storage-world-tag");
	if (worldTag) {
		worldTag.textContent = worldExists ? (world.minecraftOnline ? "运行中" : "离线可读") : "未初始化";
		worldTag.className = `tag ${worldExists ? (world.minecraftOnline ? "success" : "") : "warning"}`.trim();
	}
	const backupTag = $("#instance-storage-backup-tag");
	if (backupTag) {
		backupTag.textContent = backups.available ? "存储可用" : "未生成";
		backupTag.className = `tag ${backups.available ? "success" : "warning"}`;
	}
	const worldDetails = $("#instance-storage-world-details");
	if (worldDetails) {
		const rows = [
			["世界目录名", `<code>${escapeHtml(world.worldName || "world")}</code>`],
			["相对路径", `<code>${escapeHtml(displayPath(world.relativePath || "-"))}</code>`],
			["文件数量", escapeHtml(Number(world.fileCount || 0).toLocaleString())],
			["地图大小", escapeHtml(formatBytes(world.totalBytes || 0))],
			["最后修改", world.lastModifiedMs ? escapeHtml(new Date(world.lastModifiedMs).toLocaleString()) : "-"],
			["符号链接", String(Number(world.symlinkCount || 0))],
			["服务器目录", `<code>${escapeHtml(displayPath(data.serverDirectory || "."))}</code>`],
			["工作区目录", `<code>${escapeHtml(displayPath(data.workspaceDirectory || "."))}</code>`],
		];
		worldDetails.innerHTML = rows.map(([label, value]) => `<div><span>${label}</span><strong>${value}</strong></div>`).join("");
	}
	const backupDetails = $("#instance-storage-backup-details");
	if (backupDetails) {
		const rows = [
			["存储状态", backups.available ? "PrimeBackup 数据库可用" : escapeHtml(backups.error || "尚未生成")],
			["备份总数", backups.available ? `${Number(backups.total || 0).toLocaleString()} 个` : "-"],
			["原始大小合计", backups.available ? formatBytes(backups.totalRawSize || 0) : "-"],
			["存储占用", backups.available ? formatBytes(backups.totalStoredSize || 0) : "-"],
			["存储目录", `<code>${escapeHtml(displayPath(data.pbFilesDirectory || "pb_files"))}</code>`],
			["说明", "导入其他实例的备份后会生成新的备份编号"],
		];
		backupDetails.innerHTML = rows.map(([label, value]) => `<div><span>${label}</span><strong>${value}</strong></div>`).join("");
	}
}

async function loadInstanceStorage() {
	if (!instanceState.supported) return;
	const id = getActiveInstanceId();
	if (!id || instanceStorageLoading) return;
	instanceStorageLoading = true;
	try {
		const data = await api(`/api/v1/control/instances/storage?instance=${encodeURIComponent(id)}`);
		if (id === getActiveInstanceId()) {
			renderInstanceStorage(data);
		}
	} catch (error) {
		const worldDetails = $("#instance-storage-world-details");
		const backupDetails = $("#instance-storage-backup-details");
		if (worldDetails) worldDetails.innerHTML = `<div class="empty">${escapeHtml(error.message || "读取实例存储信息失败")}</div>`;
		if (backupDetails) backupDetails.innerHTML = `<div class="empty">${escapeHtml(error.message || "读取实例存储信息失败")}</div>`;
	} finally {
		instanceStorageLoading = false;
	}
}

function showPanelSaveStatus(selector, message, error = false) {
	const target = $(selector);
	if (!target) return;
	target.textContent = message;
	target.classList.remove("hidden");
	target.classList.toggle("error", Boolean(error));
}

function fillMinecraftConfigForm(values) {
	const form = $("#minecraft-config-form");
	if (!form) return;
	const locked = new Set(minecraftConfigSnapshot?.lockedFields || []);
	for (const [name, value] of Object.entries(values || {})) {
		const control = form.elements[name];
		if (!control) continue;
		if (control.type === "checkbox") control.checked = Boolean(value);
		else control.value = value ?? "";
		if (locked.has(name)) {
			control.readOnly = true;
			control.title = minecraftConfigSnapshot?.lockedReasons?.[name] || "该项为只读";
		} else if (control.tagName === "INPUT" && control.type !== "checkbox") {
			control.readOnly = name === "level-seed";
		}
	}
}

async function loadMinecraftConfig() {
	try {
		minecraftConfigSnapshot = await api("/api/v1/minecraft/config");
		fillMinecraftConfigForm(minecraftConfigSnapshot.values);
		const note = $("#minecraft-config-note");
		if (note) {
			const lockedReasons = Object.values(minecraftConfigSnapshot.lockedReasons || {});
			note.innerHTML = `
				配置会直接写入当前实例的 <code>${escapeHtml(displayPath(minecraftConfigSnapshot.propertiesPath || "server.properties"))}</code>，
				保存前自动保留原文件备份。端口修改仍要求先停止 Minecraft。
				${lockedReasons.length ? `<div><strong>只读项：</strong>${escapeHtml(lockedReasons.join("；"))}</div>` : ""}
			`;
		}
	} catch (error) {
		showPanelSaveStatus("#minecraft-config-status", `读取 Minecraft 配置失败：${error.message}`, true);
	}
}

async function loadMinecraftStartup() {
	try {
		minecraftStartupSnapshot = await api("/api/v1/minecraft/startup");
		const form = $("#minecraft-startup-form");
		$("#minecraft-startup-command").textContent =
			minecraftStartupSnapshot.commandDisplay || "（当前启动命令为空）";
		if (form) {
			form.elements.extraJvmArgs.value = minecraftStartupSnapshot.extraJvmArgs || "";
			form.elements.extraServerArgs.value = minecraftStartupSnapshot.extraServerArgs || "";
		}
		const discovery = minecraftStartupSnapshot.startupDiscovery || {};
		const note = $("#minecraft-startup-note");
		if (note) {
			const source = discovery.used
				? "当前基础命令来自首次初始化时识别的原启动脚本。"
				: (discovery.reason || "当前基础命令来自 MCDR 配置文件。");
			note.textContent = `MCDR 配置：${displayPath(minecraftStartupSnapshot.configPath || "config.yml")}。${source}`;
		}
	} catch (error) {
		showPanelSaveStatus("#minecraft-startup-status", `读取 Minecraft 启动参数失败：${error.message}`, true);
	}
}

const activeViewRefreshIntervals = {
	overview: 5000,
	instances: 2500,
	"instance-manage": 2500,
	sync: 8000,
	messages: 4000,
	backups: 2500,
	players: 5000,
	permissions: 5000,
	console: 3000,
	audit: 5000,
	plugins: 5000,
	mods: 5000,
	database: 7000,
	settings: 5000,
};

async function refreshActiveView(force = false) {
	if (document.hidden || activeViewRefreshRunning) return;
	const interval = activeViewRefreshIntervals[activeView] ?? 5000;
	if (!force && (interval === 0 || Date.now() - lastActiveViewRefresh < interval)) return;
	activeViewRefreshRunning = true;
	lastActiveViewRefresh = Date.now();
	try {
		switch (activeView) {
			case "overview":
				await Promise.all([
					loadInstances(true),
					activePrimeBackupEnabled() ? loadBackups() : Promise.resolve(),
					loadMessages(),
				]);
				break;
			case "instances":
				await loadInstances(true);
				break;
			case "instance-manage":
				await loadInstances(true);
				if (activeInstanceDetailTab === "mcdr") await loadMcdrStatus();
				if (activeInstanceDetailTab === "storage") await loadInstanceStorage();
				break;
			case "sync":
				await loadInstances(true);
				if (activeView === "sync") renderSyncTargets();
				break;
			case "messages": await loadMessages(); break;
			case "backups":
				if (activeBackupTab === "snapshots") await loadBackups();
				break;
			case "players": await loadPlayers(); break;
			case "permissions": await loadPermissions(); break;
			case "console": await Promise.all([loadLogs(), loadCommandCatalog()]); break;
			case "audit": await loadAudit(); break;
			case "plugins": await loadPlugins(); break;
			case "mods": await loadMods(); break;
			case "database": await loadDatabase(); break;
			case "settings":
				if (activeSettingsTab === "velocity") await loadVelocityStatus();
				break;
			default: break;
		}
		await refreshPluginAvailabilityIfStale();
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
	const controls = new Map(
		[...document.querySelectorAll('[form="settings-form"][name]')]
			.map((control) => [control.name, control]),
	);
	for (const [key, value] of Object.entries(config)) {
		const input = form?.elements?.[key] || controls.get(key);
		if (!input) continue;
		if (input.type === "checkbox") input.checked = Boolean(value);
		else if (["serverDirectory", "workspaceDirectory", "serverJar"].includes(key)) {
			input.value = displayPath(value ?? "");
		} else input.value = value ?? "";
	}
}

function applyInstanceAutoStartOverride(force = false) {
	if (!instanceState.supported) return;
	if (settingsDirty && !force) return;
	const item = instanceById(getActiveInstanceId());
	const input = document.querySelector('[form="settings-form"][name="autoStartServer"]');
	if (item && input) {
		input.checked = Boolean(item.autoStart);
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
	if (updateRestartRequested) return;
	if (statusLoading) return;
	statusLoading = true;
	try {
		const nextStatus = await api("/api/v1/status");
		const serverVersion = String(nextStatus.version || "");
		if (serverVersion && appVersion && serverVersion !== appVersion) {
			if (reloadPageForFreshContent(`version:${appVersion}->${serverVersion}`)) return;
		}
		if (managerRestartRequested) {
			let nextManagerId = "";
			try {
				const managerInfo = await api("/api/v1/manager/info");
				nextManagerId = String(managerInfo?.managerInstanceId || "");
			} catch {
				managerRestartDisconnected = true;
			}
			const changed = Boolean(
				managerRestartPreviousInstanceId
				&& nextManagerId
				&& nextManagerId !== managerRestartPreviousInstanceId
			);
			if (managerRestartDisconnected || changed) {
				managerRestartRequested = false;
				managerRestartDisconnected = false;
				managerRestartPreviousInstanceId = "";
				if (managerRestartTimer) {
					clearTimeout(managerRestartTimer);
					managerRestartTimer = null;
				}
				hideManagerShutdownOverlay();
				if (reloadPageForFreshContent("control-center-restarted", true)) return;
				notify("控制中心已重启，管理页面已重新连接");
			} else {
				showManagerShutdownOverlay(
					"正在重启控制中心",
					"正在等待旧管理服务退出并完成重新加载...",
				);
			}
		}
		const reconnected = managerConnectionLost && !instanceState.supported;
		managerConnectionLost = false;
		status = nextStatus;
		if (!instanceState.supported) {
			observeLifecycleState("__single__", lifecycleStateOfStatus(nextStatus));
		}
		updateInstanceContextBar(
			instanceState.supported ? instanceById(getActiveInstanceId()) : null,
			nextStatus
		);
		if (reconnected && reloadPageForFreshContent("manager-reconnected")) return;
		if (managerShutdownRequested && status.shutdownError) {
			managerShutdownRequested = false;
			hideManagerShutdownOverlay();
			notify(status.shutdownError, true);
		}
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
		const effectiveRuntimeBackend = status.runtime?.effectiveBackend || status.config.runtimeBackend;
		$("#metric-runtime").textContent = backendLabel(effectiveRuntimeBackend);
		const pythonCommand = String(status.runtime.pythonCommand || "");
		$("#metric-python").textContent = status.runtime?.fallbackActive
			? "系统 Python 回退"
			: pythonCommand
			? effectiveRuntimeBackend === "BUNDLED_CPYTHON"
				? "venv 已就绪"
				: pythonCommand.split(/[\\/]/).pop()
			: "运行时未安装";
		$("#metric-python").title = displayPath(pythonCommand);
		$("#detail-url").textContent = status.config.publicUrl || location.origin;
		$("#detail-server").textContent = displayPath(status.config.serverDirectory);
		$("#detail-world").textContent = status.worldDirectory ? displayPath(status.worldDirectory) : "等待 Fabric 模组上报";
		$("#detail-workspace").textContent = displayPath(status.config.workspaceDirectory);
		$("#detail-startup-source").textContent = startupSourceLabel(status.runtime?.startupDiscovery);
		if (!instanceState.supported && status.unreadMessages !== undefined && status.unreadMessages !== null) {
			updateMessageBadge(Number(status.unreadMessages) || 0);
		}
		$("#accept-eula").disabled = status.config.eulaAccepted;
		$("#accept-eula").textContent = status.config.eulaAccepted ? "EULA 已接受" : "确认已接受 EULA";
		updateServiceControls(status);
		renderNetworkNote(status.config);
		renderRuntimePlatformNote(status.runtime);
		renderConsoleStatus();
		renderOverviewStatus(status);
		if ((activeView === "settings" || activeView === "instance-manage") && !settingsDirty) {
			fillSettings(status.config);
			if (activeView === "instance-manage") applyInstanceAutoStartOverride();
		}
		lastStatusError = "";
		const processError = status.process?.lastError || "";
		if (processError && processError !== lastProcessError
				&& !/connection refused|getsockopt|econnrefused/i.test(processError)) {
			notify(processError, true);
		}
		lastProcessError = processError;
		const startupError = String(status.lastStartupError || "").trim();
		if (startupError && startupError !== lastStartupError
				&& !/connection refused|getsockopt|econnrefused/i.test(startupError)) {
			notify(startupError, true);
		}
		lastStartupError = startupError;
	} catch (error) {
		if (!instanceState.supported) managerConnectionLost = true;
		$("#bridge-dot").className = "status-dot offline";
		const expectedTransition = updateRestartRequested
			|| managerRestartRequested
			|| managerShutdownRequested;
		if (updateRestartRequested) {
			$("#bridge-label").textContent = "管理服务正在重启";
			showUpdateTransitionOverlay(
				updateTransitionState?.sawDisconnect ? "waiting" : "restarting",
			);
			if (!updateWatchTimer) startUpdateWatcher();
		} else if (managerRestartRequested) {
			managerRestartDisconnected = true;
			$("#bridge-label").textContent = "控制中心正在重启";
			showManagerShutdownOverlay(
				"正在重启控制中心",
				"管理后台正在重新加载，Minecraft 与 MCDR 保持运行；页面恢复连接后会自动刷新...",
			);
		} else if (managerShutdownRequested) {
			$("#bridge-label").textContent = "管理服务已关闭";
			showManagerShutdownOverlay(
				"管理服务已关闭",
				"Minecraft、MCDR 与管理后台均已停止，可以安全关闭此页面。",
			);
		} else {
			$("#bridge-label").textContent = "管理服务连接失败";
			if (error.message !== lastStatusError && !instanceState.supported) {
				notify(error, true);
				lastStatusError = error.message;
			}
		}
		if (!expectedTransition) {
			notify(error, true);
		}
	} finally {
		statusLoading = false;
	}
}

function renderRuntimePlatformNote(runtime) {
	const note = $("#runtime-platform-note");
	if (!note || !runtime) return;
	const host = runtime.hostPlatform || "unknown";
	const label = backendLabel(runtime.effectiveBackend || runtime.backend || "");
	if (runtime.fallbackActive) {
		note.classList.add("warning");
		note.innerHTML = `
			<strong>当前平台：</strong><code>${escapeHtml(host)}</code>。
			当前 JAR 未包含匹配平台的内置 Python，已回退到系统 Python；请确保已安装 Python 3.9+ 与运行依赖，
			或在“可选运行时替换包”中导入对应平台的运行时 ZIP。
		`;
		return;
	}
	note.classList.remove("warning");
	note.innerHTML = `
		<strong>当前平台：</strong><code>${escapeHtml(host)}</code> ·
		生效运行时：${escapeHtml(label)}
		${runtime.pythonCommand ? ` · <code>${escapeHtml(displayPath(runtime.pythonCommand))}</code>` : ""}
	`;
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
			start: "正在启动当前实例",
			stop: "正在停止当前实例 Minecraft",
			restart: "正在重启当前实例 Minecraft",
			stop_all: "正在停止当前实例",
			restart_all: "正在重启当前实例",
		};
		label = pendingLabels[pendingOperation] || "处理中";
		icon = "loader-circle";
		buttonClass = "button secondary";
		title = label;
	} else if (mcdrOnline && minecraftActive) {
		label = "停止当前实例";
		icon = "square";
		buttonClass = "button danger";
		title = "停止当前实例的 MCDR 与 Minecraft";
	} else {
		label = "启动当前实例";
		icon = "play";
		buttonClass = "button primary";
		title = "启动当前实例的 MCDR 与 Minecraft";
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
	restart.title = "重启当前实例的 MCDR 与 Minecraft";

	const toggleMinecraft = $("#service-toggle-minecraft");
	const restartMinecraft = $("#service-restart-minecraft");
	const toggleMcdr = $("#service-toggle-mcdr");
	if (toggleMinecraft) {
		toggleMinecraft.disabled = lifecyclePending || attachedBootstrap || !mcdrOnline;
		toggleMinecraft.dataset.action = "toggle_minecraft";
		$("#service-toggle-minecraft-label").textContent = !mcdrOnline
			? "先启动当前实例 MCDR"
			: minecraftActive ? "仅停止当前实例 Minecraft" : "仅启动当前实例 Minecraft";
	}
	if (restartMinecraft) {
		restartMinecraft.disabled = lifecyclePending || attachedBootstrap || !mcdrOnline;
	}
	if (toggleMcdr) {
		toggleMcdr.disabled = lifecyclePending || attachedBootstrap;
		toggleMcdr.dataset.action = mcdrOnline ? "stop_mcdr" : "start_mcdr";
		$("#service-toggle-mcdr-label").textContent = mcdrOnline
			? "关闭当前实例 MCDR 与 Minecraft"
			: "启动当前实例 MCDR 与 Minecraft";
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

function renderOverviewStatus(currentStatus = status) {
	if (!currentStatus) return;
	const mcdrOnline = Boolean(currentStatus.mcdrOnline ?? currentStatus.process?.running);
	const minecraftOnline = Boolean(currentStatus.minecraftOnline ?? currentStatus.serverOnline);
	const minecraftStarting = Boolean(currentStatus.minecraftStarting);
	const bridgeOnline = Boolean(currentStatus.bridgeOnline);
	const attachedBootstrap = Boolean(currentStatus.attachedBootstrap);
	const name = $("#overview-instance-name");
	if (name) name.textContent = currentStatus.config?.instanceName || "Minecraft Server";
	const summary = $("#overview-summary");
	if (summary) {
		summary.textContent = attachedBootstrap
			? "首次接入保护模式：Minecraft 由原启动方式运行，本次 Manager 只运行旁挂 Bridge 和管理后台，不会重复启动服务端。"
			: minecraftStarting
				? "Minecraft 正在启动，控制台与后台服务保持在线。"
				: minecraftOnline
					? (activePrimeBackupEnabled()
						? "Minecraft、MCDR 与独立管理后台运行正常，可随时执行备份和玩家管理。"
						: "Minecraft、MCDR 与独立管理后台运行正常，可执行玩家、权限与配置管理。")
					: "服务端当前未运行，管理后台仍可编辑配置、查看日志和执行离线维护。";
	}
	const versionPill = $("#overview-version-pill");
	if (versionPill) versionPill.textContent = `v${currentStatus.version || appVersion}`;
	const modePill = $("#overview-mode-pill");
	if (modePill) {
		modePill.textContent = attachedBootstrap
			? "首次接入 · 旁挂保护"
			: currentStatus.effectiveMode === "MANAGED" || currentStatus.config?.mode === "MANAGED"
				? "MCDR 托管"
				: "旁挂模式";
		modePill.classList.toggle("success", !attachedBootstrap);
		modePill.classList.toggle("warning", attachedBootstrap);
	}
	const mcdrDot = $("#overview-mcdr-dot");
	const mcdrState = $("#overview-mcdr-state");
	if (mcdrDot && mcdrState) {
		setLiveState(mcdrDot, mcdrState, mcdrOnline, mcdrOnline ? "运行中" : "已停止");
	}
	const mcDot = $("#overview-minecraft-dot");
	const mcState = $("#overview-minecraft-state");
	if (mcDot && mcState) {
		if (minecraftStarting) {
			mcDot.className = "status-dot starting";
			mcState.textContent = "启动中";
		} else {
			setLiveState(mcDot, mcState, minecraftOnline, minecraftOnline ? "在线" : "离线");
		}
	}
	const bridgeDot = $("#overview-bridge-dot");
	const bridgeState = $("#overview-bridge-state");
	if (bridgeDot && bridgeState) {
		setLiveState(
			bridgeDot,
			bridgeState,
			bridgeOnline,
			bridgeOnline
				? currentStatus.heartbeatAgeMs == null
					? "已连接"
					: `${Math.max(0, Math.round(currentStatus.heartbeatAgeMs / 1000))} 秒前`
				: "未连接",
		);
	}
	const uptime = $("#overview-uptime");
	if (uptime) {
		const startedAt = Number(currentStatus.process?.startedAt || 0);
		uptime.textContent = mcdrOnline && startedAt > 0
			? formatDuration(Date.now() - startedAt)
			: "未运行";
	}
}

function renderOverviewMessages() {
	const target = $("#overview-message-list");
	if (!target) return;
	const unread = $("#overview-unread-count");
	if (unread) unread.textContent = messageState.unreadCount;
	const items = (messageState.items || []).slice(0, 4);
	if (!items.length) {
		target.innerHTML = '<div class="empty">暂无消息</div>';
		return;
	}
	target.innerHTML = items.map((item) => `
		<button class="overview-message-row ${item.readAt ? "" : "unread"}" type="button" data-message-id="${escapeHtml(item.id)}">
			<span class="message-unread-dot"></span>
			<span class="overview-message-main">
				<strong>${escapeHtml(item.title)}</strong>
				<span>${escapeHtml(item.summary || messageCategoryLabel(item.category))}</span>
			</span>
			<time>${escapeHtml(formatMessageTime(item.createdAt))}</time>
		</button>
	`).join("");
}

function formatSystemInfo(info) {
	if (!info) return "正在读取本机信息...";
	return `${info.hostname || "未知主机"} · ${info.osName || "OS"} ${info.osArch || ""} · Java ${info.javaVersion || "-"} · ${info.processors || 0} 核 / Manager ${info.maxMemoryMb || 0} MiB`;
}

function formatIdentityDetail(auth) {
	if (!auth) return "-";
	if (!auth.user) {
		return auth.local ? "本机回环免登录 · 自动授予最高管理权限" : "尚未认证";
	}
	if (auth.user.local) {
		return `角色 ${auth.user.role || "admin"} · 本机控制台会话`;
	}
	const parts = [`角色 ${auth.user.role || "user"}`];
	if (auth.user.expiresAt) {
		parts.push(`会话有效至 ${new Date(auth.user.expiresAt).toLocaleString("zh-CN", { hour12: false })}`);
	}
	return parts.join(" · ");
}

function isLocalOwnerSession() {
	const auth = identityState;
	return Boolean(auth && (auth.local || auth.user?.local));
}

function syncOwnerOnlyAccessControls() {
	const localOwner = isLocalOwnerSession();
	$$("[data-local-owner-only]").forEach((element) => {
		element.hidden = !localOwner;
		element.classList.toggle("hidden", !localOwner);
	});
	const remoteSession = Boolean(
		identityState?.authenticated
		&& !identityState?.local
		&& identityState?.user
		&& !identityState.user.local
	);
	$("#topbar-logout")?.classList.toggle("hidden", !remoteSession);
	if (identityState && !localOwner && activeSettingsTab === "accounts") {
		activeSettingsTab = "appearance";
		try {
			localStorage.setItem(settingsTabStorageKey, activeSettingsTab);
		} catch {
			// The remote session still keeps the safe in-memory fallback.
		}
		if (activeView === "settings") setSettingsTab(activeSettingsTab);
	}
}

function renderIdentityAndSystem() {
	const auth = identityState;
	const sys = systemInfo;
	const isLocal = Boolean(auth?.local);
	const user = auth?.user;
	const identityName = user
		? user.local
			? (user.displayName || "本机管理员")
			: `${user.displayName || user.username} (${user.username})`
		: isLocal ? "本机管理员（免登录）" : "未登录";
	const mode = isLocal
		? "本机回环控制台"
		: user?.local
			? "本机会话"
			: user ? "远程账号会话" : "未认证";
	const detail = formatIdentityDetail(auth);
	const systemText = formatSystemInfo(sys);
	const instanceDirectory = displayPath(sys?.serverDirectory || status?.config?.serverDirectory || "");
	const setText = (selector, text) => {
		const node = $(selector);
		if (node) node.textContent = text;
	};
	setText("#overview-identity-name", identityName);
	setText("#overview-identity-mode", mode);
	setText("#overview-identity-detail", detail);
	setText("#overview-system-info", systemText);
	setText("#settings-identity-name", identityName);
	setText("#settings-identity-mode", mode);
	setText("#settings-identity-detail", detail);
	setText("#settings-system-info", systemText);
	setText("#settings-instance-directory", instanceDirectory);
	setText("#settings-header-identity", `${identityName} · ${mode}`);
	const requestPill = $("#overview-request-pill");
	if (requestPill) {
		requestPill.textContent = isLocal ? "本机最高权限" : `远程：${user?.username || "未登录"}`;
		requestPill.classList.toggle("success", isLocal);
	}
}

async function loadSystemInfo() {
	try {
		systemInfo = await api("/api/v1/system/info");
		renderIdentityAndSystem();
	} catch {
		// System info is informational only.
	}
}

async function loadIdentityStatus() {
	try {
		identityState = await api("/api/v1/auth/status");
		authUsersState.currentUser = identityState.user || null;
		syncOwnerOnlyAccessControls();
		renderIdentityAndSystem();
		if (activeView === "settings" && isLocalOwnerSession()) {
			loadAuthUsers();
		}
	} catch {
		// The login page handles authentication failures.
	}
}

function backendLabel(value) {
	return {
		BUNDLED_CPYTHON: "内置 CPython",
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

function setBackupTab(tab) {
	const selected = ["snapshots", "schedule"].includes(tab) ? tab : "snapshots";
	activeBackupTab = selected;
	$$("[data-backup-tab]").forEach((button) => {
		const active = button.dataset.backupTab === selected;
		button.classList.toggle("active", active);
		button.setAttribute("aria-selected", active ? "true" : "false");
	});
	$$("[data-backup-tab-panel]").forEach((panel) => {
		panel.classList.toggle("hidden", panel.dataset.backupTabPanel !== selected);
	});
	if (selected === "schedule") loadBackupSchedule();
	else loadBackups();
}

function durationPartsToForm(raw, fallbackValue, fallbackUnit, allowedUnits) {
	const text = String(raw ?? "").trim();
	const match = text.match(/^([0-9]+(?:\.[0-9]+)?)(ms|s|sec|m|min|h|hour|d|day|mon|month|y|year)$/i);
	if (!match) return { value: fallbackValue, unit: fallbackUnit };
	const amount = Number(match[1]);
	const rawUnit = match[2].toLowerCase();
	const secondsPerUnit = {
		ms: 0.001,
		s: 1,
		sec: 1,
		m: 60,
		min: 60,
		h: 3600,
		hour: 3600,
		d: 86400,
		day: 86400,
		mon: 86400 * 30,
		month: 86400 * 30,
		y: 86400 * 365,
		year: 86400 * 365,
	}[rawUnit];
	const seconds = amount * secondsPerUnit;
	if (!Number.isFinite(seconds)) return { value: fallbackValue, unit: fallbackUnit };
	if (rawUnit !== "ms" && rawUnit !== "mon" && rawUnit !== "month" && rawUnit !== "y" && rawUnit !== "year") {
		const unit = rawUnit === "sec" ? "s" : rawUnit === "min" ? "m" : rawUnit === "hour" ? "h" : rawUnit === "day" ? "d" : rawUnit;
		if (allowedUnits.includes(unit)) return { value: amount, unit };
	}
	if ((rawUnit === "mon" || rawUnit === "month" || rawUnit === "y" || rawUnit === "year")
			&& allowedUnits.includes("d")) {
		return { value: Number((seconds / 86400).toFixed(3)), unit: "d" };
	}
	if (allowedUnits.includes("s")) {
		return { value: Number(seconds.toFixed(3)), unit: "s" };
	}
	return { value: Number((seconds / 3600).toFixed(3)), unit: allowedUnits[0] || fallbackUnit };
}

function normalizeNumberInput(value, fallback = 0) {
	const number = Number(value);
	return Number.isFinite(number) ? number : fallback;
}

function parseCronToBuilder(cron) {
	const text = String(cron || "0 3 * * *").trim();
	const parts = text.split(/\s+/);
	const fallback = {
		pattern: "custom",
		hour: 3,
		minute: 0,
		weekday: "mon",
		day: 1,
		custom: text,
	};
	if (parts.length !== 5) return fallback;
	const minute = Number(parts[0]);
	const hour = Number(parts[1]);
	if (!Number.isInteger(minute) || !Number.isInteger(hour)
			|| minute < 0 || minute > 59 || hour < 0 || hour > 23 || parts[3] !== "*") {
		return fallback;
	}
	const dayOfMonth = parts[2];
	const weekday = parts[4];
	const weekdays = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"];
	if (dayOfMonth === "*" && weekday === "*") {
		return { pattern: "daily", hour, minute, weekday: "mon", day: 1, custom: text };
	}
	if (dayOfMonth === "*" && weekdays.includes(weekday.toLowerCase())) {
		return { pattern: "weekly", hour, minute, weekday: weekday.toLowerCase(), day: 1, custom: text };
	}
	if (weekday === "*" && /^\d+$/.test(dayOfMonth)) {
		const day = Number(dayOfMonth);
		if (day >= 1 && day <= 31) {
			return { pattern: "monthly", hour, minute, weekday: "mon", day, custom: text };
		}
	}
	return fallback;
}

function buildCronExpressionFromForm() {
	const form = $("#pb-schedule-form");
	if (!form) return "";
	const pattern = form.elements.cron_pattern.value;
	if (pattern === "custom") return form.elements.cron_custom.value.trim();
	const hour = Math.max(0, Math.min(23, Math.trunc(normalizeNumberInput(form.elements.cron_hour.value, 3))));
	const minute = Math.max(0, Math.min(59, Math.trunc(normalizeNumberInput(form.elements.cron_minute.value, 0))));
	if (pattern === "weekly") {
		return `${minute} ${hour} * * ${form.elements.cron_weekday.value || "mon"}`;
	}
	if (pattern === "monthly") {
		const day = Math.max(1, Math.min(31, Math.trunc(normalizeNumberInput(form.elements.cron_day.value, 1))));
		return `${minute} ${hour} ${day} * *`;
	}
	return `${minute} ${hour} * * *`;
}

function updateBackupScheduleFormState() {
	const form = $("#pb-schedule-form");
	if (!form) return;
	const mode = form.querySelector('input[name="schedule_mode"]:checked')?.value || "interval";
	$("#pb-schedule-interval-group")?.classList.toggle("hidden", mode !== "interval");
	$("#pb-schedule-crontab-group")?.classList.toggle("hidden", mode !== "crontab");
	const pattern = form.elements.cron_pattern.value || "daily";
	form.querySelector(".pb-cron-weekly")?.classList.toggle("hidden", pattern !== "weekly");
	form.querySelector(".pb-cron-monthly")?.classList.toggle("hidden", pattern !== "monthly");
	form.querySelector(".pb-cron-custom")?.classList.toggle("hidden", pattern !== "custom");
	$("#pb-schedule-notice-group")?.classList.toggle("hidden", !form.elements.pre_backup_notice.checked);
	const preview = $("#pb-schedule-cron-preview");
	if (preview) preview.textContent = buildCronExpressionFromForm() || "（等待填写）";
}

function populateBackupSchedule(data) {
	const form = $("#pb-schedule-form");
	if (!form) return;
	backupScheduleState = data || {};
	const schedule = backupScheduleState;
	form.elements.enabled.checked = Boolean(schedule.enabled);
	const mode = schedule.mode === "crontab" || (schedule.crontab && !schedule.interval) ? "crontab" : "interval";
	$$('input[name="schedule_mode"]').forEach((input) => {
		input.checked = input.value === mode;
	});
	const interval = durationPartsToForm(schedule.interval || "12h", 12, "h", ["s", "m", "h", "d"]);
	form.elements.interval_value.value = interval.value;
	form.elements.interval_unit.value = interval.unit;
	const jitter = durationPartsToForm(schedule.jitter || "10s", 10, "s", ["s", "m"]);
	form.elements.jitter_value.value = jitter.value;
	form.elements.jitter_unit.value = jitter.unit;
	form.elements.reset_timer_on_backup.checked = schedule.reset_timer_on_backup !== false;
	form.elements.require_online_players.checked = Boolean(schedule.require_online_players);
	form.elements.require_online_players_blacklist.value =
		Array.isArray(schedule.require_online_players_blacklist)
			? schedule.require_online_players_blacklist.join("\n")
			: "";
	form.elements.pre_backup_notice.checked = Boolean(schedule.pre_backup_notice);
	const noticeDelay = durationPartsToForm(schedule.pre_backup_notice_delay || "10s", 10, "s", ["s", "m"]);
	form.elements.pre_notice_delay_value.value = noticeDelay.value;
	form.elements.pre_notice_delay_unit.value = noticeDelay.unit;
	const cron = parseCronToBuilder(schedule.crontab || "0 3 * * *");
	form.elements.cron_pattern.value = cron.pattern;
	form.elements.cron_hour.value = cron.hour;
	form.elements.cron_minute.value = cron.minute;
	form.elements.cron_weekday.value = cron.weekday;
	form.elements.cron_day.value = cron.day;
	form.elements.cron_custom.value = cron.custom;
	const prune = schedule.prune || {};
	form.elements.prune_enabled.checked = Boolean(prune.enabled);
	form.elements.prune_max_amount.value = Number(prune.max_amount || 0);
	const lifetime = durationPartsToForm(prune.max_lifetime || "0s", 0, "d", ["h", "d"]);
	form.elements.prune_max_lifetime_value.value = lifetime.value;
	form.elements.prune_max_lifetime_unit.value = lifetime.unit;
	updateBackupScheduleFormState();

	const tabState = $("#pb-schedule-tab-state");
	if (tabState) {
		tabState.textContent = schedule.enabled ? "已启用" : "未启用";
		tabState.className = `tag ${schedule.enabled ? "success" : ""}`.trim();
	}
	const runtimeTag = $("#pb-schedule-runtime-tag");
	if (runtimeTag) {
		runtimeTag.textContent = schedule.runtimeAvailable
			? "MCDR 已连接"
			: schedule.mcdrOnline
				? "MCDR 运行中 · 代理离线"
				: "MCDR 离线";
		runtimeTag.className = `tag ${schedule.runtimeAvailable ? "success" : "warning"}`;
	}
	const reloadTag = $("#pb-schedule-reload-tag");
	if (reloadTag) {
		if (schedule.saved && schedule.reloadRequested) {
			reloadTag.textContent = "已请求重载插件";
			reloadTag.className = "tag success";
		} else if (schedule.reloadRequired) {
			reloadTag.textContent = "下次启动生效";
			reloadTag.className = "tag warning";
		} else {
			reloadTag.textContent = "配置文件已读取";
			reloadTag.className = "tag";
		}
	}
}

function backupScheduleApi() {
	if (!instanceState.supported) return { read: "/api/v1/pb/scheduled", write: "/api/v1/pb/scheduled" };
	const id = getActiveInstanceId();
	return {
		read: `/api/v1/control/backup/schedule?instance=${encodeURIComponent(id)}`,
		write: "/api/v1/control/backup/schedule",
	};
}

async function loadBackupSchedule() {
	const form = $("#pb-schedule-form");
	if (!form) return;
	if (instanceState.supported && !getActiveInstanceId()) return;
	const requestId = ++backupScheduleRequestId;
	const requestedInstance = instanceState.supported ? getActiveInstanceId() : "";
	backupScheduleLoading = true;
	const button = $("#pb-schedule-reload");
	if (button) button.disabled = true;
	try {
		const data = await api(backupScheduleApi().read);
		if (requestId !== backupScheduleRequestId) return;
		if (instanceState.supported && getActiveInstanceId() !== requestedInstance) return;
		populateBackupSchedule(data);
		showPanelSaveStatus("#pb-schedule-status", "已读取当前实例的定时备份配置", false);
	} catch (error) {
		if (requestId !== backupScheduleRequestId) return;
		if (instanceState.supported && getActiveInstanceId() !== requestedInstance) return;
		showPanelSaveStatus("#pb-schedule-status", `读取定时备份配置失败：${error.message}`, true);
	} finally {
		if (requestId === backupScheduleRequestId) {
			backupScheduleLoading = false;
			if (button) button.disabled = false;
		}
	}
}

function buildBackupSchedulePayload() {
	const form = $("#pb-schedule-form");
	if (!form) return null;
	const mode = form.querySelector('input[name="schedule_mode"]:checked')?.value || "interval";
	let interval = null;
	let crontab = null;
	if (mode === "interval") {
		const value = normalizeNumberInput(form.elements.interval_value.value, 0);
		if (!(value > 0)) {
			notify("固定间隔数值必须大于 0", true);
			return null;
		}
		interval = `${value}${form.elements.interval_unit.value}`;
	} else {
		crontab = buildCronExpressionFromForm();
		if (!crontab || crontab.split(/\s+/).length !== 5) {
			notify("Crontab 必须包含 5 段：分 时 日 月 星期", true);
			return null;
		}
	}
	const jitterValue = normalizeNumberInput(form.elements.jitter_value.value, 0);
	if (jitterValue < 0) {
		notify("随机延迟不能小于 0", true);
		return null;
	}
	const noticeDelay = normalizeNumberInput(form.elements.pre_notice_delay_value.value, 10);
	if (form.elements.pre_backup_notice.checked && !(noticeDelay > 0)) {
		notify("备份前提示延迟必须大于 0", true);
		return null;
	}
	const pruneAmount = Math.trunc(normalizeNumberInput(form.elements.prune_max_amount.value, 0));
	const pruneLifetimeValue = normalizeNumberInput(form.elements.prune_max_lifetime_value.value, 0);
	if (pruneAmount < 0 || pruneLifetimeValue < 0) {
		notify("计划备份保留参数不能小于 0", true);
		return null;
	}
	const blacklist = form.elements.require_online_players_blacklist.value
		.split(/\r?\n/)
		.map((line) => line.trim())
		.filter(Boolean);
	return {
		enabled: form.elements.enabled.checked,
		mode,
		interval,
		crontab,
		jitter: `${jitterValue}${form.elements.jitter_unit.value}`,
		reset_timer_on_backup: form.elements.reset_timer_on_backup.checked,
		require_online_players: form.elements.require_online_players.checked,
		require_online_players_blacklist: blacklist,
		pre_backup_notice: form.elements.pre_backup_notice.checked,
		pre_backup_notice_delay: `${noticeDelay}${form.elements.pre_notice_delay_unit.value}`,
		prune: {
			enabled: form.elements.prune_enabled.checked,
			max_amount: pruneAmount,
			max_lifetime: pruneLifetimeValue > 0
				? `${pruneLifetimeValue}${form.elements.prune_max_lifetime_unit.value}`
				: "0s",
		},
	};
}

function summarizeBackupSchedule(schedule) {
	if (!schedule?.enabled) return "未启用";
	const plan = schedule.mode === "crontab" || (schedule.crontab && !schedule.interval)
		? `Crontab ${schedule.crontab || "-"}`
		: `每 ${schedule.interval || "-"}`;
	return `${plan}（延迟 ${schedule.jitter || "0s"}）`;
}

async function saveBackupSchedule(event) {
	event?.preventDefault?.();
	const payload = buildBackupSchedulePayload();
	if (!payload) return;
	const button = $("#pb-schedule-save");
	const confirmed = await confirmImportantSettings({
		changes: [{
			field: "定时备份计划",
			before: summarizeBackupSchedule(backupScheduleState),
			after: summarizeBackupSchedule(payload),
		}],
		warnings: [
			"保存会修改当前实例 PrimeBackup 的 config.json，并保留 config.json.pre-schedule-edit.bak。",
			"MCDR 在线时会自动重载 PrimeBackup 插件；正在进行的备份不会中断。",
			"定时备份只在 Minecraft 服务端运行且满足在线玩家条件时触发。",
		],
		requiresRestart: false,
		requiresServiceRestart: false,
		requiresManagerRestart: false,
		important: true,
	});
	if (!confirmed) {
		showPanelSaveStatus("#pb-schedule-status", "已取消保存，定时备份配置未修改", false);
		return;
	}
	if (button) button.disabled = true;
	try {
		const apiInfo = backupScheduleApi();
		const result = await post(apiInfo.write, instanceState.supported
			? { instanceId: getActiveInstanceId(), ...payload }
			: payload);
		backupScheduleState = result;
		populateBackupSchedule(result);
		const message = result.message || "定时备份配置已保存";
		showPanelSaveStatus("#pb-schedule-status", `${message}（${new Date().toLocaleTimeString()}）`, false);
	} catch (error) {
		showPanelSaveStatus("#pb-schedule-status", `保存定时备份配置失败：${error.message}`, true);
		notify(error.message || "保存定时备份配置失败", true);
	} finally {
		if (button) button.disabled = false;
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
		const staleSnapshot = previous.length > visible.length
			&& visible.every((line, index) => line === previous[index]);
		if (!staleSnapshot && (visible.length !== previous.length || visible.at(-1) !== previous.at(-1))) {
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

const commandCategoryOrder = {
	mcdr: 0,
	prime_backup: 1,
	minecraft: 2,
	plugin: 3,
};

const commandCategoryFallbacks = {
	mcdr: {
		category: "mcdr",
		owner: "MCDR 核心",
		pluginId: "mcdreforged",
		pluginName: "MCDReforged",
	},
	prime_backup: {
		category: "prime_backup",
		owner: "Prime Backup",
		pluginId: "prime_backup",
		pluginName: "Prime Backup",
	},
	minecraft: {
		category: "minecraft",
		owner: "Minecraft 服务端",
		pluginId: "minecraft",
		pluginName: "Minecraft Server",
	},
	plugin: {
		category: "plugin",
		owner: "第三方插件",
		pluginId: "",
		pluginName: "插件",
	},
};

function commandGroupKey(item) {
	const category = item.category || "plugin";
	if (category === "plugin") {
		return `plugin:${item.pluginId || item.owner || item.pluginName || "unknown"}`;
	}
	return category;
}

function commandGroupInfo(key, items = []) {
	const first = items[0] || {};
	const category = first.category || key.split(":")[0] || "plugin";
	if (category === "mcdr") return { label: "MCDR 核心", badge: "MCDReforged" };
	if (category === "prime_backup") return { label: "Prime Backup", badge: first.pluginId || "prime_backup" };
	if (category === "minecraft") return { label: "Minecraft 服务端", badge: "原版命令" };
	const pluginId = first.pluginId || "";
	const label = first.owner || first.pluginName || "第三方插件";
	const badge = pluginId.startsWith("multiple:") ? "多个插件" : (pluginId || "MCDR 插件");
	return { label, badge };
}

function normalizeCommandCatalog(catalog) {
	const byCommand = new Map();
	const add = (item, fallback = commandCategoryFallbacks.plugin) => {
		if (!item || !item.command) return;
		const command = String(item.command).trim();
		if (!command) return;
		const category = ["mcdr", "prime_backup", "minecraft", "plugin"].includes(item.category)
			? item.category
			: fallback.category;
		const owner = String(item.owner || fallback.owner || "插件").trim();
		const normalized = {
			command,
			description: String(item.description || `${owner} 命令`).trim(),
			category,
			owner,
			pluginId: String(item.pluginId || fallback.pluginId || "").trim(),
			pluginName: String(item.pluginName || fallback.pluginName || owner).trim(),
			aliases: Array.isArray(item.aliases)
				? [...new Set(item.aliases.map((alias) => String(alias || "").trim()).filter(Boolean))]
				: [],
		};
		const existing = byCommand.get(command);
		if (!existing) {
			byCommand.set(command, normalized);
			return;
		}
		const description = normalized.description.length > existing.description.length
			? normalized.description
			: existing.description;
		const aliases = [...new Set([
			...(existing.aliases || []),
			...(normalized.aliases || []),
		])].filter((alias) => alias !== command);
		byCommand.set(command, {
			...existing,
			...normalized,
			description,
			aliases,
			owner: normalized.owner || existing.owner,
			pluginId: normalized.pluginId || existing.pluginId,
			pluginName: normalized.pluginName || existing.pluginName,
		});
	};
	(catalog?.builtinMcDrCommands || []).forEach((item) => add(item, commandCategoryFallbacks.mcdr));
	(catalog?.serverCommands || []).forEach((item) => add(item, commandCategoryFallbacks.minecraft));
	(catalog?.dynamicCommands || []).forEach((item) => add(item, commandCategoryFallbacks.plugin));
	(catalog?.mcdrRoots || []).forEach((root) => {
		const command = String(root || "").trim();
		if (!command || byCommand.has(command)) return;
		add({ command, description: "插件注册的 MCDR 命令" }, commandCategoryFallbacks.plugin);
	});
	return [...byCommand.values()].sort((left, right) => {
		const categoryDelta = (commandCategoryOrder[left.category] ?? 9) - (commandCategoryOrder[right.category] ?? 9);
		if (categoryDelta !== 0) return categoryDelta;
		const ownerDelta = left.owner.localeCompare(right.owner, "zh-CN");
		if (ownerDelta !== 0) return ownerDelta;
		return left.command.localeCompare(right.command, "zh-CN", { sensitivity: "base" });
	});
}

function syncCommandCatalogFilters() {
	const select = $("#command-catalog-filter");
	if (!select) return;
	const groups = new Map();
	for (const item of commandCatalogState.items) {
		const key = commandGroupKey(item);
		if (!groups.has(key)) groups.set(key, []);
		groups.get(key).push(item);
	}
	const orderedKeys = [...groups.keys()].sort((left, right) => {
		const leftItem = groups.get(left)[0];
		const rightItem = groups.get(right)[0];
		const categoryDelta = (commandCategoryOrder[leftItem.category] ?? 9) - (commandCategoryOrder[rightItem.category] ?? 9);
		if (categoryDelta !== 0) return categoryDelta;
		return commandGroupInfo(left, groups.get(left)).label.localeCompare(
			commandGroupInfo(right, groups.get(right)).label,
			"zh-CN",
		);
	});
	if (commandCatalogState.filter !== "all" && !groups.has(commandCatalogState.filter)) {
		commandCatalogState.filter = "all";
	}
	select.innerHTML = '<option value="all" data-i18n="console.helpAllSources">全部来源</option>' + orderedKeys.map((key) => {
		const items = groups.get(key);
		const info = commandGroupInfo(key, items);
		const suffix = info.badge ? ` · ${info.badge}` : "";
		return `<option value="${escapeHtml(key)}">${escapeHtml(info.label + suffix)}（${items.length}）</option>`;
	}).join("");
	select.value = commandCatalogState.filter;
}

function renderCommandCatalog() {
	const target = $("#command-catalog");
	if (!target) return;
	const query = commandCatalogState.query.trim().toLowerCase();
	const tokens = query ? query.split(/\s+/).filter(Boolean) : [];
	const matches = commandCatalogState.items.filter((item) => {
		if (commandCatalogState.filter !== "all" && commandGroupKey(item) !== commandCatalogState.filter) {
			return false;
		}
		if (!tokens.length) return true;
		const haystack = [
			item.command,
			item.description,
			item.owner,
			item.pluginId,
			item.pluginName,
			item.category,
			...(item.aliases || []),
		].join(" ").toLowerCase();
		return tokens.every((token) => haystack.includes(token));
	});
	const grouped = new Map();
	for (const item of matches) {
		const key = commandGroupKey(item);
		if (!grouped.has(key)) grouped.set(key, []);
		grouped.get(key).push(item);
	}
	const orderedKeys = [...grouped.keys()].sort((left, right) => {
		const leftItem = grouped.get(left)[0];
		const rightItem = grouped.get(right)[0];
		const categoryDelta = (commandCategoryOrder[leftItem.category] ?? 9) - (commandCategoryOrder[rightItem.category] ?? 9);
		if (categoryDelta !== 0) return categoryDelta;
		return commandGroupInfo(left, grouped.get(left)).label.localeCompare(
			commandGroupInfo(right, grouped.get(right)).label,
			"zh-CN",
		);
	});
	const total = commandCatalogState.items.length;
	const countLabel = $("#command-catalog-count");
	if (countLabel) {
		countLabel.textContent = matches.length === total
			? `${total} 条命令`
			: `${matches.length} / ${total} 条命令`;
	}
	if (!orderedKeys.length) {
		target.innerHTML = `<div class="empty command-catalog-empty">${total ? "没有匹配的命令" : "暂无可用的控制台命令"}</div>`;
		return;
	}
	target.innerHTML = orderedKeys.map((key) => {
		const items = grouped.get(key);
		const info = commandGroupInfo(key, items);
		const open = Boolean(query) || !commandCatalogState.collapsed.has(key);
		const chips = [...items]
			.sort((left, right) => left.command.localeCompare(right.command, "zh-CN", { sensitivity: "base" }))
			.map((item) => `
				<button class="command-chip" type="button" data-command="${escapeHtml(item.command)}" title="${escapeHtml(item.description)}">
					<code>${escapeHtml(item.command)}</code>
					<span>${escapeHtml(item.description)}</span>
					${(item.aliases || []).length ? `<small class="command-chip-aliases">别名：${escapeHtml(item.aliases.join("、"))}</small>` : ""}
				</button>
			`).join("");
		return `
			<details class="command-group" data-command-group="${escapeHtml(key)}" ${open ? "open" : ""}>
				<summary class="command-group-head">
					<span class="command-group-title">${escapeHtml(info.label)}</span>
					${info.badge ? `<span class="command-group-badge">${escapeHtml(info.badge)}</span>` : ""}
					<span class="command-group-count">${items.length}</span>
				</summary>
				<div class="command-group-items">${chips}</div>
			</details>
		`;
	}).join("");
	$$("#command-catalog details.command-group").forEach((details) => {
		details.addEventListener("toggle", () => {
			const key = details.dataset.commandGroup;
			if (!key || commandCatalogState.query.trim()) return;
			if (details.open) commandCatalogState.collapsed.delete(key);
			else commandCatalogState.collapsed.add(key);
		});
	});
}

async function loadCommandCatalog() {
	if (commandCatalogState.loading) return;
	commandCatalogState.loading = true;
	const requestId = ++commandCatalogState.requestId;
	try {
		const catalog = await api("/api/v1/commands/catalog");
		if (requestId !== commandCatalogState.requestId) return;
		const nextItems = normalizeCommandCatalog(catalog);
		const nextSignature = JSON.stringify(nextItems);
		commandCatalogState.loaded = true;
		if (nextSignature === commandCatalogState.signature) return;
		commandCatalogState.items = nextItems;
		commandCatalogState.signature = nextSignature;
		$("#command-suggestions").innerHTML = commandCatalogState.items.map((item) =>
			`<option value="${escapeHtml(item.command)}">${escapeHtml(item.description)}</option>`
		).join("");
		syncCommandCatalogFilters();
		renderCommandCatalog();
	} catch (error) {
		if (requestId !== commandCatalogState.requestId) return;
		if (!commandCatalogState.loaded) {
			const target = $("#command-catalog");
			if (target) target.innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
			notify(error.message, true);
		}
	} finally {
		if (requestId === commandCatalogState.requestId) {
			commandCatalogState.loading = false;
		}
	}
}

const globalSearchScopeAliases = new Map(Object.entries({
	pages: "pages",
	page: "pages",
	feature: "pages",
	"功能": "pages",
	"页面": "pages",
	settings: "pages",
	"设置": "pages",
	servers: "servers",
	server: "servers",
	instances: "servers",
	instance: "servers",
	"服务器": "servers",
	"实例": "servers",
	config: "config",
	"配置": "config",
	players: "players",
	player: "players",
	"玩家": "players",
	permissions: "permissions",
	permission: "permissions",
	"权限": "permissions",
	worlds: "worlds",
	world: "worlds",
	saves: "worlds",
	"世界": "worlds",
	"存档": "worlds",
	backups: "backups",
	backup: "backups",
	snapshots: "backups",
	"备份": "backups",
	mods: "mods",
	mod: "mods",
	"模组": "mods",
	plugins: "plugins",
	plugin: "plugins",
	"插件": "plugins",
	commands: "commands",
	command: "commands",
	"命令": "commands",
}));

const globalSearchGroupTitles = {
	pages: "页面与设置",
	servers: "服务器与实例",
	config: "服务器配置",
	players: "玩家",
	permissions: "MCDR 权限",
	worlds: "存档与世界",
	backups: "备份快照",
	mods: "Fabric Mod",
	plugins: "MCDR 插件",
	commands: "命令",
};

function globalSearchFeatureEntries() {
	const entries = [
		["overview", "layout-dashboard", ["概览", "首页", "状态", "仪表盘", "overview", "dashboard"]],
		["instances", "server", ["实例", "服务器", "监控", "新建", "迁移", "instances"]],
		["instance-manage", "sliders-horizontal", ["实例管理", "配置", "端口", "启动参数", "instance", "manage"]],
		["sync", "arrow-left-right", ["同步", "跨实例", "地图", "快照", "定时同步", "sync"]],
		["messages", "mail", ["消息", "邮件", "通知", "messages"]],
		["console", "terminal", ["控制台", "命令", "日志", "终端", "console"]],
		["backups", "archive-restore", ["备份", "快照", "恢复", "定时备份", "pb", "backups"]],
		["database", "database", ["数据库", "校验", "维护", "database"]],
		["players", "users", ["玩家", "白名单", "op", "封禁", "正版", "players"]],
		["permissions", "shield-check", ["权限", "mcdr", "permission", "permissions"]],
		["plugins", "blocks", ["插件", "mcdr", "plugin", "plugins"]],
		["mods", "package", ["mod", "fabric", "模组", "mods"]],
		["audit", "scroll-text", ["审计", "命令记录", "日志", "audit"]],
		["settings", "settings", ["设置", "系统", "配置", "settings"]],
	];
	const settings = [
		["localization", "languages", ["语言", "本地化", "language", "locale"]],
		["appearance", "palette", ["外观", "主题", "动画", "背景", "appearance", "theme"]],
		["updates", "refresh-cw", ["更新", "版本", "发布", "update"]],
		["service", "power-off", ["控制中心", "服务", "重启", "关闭", "service"]],
		["velocity", "route", ["velocity", "代理", "proxy"]],
		["accounts", "shield-check", ["用户", "公钥", "ssh", "账号", "登录", "accounts"]],
	];
	const results = [];
	for (const [view, icon, keywords] of entries) {
		const nav = document.querySelector(`.nav-item[data-view="${view}"]`);
		if (nav?.classList.contains("hidden")) continue;
		const title = t(`globalSearch.feature.${view}.title`, null, viewTitles[view] || view);
		const subtitle = t(`globalSearch.feature.${view}.subtitle`, null, "");
		results.push({
			id: `page:${view}`,
			type: "page",
			group: "pages",
			title,
			subtitle,
			badge: t("globalSearch.badge.page", null, "页面"),
			icon,
			keywords,
			action: { kind: "navigate", view },
		});
	}
	for (const [tab, icon, keywords] of settings) {
		const control = document.querySelector(`.settings-nav-item[data-settings-tab="${tab}"]`);
		if (control?.classList.contains("hidden") || control?.closest(".hidden")) continue;
		const title = t(`globalSearch.feature.${tab}.title`, null, tab);
		const subtitle = t(`globalSearch.feature.${tab}.subtitle`, null, "");
		results.push({
			id: `settings:${tab}`,
			type: "setting",
			group: "pages",
			title,
			subtitle,
			badge: t("globalSearch.badge.setting", null, "设置"),
			icon,
			keywords: [...keywords, "设置", title],
			action: { kind: "settings", tab },
		});
	}
	results.push({
		id: "action:guide",
		type: "page",
		group: "pages",
		title: t("globalSearch.feature.guide.title", null, "使用说明"),
		subtitle: t("globalSearch.feature.guide.subtitle", null, ""),
		badge: t("globalSearch.badge.guide", null, "说明"),
		icon: "book-open",
		keywords: ["使用说明", "帮助", "指南", "文档", "guide", "help"],
		action: { kind: "guide" },
	});
	return results;
}

function parseGlobalSearchInput(raw) {
	let value = String(raw ?? "").trim();
	let scope = "";
	if (value.startsWith(">")) {
		value = value.slice(1).trim();
		if (value) {
			const space = value.indexOf(" ");
			const first = (space < 0 ? value : value.slice(0, space)).trim().toLowerCase();
			const mapped = globalSearchScopeAliases.get(first);
			if (mapped) {
				scope = mapped;
				value = space < 0 ? "" : value.slice(space + 1).trim();
			} else {
				scope = "commands";
			}
		}
	}
	return { scope, query: value };
}

function globalSearchTokens(query) {
	return String(query || "").trim().toLowerCase().split(/\s+/).filter(Boolean);
}

function matchesGlobalSearchTokens(entry, tokens) {
	if (!tokens.length) return true;
	const haystack = [
		entry.title,
		entry.subtitle,
		entry.badge,
		entry.instanceName,
		...(entry.keywords || []),
	].join(" ").toLowerCase();
	return tokens.every((token) => haystack.includes(token));
}

function globalSearchCommandEntries(tokens) {
	return commandCatalogState.items
		.filter((item) => {
			if (!tokens.length) return true;
			const haystack = [
				item.command,
				item.description,
				item.owner,
				item.pluginId,
				item.pluginName,
				item.category,
				...(item.aliases || []),
			].join(" ").toLowerCase();
			return tokens.every((token) => haystack.includes(token));
		})
		.slice(0, 60)
		.map((item) => ({
			id: `command:${item.command}`,
			type: "command",
			group: "commands",
			title: item.command,
			subtitle: `${item.owner} · ${item.description}`,
			badge: item.pluginName || "命令",
			icon: "terminal",
			instanceId: getActiveInstanceId(),
			instanceName: instanceById(getActiveInstanceId())?.name || "",
			keywords: [...(item.aliases || []), item.owner, item.description],
			action: { kind: "command", command: item.command, instanceId: getActiveInstanceId() },
		}));
}

function renderGlobalSearch() {
	const results = $("#global-search-results");
	const hints = $("#global-search-hints");
	if (!results) return;
	const input = $("#global-search-input");
	if (hints) hints.classList.toggle("hidden", Boolean(String(input?.value || "").trim()));
	const items = globalSearchState.items;
	if (!items.length) {
		let message = t("globalSearch.prompt", null, "输入关键词搜索页面、实例、配置、玩家、权限、存档、备份或命令。");
		if (globalSearchState.loading) message = t("globalSearch.loading", null, "正在搜索...");
		else if (String(input?.value || "").trim()) {
			message = globalSearchState.scope
				? t(
					"globalSearch.scopeNoResults",
					{ scope: globalSearchGroupsLabel(globalSearchState.scope) },
					`在「${globalSearchGroupsLabel(globalSearchState.scope)}」中没有找到匹配结果`,
				)
				: t("globalSearch.noResults", null, "没有找到匹配结果");
		}
		results.innerHTML = `<div class="command-palette-empty"><i data-lucide="${globalSearchState.loading ? "loader-circle" : "search"}"></i><span>${escapeHtml(message)}</span></div>`;
		renderIcons();
		return;
	}
	const groups = new Map();
	items.forEach((item, index) => {
		const group = item.group || "pages";
		if (!groups.has(group)) groups.set(group, []);
		groups.get(group).push({ item, index });
	});
	const safeIndex = Math.max(0, Math.min(globalSearchState.selectedIndex, items.length - 1));
	globalSearchState.selectedIndex = safeIndex;
	results.innerHTML = [...groups.entries()].map(([group, entries]) => `
		<section class="command-palette-group" data-global-search-group="${escapeHtml(group)}">
			<div class="command-palette-group-title">${escapeHtml(t(`globalSearch.group.${group}`, null, globalSearchGroupTitles[group] || group))}</div>
			${entries.map(({ item, index }) => `
				<button class="command-palette-item" type="button" role="option"
					data-global-search-index="${index}"
					aria-selected="${index === safeIndex ? "true" : "false"}">
					<span class="command-palette-item-icon"><i data-lucide="${escapeHtml(item.icon || "search")}"></i></span>
					<span class="command-palette-item-copy">
						<strong>${escapeHtml(item.title || "")}</strong>
						<small>${escapeHtml(item.subtitle || "")}</small>
					</span>
					${item.badge ? `<span class="command-palette-item-badge">${escapeHtml(item.badge)}</span>` : ""}
				</button>
			`).join("")}
		</section>
	`).join("");
	renderIcons();
	results.querySelector(`[data-global-search-index="${safeIndex}"]`)?.scrollIntoView({ block: "nearest" });
}

function globalSearchGroupsLabel(scope) {
	return t(`globalSearch.group.${scope}`, null, globalSearchGroupTitles[scope] || scope || "全局");
}

async function refreshGlobalSearch() {
	const raw = $("#global-search-input")?.value || "";
	const parsed = parseGlobalSearchInput(raw);
	globalSearchState.scope = parsed.scope;
	const tokens = globalSearchTokens(parsed.query);
	const requestId = ++globalSearchState.requestId;
	const features = globalSearchFeatureEntries();
	const includePages = parsed.scope === "" || parsed.scope === "pages";
	const includeCommands = parsed.scope === "" || parsed.scope === "commands";
	const localPages = includePages
		? features.filter((entry) => matchesGlobalSearchTokens(entry, tokens))
		: [];
	let localCommands = includeCommands && commandCatalogState.loaded && (parsed.query || parsed.scope === "commands")
		? globalSearchCommandEntries(tokens)
		: [];
	const backendScopes = new Set(["servers", "config", "players", "permissions", "worlds", "backups", "mods", "plugins"]);
	const shouldQueryBackend = Boolean(parsed.query) && (
		backendScopes.has(parsed.scope) || parsed.scope === ""
	);

	if (includeCommands
			&& !commandCatalogState.loaded
			&& !commandCatalogState.loading
			&& !globalSearchState.commandCatalogRequested
			&& (parsed.query || parsed.scope === "commands")) {
		globalSearchState.commandCatalogRequested = true;
		loadCommandCatalog().then(() => {
			if (globalSearchState.open) refreshGlobalSearch();
		});
	}

	// Show local results immediately, then merge backend search results.
	let backendItems = [];
	if (shouldQueryBackend) {
		globalSearchState.loading = true;
		globalSearchState.items = [...localPages, ...localCommands];
		renderGlobalSearch();
		try {
			const params = new URLSearchParams({
				q: parsed.query,
				scope: parsed.scope || "",
				limit: "80",
			});
			const payload = await api(`/api/v1/search?${params.toString()}`);
			if (requestId !== globalSearchState.requestId || !globalSearchState.open) return;
			backendItems = Array.isArray(payload.items) ? payload.items : [];
		} catch (error) {
			if (requestId !== globalSearchState.requestId) return;
			notify(error.message || "全局搜索失败", true);
		} finally {
			if (requestId === globalSearchState.requestId) {
				globalSearchState.loading = false;
			}
		}
	}
	if (requestId !== globalSearchState.requestId || !globalSearchState.open) return;
	localCommands = includeCommands && commandCatalogState.loaded && (parsed.query || parsed.scope === "commands")
		? globalSearchCommandEntries(tokens)
		: [];
	globalSearchState.items = [...localPages, ...backendItems, ...localCommands].slice(0, 120);
	globalSearchState.selectedIndex = 0;
	renderGlobalSearch();
}

function openGlobalSearch() {
	const dialog = $("#global-search-dialog");
	const input = $("#global-search-input");
	if (!dialog) return;
	if (dialog._primeCancelClose) dialog._primeCancelClose();
	dialog.classList.remove("dialog-closing");
	delete dialog.dataset.closing;
	globalSearchState.open = true;
	globalSearchState.query = "";
	globalSearchState.scope = "";
	globalSearchState.items = [];
	globalSearchState.selectedIndex = 0;
	globalSearchState.commandCatalogRequested = false;
	if (input) input.value = "";
	if (!dialog.open) dialog.showModal();
	renderGlobalSearch();
	refreshGlobalSearch();
	setTimeout(() => input?.focus(), 0);
}

function closeGlobalSearch() {
	const dialog = $("#global-search-dialog");
	globalSearchState.open = false;
	globalSearchState.loading = false;
	if (dialog?.open) closeDialog(dialog);
}

async function executeGlobalSearchItem(index) {
	const item = globalSearchState.items[index];
	if (!item) return;
	const action = item.action || {};
	closeGlobalSearch();
	if (action.kind === "command" || item.type === "command") {
		const command = action.command || item.title || "";
		const targetInstance = action.instanceId || item.instanceId || "";
		if (targetInstance && targetInstance !== getActiveInstanceId() && instanceById(targetInstance)) {
			await switchToInstance(targetInstance, "console");
		} else {
			setActiveView("console");
		}
		const input = $("#console-command");
		if (input) {
			input.value = command;
			updateConsoleRouteHint();
			input.focus();
		}
		notify(t("globalSearch.commandFilled", { command }, `已填入命令 ${command}，请确认后手动执行`));
		return;
	}
	if (action.kind === "guide") {
		openGuide();
		return;
	}
	if (action.kind === "settings") {
		setActiveView("settings");
		setSettingsTab(action.tab || "updates");
		return;
	}
	const targetView = action.view || "overview";
	const targetInstance = action.instanceId || item.instanceId || "";
	if (targetInstance && instanceById(targetInstance) && targetInstance !== getActiveInstanceId()) {
		await switchToInstance(targetInstance, targetView);
	} else {
		setActiveView(targetView);
	}
	if ((targetView === "instances" || targetView === "instance-manage") && action.detailTab) {
		setTimeout(() => {
			setInstanceDetailTab(action.detailTab);
			$("#instance-detail-panel")?.scrollIntoView({ behavior: "smooth", block: "start" });
		}, 60);
	}
	if (targetView === "permissions" && action.query && action.query !== "default") {
		const input = $("#permission-player");
		if (input && !input.value.trim()) input.value = action.query;
	}
	if (targetView === "backups" && action.query) {
		notify(t("globalSearch.backupOpened", { query: action.query }, `已打开备份页面，查找 ${action.query}`));
	}
}

const CONSOLE_MAX_RENDERED_LINES = 2000;
const CONSOLE_FOLLOW_THRESHOLD = 36;

function resetConsoleRenderState() {
	consoleRenderState = { mcdr: { lines: [] }, minecraft: { lines: [] } };
	consoleViewportState = {
		mcdr: { follow: true, scrollTop: 0, unread: 0 },
		minecraft: { follow: true, scrollTop: 0, unread: 0 },
	};
	consoleRenderedSource = "";
}

function stripConsoleTerminalSequences(value) {
	return String(value ?? "")
		.replace(/\u001B\][^\u0007]*(?:\u0007|\u001B\\)/g, "")
		.replace(/\u001B\[[0-?]*[ -/]*[@-~]/g, "")
		.replace(/\u001B[@-Z\\-_]/g, "")
		.replace(/\r/g, "")
		.replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g, "");
}

function createConsoleLineElement(line) {
	const node = document.createElement("div");
	node.className = line ? "console-line" : "console-line console-line-empty";
	if (line) node.textContent = line;
	return node;
}

function createConsolePlaceholder(text) {
	const node = document.createElement("div");
	node.className = "console-placeholder";
	node.textContent = text;
	return node;
}

function isConsoleNearBottom(output) {
	return output.scrollHeight - output.scrollTop - output.clientHeight <= CONSOLE_FOLLOW_THRESHOLD;
}

function consoleSelectionInside(output) {
	const selection = window.getSelection?.();
	if (!selection || selection.isCollapsed || !selection.rangeCount) return false;
	return output.contains(selection.anchorNode) || output.contains(selection.focusNode);
}

function findConsoleOverlap(previousLines, nextLines) {
	const maxLength = Math.min(previousLines.length, nextLines.length);
	if (!maxLength) return { start: previousLines.length, length: 0 };
	if (previousLines[0] === nextLines[0]) {
		let length = 0;
		while (length < maxLength && previousLines[length] === nextLines[length]) {
			length += 1;
		}
		return { start: 0, length };
	}
	const firstNextLine = nextLines[0];
	let attempts = 0;
	for (let start = 1; start < previousLines.length; start += 1) {
		if (previousLines[start] !== firstNextLine) continue;
		attempts += 1;
		if (attempts > 256) break;
		const available = Math.min(previousLines.length - start, nextLines.length);
		if (available <= 0) break;
		let length = 0;
		while (length < available && previousLines[start + length] === nextLines[length]) {
			length += 1;
		}
		if (length === available) return { start, length };
	}
	return { start: previousLines.length, length: 0 };
}

function updateConsoleJumpButton() {
	const button = $("#console-jump-latest");
	const label = $("#console-jump-label");
	if (!button || !label) return;
	const output = $("#console-output");
	const state = consoleViewportState[consoleSource] || { follow: true, unread: 0 };
	const nearBottom = output ? isConsoleNearBottom(output) : true;
	const visible = state.unread > 0 || (!state.follow && !nearBottom);
	button.classList.toggle("hidden", !visible);
	if (state.unread > 0) {
		label.dataset.i18n = "console.newOutput";
		label.dataset.i18nVars = JSON.stringify({ count: state.unread });
		label.textContent = t("console.newOutput", { count: state.unread }, `新输出 (${state.unread})`);
	} else {
		label.dataset.i18n = "console.jumpLatest";
		delete label.dataset.i18nVars;
		label.textContent = t("console.jumpLatest", null, "回到最新");
	}
}

function scrollConsoleToBottom(source = consoleSource, smooth = false) {
	const output = $("#console-output");
	const state = consoleViewportState[source] || (consoleViewportState[source] = {
		follow: true,
		scrollTop: 0,
		unread: 0,
	});
	state.follow = true;
	state.unread = 0;
	if (output && output.dataset.source === source) {
		const reduceMotion = window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches;
		if (smooth && !reduceMotion) {
			output.scrollTo({ top: output.scrollHeight, behavior: "smooth" });
		} else {
			output.scrollTop = output.scrollHeight;
			state.scrollTop = output.scrollTop;
		}
	}
	updateConsoleJumpButton();
}

function captureConsoleViewport(source) {
	const output = $("#console-output");
	if (!output || consoleRenderedSource !== source) return;
	const state = consoleViewportState[source] || (consoleViewportState[source] = {
		follow: true,
		scrollTop: 0,
		unread: 0,
	});
	state.scrollTop = output.scrollTop;
	state.follow = isConsoleNearBottom(output);
	if (state.follow) state.unread = 0;
}

function renderConsole() {
	const output = $("#console-output");
	if (!output) return;
	const targetSource = consoleSource;
	const state = consoleViewportState[targetSource] || (consoleViewportState[targetSource] = {
		follow: true,
		scrollTop: 0,
		unread: 0,
	});
	const sourceLines = (consoleLinesBySource[targetSource] || []).slice(-CONSOLE_MAX_RENDERED_LINES);
	const nextLines = sourceLines.map(stripConsoleTerminalSequences);
	const switching = consoleRenderedSource !== targetSource;
	const selectionInside = !switching && consoleSelectionInside(output);
	if (selectionInside) state.follow = false;

	$$(".console-source-tab").forEach((tab) => {
		const active = tab.dataset.consoleSource === targetSource;
		tab.classList.toggle("active", active);
		tab.setAttribute("aria-selected", active ? "true" : "false");
	});
	updateConsoleCounts();
	output.dataset.source = targetSource;

	if (!nextLines.length) {
		const placeholder = targetSource === "minecraft"
			? t("console.minecraftEmpty", null, "Minecraft 服务端暂无控制台输出")
			: t("console.mcdrEmpty", null, "MCDR 控制台暂无日志");
		output.replaceChildren(createConsolePlaceholder(placeholder));
		consoleRenderState[targetSource] = { lines: [] };
		consoleRenderedSource = targetSource;
		state.follow = true;
		state.scrollTop = 0;
		state.unread = 0;
		updateConsoleJumpButton();
		return;
	}

	const previous = consoleRenderState[targetSource] || { lines: [] };
	let appendedCount = 0;
	let removedAbove = 0;
	const rebuild = () => {
		const fragment = document.createDocumentFragment();
		for (const line of nextLines) fragment.appendChild(createConsoleLineElement(line));
		output.replaceChildren(fragment);
		appendedCount = nextLines.length;
	};

	if (switching || !previous.lines.length || output.querySelector(".console-placeholder")) {
		rebuild();
	} else {
		const overlap = findConsoleOverlap(previous.lines, nextLines);
		if (!overlap.length) {
			rebuild();
		} else {
			const removeBefore = overlap.start;
			const removeAfter = previous.lines.length - (overlap.start + overlap.length);
			const previousScrollTop = output.scrollTop;
			let anchorNode = null;
			let anchorTopBefore = 0;
			if (removeBefore > 0) {
				anchorNode = output.children[removeBefore] || null;
				anchorTopBefore = anchorNode ? anchorNode.offsetTop : 0;
				for (let index = 0; index < removeBefore; index += 1) {
					output.firstElementChild?.remove();
				}
			}
			if (anchorNode) {
				removedAbove = Math.max(0, anchorTopBefore - anchorNode.offsetTop);
			}
			if (removeAfter > 0) {
				for (let index = 0; index < removeAfter; index += 1) {
					output.lastElementChild?.remove();
				}
			}
			const tailStart = overlap.length;
			appendedCount = Math.max(0, nextLines.length - tailStart);
			if (appendedCount > 0) {
				const fragment = document.createDocumentFragment();
				for (const line of nextLines.slice(tailStart)) {
					fragment.appendChild(createConsoleLineElement(line));
				}
				output.appendChild(fragment);
			}
			if (!state.follow) {
				output.scrollTop = Math.max(0, previousScrollTop - removedAbove);
			}
		}
	}

	consoleRenderState[targetSource] = { lines: nextLines };
	consoleRenderedSource = targetSource;

	if (state.follow) {
		output.scrollTop = output.scrollHeight;
		state.scrollTop = output.scrollTop;
		state.unread = 0;
	} else {
		if (switching) {
			const maxScrollTop = Math.max(0, output.scrollHeight - output.clientHeight);
			output.scrollTop = Math.min(Math.max(0, state.scrollTop), maxScrollTop);
		}
		if (!switching && !selectionInside && appendedCount > 0) {
			state.unread += appendedCount;
		}
	}
	updateConsoleJumpButton();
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
	captureConsoleViewport(consoleSource);
	consoleSource = source;
	renderConsole();
	loadLogs();
}

function clearConsoleOutput() {
	const lines = consoleLinesBySource[consoleSource] || [];
	consoleClearMarkers[consoleSource] = lines.at(-1) || null;
	consoleLinesBySource[consoleSource] = [];
	consoleRenderState[consoleSource] = { lines: [] };
	consoleViewportState[consoleSource] = { follow: true, scrollTop: 0, unread: 0 };
	closeConsoleContextMenu();
	renderConsole();
}

function selectedConsoleText(output = $("#console-output")) {
	if (!output || !consoleSelectionInside(output)) return "";
	return window.getSelection()?.toString() || "";
}

function selectAllConsoleOutput() {
	const output = $("#console-output");
	if (!output || !output.children.length) return;
	closeConsoleContextMenu();
	const range = document.createRange();
	range.selectNodeContents(output);
	const selection = window.getSelection();
	if (!selection) return;
	selection.removeAllRanges();
	selection.addRange(range);
	output.focus({ preventScroll: true });
}

async function copyConsoleSelection(text = selectedConsoleText()) {
	if (!text) return false;
	try {
		await writeClipboardText(text);
		notify(t("console.copySelectionSuccess", null, "已复制选中文本"));
		return true;
	} catch {
		notify(t("console.copyFailed", null, "复制失败，请手动选择文本复制"), true);
		return false;
	}
}

async function copyAllConsoleText() {
	const text = (consoleLinesBySource[consoleSource] || [])
		.map(stripConsoleTerminalSequences)
		.join("\n");
	if (!text) {
		notify(t("console.nothingToCopy", null, "当前没有可复制的日志"), true);
		return;
	}
	try {
		await writeClipboardText(text);
		notify(t("console.copyAllSuccess", null, "已复制全部控制台日志"));
	} catch {
		notify(t("console.copyFailed", null, "复制失败，请手动选择文本复制"), true);
	}
}

async function pasteClipboardIntoConsoleInput() {
	const input = $("#console-command");
	if (!input) return;
	let text = "";
	try {
		text = await readClipboardText();
	} catch {
		input.focus();
		notify(t("console.pasteUnavailable", null, "浏览器未允许读取剪贴板，请在输入框按 Ctrl+V"), true);
		return;
	}
	text = String(text || "").replace(/\r?\n/g, " ");
	const start = input.selectionStart ?? input.value.length;
	const end = input.selectionEnd ?? start;
	input.value = `${input.value.slice(0, start)}${text}${input.value.slice(end)}`;
	const cursor = start + text.length;
	input.focus();
	input.setSelectionRange(cursor, cursor);
	updateConsoleRouteHint();
}

function closeConsoleContextMenu() {
	const menu = $("#console-context-menu");
	if (!menu) return;
	menu.classList.add("hidden");
	consoleContextSelection = "";
}

function updateConsoleContextMenuState() {
	const copy = $("#console-menu-copy");
	const copyAll = $("#console-menu-copy-all");
	const selectAll = $("#console-menu-select-all");
	const jump = $("#console-menu-jump");
	const clear = $("#console-menu-clear");
	const hasLines = (consoleLinesBySource[consoleSource] || []).length > 0;
	const state = consoleViewportState[consoleSource] || { follow: true };
	if (copy) copy.disabled = !consoleContextSelection;
	if (copyAll) copyAll.disabled = !hasLines;
	if (selectAll) selectAll.disabled = !hasLines;
	if (jump) jump.disabled = Boolean(state.follow && !state.unread);
	if (clear) clear.disabled = !hasLines;
}

function openConsoleContextMenu(clientX, clientY) {
	const menu = $("#console-context-menu");
	if (!menu) return;
	consoleContextSelection = selectedConsoleText();
	menu.style.left = "0px";
	menu.style.top = "0px";
	menu.classList.remove("hidden");
	updateConsoleContextMenuState();
	const rect = menu.getBoundingClientRect();
	const left = Math.min(Math.max(8, clientX), Math.max(8, window.innerWidth - rect.width - 8));
	const top = Math.min(Math.max(8, clientY), Math.max(8, window.innerHeight - rect.height - 8));
	menu.style.left = `${left}px`;
	menu.style.top = `${top}px`;
}

function openCommandHelpDialog() {
	const dialog = $("#command-help-dialog");
	if (!dialog) return;
	closeConsoleContextMenu();
	if (!dialog.open) dialog.showModal();
	loadCommandCatalog();
	loadRconStatus();
	window.setTimeout(() => {
		if (!dialog.open) return;
		const search = $("#command-catalog-search");
		search?.focus();
	}, 80);
}

function populateAuditInstanceFilter() {
	const select = $("#audit-instance-filter");
	if (!select) return;
	if (!instanceState.supported) {
		select.innerHTML = '<option value="all">当前实例</option>';
		select.disabled = true;
		return;
	}
	select.disabled = false;
	const current = select.value || "all";
	const options = [["all", "全部实例"], ...instanceState.items.map((item) => [
		item.id,
		`${item.primary ? "主服 · " : ""}${item.name} (${item.id})`,
	])];
	select.innerHTML = options.map(([value, label]) => (
		`<option value="${escapeHtml(value)}">${escapeHtml(label)}</option>`
	)).join("");
	select.value = options.some(([value]) => value === current) ? current : "all";
}

function renderAuditInstanceStats(instances) {
	const target = $("#audit-instance-stats");
	if (!target) return;
	if (!Array.isArray(instances) || !instances.length) {
		target.innerHTML = "";
		return;
	}
	target.innerHTML = instances.map((item) => `
		<button class="audit-instance-stat ${item.available ? "" : "unavailable"}" type="button" data-audit-instance="${escapeHtml(item.id)}">
			<span class="status-dot ${item.available ? "online" : "offline"}"></span>
			<span>
				<strong>${escapeHtml(item.name)} ${item.primary ? '<span class="tag success">主服</span>' : ""}</strong>
				<small>${item.available
					? `总数 ${item.total} · 当前显示 ${item.shown}`
					: `不可用：${escapeHtml(item.error || "MCDR 审计服务未就绪")}`
				}</small>
			</span>
		</button>
	`).join("");
}

function filterSingleInstanceAuditEvents(events, filters) {
	const query = String(filters.q || "").trim().toLowerCase();
	const actor = String(filters.actor || "").trim().toLowerCase();
	return events.filter((event) => {
		if (filters.category && String(event.category || "").toLowerCase() !== filters.category.toLowerCase()) return false;
		if (actor && !String(event.actor || "").toLowerCase().includes(actor)) return false;
		if (query) {
			const haystack = `${event.command || ""} ${event.actor || ""} ${event.source || ""}`.toLowerCase();
			if (!haystack.includes(query)) return false;
		}
		return true;
	});
}

async function loadAudit() {
	const tbody = $("#audit-rows");
	populateAuditInstanceFilter();
	const filters = {
		instance: $("#audit-instance-filter")?.value || "all",
		category: $("#audit-category-filter")?.value || "",
		q: $("#audit-search")?.value.trim() || "",
	};
	try {
		let payload;
		let events;
		if (instanceState.supported) {
			const params = new URLSearchParams({ limit: "500" });
			if (filters.instance !== "all") params.set("instance", filters.instance);
			if (filters.category) params.set("category", filters.category);
			if (filters.q) params.set("q", filters.q);
			payload = await api(`/api/v1/control/audit/events?${params.toString()}`);
			events = Array.isArray(payload.events) ? payload.events : [];
		} else {
			payload = await api("/api/v1/audit/events");
			events = filterSingleInstanceAuditEvents(payload.events || [], filters);
		}
		const categoryLabels = {
			prime_backup: "PB 备份",
			mcdr: "MCDR",
			player_control: "玩家控制",
			server: "服务器",
		};
		const instances = Array.isArray(payload.instances) ? payload.instances : [];
		const metricRows = instanceState.supported
			? [
				["当前显示", events.length, "筛选后记录"],
				["多服总记录", payload.total ?? events.length, "command-audit.sqlite3"],
				["可用实例", `${payload.availableInstances ?? 0} / ${instances.length || instanceState.items.length}`, "MCDR 审计在线"],
				["保留上限", 5000, "每实例独立保留"],
			]
			: [
				["当前记录", events.length, "command-audit.sqlite3"],
				["数据库总数", payload.total ?? events.length, "command-audit.sqlite3"],
				["保留上限", payload.retention ?? 5000, "自动覆盖旧记录"],
			];
		$("#audit-metrics").innerHTML = metricRows.map(([label, value, note]) => `
			<div class="metric"><span>${escapeHtml(label)}</span><strong>${escapeHtml(value)}</strong><small>${escapeHtml(note)}</small></div>
		`).join("");
		renderAuditInstanceStats(instances);
		if (!events.length) {
			tbody.innerHTML = '<tr><td colspan="8" class="empty">当前筛选条件下还没有重要命令记录</td></tr>';
			return;
		}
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
					<td><strong>${escapeHtml(event.instanceName || "当前实例")}</strong>${event.primary ? ' <span class="tag success">主服</span>' : ""}<small>${escapeHtml(event.instanceId || "")}</small></td>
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
		renderAuditInstanceStats([]);
		tbody.innerHTML = `<tr><td colspan="8" class="empty">${escapeHtml(error.message)}</td></tr>`;
	}
}

async function loadPlayers() {
	try {
		const data = await api("/api/v1/players");
		const editable = Boolean(data.editable ?? data.mcdrOnline);
		playerAccessState = {
			editable,
			serverOnline: Boolean(data.serverOnline),
		};
		renderPlayerAccessMode(data);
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
					<button class="button secondary player-action" data-action="op" data-player="${escapeHtml(identity.name)}" ${editable && data.serverOnline ? "" : "disabled"}>OP</button>
					<button class="button secondary player-action" data-action="gamemode" data-player="${escapeHtml(identity.name)}" ${editable && data.serverOnline ? "" : "disabled"}>游戏模式</button>
					<button class="button secondary player-action" data-action="whitelist_add" data-player="${escapeHtml(identity.name)}" ${editable ? "" : "disabled"}>加入白名单</button>
					<button class="button secondary player-action" data-action="kick" data-player="${escapeHtml(identity.name)}" ${editable && data.serverOnline ? "" : "disabled"}>踢出</button>
					<button class="button danger player-action" data-action="ban" data-player="${escapeHtml(identity.name)}" ${editable && data.serverOnline ? "" : "disabled"}>封禁</button>
				</div>
			</div>
		`).join("") : '<div class="empty">当前没有在线玩家</div>';

		renderEntityList("#whitelist-list", data.whitelist, "whitelist_remove", "白名单为空", editable);
		renderEntityList("#operator-list", data.operators, "deop", "没有 OP", editable);
		renderEntityList("#ban-list", data.bannedPlayers, "pardon", "没有封禁玩家", editable);
		applyPlayerEditability();
	} catch (error) {
		playerAccessState.editable = false;
		renderPlayerAccessMode({ editable: false, offlineSnapshot: true });
		applyPlayerEditability();
		notify(error.message, true);
	}
}

function renderPlayerAccessMode(data) {
	const mode = $("#players-access-mode");
	const note = $("#players-access-note");
	if (mode) {
		mode.textContent = data.editable ? "可编辑" : "只读";
		mode.className = `tag ${data.editable ? "success" : "warning"}`;
	}
	if (note) {
		note.textContent = data.editable
			? "当前实例已运行，编辑后会立即写入或通过服务器命令生效。"
			: "当前实例未运行，以下为离线配置快照，仅可查看；启动实例后才能修改。";
	}
}

function applyPlayerEditability() {
	const editable = playerAccessState.editable;
	const toggleOnline = $("#toggle-online-mode");
	const toggleWhitelist = $("#toggle-whitelist");
	if (toggleOnline) toggleOnline.disabled = !editable;
	if (toggleWhitelist) toggleWhitelist.disabled = !editable;
	const addForm = $("#whitelist-add-form");
	addForm?.querySelectorAll("input, button").forEach((control) => {
		control.disabled = !editable;
	});
	$$(".player-action").forEach((button) => {
		if (!editable) button.disabled = true;
	});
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

function renderEntityList(selector, entries, removeAction, emptyText, editable = false) {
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
					<button class="button secondary player-action" data-action="${escapeHtml(removeAction)}" data-player="${escapeHtml(name)}" ${editable ? "" : "disabled"}>移除</button>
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
	if (!playerAccessState.editable) {
		notify("当前实例未运行，玩家配置为只读模式；启动实例后才能修改", true);
		return;
	}
	try {
		await post("/api/v1/players/action", { action, player, ...extra });
		notify(`玩家操作已提交：${action} ${player}`);
		setTimeout(loadPlayers, 700);
	} catch (error) {
		notify(error.message, true);
	}
}

const syncTabs = ["access", "content", "world", "backup"];

function syncSourceItems() {
	return instanceState.items.filter((item) => item.enabled !== false);
}

function syncInstanceById(id) {
	return instanceState.items.find((item) => item.id === id) || null;
}

function syncTargetStateLabel(item) {
	const mcOnline = Boolean(item.minecraftOnline || item.minecraftActive || item.minecraftStarting);
	const mcdrOnline = Boolean(item.mcdrOnline);
	if (syncState.activeTab === "world") {
		if (mcOnline) return "Minecraft 运行中，需先停止";
		return mcdrOnline ? "Minecraft 已停止 · MCDR 在线" : "可同步地图";
	}
	if (syncState.activeTab === "backup") {
		if (!primeBackupEnabledFor(item)) return "未安装或未启用 PrimeBackup";
		if (mcOnline || mcdrOnline) return "实例运行中，需先停服";
		return "可导入备份快照";
	}
	if (syncState.activeTab === "content") {
		if (mcOnline || mcdrOnline) return "实例运行中，需先停止";
		return "可同步 Mod 与插件";
	}
	return mcOnline ? "Minecraft 运行中，需先停止" : "可预览同步";
}

function invalidateSyncPreview() {
	syncState.preview = null;
	const preview = $("#sync-preview");
	if (preview) {
		preview.classList.add("hidden");
		preview.innerHTML = "";
	}
	$("#sync-confirm-row")?.classList.add("hidden");
	const confirm = $("#sync-confirm");
	if (confirm) {
		confirm.checked = false;
		confirm.disabled = true;
	}
	const apply = $("#sync-apply");
	if (apply) apply.disabled = true;
}

function renderSyncSourceSelect() {
	const select = $("#sync-source-select");
	if (!select) return;
	const items = syncSourceItems();
	const preferred = syncState.sourceId || getActiveInstanceId();
	if (!items.some((item) => item.id === syncState.sourceId)) {
		syncState.sourceId = items.some((item) => item.id === preferred)
			? preferred
			: (items[0]?.id || "");
	}
	select.innerHTML = items.map((item) => `
		<option value="${escapeHtml(item.id)}">${escapeHtml(item.primary ? "主服 · " : "")}${escapeHtml(item.name)} (${escapeHtml(item.id)})</option>
	`).join("");
	select.value = syncState.sourceId;
	select.disabled = items.length === 0;
}

function renderSyncSourceMeta() {
	const target = $("#sync-source-meta");
	if (!target) return;
	if (!syncState.sourceId) {
		target.innerHTML = '<div class="empty">请选择来源实例</div>';
		return;
	}
	if (!syncState.sourceData) {
		target.textContent = "正在读取来源实例...";
		return;
	}
	const data = syncState.sourceData;
	const world = data.world || {};
	const backups = data.backupStorage || {};
	const counts = data.contentCounts || {};
	const status = world.minecraftOnline
		? "Minecraft 运行中"
		: world.mcdrOnline
			? "Minecraft 已停止 · MCDR 在线"
			: "离线";
	target.innerHTML = `
		<div><strong>${escapeHtml(data.instance?.name || syncState.sourceId)}</strong> · ${escapeHtml(status)}</div>
		<div>世界：<code>${escapeHtml(world.exists ? world.worldName : "未初始化")}</code> · 玩家 ${escapeHtml((data.players || []).length)} 名</div>
		<div>${syncSourcePrimeBackupEnabled() ? `备份：${backups.available ? `${escapeHtml(backups.total || 0)} 个` : "数据库未生成"} · ` : ""}Mod ${escapeHtml(counts.fabricMods ?? 0)} 个 · 插件 ${escapeHtml(counts.mcdrPlugins ?? 0)} 个</div>
	`;
}

function renderSyncTargets() {
	const target = $("#sync-target-list");
	if (!target) return;
	const source = syncInstanceById(syncState.sourceId);
	const items = syncSourceItems().filter((item) => item.id !== syncState.sourceId);
	syncState.targetIds = new Set(
		[...syncState.targetIds].filter((id) => items.some((item) => item.id === id)),
	);
	target.innerHTML = items.length ? items.map((item) => {
		const online = Boolean(item.minecraftOnline || item.minecraftActive || item.minecraftStarting);
		const mcdrOnline = Boolean(item.mcdrOnline);
		const dot = online ? "online" : mcdrOnline || item.agentOnline ? "starting" : "offline";
		const selected = syncState.targetIds.has(item.id);
		return `
			<label class="sync-target-card ${selected ? "selected" : ""}">
				<input type="checkbox" data-sync-target="${escapeHtml(item.id)}" ${selected ? "checked" : ""}>
				<span class="status-dot ${dot}"></span>
				<span>
					<strong>${escapeHtml(item.name)} ${item.primary ? '<span class="tag success">主服</span>' : ""}</strong>
					<small>${escapeHtml(item.id)} · ${escapeHtml(syncTargetStateLabel(item))}</small>
				</span>
			</label>
		`;
	}).join("") : '<div class="empty">没有其他可同步实例</div>';
	const summary = $("#sync-route-summary");
	if (summary) {
		summary.textContent = source
			? (syncState.targetIds.size ? `${source.name} → ${syncState.targetIds.size} 个目标` : `${source.name} · 尚未选择目标`)
			: "尚未选择";
	}
	renderSyncWorldTargetPreview();
	updateSyncBadges();
}

function filteredSyncPlayers() {
	const query = ($("#access-sync-player-search")?.value || "").trim().toLowerCase();
	const level = $("#access-sync-level-filter")?.value || "";
	return syncState.players.filter((player) => {
		if (query && !String(player.name || "").toLowerCase().includes(query)
				&& !String(player.uuid || "").toLowerCase().includes(query)) {
			return false;
		}
		if (level && String(player.mcdrPermission || "").toLowerCase() !== level) return false;
		return true;
	});
}

function renderSyncPlayers() {
	const target = $("#access-sync-player-list");
	if (!target) return;
	const players = filteredSyncPlayers();
	if (!syncState.sourceId) {
		target.innerHTML = '<div class="empty">选择来源实例后读取玩家</div>';
	} else if (!syncState.sourceData) {
		target.innerHTML = '<div class="empty">正在读取来源实例玩家...</div>';
	} else if (!players.length) {
		target.innerHTML = '<div class="empty">没有符合筛选条件的玩家</div>';
	} else {
		target.innerHTML = players.map((player) => {
			const key = String(player.name).toLowerCase();
			const selected = syncState.selectedPlayers.has(key);
			const tags = [
				player.mcdrPermission ? `<span class="tag">MCDR ${escapeHtml(player.mcdrPermission)}</span>` : "",
				player.operator ? '<span class="tag success">OP</span>' : "",
				player.whitelist ? '<span class="tag">白名单</span>' : "",
				player.banned ? '<span class="tag warning">封禁</span>' : "",
			].filter(Boolean).join("");
			return `
				<label class="access-sync-player ${selected ? "selected" : ""}">
					<input type="checkbox" data-access-sync-player="${escapeHtml(player.name)}" ${selected ? "checked" : ""}>
					<span class="access-sync-player-copy">
						<strong>${escapeHtml(player.name)}</strong>
						<small>${player.uuid ? escapeHtml(player.uuid) : "无已保存 UUID"}</small>
					</span>
					<span class="access-sync-player-tags">${tags || '<span class="tag">无额外权限</span>'}</span>
				</label>
			`;
		}).join("");
	}
	updateSyncBadges();
}

function filteredSyncBackups() {
	const query = ($("#sync-backup-search")?.value || "").trim().toLowerCase();
	if (!query) return syncState.backups;
	return syncState.backups.filter((backup) => (
		String(backup.id).includes(query)
		|| String(backup.date || "").toLowerCase().includes(query)
		|| String(backup.comment || "").toLowerCase().includes(query)
	));
}

function syncBackupTags(backup) {
	const tags = backup.tags || {};
	const items = [];
	if (tags.protected) items.push('<span class="tag success">保护</span>');
	if (tags.temporary) items.push('<span class="tag warning">临时</span>');
	if (tags.scheduled) items.push('<span class="tag">计划</span>');
	if (tags.hidden) items.push('<span class="tag">隐藏</span>');
	return items.join("");
}

function renderSyncBackups() {
	const target = $("#sync-backup-list");
	if (!target) return;
	const backups = filteredSyncBackups();
	if (!syncState.sourceId) {
		target.innerHTML = '<div class="empty">选择来源实例后读取备份快照</div>';
	} else if (!syncState.sourceData) {
		target.innerHTML = '<div class="empty">正在读取来源实例备份...</div>';
	} else if (!syncState.backups.length) {
		target.innerHTML = '<div class="empty">来源实例还没有 PrimeBackup 备份快照</div>';
	} else if (!backups.length) {
		target.innerHTML = '<div class="empty">没有符合搜索条件的备份快照</div>';
	} else {
		target.innerHTML = backups.map((backup) => {
			const key = String(backup.id);
			const selected = syncState.selectedBackups.has(key);
			return `
				<label class="sync-backup-item ${selected ? "selected" : ""}">
					<input type="checkbox" data-sync-backup="${escapeHtml(key)}" ${selected ? "checked" : ""}>
					<span class="sync-backup-copy">
						<strong>#${escapeHtml(backup.id)} · ${escapeHtml(backup.date || "未知时间")}</strong>
						<small>${escapeHtml(backup.comment || "无备注")}</small>
						<span class="sync-backup-meta">
							<span class="tag">${Number(backup.fileCount || 0).toLocaleString()} 个文件</span>
							<span class="tag">原始 ${escapeHtml(formatBytes(backup.rawSize || 0))}</span>
							<span class="tag">占用 ${escapeHtml(formatBytes(backup.storedSize || 0))}</span>
							${syncBackupTags(backup)}
						</span>
					</span>
				</label>
			`;
		}).join("");
	}
	updateSyncBadges();
}

function renderSyncWorldSource() {
	const target = $("#sync-world-source");
	if (!target) return;
	const world = syncState.sourceData?.world;
	if (!syncState.sourceId) {
		target.innerHTML = '<div class="empty">请选择来源实例</div>';
		return;
	}
	if (!syncState.sourceData) {
		target.innerHTML = '<div class="empty">正在读取来源地图...</div>';
		return;
	}
	if (!world?.exists) {
		target.innerHTML = '<div class="empty">来源实例没有可同步的世界目录</div>';
		return;
	}
	const status = world.minecraftOnline ? "运行中，需先停止" : "Minecraft 已停止";
	target.innerHTML = `
		<div class="sync-route-title">
			<span class="sync-route-icon"><i data-lucide="map"></i></span>
			<div>
				<small>来源世界</small>
				<strong>${escapeHtml(world.worldName)}</strong>
			</div>
			<span class="tag ${world.minecraftOnline ? "warning" : "success"}">${escapeHtml(status)}</span>
		</div>
		<div class="instance-storage-details">
			<div><span>相对路径</span><strong><code>${escapeHtml(displayPath(world.relativePath || "-"))}</code></strong></div>
			<div><span>文件数量</span><strong>${Number(world.fileCount || 0).toLocaleString()}</strong></div>
			<div><span>地图大小</span><strong>${escapeHtml(formatBytes(world.totalBytes || 0))}</strong></div>
			<div><span>最后修改</span><strong>${world.lastModifiedMs ? escapeHtml(new Date(world.lastModifiedMs).toLocaleString()) : "-"}</strong></div>
			<div><span>符号链接</span><strong>${Number(world.symlinkCount || 0)}</strong></div>
		</div>
	`;
	renderIcons();
}

function renderSyncWorldTargetPreview() {
	const target = $("#sync-world-target-list");
	const count = $("#sync-world-target-count");
	if (!target) return;
	const selected = [...syncState.targetIds].map(syncInstanceById).filter(Boolean);
	if (count) count.textContent = selected.length ? `已选 ${selected.length} 个目标` : "未选择目标";
	if (!selected.length) {
		target.innerHTML = '<div class="empty">请选择目标实例</div>';
		return;
	}
	target.innerHTML = selected.map((item) => {
		const mcOnline = Boolean(item.minecraftOnline || item.minecraftActive || item.minecraftStarting);
		return `
			<article class="sync-world-target ${mcOnline ? "blocked" : ""}">
				<div class="sync-world-target-head">
					<strong>${escapeHtml(item.name)} <code>${escapeHtml(item.id)}</code></strong>
					<span class="tag ${mcOnline ? "warning" : "success"}">${mcOnline ? "需先停止 Minecraft" : "可预览覆盖"}</span>
				</div>
				<small>预览后会显示目标当前地图大小；执行前会自动备份目标原地图，再写入来源地图。</small>
			</article>
		`;
	}).join("");
}

function updateSyncBadges() {
	const accessBadge = $("#access-sync-selected-badge");
	if (accessBadge) accessBadge.textContent = `已选 ${syncState.selectedPlayers.size} 名玩家`;
	const accessSummary = $("#access-sync-selected-summary");
	if (accessSummary) accessSummary.textContent = `已选 ${syncState.selectedPlayers.size} 名玩家`;
	const contentSections = $$('input[name="content-sync-section"]:checked').length;
	const contentBadge = $("#content-sync-selected-badge");
	if (contentBadge) contentBadge.textContent = contentSections ? `已选 ${contentSections} 项` : "未选择项目";
	const backupBadge = $("#sync-backup-selected-badge");
	if (backupBadge) backupBadge.textContent = `已选 ${syncState.selectedBackups.size} 个快照`;
	const backupSummary = $("#sync-backup-summary");
	if (backupSummary) backupSummary.textContent = syncState.selectedBackups.size
		? `已选 ${syncState.selectedBackups.size} 个快照`
		: "未选择快照";
}

function syncScheduleTypeLabel(type) {
	const fallback = {
		access: "玩家与权限",
		content: "Mod 与插件",
		world: "地图同步",
		backup: "备份快照",
	}[type] || type || "同步";
	return t(`sync.schedule.type.${type || "access"}`, null, fallback);
}

function syncScheduleTaskDetail(task) {
	const source = syncInstanceById(task.sourceInstanceId);
	const targets = (task.targetInstanceIds || [])
		.map((id) => syncInstanceById(id)?.name || id);
	const base = `${source?.name || task.sourceInstanceId} → ${targets.join("、") || "-"}`;
	const type = syncScheduleTypeLabel(task.type);
	if (task.type === "access") {
		const sections = (task.sections || []).map(syncSectionLabel).join("、");
		const selected = (task.selectedPlayers || []).length
			? ` · 指定 ${task.selectedPlayers.length} 名玩家`
			: "";
		return `${base} · ${type} · ${sections || "未选择项目"}${selected}`;
	}
	if (task.type === "content") {
		const sections = (task.sections || []).map(syncSectionLabel).join("、");
		return `${base} · ${type} · ${sections || "未选择项目"}`;
	}
	if (task.type === "world") return `${base} · ${type} · 覆盖前自动备份目标原地图`;
	if (task.type === "backup") {
		return task.backupSelection === "selected"
			? `${base} · ${type} · 指定快照 ${(task.backupIds || []).length} 个`
			: `${base} · ${type} · 最新 ${Number(task.backupCount || 1)} 个快照`;
	}
	return base;
}

function renderSyncSchedule() {
	const data = syncScheduleState.data;
	const stateTag = $("#sync-schedule-state");
	const operationTag = $("#sync-operation-state");
	const meta = $("#sync-schedule-meta");
	const taskList = $("#sync-schedule-task-list");
	const last = $("#sync-schedule-last");
	const runButton = $("#sync-schedule-run");
	const saveButton = $("#sync-schedule-save");
	const addButton = $("#sync-schedule-add");
	const operation = data?.operation || instanceState.operation || null;
	const busy = Boolean(data?.running || operation?.active);
	if (stateTag) {
		stateTag.textContent = data?.running
			? t("sync.schedule.running", null, "正在执行")
			: data?.enabled
				? t("sync.schedule.stateEnabled", null, "已启用")
				: t("sync.schedule.stateDisabled", null, "未启用");
		stateTag.className = `tag ${data?.running ? "warning" : data?.enabled ? "success" : ""}`;
	}
	if (operationTag) {
		operationTag.textContent = operation?.active
			? t("sync.schedule.busy", { label: operation.label || "实例操作" }, `占用中 · ${operation.label || "实例操作"}`)
			: t("sync.schedule.idle", null, "空闲");
		operationTag.className = `tag ${operation?.active ? "warning" : "success"}`;
	}
	if (meta) {
		if (!data) {
			meta.textContent = "尚未读取定时同步状态。";
		} else if (data.running) {
			const currentTask = data.currentTask || t("sync.schedule.preparing", null, "准备同步");
			meta.innerHTML = `<strong>${escapeHtml(t("sync.schedule.metaRunning", { task: currentTask }, `正在执行：${currentTask} · 期间所有实例启停、重启与重复同步操作都会被锁定。`))}</strong>`;
		} else if (data.enabled) {
			const next = data.nextRunAt ? new Date(Number(data.nextRunAt)).toLocaleString() : "-";
			const lastRun = data.lastRunAt
				? new Date(Number(data.lastRunAt)).toLocaleString()
				: t("sync.schedule.metaNever", null, "尚未执行");
			meta.innerHTML = `<strong>${escapeHtml(t("sync.schedule.metaEnabled", { interval: data.intervalMinutes }, `已启用 · 每 ${data.intervalMinutes} 分钟执行一次`))}</strong><br>${escapeHtml(t("sync.schedule.metaNext", { next }, `下次执行：${next}`))} · ${escapeHtml(t("sync.schedule.metaLast", { last: lastRun }, `上次执行：${lastRun}`))}${data.lastMessage ? ` · ${escapeHtml(data.lastMessage)}` : ""}`;
		} else {
			meta.textContent = data.lastMessage
				? `定时同步未启用 · ${data.lastMessage}`
				: t("sync.schedule.metaDisabled", null, "定时同步未启用。添加任务后可开启，控制中心会按周期自动停服、同步并恢复原本运行的实例。");
		}
	}
	if (runButton) runButton.disabled = busy || !(data?.tasks || []).some((task) => task.enabled);
	if (saveButton) saveButton.disabled = Boolean(data?.running);
	if (addButton) addButton.disabled = Boolean(data?.running);
	if (taskList) {
		const tasks = Array.isArray(syncScheduleState.tasks) ? syncScheduleState.tasks : [];
		if (!tasks.length) {
			taskList.innerHTML = '<div class="empty">尚未添加定时同步任务。先在上方选择来源、目标和数据类型，再点击“将当前配置加入计划”。</div>';
		} else {
			taskList.innerHTML = tasks.map((task) => `
				<article class="sync-schedule-task ${task.enabled === false ? "disabled" : ""}">
					<div class="sync-schedule-task-main">
						<strong>${escapeHtml(task.name || syncScheduleTypeLabel(task.type))}</strong>
						<small>${escapeHtml(syncScheduleTaskDetail(task))}</small>
					</div>
					<div class="sync-schedule-task-actions">
						<button class="button secondary compact" type="button" data-sync-schedule-toggle="${escapeHtml(task.id)}">
							${task.enabled === false ? "启用" : "暂停"}
						</button>
						<button class="button secondary compact danger-quiet" type="button" data-sync-schedule-remove="${escapeHtml(task.id)}">
							删除
						</button>
					</div>
				</article>
			`).join("");
		}
	}
	if (last) {
		const results = Array.isArray(data?.lastResults) ? data.lastResults : [];
		if (!results.length) {
			last.classList.add("hidden");
			last.innerHTML = "";
		} else {
			last.classList.remove("hidden");
			last.innerHTML = `<strong>最近一次执行结果 · ${escapeHtml(new Date(Number(data.lastCompletedAt || data.lastRunAt || Date.now())).toLocaleString())}</strong>
				<div>${results.map((item) => {
					const status = item.status === "success" ? "完成" : item.status === "skipped" ? "跳过" : "失败";
					const tone = item.status === "success" ? "success" : item.status === "skipped" ? "" : "danger";
					return `<div class="sync-schedule-result-row"><span class="tag ${tone}">${status}</span> ${escapeHtml(item.name || item.taskId || "同步任务")}：${escapeHtml(item.message || "")}</div>`;
				}).join("")}</div>`;
		}
	}
	renderIcons();
}

function populateSyncScheduleForm(data) {
	const enabled = $("#sync-schedule-enabled");
	const interval = $("#sync-schedule-interval");
	const customField = $("#sync-schedule-custom-field");
	const customMinutes = $("#sync-schedule-custom-minutes");
	const stop = $("#sync-schedule-stop");
	const restore = $("#sync-schedule-restore");
	if (enabled) enabled.checked = Boolean(data.enabled);
	if (stop) stop.checked = data.stopRunningInstances !== false;
	if (restore) restore.checked = data.restoreRunningInstances !== false;
	const minutes = Number(data.intervalMinutes || 360);
	if (interval) {
		const preset = [...interval.options].some((option) => option.value !== "custom" && Number(option.value) === minutes);
		interval.value = preset ? String(minutes) : "custom";
	}
	if (customField) customField.classList.toggle("hidden", interval?.value !== "custom");
	if (customMinutes) customMinutes.value = String(minutes);
}

function applySyncSchedulePayload(data) {
	syncScheduleState.data = data || null;
	syncScheduleState.tasks = Array.isArray(data?.tasks) ? data.tasks.map((task) => ({ ...task })) : [];
	syncScheduleState.loaded = true;
	if (data) populateSyncScheduleForm(data);
	renderSyncSchedule();
	if (data?.running) scheduleSyncSchedulePoll();
}

function scheduleSyncSchedulePoll() {
	window.clearTimeout(syncScheduleState.pollTimer);
	if (!syncScheduleState.data?.running) return;
	syncScheduleState.pollTimer = window.setTimeout(async () => {
		if (!instanceState.supported) return;
		try {
			const data = await api("/api/v1/control/sync/schedule");
			syncScheduleState.data = data;
			syncScheduleState.tasks = Array.isArray(data?.tasks) ? data.tasks.map((task) => ({ ...task })) : [];
			renderSyncSchedule();
			await loadInstances(true);
			if (data?.running) scheduleSyncSchedulePoll();
			else {
				notify(data?.lastMessage || "定时同步任务已结束");
				loadSyncView();
			}
		} catch {
			syncScheduleState.pollTimer = window.setTimeout(scheduleSyncSchedulePoll, 3000);
		}
	}, 2000);
}

async function loadSyncSchedule() {
	if (!instanceState.supported || syncScheduleState.loading) return;
	syncScheduleState.loading = true;
	try {
		const data = await api("/api/v1/control/sync/schedule");
		applySyncSchedulePayload(data);
	} catch (error) {
		const meta = $("#sync-schedule-meta");
		if (meta) meta.textContent = error.message || "读取定时同步计划失败";
	} finally {
		syncScheduleState.loading = false;
	}
}

function buildScheduleTaskFromCurrentForm() {
	const payload = syncRequestPayload();
	if (!payload) return null;
	const type = syncState.activeTab;
	const source = syncInstanceById(syncState.sourceId);
	const targets = [...syncState.targetIds].map((id) => syncInstanceById(id)?.name || id);
	const backupIds = type === "backup" ? (payload.backupIds || []) : [];
	return {
		id: (globalThis.crypto?.randomUUID?.() || `task-${Date.now()}-${Math.random().toString(16).slice(2, 8)}`),
		name: `${source?.name || syncState.sourceId} → ${targets.join("、")} · ${syncScheduleTypeLabel(type)}`,
		enabled: true,
		type,
		sourceInstanceId: syncState.sourceId,
		targetInstanceIds: [...syncState.targetIds],
		sections: payload.sections || [],
		mode: payload.mode || "add_missing",
		selectedPlayers: payload.selectedPlayers || [],
		permissionLevels: [],
		backupSelection: type === "backup" ? "latest" : "latest",
		backupCount: type === "backup" ? Math.max(1, backupIds.length || 1) : 1,
		backupIds: type === "backup" ? [...backupIds] : [],
	};
}

async function saveSyncSchedule(options = {}) {
	if (syncScheduleState.saving) return;
	const intervalSelect = $("#sync-schedule-interval");
	const customMinutes = Number($("#sync-schedule-custom-minutes")?.value || 360);
	const intervalMinutes = intervalSelect?.value === "custom" ? customMinutes : Number(intervalSelect?.value || 360);
	if (!Number.isInteger(intervalMinutes) || intervalMinutes < 1 || intervalMinutes > 10080) {
		notify(t("sync.schedule.intervalError", null, "执行周期必须在 1 到 10080 分钟之间"), true);
		return;
	}
	const body = {
		enabled: Boolean($("#sync-schedule-enabled")?.checked),
		intervalMinutes,
		stopRunningInstances: Boolean($("#sync-schedule-stop")?.checked),
		restoreRunningInstances: Boolean($("#sync-schedule-restore")?.checked),
		tasks: syncScheduleState.tasks,
	};
	if (body.enabled && !body.tasks.some((task) => task.enabled !== false)) {
		notify(t("sync.schedule.needTask", null, "启用定时同步前请先添加至少一个任务"), true);
		return;
	}
	syncScheduleState.saving = true;
	const button = $("#sync-schedule-save");
	if (button) button.disabled = true;
	try {
		const data = await post("/api/v1/control/sync/schedule", body);
		applySyncSchedulePayload(data);
		if (!options.silent) notify(t("sync.schedule.saved", null, "定时同步计划已保存"));
	} catch (error) {
		notify(error.message || "保存定时同步计划失败", true);
	} finally {
		syncScheduleState.saving = false;
		if (button) button.disabled = false;
	}
}

async function runSyncScheduleNow() {
	if (syncScheduleState.running) return;
	if (!confirm(t("sync.schedule.confirmRun", null, "立即执行定时同步计划？控制中心会停止相关实例、等待安全退出后执行同步，并按设置恢复原本运行的实例。"))) return;
	syncScheduleState.running = true;
	const button = $("#sync-schedule-run");
	if (button) button.disabled = true;
	try {
		const result = await post("/api/v1/control/sync/schedule/run", {});
		notify(result.message || t("sync.schedule.runStarted", null, "定时同步任务已开始执行"));
		applySyncSchedulePayload(result.schedule || syncScheduleState.data);
		if (!result.schedule?.running) {
			syncScheduleState.data = { ...(syncScheduleState.data || {}), running: true, currentTask: "准备同步" };
		}
		renderSyncSchedule();
		scheduleSyncSchedulePoll();
	} catch (error) {
		notify(error.message || "启动定时同步失败", true);
		syncScheduleState.running = false;
		if (button) button.disabled = false;
	}
}

function setSyncTab(tab) {
	let selected = syncTabs.includes(tab) ? tab : "access";
	if (selected === "backup" && !syncSourcePrimeBackupEnabled()) selected = "access";
	syncState.activeTab = selected;
	$$(".sync-tab").forEach((button) => {
		const active = button.dataset.syncTab === selected;
		button.classList.toggle("active", active);
		button.setAttribute("aria-selected", active ? "true" : "false");
	});
	$$(".sync-panel").forEach((panel) => {
		panel.classList.toggle("hidden", panel.dataset.syncPanel !== selected);
	});
	invalidateSyncPreview();
	renderSyncTargets();
	renderSyncWorldSource();
	renderSyncWorldTargetPreview();
	updateAccessScopeState();
}

function updateAccessScopeState() {
	const scope = document.querySelector('input[name="access-sync-scope"]:checked')?.value || "selected";
	const playerPanel = $("#access-sync-player-panel");
	if (playerPanel) playerPanel.classList.toggle("disabled", scope !== "selected");
	const serverSwitches = document.querySelector('input[name="access-sync-section"][value="serverSwitches"]');
	const option = $("#access-sync-server-switch-option");
	if (serverSwitches) {
		const disabled = scope === "selected";
		if (disabled && serverSwitches.checked) serverSwitches.checked = false;
		serverSwitches.disabled = disabled;
		option?.classList.toggle("disabled", disabled);
		option?.classList.toggle("hidden", disabled);
	}
}

async function loadSyncSource() {
	const id = syncState.sourceId;
	if (!id) return;
	syncState.loading = true;
	syncState.sourceData = null;
	syncState.players = [];
	syncState.backups = [];
	syncState.selectedPlayers.clear();
	syncState.selectedBackups.clear();
	renderSyncSourceMeta();
	renderSyncPlayers();
	renderSyncBackups();
	renderSyncWorldSource();
	try {
		const data = await api(`/api/v1/control/sync/source?instance=${encodeURIComponent(id)}`);
		if (syncState.sourceId !== id) return;
		syncState.sourceData = data;
		syncState.players = Array.isArray(data.players) ? data.players : [];
		syncState.backups = Array.isArray(data.backups) ? data.backups : [];
		renderSyncSourceMeta();
		renderSyncPlayers();
		renderSyncBackups();
		renderSyncWorldSource();
		renderSyncWorldTargetPreview();
		applyPluginAvailability();
		if (syncState.activeTab === "backup" && !syncSourcePrimeBackupEnabled()) {
			setSyncTab("access");
		}
		renderIcons();
	} catch (error) {
		const playerList = $("#access-sync-player-list");
		if (playerList) playerList.innerHTML = `<div class="empty">${escapeHtml(error.message || "读取来源实例失败")}</div>`;
		const backupList = $("#sync-backup-list");
		if (backupList) backupList.innerHTML = `<div class="empty">${escapeHtml(error.message || "读取来源备份失败")}</div>`;
		const meta = $("#sync-source-meta");
		if (meta) meta.innerHTML = `<div class="empty">${escapeHtml(error.message || "读取来源实例失败")}</div>`;
	} finally {
		syncState.loading = false;
	}
}

function setSyncSource(id) {
	const nextId = syncInstanceById(id)?.id || "";
	if (!nextId) return;
	syncState.sourceId = nextId;
	syncState.targetIds.delete(nextId);
	syncState.sourceData = null;
	syncState.players = [];
	syncState.backups = [];
	syncState.selectedPlayers.clear();
	syncState.selectedBackups.clear();
	renderSyncSourceSelect();
	renderSyncTargets();
	renderSyncSourceMeta();
	renderSyncPlayers();
	renderSyncBackups();
	renderSyncWorldSource();
	invalidateSyncPreview();
	applyPluginAvailability();
	loadSyncSource();
}

function loadSyncView() {
	if (!instanceState.supported) return;
	const items = syncSourceItems();
	if (!items.some((item) => item.id === syncState.sourceId)) {
		const preferred = getActiveInstanceId();
		syncState.sourceId = items.some((item) => item.id === preferred)
			? preferred
			: (items[0]?.id || "");
	}
	renderSyncSourceSelect();
	renderSyncTargets();
	renderSyncSourceMeta();
	renderSyncPlayers();
	renderSyncBackups();
	renderSyncWorldSource();
	setSyncTab(syncState.activeTab);
	applyPluginAvailability();
	loadSyncSource();
	loadSyncSchedule();
}

function openSyncView(tab = "access", sourceId = "") {
	if (!instanceState.supported) {
		notify("跨实例同步仅在多实例控制中心模式下可用", true);
		return;
	}
	const preferred = sourceId || getActiveInstanceId();
	if (instanceById(preferred)) syncState.sourceId = preferred;
	syncState.activeTab = syncTabs.includes(tab) ? tab : "access";
	setActiveView("sync");
}

function syncSectionLabel(section) {
	return {
		whitelist: "白名单列表",
		operators: "OP 列表",
		bannedPlayers: "封禁列表",
		mcdrPermissions: "MCDR 权限",
		serverSwitches: "服务器访问开关",
		fabricMods: "Fabric Mod",
		mcdrPlugins: "MCDR 插件",
	}[section] || section;
}

function syncRequestPayload() {
	const targets = [...syncState.targetIds];
	if (!targets.length) {
		notify("请至少选择一个目标实例", true);
		return null;
	}
	if (syncState.activeTab === "access") {
		const sections = $$('input[name="access-sync-section"]:checked').map((input) => input.value);
		if (!sections.length) {
			notify("请至少选择一个玩家或权限同步项目", true);
			return null;
		}
		const scope = document.querySelector('input[name="access-sync-scope"]:checked')?.value || "selected";
		const payload = {
			sourceInstanceId: syncState.sourceId,
			targetInstanceIds: targets,
			sections,
			mode: document.querySelector('input[name="access-sync-mode"]:checked')?.value || "add_missing",
		};
		if (scope === "selected") {
			const selected = syncState.players
				.filter((player) => syncState.selectedPlayers.has(String(player.name).toLowerCase()))
				.map((player) => player.name);
			if (!selected.length) {
				notify("请先勾选要同步的玩家，或切换到“来源全部玩家”", true);
				return null;
			}
			if (sections.includes("serverSwitches")) {
				notify("按玩家选择性同步时不能同时同步服务器访问开关", true);
				return null;
			}
			payload.selectedPlayers = selected;
		}
		return payload;
	}
	if (syncState.activeTab === "content") {
		const sections = $$('input[name="content-sync-section"]:checked').map((input) => input.value);
		if (!sections.length) {
			notify("请至少选择一个 Mod 或插件同步项目", true);
			return null;
		}
		return {
			sourceInstanceId: syncState.sourceId,
			targetInstanceIds: targets,
			sections,
			mode: document.querySelector('input[name="content-sync-mode"]:checked')?.value || "add_missing",
		};
	}
	if (syncState.activeTab === "backup") {
		const backupIds = [...syncState.selectedBackups].map((id) => Number(id)).filter(Number.isFinite);
		if (!backupIds.length) {
			notify("请至少选择一个要同步的备份快照", true);
			return null;
		}
		return {
			sourceInstanceId: syncState.sourceId,
			targetInstanceIds: targets,
			backupIds,
		};
	}
	return {
		sourceInstanceId: syncState.sourceId,
		targetInstanceIds: targets,
	};
}

function syncPreviewEndpoint(tab = syncState.activeTab) {
	if (tab === "world") return "/api/v1/control/world/sync/preview";
	if (tab === "backup") return "/api/v1/control/backup/sync/preview";
	return "/api/v1/control/access/sync/preview";
}

function syncApplyEndpoint(tab = syncState.activeTab) {
	if (tab === "world") return "/api/v1/control/world/sync/apply";
	if (tab === "backup") return "/api/v1/control/backup/sync/apply";
	return "/api/v1/control/access/sync/apply";
}

function appendAccessChanges(changeRows, item) {
	for (const [section, change] of Object.entries(item.changes || {})) {
		if (section === "serverSwitches") {
			for (const [field, detail] of Object.entries(change || {})) {
				if (detail?.changed) {
					changeRows.push(`${field}：${detail.before ? "开启" : "关闭"} → ${detail.after ? "开启" : "关闭"}`);
				}
			}
			continue;
		}
		const parts = [];
		if (section === "mcdrPermissions" && change.defaultChanged) {
			parts.push(`默认等级 ${change.defaultPermissionBefore} → ${change.defaultPermissionAfter}`);
		}
		for (const [field, label] of [
			["added", "新增"], ["updated", "更新"], ["removed", "移除"],
			["conflicts", "保留冲突"], ["existing", "已存在"],
		]) {
			const value = Number(change?.[field] || 0);
			if (value > 0) parts.push(`${label} ${value}`);
		}
		if (parts.length) changeRows.push(`${syncSectionLabel(section)}：${parts.join(" · ")}`);
	}
}

function renderSyncPreviewCard(item, lines, tagText) {
	const runtimeNote = !item.blocked && item.runtimeNote
		? `<div class="field-note sync-runtime-note">${escapeHtml(item.runtimeNote)}</div>`
		: "";
	return `
		<article class="sync-preview-card ${item.blocked ? "blocked" : ""}">
			<div class="sync-preview-card-head">
				<strong>${escapeHtml(item.name || item.id || "目标")} <code>${escapeHtml(item.id || "")}</code></strong>
				<span class="tag ${item.blocked ? "danger" : item.hasChanges ? "warning" : "success"}">${escapeHtml(tagText)}</span>
			</div>
			${item.blockedReason ? `<div class="field-note error">${escapeHtml(item.blockedReason)}</div>` : ""}
			${runtimeNote}
			${lines.length ? `<div class="field-note"><ul>${lines.map((line) => `<li>${escapeHtml(line)}</li>`).join("")}</ul></div>` : '<div class="field-note">没有需要写入的变更</div>'}
		</article>
	`;
}

function renderSyncPreview(preview) {
	const target = $("#sync-preview");
	const confirmRow = $("#sync-confirm-row");
	const confirm = $("#sync-confirm");
	const confirmText = $("#sync-confirm-text");
	const apply = $("#sync-apply");
	if (!target) return;
	const tab = syncState.activeTab;
	const warnings = Array.isArray(preview.warnings) ? preview.warnings : [];
	const targets = Array.isArray(preview.targets) ? preview.targets : [];
	const anyChanges = targets.some((item) => item.hasChanges);
	const allOnlineSafe = targets.some((item) => item.hasChanges)
		&& targets.every((item) => !item.hasChanges || item.runtimeMode === "hot_reload" || item.runtimeMode === "online_write");
	const allStopped = targets.every((item) => !item.minecraftOnline);
	target.classList.remove("hidden");
	const sourceName = preview.source?.name || preview.sourceInstanceId || syncState.sourceData?.instance?.name || "来源";
	const summary = tab === "access"
		? (preview.selective ? `选择性同步 ${(preview.selectedPlayers || []).join("、")}` : "全部来源玩家")
		: tab === "content"
			? "Mod 与插件"
			: tab === "world"
				? `地图 ${preview.world?.worldName || ""}`
				: `已选 ${(preview.backups || []).length} 个快照`;
	let content = `
		<div class="sync-preview-section">
			<div class="sync-panel-head">
				<div>
					<strong>${escapeHtml(sourceName)} → ${targets.length} 个目标</strong>
					<span>${escapeHtml(summary)}</span>
				</div>
				<span class="tag ${preview.canApply && anyChanges ? "warning" : preview.canApply ? "success" : "danger"}">${
					!preview.canApply ? "存在阻止项" : anyChanges ? (allOnlineSafe ? "在线热重载" : "可以执行") : "没有变更"
				}</span>
			</div>
			${warnings.length ? `<div class="field-note warning sync-preview-warning">${warnings.map((item) => `<div>${escapeHtml(item)}</div>`).join("")}</div>` : ""}
		</div>
		<div class="sync-preview-grid">
	`;
	for (const item of targets) {
		if (tab === "access" || tab === "content") {
			const rows = [];
			appendAccessChanges(rows, item);
			const modeTag = item.blocked
				? "阻止执行"
				: item.runtimeMode === "hot_reload"
					? "在线热重载"
					: item.hasChanges
						? item.runtimeMode === "offline" ? "离线写入" : "有变更"
						: "无变更";
			content += renderSyncPreviewCard(item, rows, modeTag);
		} else if (tab === "world") {
			const changes = item.changes || {};
			const rows = [
				`来源地图：${changes.sourceWorldName || preview.world?.worldName || "-"}（${Number(changes.sourceFileCount || 0).toLocaleString()} 个文件，${formatBytes(changes.sourceTotalBytes || 0)}）`,
				`目标地图：${changes.targetWorldName || item.targetWorld?.worldName || "-"}（${changes.targetExists ? `${Number(changes.targetFileCount || 0).toLocaleString()} 个文件，${formatBytes(changes.targetTotalBytes || 0)}` : "当前不存在"}）`,
				"覆盖前会先备份目标原地图，目标 server.properties 与权限配置保持不变",
			];
			content += renderSyncPreviewCard(item, rows, item.blocked ? "阻止执行" : "覆盖并备份");
		} else {
			const willImport = Array.isArray(item.willImport) ? item.willImport : [];
			const skipped = Array.isArray(item.skippedDuplicates) ? item.skippedDuplicates : [];
			const rows = [
				`将导入 ${willImport.length} 个快照${willImport.length ? `：${willImport.map((b) => `#${b.id}`).join("、")}` : ""}`,
				skipped.length ? `目标已存在并跳过 ${skipped.length} 个快照：${skipped.map((b) => `#${b.id}`).join("、")}` : "没有重复快照",
				item.databaseBackupWillBeCreated ? "导入前会备份目标 PrimeBackup 数据库" : "目标实例将在导入时初始化 PrimeBackup 数据库",
			];
			content += renderSyncPreviewCard(
				item,
				rows,
				item.blocked ? "阻止执行" : item.hasChanges ? "新增导入" : "无需导入",
			);
		}
	}
	content += "</div>";
	target.innerHTML = content;
	const canApply = Boolean(preview.previewId && preview.canApply && anyChanges);
	if (confirmRow) confirmRow.classList.toggle("hidden", !preview.previewId);
	if (confirm) {
		confirm.checked = false;
		confirm.disabled = !canApply;
	}
	if (confirmText) {
		confirmText.textContent = tab === "world"
			? "我已核对预览，确认来源与目标的 Minecraft 已停止，并同意先备份目标地图再替换"
			: tab === "backup"
				? "我已核对预览，确认来源与目标的 Minecraft、MCDR 已停止，并同意备份目标备份数据库后导入"
				: allOnlineSafe
					? "我已核对预览，在线可热重载项目将在写入后自动生效，无需停止实例"
					: allStopped
						? "我已核对预览，确认目标实例已停止，并同意写入配置（下次启动 Minecraft 时生效）"
						: "我已核对预览，确认需要停服的实例已停止，并同意写入目标实例";
	}
	if (apply) apply.disabled = true;
	renderIcons();
}

async function previewSync() {
	const payload = syncRequestPayload();
	if (!payload) return;
	const button = $("#sync-preview-button");
	if (button) button.disabled = true;
	try {
		const preview = await post(syncPreviewEndpoint(), payload);
		syncState.preview = preview;
		renderSyncPreview(preview);
		const anyChanges = (preview.targets || []).some((item) => item.hasChanges);
		if (!preview.canApply) notify("预览发现阻止项，请查看目标实例的运行时说明", true);
		else if (!anyChanges) notify("预览完成：没有需要写入的变更");
		else notify("同步预览已生成，请核对后勾选确认");
	} catch (error) {
		invalidateSyncPreview();
		notify(error.message || "生成同步预览失败", true);
	} finally {
		if (button) button.disabled = false;
	}
}

async function applySync() {
	const preview = syncState.preview;
	const confirm = $("#sync-confirm");
	const apply = $("#sync-apply");
	if (!preview?.previewId || !confirm?.checked) {
		notify("请先完成预览并勾选确认", true);
		return;
	}
	const tab = syncState.activeTab;
	const message = tab === "world"
		? "即将用来源地图覆盖目标世界目录。覆盖前会备份目标原地图，目标其他配置不会修改。确认执行？"
		: tab === "backup"
			? "即将把所选 PrimeBackup 快照导入目标实例。导入前会备份目标数据库，原快照与重复快照不会受影响。确认执行？"
			: tab === "content"
				? "即将修改目标实例的 Fabric Mod 或 MCDR 插件文件。执行前会备份，核心组件受保护。确认执行？"
				: "即将修改目标实例的玩家或权限文件。执行前会备份，但配置变更会影响玩家准入和权限。确认执行？";
	if (!window.confirm(message)) return;
	if (apply) apply.disabled = true;
	try {
		const result = await post(syncApplyEndpoint(), {
			previewId: preview.previewId,
			confirm: true,
		});
		notify(result.message || "跨实例同步完成");
		invalidateSyncPreview();
		await loadInstances(true);
		loadSyncView();
		if (activeView === "players") await loadPlayers();
		if (activeView === "permissions") await loadPermissions();
	} catch (error) {
		notify(error.message || "跨实例同步失败", true);
		if (apply) apply.disabled = false;
	}
}

async function loadPermissions() {
	try {
		const data = await api("/api/v1/mcdr/permissions");
		const editable = Boolean(data.editable ?? data.mcdrOnline);
		permissionAccessState = {
			editable,
			mcdrOnline: Boolean(data.mcdrOnline),
			defaultLevel: data.defaultLevel || "user",
		};
		renderPermissionAccessMode(data);
		$("#default-permission").value = permissionAccessState.defaultLevel;
		$("#permission-groups").innerHTML = (data.levels || []).map((level) => `
			<div class="permission-group">
				<div class="permission-group-head">
					<strong>${escapeHtml(level.name)} <small>(${level.level})</small></strong>
					<span>${level.players.length} 名玩家</span>
				</div>
				<div class="permission-players">
					${level.players.length ? level.players.map((player) => `
						<span class="entity-tag">${escapeHtml(player)}
							<button class="permission-remove" data-player="${escapeHtml(player)}" title="${editable ? "移除" : "实例未运行，仅可查看"}" ${editable ? "" : "disabled"}>×</button>
						</span>
					`).join("") : '<span class="empty">无玩家</span>'}
				</div>
			</div>
		`).join("");
		applyPermissionEditability();
	} catch (error) {
		permissionAccessState.editable = false;
		renderPermissionAccessMode({ editable: false, offlineSnapshot: true });
		applyPermissionEditability();
		$("#permission-groups").innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
	}
}

function renderPermissionAccessMode(data) {
	const mode = $("#permissions-access-mode");
	const note = $("#permissions-access-note");
	if (mode) {
		mode.textContent = data.editable ? "可编辑" : "只读";
		mode.className = `tag ${data.editable ? "success" : "warning"}`;
	}
	if (note) {
		note.textContent = data.editable
			? "默认权限、玩家等级和 permission.yml 只作用于当前实例；修改后由 MCDR 热重载。"
			: "当前实例未运行，以下为 permission.yml 的离线快照，仅可查看；启动实例后才能修改。";
	}
}

function applyPermissionEditability() {
	const editable = permissionAccessState.editable;
	for (const selector of [
		"#default-permission",
		"#permission-player",
		"#permission-level",
		"#set-permission",
		"#reload-permissions",
	]) {
		const control = $(selector);
		if (control) control.disabled = !editable;
	}
	$$(".permission-remove").forEach((button) => {
		button.disabled = !editable;
	});
	const playerInput = $("#permission-player");
	if (playerInput) {
		playerInput.placeholder = editable
			? "Minecraft 玩家昵称（或本地 UUID）"
			: "实例未运行，仅可查看";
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
			else if (Array.isArray(value)) input.value = value.join("\n");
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
		$("#mcdr-status-metrics").innerHTML = `<div class="empty">${escapeHtml(friendlyBridgeError(error.message))}</div>`;
	}
}

function friendlyBridgeError(message) {
	const raw = String(message || "").trim();
	if (/connection refused|getsockopt|failed to connect|connect timed out|拒绝连接/i.test(raw)) {
		return "MCDR Bridge 暂不可用：MCDR 可能正在启动、重启或已离线，请稍后重试。";
	}
	return raw || "MCDR Bridge 请求失败";
}

function setMcdrActionFeedback(message, warning = false) {
	const box = $("#mcdr-action-feedback");
	if (!box) return;
	box.textContent = message;
	box.classList.remove("hidden");
	box.classList.toggle("warning", Boolean(warning));
}

function setPluginActionFeedback(message, warning = false) {
	const box = $("#plugin-action-feedback");
	if (!box) return;
	box.textContent = message;
	box.classList.remove("hidden");
	box.classList.toggle("warning", Boolean(warning));
}

async function readMcdrLogSnapshot() {
	try {
		const data = await api("/api/v1/logs?source=mcdr");
		return Array.isArray(data.lines) ? data.lines : [];
	} catch {
		return [];
	}
}

function formatMcdrResultLine(line) {
	return String(line || "")
		.replace(/\u001b\[[0-9;]*m/g, "")
		.replace(/^(?:\[[^\]]+\]\s*)+/, "")
		.replace(/^:\s*/, "")
		.trim();
}

async function waitForMcdrLogResult(baselineLines, resultPattern, attempts = 34) {
	const baseline = new Set(baselineLines || []);
	for (let attempt = 0; attempt < attempts; attempt++) {
		await new Promise((resolve) => setTimeout(resolve, 750));
		const lines = await readMcdrLogSnapshot();
		const match = [...lines].reverse().find((line) => !baseline.has(line) && resultPattern.test(line));
		if (match) return formatMcdrResultLine(match);
	}
	return "";
}

function waitForMcdrUpdateResult(baselineLines) {
	return waitForMcdrLogResult(
		baselineLines,
		/(MCDR 已为最新版|MCDR is already the latest version|MCDR 已在检查更新中|already started checking update|已检测到新版本|New version detected|从 Github 检测最新版本失败|Fail to detect latest version)/i,
		34
	);
}

async function runMcdrPanelAction(button, spec) {
	if (!button || button.disabled) return;
	const original = button.innerHTML;
	button.disabled = true;
	button.classList.add("is-busy");
	button.innerHTML = `<i data-lucide="loader-circle"></i>${spec.busy}`;
	renderIcons();
	setMcdrActionFeedback(spec.start);
	try {
		const baseline = await readMcdrLogSnapshot();
		await spec.execute();
		const result = spec.resultPattern
			? await waitForMcdrLogResult(baseline, spec.resultPattern, spec.attempts || 24)
			: "";
		const outcome = await spec.complete(result);
		setMcdrActionFeedback(outcome.message, Boolean(outcome.warning));
		notify(outcome.message, Boolean(outcome.warning));
	} catch (error) {
		const message = friendlyBridgeError(error.message);
		setMcdrActionFeedback(`${spec.failurePrefix}：${message}`, true);
		notify(message, true);
	} finally {
		button.disabled = false;
		button.classList.remove("is-busy");
		button.innerHTML = original;
		renderIcons();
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
		if (!panel) return;
		panel.classList.toggle("disabled", !data.rconOnline);
		$("#rcon-state").textContent = data.rconOnline ? "在线，可直接查询" : "未启用或未连接";
		$("#rcon-command").disabled = !data.rconOnline;
		$("#rcon-send").disabled = !data.rconOnline;
	} catch (error) {
		const state = $("#rcon-state");
		if (state) state.textContent = error.message;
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
	renderSettingsPublicKeyPanel(users);
	$("#auth-status-note").innerHTML = `
		<span>外部登录：<strong>${authUsersState.remoteLoginEnabled ? "已开放" : "已关闭"}</strong> · 启用账号 ${enabledUsers}/${users.length} · 当前：${escapeHtml(currentLabel)}</span>
		<span>SSH 公钥合并文件：<code>${escapeHtml(displayPath(authUsersState.authorizedKeysPath))}</code></span>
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
	if (!isLocalOwnerSession()) return;
	try {
		const data = await api("/api/v1/auth/users");
		authUsersState = {
			remoteLoginEnabled: Boolean(data.remoteLoginEnabled),
			authorizedKeysPath: data.authorizedKeysPath || "",
			users: data.users || [],
			currentUser: identityState?.user || null,
		};
		const toggle = $("#remote-login-enabled");
		if (toggle) toggle.checked = authUsersState.remoteLoginEnabled;
		renderAuthUsers();
		renderIdentityAndSystem();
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

function buildSettingsSshCommand() {
	const port = status?.config?.port || location.port || "25580";
	const host = location.hostname || "server";
	return `ssh -i ~/.ssh/id_ed25519 -L ${port}:127.0.0.1:${port} user@${host}`;
}

function renderSettingsPublicKeyPanel(users) {
	const select = $("#settings-key-user");
	if (select) {
		const previous = select.value;
		select.innerHTML = users.length
			? users.map((user) => `<option value="${escapeHtml(user.username)}">${escapeHtml(user.displayName || user.username)} (${escapeHtml(user.username)})${user.enabled ? "" : " · 已禁用"}</option>`).join("")
			: '<option value="">请先创建用户</option>';
		if (previous && users.some((user) => user.username === previous)) {
			select.value = previous;
		}
	}
	const pathNode = $("#authorized-keys-path");
	if (pathNode) pathNode.textContent = displayPath(authUsersState.authorizedKeysPath);
	const command = $("#ssh-tunnel-command");
	if (command) command.textContent = buildSettingsSshCommand();
	const list = $("#settings-key-list");
	if (!list) return;
	const rows = [];
	for (const user of users) {
		for (const key of user.publicKeys || []) {
			rows.push({ ...key, username: user.username, displayName: user.displayName || user.username });
		}
	}
	if (!rows.length) {
		list.innerHTML = '<div class="empty">尚未上传 SSH 公钥</div>';
		renderIcons();
		return;
	}
	list.innerHTML = rows.map((key) => `
		<div class="settings-key-row">
			<div class="settings-key-main">
				<strong>${escapeHtml(key.displayName)} <code>${escapeHtml(key.username)}</code> · ${escapeHtml(key.label || "SSH key")}</strong>
				<div class="settings-key-meta">
					<span>${escapeHtml(key.algorithm || "SSH")}</span>
					<span>${escapeHtml(key.fingerprint || "")}</span>
					<span>${escapeHtml(key.comment || "无原始注释")}</span>
					<span>添加：${escapeHtml(formatPluginDate(key.createdAt))}</span>
				</div>
			</div>
			<button class="icon-button danger settings-key-remove" data-username="${escapeHtml(key.username)}" data-key-id="${escapeHtml(key.id)}" type="button" title="移除公钥" aria-label="移除公钥">
				<i data-lucide="trash-2"></i>
			</button>
		</div>
	`).join("");
	renderIcons();
}

async function previewSettingsPublicKey() {
	const preview = $("#settings-key-preview");
	const keyText = $("#settings-key-text")?.value.trim() || "";
	if (!preview) return null;
	if (!keyText) {
		preview.className = "key-preview";
		preview.textContent = "选择文件或粘贴公钥后显示识别结果、指纹和重复状态。";
		return null;
	}
	preview.className = "key-preview";
	preview.textContent = "正在识别公钥并校验是否重复...";
	try {
		const data = await post("/api/v1/auth/public-keys/preview", { keyText });
		const keys = data.keys || [];
		if (!keys.length) {
			preview.className = "key-preview warning";
			preview.textContent = "没有识别到可用的 OpenSSH 公钥";
			return keys;
		}
		const selectedUser = $("#settings-key-user")?.value || "";
		const conflicts = keys.filter((key) => key.owner && key.owner !== selectedUser);
		preview.className = `key-preview ${conflicts.length ? "warning" : "valid"}`;
		preview.innerHTML = `<div class="key-preview-list">${keys.map((key) => {
			const status = key.owner
				? (key.owner === selectedUser ? `已绑定当前用户：${key.owner}` : `已绑定其他用户：${key.owner}`)
				: "可新增";
			return `
				<div class="key-preview-row">
					<div>
						<strong>${escapeHtml(key.algorithm || "SSH 公钥")}</strong>
						<code>${escapeHtml(key.fingerprint || "")}</code>
						<span>${escapeHtml(key.comment || "无注释")}</span>
					</div>
					<span class="tag ${key.owner && key.owner !== selectedUser ? "warning" : ""}">${escapeHtml(status)}</span>
				</div>
			`;
		}).join("")}</div>`;
		renderIcons();
		return keys;
	} catch (error) {
		preview.className = "key-preview warning";
		preview.textContent = error.message;
		return null;
	}
}

function clearSettingsKeyForm() {
	const file = $("#settings-key-file");
	const text = $("#settings-key-text");
	const label = $("#settings-key-label");
	if (file) file.value = "";
	if (text) text.value = "";
	if (label) label.value = "";
	const preview = $("#settings-key-preview");
	if (preview) {
		preview.className = "key-preview";
		preview.textContent = "选择文件或粘贴公钥后显示识别结果、指纹和重复状态。";
	}
}

async function uploadSettingsPublicKey() {
	const username = $("#settings-key-user")?.value || "";
	if (!username) {
		notify("请先创建并选择一个管理用户", true);
		return;
	}
	let keyText = $("#settings-key-text")?.value.trim() || "";
	const file = $("#settings-key-file")?.files?.[0];
	if (!keyText && file) {
		try {
			keyText = (await file.text()).trim();
			$("#settings-key-text").value = keyText;
		} catch (error) {
			notify(`读取公钥文件失败：${error.message}`, true);
			return;
		}
	}
	if (!keyText) {
		notify("请选择公钥文件或粘贴 OpenSSH 公钥", true);
		return;
	}
	const button = $("#settings-key-upload");
	if (button) button.disabled = true;
	try {
		await post("/api/v1/auth/users/action", {
			action: "add-key",
			username,
			label: $("#settings-key-label")?.value.trim() || "",
			keyText,
		});
		clearSettingsKeyForm();
		notify("SSH 公钥已识别、添加并重新生成合并文件");
		await loadAuthUsers();
	} catch (error) {
		notify(error.message, true);
		await previewSettingsPublicKey();
	} finally {
		if (button) button.disabled = false;
	}
}

async function writeClipboardText(value) {
	if (navigator.clipboard?.writeText) {
		try {
			await navigator.clipboard.writeText(value);
			return;
		} catch {
			// Fall through to the legacy textarea copy path.
		}
	}
	const textarea = document.createElement("textarea");
	textarea.value = value;
	textarea.setAttribute("readonly", "");
	textarea.style.position = "fixed";
	textarea.style.opacity = "0";
	textarea.style.pointerEvents = "none";
	document.body.appendChild(textarea);
	textarea.select();
	let copied = false;
	try {
		copied = document.execCommand("copy");
	} finally {
		textarea.remove();
	}
	if (!copied) throw new Error("clipboard_unavailable");
}

async function readClipboardText() {
	if (!navigator.clipboard?.readText) throw new Error("clipboard_unavailable");
	return navigator.clipboard.readText();
}

async function copyTextValue(value, successMessage) {
	if (!value) return;
	try {
		await writeClipboardText(value);
		notify(successMessage);
	} catch {
		notify(t("console.copyFailed", null, "复制失败，请手动选择文本复制"), true);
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
	closeDialog(dialog);
	editingAuthUsername = null;
}

async function refreshAuthAfterMutation() {
	const auth = await api("/api/v1/auth/status");
	if (!auth.local && !auth.authenticated) {
		location.replace("/login");
		return false;
	}
	identityState = auth;
	authUsersState.currentUser = auth.user || null;
	syncOwnerOnlyAccessControls();
	renderIdentityAndSystem();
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
	const runtimeKey = instanceState.supported ? getActiveInstanceId() : "__single__";
	try {
		const payload = await api("/api/v1/mcdr/plugins");
		const loaded = payload.loaded || [];
		const disabled = payload.disabled || [];
		const unloaded = payload.unloaded || [];
		runtimePluginState = {
			key: runtimeKey,
			loadedIds: new Set(loaded.map((plugin) => String(plugin.id || "")).filter(Boolean)),
		};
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
		applyPluginAvailability();
		renderIcons();
	} catch (error) {
		if (runtimePluginState.key === runtimeKey) {
			runtimePluginState = { key: runtimeKey, loadedIds: null };
			applyPluginAvailability();
		}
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
	closeDialog(dialog);
}

function schedulePluginRefreshAfterInstall() {
	[1500, 4000, 8000].forEach((delay) => {
		setTimeout(() => {
			loadCommandCatalog();
			loadPluginAvailability(true);
			if (activeView === "plugins") {
				loadPlugins();
				loadPluginCatalogue();
			}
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

function setDatabaseValidationBusy(busy) {
	const button = $("#validate-db");
	if (!button) return;
	button.disabled = Boolean(busy);
	button.classList.toggle("is-busy", Boolean(busy));
	button.innerHTML = busy
		? '<i data-lucide="loader-circle"></i>正在验证备份'
		: '<i data-lucide="shield-check"></i>验证备份';
	renderIcons();
}

function setDatabaseValidationFeedback(className, html) {
	const box = $("#database-action-feedback");
	if (!box) return;
	box.className = `database-action-feedback ${className}`;
	box.innerHTML = html;
	box.classList.remove("hidden");
	renderIcons();
}

function formatValidationTime(value) {
	const timestamp = Number(value);
	if (!Number.isFinite(timestamp) || timestamp <= 0) return "";
	return new Date(timestamp).toLocaleString("zh-CN", { hour12: false });
}

function renderDatabaseValidationRunning(job) {
	const stage = job.status === "queued" ? "已进入任务队列" : "正在执行数据库完整性校验";
	setDatabaseValidationFeedback("running", `
		<div class="database-feedback-head">
			<i data-lucide="loader-circle"></i>
			<div>
				<strong>正在验证备份</strong>
				<span>任务 #${escapeHtml(job.jobId ?? "-")} ${escapeHtml(stage)}，请等待 Prime Backup 返回结果。</span>
			</div>
		</div>
	`);
}

function renderDatabaseValidationFinished(job) {
	const result = job.result || {};
	const badItems = Array.isArray(result.badBackups)
		? result.badBackups
		: (Array.isArray(result.bad_backups) ? result.bad_backups : []);
	const total = Number(result.total ?? 0);
	const validated = Number(result.validated ?? total);
	const bad = Number(result.bad ?? badItems.length);
	const ok = Number(result.ok ?? Math.max(0, validated - bad));
	const hasProblems = bad > 0;
	const title = hasProblems
		? `发现 ${bad} 个异常备份`
		: (total === 0 ? "没有需要验证的备份" : "备份验证通过");
	const summary = total === 0
		? "当前 Prime Backup 数据库中没有可验证的备份快照。"
		: `已检查 ${validated} / ${total} 个备份，正常 ${ok} 个，异常 ${bad} 个。`;
	const issueItems = badItems.slice(0, 100).map((item) => {
		const backup = item.backup || item;
		const id = item.id ?? backup.id;
		const comment = String(item.comment ?? backup.comment ?? "").trim();
		const reason = String(item.reason ?? item.desc ?? backup.desc ?? "备份记录不一致").trim();
		return `
			<li>
				<strong>#${escapeHtml(id ?? "-")}</strong>
				${comment ? `<span class="database-issue-comment">${escapeHtml(comment)}</span>` : ""}
				<span class="database-issue-reason">${escapeHtml(reason)}</span>
			</li>
		`;
	}).join("");
	const truncated = result.badBackupsTruncated || result.bad_backups_truncated;
	const finishedAt = formatValidationTime(job.finishedAt || result.completedAt);
	setDatabaseValidationFeedback(hasProblems ? "warning" : "success", `
		<div class="database-feedback-head">
			<i data-lucide="${hasProblems ? "triangle-alert" : "shield-check"}"></i>
			<div>
				<strong>${escapeHtml(title)}</strong>
				<span>${escapeHtml(summary)}</span>
			</div>
		</div>
		${issueItems ? `<ul class="database-validation-list">${issueItems}</ul>` : ""}
		${truncated ? `<p class="database-feedback-note">异常数量较多，仅列出前 ${badItems.length} 条。</p>` : ""}
		<p class="database-feedback-note">任务 #${escapeHtml(job.jobId ?? "-")}${finishedAt ? ` · 完成于 ${escapeHtml(finishedAt)}` : ""}</p>
	`);
	return { hasProblems, title };
}

function renderDatabaseValidationFailed(job) {
	const message = String(job?.error || "Prime Backup 未返回验证结果");
	setDatabaseValidationFeedback("error", `
		<div class="database-feedback-head">
			<i data-lucide="circle-x"></i>
			<div>
				<strong>备份验证失败</strong>
				<span>${escapeHtml(message)}</span>
			</div>
		</div>
		${job?.jobId ? `<p class="database-feedback-note">任务 #${escapeHtml(job.jobId)}</p>` : ""}
	`);
}

async function waitForDatabaseValidation(jobId, token) {
	while (token === databaseValidationState.pollToken) {
		await new Promise((resolve) => setTimeout(resolve, 700));
		if (token !== databaseValidationState.pollToken) return;
		let job;
		try {
			job = await api(`/api/v1/database/validate/status?id=${encodeURIComponent(jobId)}`);
		} catch (error) {
			if (token !== databaseValidationState.pollToken) return;
			databaseValidationState.polling = false;
			setDatabaseValidationBusy(false);
			renderDatabaseValidationFailed({ jobId, error: error.message });
			notify(friendlyBridgeError(error.message), true);
			return;
		}
		if (token !== databaseValidationState.pollToken) return;
		if (job.status === "finished") {
			databaseValidationState.polling = false;
			setDatabaseValidationBusy(false);
			const outcome = renderDatabaseValidationFinished(job);
			notify(outcome.hasProblems ? outcome.title : "备份验证通过", outcome.hasProblems);
			return;
		}
		if (job.status === "failed") {
			databaseValidationState.polling = false;
			setDatabaseValidationBusy(false);
			renderDatabaseValidationFailed(job);
			notify("备份验证失败", true);
			return;
		}
		renderDatabaseValidationRunning(job);
	}
}

async function startDatabaseValidation() {
	if (databaseValidationState.polling) return;
	const token = ++databaseValidationState.pollToken;
	setDatabaseValidationBusy(true);
	setDatabaseValidationFeedback("running", `
		<div class="database-feedback-head">
			<i data-lucide="loader-circle"></i>
			<div>
				<strong>正在提交验证任务</strong>
				<span>正在请求 Prime Backup 检查备份与数据库对象完整性。</span>
			</div>
		</div>
	`);
	try {
		const accepted = await post("/api/v1/database/validate");
		if (token !== databaseValidationState.pollToken) return;
		const jobId = Number(accepted.jobId);
		if (!Number.isFinite(jobId) || jobId <= 0) {
			throw new Error("MCDR Bridge 未返回有效的验证任务编号");
		}
		databaseValidationState.polling = true;
		databaseValidationState.jobId = jobId;
		renderDatabaseValidationRunning({
			jobId,
			status: accepted.status || "queued",
		});
		await waitForDatabaseValidation(jobId, token);
	} catch (error) {
		if (token !== databaseValidationState.pollToken) return;
		databaseValidationState.polling = false;
		setDatabaseValidationBusy(false);
		renderDatabaseValidationFailed({ error: error.message });
		notify(error.message, true);
	}
}

async function restoreLatestDatabaseValidation() {
	if (databaseValidationState.polling) return;
	let job;
	try {
		job = await api("/api/v1/database/validate/status");
	} catch {
		return;
	}
	if (!job || !job.jobId || job.status === "idle") return;
	if (job.status === "queued" || job.status === "running") {
		const token = ++databaseValidationState.pollToken;
		databaseValidationState.polling = true;
		databaseValidationState.jobId = job.jobId;
		setDatabaseValidationBusy(true);
		renderDatabaseValidationRunning(job);
		waitForDatabaseValidation(job.jobId, token);
		return;
	}
	if (job.status === "finished") {
		renderDatabaseValidationFinished(job);
		return;
	}
	if (job.status === "failed") renderDatabaseValidationFailed(job);
}

async function loadDatabase() {
	const target = $("#database-metrics");
	if (!databaseValidationState.initialized) {
		databaseValidationState.initialized = true;
		restoreLatestDatabaseValidation();
	}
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

function renderVersionUpdateBadge(updateAvailable, version = "") {
	const badge = $("#app-version-badge");
	const marker = $("#app-update-new");
	if (marker) marker.classList.toggle("hidden", !updateAvailable);
	if (badge) {
		badge.classList.toggle("has-update", Boolean(updateAvailable));
		badge.title = updateAvailable
			? `发现新版本${version ? ` v${version}` : ""}，点击打开更新设置`
			: "打开版本与更新设置";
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
	const awaiting = pending.status === "awaiting_file_release"
		|| (Boolean(pending.deferredModReplacement) && pending.modReplaced !== true);
	const sameVersion = String(pending.version || "") === String(appVersion || "");
	banner.classList.remove("hidden");
	banner.classList.toggle("staged", staged);
	$("#pending-update-title").textContent = awaiting
		? `更新文件等待替换：v${pending.version}`
		: staged
		? `更新已暂存：v${pending.version}`
		: `更新包已下载：v${pending.version}`;
	$("#pending-update-text").textContent = awaiting
		? (pending.message || "旧模组文件仍被其他进程占用，控制中心正在后台重试替换。")
		: staged
		? "新版本已暂存到 mods 目录并准备好新的 Manager Agent，点击“重启管理服务”完成切换。"
		: `安装包已下载并校验到 ${displayPath(pending.jarPath || "当前实例 updates 目录")}。点击“停止服务并应用更新”后将自动重启管理服务并加载新版本。`;
	const applyButton = $("#apply-pending-update");
	if (applyButton) {
		applyButton.classList.toggle("hidden", awaiting && sameVersion);
		applyButton.disabled = awaiting && sameVersion;
		applyButton.innerHTML = awaiting
			? '<i data-lucide="loader-circle"></i>等待旧模组文件释放'
			: staged
			? '<i data-lucide="refresh-cw"></i>重启管理服务并应用更新'
			: '<i data-lucide="package-check"></i>停止服务并应用更新';
	}
	const link = $("#pending-update-release-link");
	const releaseUrl = safeHttpUrl(pending.releaseUrl);
	if (link) {
		link.classList.toggle("hidden", !releaseUrl);
		if (releaseUrl) link.href = releaseUrl;
	}
	renderIcons();
}

function formatReleaseDate(value) {
	if (!value) return "-";
	const date = new Date(value);
	if (Number.isNaN(date.getTime())) return String(value);
	const locale = document.documentElement.lang || "zh-CN";
	return date.toLocaleDateString(locale, {
		year: "numeric",
		month: "short",
		day: "numeric",
	});
}

function renderReleaseInline(raw) {
	const tokens = [];
	const stash = (html) => {
		const index = tokens.push(html) - 1;
		return `\u0000${index}\u0000`;
	};
	let text = String(raw ?? "");
	text = text.replace(/`([^`]+)`/g, (_, code) => stash(`<code>${escapeHtml(code)}</code>`));
	text = text.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (_, label, url) => {
		const safe = safeHttpUrl(url);
		return stash(safe
			? `<a href="${escapeHtml(safe)}" target="_blank" rel="noreferrer">${escapeHtml(label)}</a>`
			: escapeHtml(label));
	});
	text = escapeHtml(text);
	text = text.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
	text = text.replace(/(^|[\s(])\*([^*\n]+)\*/g, "$1<em>$2</em>");
	return text.replace(/\u0000(\d+)\u0000/g, (_, index) => tokens[Number(index)] || "");
}

function renderReleaseMarkdown(raw) {
	const source = String(raw ?? "")
		.replace(/\r\n?/g, "\n")
		.replace(/<!--[\s\S]*?-->/g, "")
		.trim();
	if (!source) {
		return `<p class="release-notes-empty">${escapeHtml(t("update.releaseNotesEmpty", null, "此版本没有附带额外发布说明。"))}</p>`;
	}
	const lines = source.split("\n");
	const html = [];
	let listType = "";
	let listItems = [];
	let codeLines = [];
	let inCode = false;
	const flushList = () => {
		if (!listType || !listItems.length) return;
		html.push(`<${listType}>${listItems.map((item) => `<li>${renderReleaseInline(item)}</li>`).join("")}</${listType}>`);
		listType = "";
		listItems = [];
	};
	const flushCode = () => {
		if (!inCode && !codeLines.length) return;
		html.push(`<pre><code>${escapeHtml(codeLines.join("\n"))}</code></pre>`);
		codeLines = [];
		inCode = false;
	};
	for (const rawLine of lines) {
		const line = rawLine.replace(/\s+$/, "");
		if (/^```/.test(line.trim())) {
			if (inCode) {
				flushCode();
			} else {
				flushList();
				inCode = true;
				codeLines = [];
			}
			continue;
		}
		if (inCode) {
			codeLines.push(rawLine);
			continue;
		}
		if (!line.trim()) {
			flushList();
			continue;
		}
		const heading = line.match(/^(#{1,4})\s+(.+)$/);
		if (heading) {
			flushList();
			const level = Math.min(6, heading[1].length + 2);
			html.push(`<h${level}>${renderReleaseInline(heading[2].trim())}</h${level}>`);
			continue;
		}
		if (/^([-*_])\1{2,}\s*$/.test(line.trim())) {
			flushList();
			html.push("<hr>");
			continue;
		}
		const bullet = line.match(/^\s*[-*+]\s+(.+)$/);
		if (bullet) {
			if (listType && listType !== "ul") flushList();
			listType = "ul";
			listItems.push(bullet[1].trim());
			continue;
		}
		const numbered = line.match(/^\s*\d+[.)]\s+(.+)$/);
		if (numbered) {
			if (listType && listType !== "ol") flushList();
			listType = "ol";
			listItems.push(numbered[1].trim());
			continue;
		}
		const quote = line.match(/^\s*>\s?(.*)$/);
		if (quote) {
			flushList();
			html.push(`<blockquote>${renderReleaseInline(quote[1])}</blockquote>`);
			continue;
		}
		flushList();
		html.push(`<p>${renderReleaseInline(line.trim())}</p>`);
	}
	flushList();
	if (inCode || codeLines.length) flushCode();
	return html.join("");
}

function renderReleaseNotes(result) {
	const latest = result?.latestVersion ? `v${result.latestVersion}` : "";
	const notes = String(result?.notes || "").trim();
	const sourceText = t(
		"update.releaseNotesSource",
		{ version: latest },
		latest ? `来源：GitHub Release · ${latest}` : "来源：GitHub Release",
	);
	return `
		<details class="release-notes" open>
			<summary>
				<span class="release-notes-title">
					<span class="release-notes-icon"><i data-lucide="file-text"></i></span>
					<span>
						<strong>${escapeHtml(t("update.releaseNotesTitle", null, "版本更新内容"))}</strong>
						<small>${escapeHtml(sourceText)}</small>
					</span>
				</span>
				<i data-lucide="chevron-down"></i>
			</summary>
			<div class="release-notes-body">${renderReleaseMarkdown(notes)}</div>
		</details>
	`;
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
	renderVersionUpdateBadge(
		Boolean(result?.updateAvailable) || Boolean(pending),
		result?.latestVersion || pending?.version || "",
	);
	if (!result || result.checked === false) {
		target.className = "update-result";
		if (pending) {
			const awaiting = pending.status === "awaiting_file_release"
				|| (Boolean(pending.deferredModReplacement) && pending.modReplaced !== true);
			const sameVersion = String(pending.version || "") === String(appVersion || "");
			target.innerHTML = `
				<strong><i data-lucide="download"></i>更新包已准备好：v${escapeHtml(pending.version)}</strong>
				<span>${awaiting ? escapeHtml(pending.message || "等待旧模组文件释放后自动完成替换。") : pending.status === "staged" ? "已暂存到 mods 目录并准备好新 Agent，重启管理服务即可完成切换。" : "已下载并校验，可停止服务、应用更新并自动重启管理服务。"}</span>
				${awaiting && sameVersion ? "" : `<button class="button primary apply-update-action" type="button"><i data-lucide="${pending.status === "staged" ? "refresh-cw" : "package-check"}"></i>${pending.status === "staged" ? "重启管理服务并应用更新" : "停止服务并应用更新"}</button>`}
			`;
		} else {
			target.textContent = result?.message || "点击“检查更新”访问 GitHub Release 查看新版本；确认后再下载并重启更新。";
		}
		renderIcons();
		return;
	}
	const latest = result.latestVersion ? `v${result.latestVersion}` : "";
	const releaseUrl = safeHttpUrl(result.htmlUrl);
	const hasError = Boolean(result.error) || /无法|不存在|私有|令牌|拒绝|失败|中断/.test(String(result.message || ""));
	if (result.updateAvailable) {
		const staged = pending?.status === "staged";
		const awaiting = Boolean(pending) && (pending.status === "awaiting_file_release"
			|| (Boolean(pending.deferredModReplacement) && pending.modReplaced !== true));
		const currentVersion = result.currentVersion || appVersion;
		const sameVersion = Boolean(pending) && String(pending.version || "") === String(currentVersion);
		const updateAction = awaiting && sameVersion
			? ""
			: staged
			? '<button class="button primary apply-update-action" type="button"><i data-lucide="refresh-cw"></i>重启管理服务并应用更新</button>'
			: pending
				? '<button class="button primary apply-update-action" type="button"><i data-lucide="package-check"></i>停止服务并应用更新</button>'
				: '<button class="button primary download-update-action" type="button"><i data-lucide="download"></i>下载更新</button>';
		const stateText = awaiting
			? escapeHtml(pending.message || "旧模组文件仍被占用，控制中心正在后台重试替换。")
			: staged
			? t(
				"update.stateStaged",
				{ path: escapeHtml(displayPath(pending.modPath || "mods 目录")) },
				"更新已暂存到 {path}，重启管理服务后将加载新版本。",
			)
			: pending
				? t(
					"update.statePending",
					null,
					"更新包已下载并校验，应用时会停止 Minecraft 与 MCDR，并自动重启管理服务。",
				)
				: t(
					"update.stateReady",
					null,
					"检查更新不会自动下载安装包。点击“下载更新”获取并校验更新包，然后在确认后重启更新。",
				);
		const releaseChannelText = result.prerelease
			? t("update.prerelease", null, "预发布版本")
			: t("update.stableRelease", null, "正式版本");
		const authText = result.authenticated
			? t("update.authenticatedToken", null, "已通过 GitHub 令牌认证")
			: t("update.authenticatedPublic", null, "公开接口检查");
		const newVersionText = t("update.newVersion", { version: latest }, `发现新版本 ${latest}`);
		const releaseLink = releaseUrl
			? `<a class="button secondary update-release-link" href="${escapeHtml(releaseUrl)}" target="_blank" rel="noreferrer"><i data-lucide="external-link"></i>GitHub Release</a>`
			: "";
		target.className = "update-result available";
		target.innerHTML = `
			<div class="update-card-head">
				<div class="update-card-title">
					<span class="update-card-icon"><i data-lucide="sparkles"></i></span>
					<div>
						<span class="eyebrow">New Release</span>
						<strong>${escapeHtml(newVersionText)}</strong>
						<p>${escapeHtml(result.releaseName || "PrimeBackup Porting 新版本")} · ${escapeHtml(releaseChannelText)} · ${escapeHtml(authText)}</p>
					</div>
				</div>
				<div class="update-card-actions">
					${updateAction}
					${releaseLink}
				</div>
			</div>
			<div class="update-fact-grid">
				<div><span>${escapeHtml(t("update.currentVersion", null, "当前版本"))}</span><strong>v${escapeHtml(currentVersion)}</strong></div>
				<div><span>${escapeHtml(t("update.availableVersion", null, "可选更新"))}</span><strong>${escapeHtml(latest || "-")}</strong></div>
				<div><span>${escapeHtml(t("update.channel", null, "发布通道"))}</span><strong>${escapeHtml(releaseChannelText)}</strong></div>
				<div><span>${escapeHtml(t("update.publishedAt", null, "发布时间"))}</span><strong>${escapeHtml(formatReleaseDate(result.publishedAt))}</strong></div>
			</div>
			<div class="update-state-note">
				<i data-lucide="${awaiting ? "loader-circle" : staged ? "refresh-cw" : pending ? "package-check" : "download"}"></i>
				<div>
					<span>${stateText}</span>
					${pending && !staged ? `<small>安装包：<code>${escapeHtml(displayPath(pending.jarPath || ""))}</code></small>` : ""}
				</div>
			</div>
			${renderReleaseNotes(result)}
		`;
	} else if (hasError) {
		target.className = "update-result warning";
		target.innerHTML = `
			<strong><i data-lucide="triangle-alert"></i>更新检查未完成</strong>
			<span>${escapeHtml(result.message || "无法访问 GitHub")}</span>
			<span>公开仓库无需令牌：GitHub API 限流或环境里的旧令牌失效时，会自动改用匿名 API 与公开 Release 订阅源。只有私有仓库才需要设置只读的 <code>PRIMEBACKUP_GITHUB_TOKEN</code>；持续失败请检查网络后稍后重试。</span>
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
	button.innerHTML = '<i data-lucide="loader-circle"></i>正在检查更新...';
	renderIcons();
	const target = $("#update-result");
	if (target) {
		target.className = "update-result";
		target.textContent = "正在检查 GitHub Release 是否发布了新版本...";
	}
	try {
		const result = await post("/api/v1/update/check");
		renderUpdateStatus(result);
		if (!result.updateAvailable
				&& (result.error || /无法|私有|不存在|拒绝|令牌/.test(String(result.message || "")))) {
			notify(result.message || "更新检查未完成", true);
		} else if (!result.updateAvailable) {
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

async function downloadPendingUpdate() {
	const buttons = $$(".download-update-action, .retry-download-action");
	if (buttons.some((button) => button.disabled)) return;
	buttons.forEach((button) => {
		button.disabled = true;
		button.innerHTML = '<i data-lucide="loader-circle"></i>正在下载并校验...';
	});
	renderIcons();
	try {
		const result = await post("/api/v1/update/download");
		renderUpdateStatus(result);
		const version = result.latestVersion || result.pendingUpdate?.version || "";
		notify(`更新包 v${version} 已下载并校验，请重启更新`);
	} catch (error) {
		notify(error.message, true);
		await loadUpdateStatus();
	}
}

function readStoredUpdateTransition() {
	try {
		const raw = sessionStorage.getItem(updateTransitionStorageKey);
		if (!raw) return null;
		const state = JSON.parse(raw);
		if (!state || typeof state !== "object") return null;
		const elapsed = Date.now() - Number(state.startedAt || 0);
		if (elapsed < 0 || elapsed > 180_000) {
			sessionStorage.removeItem(updateTransitionStorageKey);
			return null;
		}
		return state;
	} catch {
		return null;
	}
}

function persistUpdateTransition() {
	if (!updateTransitionState) return;
	try {
		sessionStorage.setItem(
			updateTransitionStorageKey,
			JSON.stringify(updateTransitionState),
		);
	} catch {
		// The in-memory transition still works when session storage is unavailable.
	}
}

function clearUpdateTransition() {
	updateRestartRequested = false;
	updateTransitionState = null;
	if (updateWatchTimer) {
		clearTimeout(updateWatchTimer);
		updateWatchTimer = null;
	}
	clearUpdateRestartTimeout();
	try {
		sessionStorage.removeItem(updateTransitionStorageKey);
	} catch {
		// Storage may be unavailable in hardened browsers.
	}
}

function showUpdateTransitionOverlay(phase, version = "") {
	const config = {
		stopping: {
			step: 0,
			title: "正在停止服务并准备更新",
			text: "正在安全停止 Minecraft 与 MCDR，随后会切换新版本并重启管理服务...",
		},
		restarting: {
			step: 1,
			title: "正在切换新版本",
			text: "新版本文件已写入，正在重启管理服务并切换 Manager Agent...",
		},
		waiting: {
			step: 2,
			title: "正在等待新版管理服务启动",
			text: "旧管理服务已退出，新版本正在启动并校验，请稍候...",
		},
		complete: {
			step: 3,
			title: "新版本已就绪",
			text: `v${version || "最新版本"} 已接管管理服务，正在重新加载全新页面...`,
		},
	}[phase] || {
		step: 0,
		title: "正在更新管理服务",
		text: "正在应用新版本，请稍候...",
	};
	if (updateTransitionState) {
		updateTransitionState.phase = phase;
		persistUpdateTransition();
	}
	showManagerShutdownOverlay(config.title, config.text, null, {
		update: true,
		step: config.step,
	});
}

async function beginUpdateTransition(targetVersion = "") {
	let info = null;
	try {
		info = await api("/api/v1/manager/info");
	} catch {
		// Fall back to the last status snapshot.
	}
	updateTransitionState = {
		previousVersion: String(info?.version || status?.version || appVersion || ""),
		previousManagerId: String(info?.managerInstanceId || status?.managerInstanceId || ""),
		targetVersion: String(targetVersion || ""),
		startedAt: Date.now(),
		sawDisconnect: false,
		phase: "stopping",
	};
	updateRestartRequested = true;
	persistUpdateTransition();
	scheduleUpdateRestartTimeout();
	showUpdateTransitionOverlay("stopping");
	return updateTransitionState;
}

function handleUpdateTimeout() {
	if (!updateRestartRequested && !updateTransitionState) return;
	clearUpdateTransition();
	hideManagerShutdownOverlay();
	showManagerShutdownOverlay(
		"管理服务未在预期时间内恢复",
		"更新文件已暂存，不会丢失。请重新运行服务端目录中的 PrimeBackup 启动脚本（Start-PrimeBackup.bat / start-primebackup.sh），然后重新加载本页面。",
		{ label: "重新加载页面" },
	);
	notify("等待管理服务恢复超时，请重新运行 PrimeBackup 启动脚本", true);
}

function startUpdateWatcher() {
	if (updateWatchTimer) {
		clearTimeout(updateWatchTimer);
		updateWatchTimer = null;
	}
	const tick = async () => {
		const state = updateTransitionState;
		if (!state || !updateRestartRequested) return;
		if (Date.now() - Number(state.startedAt || 0) > 120_000) {
			handleUpdateTimeout();
			return;
		}
		let info;
		try {
			info = await api("/api/v1/manager/info");
		} catch {
			if (updateTransitionState !== state) return;
			state.sawDisconnect = true;
			persistUpdateTransition();
			showUpdateTransitionOverlay("waiting");
			updateWatchTimer = setTimeout(tick, 700);
			return;
		}
		if (updateTransitionState !== state || !updateRestartRequested) return;
		const version = String(info?.version || "");
		const managerId = String(info?.managerInstanceId || "");
		const targetVersion = String(state.targetVersion || "");
		const previousVersion = String(state.previousVersion || "");
		const previousManagerId = String(state.previousManagerId || "");
		const identityChanged = Boolean(
			previousManagerId && managerId && managerId !== previousManagerId
		);
		const versionChanged = Boolean(
			version && previousVersion && version !== previousVersion
		);
		const targetReady = Boolean(
			targetVersion
			&& version
			&& version === targetVersion
			&& (targetVersion !== previousVersion || identityChanged)
		);
		const ready = targetVersion
			? targetReady
			: (identityChanged || (versionChanged && state.sawDisconnect));
		if (ready) {
			state.sawDisconnect = true;
			state.readyVersion = version;
			showUpdateTransitionOverlay("complete", version);
			clearUpdateRestartTimeout();
			if (updateWatchTimer) {
				clearTimeout(updateWatchTimer);
				updateWatchTimer = null;
			}
			updateWatchTimer = setTimeout(() => {
				clearUpdateTransition();
				reloadPageForFreshContent("update-applied", true, true);
			}, 700);
			return;
		}
		if (Date.now() - Number(state.startedAt || 0) > 2500) {
			showUpdateTransitionOverlay(identityChanged ? "waiting" : "restarting");
		}
		updateWatchTimer = setTimeout(tick, 700);
	};
	updateWatchTimer = setTimeout(tick, 350);
}

function resumeUpdateTransitionIfNeeded() {
	const stored = readStoredUpdateTransition();
	if (!stored) return false;
	updateTransitionState = stored;
	updateRestartRequested = true;
	showUpdateTransitionOverlay(
		stored.phase === "complete"
			? "complete"
			: stored.sawDisconnect ? "waiting" : "restarting",
		stored.readyVersion || "",
	);
	scheduleUpdateRestartTimeout();
	startUpdateWatcher();
	return true;
}

async function applyPendingUpdate() {
	const button = $("#apply-pending-update");
	const actionButtons = $$("#apply-pending-update, .apply-update-action");
	if (actionButtons.some((item) => item.disabled)) return;
	if (!confirm("将停止 Minecraft 与 MCDR，应用已下载的更新包并自动重启管理服务。确认继续？")) return;
	actionButtons.forEach((item) => {
		item.disabled = true;
		item.innerHTML = '<i data-lucide="loader-circle"></i>正在应用并重启...';
	});
	let targetVersion = "";
	try {
		const snapshot = await api("/api/v1/update");
		targetVersion = String(
			snapshot?.pendingUpdate?.version
			|| snapshot?.download?.pendingUpdate?.version
			|| "",
		);
	} catch {
		// The apply response will provide the target version when available.
	}
	await beginUpdateTransition(targetVersion);
	renderIcons();
	try {
		const result = await post("/api/v1/update/apply");
		if (result.restarting) {
			const resolvedTarget = String(result.pendingUpdate?.version || targetVersion || "");
			if (updateTransitionState && resolvedTarget) {
				updateTransitionState.targetVersion = resolvedTarget;
				persistUpdateTransition();
			}
			showUpdateTransitionOverlay("restarting");
			startUpdateWatcher();
			notify(result.message || "更新已应用，管理服务正在重启");
			return;
		}
		clearUpdateTransition();
		hideManagerShutdownOverlay();
		renderPendingUpdateBanner(result.pendingUpdate);
		notify(result.message || "更新已暂存，请重启管理服务");
		await loadUpdateStatus();
		await loadStatus();
	} catch (error) {
		let managerReachable = false;
		try {
			await api("/api/v1/manager/info");
			managerReachable = true;
		} catch {
			// The Manager may already be restarting and temporarily unreachable.
		}
		if (!managerReachable) {
			if (updateTransitionState) {
				updateTransitionState.sawDisconnect = true;
				persistUpdateTransition();
			}
			showUpdateTransitionOverlay("waiting");
			startUpdateWatcher();
			notify("管理服务正在重启，请等待页面自动恢复；若长时间未恢复将提示重新运行启动脚本");
			return;
		}
		clearUpdateTransition();
		hideManagerShutdownOverlay();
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
							${item.instanceName ? `<span class="tag message-instance-tag">${escapeHtml(item.instanceName)}</span>` : ""}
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
		renderOverviewMessages();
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
		`${messageSeverityLabel(severity)} · ${messageCategoryLabel(detail.category)} · ${formatMessageTime(detail.createdAt)}${detail.instanceName ? ` · ${detail.instanceName}` : ""}`;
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
			renderOverviewMessages();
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
	closeDialog(dialog);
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
	clearTimeout(eventReconnectTimer);
	post("/api/v1/events/ticket")
		.then((ticketPayload) => {
			if (!ticketPayload.ticket) throw new Error("无法获取事件连接票据");
			const protocol = location.protocol === "https:" ? "wss:" : "ws:";
			const activeInstance = getActiveInstanceId();
			const instanceQuery = activeInstance
				? `&instance=${encodeURIComponent(activeInstance)}`
				: "";
			const socket = new WebSocket(
				`${protocol}//${location.host}/api/v1/events?ticket=${encodeURIComponent(ticketPayload.ticket)}${instanceQuery}`,
			);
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
					} else if (payload.type === "update-available") {
						loadUpdateStatus();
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
			socket.addEventListener("error", () => socket.close());
		})
		.catch(() => {
			eventReconnectTimer = setTimeout(connectEvents, 2500);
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
	{ id: "multi-server", label: "多服控制中心" },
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
	const overviewMessage = event.target.closest(".overview-message-row");
	if (overviewMessage) {
		await openMessage(overviewMessage.dataset.messageId);
		return;
	}
	const removeSettingsKey = event.target.closest(".settings-key-remove");
	if (removeSettingsKey) {
		const username = removeSettingsKey.dataset.username;
		if (!confirm(`移除 ${username} 的这条 SSH 公钥？移除后会立即重新生成 authorized_keys。`)) return;
		try {
			await post("/api/v1/auth/users/action", {
				action: "remove-key",
				username,
				keyId: removeSettingsKey.dataset.keyId,
			});
			notify("SSH 公钥已移除并重新生成合并文件");
			await loadAuthUsers();
		} catch (error) {
			notify(error, true);
		}
		return;
	}
	const instanceActionButton = event.target.closest("[data-instance-action]");
	if (instanceActionButton) {
		const id = instanceActionButton.dataset.instanceId || "";
		const action = instanceActionButton.dataset.instanceAction || "";
		if (action === "stop" && !confirm("停止该实例的 Minecraft 与 MCDR？控制中心和其他实例不会停止。")) return;
		if (action === "restart" && !confirm("重启该实例的 Minecraft 与 MCDR？")) return;
		await runInstanceAction(id, action);
		return;
	}
	if (event.target.closest("#instance-workbench-delete")) {
		const button = event.target.closest("#instance-workbench-delete");
		const id = button?.dataset.instanceDelete || "";
		openInstanceDeleteDialog(id);
		return;
	}
	if (event.target.closest("#instance-delete-close, #instance-delete-cancel")) {
		closeDialog($("#instance-delete-dialog"));
		return;
	}
	const instanceFilter = event.target.closest("[data-instance-filter]");
	if (instanceFilter) {
		instanceState.filter = instanceFilter.dataset.instanceFilter || "all";
		renderInstances();
		return;
	}
	if (event.target.closest("#context-open-instances")) {
		setActiveView("instances");
		return;
	}
	if (event.target.closest("#overview-open-instances")) {
		setActiveView("instances");
		return;
	}
	if (event.target.closest("#overview-start-group")) {
		await runInstanceAction("", "start_all");
		return;
	}
	if (event.target.closest("#overview-stop-group")) {
		if (!confirm("停止群组内全部实例的 Minecraft 与 MCDR，并停止运行中的 Velocity 代理？控制中心会继续运行。")) return;
		await runInstanceAction("", "stop_all");
		return;
	}
	if (event.target.closest("#instance-migrate-open")) {
		openInstanceMigrateDialog();
		return;
	}
	if (event.target.closest("#migration-browse-directory")) {
		openDirectoryPicker($("#migration-source-directory")?.value.trim() || "");
		return;
	}
	if (event.target.closest("#instance-migrate-close, #instance-migrate-cancel")) {
		closeDialog($("#instance-migrate-dialog"));
		return;
	}
	if (event.target.closest("#directory-picker-close, #directory-picker-cancel")) {
		closeDialog($("#directory-picker-dialog"));
		return;
	}
	if (event.target.closest("#directory-picker-up")) {
		const parent = directoryPickerState.data?.parent;
		if (parent) await loadDirectoryBrowser(parent);
		return;
	}
	if (event.target.closest("#directory-picker-refresh")) {
		await loadDirectoryBrowser(directoryPickerState.data?.path || $("#directory-picker-path")?.value || "");
		return;
	}
	if (event.target.closest("#directory-picker-select")) {
		chooseServerDirectory(directoryPickerState.data?.path || "");
		return;
	}
	const directoryEnter = event.target.closest("[data-directory-enter]");
	if (directoryEnter) {
		await loadDirectoryBrowser(directoryEnter.dataset.directoryEnter || "");
		return;
	}
	const directoryPick = event.target.closest("[data-directory-pick]");
	if (directoryPick) {
		chooseServerDirectory(directoryPick.dataset.directoryPick || "");
		return;
	}
	if (event.target.closest("#migration-scan")) {
		await scanMigrationSource();
		return;
	}
	if (event.target.closest("#migration-import")) {
		await importMigrationSource();
		return;
	}
	const instanceSelect = event.target.closest("[data-instance-select]");
	if (instanceSelect) {
		await switchToInstance(instanceSelect.dataset.instanceSelect || "", "instance-manage");
		return;
	}
	const instanceEnter = event.target.closest("[data-instance-enter]");
	if (instanceEnter) {
		const id = instanceEnter.dataset.instanceEnter || "";
		if (instanceById(id)?.deleted) {
			notify(
				t(
					"instance.toast.consoleBlocked",
					null,
					"实例文件已删除或不完整，控制台操作已屏蔽；请直接清理实例登记",
				),
				true,
			);
			await switchToInstance(id, "instance-manage");
		} else {
			switchToInstance(id, "console");
		}
		return;
	}
	const instanceSwitch = event.target.closest("[data-instance-switch]");
	if (instanceSwitch) {
		switchToInstance(instanceSwitch.dataset.instanceSwitch || "");
		return;
	}
	if (event.target.closest("#instance-create-open")) {
		openInstanceCreateDialog();
		return;
	}
	if (event.target.closest("#instance-create-close, #instance-create-cancel")) {
		closeDialog($("#instance-create-dialog"));
		return;
	}
	if (event.target.closest("#instances-refresh")) {
		await loadInstances(true);
		return;
	}
	if (event.target.closest("#instance-back-overview")) {
		setActiveView("instances");
		return;
	}
	if (event.target.closest("#instances-start-all")) {
		await runInstanceAction("", "start_all");
		return;
	}
	if (event.target.closest("#instances-stop-all")) {
		if (!confirm("停止全部实例的 Minecraft 与 MCDR，并停止运行中的 Velocity 代理？控制中心会继续运行。")) return;
		await runInstanceAction("", "stop_all");
		return;
	}
	if (event.target.closest("#instances-velocity-start, #velocity-start")) {
		await runVelocityAction("start");
		return;
	}
	if (event.target.closest("#instances-velocity-stop, #velocity-stop")) {
		if (!confirm("停止 Velocity 代理并断开代理入口上的玩家？各 Minecraft 实例不会停止。")) return;
		await runVelocityAction("stop");
		return;
	}
	if (event.target.closest("#velocity-restart")) {
		if (!confirm("重启 Velocity 代理？代理入口上的玩家会短暂断线，后端 Minecraft 不受影响。")) return;
		await runVelocityAction("restart");
		return;
	}
	if (event.target.closest("#instances-velocity-download, #velocity-download")) {
		if (!confirm("从 PaperMC 官方下载最新的稳定 Velocity，校验 SHA-256 后保存到控制中心代理目录？")) return;
		await runVelocityAction("download");
		return;
	}
	if (event.target.closest("#instances-velocity-settings")) {
		activeSettingsTab = "velocity";
		setActiveView("settings");
		return;
	}
	if (event.target.closest("#velocity-install-mods")) {
		await runVelocityAction("install_backend_mods");
		return;
	}
	if (event.target.closest("#velocity-prepare-backends")) {
		if (!confirm("为所有启用实例配置 FabricProxy-Lite 转发，并把 server-ip 设为 127.0.0.1（仅允许本机连接后端）？修改前会备份，完成后需要重启 Minecraft 实例。")) return;
		await runVelocityAction("prepare_backends", { restrictLoopback: true });
		return;
	}
	if (event.target.closest("#velocity-use-free-port")) {
		const suggested = Number(velocityState?.suggestedPort || 0);
		const input = $("#velocity-config-form")?.elements?.port;
		if (suggested > 0 && input) {
			input.value = suggested;
			velocityFormDirty = true;
			notify(`已填入当前空闲端口 ${suggested}，请保存设置`);
		} else {
			notify("暂未找到可用端口，请手动填写其他端口", true);
		}
		return;
	}
	const restartManagerAction = event.target.closest("#restart-manager-settings");
	if (restartManagerAction) {
		await restartManagerService();
		return;
	}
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
	const downloadUpdateAction = event.target.closest(".download-update-action, .retry-download-action");
	if (downloadUpdateAction) {
		await downloadPendingUpdate();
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
		const command = commandChip.dataset.command || "";
		$("#console-command").value = command;
		if (!command.startsWith("!!")) {
			$("#command-player-toggle")?.setAttribute("aria-pressed", "false");
			$("#command-player-toggle")?.classList.remove("active");
			$("#command-player").hidden = true;
		}
		updateConsoleRouteHint();
		const helpDialog = $("#command-help-dialog");
		if (helpDialog?.open) {
			closeDialog(helpDialog);
			window.setTimeout(() => $("#console-command")?.focus(), 260);
		} else {
			$("#console-command").focus();
		}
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
		if (!permissionAccessState.editable) {
			notify("当前实例未运行，权限配置为只读模式；启动实例后才能修改", true);
			return;
		}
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
			setTimeout(() => {
				loadPlugins();
				loadCommandCatalog();
				loadPluginAvailability(true);
			}, 1000);
			setTimeout(loadCommandCatalog, 3500);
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
			notify(error, true);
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
		notify(error, true);
	}
});

$("#toggle-temporary-backups").addEventListener("click", () => {
	showTemporaryBackups = !showTemporaryBackups;
	loadBackups();
});

$$("[data-backup-tab]").forEach((button) => {
	button.addEventListener("click", () => setBackupTab(button.dataset.backupTab));
});

$("#pb-schedule-reload")?.addEventListener("click", loadBackupSchedule);
$("#pb-schedule-form")?.addEventListener("submit", saveBackupSchedule);
$("#pb-schedule-form")?.addEventListener("input", updateBackupScheduleFormState);
$("#pb-schedule-form")?.addEventListener("change", updateBackupScheduleFormState);

$("#pb-command").addEventListener("click", async () => {
	const command = prompt("输入 !!pb 之后的命令，例如：diff 1 2 或 tag 3 protected true");
	if (!command) return;
	try {
		await post("/api/v1/pb/command", { command });
		notify(`已提交 PB 命令：${command}`);
		renderActivity(`提交 PB 命令：${command}`);
		scheduleBackupRefresh();
	} catch (error) {
		notify(error, true);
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
		closeDialog($("#restore-dialog"));
		notify(`备份 #${restoreTarget} 的恢复任务已提交`);
		renderActivity(`提交恢复任务 #${restoreTarget}`);
		scheduleBackupRefresh();
	} catch (error) {
		notify(error, true);
	}
});

function showManagerShutdownOverlay(title, text, action = null, options = {}) {
	const overlay = $("#manager-shutdown-overlay");
	if (!overlay) return;
	const transition = options.update === true;
	const step = Math.max(0, Math.min(3, Number(options.step ?? 0)));
	const complete = transition && step >= 3;
	const restarting = transition
		? !complete
		: /重启/.test(String(title || "")) && !action;
	overlay.classList.toggle("restarting", restarting);
	overlay.classList.toggle("update-transition", transition);
	overlay.classList.toggle("complete", complete);
	const icon = $("#manager-shutdown-icon");
	if (icon) {
		icon.setAttribute(
			"data-lucide",
			action ? "unplug" : complete ? "circle-check" : restarting ? "rotate-cw" : "power-off",
		);
	}
	$("#manager-shutdown-title").textContent = title;
	$("#manager-shutdown-text").textContent = text;
	const steps = overlay.querySelectorAll("[data-transition-step]");
	steps.forEach((node) => {
		const index = Number(node.dataset.transitionStep);
		node.classList.toggle("done", transition && index < step);
		node.classList.toggle("active", transition && index === step && !complete);
		node.classList.toggle("complete", complete && index <= step);
	});
	const bar = $("#manager-transition-bar");
	if (bar) {
		const progress = [18, 46, 76, 100][step] ?? 18;
		bar.style.width = transition ? `${progress}%` : "18%";
	}
	const actionButton = $("#manager-shutdown-action");
	if (actionButton) {
		actionButton.classList.toggle("hidden", !action);
		actionButton.textContent = action?.label || "重新加载页面";
	}
	overlay.classList.remove("hidden");
	renderIcons();
}

function hideManagerShutdownOverlay() {
	const overlay = $("#manager-shutdown-overlay");
	overlay?.classList.add("hidden");
	overlay?.classList.remove("restarting", "update-transition", "complete");
	$("#manager-shutdown-action")?.classList.add("hidden");
}

function clearUpdateRestartTimeout() {
	if (updateRestartTimer) {
		clearTimeout(updateRestartTimer);
		updateRestartTimer = null;
	}
}

function scheduleUpdateRestartTimeout() {
	clearUpdateRestartTimeout();
	updateRestartTimer = setTimeout(() => {
		if (!updateRestartRequested) return;
		handleUpdateTimeout();
	}, 120000);
}

async function restartManagerService() {
	if (!confirm(
		"重启控制中心会重新加载管理后台、页面资源和配置，网页会短暂断开并自动恢复；运行中的 Minecraft 与 MCDR 不会被停止。确认继续？",
	)) {
		return;
	}
	closeServiceMenu();
	let previousInstanceId = "";
	try {
		const info = await api("/api/v1/manager/info");
		previousInstanceId = String(info.managerInstanceId || "");
	} catch {
		previousInstanceId = "";
	}
	managerRestartPreviousInstanceId = previousInstanceId;
	managerRestartRequested = true;
	managerRestartDisconnected = false;
	if (managerRestartTimer) {
		clearTimeout(managerRestartTimer);
		managerRestartTimer = null;
	}
	showManagerShutdownOverlay(
		"正在重启控制中心",
		"正在重载管理后台并等待重新连接；Minecraft 与 MCDR 将保持运行...",
	);
	try {
		const result = await post("/api/v1/manager/restart", { confirm: "restart" });
		showManagerShutdownOverlay(
			"控制中心正在重启",
			result.message || "正在重载管理后台，页面恢复连接后会自动刷新。",
		);
		managerRestartTimer = setTimeout(() => {
			if (!managerRestartRequested) return;
			managerRestartRequested = false;
			managerRestartDisconnected = false;
			managerRestartPreviousInstanceId = "";
			managerRestartTimer = null;
			showManagerShutdownOverlay(
				"控制中心重启未完成",
				"请检查控制中心日志，或重新运行服务端目录中的 PrimeBackup 启动脚本，然后重新加载页面。",
				{ label: "重新加载页面" },
			);
			notify("等待控制中心重启超时，请检查控制中心日志或重新运行启动脚本", true);
		}, 90000);
	} catch (error) {
		managerRestartRequested = false;
		managerRestartDisconnected = false;
		managerRestartPreviousInstanceId = "";
		if (managerRestartTimer) {
			clearTimeout(managerRestartTimer);
			managerRestartTimer = null;
		}
		hideManagerShutdownOverlay();
		notify(error.message || "重启控制中心失败", true);
	}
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

async function submitServiceAction(action, message, target = "") {
	const statusId = instanceState.supported ? getActiveInstanceId() : "";
	const pendingId = instanceState.supported ? statusId : "__single__";
	const currentItem = instanceState.supported ? instanceById(statusId) : null;
	const currentName = currentItem?.name || status?.config?.instanceName || t("instance.status.current", null, "当前实例");
	const stopping = Boolean(status?.mcdrOnline || status?.minecraftOnline || status?.minecraftActive);
	let pendingAction = "";
	if (action === "restart_all" || action === "restart_minecraft") {
		pendingAction = action === "restart_minecraft" ? "restart_mc" : "restart";
	} else if (action === "toggle_minecraft") {
		pendingAction = stopping ? "mc_stop" : "mc_start";
	} else if (action.includes("stop")
			|| (action === "toggle_all" && stopping)
			|| (action === "toggle_mcdr" && stopping)) {
		pendingAction = "stop";
	} else if (action.includes("start") || action === "toggle_all" || action === "toggle_mcdr") {
		pendingAction = "start";
	}
	const pending = Boolean(
		pendingId
		&& pendingAction
		&& beginLifecycleAction(pendingId, pendingAction)
	);
	try {
		await post("/api/v1/services/action", { action });
		notify(message);
		closeServiceMenu();
		if (instanceState.supported) await loadInstances(true);
		await refreshLifecycleStatus(statusId, target || "restart");
	} catch (error) {
		if (pending) clearLifecyclePending(pendingId);
		const failureTitle = pendingAction === "restart" || pendingAction === "restart_mc"
			? t("instance.toast.restartFailed", null, "重启失败")
			: pendingAction === "stop" || pendingAction === "mc_stop"
				? t("instance.toast.stopFailed", null, "停止失败")
				: pendingAction === "start" || pendingAction === "mc_start"
					? t("instance.toast.startFailed", null, "启动失败")
					: t("instance.toast.operationFailed", null, "操作失败");
		pushLifecycleToast(
			currentName,
			failureTitle,
			friendlyErrorText(error),
			"error",
		);
		notify(error, true);
	}
}

$("#service-toggle").addEventListener("click", async () => {
	const action = $("#service-toggle").dataset.action || "toggle_all";
	const stopping = Boolean(status?.mcdrOnline || status?.minecraftOnline || status?.minecraftActive);
	await submitServiceAction(
		action,
		stopping ? "已请求停止 Minecraft 与 MCDR" : "已请求启动 MCDR 与 Minecraft",
		stopping ? "stopped" : "running",
	);
});

$("#service-restart").addEventListener("click", async () => {
	await submitServiceAction("restart_all", "已请求一键重启 MCDR 与 Minecraft", "restart");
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
		stopping ? "mc_stopped" : "mc_running",
	);
});

$("#service-restart-minecraft").addEventListener("click", async () => {
	await submitServiceAction("restart_minecraft", "已请求仅重启 Minecraft", "mc_running");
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
		action === "stop_mcdr" ? "stopped" : "running",
	);
});

$$("dialog").forEach((dialog) => {
	dialog.addEventListener("cancel", (event) => {
		event.preventDefault();
		closeDialog(dialog);
	});
	dialog.addEventListener("submit", (event) => {
		if (!event.target.matches('form[method="dialog"]')) return;
		event.preventDefault();
		closeDialog(dialog, event.submitter?.value || "default");
	});
});

document.addEventListener("click", (event) => {
	if (!event.target.closest("#service-control")) closeServiceMenu();
});
document.addEventListener("keydown", (event) => {
	if (event.key === "Escape") closeServiceMenu();
});

function updateConsoleRouteHint() {
	const target = $("#command-route-hint");
	if (!target) return;
	const command = $("#console-command")?.value.trim() || "";
	const playerMode = $("#command-player-toggle")?.getAttribute("aria-pressed") === "true";
	let destination = "auto";
	let icon = "route";
	let label = "自动识别";
	if (playerMode) {
		if (command && !command.startsWith("!!")) {
			destination = "warning";
			icon = "triangle-alert";
			label = "需 !! 开头";
		} else {
			destination = "player";
			icon = "user-round";
			label = "玩家身份 · MCDR";
		}
	} else if (command.startsWith("!!")) {
		destination = "mcdr";
		icon = "terminal";
		label = "MCDR";
	} else if (command) {
		destination = "server";
		icon = "server";
		label = "Minecraft";
	}
	const routeKey = `${destination}|${icon}|${label}`;
	if (target.dataset.routeKey === routeKey) return;
	target.dataset.routeKey = routeKey;
	target.dataset.destination = destination;
	target.classList.toggle("warning", destination === "warning");
	target.innerHTML = `<i data-lucide="${icon}"></i><span>${escapeHtml(label)}</span>`;
	renderIcons();
}

$("#console-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const input = $("#console-command");
	const playerInput = $("#command-player");
	const command = input.value.trim();
	if (!command) return;
	const playerMode = $("#command-player-toggle")?.getAttribute("aria-pressed") === "true";
	if (playerMode && !command.startsWith("!!")) {
		updateConsoleRouteHint();
		notify("玩家身份模式只能执行以 !! 开头的 MCDR 命令", true);
		input.focus();
		return;
	}
	const player = playerInput.value.trim();
	if (playerMode && !player) {
		notify("请输入玩家 ID", true);
		playerInput.focus();
		return;
	}
	const kind = command.startsWith("!!") ? "mcdr" : "server";
	const source = playerMode ? "player" : "console";
	try {
		await post("/api/v1/commands/execute", {
			kind,
			source,
			player: playerMode ? player : "",
			command,
		});
		input.value = "";
		updateConsoleRouteHint();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#console-command").addEventListener("input", updateConsoleRouteHint);
$("#command-player-toggle").addEventListener("click", () => {
	const toggle = $("#command-player-toggle");
	const playerInput = $("#command-player");
	const enabled = toggle.getAttribute("aria-pressed") !== "true";
	toggle.setAttribute("aria-pressed", enabled ? "true" : "false");
	toggle.classList.toggle("active", enabled);
	playerInput.hidden = !enabled;
	updateConsoleRouteHint();
	(enabled ? playerInput : $("#console-command")).focus();
});

$$(".console-source-tab").forEach((tab) => {
	tab.addEventListener("click", () => setConsoleSource(tab.dataset.consoleSource));
});

$("#clear-console").addEventListener("click", () => {
	clearConsoleOutput();
});
$("#refresh-console").addEventListener("click", () => {
	Promise.all([loadLogs(), loadCommandCatalog()]);
});
$("#open-command-help").addEventListener("click", openCommandHelpDialog);
$("#close-command-help").addEventListener("click", () => closeDialog($("#command-help-dialog")));
$("#command-help-dialog").addEventListener("click", (event) => {
	if (event.target === $("#command-help-dialog")) closeDialog($("#command-help-dialog"));
});
$("#refresh-command-catalog").addEventListener("click", loadCommandCatalog);
$("#command-catalog-search").addEventListener("input", (event) => {
	commandCatalogState.query = event.target.value;
	renderCommandCatalog();
});
$("#command-catalog-filter").addEventListener("change", (event) => {
	commandCatalogState.filter = event.target.value;
	renderCommandCatalog();
});

const consoleOutput = $("#console-output");
consoleOutput.addEventListener("scroll", () => {
	closeConsoleContextMenu();
	const source = consoleOutput.dataset.source || consoleSource;
	const state = consoleViewportState[source] || (consoleViewportState[source] = {
		follow: true,
		scrollTop: 0,
		unread: 0,
	});
	state.scrollTop = consoleOutput.scrollTop;
	const nearBottom = isConsoleNearBottom(consoleOutput);
	state.follow = nearBottom;
	if (nearBottom) state.unread = 0;
	updateConsoleJumpButton();
}, { passive: true });

$("#console-jump-latest").addEventListener("click", () => {
	scrollConsoleToBottom(consoleSource);
});

consoleOutput.addEventListener("contextmenu", (event) => {
	event.preventDefault();
	openConsoleContextMenu(event.clientX, event.clientY);
});
consoleOutput.addEventListener("mousedown", (event) => {
	if (event.button === 1) event.preventDefault();
});
consoleOutput.addEventListener("auxclick", async (event) => {
	if (event.button !== 1) return;
	event.preventDefault();
	const selection = selectedConsoleText(consoleOutput);
	if (selection) {
		await copyConsoleSelection(selection);
		closeConsoleContextMenu();
	} else {
		await pasteClipboardIntoConsoleInput();
	}
});

const consoleCommandInput = $("#console-command");
consoleCommandInput.addEventListener("mousedown", (event) => {
	if (event.button === 1) event.preventDefault();
});
consoleCommandInput.addEventListener("auxclick", async (event) => {
	if (event.button !== 1) return;
	event.preventDefault();
	await pasteClipboardIntoConsoleInput();
});

$("#console-menu-copy").addEventListener("click", async () => {
	const text = consoleContextSelection;
	await copyConsoleSelection(text);
	closeConsoleContextMenu();
});
$("#console-menu-copy-all").addEventListener("click", async () => {
	await copyAllConsoleText();
	closeConsoleContextMenu();
});
$("#console-menu-select-all").addEventListener("click", () => {
	const wasOpen = !$("#console-context-menu").classList.contains("hidden");
	if (wasOpen) {
		$("#console-context-menu").classList.add("hidden");
	}
	selectAllConsoleOutput();
});
$("#console-menu-paste").addEventListener("click", async () => {
	closeConsoleContextMenu();
	await pasteClipboardIntoConsoleInput();
});
$("#console-menu-jump").addEventListener("click", () => {
	closeConsoleContextMenu();
	scrollConsoleToBottom(consoleSource);
});
$("#console-menu-clear").addEventListener("click", () => {
	clearConsoleOutput();
});

document.addEventListener("pointerdown", (event) => {
	const menu = $("#console-context-menu");
	if (menu && !menu.classList.contains("hidden") && !menu.contains(event.target)) {
		closeConsoleContextMenu();
	}
}, true);
document.addEventListener("selectionchange", () => {
	const menu = $("#console-context-menu");
	if (menu && !menu.classList.contains("hidden")) updateConsoleContextMenuState();
});
window.addEventListener("resize", closeConsoleContextMenu);
window.addEventListener("blur", closeConsoleContextMenu);
document.addEventListener("keydown", (event) => {
	if (!document.hasFocus()) return;
	if (event.key === "Escape") {
		closeConsoleContextMenu();
		return;
	}
	if (activeView !== "console") return;
	const modifier = event.ctrlKey || event.metaKey;
	if (!modifier || event.altKey) return;
	const key = event.key.toLowerCase();
	if (key === "l" && event.target?.closest?.('[data-panel="console"]')) {
		event.preventDefault();
		clearConsoleOutput();
		return;
	}
	if (key === "a" && event.target === consoleOutput) {
		event.preventDefault();
		selectAllConsoleOutput();
	}
});

$("#open-guide").addEventListener("click", openGuide);
$("#open-global-search")?.addEventListener("click", openGlobalSearch);
$("#global-search-input")?.addEventListener("input", () => {
	window.clearTimeout(globalSearchState.timer);
	globalSearchState.timer = window.setTimeout(refreshGlobalSearch, 140);
});
$("#global-search-input")?.addEventListener("keydown", (event) => {
	if (event.key === "ArrowDown" || event.key === "ArrowUp") {
		event.preventDefault();
		const count = globalSearchState.items.length;
		if (!count) return;
		const delta = event.key === "ArrowDown" ? 1 : -1;
		globalSearchState.selectedIndex = (globalSearchState.selectedIndex + delta + count) % count;
		renderGlobalSearch();
		return;
	}
	if (event.key === "Enter") {
		event.preventDefault();
		executeGlobalSearchItem(globalSearchState.selectedIndex);
		return;
	}
	if (event.key === "Escape") {
		event.preventDefault();
		closeGlobalSearch();
	}
});
$("#global-search-results")?.addEventListener("click", (event) => {
	const item = event.target.closest("[data-global-search-index]");
	if (!item) return;
	executeGlobalSearchItem(Number(item.dataset.globalSearchIndex));
});
$("#global-search-dialog")?.addEventListener("click", (event) => {
	if (event.target === $("#global-search-dialog")) closeGlobalSearch();
});
$("#global-search-dialog")?.addEventListener("close", () => {
	globalSearchState.open = false;
	globalSearchState.loading = false;
});
document.addEventListener("keydown", (event) => {
	if (!document.hasFocus()) return;
	const modifier = event.ctrlKey || event.metaKey;
	if (!modifier || event.altKey || event.shiftKey) return;
	const key = event.key.toLowerCase();
	if (key === "f") {
		event.preventDefault();
		if (globalSearchState.open) {
			$("#global-search-input")?.focus();
			$("#global-search-input")?.select();
		} else {
			openGlobalSearch();
		}
	}
});
$("#close-guide").addEventListener("click", () => closeDialog($("#guide-dialog")));
$("#accept-guide").addEventListener("click", () => closeDialog($("#guide-dialog")));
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
	await loadPluginAvailability(true);
	await loadPluginCatalogue();
	await loadCommandCatalog();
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
	const button = $("#plugin-check-update");
	const original = button.innerHTML;
	button.disabled = true;
	button.classList.add("is-busy");
	button.innerHTML = '<i data-lucide="loader-circle"></i>正在检查插件更新...';
	renderIcons();
	setPluginActionFeedback("正在请求 MCDR 检查已安装插件更新并等待结果...");
	try {
		const baseline = await readMcdrLogSnapshot();
		await post("/api/v1/commands/execute", {
			kind: "mcdr",
			source: "console",
			command: "!!MCDR plugin checkupdate",
		});
		const result = await waitForMcdrLogResult(
			baseline,
			/(所有已安装的 .* 个插件均为最新版本|找到了 \d+ 个可更新的插件|可更新的插件|依赖解析失败)/i,
			40,
		);
		if (result) {
			setPluginActionFeedback(`插件更新检查结果：${result}`);
			notify(result);
		} else {
			setPluginActionFeedback("已提交插件更新检查，但 30 秒内未收到完成日志，请查看控制台。", true);
			notify("插件更新检查暂无返回，请查看控制台", true);
		}
	} catch (error) {
		const message = friendlyBridgeError(error.message);
		setPluginActionFeedback(`插件更新检查失败：${message}`, true);
		notify(message, true);
	} finally {
		button.disabled = false;
		button.classList.remove("is-busy");
		button.innerHTML = original;
		renderIcons();
	}
});
$("#reload-all-plugins").addEventListener("click", async () => {
	const button = $("#reload-all-plugins");
	const original = button.innerHTML;
	button.disabled = true;
	button.classList.add("is-busy");
	button.innerHTML = '<i data-lucide="loader-circle"></i>正在重载...';
	renderIcons();
	setPluginActionFeedback("正在请求 MCDR 重载全部已加载插件...");
	try {
		await post("/api/v1/mcdr/plugins/action", { action: "reloadall" });
		await new Promise((resolve) => setTimeout(resolve, 1200));
		await loadPlugins();
		await loadPluginAvailability(true);
		await loadCommandCatalog();
		const message = "MCDR 已重载全部插件，插件列表已刷新。";
		setPluginActionFeedback(message);
		notify(message);
	} catch (error) {
		const message = friendlyBridgeError(error.message);
		setPluginActionFeedback(`重载全部插件失败：${message}`, true);
		notify(message, true);
	} finally {
		button.disabled = false;
		button.classList.remove("is-busy");
		button.innerHTML = original;
		renderIcons();
	}
});
$("#copy-plugin-freeze").addEventListener("click", async () => {
	const button = $("#copy-plugin-freeze");
	const original = button.innerHTML;
	button.disabled = true;
	try {
		const data = await api("/api/v1/mcdr/plugins/freeze");
		if (!data.count || !data.text) {
			const message = "当前没有可导出的 MCDR 插件冻结条目。";
			setPluginActionFeedback(message);
			notify(message);
			return;
		}
		await copyTextValue(data.text, `已复制 ${data.count} 项插件冻结清单`);
		setPluginActionFeedback(`已生成 ${data.count} 项插件冻结清单，并复制到剪贴板。`);
	} catch (error) {
		const message = friendlyBridgeError(error.message);
		setPluginActionFeedback(`复制插件冻结清单失败：${message}`, true);
		notify(message, true);
	} finally {
		button.disabled = false;
		button.innerHTML = original;
		renderIcons();
	}
});
$("#refresh-audit").addEventListener("click", loadAudit);
$("#audit-instance-filter")?.addEventListener("change", loadAudit);
$("#audit-category-filter")?.addEventListener("change", loadAudit);
$("#audit-search")?.addEventListener("input", () => {
	clearTimeout(auditFilterTimer);
	auditFilterTimer = setTimeout(loadAudit, 260);
});
document.addEventListener("click", (event) => {
	const stat = event.target.closest("[data-audit-instance]");
	if (!stat) return;
	const select = $("#audit-instance-filter");
	if (select) select.value = stat.dataset.auditInstance || "all";
	loadAudit();
});
$("#refresh-players").addEventListener("click", loadPlayers);
$("#whitelist-add-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	if (!playerAccessState.editable) {
		notify("当前实例未运行，玩家配置为只读模式；启动实例后才能修改", true);
		return;
	}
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
	if (!playerAccessState.editable) {
		notify("当前实例未运行，玩家配置为只读模式；启动实例后才能修改", true);
		return;
	}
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
	if (!playerAccessState.editable) {
		notify("当前实例未运行，玩家配置为只读模式；启动实例后才能修改", true);
		return;
	}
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
	if (!permissionAccessState.editable) {
		notify("当前实例未运行，权限配置为只读模式；启动实例后才能修改", true);
		return;
	}
	const player = $("#permission-player").value.trim();
	const level = $("#permission-level").value;
	if (!player) {
		notify("请输入玩家 ID", true);
		return;
	}
	try {
		const result = await post("/api/v1/mcdr/permissions/action", { action: "set", player, level });
		notify(`已将 ${result.player || player} 设置为 ${result.level || level}`);
		$("#permission-player").value = "";
		loadPermissions();
	} catch (error) {
		notify(error.message, true);
	}
});
$("#reload-permissions").addEventListener("click", async () => {
	if (!permissionAccessState.editable) {
		notify("当前实例未运行，权限配置为只读模式；启动实例后才能重新加载", true);
		return;
	}
	try {
		await post("/api/v1/mcdr/permissions/action", { action: "reload" });
		notify("permission.yml 已重新加载");
		loadPermissions();
	} catch (error) {
		notify(error.message, true);
	}
});
$("#default-permission").addEventListener("change", async (event) => {
	if (!permissionAccessState.editable) {
		event.target.value = permissionAccessState.defaultLevel;
		notify("当前实例未运行，权限配置为只读模式；启动实例后才能修改", true);
		return;
	}
	try {
		await post("/api/v1/mcdr/permissions/action", {
			action: "setdefault",
			level: event.target.value,
		});
		permissionAccessState.defaultLevel = event.target.value;
		notify("默认权限已更新");
	} catch (error) {
		event.target.value = permissionAccessState.defaultLevel;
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
		"catalogue_meta_cache_ttl", "catalogue_meta_fetch_timeout",
		"plugin_download_timeout", "catalogue_meta_url", "plugin_download_url",
		"plugin_pip_install_extra_args",
	]) {
		if (form.elements[name]) data[name] = form.elements[name].value.trim();
	}
	for (const name of ["plugin_directories", "custom_handlers", "custom_info_reactors"]) {
		const input = form.elements[name];
		const lines = String(input?.value || "")
			.split(/\r?\n/)
			.map((line) => line.trim())
			.filter(Boolean);
		data[name] = name === "plugin_directories" ? lines : (lines.length ? lines : null);
	}
	if (!data.plugin_directories.length) {
		showSettingsSaveStatus("MCDR 配置校验失败：至少需要一个插件目录。", true);
		notify("至少需要一个插件目录", true);
		return;
	}
	for (const [field, minimum, maximum, label] of [
		["catalogue_meta_cache_ttl", 0, 604800, "插件目录缓存 TTL"],
		["catalogue_meta_fetch_timeout", 0.1, 300, "插件目录拉取超时"],
		["plugin_download_timeout", 0.1, 300, "插件下载超时"],
	]) {
		const number = Number(data[field]);
		if (!Number.isFinite(number) || number < minimum || number > maximum) {
			showSettingsSaveStatus(`MCDR 配置校验失败：${label}必须在 ${minimum}-${maximum} 之间。`, true);
			notify(`${label}必须在 ${minimum}-${maximum} 之间`, true);
			return;
		}
	}
	for (const field of ["catalogue_meta_url", "plugin_download_url"]) {
		if (data[field] && !safeHttpUrl(data[field])) {
			showSettingsSaveStatus("MCDR 配置校验失败：目录/下载地址必须是 http 或 https URL。", true);
			notify("目录/下载地址必须是 http 或 https URL", true);
			return;
		}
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
	for (const field of [
		"catalogue_meta_cache_ttl", "catalogue_meta_fetch_timeout",
		"plugin_download_timeout", "catalogue_meta_url", "plugin_download_url",
		"plugin_pip_install_extra_args",
	]) {
		const before = snapshot[field] ?? "";
		if (String(data[field] ?? "") !== String(before)) {
			changes.push({
				field,
				before,
				after: data[field],
				changed: true,
				important: true,
			});
		}
	}
	for (const field of ["plugin_directories", "custom_handlers", "custom_info_reactors"]) {
		const before = Array.isArray(snapshot[field])
			? snapshot[field].join("\n")
			: "";
		const after = Array.isArray(data[field]) ? data[field].join("\n") : "";
		if (before !== after) {
			changes.push({
				field,
				before,
				after,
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
		if (changes.some((change) => ["custom_handlers", "custom_info_reactors"].includes(change.field))) {
			warningList.push("自定义 Handler 与信息反应器由插件提供，配置错误可能导致 MCDR 启动失败，请先在控制台验证");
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
	const button = $("#mcdr-check-update");
	if (!button || button.disabled) return;
	const original = button.innerHTML;
	button.disabled = true;
	button.classList.add("is-busy");
	button.innerHTML = '<i data-lucide="loader-circle"></i>正在检查 MCDR 更新...';
	renderIcons();
	setMcdrActionFeedback("正在向 MCDR 提交更新检查，并等待 MCDR 返回结果...");
	try {
		const baseline = await readMcdrLogSnapshot();
		await post("/api/v1/mcdr/action", { action: "checkupdate" });
		const result = await waitForMcdrUpdateResult(baseline);
		if (result) {
			setMcdrActionFeedback(`MCDR 更新检查结果：${result}`);
			notify(result);
		} else {
			const message = "已提交更新检查，但 25 秒内未收到 MCDR 结果。请打开控制台查看 MCDR 日志，或确认 MCDR 可以访问 GitHub。";
			setMcdrActionFeedback(message, true);
			notify("MCDR 更新检查暂无返回，请查看控制台", true);
		}
	} catch (error) {
		const message = friendlyBridgeError(error.message);
		setMcdrActionFeedback(`MCDR 更新检查失败：${message}`, true);
		notify(message, true);
	} finally {
		button.disabled = false;
		button.classList.remove("is-busy");
		button.innerHTML = original;
		renderIcons();
		loadMcdrStatus();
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
$("#mcdr-reload-config").addEventListener("click", async (event) => {
	await runMcdrPanelAction(event.currentTarget, {
		busy: "正在重载配置...",
		start: "正在请求 MCDR 重载 config.yml...",
		failurePrefix: "重载配置失败",
		execute: () => post("/api/v1/mcdr/action", { action: "reloadconfig" }),
		complete: async () => {
			await new Promise((resolve) => setTimeout(resolve, 800));
			await loadMcdrConfig();
			await loadMcdrStatus();
			return {
				message: "MCDR 配置已重载，设置表单已刷新。",
				warning: false,
			};
		},
	});
});

$("#mcdr-reload-plugins").addEventListener("click", async (event) => {
	await runMcdrPanelAction(event.currentTarget, {
		busy: "正在重载插件...",
		start: "正在请求 MCDR 重载发生变化的插件并等待结果...",
		failurePrefix: "重载插件失败",
		resultPattern: /(刷新所有变更的插件|重载变化的插件|重载.*插件|Fail to reload changed plugins)/i,
		attempts: 20,
		execute: () => post("/api/v1/mcdr/action", { action: "reloadplugins" }),
		complete: async (result) => {
			await new Promise((resolve) => setTimeout(resolve, 800));
			await loadPlugins();
			await loadPluginAvailability(true);
			await loadCommandCatalog();
			await loadMcdrStatus();
			return {
				message: result
					? `MCDR 插件重载结果：${result}`
					: "已请求重载变更插件，插件列表已刷新。",
				warning: /(失败|fail)/i.test(result),
			};
		},
	});
});

$("#mcdr-refresh-meta").addEventListener("click", async (event) => {
	await runMcdrPanelAction(event.currentTarget, {
		busy: "正在刷新插件目录...",
		start: "正在请求 MCDR 重新拉取插件仓库元数据并等待完成...",
		failurePrefix: "刷新插件目录失败",
		resultPattern: /(已更新插件仓库元数据|插件仓库元数据.*失败|Failed to update plugin catalogue)/i,
		attempts: 40,
		execute: () => post("/api/v1/commands/execute", {
			kind: "mcdr",
			source: "console",
			command: "!!MCDR plugin refreshmeta",
		}),
		complete: async (result) => {
			await loadPluginCatalogue({ force: true });
			if (result && /(失败|fail)/i.test(result)) {
				return { message: `刷新插件目录结果：${result}`, warning: true };
			}
			return {
				message: result
					? `刷新插件目录结果：${result}`
					: "已提交插件目录刷新请求，但 30 秒内未收到完成日志；页面目录已尝试刷新。",
				warning: !result,
			};
		},
	});
});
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
async function sendRconCommand() {
	const command = $("#rcon-command").value.trim();
	if (!command) return;
	try {
		const data = await post("/api/v1/mcdr/rcon", { command });
		$("#rcon-response").textContent = data.response || "(无返回内容)";
	} catch (error) {
		$("#rcon-response").textContent = error.message;
	}
}
$("#rcon-send").addEventListener("click", sendRconCommand);
$("#rcon-command").addEventListener("keydown", (event) => {
	if (event.key !== "Enter") return;
	event.preventDefault();
	sendRconCommand();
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

$("#validate-db").addEventListener("click", startDatabaseValidation);

$("#settings-confirm-cancel").addEventListener("click", () => {
	const dialog = $("#settings-confirm-dialog");
	closeDialog(dialog, "cancel");
});
$("#settings-confirm-save").addEventListener("click", () => {
	const dialog = $("#settings-confirm-dialog");
	closeDialog(dialog, "confirm");
});
$("#settings-confirm-dialog").addEventListener("close", () => {
	const resolver = settingsConfirmResolver;
	settingsConfirmResolver = null;
	if (resolver) {
		resolver($("#settings-confirm-dialog").returnValue === "confirm");
	}
});

$("#instance-transfer-address")?.addEventListener("input", () => {
	instanceTransferDirty = true;
});

$("#instance-transfer-form")?.addEventListener("submit", async (event) => {
	event.preventDefault();
	if (!instanceState.supported) return;
	const input = $("#instance-transfer-address");
	const button = $("#save-instance-transfer-address");
	if (!input) return;
	if (button) button.disabled = true;
	try {
		const result = await post("/api/v1/instances/update", {
			id: getActiveInstanceId(),
			transferAddress: input.value.trim(),
		});
		instanceTransferDirty = false;
		await loadInstances(true);
		syncInstanceTransferAddress(true);
		const effective = result?.instance?.transferTarget || "-";
		showPanelSaveStatus("#instance-transfer-status", `切服地址已保存（当前生效：${effective}）`, false);
		notify(`切服地址已保存：${effective}`);
	} catch (error) {
		showPanelSaveStatus("#instance-transfer-status", `保存切服地址失败：${error.message}`, true);
		notify(error.message, true);
	} finally {
		if (button) button.disabled = false;
	}
});

$("#settings-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const saveButtons = $$("#save-settings, #save-settings-network");
	if (saveButtons.some((button) => button.disabled)) return;
	const data = {};
	for (const control of document.querySelectorAll('[form="settings-form"][name]')) {
		if (control.disabled || control.readOnly) continue;
		data[control.name] = control.type === "checkbox" ? control.checked : control.value;
	}
	saveButtons.forEach((button) => { button.disabled = true; });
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
		if (instanceState.supported) {
			const registryChanges = { id: getActiveInstanceId() };
			if (Object.prototype.hasOwnProperty.call(data, "autoStartServer")) {
				registryChanges.autoStart = Boolean(data.autoStartServer);
			}
			if (typeof data.instanceName === "string" && data.instanceName.trim()) {
				registryChanges.name = data.instanceName.trim();
			}
			await post("/api/v1/instances/update", registryChanges);
			settingsDirty = false;
			await loadInstances(true);
			applyInstanceAutoStartOverride(true);
		} else {
			settingsDirty = false;
		}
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
		if ((validation.changes || []).some((change) => change.field === "memoryMb")) {
			await loadMinecraftStartup();
		}
	} catch (error) {
		showSettingsSaveStatus(`保存失败：${error.message}`, true);
		notify(error.message, true);
	} finally {
		saveButtons.forEach((button) => { button.disabled = false; });
	}
});
document.addEventListener("input", (event) => {
	if (event.target?.matches?.('[form="settings-form"]')) settingsDirty = true;
});
document.addEventListener("change", (event) => {
	if (event.target?.matches?.('[form="settings-form"]')) settingsDirty = true;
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
		+ `保存前会备份：${displayPath(lastPortStatus?.serverPropertiesPath || "server.properties")}\n确认继续？`,
	)) {
		return;
	}
	try {
		const result = await post("/api/v1/ports/minecraft", { port });
		showSettingsSaveStatus(
			`Minecraft 服务端端口保存成功：${result.minecraftPort}。配置文件 ${displayPath(result.path)} 已备份。`,
			false,
		);
		notify("Minecraft 服务端端口保存成功", false);
		await loadPortStatus();
		await loadStatus();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#minecraft-config-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const form = event.currentTarget;
	const button = $("#save-minecraft-config");
	const previous = minecraftConfigSnapshot?.values || {};
	const changes = {};
	const displayChanges = [];
	for (const control of [...form.elements]) {
		if (!control.name || control.readOnly || control.disabled) continue;
		const after = control.type === "checkbox" ? control.checked : control.value;
		const before = previous[control.name];
		const changed = control.type === "checkbox"
			? Boolean(before) !== after
			: String(before ?? "") !== String(after ?? "");
		if (!changed) continue;
		changes[control.name] = after;
		displayChanges.push({ field: control.name, before, after });
	}
	if (!displayChanges.length) {
		showPanelSaveStatus("#minecraft-config-status", "Minecraft 配置没有变化。", false);
		notify("Minecraft 配置没有变化");
		return;
	}
	const confirmed = await confirmImportantSettings({
		changes: displayChanges,
		warnings: [
			"保存前会自动备份当前 server.properties。",
			"大部分配置需要重启 Minecraft 后才生效。",
		],
		requiresServiceRestart: true,
		requiresManagerRestart: false,
		requiresRestart: false,
		important: true,
	});
	if (!confirmed) {
		showPanelSaveStatus("#minecraft-config-status", "已取消保存，server.properties 未修改。", false);
		return;
	}
	if (button) button.disabled = true;
	try {
		const result = await post("/api/v1/minecraft/config", changes);
		minecraftConfigSnapshot = result;
		fillMinecraftConfigForm(result.values);
		showPanelSaveStatus(
			"#minecraft-config-status",
			`已保存 ${result.updated?.length || 0} 项 Minecraft 配置并备份原文件；重启 Minecraft 后生效。`,
			false,
		);
		notify("Minecraft 配置保存成功");
		await loadPortStatus();
	} catch (error) {
		showPanelSaveStatus("#minecraft-config-status", `Minecraft 配置保存失败：${error.message}`, true);
		notify(error.message, true);
	} finally {
		if (button) button.disabled = false;
	}
});

$("#minecraft-startup-form").addEventListener("submit", async (event) => {
	event.preventDefault();
	const form = event.currentTarget;
	const button = $("#save-minecraft-startup");
	const beforeJvm = String(minecraftStartupSnapshot?.extraJvmArgs || "").trim();
	const beforeServer = String(minecraftStartupSnapshot?.extraServerArgs || "").trim();
	const afterJvm = form.elements.extraJvmArgs.value.trim();
	const afterServer = form.elements.extraServerArgs.value.trim();
	const displayChanges = [];
	if (beforeJvm !== afterJvm) {
		displayChanges.push({ field: "extraJvmArgs", before: beforeJvm, after: afterJvm });
	}
	if (beforeServer !== afterServer) {
		displayChanges.push({ field: "extraServerArgs", before: beforeServer, after: afterServer });
	}
	if (!displayChanges.length) {
		showPanelSaveStatus("#minecraft-startup-status", "Minecraft 启动参数没有变化。", false);
		notify("Minecraft 启动参数没有变化");
		return;
	}
	const confirmed = await confirmImportantSettings({
		changes: displayChanges,
		warnings: [
			"保存前会自动备份当前 MCDR config.yml。",
			"启动参数修改后必须重启 MCDR 与 Minecraft 才会生效。",
		],
		requiresServiceRestart: true,
		requiresManagerRestart: false,
		requiresRestart: false,
		important: true,
	});
	if (!confirmed) {
		showPanelSaveStatus("#minecraft-startup-status", "已取消保存，启动参数未修改。", false);
		return;
	}
	if (button) button.disabled = true;
	try {
		const result = await post("/api/v1/minecraft/startup", {
			extraJvmArgs: afterJvm,
			extraServerArgs: afterServer,
		});
		minecraftStartupSnapshot = result;
		$("#minecraft-startup-command").textContent = result.commandDisplay || "（当前启动命令为空）";
		form.elements.extraJvmArgs.value = result.extraJvmArgs || "";
		form.elements.extraServerArgs.value = result.extraServerArgs || "";
		showPanelSaveStatus(
			"#minecraft-startup-status",
			`Minecraft 启动参数保存成功；请重启 MCDR 与 Minecraft 后生效。`,
			false,
		);
		notify("Minecraft 启动参数保存成功");
	} catch (error) {
		showPanelSaveStatus("#minecraft-startup-status", `Minecraft 启动参数保存失败：${error.message}`, true);
		notify(error.message, true);
	} finally {
		if (button) button.disabled = false;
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

async function logoutCurrentSession() {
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
}

$("#logout-admin").addEventListener("click", logoutCurrentSession);
$("#topbar-logout")?.addEventListener("click", logoutCurrentSession);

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
	const backend = document.querySelector('[form="settings-form"][name="runtimeBackend"]')?.value || "BUNDLED_CPYTHON";
	try {
		await post("/api/v1/runtime/install", { path, backend });
		notify("运行时包已安装");
		await loadStatus();
	} catch (error) {
		notify(error.message, true);
	}
});

$("#instance-switcher")?.addEventListener("change", (event) => {
	switchToInstance(event.target.value);
});
$("#manage-instance-select")?.addEventListener("change", (event) => {
	switchToInstance(event.target.value, "instance-manage");
});

$("#velocity-config-form")?.addEventListener("input", () => {
	velocityFormDirty = true;
});

$("#velocity-config-form")?.addEventListener("submit", async (event) => {
	event.preventDefault();
	const form = event.currentTarget;
	const payload = {
		enabled: Boolean(form.elements.enabled?.checked),
		autoStart: Boolean(form.elements.autoStart?.checked),
		onlineMode: Boolean(form.elements.onlineMode?.checked),
		bindHost: form.elements.bindHost?.value.trim() || "0.0.0.0",
		port: Number(form.elements.port?.value || 0),
		memoryMb: Number(form.elements.memoryMb?.value || 0),
		motd: form.elements.motd?.value.trim() || "",
	};
	if (payload.enabled && !velocityState?.enabled) {
		if (!confirm("启用 Velocity 后，玩家应连接代理入口，后端需要安装 FabricProxy-Lite。现有端口和 server.properties 不会被自动修改。确认保存并启用？")) {
			return;
		}
	}
	if (!payload.enabled && velocityState?.running) {
		if (!confirm("关闭代理模式不会自动停止正在运行的 Velocity。保存后请在代理控制区手动停止代理。确认继续？")) {
			return;
		}
	}
	const button = $("#velocity-save");
	if (button) button.disabled = true;
	try {
		const result = await post("/api/v1/control/velocity", payload);
		velocityFormDirty = false;
		velocityState = result;
		renderVelocityWidgets();
		showPanelSaveStatus("#velocity-save-status", result.message || "Velocity 设置已保存", false);
		notify(result.message || "Velocity 设置已保存");
		await loadInstances(true);
	} catch (error) {
		showPanelSaveStatus("#velocity-save-status", error.message || "保存 Velocity 设置失败", true);
		notify(error.message || "保存 Velocity 设置失败", true);
	} finally {
		if (button) button.disabled = false;
	}
});

$("#instance-create-form")?.addEventListener("submit", async (event) => {
	event.preventDefault();
	const button = $("#instance-create-submit");
	const payload = {
		id: $("#instance-id")?.value.trim() || "",
		name: $("#instance-name")?.value.trim() || "",
		role: $("#instance-role")?.value || "custom",
		description: $("#instance-description")?.value.trim() || "",
		autoStart: Boolean($("#instance-auto-start")?.checked),
	};
	if (!payload.id || !payload.name) {
		notify("请填写实例 ID 和显示名称", true);
		return;
	}
	if (button) button.disabled = true;
	try {
		const created = await post("/api/v1/instances", payload);
		notify(`实例 ${created.name || payload.name} 已创建`);
		closeDialog($("#instance-create-dialog"));
		await loadInstances(true);
	} catch (error) {
		notify(error.message || "创建实例失败", true);
	} finally {
		if (button) button.disabled = false;
	}
});

$("#instance-delete-dialog")?.addEventListener("input", syncInstanceDeleteDialogState);
$("#instance-delete-dialog")?.addEventListener("change", syncInstanceDeleteDialogState);
$("#instance-delete-form")?.addEventListener("submit", async (event) => {
	event.preventDefault();
	await submitInstanceDelete();
});
$("#instance-delete-dialog")?.addEventListener("close", () => {
	if (!instanceDeleteState.busy) {
		instanceDeleteState = { id: "", name: "", busy: false };
	}
});

$("#directory-picker-path-form")?.addEventListener("submit", async (event) => {
	event.preventDefault();
	const path = $("#directory-picker-path")?.value.trim() || "";
	await loadDirectoryBrowser(path);
});

$("#instance-migrate-form")?.addEventListener("input", (event) => {
	if (event.target?.closest?.("#instance-migrate-form")) {
		invalidateMigrationScan();
	}
});

$("#instance-migrate-form")?.addEventListener("change", (event) => {
	if (event.target?.closest?.("#instance-migrate-form")) {
		invalidateMigrationScan();
	}
});
$("#instance-migrate-dialog")?.addEventListener("cancel", (event) => {
	if (!migrationState.importing) return;
	event.preventDefault();
	event.stopImmediatePropagation();
	notify("正在导入平行服务器，请等待复制完成");
}, true);

$$("[data-settings-tab]").forEach((button) => {
	button.addEventListener("click", () => setSettingsTab(button.dataset.settingsTab));
});

$$("[data-instance-detail-tab]").forEach((button) => {
	button.addEventListener("click", () => setInstanceDetailTab(button.dataset.instanceDetailTab));
});

$("#open-access-sync-from-players")?.addEventListener("click", () => openSyncView("access"));
$("#open-access-sync-from-permissions")?.addEventListener("click", () => openSyncView("access"));
$("#open-backup-sync")?.addEventListener("click", () => openSyncView("backup"));
$("#sync-refresh")?.addEventListener("click", async () => {
	await loadInstances(true);
	loadSyncView();
	notify("已刷新跨实例同步数据");
});
$("#sync-source-select")?.addEventListener("change", (event) => {
	setSyncSource(event.target.value);
});
$("#sync-target-list")?.addEventListener("change", (event) => {
	const checkbox = event.target.closest("[data-sync-target]");
	if (!checkbox) return;
	if (checkbox.checked) syncState.targetIds.add(checkbox.dataset.syncTarget);
	else syncState.targetIds.delete(checkbox.dataset.syncTarget);
	renderSyncTargets();
	invalidateSyncPreview();
});
$("#sync-target-clear")?.addEventListener("click", () => {
	syncState.targetIds.clear();
	renderSyncTargets();
	invalidateSyncPreview();
});
$$(".sync-tab").forEach((button) => {
	button.addEventListener("click", () => setSyncTab(button.dataset.syncTab));
});
$("#access-sync-player-list")?.addEventListener("change", (event) => {
	const checkbox = event.target.closest("[data-access-sync-player]");
	if (!checkbox) return;
	const key = String(checkbox.dataset.accessSyncPlayer || "").toLowerCase();
	if (checkbox.checked) syncState.selectedPlayers.add(key);
	else syncState.selectedPlayers.delete(key);
	checkbox.closest(".access-sync-player")?.classList.toggle("selected", checkbox.checked);
	updateSyncBadges();
	invalidateSyncPreview();
});
for (const selector of ["#access-sync-player-search", "#access-sync-level-filter"]) {
	$(selector)?.addEventListener("input", () => {
		renderSyncPlayers();
		invalidateSyncPreview();
	});
}
$("#access-sync-level-filter")?.addEventListener("change", () => {
	renderSyncPlayers();
	invalidateSyncPreview();
});
$("#access-sync-select-visible")?.addEventListener("click", () => {
	for (const player of filteredSyncPlayers()) {
		syncState.selectedPlayers.add(String(player.name).toLowerCase());
	}
	renderSyncPlayers();
	invalidateSyncPreview();
});
$("#access-sync-clear-players")?.addEventListener("click", () => {
	syncState.selectedPlayers.clear();
	renderSyncPlayers();
	invalidateSyncPreview();
});
$$('input[name="access-sync-scope"]').forEach((input) => {
	input.addEventListener("change", () => {
		updateAccessScopeState();
		invalidateSyncPreview();
	});
});
$$('input[name="access-sync-section"], input[name="access-sync-mode"], input[name="content-sync-section"], input[name="content-sync-mode"]').forEach((input) => {
	input.addEventListener("change", () => {
		updateSyncBadges();
		invalidateSyncPreview();
	});
});
$("#sync-backup-search")?.addEventListener("input", () => {
	renderSyncBackups();
	invalidateSyncPreview();
});
$("#sync-backup-list")?.addEventListener("change", (event) => {
	const checkbox = event.target.closest("[data-sync-backup]");
	if (!checkbox) return;
	const key = String(checkbox.dataset.syncBackup || "");
	if (checkbox.checked) syncState.selectedBackups.add(key);
	else syncState.selectedBackups.delete(key);
	checkbox.closest(".sync-backup-item")?.classList.toggle("selected", checkbox.checked);
	updateSyncBadges();
	invalidateSyncPreview();
});
$("#sync-backup-select-visible")?.addEventListener("click", () => {
	for (const backup of filteredSyncBackups()) {
		syncState.selectedBackups.add(String(backup.id));
	}
	renderSyncBackups();
	invalidateSyncPreview();
});
$("#sync-backup-clear")?.addEventListener("click", () => {
	syncState.selectedBackups.clear();
	renderSyncBackups();
	invalidateSyncPreview();
});
$("#sync-preview-button")?.addEventListener("click", previewSync);
$("#sync-apply")?.addEventListener("click", applySync);
$("#sync-confirm")?.addEventListener("change", (event) => {
	const preview = syncState.preview;
	const anyChanges = (preview?.targets || []).some((item) => item.hasChanges);
	const apply = $("#sync-apply");
	if (apply) apply.disabled = !(preview?.canApply && preview?.previewId && anyChanges && event.target.checked);
});
$("#sync-schedule-interval")?.addEventListener("change", (event) => {
	const customField = $("#sync-schedule-custom-field");
	customField?.classList.toggle("hidden", event.target.value !== "custom");
	if (event.target.value !== "custom") {
		const custom = $("#sync-schedule-custom-minutes");
		if (custom) custom.value = event.target.value;
	}
});
$("#sync-schedule-add")?.addEventListener("click", async () => {
	const task = buildScheduleTaskFromCurrentForm();
	if (!task) return;
	const existing = syncScheduleState.tasks.find((item) =>
		item.type === task.type
		&& item.sourceInstanceId === task.sourceInstanceId
		&& JSON.stringify(item.targetInstanceIds) === JSON.stringify(task.targetInstanceIds)
		&& JSON.stringify(item.sections || []) === JSON.stringify(task.sections || [])
		&& JSON.stringify(item.selectedPlayers || []) === JSON.stringify(task.selectedPlayers || [])
	);
	if (existing) {
		notify("相同的同步配置已经在定时计划中", true);
		return;
	}
	syncScheduleState.tasks.push(task);
	renderSyncSchedule();
	notify(t("sync.schedule.added", null, "已加入定时同步计划，请点击“保存定时同步计划”后生效"));
});
$("#sync-schedule-save")?.addEventListener("click", () => saveSyncSchedule());
$("#sync-schedule-run")?.addEventListener("click", runSyncScheduleNow);
$("#sync-schedule-task-list")?.addEventListener("click", (event) => {
	const toggle = event.target.closest("[data-sync-schedule-toggle]");
	if (toggle) {
		const task = syncScheduleState.tasks.find((item) => item.id === toggle.dataset.syncScheduleToggle);
		if (!task) return;
		task.enabled = task.enabled === false;
		renderSyncSchedule();
		notify("任务状态已修改，请点击“保存定时同步计划”后生效");
		return;
	}
	const remove = event.target.closest("[data-sync-schedule-remove]");
	if (remove) {
		const index = syncScheduleState.tasks.findIndex((item) => item.id === remove.dataset.syncScheduleRemove);
		if (index < 0) return;
		syncScheduleState.tasks.splice(index, 1);
		renderSyncSchedule();
		notify("任务已从计划中移除，请点击“保存定时同步计划”后生效");
	}
});
$("#instance-storage-refresh")?.addEventListener("click", loadInstanceStorage);
$("#instance-storage-sync-world")?.addEventListener("click", () => openSyncView("world", getActiveInstanceId()));
$("#instance-storage-sync-backup")?.addEventListener("click", () => openSyncView("backup", getActiveInstanceId()));
$("#instance-storage-open-backups")?.addEventListener("click", () => setActiveView("backups"));

$("#theme-toggle")?.addEventListener("click", () => {
	toggleLightDarkTheme();
});

$("#app-version-badge")?.addEventListener("click", () => {
	setActiveView("settings");
	setSettingsTab("updates");
	setTimeout(() => $("#update-panel")?.scrollIntoView({ behavior: "smooth", block: "start" }), 0);
});

$("#theme-mode-select")?.addEventListener("change", (event) => {
	setTheme(event.target.value);
});

$("#reset-theme-system")?.addEventListener("click", () => {
	if (appearanceCore) {
		appearanceCore.writeHolidayDismissed(window, "");
		appearanceCore.writeHolidayScheme(window, null);
		appearanceCore.writeMode(window, "system");
		applyTheme("system");
	} else {
		setTheme("system");
	}
	notify(t("theme.reset", null, "主题已恢复为跟随系统"));
});

$("#save-appearance-settings")?.addEventListener("click", () => {
	const statusNode = $("#appearance-save-status");
	const saved = persistAppearanceVisuals();
	applyAppearanceVisuals();
	applyTheme(savedThemeMode());
	scheduleModuleContrastRefresh(0, true);
	if (statusNode) {
		statusNode.classList.remove("hidden");
		statusNode.classList.toggle("error", !saved);
		statusNode.textContent = saved
			? `外观设置已保存到当前浏览器（${new Date().toLocaleTimeString()}）`
			: "外观设置保存失败：浏览器本地存储不可用或空间不足";
	}
	notify(saved ? "外观设置已保存到当前浏览器" : "外观设置保存失败", !saved);
});

$("#appearance-animation-level")?.addEventListener("change", (event) => {
	setAnimationLevel(event.target.value);
});

$("#appearance-card-style")?.addEventListener("change", (event) => {
	if (!["crystal-glass", "mist-glass", "classic"].includes(event.target.value)) return;
	appearanceVisualState.cardStyle = event.target.value;
	persistAppearanceVisuals();
	applyAppearanceVisuals();
});

for (const [selector, key, min, max, outputSelector, format] of [
	["#appearance-bg-blur", "backgroundBlur", 0, 40, "#appearance-bg-blur-value", (value) => `${value}px`],
	["#appearance-bg-dim", "backgroundDim", 0, 80, "#appearance-bg-dim-value", (value) => `${value}%`],
	["#appearance-glass-blur", "glassBlur", 0, 40, "#appearance-glass-blur-value", (value) => `${value}px`],
]) {
	$(selector)?.addEventListener("input", (event) => {
		const value = clampNumber(event.target.value, appearanceVisualState[key], min, max);
		appearanceVisualState[key] = value;
		const output = $(outputSelector);
		if (output) output.textContent = format(value);
		applyAppearanceVisuals();
		persistAppearanceVisuals();
	});
}

$("#appearance-bg-file")?.addEventListener("change", async (event) => {
	const input = event.target;
	const file = input.files?.[0];
	if (!file) return;
	try {
		notify("正在压缩并保存背景图片...");
		const dataUrl = await compressBackgroundImage(file);
		appearanceVisualState.backgroundImage = dataUrl;
		if (!persistAppearanceVisuals()) {
			appearanceVisualState.backgroundImage = "";
		}
		applyAppearanceVisuals();
		notify("背景图片已应用并保存在当前浏览器");
	} catch (error) {
		notify(error.message || "设置背景图片失败", true);
	} finally {
		input.value = "";
	}
});

$("#appearance-bg-clear")?.addEventListener("click", () => {
	appearanceVisualState.backgroundImage = "";
	persistAppearanceVisuals();
	applyAppearanceVisuals();
	notify("已清除网页背景图");
});

$("#save-ui-locale")?.addEventListener("click", async () => {
	const select = $("#ui-locale-select");
	const locale = select?.value;
	if (!locale) return;
	try {
		await post("/api/v1/localization", { locale });
		notify(t("localization.saved", null, "界面语言已保存，正在刷新"));
		setTimeout(() => location.reload(), 250);
	} catch (error) {
		notify(error.message, true);
	}
});

$("#import-locale-pack")?.addEventListener("click", async () => {
	const input = $("#locale-pack-file");
	const file = input?.files?.[0];
	if (!file) {
		notify(t("localization.fileRequired", null, "请选择 .json 语言包"), true);
		return;
	}
	if (file.size > 512 * 1024) {
		notify("语言包不能超过 512 KiB", true);
		return;
	}
	try {
		const result = await post("/api/v1/localization/install", {
			fileName: file.name,
			content: await file.text(),
		});
		input.value = "";
		await loadLocalizationSettings(true);
		const select = $("#ui-locale-select");
		if (select && result.locale) select.value = result.locale;
		notify(`${t("localization.imported", null, "语言包已导入")}：${result.locale}`);
	} catch (error) {
		notify(error.message, true);
	}
});

$("#reload-locale-packs")?.addEventListener("click", async () => {
	try {
		await post("/api/v1/localization/reload");
		await window.PrimeBackupI18n?.reload?.();
		await loadLocalizationSettings(true);
		notify(t("localization.reloaded", null, "语言包已重新加载"));
	} catch (error) {
		notify(error.message, true);
	}
});

$("#overview-open-console")?.addEventListener("click", () => setActiveView("console"));
$("#overview-open-settings")?.addEventListener("click", () => {
	if (instanceState.supported) {
		setActiveView("instance-manage");
		setInstanceDetailTab("general");
		window.scrollTo({ top: 0, behavior: "smooth" });
	} else {
		setActiveView("settings");
	}
});
$("#overview-open-messages")?.addEventListener("click", () => setActiveView("messages"));
$("#overview-create-backup")?.addEventListener("click", () => $("#create-backup")?.click());
$("#manager-shutdown-action")?.addEventListener("click", () => location.reload());

$("#settings-key-file")?.addEventListener("change", async (event) => {
	const file = event.target.files?.[0];
	if (!file) return;
	try {
		$("#settings-key-text").value = await file.text();
		await previewSettingsPublicKey();
	} catch (error) {
		notify(`读取公钥文件失败：${error.message}`, true);
	}
});

$("#settings-key-text")?.addEventListener("input", () => {
	clearTimeout(settingsKeyPreviewTimer);
	settingsKeyPreviewTimer = setTimeout(() => previewSettingsPublicKey(), 350);
});

$("#settings-key-user")?.addEventListener("change", () => {
	if ($("#settings-key-text")?.value.trim()) previewSettingsPublicKey();
});

$("#settings-key-upload")?.addEventListener("click", uploadSettingsPublicKey);
$("#copy-authorized-keys-path")?.addEventListener("click", () => {
	copyTextValue($("#authorized-keys-path")?.textContent, "已复制合并公钥文件路径");
});
$("#copy-ssh-command")?.addEventListener("click", () => {
	copyTextValue($("#ssh-tunnel-command")?.textContent, "已复制 SSH 隧道命令");
});

try {
	activeSettingsTab = localStorage.getItem(settingsTabStorageKey) || "appearance";
} catch {
	activeSettingsTab = "appearance";
}
initAppearancePreferences();
initGlassPointerTracking();
const controlCenterAvailable = await initInstances();
await loadPluginAvailability();

const requestedView = location.hash.replace(/^#/, "");
if (requestedView && viewTitles[requestedView]
		&& (controlCenterAvailable
			|| (requestedView !== "instances"
				&& requestedView !== "instance-manage"
				&& requestedView !== "sync"))) {
	setActiveView(requestedView);
} else if (controlCenterAvailable && !requestedView) {
	loadInstances();
}

applyVersionPresentation();
renderIcons();
updateConsoleRouteHint();
if (!controlCenterAvailable) connectEvents();
const updateTransitionResumed = resumeUpdateTransitionIfNeeded();
loadStatus();
if (!controlCenterAvailable) loadPortStatus();
if (activePrimeBackupEnabled()) loadBackups();
loadMessages();
if (controlCenterAvailable) loadVelocityStatus();
loadUpdateStatus();
loadSystemInfo();
loadIdentityStatus();
if (!updateTransitionResumed) setTimeout(openFirstRunGuide, 250);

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
setInterval(() => {
	if (!document.hidden && instanceState.supported) loadMessages();
}, 8000);
setInterval(() => {
	if (!document.hidden && instanceState.supported) loadInstances(true);
}, 3000);

document.addEventListener("visibilitychange", () => {
	if (!document.hidden) {
		loadStatus();
		loadUpdateStatus();
		refreshActiveView(true);
		if ($('[data-panel="console"]').classList.contains("active")) loadLogs();
	}
});

