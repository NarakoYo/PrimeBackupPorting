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

const guideStorageKey = "primebackup.guide.v1";
const guideCookieKey = "primebackup_guide";
const pageReloadStorageKey = "primebackup.page-reload-at";
const appearanceCore = window.PrimeBackupTheme;
const themeStorageKey = appearanceCore?.STORAGE_KEYS?.mode || "primebackup.theme";
const holidaySchemeStorageKey = appearanceCore?.STORAGE_KEYS?.holidayScheme || "primebackup.holidayScheme";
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
	instances: "实例管理",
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
let identityState = null;
let systemInfo = null;
let instanceState = {
	supported: false,
	items: [],
	defaultId: "",
	filter: "all",
	loading: false,
	loaded: false,
};
let velocityState = null;
let velocityFormDirty = false;
let migrationState = {
	scan: null,
	scanning: false,
	importing: false,
};
let activeSettingsTab = "appearance";
let activeInstanceDetailTab = "general";
let settingsKeyPreviewTimer = null;
let auditFilterTimer = null;
const appearanceVisualState = {
	backgroundImage: "",
	backgroundBlur: 8,
	backgroundDim: 35,
	glassBlur: 18,
	cardStyle: "liquid-glass",
	animationLevel: "full",
};
const accessSyncState = {
	sourceId: "",
	sourceData: null,
	players: [],
	selected: new Set(),
	targetIds: new Set(),
	preview: null,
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
};

function instanceById(id) {
	return instanceState.items.find((item) => item.id === id) || null;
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
	if (item?.minecraftOnline || item?.minecraftActive) return "online";
	if (item?.minecraftStarting || item?.agentOnline) return "starting";
	return "offline";
}

function renderInstanceRow(item) {
	const current = item.id === getActiveInstanceId();
	const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
	const state = item.state || "agent-offline";
	const stateLabel = instanceStateLabels[state] || state;
	const online = Boolean(item.minecraftOnline || item.minecraftActive);
	const starting = Boolean(item.minecraftStarting);
	const dot = online ? "online" : starting ? "starting" : item.agentOnline ? "starting" : "offline";
	return `
		<button class="instance-fleet-row ${current ? "current" : ""} ${item.primary ? "primary" : ""}" type="button"
			role="option" aria-selected="${current ? "true" : "false"}"
			data-instance-select="${escapeHtml(item.id)}">
			<span class="status-dot ${dot}"></span>
			<span class="instance-fleet-main">
				<span class="instance-fleet-title">
					<strong>${escapeHtml(item.name)}</strong>
					${item.primary ? '<span class="tag success">主服</span>' : ""}
					<span class="tag">${escapeHtml(role)}</span>
					<span class="tag ${online ? "success" : state === "agent-offline" ? "warning" : ""}">${escapeHtml(stateLabel)}</span>
					${item.hasFabricProxyMod ? '<span class="tag">Velocity 后端</span>' : ""}
				</span>
				<small>${escapeHtml(item.description || "暂无实例说明")}</small>
			</span>
			<span class="instance-fleet-stats">
				<span><small>Minecraft</small><strong>${online ? "运行中" : starting ? "启动中" : "已停止"}</strong></span>
				<span><small>MCDR</small><strong>${item.mcdrOnline ? "在线" : "已停止"}</strong></span>
				<span><small>端口</small><strong>${escapeHtml(item.gamePort || "-")}</strong></span>
				<span><small>控制代理</small><strong>${item.agentOnline ? "在线" : "离线"}</strong></span>
			</span>
			<span class="instance-fleet-tail">
				<span class="tag ${current ? "success" : ""}">${current ? "当前管理" : "选择"}</span>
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
	const selectedTag = $("#instance-fleet-selected-tag");
	if (!dot || !name || !description || !tags || !facts || !alerts) return;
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
		return;
	}
	const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
	const state = item.state || "agent-offline";
	const stateLabel = instanceStateLabels[state] || state;
	const online = Boolean(item.minecraftOnline || item.minecraftActive);
	const starting = Boolean(item.minecraftStarting);
	const stopping = online || starting;
	dot.className = `status-dot ${instanceStateTone(item)}`;
	name.textContent = item.name;
	description.textContent = item.description || "暂无实例说明";
	tags.innerHTML = [
		item.primary ? '<span class="tag success">主服核心</span>' : "",
		`<span class="tag">${escapeHtml(role)}</span>`,
		`<span class="tag ${online ? "success" : state === "agent-offline" ? "warning" : ""}">${escapeHtml(stateLabel)}</span>`,
		item.hasFabricProxyMod ? '<span class="tag">Velocity 后端</span>' : "",
	].filter(Boolean).join("");
	if (selectedTag) selectedTag.textContent = `当前：${item.name}`;
	facts.innerHTML = `
		<div><small>实例 ID</small><code>${escapeHtml(item.id)}</code></div>
		<div><small>Minecraft</small><strong>${online ? "运行中" : starting ? "启动中" : "已停止"}</strong></div>
		<div><small>MCDR</small><strong>${item.mcdrOnline ? "在线" : "已停止"}</strong></div>
		<div><small>端口 / 自动启动</small><strong>${escapeHtml(item.gamePort || "-")} · ${item.autoStart ? "自动" : "手动"}</strong></div>
		<div><small>运行环境</small><strong>${item.primary ? "主服核心环境" : item.sharedRuntime ? "复用主服运行时" : "独立运行时"}</strong></div>
		<div class="wide"><small>服务端目录</small><code>${escapeHtml(displayPath(item.serverDirectory || "."))}</code></div>
	`;
	const missingComponents = [];
	if (!item.hasServerJar) missingComponents.push("服务端启动 JAR");
	if (!item.hasFabricMod) missingComponents.push("PrimeBackup Fabric 模组");
	const errorNotice = item.lastStartupError
		? `<div class="field-note warning"><strong>最近错误：</strong>${escapeHtml(item.lastStartupError)}</div>`
		: "";
	const componentNotice = missingComponents.length
		? `<div class="field-note warning component-notice">
				<span><strong>待补齐：</strong>${escapeHtml(missingComponents.join("、"))}。补齐时只复制主服缺失的组件，不覆盖已有文件。</span>
				${item.primary ? "" : `<button class="button secondary" type="button" data-instance-action="prepare_components" data-instance-id="${escapeHtml(item.id)}"><i data-lucide="copy-plus"></i>从主服补齐</button>`}
			</div>`
		: `<div class="component-ready-note"><i data-lucide="circle-check"></i><span>运行组件完整 · MCDR/PB 插件自动准备${item.hasFabricProxyMod ? " · Velocity 后端已就绪" : ""}</span></div>`;
	alerts.innerHTML = `${errorNotice}${componentNotice}`;
	if (consoleButton) {
		consoleButton.disabled = item.enabled === false;
		consoleButton.dataset.instanceEnter = item.id;
	}
	if (toggleButton) {
		toggleButton.disabled = item.enabled === false;
		toggleButton.dataset.instanceAction = stopping ? "stop" : "start";
		toggleButton.dataset.instanceId = item.id;
		toggleButton.className = stopping ? "button secondary danger-quiet" : "button secondary";
		toggleButton.innerHTML = stopping
			? '<i data-lucide="square"></i><span>停止实例</span>'
			: '<i data-lucide="play"></i><span>启动实例</span>';
	}
	if (restartButton) {
		restartButton.disabled = item.enabled === false;
		restartButton.dataset.instanceAction = "restart";
		restartButton.dataset.instanceId = item.id;
	}
}

function renderInstanceSelector() {
	const card = $("#sidebar-instance-switcher");
	const tabs = $("#instance-tabs");
	const select = $("#instance-switcher");
	const groupButton = $("#context-open-instances");
	if (card) card.classList.toggle("single", !instanceState.supported || !instanceState.items.length);
	if (!instanceState.supported || !instanceState.items.length) {
		tabs?.classList.add("hidden");
		groupButton?.classList.add("hidden");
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
			const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
			const online = Boolean(item.minecraftOnline || item.minecraftActive);
			const starting = Boolean(item.minecraftStarting);
			const dot = online ? "online" : starting ? "starting" : item.agentOnline ? "starting" : "offline";
			return `
				<button class="instance-tab ${item.id === activeId ? "active" : ""}" type="button"
					role="tab" aria-selected="${item.id === activeId ? "true" : "false"}"
					data-instance-switch="${escapeHtml(item.id)}"
					title="${escapeHtml(item.primary ? "主服 · " : "")}${escapeHtml(item.name)} · 端口 ${escapeHtml(item.gamePort || "-")}">
					<span class="status-dot ${dot}"></span>
					<span class="instance-tab-copy">
						<strong>${escapeHtml(item.primary ? `主服 · ${item.name}` : item.name)}</strong>
						<small>${escapeHtml(role)} · ${escapeHtml(item.gamePort || "-")}</small>
					</span>
				</button>
			`;
		}).join("");
	}
	if (select) {
		select.innerHTML = instanceState.items.map((item) => {
			const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
			const primary = item.primary ? "主服 · " : "";
			return `<option value="${escapeHtml(item.id)}">${escapeHtml(primary + item.name)} (${escapeHtml(role)})</option>`;
		}).join("");
		select.value = activeId;
	}
	updateInstanceContextBar(instanceById(activeId));
	renderInstanceDetailTabs();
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
		const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
		const online = Boolean(item.minecraftOnline || item.minecraftActive);
		return `
			<button class="instance-detail-instance-tab ${item.id === activeId ? "active" : ""}" type="button"
				data-instance-switch="${escapeHtml(item.id)}">
				<span class="status-dot ${online ? "online" : item.agentOnline ? "starting" : "offline"}"></span>
				<span><strong>${escapeHtml(item.name)}</strong><small>${escapeHtml(item.primary ? "主服" : role)} · ${escapeHtml(item.id)}</small></span>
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
			const role = instanceRoleLabels[item.role] || instanceRoleLabels.custom;
			const stateLabel = instanceStateLabels[item.state] || item.state || "未知";
			const onlineItem = item.minecraftOnline || item.minecraftActive;
			return `
				<article class="orchestrator-instance ${item.id === activeId ? "current" : ""} ${item.primary ? "primary" : ""}">
					<div class="orchestrator-instance-main">
						<span class="status-dot ${onlineItem ? "online" : item.agentOnline ? "starting" : "offline"}"></span>
						<div>
							<strong>${escapeHtml(item.name)} ${item.primary ? '<span class="tag success">主服</span>' : ""}</strong>
							<small>${escapeHtml(role)} · ${escapeHtml(stateLabel)} · 端口 ${escapeHtml(item.gamePort || "-")}${item.sharedRuntime ? " · 复用主服运行时" : ""}</small>
						</div>
					</div>
					<button class="button secondary" type="button" data-instance-switch="${escapeHtml(item.id)}">
						${item.id === activeId ? "当前" : "切换"}
					</button>
				</article>
			`;
		}).join("");
	}
	renderIcons();
}

async function loadInstances(force = false) {
	if (!instanceState.supported || instanceState.loading) return;
	if (!force && instanceState.loaded && activeView !== "instances") return;
	instanceState.loading = true;
	try {
		const payload = await api("/api/v1/instances");
		instanceState.items = Array.isArray(payload.instances) ? payload.instances : [];
		instanceState.defaultId = payload.defaultInstanceId || "";
		if (payload.velocity) velocityState = payload.velocity;
		instanceState.loaded = true;
		renderInstanceSelector();
		renderInstances();
		populateAuditInstanceFilter();
	} catch (error) {
		if (activeView === "instances") {
			const list = $("#instance-list");
			if (list) list.innerHTML = `<div class="empty">${escapeHtml(error.message)}</div>`;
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
		if (payload.velocity) velocityState = payload.velocity;
		instanceState.loaded = true;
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
		const shutdown = $("#shutdown-manager");
		if (shutdown) {
			shutdown.title = "安全停止全部实例后关闭控制中心";
			const label = shutdown.querySelector("span");
			if (label) label.textContent = "关闭控制中心";
		}
		renderVelocityWidgets();
		return true;
	} catch {
		instanceState.supported = false;
		$("#nav-instances")?.classList.add("hidden");
		renderInstanceSelector();
		return false;
	}
}

async function switchToInstance(id, targetView = "") {
	if (!id) return;
	const previous = getActiveInstanceId();
	const changed = previous !== id;
	if (changed) {
		setActiveInstanceId(id);
		backupCache = [];
		temporaryBackupCache = [];
		settingsDirty = false;
		$("#settings-save-status")?.classList.add("hidden");
		consoleLinesBySource = { mcdr: [], minecraft: [] };
		commandCatalogState.loaded = false;
		commandCatalogState.items = [];
		const url = new URL(location.href);
		url.searchParams.set("instance", id);
		history.replaceState(null, "", `${url.pathname}${url.search}${url.hash}`);
	}
	closeServiceMenu();
	renderInstanceSelector();
	renderInstances();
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
	}
}

async function runInstanceAction(id, action) {
	try {
		const result = await post("/api/v1/instances/action", { id, action });
		const combined = result?.results
			? result.results.map((item) => `${item.id}: ${item.ok ? "成功" : item.error || "失败"}`).join("；")
			: result?.message || "实例操作已提交";
		notify(combined || "实例操作已提交");
		await loadInstances(true);
		if (!id) await loadVelocityStatus();
		if (id && id === getActiveInstanceId()) {
			setTimeout(() => loadStatus(), 600);
		}
	} catch (error) {
		notify(error.message || "实例操作失败", true);
	}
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
		if (activeView === "instances" || (activeView === "settings" && activeSettingsTab === "velocity")) {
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
	dialog.showModal();
	renderIcons();
	setTimeout(() => $("#instance-id")?.focus(), 40);
}

function openInstanceMigrateDialog() {
	const dialog = $("#instance-migrate-dialog");
	if (!dialog) return;
	$("#instance-migrate-form")?.reset();
	migrationState = { scan: null, scanning: false, importing: false };
	$("#migration-scan-result")?.classList.add("hidden");
	const importButton = $("#migration-import");
	if (importButton) importButton.disabled = true;
	dialog.showModal();
	renderIcons();
	setTimeout(() => $("#migration-instance-id")?.focus(), 40);
}

function renderMigrationScan(scan) {
	const target = $("#migration-scan-result");
	const importButton = $("#migration-import");
	if (!target || !importButton) return;
	target.classList.remove("hidden", "warning", "error");
	target.classList.toggle("warning", Boolean(scan.running || scan.portConflict));
	const mode = scan.running
		? "检测到源服务器仍在运行"
		: scan.portConflict
			? "预检通过，但目标端口与现有实例冲突"
			: "预检通过，可以导入";
	const details = [
		`来源：${scan.sourceLabel || "-"}`,
		`Minecraft 端口：${scan.gamePort || "-"}`,
		`服务端 JAR：${scan.hasServerJar ? scan.serverJarName : "未检测到"}`,
		`PrimeBackup 模组：${scan.hasFabricMod ? scan.fabricModName : "未检测到，可在导入后从主服补齐"}`,
		scan.mcdrRootDetected ? "检测到 MCDR 根目录：仅复制 server/，原 MCDR 配置和第三方插件保留在原目录" : "",
		scan.message || "",
	].filter(Boolean);
	target.innerHTML = `<strong>${escapeHtml(mode)}</strong><span>${details.map((line) => escapeHtml(line)).join("<br>")}</span>`;
	importButton.disabled = !scan.canImport;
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
		notify(scan.running ? "检测到源服务器仍在运行，请先停止后再预检" : "只读预检完成");
	} catch (error) {
		const target = $("#migration-scan-result");
		if (target) {
			target.className = "field-note error";
			target.textContent = error.message || "预检失败";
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
	const button = $("#migration-import");
	migrationState.importing = true;
	if (button) button.disabled = true;
	try {
		const result = await post("/api/v1/instances/migrate/import", {
			migrationId: scan.migrationId,
		});
		closeDialog($("#instance-migrate-dialog"));
		migrationState = { scan: null, scanning: false, importing: false };
		notify(result.message || "平行服务器已导入");
		await loadInstances(true);
	} catch (error) {
		notify(error.message || "导入失败", true);
		if (button) button.disabled = false;
	} finally {
		migrationState.importing = false;
	}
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

function reloadPageForFreshContent(reason, force = false) {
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
	location.reload();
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
	if (select) select.value = appearance.mode;
	updateHolidayThemeStatus(appearance);
	const toggle = $("#theme-toggle");
	if (toggle) {
		toggle.innerHTML = `<i data-lucide="${appearance.theme === "dark" ? "sun" : "moon"}"></i>`;
		toggle.title = appearance.theme === "dark" ? "切换到浅色外观" : "切换到深色外观";
		toggle.setAttribute("aria-label", toggle.title);
	}
	renderIcons();
}

function setTheme(mode) {
	const normalized = appearanceCore?.normalizeMode(mode) || (
		["system", "light", "dark", "holiday"].includes(mode) ? mode : "system"
	);
	if (appearanceCore) {
		appearanceCore.writeMode(window, normalized);
		appearanceCore.writeHolidayScheme(window, null);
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
	if (savedThemeMode() === "holiday" && appearanceCore) {
		appearanceCore.writeHolidayScheme(window, resolved === "dark" ? "light" : "dark");
		applyTheme("holiday");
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
	let cardStyle = "liquid-glass";
	try {
		const storedLevel = localStorage.getItem(animationStorageKey);
		animationLevel = ["full", "subtle", "off"].includes(storedLevel)
			? storedLevel
			: (localStorage.getItem(motionStorageKey) === "true" ? "off" : "full");
		backgroundImage = localStorage.getItem(backgroundImageStorageKey) || "";
		const storedCardStyle = localStorage.getItem(cardStyleStorageKey);
		if (["liquid-glass", "soft-glass", "classic"].includes(storedCardStyle)) {
			cardStyle = storedCardStyle;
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
		if (event.key === themeStorageKey || event.key === holidaySchemeStorageKey) {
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
	try {
		const suffix = force ? `?refresh=1&_=${Date.now()}` : "";
		const bundle = await api(`/api/v1/localization${suffix}`);
		const available = Array.isArray(bundle.available) ? bundle.available : [];
		const selected = bundle.requestedLocale || bundle.locale || "zh_cn";
		select.innerHTML = available.map((item) => {
			const source = item.builtin ? "" : " · 外置";
			return `<option value="${escapeHtml(item.locale)}">${escapeHtml(item.name || item.locale)}（${escapeHtml(item.locale)}${source}）</option>`;
		}).join("");
		if (selected && ![...select.options].some((option) => option.value === selected)) {
			select.insertAdjacentHTML(
				"beforeend",
				`<option value="${escapeHtml(selected)}">${escapeHtml(selected)}</option>`,
			);
		}
		select.value = selected;
		const current = available.find((item) => item.locale === bundle.locale);
		const warnings = Array.isArray(bundle.warnings) ? bundle.warnings : [];
		const lines = [
			`当前语言包：<strong>${escapeHtml(current?.name || bundle.name || bundle.locale || "zh_cn")}</strong>（schema v${escapeHtml(bundle.schemaVersion || 1)} · 包版本 ${escapeHtml(bundle.packVersion || "1")}）`,
			"外置语言包目录：<code>config/primebackup/locales</code>",
		];
		if (bundle.missingLocale) {
			lines.push("配置的语言包不存在，已回退到简体中文。");
		}
		if (warnings.length) {
			lines.push(`<span class="warning-text">${warnings.map((item) => escapeHtml(item)).join("；")}</span>`);
		}
		const status = $("#localization-status");
		if (status) status.innerHTML = lines.join("<br>");
		renderIcons();
	} catch (error) {
		const status = $("#localization-status");
		if (status) status.textContent = `读取语言包失败：${error.message}`;
	}
}

function friendlyErrorText(message) {
	const text = String(message ?? "");
	if (/connection refused|getsockopt|econnrefused/i.test(text)) {
		return "实例管理代理暂时未响应，正在自动重试";
	}
	return translateText(text);
}

function notify(message, error = false) {
	const notice = $("#notice");
	notice.textContent = error ? friendlyErrorText(message) : translateText(message);
	notice.classList.toggle("error", error);
	notice.classList.remove("hidden");
	clearTimeout(notify.timer);
	notify.timer = setTimeout(() => notice.classList.add("hidden"), 6000);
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
	};
	const finish = () => {
		if (dialog.open) {
			if (returnValue === undefined) dialog.close();
			else dialog.close(returnValue);
		}
		cleanup();
	};
	const onAnimationEnd = (event) => {
		if (event.target === dialog && event.animationName === "dialogOut") {
			finish();
		}
	};
	dialog.addEventListener("animationend", onAnimationEnd);
	fallbackTimer = setTimeout(finish, 260);
}

function setActiveView(view) {
	activeView = view;
	if (viewTitles[view]) {
		history.replaceState(null, "", `#${view}`);
	}
	$$(".nav-item").forEach((item) => item.classList.toggle("active", item.dataset.view === view));
	$$(".view").forEach((panel) => panel.classList.toggle("active", panel.dataset.panel === view));
	$("#view-title").textContent = viewTitles[view] || view;
	if (view === "instances") {
		loadInstances(true);
		if (!settingsDirty) loadStatus();
		setInstanceDetailTab(activeInstanceDetailTab);
	}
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
		setSettingsTab(activeSettingsTab);
		loadAuthUsers();
		loadUpdateStatus();
		loadLocalizationSettings();
		loadSystemInfo();
		loadIdentityStatus();
		loadVelocityStatus();
	}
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
			if (!settingsDirty) loadStatus();
			setInstanceDetailTab(activeInstanceDetailTab);
			break;
		case "messages":
			loadMessages();
			break;
		case "backups":
			loadBackups();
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
	appearance: {
		badge: "浏览器本地",
		description: "主题、背景图、玻璃模糊、节日装饰和动画偏好只保存在当前浏览器，不写入任何服务器实例。",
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
			? "当前浏览器（仅本机显示偏好）"
			: "控制中心全局（所有实例）";
	}
	if (badgeNode) badgeNode.textContent = scope.badge;
	if (descriptionNode) descriptionNode.textContent = scope.description;
	$$(".manager-listener-setting").forEach((field) => {
		field.classList.toggle("hidden", instanceState.supported);
	});
	$("#multi-instance-network-note")?.classList.toggle("hidden", !instanceState.supported);
}

function setSettingsTab(tab) {
	const allowed = ["appearance", "accounts", "velocity", "updates", "service"];
	let selected = allowed.includes(tab) ? tab : "appearance";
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
	if (selected === "velocity") loadVelocityStatus();
}

function setInstanceDetailTab(tab) {
	const allowed = ["general", "minecraft", "network", "mcdr"];
	let selected = allowed.includes(tab) ? tab : "general";
	activeInstanceDetailTab = selected;
	$$(".instance-detail-tab").forEach((button) => {
		button.classList.toggle("active", button.dataset.instanceDetailTab === selected);
	});
	$$(".instance-detail-section").forEach((section) => {
		section.classList.toggle("active", section.dataset.instanceDetailSection === selected);
	});
	if (selected === "network") loadPortStatus();
	if (selected === "minecraft") {
		loadMinecraftConfig();
		loadMinecraftStartup();
	}
	if (selected === "mcdr") {
		loadMcdrConfig();
		loadMcdrStatus();
		loadPreferences();
	}
}

async function loadPortStatus() {
	const target = $("#port-status-note");
	if (!target) return;
	try {
		const ports = await api("/api/v1/ports");
		lastPortStatus = ports;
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
		if (!ports.minecraftPortAvailable) {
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
		target.textContent = error.message;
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
				await Promise.all([loadInstances(true), loadBackups(), loadMessages()]);
				break;
			case "instances":
				await loadInstances(true);
				if (activeInstanceDetailTab === "mcdr") await loadMcdrStatus();
				break;
			case "messages": await loadMessages(); break;
			case "backups": await loadBackups(); break;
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
		if (status.unreadMessages !== undefined && status.unreadMessages !== null) {
			updateMessageBadge(Number(status.unreadMessages) || 0);
		}
		$("#accept-eula").disabled = status.config.eulaAccepted;
		$("#accept-eula").textContent = status.config.eulaAccepted ? "EULA 已接受" : "确认已接受 EULA";
		updateServiceControls(status);
		renderNetworkNote(status.config);
		renderRuntimePlatformNote(status.runtime);
		renderConsoleStatus();
		renderOverviewStatus(status);
		if ((activeView === "settings" || activeView === "instances") && !settingsDirty) {
			fillSettings(status.config);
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
			showManagerShutdownOverlay(
				"正在重启管理服务",
				"正在切换到新版本并等待管理后台恢复连接，请稍候...",
			);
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
				notify(error.message, true);
				lastStatusError = error.message;
			}
		}
		if (!expectedTransition) {
			notify(error.message, true);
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
					? "Minecraft、MCDR 与独立管理后台运行正常，可随时执行备份和玩家管理。"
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
		renderIdentityAndSystem();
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
	select.innerHTML = '<option value="all">全部来源</option>' + orderedKeys.map((key) => {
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

function invalidateAccessSyncPreview() {
	accessSyncState.preview = null;
	$("#access-sync-preview")?.classList.add("hidden");
	$("#access-sync-confirm-row")?.classList.add("hidden");
	const confirm = $("#access-sync-confirm");
	if (confirm) confirm.checked = false;
	const apply = $("#access-sync-apply");
	if (apply) apply.disabled = true;
}

function accessSyncSourceItems() {
	return instanceState.items.filter((item) => item.enabled !== false);
}

function renderAccessSyncTargets() {
	const target = $("#access-sync-targets");
	if (!target) return;
	const targets = accessSyncSourceItems().filter((item) => item.id !== accessSyncState.sourceId);
	accessSyncState.targetIds = new Set(
		[...accessSyncState.targetIds].filter((id) => targets.some((item) => item.id === id)),
	);
	target.innerHTML = targets.length ? targets.map((item) => {
		const online = Boolean(item.minecraftOnline || item.minecraftActive || item.mcdrOnline);
		return `
			<label class="access-sync-target ${accessSyncState.targetIds.has(item.id) ? "selected" : ""}">
				<input type="checkbox" data-access-sync-target="${escapeHtml(item.id)}" ${accessSyncState.targetIds.has(item.id) ? "checked" : ""}>
				<span class="status-dot ${online ? "online" : item.agentOnline ? "starting" : "offline"}"></span>
				<span>
					<strong>${escapeHtml(item.name)} ${item.primary ? '<span class="tag success">主服</span>' : ""}</strong>
					<small>${escapeHtml(item.id)} · ${online ? "运行中，应用前需停服" : "当前离线"}</small>
				</span>
			</label>
		`;
	}).join("") : '<div class="empty">没有其他可同步实例</div>';
	$("#access-sync-target-count").textContent = accessSyncState.targetIds.size
		? `已选 ${accessSyncState.targetIds.size} 个目标`
		: "未选择";
}

function filteredAccessSyncPlayers() {
	const query = ($("#access-sync-player-search")?.value || "").trim().toLowerCase();
	const level = $("#access-sync-level-filter")?.value || "";
	return accessSyncState.players.filter((player) => {
		if (query && !String(player.name || "").toLowerCase().includes(query)
				&& !String(player.uuid || "").toLowerCase().includes(query)) {
			return false;
		}
		if (level && String(player.mcdrPermission || "").toLowerCase() !== level) return false;
		return true;
	});
}

function renderAccessSyncPlayers() {
	const target = $("#access-sync-player-list");
	if (!target) return;
	const players = filteredAccessSyncPlayers();
	if (!accessSyncState.sourceId) {
		target.innerHTML = '<div class="empty">选择来源实例后读取玩家</div>';
	} else if (!accessSyncState.sourceData) {
		target.innerHTML = '<div class="empty">正在读取来源实例玩家...</div>';
	} else if (!players.length) {
		target.innerHTML = '<div class="empty">没有符合筛选条件的玩家</div>';
	} else {
		target.innerHTML = players.map((player) => {
			const key = String(player.name).toLowerCase();
			const tags = [
				player.mcdrPermission ? `<span class="tag">MCDR ${escapeHtml(player.mcdrPermission)}</span>` : "",
				player.operator ? '<span class="tag success">OP</span>' : "",
				player.whitelist ? '<span class="tag">白名单</span>' : "",
				player.banned ? '<span class="tag warning">封禁</span>' : "",
			].filter(Boolean).join("");
			return `
				<label class="access-sync-player ${accessSyncState.selected.has(key) ? "selected" : ""}">
					<input type="checkbox" data-access-sync-player="${escapeHtml(player.name)}" ${accessSyncState.selected.has(key) ? "checked" : ""}>
					<span class="access-sync-player-copy">
						<strong>${escapeHtml(player.name)}</strong>
						<small>${player.uuid ? escapeHtml(player.uuid) : "无已保存 UUID"}</small>
					</span>
					<span class="access-sync-player-tags">${tags || '<span class="tag">无额外权限</span>'}</span>
				</label>
			`;
		}).join("");
	}
	const summary = $("#access-sync-selected-summary");
	if (summary) summary.textContent = `已选 ${accessSyncState.selected.size} 名玩家`;
}

async function loadAccessSyncSource() {
	const id = accessSyncState.sourceId;
	if (!id) return;
	accessSyncState.sourceData = null;
	accessSyncState.players = [];
	accessSyncState.selected.clear();
	invalidateAccessSyncPreview();
	renderAccessSyncPlayers();
	try {
		const data = await api(`/api/v1/control/access/sync/source?instance=${encodeURIComponent(id)}`);
		if (accessSyncState.sourceId !== id) return;
		accessSyncState.sourceData = data;
		accessSyncState.players = Array.isArray(data.players) ? data.players : [];
		renderAccessSyncPlayers();
	} catch (error) {
		const target = $("#access-sync-player-list");
		if (target) target.innerHTML = `<div class="empty">${escapeHtml(error.message || "读取来源玩家失败")}</div>`;
	}
}

function resetAccessSyncDialog() {
	const items = accessSyncSourceItems();
	const preferred = getActiveInstanceId();
	accessSyncState.sourceId = items.some((item) => item.id === preferred)
		? preferred
		: (items[0]?.id || "");
	accessSyncState.sourceData = null;
	accessSyncState.players = [];
	accessSyncState.selected = new Set();
	accessSyncState.targetIds = new Set();
	accessSyncState.preview = null;
	const sourceSelect = $("#access-sync-source");
	if (sourceSelect) {
		sourceSelect.innerHTML = items.map((item) => `
			<option value="${escapeHtml(item.id)}">${escapeHtml(item.primary ? "主服 · " : "")}${escapeHtml(item.name)} (${escapeHtml(item.id)})</option>
		`).join("");
		sourceSelect.value = accessSyncState.sourceId;
	}
	$$('input[name="access-sync-section"]').forEach((input) => { input.checked = false; });
	const addMode = document.querySelector('input[name="access-sync-mode"][value="add_missing"]');
	if (addMode) addMode.checked = true;
	const selectedScope = document.querySelector('input[name="access-sync-scope"][value="selected"]');
	if (selectedScope) selectedScope.checked = true;
	for (const selector of ["#access-sync-player-search", "#access-sync-level-filter"]) {
		const input = $(selector);
		if (input) input.value = "";
	}
	invalidateAccessSyncPreview();
	renderAccessSyncTargets();
	renderAccessSyncPlayers();
}

function openAccessSyncDialog() {
	if (!instanceState.supported) {
		notify("跨实例同步仅在多实例控制中心模式下可用", true);
		return;
	}
	const dialog = $("#access-sync-dialog");
	if (!dialog) return;
	resetAccessSyncDialog();
	dialog.showModal();
	renderIcons();
	loadAccessSyncSource();
}

function accessSyncRequestPayload() {
	const targets = [...accessSyncState.targetIds];
	if (!targets.length) {
		notify("请至少选择一个目标实例", true);
		return null;
	}
	const sections = $$('input[name="access-sync-section"]:checked').map((input) => input.value);
	if (!sections.length) {
		notify("请至少选择一个同步项目", true);
		return null;
	}
	const scope = document.querySelector('input[name="access-sync-scope"]:checked')?.value || "selected";
	const payload = {
		sourceInstanceId: accessSyncState.sourceId,
		targetInstanceIds: targets,
		sections,
		mode: document.querySelector('input[name="access-sync-mode"]:checked')?.value || "add_missing",
	};
	if (scope === "selected") {
		const selected = accessSyncState.players
			.filter((player) => accessSyncState.selected.has(String(player.name).toLowerCase()))
			.map((player) => player.name);
		if (!selected.length) {
			notify("请先勾选要同步的玩家，或切换到“来源实例全部玩家”", true);
			return null;
		}
		if (sections.some((section) => ["serverSwitches", "fabricMods", "mcdrPlugins"].includes(section))) {
			notify("按玩家选择性同步时不能同时同步服务器开关、Fabric Mod 或 MCDR 插件", true);
			return null;
		}
		payload.selectedPlayers = selected;
	}
	return payload;
}

function accessSyncSectionLabel(section) {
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

function renderAccessSyncPreview(preview) {
	const target = $("#access-sync-preview");
	const confirmRow = $("#access-sync-confirm-row");
	const confirm = $("#access-sync-confirm");
	const apply = $("#access-sync-apply");
	if (!target) return;
	target.classList.remove("hidden");
	target.innerHTML = "";
	const warnings = Array.isArray(preview.warnings) ? preview.warnings : [];
	const header = document.createElement("div");
	header.className = "access-sync-preview-head";
	header.innerHTML = `
		<strong>预览结果：${escapeHtml(preview.source?.name || preview.sourceInstanceId || "来源")} → ${preview.targets?.length || 0} 个目标</strong>
		<span>${preview.selective ? `选择性同步 ${escapeHtml((preview.selectedPlayers || []).join("、"))}` : "全部来源玩家"}</span>
	`;
	target.appendChild(header);
	if (warnings.length) {
		const warning = document.createElement("div");
		warning.className = "field-note warning";
		warning.innerHTML = warnings.map((item) => `<div>${escapeHtml(item)}</div>`).join("");
		target.appendChild(warning);
	}
	let anyChanges = false;
	for (const item of preview.targets || []) {
		if (item.hasChanges) anyChanges = true;
		const card = document.createElement("article");
		card.className = `access-sync-preview-target ${item.blocked ? "blocked" : ""}`;
		const changeRows = [];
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
			if (parts.length) changeRows.push(`${accessSyncSectionLabel(section)}：${parts.join(" · ")}`);
		}
		card.innerHTML = `
			<div class="access-sync-preview-target-head">
				<strong>${escapeHtml(item.name)} <code>${escapeHtml(item.id)}</code></strong>
				<span class="tag ${item.blocked ? "danger" : item.hasChanges ? "warning" : "success"}">${
					item.blocked ? "阻止执行" : item.hasChanges ? "有变更" : "无变更"
				}</span>
			</div>
			${item.blockedReason ? `<div class="field-note error">${escapeHtml(item.blockedReason)}</div>` : ""}
			${changeRows.length ? `<ul>${changeRows.map((row) => `<li>${escapeHtml(row)}</li>`).join("")}</ul>` : '<div class="field-note">没有需要写入的变更</div>'}
		`;
		target.appendChild(card);
	}
	const canApply = Boolean(preview.canApply && anyChanges && preview.previewId);
	if (confirmRow) confirmRow.classList.toggle("hidden", !preview.previewId);
	if (confirm) {
		confirm.checked = false;
		confirm.disabled = !canApply;
	}
	if (apply) apply.disabled = true;
}

async function previewAccessSync() {
	const payload = accessSyncRequestPayload();
	if (!payload) return;
	const button = $("#access-sync-preview-button");
	if (button) button.disabled = true;
	try {
		const preview = await post("/api/v1/control/access/sync/preview", payload);
		accessSyncState.preview = preview;
		renderAccessSyncPreview(preview);
		const anyChanges = (preview.targets || []).some((item) => item.hasChanges);
		if (!preview.canApply) notify("预览发现目标实例正在运行或不满足停服要求，请先处理", true);
		else if (!anyChanges) notify("预览完成：没有需要写入的变更");
		else notify("跨实例同步预览已生成，请核对后勾选确认");
	} catch (error) {
		invalidateAccessSyncPreview();
		notify(error.message || "生成同步预览失败", true);
	} finally {
		if (button) button.disabled = false;
	}
}

async function applyAccessSync() {
	const preview = accessSyncState.preview;
	const confirm = $("#access-sync-confirm");
	const apply = $("#access-sync-apply");
	if (!preview?.previewId || !confirm?.checked) {
		notify("请先完成预览并勾选确认", true);
		return;
	}
	if (!window.confirm("即将修改目标实例的玩家或权限文件。执行前会备份，但配置变更会影响玩家准入和权限。确认执行？")) {
		return;
	}
	if (apply) apply.disabled = true;
	try {
		const result = await post("/api/v1/control/access/sync/apply", {
			previewId: preview.previewId,
			confirm: true,
		});
		notify(result.message || "跨实例同步完成");
		closeDialog($("#access-sync-dialog"));
		await loadInstances(true);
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
		identityState = auth;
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

async function copyTextValue(value, successMessage) {
	if (!value) return;
	try {
		await navigator.clipboard.writeText(value);
		notify(successMessage);
	} catch {
		notify("复制失败，请手动选择文本复制", true);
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
	closeDialog(dialog);
}

function schedulePluginRefreshAfterInstall() {
	[1500, 4000, 8000].forEach((delay) => {
		setTimeout(() => {
			loadCommandCatalog();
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
	banner.classList.remove("hidden");
	banner.classList.toggle("staged", staged);
	$("#pending-update-title").textContent = staged
		? `更新已暂存：v${pending.version}`
		: `更新包已下载：v${pending.version}`;
	$("#pending-update-text").textContent = staged
		? "新版本已暂存到 mods 目录并准备好新的 Manager Agent，点击“重启管理服务”完成切换。"
		: `安装包已下载并校验到 ${displayPath(pending.jarPath || "当前实例 updates 目录")}。点击“停止服务并应用更新”后将自动重启管理服务并加载新版本。`;
	const applyButton = $("#apply-pending-update");
	if (applyButton) {
		applyButton.classList.remove("hidden");
		applyButton.disabled = false;
		applyButton.innerHTML = staged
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
			target.innerHTML = `
				<strong><i data-lucide="download"></i>更新包已准备好：v${escapeHtml(pending.version)}</strong>
				<span>${pending.status === "staged" ? "已暂存到 mods 目录并准备好新 Agent，重启管理服务即可完成切换。" : "已下载并校验，可停止服务、应用更新并自动重启管理服务。"}</span>
				<button class="button primary apply-update-action" type="button"><i data-lucide="${pending.status === "staged" ? "refresh-cw" : "package-check"}"></i>${pending.status === "staged" ? "重启管理服务并应用更新" : "停止服务并应用更新"}</button>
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
		const updateAction = staged
			? '<button class="button primary apply-update-action" type="button"><i data-lucide="refresh-cw"></i>重启管理服务并应用更新</button>'
			: pending
				? '<button class="button primary apply-update-action" type="button"><i data-lucide="package-check"></i>停止服务并应用更新</button>'
				: '<button class="button primary download-update-action" type="button"><i data-lucide="download"></i>下载更新</button>';
		const stateText = staged
			? `更新已暂存到 ${escapeHtml(displayPath(pending.modPath || "mods 目录"))}，重启管理服务后将加载新版本。`
			: pending
				? "更新包已下载并校验，应用时会停止 Minecraft 与 MCDR，并自动重启管理服务。"
				: "检查更新不会自动下载安装包。点击“下载更新”获取并校验更新包，然后在确认后重启更新。";
		target.className = "update-result available";
		target.innerHTML = `
			<strong><i data-lucide="sparkles"></i>发现新版本 ${escapeHtml(latest)}</strong>
			<span>${result.prerelease ? "预发布版本" : "正式版本"} · ${result.authenticated ? "已通过 GitHub 令牌认证" : "公开接口检查"}</span>
			<span>${stateText}</span>
			${pending && !staged ? `<span>安装包：<code>${escapeHtml(displayPath(pending.jarPath || ""))}</code></span>` : ""}
			${updateAction}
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
		if (result.updateAvailable && result.pendingUpdate) {
			notify(`发现新版本 v${result.latestVersion}，更新包已准备好`);
		} else if (result.updateAvailable) {
			notify(`发现新版本 v${result.latestVersion}，请点击“下载更新”`);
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

async function applyPendingUpdate() {
	const button = $("#apply-pending-update");
	const actionButtons = $$("#apply-pending-update, .apply-update-action");
	if (actionButtons.some((item) => item.disabled)) return;
	if (!confirm("将停止 Minecraft 与 MCDR，应用已下载的更新包并自动重启管理服务。确认继续？")) return;
	updateRestartRequested = true;
	showManagerShutdownOverlay(
		"正在应用更新",
		"正在安全停止 Minecraft 与 MCDR，随后重启管理服务并加载新版本...",
	);
	actionButtons.forEach((item) => {
		item.disabled = true;
		item.innerHTML = '<i data-lucide="loader-circle"></i>正在应用并重启...';
	});
	renderIcons();
	try {
		const result = await post("/api/v1/update/apply");
		if (result.restarting) {
			updateRestartRequested = true;
			showManagerShutdownOverlay(
				"正在重启管理服务",
				"正在应用新版本并重新加载管理页面，请稍候...",
			);
			notify(result.message || "更新已应用，管理服务正在重启");
			return;
		}
		updateRestartRequested = false;
		hideManagerShutdownOverlay();
		renderPendingUpdateBanner(result.pendingUpdate);
		notify(result.message || "更新已暂存，请重启管理服务");
		await loadUpdateStatus();
		await loadStatus();
	} catch (error) {
		let managerReachable = false;
		try {
			await api("/api/v1/status");
			managerReachable = true;
		} catch {
			// The Manager may already be restarting and temporarily unreachable.
		}
		if (!managerReachable) {
			notify("管理服务正在重启，请等待页面自动恢复");
			return;
		}
		updateRestartRequested = false;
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
			notify(error.message, true);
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
	if (event.target.closest("#instance-migrate-close, #instance-migrate-cancel")) {
		closeDialog($("#instance-migrate-dialog"));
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
		await switchToInstance(instanceSelect.dataset.instanceSelect || "");
		return;
	}
	const instanceEnter = event.target.closest("[data-instance-enter]");
	if (instanceEnter) {
		switchToInstance(instanceEnter.dataset.instanceEnter || "", "console");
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
			setTimeout(() => {
				loadPlugins();
				loadCommandCatalog();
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
		closeDialog($("#restore-dialog"));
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
	const restarting = /重启/.test(String(title || ""));
	overlay.classList.toggle("restarting", restarting);
	const icon = $("#manager-shutdown-icon");
	if (icon) icon.setAttribute("data-lucide", restarting ? "rotate-cw" : "power-off");
	$("#manager-shutdown-title").textContent = title;
	$("#manager-shutdown-text").textContent = text;
	overlay.classList.remove("hidden");
	renderIcons();
}

function hideManagerShutdownOverlay() {
	$("#manager-shutdown-overlay")?.classList.add("hidden");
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
			hideManagerShutdownOverlay();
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
	const stopping = Boolean(status?.mcdrOnline || status?.minecraftOnline || status?.minecraftActive);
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
	const lines = consoleLinesBySource[consoleSource] || [];
	consoleClearMarkers[consoleSource] = lines.at(-1) || null;
	consoleLinesBySource[consoleSource] = [];
	renderConsole();
});
$("#refresh-console").addEventListener("click", () => {
	Promise.all([loadLogs(), loadCommandCatalog()]);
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
$("#open-guide").addEventListener("click", openGuide);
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

$$("[data-settings-tab]").forEach((button) => {
	button.addEventListener("click", () => setSettingsTab(button.dataset.settingsTab));
});

$$("[data-instance-detail-tab]").forEach((button) => {
	button.addEventListener("click", () => setInstanceDetailTab(button.dataset.instanceDetailTab));
});

$("#open-access-sync-from-players")?.addEventListener("click", openAccessSyncDialog);
$("#open-access-sync-from-permissions")?.addEventListener("click", openAccessSyncDialog);
$("#access-sync-close")?.addEventListener("click", () => closeDialog($("#access-sync-dialog")));
$("#access-sync-cancel")?.addEventListener("click", () => closeDialog($("#access-sync-dialog")));
$("#access-sync-source")?.addEventListener("change", (event) => {
	accessSyncState.sourceId = event.target.value;
	accessSyncState.targetIds = new Set();
	renderAccessSyncTargets();
	loadAccessSyncSource();
});
$("#access-sync-targets")?.addEventListener("change", (event) => {
	const checkbox = event.target.closest("[data-access-sync-target]");
	if (!checkbox) return;
	if (checkbox.checked) accessSyncState.targetIds.add(checkbox.dataset.accessSyncTarget);
	else accessSyncState.targetIds.delete(checkbox.dataset.accessSyncTarget);
	checkbox.closest(".access-sync-target")?.classList.toggle("selected", checkbox.checked);
	$("#access-sync-target-count").textContent = accessSyncState.targetIds.size
		? `已选 ${accessSyncState.targetIds.size} 个目标`
		: "未选择";
	invalidateAccessSyncPreview();
});
$("#access-sync-player-list")?.addEventListener("change", (event) => {
	const checkbox = event.target.closest("[data-access-sync-player]");
	if (!checkbox) return;
	const key = String(checkbox.dataset.accessSyncPlayer || "").toLowerCase();
	if (checkbox.checked) accessSyncState.selected.add(key);
	else accessSyncState.selected.delete(key);
	checkbox.closest(".access-sync-player")?.classList.toggle("selected", checkbox.checked);
	$("#access-sync-selected-summary").textContent = `已选 ${accessSyncState.selected.size} 名玩家`;
	invalidateAccessSyncPreview();
});
for (const selector of ["#access-sync-player-search", "#access-sync-level-filter"]) {
	$(selector)?.addEventListener("input", () => {
		renderAccessSyncPlayers();
		invalidateAccessSyncPreview();
	});
}
$("#access-sync-select-visible")?.addEventListener("click", () => {
	for (const player of filteredAccessSyncPlayers()) {
		accessSyncState.selected.add(String(player.name).toLowerCase());
	}
	renderAccessSyncPlayers();
	invalidateAccessSyncPreview();
});
$("#access-sync-clear-players")?.addEventListener("click", () => {
	accessSyncState.selected.clear();
	renderAccessSyncPlayers();
	invalidateAccessSyncPreview();
});
$$('input[name="access-sync-scope"]').forEach((input) => {
	input.addEventListener("change", () => {
		const selected = document.querySelector('input[name="access-sync-scope"]:checked')?.value === "selected";
		$("#access-sync-player-panel")?.classList.toggle("disabled", !selected);
		invalidateAccessSyncPreview();
	});
});
$$('input[name="access-sync-section"], input[name="access-sync-mode"]').forEach((input) => {
	input.addEventListener("change", invalidateAccessSyncPreview);
});
$("#access-sync-preview-button")?.addEventListener("click", previewAccessSync);
$("#access-sync-apply")?.addEventListener("click", applyAccessSync);
$("#access-sync-confirm")?.addEventListener("change", (event) => {
	const preview = accessSyncState.preview;
	const anyChanges = (preview?.targets || []).some((item) => item.hasChanges);
	const apply = $("#access-sync-apply");
	if (apply) apply.disabled = !(preview?.canApply && preview?.previewId && anyChanges && event.target.checked);
});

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
	setTheme("system");
	notify(t("theme.reset", null, "主题已恢复为跟随系统"));
});

$("#appearance-animation-level")?.addEventListener("change", (event) => {
	setAnimationLevel(event.target.value);
});

$("#appearance-card-style")?.addEventListener("change", (event) => {
	if (!["liquid-glass", "soft-glass", "classic"].includes(event.target.value)) return;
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
$("#overview-open-settings")?.addEventListener("click", () => setActiveView("settings"));
$("#overview-open-messages")?.addEventListener("click", () => setActiveView("messages"));
$("#overview-create-backup")?.addEventListener("click", () => $("#create-backup")?.click());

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
const controlCenterAvailable = await initInstances();

const requestedView = location.hash.replace(/^#/, "");
if (requestedView && viewTitles[requestedView]
		&& (controlCenterAvailable || requestedView !== "instances")) {
	setActiveView(requestedView);
} else if (controlCenterAvailable && !requestedView) {
	loadInstances();
}

applyVersionPresentation();
renderIcons();
updateConsoleRouteHint();
if (!controlCenterAvailable) connectEvents();
loadStatus();
if (!controlCenterAvailable) loadPortStatus();
loadBackups();
loadMessages();
if (controlCenterAvailable) loadVelocityStatus();
loadUpdateStatus();
loadSystemInfo();
loadIdentityStatus();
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

