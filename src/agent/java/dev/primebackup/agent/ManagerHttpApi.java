/*
 * PrimeBackup Porting - Exposes the versioned authenticated HTTP API, web UI assets, and security headers.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

final class ManagerHttpApi implements AutoCloseable {
	private static final Gson GSON = new Gson();
	private static final TypeToken<Map<String, Object>> MAP_TYPE = new TypeToken<>() { };
	private static final int MAX_REQUEST_BODY_BYTES = 1024 * 1024;
	private static final Set<String> LOCAL_OWNER_AUTH_PATHS = Set.of(
			"/api/v1/auth/credentials",
			"/api/v1/auth/users",
			"/api/v1/auth/public-keys/preview",
			"/api/v1/auth/settings",
			"/api/v1/auth/users/action",
			"/api/v1/auth/authorized-keys"
	);

	private final ManagerService service;
	private final EventHub events;
	private final ManagerAuth auth;
	private final ControlCenter controlCenter;
	private final HttpServer server;

	ManagerHttpApi(ManagerService service, EventHub events, String host, int port) throws IOException {
		this(service, events, host, port, null);
	}

	ManagerHttpApi(
			ManagerService service,
			EventHub events,
			String host,
			int port,
			ControlCenter controlCenter
	) throws IOException {
		this.service = service;
		this.events = events;
		this.auth = new ManagerAuth(service.config(), service.users());
		this.controlCenter = controlCenter;
		this.server = HttpServer.create(new InetSocketAddress(host, port), 32);
		this.server.setExecutor(Executors.newFixedThreadPool(16, Thread.ofPlatform()
				.name("primebackup-http-", 0)
				.daemon(true)
				.factory()));
		this.server.createContext("/", this::handle);
	}

	void start() {
		server.start();
	}

	int port() {
		return server.getAddress().getPort();
	}

	private void handle(HttpExchange exchange) throws IOException {
		try {
			String path = exchange.getRequestURI().getPath();
			if (path.equals("/") || path.equals("/index.html")) {
				if (!auth.isAuthenticated(exchange)) {
					redirect(exchange, "/login");
					return;
				}
				sendUi(exchange, "index.html", "text/html; charset=utf-8");
				return;
			}
			if (path.equals("/login")) {
				if (auth.isAuthenticated(exchange)) {
					redirect(exchange, "/");
					return;
				}
				sendUi(exchange, "login.html", "text/html; charset=utf-8");
				return;
			}
			if (path.equals("/login.js")) {
				sendUi(exchange, "login.js", "text/javascript; charset=utf-8");
				return;
			}
			if (path.equals("/theme-core.js")) {
				sendUi(exchange, "theme-core.js", "text/javascript; charset=utf-8");
				return;
			}
			if (path.equals("/boot-theme.js")) {
				sendUi(exchange, "boot-theme.js", "text/javascript; charset=utf-8");
				return;
			}
			if (path.equals("/localization.js")) {
				sendUi(exchange, "localization.js", "text/javascript; charset=utf-8");
				return;
			}
			if (path.equals("/style.css")) {
				sendUi(exchange, "style.css", "text/css; charset=utf-8");
				return;
			}
			if (serveUiAsset(exchange, path, "/icon.svg", "icon.svg", "image/svg+xml")
					|| serveUiAsset(exchange, path, "/icon.png", "icon.png", "image/png")
					|| serveUiAsset(exchange, path, "/favicon.ico", "favicon.ico", "image/x-icon")
					|| serveUiAsset(exchange, path, "/favicon-16x16.png", "favicon-16x16.png", "image/png")
					|| serveUiAsset(exchange, path, "/favicon-32x32.png", "favicon-32x32.png", "image/png")
					|| serveUiAsset(exchange, path, "/apple-touch-icon.png", "apple-touch-icon.png", "image/png")
					|| serveUiAsset(exchange, path, "/holiday/santa-hat.svg", "holiday/santa-hat.svg", "image/svg+xml")
					|| serveUiAsset(exchange, path, "/holiday/snowflake.svg", "holiday/snowflake.svg", "image/svg+xml")
					|| serveUiAsset(exchange, path, "/holiday/holly.svg", "holiday/holly.svg", "image/svg+xml")
					|| serveUiAsset(exchange, path, "/holiday/ornament.svg", "holiday/ornament.svg", "image/svg+xml")) {
				return;
			}
			if (path.equals("/health")) {
				Map<String, Object> health = new LinkedHashMap<>();
				health.put("ok", true);
				health.put("version", ManagerMain.VERSION);
				health.put("controlCenter", controlCenter != null);
				health.put("instanceId", service.config().instanceId());
				health.put("instanceName", service.config().instanceName());
				sendJson(exchange, 200, health);
				return;
			}
			if (path.equals("/api/v1/localization") && exchange.getRequestMethod().equals("GET")) {
				String requestedLocale = query(exchange).get("locale");
				sendJson(exchange, 200, service.localization().bundle(requestedLocale));
				return;
			}
			if (path.equals("/api/v1/auth/status") && exchange.getRequestMethod().equals("GET")) {
				sendJson(exchange, 200, authStatus(exchange));
				return;
			}
			if (path.equals("/api/v1/auth/login") && exchange.getRequestMethod().equals("POST")) {
				if (!service.config().remoteLoginEnabled()) {
					sendJson(exchange, 403, Map.of(
							"error", "remote_login_disabled",
							"message", "外部用户登录未开放，请从服务器本机访问或使用 SSH 隧道"
					));
					return;
				}
				if (!service.users().hasEnabledUsers()) {
					sendJson(exchange, 503, Map.of(
							"error", "remote_auth_not_configured",
							"message", "尚未创建可登录用户，请先在服务器本机管理后台添加账号"
					));
					return;
				}
				Map<String, Object> body = readBody(exchange);
				String username = String.valueOf(body.getOrDefault("username", ""));
				String password = String.valueOf(body.getOrDefault("password", ""));
				ManagerUsers.UserSummary user = auth.login(exchange, username, password);
				if (user == null) {
					sendJson(exchange, 401, Map.of("error", "invalid_credentials"));
					return;
				}
				sendJson(exchange, 200, Map.of(
						"accepted", true,
						"username", user.username(),
						"user", userMap(user)
				));
				return;
			}
			if (path.equals("/api/v1/auth/logout") && exchange.getRequestMethod().equals("POST")) {
				auth.logout(exchange);
				sendJson(exchange, 200, Map.of("loggedOut", true));
				return;
			}
			if (!auth.isAuthenticated(exchange)) {
				sendJson(exchange, 401, Map.of("error", "authentication_required"));
				return;
			}
			if (path.equals("/app.js")) {
				sendUi(exchange, "app.js", "text/javascript; charset=utf-8");
				return;
			}
			if (path.equals("/api-client.js")) {
				sendUi(exchange, "api-client.js", "text/javascript; charset=utf-8");
				return;
			}
			if (path.equals("/lucide.min.js")) {
				sendUi(exchange, "lucide.min.js", "text/javascript; charset=utf-8");
				return;
			}
			if (path.equals("/api/v1/events") && events.isWebSocketRequest(exchange)) {
				if (!auth.isAuthenticated(exchange)) {
					sendJson(exchange, 401, Map.of("error", "unauthorized"));
					return;
				}
				String ticket = query(exchange).get("ticket");
				boolean accepted = ticket != null
						? events.consumeTicket(ticket)
						: tokenMatches(exchange.getRequestHeaders().getFirst("X-PrimeBackup-Token"));
				if (!accepted) {
					sendJson(exchange, 401, Map.of("error", "unauthorized"));
					return;
				}
				String requestedInstance = exchange.getRequestHeaders().getFirst("X-PrimeBackup-Instance");
				if (requestedInstance == null || requestedInstance.isBlank()) {
					requestedInstance = query(exchange).get("instance");
				}
				if (controlCenter != null && requestedInstance != null && !requestedInstance.isBlank()) {
					if (!controlCenter.hasInstance(requestedInstance)) {
						sendJson(exchange, 404, Map.of("error", "instance_not_found"));
						return;
					}
					sendJson(exchange, 501, Map.of(
							"error", "websocket_proxy_unavailable",
							"message", "多实例实验版当前使用 2 秒轮询更新实例状态和日志"
					));
					return;
				}
				events.upgrade(exchange);
				return;
			}
			if (!path.startsWith("/api/v1/")) {
				sendJson(exchange, 404, Map.of("error", "not_found"));
				return;
			}
			if (!authorized(exchange)) {
				sendJson(exchange, 401, Map.of("error", "unauthorized"));
				return;
			}
			if (isPrimeBackupApiPath(path) && !primeBackupAvailable(exchange)) {
				sendJson(exchange, 409, Map.of(
						"error", "plugin_unavailable",
						"message", "当前实例未安装或未启用 PrimeBackup 插件，相关功能已隐藏"
				));
				return;
			}
			if (controlCenter != null && handleControlRoutes(exchange, path)) {
				return;
			}
			if (controlCenter != null && ControlCenter.isInstanceScopedPath(path)) {
				String requestedInstance = exchange.getRequestHeaders().getFirst("X-PrimeBackup-Instance");
				if (requestedInstance == null || requestedInstance.isBlank()) {
					requestedInstance = query(exchange).get("instance");
				}
				controlCenter.proxyHttp(exchange, controlCenter.resolveInstanceId(requestedInstance));
				return;
			}
			route(exchange, path, query(exchange));
		} catch (RequestBodyTooLargeException e) {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("error", "payload_too_large");
			output.put("code", ErrorCatalog.E_REQUEST_TOO_LARGE);
			output.put("message", ErrorCatalog.message(ErrorCatalog.E_REQUEST_TOO_LARGE, Map.of()));
			sendJson(exchange, 413, output);
		} catch (ErrorCatalog.CodedException e) {
			ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
			sendJson(exchange, problem.status(), ErrorCatalog.payload(problem, problem.code()));
		} catch (ErrorCatalog.IoCodedException e) {
			ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
			sendJson(exchange, problem.status(), ErrorCatalog.payload(problem, problem.code()));
		} catch (IllegalArgumentException e) {
			ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
			sendJson(exchange, 400, ErrorCatalog.payload(problem, "bad_request"));
		} catch (Exception e) {
			ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
			sendJson(exchange, 500, ErrorCatalog.payload(problem, "internal_error"));
		} finally {
			if (exchange.getResponseCode() != -1) {
				exchange.close();
			}
		}
	}

	private boolean handleControlRoutes(HttpExchange exchange, String path) throws IOException {
		String method = exchange.getRequestMethod();
		if (path.equals("/api/v1/plugins/availability")) {
			if (!requireGet(exchange, method)) return true;
			try {
				String instanceId = query(exchange).getOrDefault("instance", "");
				sendJson(exchange, 200, controlCenter.pluginsAvailability(instanceId));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_instance", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/fs/directories")) {
			if (!requireGet(exchange, method)) return true;
			try {
				String requested = query(exchange).getOrDefault("path", "");
				sendHostPathJson(exchange, 200, controlCenter.browseDirectories(requested));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_directory", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "directory_browse_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/instances")) {
			if (method.equals("GET")) {
				sendJson(exchange, 200, controlCenter.listInstances());
			} else if (method.equals("POST")) {
				try {
					sendJson(exchange, 201, controlCenter.createInstance(readBody(exchange)));
				} catch (IllegalArgumentException e) {
					sendJson(exchange, 400, Map.of("error", "invalid_instance", "message", e.getMessage()));
				}
			} else {
				methodNotAllowed(exchange);
			}
			return true;
		}
		if (path.equals("/api/v1/instances/update")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.updateInstance(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_instance", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "instance_update_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/instances/action")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 202, controlCenter.action(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
				sendJson(exchange, 400, ErrorCatalog.payload(problem, "invalid_instance_action"));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				sendJson(exchange, 503, Map.of("error", "interrupted", "message", "实例操作被中断"));
			} catch (IllegalStateException e) {
				ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
				sendJson(
						exchange,
						problem.status() == 500 ? 409 : problem.status(),
						ErrorCatalog.payload(problem, "instance_action_failed")
				);
			}
			return true;
		}
		if (path.equals("/api/v1/instances/delete")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.deleteInstance(readBody(exchange)));
			} catch (ErrorCatalog.CodedException e) {
				ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
				sendJson(
						exchange,
						problem.status(),
						ErrorCatalog.payload(problem, problem.code())
				);
			} catch (IllegalArgumentException e) {
				ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
				sendJson(exchange, 400, ErrorCatalog.payload(problem, "invalid_instance_delete"));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				sendJson(exchange, 503, Map.of("error", "interrupted", "message", "实例删除被中断"));
			} catch (Exception e) {
				ErrorCatalog.Problem problem = ErrorCatalog.classify(e);
				sendJson(
						exchange,
						problem.status() >= 400 && problem.status() < 500 ? problem.status() : 500,
						ErrorCatalog.payload(problem, "instance_delete_failed")
				);
			}
			return true;
		}
		if (path.equals("/api/v1/instances/switch")) {
			if (!requirePost(exchange, method)) return true;
			try {
				Map<String, Object> body = readBody(exchange);
				String source = exchange.getRequestHeaders().getFirst("X-PrimeBackup-Instance");
				if (source != null && !source.isBlank() && !body.containsKey("sourceInstanceId")) {
					body.put("sourceInstanceId", source);
				}
				sendJson(exchange, 200, controlCenter.switchPlayer(body));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_switch", "message", e.getMessage()));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				sendJson(exchange, 503, Map.of("error", "interrupted", "message", "切服请求被中断"));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "switch_rejected", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/instances/migrate/scan")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.scanMigration(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_migration", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "migration_scan_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/instances/migrate/import")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 201, controlCenter.importMigration(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_migration", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "migration_blocked", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "migration_import_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/velocity")) {
			if (method.equals("GET")) {
				sendJson(exchange, 200, controlCenter.velocityStatus());
			} else if (method.equals("POST") || method.equals("PUT")) {
				try {
					sendJson(exchange, 200, controlCenter.configureVelocity(readBody(exchange)));
				} catch (IllegalArgumentException e) {
					sendJson(exchange, 400, Map.of("error", "invalid_velocity_config", "message", e.getMessage()));
				} catch (IOException e) {
					sendJson(exchange, 500, Map.of("error", "velocity_config_failed", "message", e.getMessage()));
				}
			} else {
				methodNotAllowed(exchange);
			}
			return true;
		}
		if (path.equals("/api/v1/control/velocity/action")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.velocityAction(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_velocity_action", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "velocity_action_rejected", "message", e.getMessage()));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				sendJson(exchange, 503, Map.of("error", "interrupted", "message", "Velocity 操作被中断"));
			} catch (IOException e) {
				sendJson(exchange, 502, Map.of("error", "velocity_download_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/audit/events")) {
			if (!requireGet(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.auditEvents(query(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_audit_query", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/access/sync/preview")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.previewAccessSync(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_access_sync", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "access_sync_blocked", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "access_sync_preview_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/access/sync/source")) {
			if (!requireGet(exchange, method)) return true;
			try {
				String instanceId = query(exchange).getOrDefault("instance", "");
				sendJson(exchange, 200, controlCenter.accessSyncSource(instanceId));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_instance", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "access_sync_source_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/access/sync/apply")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.applyAccessSync(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_access_sync", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "access_sync_blocked", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "access_sync_apply_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/sync/source")) {
			if (!requireGet(exchange, method)) return true;
			try {
				String instanceId = query(exchange).getOrDefault("instance", "");
				sendJson(exchange, 200, controlCenter.syncSource(instanceId));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_instance", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "sync_source_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/instances/storage")) {
			if (!requireGet(exchange, method)) return true;
			try {
				String instanceId = query(exchange).getOrDefault("instance", "");
				sendJson(exchange, 200, controlCenter.instanceStorage(instanceId));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_instance", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "instance_storage_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/world/sync/preview")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.previewWorldSync(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_world_sync", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "world_sync_blocked", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "world_sync_preview_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/world/sync/apply")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.applyWorldSync(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_world_sync", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "world_sync_blocked", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "world_sync_apply_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/backup/sync/preview")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.previewBackupSync(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_backup_sync", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "backup_sync_blocked", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "backup_sync_preview_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/backup/sync/apply")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.applyBackupSync(readBody(exchange)));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_backup_sync", "message", e.getMessage()));
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "backup_sync_blocked", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "backup_sync_apply_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/control/backup/schedule")) {
			if (method.equals("GET")) {
				try {
					String instanceId = query(exchange).getOrDefault("instance", "");
					sendJson(exchange, 200, controlCenter.backupSchedule(instanceId));
				} catch (IllegalArgumentException e) {
					sendJson(exchange, 400, Map.of("error", "invalid_instance", "message", e.getMessage()));
				} catch (IllegalStateException e) {
					sendJson(exchange, 409, Map.of("error", "plugin_unavailable", "message", e.getMessage()));
				} catch (IOException e) {
					sendJson(exchange, 500, Map.of("error", "backup_schedule_read_failed", "message", e.getMessage()));
				}
			} else if (method.equals("POST")) {
				try {
					sendJson(exchange, 200, controlCenter.updateBackupSchedule(readBody(exchange)));
				} catch (IllegalArgumentException e) {
					sendJson(exchange, 400, Map.of("error", "invalid_backup_schedule", "message", e.getMessage()));
				} catch (IllegalStateException e) {
					sendJson(exchange, 409, Map.of("error", "plugin_unavailable", "message", e.getMessage()));
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					sendJson(exchange, 503, Map.of("error", "interrupted", "message", "保存定时备份配置被中断"));
				} catch (IOException e) {
					sendJson(exchange, 500, Map.of("error", "backup_schedule_save_failed", "message", e.getMessage()));
				}
			} else {
				methodNotAllowed(exchange);
			}
			return true;
		}
		if (path.equals("/api/v1/control/sync/schedule")) {
			if (method.equals("GET")) {
				sendJson(exchange, 200, controlCenter.syncScheduleStatus());
			} else if (method.equals("POST")) {
				try {
					sendJson(exchange, 200, controlCenter.updateSyncSchedule(readBody(exchange)));
				} catch (IllegalArgumentException e) {
					sendJson(exchange, 400, Map.of("error", "invalid_sync_schedule", "message", e.getMessage()));
				} catch (IllegalStateException e) {
					sendJson(exchange, 409, Map.of("error", "sync_schedule_busy", "message", e.getMessage()));
				} catch (IOException e) {
					sendJson(exchange, 500, Map.of("error", "sync_schedule_save_failed", "message", e.getMessage()));
				}
			} else {
				methodNotAllowed(exchange);
			}
			return true;
		}
		if (path.equals("/api/v1/control/sync/schedule/run")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 202, controlCenter.runSyncScheduleNow());
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of("error", "sync_schedule_busy", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/search")) {
			if (!requireGet(exchange, method)) return true;
			try {
				Map<String, String> params = query(exchange);
				String q = params.getOrDefault("q", "");
				String scope = params.getOrDefault("scope", "");
				int limit = Math.max(1, Math.min(200, parseInt(params.getOrDefault("limit", "80"), 80)));
				sendJson(exchange, 200, controlCenter.globalSearch(q, scope, limit));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_search", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/messages")) {
			if (!requireGet(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.listMessages(messageLimit(query(exchange))));
			} catch (IllegalStateException e) {
				sendJson(exchange, 500, Map.of("error", "messages_read_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/messages/detail")) {
			if (!requireGet(exchange, method)) return true;
			Map<String, Object> detail = controlCenter.messageDetail(query(exchange).get("id"));
			if (detail == null) {
				sendJson(exchange, 404, Map.of("error", "message_not_found"));
			} else {
				sendJson(exchange, 200, detail);
			}
			return true;
		}
		if (path.equals("/api/v1/messages/read")) {
			if (!requirePost(exchange, method)) return true;
			try {
				String id = stringValue(readBody(exchange).get("id"));
				Map<String, Object> result = controlCenter.markMessageRead(id);
				if (result == null) {
					sendJson(exchange, 404, Map.of("error", "message_not_found"));
				} else {
					sendJson(exchange, 200, result);
				}
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "message_update_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/messages/read-all")) {
			if (!requirePost(exchange, method)) return true;
			try {
				sendJson(exchange, 200, controlCenter.markAllMessagesRead());
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "message_update_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/messages/delete")) {
			if (!requirePost(exchange, method)) return true;
			try {
				String id = stringValue(readBody(exchange).get("id"));
				Map<String, Object> result = controlCenter.deleteMessage(id);
				if (result == null) {
					sendJson(exchange, 404, Map.of("error", "message_not_found"));
				} else {
					sendJson(exchange, 200, result);
				}
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "message_delete_failed", "message", e.getMessage()));
			}
			return true;
		}
		if (path.equals("/api/v1/manager/info")) {
			if (!requireGet(exchange, method)) return true;
			Map<String, Object> info = new LinkedHashMap<>();
			info.put("ok", true);
			info.put("version", ManagerMain.VERSION);
			info.put("controlCenter", true);
			info.put("instanceId", service.config().instanceId());
			info.put("instanceName", service.config().instanceName());
			info.put("managerInstanceId", ManagerMain.PROCESS_INSTANCE_ID);
			info.put("pid", ProcessHandle.current().pid());
			sendJson(exchange, 200, info);
			return true;
		}
		if (path.equals("/api/v1/manager/restart")) {
			if (!requirePost(exchange, method)) return true;
			Map<String, Object> body = readBody(exchange);
			if (!"restart".equals(String.valueOf(body.getOrDefault("confirm", "")))) {
				sendJson(exchange, 400, Map.of(
						"error", "confirmation_required",
						"message", "重启控制中心需要明确确认"
				));
				return true;
			}
			try {
				sendJson(exchange, 202, controlCenter.restartControlCenterAsync());
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of(
						"error", "operation_busy",
						"message", e.getMessage() == null ? "控制中心正在执行其他操作" : e.getMessage()
				));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of(
						"error", "restart_failed",
						"message", e.getMessage() == null ? "无法调度控制中心重启" : e.getMessage()
				));
			}
			return true;
		}
		if (path.equals("/api/v1/manager/shutdown")) {
			if (!requirePost(exchange, method)) return true;
			Map<String, Object> body = readBody(exchange);
			if (!"shutdown".equals(String.valueOf(body.getOrDefault("confirm", "")))) {
				sendJson(exchange, 400, Map.of(
						"error", "confirmation_required",
						"message", "关闭控制中心需要明确确认"
				));
				return true;
			}
			try {
				sendJson(exchange, 202, controlCenter.shutdownAllAsync());
			} catch (IllegalStateException e) {
				sendJson(exchange, 409, Map.of(
						"error", "operation_busy",
						"message", e.getMessage() == null ? "控制中心正在执行其他操作" : e.getMessage()
				));
			}
			return true;
		}
		return false;
	}

	private boolean isPrimeBackupApiPath(String path) {
		return path.equals("/api/v1/backups")
				|| path.startsWith("/api/v1/backups/")
				|| path.startsWith("/api/v1/pb/")
				|| path.startsWith("/api/v1/database/");
	}

	private boolean primeBackupAvailable(HttpExchange exchange) {
		if (controlCenter == null) {
			return PluginAvailability.primeBackupEnabled(service.config().workspaceDirectory());
		}
		String requestedInstance = exchange.getRequestHeaders().getFirst("X-PrimeBackup-Instance");
		if (requestedInstance == null || requestedInstance.isBlank()) {
			requestedInstance = query(exchange).get("instance");
		}
		return controlCenter.primeBackupEnabled(controlCenter.resolveInstanceId(requestedInstance));
	}

	private void sendMcdrNotRunning(HttpExchange exchange, String operation) throws IOException {
		String instance = service.config().instanceName();
		ErrorCatalog.Problem problem = ErrorCatalog.problem(
				ErrorCatalog.E_MCDR_NOT_RUNNING,
				ErrorCatalog.params(
						"instance", instance == null || instance.isBlank() ? "当前实例" : instance,
						"operation", operation == null || operation.isBlank() ? "该操作" : operation
				)
		);
		sendJson(exchange, 409, ErrorCatalog.payload(problem, problem.code()));
	}

	private void sendMinecraftNotRunning(HttpExchange exchange, String operation) throws IOException {
		String instance = service.config().instanceName();
		ErrorCatalog.Problem problem = ErrorCatalog.problem(
				ErrorCatalog.E_MINECRAFT_NOT_RUNNING,
				ErrorCatalog.params(
						"instance", instance == null || instance.isBlank() ? "当前实例" : instance,
						"operation", operation == null || operation.isBlank() ? "该操作" : operation
				)
		);
		sendJson(exchange, 409, ErrorCatalog.payload(problem, problem.code()));
	}

	private boolean requireLocalOwner(HttpExchange exchange) throws IOException {
		if (auth.isLocal(exchange)) {
			return true;
		}
		ErrorCatalog.Problem problem = ErrorCatalog.problem(
				ErrorCatalog.E_LOCAL_ADMIN_REQUIRED,
				Map.of()
		);
		sendJson(exchange, 403, ErrorCatalog.payload(problem, problem.code()));
		return false;
	}

	static boolean isLocalOwnerOnlyAuthPath(String path) {
		return LOCAL_OWNER_AUTH_PATHS.contains(path);
	}

	private PythonBridgeClient.Response normalizeBridgeResponse(
			String path,
			PythonBridgeClient.Response response
	) {
		if (response == null || response.status() < 400 || response.body() == null) {
			return response;
		}
		try {
			JsonObject object = JsonParser.parseString(response.body()).getAsJsonObject();
			String error = object.has("error") && !object.get("error").isJsonNull()
					? object.get("error").getAsString()
					: "";
			String instance = service.config().instanceName();
			String safeInstance = instance == null || instance.isBlank() ? "当前实例" : instance;
			String operation = bridgeOperationLabel(path);
			if ("mcdr_required".equals(error)) {
				ErrorCatalog.Problem problem = ErrorCatalog.problem(
						ErrorCatalog.E_MCDR_NOT_RUNNING,
						ErrorCatalog.params("instance", safeInstance, "operation", operation)
				);
				return new PythonBridgeClient.Response(
						409,
						Json.write(ErrorCatalog.payload(problem, problem.code()))
				);
			}
			if ("server_offline".equals(error)) {
				ErrorCatalog.Problem problem = ErrorCatalog.problem(
						ErrorCatalog.E_MINECRAFT_NOT_RUNNING,
						ErrorCatalog.params("instance", safeInstance, "operation", operation)
				);
				return new PythonBridgeClient.Response(
						409,
						Json.write(ErrorCatalog.payload(problem, problem.code()))
				);
			}
		} catch (RuntimeException ignored) {
		}
		return response;
	}

	static String bridgeOperationLabel(String path) {
		if (path == null) return "该操作";
		return switch (path) {
			case "/api/v1/backups" -> "读取备份列表";
			case "/api/v1/backups/create" -> "立即备份";
			case "/api/v1/backups/restore" -> "恢复备份";
			case "/api/v1/backups/delete" -> "删除备份";
			case "/api/v1/pb/command" -> "执行 PrimeBackup 命令";
			case "/api/v1/database/overview" -> "读取数据库信息";
			case "/api/v1/database/validate" -> "验证数据库备份";
			case "/api/v1/database/validate/status" -> "读取数据库验证状态";
			case "/api/v1/plugins" -> "读取 MCDR 插件列表";
			case "/api/v1/plugins/reload" -> "重载 MCDR 插件";
			case "/api/v1/mcdr/plugins" -> "读取 MCDR 插件列表";
			case "/api/v1/mcdr/plugins/freeze" -> "导出 MCDR 插件依赖清单";
			case "/api/v1/mcdr/plugins/action" -> "管理 MCDR 插件";
			case "/api/v1/mcdr/plugins/catalogue" -> "浏览 MCDR 插件目录";
			case "/api/v1/mcdr/plugins/catalogue/detail" -> "读取 MCDR 插件详情";
			case "/api/v1/mcdr/plugins/catalogue/install" -> "安装 MCDR 插件";
			case "/api/v1/mods" -> "读取 Fabric Mod 列表";
			case "/api/v1/mods/toggle" -> "启停 Fabric Mod";
			case "/api/v1/commands/catalog" -> "读取命令列表";
			case "/api/v1/commands/execute" -> "执行服务器命令";
			case "/api/v1/mcdr/server/action" -> "控制 Minecraft/MCDR 服务";
			case "/api/v1/mcdr/action" -> "执行 MCDR 操作";
			case "/api/v1/mcdr/rcon" -> "发送 RCON 命令";
			case "/api/v1/mcdr/status" -> "读取 MCDR 状态";
			case "/api/v1/mcdr/diagnostics" -> "读取 MCDR 诊断信息";
			case "/api/v1/mcdr/config" -> "保存 MCDR 配置";
			case "/api/v1/mcdr/preferences/action" -> "修改 MCDR 偏好设置";
			case "/api/v1/players/client-metadata" -> "读取玩家客户端信息";
			case "/api/v1/players/verify" -> "验证玩家身份";
			default -> "该操作";
		};
	}

	private void route(HttpExchange exchange, String path, Map<String, String> query) throws Exception {
		String method = exchange.getRequestMethod();
		if (isLocalOwnerOnlyAuthPath(path) && !requireLocalOwner(exchange)) {
			return;
		}
		switch (path) {
			case "/api/v1/status" -> get(exchange, method, () -> service.status());
			case "/api/v1/search" -> {
				if (!requireGet(exchange, method)) {
					return;
				}
				String q = query.getOrDefault("q", "");
				String scope = query.getOrDefault("scope", "");
				int limit = Math.max(1, Math.min(200, parseInt(query.getOrDefault("limit", "80"), 80)));
				sendJson(exchange, 200, service.globalSearch(q, scope, limit));
			}
			case "/api/v1/localization" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				String locale = LocalizationManager.normalizeLocale(
						stringValue(readBody(exchange).get("locale"))
				);
				if (locale.isBlank()) {
					sendJson(exchange, 400, Map.of(
							"error", "invalid_locale",
							"message", "界面语言代码格式无效，例如 zh_cn 或 en_us"
					));
					return;
				}
				service.config().update(Map.of("uiLocale", locale));
				sendJson(exchange, 200, Map.of(
						"updated", true,
						"locale", locale,
						"bundle", service.localization().bundle(locale)
				));
			}
			case "/api/v1/localization/install" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				Map<String, Object> result = service.localization().install(
						stringValue(body.get("fileName")),
						stringValue(body.get("content"))
				);
				sendJson(exchange, 200, result);
			}
			case "/api/v1/localization/reload" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				sendJson(exchange, 200, Map.of(
						"reloaded", true,
						"bundle", service.localization().bundle()
				));
			}
			case "/api/v1/system/info" -> get(exchange, method, () -> systemInfo(exchange));
			case "/api/v1/events/ticket" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				sendJson(exchange, 200, Map.of(
						"ticket", events.issueTicket(),
						"expiresInSeconds", 30
				));
			}
			case "/api/v1/manager/shutdown" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				if (!"shutdown".equals(String.valueOf(body.getOrDefault("confirm", "")))) {
					sendJson(exchange, 400, Map.of(
							"error", "confirmation_required",
							"message", "关闭管理服务需要明确确认"
					));
					return;
				}
				Map<String, Object> result = service.shutdownManager();
				sendJson(exchange, result.containsKey("error") ? 409 : 202, result);
			}
			case "/api/v1/manager/info" -> {
				if (!requireGet(exchange, method)) {
					return;
				}
				Map<String, Object> info = new LinkedHashMap<>();
				info.put("ok", true);
				info.put("version", ManagerMain.VERSION);
				info.put("controlCenter", false);
				info.put("instanceId", service.config().instanceId());
				info.put("instanceName", service.config().instanceName());
				info.put("managerInstanceId", ManagerMain.PROCESS_INSTANCE_ID);
				info.put("pid", ProcessHandle.current().pid());
				sendJson(exchange, 200, info);
			}
			case "/api/v1/manager/restart" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				sendJson(exchange, 409, Map.of(
						"error", "control_center_required",
						"message", "单实例模式请通过“更新与维护”重启更新，或关闭后重新运行启动脚本"
				));
			}
			case "/api/v1/update" -> get(exchange, method, () -> service.updateStatus());
			case "/api/v1/update/check" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				sendJson(exchange, 200, service.checkUpdate());
			}
			case "/api/v1/update/download" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> result = service.downloadUpdate();
				sendJson(exchange, result.containsKey("error") ? 409 : 200, result);
			}
			case "/api/v1/update/apply" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> result = service.applyUpdate();
				sendJson(exchange, result.containsKey("error") ? 409 : 200, result);
			}
			case "/api/v1/messages" -> get(
					exchange,
					method,
					() -> service.messages().list(messageLimit(query))
			);
			case "/api/v1/messages/detail" -> {
				if (!requireGet(exchange, method)) {
					return;
				}
				Map<String, Object> detail = service.messages().detail(query.get("id"));
				if (detail == null) {
					sendJson(exchange, 404, Map.of("error", "message_not_found"));
					return;
				}
				sendJson(exchange, 200, detail);
			}
			case "/api/v1/messages/read" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				String id = stringValue(readBody(exchange).get("id"));
				Map<String, Object> detail = service.messages().markRead(id);
				if (detail == null) {
					sendJson(exchange, 404, Map.of("error", "message_not_found"));
					return;
				}
				Map<String, Object> output = new LinkedHashMap<>();
				output.put("read", true);
				output.put("message", detail);
				output.put("unreadCount", service.messages().unreadCount());
				sendJson(exchange, 200, output);
			}
			case "/api/v1/messages/read-all" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				int changed = service.messages().markAllRead();
				Map<String, Object> output = new LinkedHashMap<>();
				output.put("updated", changed);
				output.put("unreadCount", service.messages().unreadCount());
				sendJson(exchange, 200, output);
			}
			case "/api/v1/messages/delete" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				String id = stringValue(readBody(exchange).get("id"));
				boolean deleted = service.messages().delete(id);
				if (!deleted) {
					sendJson(exchange, 404, Map.of("error", "message_not_found"));
					return;
				}
				Map<String, Object> output = new LinkedHashMap<>();
				output.put("deleted", true);
				output.put("unreadCount", service.messages().unreadCount());
				sendJson(exchange, 200, output);
			}
			case "/api/v1/auth/credentials" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				String username = String.valueOf(body.getOrDefault("username", "")).trim();
				String password = String.valueOf(body.getOrDefault("password", ""));
				if (!username.matches("[A-Za-z0-9_.-]{1,64}")) {
					throw new IllegalArgumentException("username must match [A-Za-z0-9_.-]{1,64}");
				}
				if (password.length() < 10) {
					throw new IllegalArgumentException("password must contain at least 10 characters");
				}
				ManagerUsers.UserSummary user;
				if (service.users().find(username) != null) {
					user = service.users().setPassword(username, password);
					auth.invalidateUser(user.username());
				} else if (service.users().list().isEmpty()) {
					user = service.users().create(username, username, password);
				} else {
					sendJson(exchange, 404, Map.of(
							"error", "user_not_found",
							"message", "用户不存在，请使用用户管理创建账号"
					));
					return;
				}
				service.publishMessage(
						"security",
						"info",
						"管理访问密码已设置",
						actorLabel(exchange) + " 更新了账号 " + user.username() + " 的密码",
						"密码使用 PBKDF2-HMAC-SHA256 加盐保存，密码变更会使该账号已有会话立即失效。",
						List.of(
								Map.of("label", "目标账号", "value", user.username()),
								Map.of("label", "操作者", "value", actorLabel(exchange))
						),
						null
				);
				sendJson(exchange, 200, Map.of(
						"updated", true,
						"username", user.username(),
						"user", userMap(user)
				));
			}
			case "/api/v1/auth/users" -> {
				get(exchange, method, this::authUsersPayload);
			}
			case "/api/v1/auth/public-keys/preview" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				List<Map<String, Object>> keys = new ArrayList<>();
				for (ManagerUsers.PublicKeyPreview preview
						: service.users().previewPublicKeys(stringValue(body.get("keyText")))) {
					Map<String, Object> item = new LinkedHashMap<>();
					item.put("algorithm", preview.algorithm());
					item.put("fingerprint", preview.fingerprint());
					item.put("comment", preview.comment());
					item.put("owner", preview.owner());
					keys.add(item);
				}
				sendJson(exchange, 200, Map.of("keys", keys));
			}
			case "/api/v1/auth/settings" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				handleAuthSettings(exchange);
			}
			case "/api/v1/auth/users/action" -> {
				handleAuthUserAction(exchange, method);
			}
			case "/api/v1/auth/authorized-keys" -> {
				get(exchange, method, () -> {
					Map<String, Object> output = new LinkedHashMap<>();
					output.put("path", service.users().authorizedKeysPath().toString());
					output.put("content", service.users().authorizedKeysContent());
					return output;
				});
			}
			case "/api/v1/config" -> {
				if (method.equals("GET")) {
					sendJson(exchange, 200, service.config().json());
				} else if (method.equals("POST")) {
					Map<String, String> changes = strings(readBody(exchange));
					Map<String, Object> validation = validateConfigChanges(changes);
					if (!Boolean.TRUE.equals(validation.get("valid"))) {
						@SuppressWarnings("unchecked")
						List<String> errors = (List<String>) validation.get("errors");
						Map<String, Object> response = new LinkedHashMap<>();
						response.put("error", "validation_failed");
						response.put("message", errors.isEmpty() ? "配置校验失败" : errors.get(0));
						response.put("errors", errors);
						sendJson(exchange, 400, response);
						return;
					}
					@SuppressWarnings("unchecked")
					List<Map<String, Object>> changedConfigs =
							(List<Map<String, Object>>) validation.get("changes");
					int proposedMemoryMb = service.config().memoryMb();
					boolean memoryChanged = false;
					for (Map<String, Object> change : changedConfigs) {
						if ("memoryMb".equals(String.valueOf(change.get("field")))) {
							proposedMemoryMb = jsonInteger(change.get("after"), "Java 内存上限");
							memoryChanged = true;
						}
					}
					if (memoryChanged) {
						try {
							service.runtime().updateMinecraftMemoryLimit(proposedMemoryMb);
						} catch (Exception e) {
							sendJson(exchange, 500, Map.of(
									"error", "minecraft_startup_update_failed",
									"message", "无法更新 Minecraft 启动内存参数：" + rootMessage(e)
							));
							return;
						}
					}
					boolean wasRemoteLoginEnabled = service.config().remoteLoginEnabled();
					service.config().update(changes);
					if (wasRemoteLoginEnabled && !service.config().remoteLoginEnabled()) {
						auth.invalidateAll();
					}
					String actor = actorLabel(exchange);
					service.publishMessage(
							"config",
							"info",
							"Manager 设置已更新",
							actor + " 保存了 " + changedConfigs.size() + " 项设置变更",
							"设置已写入当前实例的 manager.properties。重要变更会按页面提示在重启 Manager 或重启 MCDR/Minecraft 后完全生效。",
							configChangeDetails(changedConfigs, validation, actor),
							null
					);
					sendJson(exchange, 200, Map.of("updated", true, "config", service.config().json()));
				} else {
					methodNotAllowed(exchange);
				}
			}
			case "/api/v1/config/validate" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, String> changes = strings(readBody(exchange));
				sendJson(exchange, 200, validateConfigChanges(changes));
			}
			case "/api/v1/setup/eula" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				service.config().acceptEula();
				service.publishMessage(
						"config",
						"info",
						"已记录 Minecraft EULA 接受状态",
						actorLabel(exchange) + " 确认接受 Minecraft EULA",
						"EULA 状态已写入当前实例的配置，Minecraft 服务端可以在确认同意后启动。",
						List.of(Map.of(
								"label", "EULA 文件",
								"value", service.config().serverDirectory().resolve("eula.txt").toString()
						)),
						null
				);
				sendJson(exchange, 200, Map.of("accepted", true));
			}
			case "/api/v1/server/start" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				if (service.config().attachedBootstrap()) {
					sendJson(exchange, 409, Map.of(
							"error", "attached_bootstrap",
							"message", "首次接入保护模式下不会启动第二个 Minecraft，请先停止当前服务端再切换到托管启动"
					));
					return;
				}
				service.process().start();
				sendJson(exchange, 202, Map.of("accepted", true));
			}
			case "/api/v1/server/stop" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				if (service.config().attachedBootstrap()) {
					sendJson(exchange, 409, Map.of(
							"error", "attached_bootstrap",
							"message", "首次接入保护模式不会从后台停止外部 Minecraft，请先在服务端控制台停止 Minecraft"
					));
					return;
				}
				service.process().stop();
				sendJson(exchange, 202, Map.of("accepted", true));
			}
			case "/api/v1/server/restart" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				if (service.config().attachedBootstrap()) {
					sendJson(exchange, 409, Map.of(
							"error", "attached_bootstrap",
							"message", "首次接入保护模式下请使用原启动方式重启 Minecraft"
					));
					return;
				}
				service.process().restart();
				sendJson(exchange, 202, Map.of("accepted", true));
			}
			case "/api/v1/services/action" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				String action = String.valueOf(
						readBody(exchange).getOrDefault("action", "")
				).trim();
				boolean mcdrOnline = service.process().state() == ProcessSupervisor.State.RUNNING;
				boolean minecraftActive = service.isMinecraftActive();
				if (service.config().attachedBootstrap()) {
					sendJson(exchange, 409, Map.of(
							"error", "attached_bootstrap",
							"message",
							"当前是首次接入保护模式，不能通过网页启动第二个 Minecraft。"
									+ "请先停止当前 Minecraft，再关闭管理服务并运行 PrimeBackup 启动脚本切换到 MCDR 托管模式"
					));
					return;
				}
				switch (action) {
					case "start_all", "start_mcdr" -> service.process().start();
					case "stop_all", "stop_mcdr" -> service.process().stopAll();
					case "restart_all" -> service.process().restartAll();
					case "toggle_all" -> {
						if (mcdrOnline && minecraftActive) {
							service.process().stopAll();
						} else {
							service.process().start();
						}
					}
					case "toggle_minecraft" -> {
						if (minecraftActive) {
							service.process().stop();
						} else if (mcdrOnline) {
							service.process().start();
						} else {
							ErrorCatalog.Problem problem = ErrorCatalog.problem(
									ErrorCatalog.E_MCDR_OFFLINE,
									Map.of()
							);
							sendJson(exchange, 409, ErrorCatalog.payload(problem, "mcdr_offline"));
							return;
						}
					}
					case "restart_minecraft" -> {
						if (!mcdrOnline) {
							ErrorCatalog.Problem problem = ErrorCatalog.problem(
									ErrorCatalog.E_MCDR_OFFLINE,
									Map.of()
							);
							sendJson(exchange, 409, ErrorCatalog.payload(problem, "mcdr_offline"));
							return;
						}
						service.process().restart();
					}
					default -> throw ErrorCatalog.serviceActionInvalid(action);
				}
				String actionLabel = switch (action) {
					case "start_all" -> "启动全部服务";
					case "start_mcdr" -> "启动 MCDR";
					case "stop_all" -> "停止全部服务";
					case "stop_mcdr" -> "停止 MCDR 与 Minecraft";
					case "restart_all" -> "一键重启全部服务";
					case "toggle_all" -> mcdrOnline && minecraftActive ? "停止全部服务" : "启动全部服务";
					case "toggle_minecraft" -> minecraftActive ? "仅停止 Minecraft" : "仅启动 Minecraft";
					case "restart_minecraft" -> "仅重启 Minecraft";
					default -> action;
				};
				service.publishMessage(
						"server",
						action.equals("stop_all") || action.equals("stop_mcdr") ? "warning" : "info",
						"服务控制请求：" + actionLabel,
						actorLabel(exchange) + " 提交了服务控制请求",
						"服务生命周期操作会由隔离管理进程执行；完成或失败结果会继续写入消息中心。",
						List.of(
								Map.of("label", "操作", "value", actionLabel),
								Map.of("label", "操作者", "value", actorLabel(exchange)),
								Map.of("label", "运行模式", "value", service.config().mode().name())
						),
						null
				);
				Map<String, Object> output = new LinkedHashMap<>();
				output.put("accepted", true);
				output.put("action", action);
				sendJson(exchange, 202, output);
			}
			case "/api/v1/server/command" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				String command = String.valueOf(readBody(exchange).getOrDefault("command", ""));
				if (command.isBlank()) {
					throw new IllegalArgumentException("command is required");
				}
				service.process().command(command);
				sendJson(exchange, 200, Map.of("sent", true));
			}
			case "/api/v1/logs" -> get(exchange, method, () -> {
				String source = query.getOrDefault("source", "all");
				return service.process().logsPayload(source);
			});
			case "/api/v1/runtime" -> get(exchange, method, () -> service.runtime().status());
			case "/api/v1/minecraft/config" -> {
				if (method.equals("GET")) {
					sendJson(exchange, 200, service.runtime().minecraftConfigSnapshot());
				} else if (method.equals("POST")) {
					Map<String, Object> body = readBody(exchange);
					Map<String, Object> result = service.runtime().updateMinecraftConfig(body);
					@SuppressWarnings("unchecked")
					List<String> updated = (List<String>) result.get("updated");
					service.publishMessage(
							"config",
							"warning",
							"Minecraft 服务端配置已更新",
							actorLabel(exchange) + " 更新了 " + updated.size() + " 项 server.properties 配置",
							"修改已保存到当前实例的 server.properties 并自动备份原文件。部分配置需要重启 Minecraft 后生效。",
							List.of(
									Map.of("label", "配置文件", "value",
											String.valueOf(result.get("propertiesPath"))),
									Map.of("label", "更新项", "value", String.join(", ", updated)),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					sendJson(exchange, 200, result);
				} else {
					methodNotAllowed(exchange);
				}
			}
			case "/api/v1/minecraft/startup" -> {
				if (method.equals("GET")) {
					sendJson(exchange, 200, service.runtime().minecraftStartupSnapshot());
				} else if (method.equals("POST")) {
					Map<String, Object> body = readBody(exchange);
					Map<String, Object> result = service.runtime().updateMinecraftStartup(body);
					service.publishMessage(
							"config",
							"warning",
							"Minecraft 启动参数已更新",
							actorLabel(exchange) + " 更新了 MCDR start_command 的附加参数",
							"MCDR 配置文件已自动备份并更新。请重启 MCDR 与 Minecraft 后使用新的启动参数。",
							List.of(
									Map.of("label", "MCDR 配置", "value",
											String.valueOf(result.get("configPath"))),
									Map.of("label", "附加 JVM 参数", "value",
											String.valueOf(result.get("extraJvmArgs"))),
									Map.of("label", "附加服务端参数", "value",
											String.valueOf(result.get("extraServerArgs"))),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					sendJson(exchange, 200, result);
				} else {
					methodNotAllowed(exchange);
				}
			}
			case "/api/v1/ports" -> get(exchange, method, () -> service.runtime().portStatus(
					port(),
					service.bridge().healthy(),
					service.isMinecraftActive()
			));
			case "/api/v1/ports/minecraft" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				if (service.isMinecraftActive()) {
					sendJson(exchange, 409, Map.of(
							"error", "minecraft_online",
							"message", "请先停止 Minecraft，再修改服务端端口"
					));
					return;
				}
				Map<String, Object> body = readBody(exchange);
				int port = jsonInteger(body.get("port"), "port");
				try {
					Object previousPortValue = service.runtime().portStatus(
							port(),
							service.bridge().healthy(),
							service.isMinecraftActive()
					).get("minecraftPort");
					int previousPort = previousPortValue instanceof Number number
							? number.intValue()
							: 0;
					int updatedPort = service.runtime().setMinecraftServerPort(port);
					service.publishMessage(
							"port",
							"info",
							"Minecraft 服务端端口已更新",
							"端口从 " + previousPort + " 修改为 " + updatedPort,
							"修改前已自动备份 server.properties。新端口会在 Minecraft 下次启动时生效；已配置的 Manager 与 Bridge 端口不会被自动改写。",
							List.of(
									Map.of("label", "原端口", "value", Integer.toString(previousPort)),
									Map.of("label", "新端口", "value", Integer.toString(updatedPort)),
									Map.of("label", "配置文件", "value",
											service.config().serverDirectory().resolve("server.properties").toString()),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					sendJson(exchange, 200, Map.of(
							"updated", true,
							"minecraftPort", updatedPort,
							"restartRequired", true,
							"path", service.config().serverDirectory().resolve("server.properties").toString()
					));
				} catch (IllegalArgumentException e) {
					sendJson(exchange, 400, Map.of("error", "invalid_port", "message", e.getMessage()));
				} catch (IllegalStateException e) {
					sendJson(exchange, 409, Map.of("error", "port_in_use", "message", e.getMessage()));
				}
			}
			case "/api/v1/runtime/install" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				String runtimePackPath = String.valueOf(body.getOrDefault("path", ""));
				RuntimeBackend backend = RuntimeBackend.parse(String.valueOf(body.getOrDefault("backend", "")));
				if (runtimePackPath.isBlank()) {
					throw new IllegalArgumentException("path is required");
				}
				service.runtime().installRuntimePack(Path.of(runtimePackPath), backend);
				service.config().update(Map.of("runtimeBackend", backend.name()));
				service.publishMessage(
						"config",
						"info",
						"Python 运行时已安装",
						"已切换到 " + backend.name(),
						"运行时包已解压到当前实例工作区，并写入 Manager 配置。请重启 Manager 后确认新后端正常加载。",
						List.of(
								Map.of("label", "运行时后端", "value", backend.name()),
								Map.of("label", "操作者", "value", actorLabel(exchange))
						),
						null
				);
				sendJson(exchange, 200, Map.of("installed", true, "backend", backend.name()));
			}
			case "/api/v1/backups" -> proxyGet(exchange, method, "/api/v1/backups");
			case "/api/v1/backups/create" -> proxyPost(exchange, method, "/api/v1/backups/create");
			case "/api/v1/backups/restore" -> proxyPost(exchange, method, "/api/v1/backups/restore");
			case "/api/v1/backups/delete" -> proxyPost(exchange, method, "/api/v1/backups/delete");
			case "/api/v1/pb/command" -> proxyPost(exchange, method, "/api/v1/pb/command");
			case "/api/v1/pb/scheduled" -> backupScheduleRoute(exchange, method);
			case "/api/v1/database/overview" -> proxyGet(exchange, method, "/api/v1/database/overview");
			case "/api/v1/database/validate/status" -> proxyGet(exchange, method, "/api/v1/database/validate/status");
			case "/api/v1/database/validate" -> proxyPostDirect(exchange, method, "/api/v1/database/validate");
			case "/api/v1/plugins" -> proxyGet(exchange, method, "/api/v1/plugins");
			case "/api/v1/plugins/availability" -> {
				if (!requireGet(exchange, method)) {
					return;
				}
				sendJson(exchange, 200, PluginAvailability.scan(service.config().workspaceDirectory()));
			}
			case "/api/v1/plugins/reload" -> proxyPostDirect(exchange, method, "/api/v1/plugins/reload");
			case "/api/v1/players" -> playersSnapshotWithFallback(exchange, method);
			case "/api/v1/players/client-metadata" ->
					proxyPostDirect(exchange, method, "/api/v1/players/client-metadata");
			case "/api/v1/players/verify" ->
					proxyPostDirect(exchange, method, "/api/v1/players/verify");
			case "/api/v1/players/online-mode" ->
					playerWriteWithReadOnlyGuard(exchange, method, "/api/v1/players/online-mode");
			case "/api/v1/players/action" ->
					playerWriteWithReadOnlyGuard(exchange, method, "/api/v1/players/action");
			case "/api/v1/players/local-admin" ->
					playerWriteWithReadOnlyGuard(exchange, method, "/api/v1/players/local-admin");
			case "/api/v1/whitelist/toggle" ->
					playerWriteWithReadOnlyGuard(exchange, method, "/api/v1/whitelist/toggle");
			case "/api/v1/mcdr/permissions" -> permissionsSnapshotWithFallback(exchange, method);
			case "/api/v1/mcdr/permissions/action" -> permissionActionWithFallback(exchange, method);
			case "/api/v1/mcdr/config" -> {
				if (method.equals("GET")) {
					proxyGet(exchange, method, "/api/v1/mcdr/config");
				} else if (method.equals("POST")) {
					proxyPostDirect(exchange, method, "/api/v1/mcdr/config");
				} else {
					methodNotAllowed(exchange);
				}
			}
			case "/api/v1/mcdr/plugins" -> proxyGet(exchange, method, "/api/v1/mcdr/plugins");
			case "/api/v1/mcdr/plugins/freeze" ->
					proxyGet(exchange, method, "/api/v1/mcdr/plugins/freeze");
			case "/api/v1/mcdr/plugins/action" ->
					proxyPostDirect(exchange, method, "/api/v1/mcdr/plugins/action");
			case "/api/v1/mcdr/plugins/catalogue" ->
					proxyGet(exchange, method, "/api/v1/mcdr/plugins/catalogue");
			case "/api/v1/mcdr/plugins/catalogue/detail" ->
					proxyGet(exchange, method, "/api/v1/mcdr/plugins/catalogue/detail");
			case "/api/v1/mcdr/plugins/catalogue/install" ->
					proxyPostDirect(exchange, method, "/api/v1/mcdr/plugins/catalogue/install");
			case "/api/v1/mods" -> proxyGet(exchange, method, "/api/v1/mods");
			case "/api/v1/mods/toggle" -> proxyPostDirect(exchange, method, "/api/v1/mods/toggle");
			case "/api/v1/commands/catalog" -> proxyGet(exchange, method, "/api/v1/commands/catalog");
			case "/api/v1/commands/execute" ->
					proxyPostDirect(exchange, method, "/api/v1/commands/execute");
			case "/api/v1/mcdr/status" -> proxyGet(exchange, method, "/api/v1/mcdr/status");
			case "/api/v1/mcdr/diagnostics" ->
					proxyGet(exchange, method, "/api/v1/mcdr/diagnostics");
			case "/api/v1/mcdr/server/action" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				PythonBridgeClient.Response response;
				try {
					response = normalizeBridgeResponse(
							"/api/v1/mcdr/server/action",
							service.bridge().post("/api/v1/mcdr/server/action", body)
					);
				} catch (IOException e) {
					sendMcdrNotRunning(exchange, "控制 Minecraft/MCDR 服务");
					return;
				}
				String action = stringValue(body.get("action"));
				if (response.status() < 400 && (action.equals("kill") || action.equals("shutdown"))) {
					boolean kill = action.equals("kill");
					service.publishMessage(
							"server",
							"warning",
							kill ? "已请求强制结束 Minecraft" : "已请求关闭 Minecraft 与 MCDR",
							kill ? "强制执行可能丢失未保存的游戏数据" : "将先停止 Minecraft，再退出 MCDR",
							kill
									? "管理员从 MCDR 控制入口请求强制结束 Minecraft。管理后台会继续运行，请确认世界数据完整性。"
									: "管理员从 MCDR 控制入口请求依次关闭 Minecraft 与 MCDR。管理后台独立运行，不会随游戏服务端退出。",
							List.of(
									Map.of("label", "操作", "value", kill ? "强制结束 Minecraft" : "关闭 Minecraft 与 MCDR"),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
				}
				sendRawJson(exchange, response.status(), response.body());
			}
			case "/api/v1/mcdr/action" ->
					proxyPostDirect(exchange, method, "/api/v1/mcdr/action");
			case "/api/v1/mcdr/rcon" ->
					proxyPostDirect(exchange, method, "/api/v1/mcdr/rcon");
			case "/api/v1/mcdr/preferences" ->
					proxyGet(exchange, method, "/api/v1/mcdr/preferences");
			case "/api/v1/mcdr/preferences/action" ->
					proxyPostDirect(exchange, method, "/api/v1/mcdr/preferences/action");
			case "/api/v1/audit/events" -> {
				if (!requireGet(exchange, method)) {
					return;
				}
				int limit = messageLimit(query(exchange));
				Path database = service.config().serverDirectory()
						.resolve("config").resolve("primebackup").resolve("command-audit.sqlite3");
				AuditDatabase.Result result = AuditDatabase.read(database, limit);
				Map<String, Object> payload = new LinkedHashMap<>();
				payload.put("events", result.events());
				payload.put("total", result.total());
				payload.put("retention", result.retention());
				payload.put("available", result.available());
				payload.put("error", result.error());
				sendJson(exchange, 200, payload);
			}
			case "/api/v1/attached/heartbeat" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				Path world = body.get("world") == null ? null : Path.of(String.valueOf(body.get("world")));
				sendJson(exchange, 200, service.heartbeat(world));
			}
			case "/api/v1/attached/offline" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				service.markOffline();
				sendJson(exchange, 200, Map.of("offline", true));
			}
			case "/api/v1/control/next" -> {
				if (!requireGet(exchange, method)) {
					return;
				}
				Path world = query.containsKey("world") ? Path.of(query.get("world")) : null;
				sendJson(exchange, 200, service.nextAttachedJob(world));
			}
			case "/api/v1/control/backup-start" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				sendJson(exchange, 202, service.startAttachedBackup(
						String.valueOf(body.getOrDefault("job", "")),
						String.valueOf(body.getOrDefault("reason", "Fabric online backup"))
				));
			}
			case "/api/v1/control/ack" -> {
				if (!requirePost(exchange, method)) {
					return;
				}
				Map<String, Object> body = readBody(exchange);
				sendJson(exchange, 200, service.acknowledgeAttached(String.valueOf(body.getOrDefault("job", ""))));
			}
			default -> sendJson(exchange, 404, Map.of("error", "not_found"));
		}
	}

	private Map<String, Object> authStatus(HttpExchange exchange) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("local", auth.isLocal(exchange));
		output.put("authenticated", auth.isAuthenticated(exchange));
		output.put("remoteLoginEnabled", service.config().remoteLoginEnabled());
		output.put("configured", service.users().hasEnabledUsers());
		ManagerAuth.SessionInfo session = auth.sessionInfo(exchange);
		if (session != null) {
			output.put("username", session.username());
			Map<String, Object> user = new LinkedHashMap<>();
			user.put("username", session.username());
			user.put("displayName", session.displayName());
			user.put("role", session.role());
			user.put("local", session.local());
			if (session.expiresAt() > 0) {
				user.put("expiresAt", session.expiresAt() * 1000);
			}
			output.put("user", user);
		}
		return output;
	}

	private Map<String, Object> systemInfo(HttpExchange exchange) {
		Map<String, Object> output = new LinkedHashMap<>();
		String hostname;
		try {
			hostname = java.net.InetAddress.getLocalHost().getHostName();
		} catch (Exception e) {
			hostname = "unknown";
		}
		output.put("hostname", hostname);
		output.put("osName", System.getProperty("os.name", "unknown"));
		output.put("osVersion", System.getProperty("os.version", ""));
		output.put("osArch", System.getProperty("os.arch", ""));
		output.put("javaVersion", System.getProperty("java.version", ""));
		output.put("javaVendor", System.getProperty("java.vendor", ""));
		output.put("processors", Runtime.getRuntime().availableProcessors());
		output.put("maxMemoryMb", Runtime.getRuntime().maxMemory() / (1024L * 1024L));
		output.put("version", ManagerMain.VERSION);
		output.put("host", service.config().host());
		output.put("port", port());
		output.put("publicUrl", service.config().publicUrl());
		output.put("mode", service.config().mode().name());
		output.put("effectiveMode", service.config().attachedBootstrap()
				? "ATTACHED_BOOTSTRAP"
				: service.config().mode().name());
		output.put("attachedBootstrap", service.config().attachedBootstrap());
		output.put("localAccess", auth.isLocal(exchange));
		output.put("remoteAddress", exchange.getRemoteAddress() != null
				&& exchange.getRemoteAddress().getAddress() != null
				? exchange.getRemoteAddress().getAddress().getHostAddress()
				: "unknown");
		output.put("serverDirectory", service.config().serverDirectory().toString());
		output.put("workspaceDirectory", service.config().workspaceDirectory().toString());
		return output;
	}

	private Map<String, Object> authUsersPayload() {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("remoteLoginEnabled", service.config().remoteLoginEnabled());
		output.put("authorizedKeysPath", service.users().authorizedKeysPath().toString());
		List<Map<String, Object>> users = new ArrayList<>();
		for (ManagerUsers.UserSummary user : service.users().list()) {
			users.add(userMap(user));
		}
		output.put("users", users);
		return output;
	}

	private Map<String, Object> userMap(ManagerUsers.UserSummary user) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("id", user.id());
		output.put("username", user.username());
		output.put("displayName", user.displayName());
		output.put("role", user.role());
		output.put("enabled", user.enabled());
		output.put("createdAt", user.createdAt());
		output.put("lastLoginAt", user.lastLoginAt());
		output.put("activeSessions", auth.sessionCount(user.username()));
		output.put("publicKeys", user.publicKeys());
		return output;
	}

	private void handleAuthSettings(HttpExchange exchange) throws IOException {
		Map<String, Object> body = readBody(exchange);
		if (!body.containsKey("remoteLoginEnabled")) {
			throw new IllegalArgumentException("remoteLoginEnabled is required");
		}
		boolean enabled = booleanValue(body.get("remoteLoginEnabled"));
		if (enabled && !service.users().hasEnabledUsers()) {
			sendJson(exchange, 409, Map.of(
					"error", "no_enabled_user",
					"message", "开启外部登录前至少需要一个启用的用户"
			));
			return;
		}
		boolean wasEnabled = service.config().remoteLoginEnabled();
		service.config().update(Map.of(
				"remoteLoginEnabled", Boolean.toString(enabled)
		));
		if (wasEnabled && !enabled) {
			auth.invalidateAll();
		}
		service.publishMessage(
				"security",
				enabled ? "warning" : "info",
				enabled ? "外部用户登录已开放" : "外部用户登录已关闭",
				actorLabel(exchange) + (enabled ? " 开放了外部用户登录" : " 关闭了外部用户登录"),
				enabled
						? "非本机连接现在可以使用已启用账号的密码登录管理后台。请确认监听地址、防火墙、账号权限和密码强度。"
						: "外部用户登录已关闭，现有远程登录会话已全部失效。本机访问与 SSH 隧道仍可免登录进入。",
				List.of(
						Map.of("label", "外部登录", "value", enabled ? "开放" : "关闭"),
						Map.of("label", "操作者", "value", actorLabel(exchange)),
						Map.of("label", "管理配置", "value", service.config().path().toString())
				),
				null
		);
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("updated", true);
		output.put("remoteLoginEnabled", enabled);
		sendJson(exchange, 200, output);
	}

	private void handleAuthUserAction(HttpExchange exchange, String method) throws Exception {
		if (!requirePost(exchange, method)) {
			return;
		}
		Map<String, Object> body = readBody(exchange);
		String action = String.valueOf(body.getOrDefault("action", "")).trim();
		String username = String.valueOf(body.getOrDefault("username", "")).trim();
		try {
			switch (action) {
				case "create" -> {
					ManagerUsers.UserSummary user = service.users().create(
							username,
							stringValue(body.get("displayName")),
							stringValue(body.get("password"))
					);
					service.publishMessage(
							"security",
							"info",
							"已创建管理用户",
							actorLabel(exchange) + " 创建了用户 " + user.username(),
							"新用户默认启用；外部登录总开关未开启时，远程客户端仍无法进入登录页。",
							List.of(
									Map.of("label", "目标用户", "value", user.username()),
									Map.of("label", "显示名称", "value", user.displayName()),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					sendJson(exchange, 200, userResponse(user));
				}
				case "update" -> {
					String displayName = body.containsKey("displayName")
							? stringValue(body.get("displayName"))
							: null;
					Boolean enabled = body.containsKey("enabled")
							? booleanValue(body.get("enabled"))
							: null;
					ManagerUsers.UserSummary user = service.users().update(
							username,
							displayName,
							enabled,
							service.config().remoteLoginEnabled()
					);
					if (Boolean.FALSE.equals(enabled)) {
						auth.invalidateUser(user.username());
					}
					String changeSummary = enabled == null
							? "更新显示名称/资料"
							: enabled ? "启用账号" : "禁用账号并撤销会话";
					service.publishMessage(
							"security",
							Boolean.FALSE.equals(enabled) ? "warning" : "info",
							"管理用户已更新",
							actorLabel(exchange) + " 对 " + user.username() + " 执行：" + changeSummary,
							"用户账号状态或显示名称已写入 manager-users.json；禁用账号会立即撤销其登录会话。",
							List.of(
									Map.of("label", "目标用户", "value", user.username()),
									Map.of("label", "变更", "value", changeSummary),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					sendJson(exchange, 200, userResponse(user));
				}
				case "password" -> {
					ManagerUsers.UserSummary user = service.users().setPassword(
							username,
							stringValue(body.get("password"))
					);
					int revoked = auth.invalidateUser(user.username());
					service.publishMessage(
							"security",
							"warning",
							"管理用户密码已重置",
							actorLabel(exchange) + " 重置了 " + user.username() + " 的密码",
							"旧密码已失效，该账号的 " + revoked + " 个登录会话已撤销。",
							List.of(
									Map.of("label", "目标用户", "value", user.username()),
									Map.of("label", "撤销会话", "value", Integer.toString(revoked)),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					Map<String, Object> output = userResponse(user);
					output.put("sessionsRevoked", revoked);
					sendJson(exchange, 200, output);
				}
				case "delete" -> {
					service.users().delete(username, service.config().remoteLoginEnabled());
					int revoked = auth.invalidateUser(username);
					service.publishMessage(
							"security",
							"warning",
							"管理用户已删除",
							actorLabel(exchange) + " 删除了用户 " + username,
							"账号及其已上传的公钥记录已移除，相关登录会话已撤销。",
							List.of(
									Map.of("label", "目标用户", "value", username),
									Map.of("label", "撤销会话", "value", Integer.toString(revoked)),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					Map<String, Object> output = new LinkedHashMap<>();
					output.put("deleted", true);
					output.put("username", username);
					output.put("sessionsRevoked", revoked);
					sendJson(exchange, 200, output);
				}
				case "revoke-sessions" -> {
					int revoked = auth.invalidateUser(username);
					service.publishMessage(
							"security",
							"warning",
							"已撤销用户登录会话",
							actorLabel(exchange) + " 撤销了 " + username + " 的 " + revoked + " 个会话",
							"被撤销的远程会话需要重新登录才能继续访问管理后台。",
							List.of(
									Map.of("label", "目标用户", "value", username),
									Map.of("label", "撤销数量", "value", Integer.toString(revoked)),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					Map<String, Object> output = new LinkedHashMap<>();
					output.put("revoked", revoked);
					output.put("username", username);
					sendJson(exchange, 200, output);
				}
				case "add-key" -> {
					String keyText = body.containsKey("keyText")
							? stringValue(body.get("keyText"))
							: stringValue(body.get("publicKeys"));
					ManagerUsers.UserSummary user = service.users().addPublicKeys(
							username,
							stringValue(body.get("label")),
							keyText
					);
					service.publishMessage(
							"security",
							"info",
							"已上传 SSH 公钥",
							actorLabel(exchange) + " 为 " + user.username() + " 添加了 OpenSSH 公钥",
							"公钥内容已校验并合并写入当前实例的 authorized_keys 文件；私钥始终保留在客户端。",
							List.of(
									Map.of("label", "目标用户", "value", user.username()),
									Map.of("label", "公钥文件", "value",
											service.users().authorizedKeysPath().toString()),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					sendJson(exchange, 200, userResponse(user));
				}
				case "remove-key" -> {
					ManagerUsers.UserSummary user = service.users().removePublicKey(
							username,
							stringValue(body.get("keyId"))
					);
					service.publishMessage(
							"security",
							"warning",
							"已移除 SSH 公钥",
							actorLabel(exchange) + " 移除了 " + user.username() + " 的一个公钥",
							"authorized_keys 合并文件已重新生成，后续使用该公钥的 SSH 隧道将无法认证。",
							List.of(
									Map.of("label", "目标用户", "value", user.username()),
									Map.of("label", "公钥 ID", "value", stringValue(body.get("keyId"))),
									Map.of("label", "操作者", "value", actorLabel(exchange))
							),
							null
					);
					sendJson(exchange, 200, userResponse(user));
				}
				default -> throw new IllegalArgumentException("unknown user action");
			}
		} catch (IllegalArgumentException e) {
			sendJson(exchange, 400, Map.of(
					"error", "invalid_user_action",
					"message", e.getMessage() == null ? "用户操作无效" : e.getMessage()
			));
		} catch (IllegalStateException e) {
			sendJson(exchange, 409, Map.of(
					"error", "user_conflict",
					"message", e.getMessage() == null ? "用户操作冲突" : e.getMessage()
			));
		}
	}

	private Map<String, Object> userResponse(ManagerUsers.UserSummary user) {
		Map<String, Object> output = new LinkedHashMap<>();
		output.put("updated", true);
		output.put("user", userMap(user));
		return output;
	}

	private String actorLabel(HttpExchange exchange) {
		ManagerAuth.SessionInfo session = auth.sessionInfo(exchange);
		if (session != null) {
			return session.username() + (session.local() ? "（本机）" : "（远程）");
		}
		return auth.isLocal(exchange) ? "本机管理员" : "远程管理员";
	}

	private List<Map<String, String>> configChangeDetails(
			List<Map<String, Object>> changes,
			Map<String, Object> validation,
			String actor
	) {
		List<Map<String, String>> details = new ArrayList<>();
		details.add(Map.of("label", "操作者", "value", actor));
		for (Map<String, Object> change : changes) {
			String field = stringValue(change.get("field"));
			String lower = field.toLowerCase(java.util.Locale.ROOT);
			boolean sensitive = lower.contains("password") || lower.contains("token")
					|| lower.contains("secret") || lower.contains("key");
			String before = sensitive ? "已隐藏" : abbreviate(stringValue(change.get("before")), 500);
			String after = sensitive ? "已隐藏" : abbreviate(stringValue(change.get("after")), 500);
			details.add(Map.of(
					"label", field,
					"value", (before.isBlank() ? "（空）" : before)
							+ " -> " + (after.isBlank() ? "（空）" : after)
			));
		}
		List<String> conditions = new ArrayList<>();
		if (Boolean.TRUE.equals(validation.get("requiresRestart"))) {
			conditions.add("需要重启 Manager 后生效");
		}
		if (Boolean.TRUE.equals(validation.get("requiresServiceRestart"))) {
			conditions.add("需要重启 MCDR 与 Minecraft 后生效");
		}
		if (!conditions.isEmpty()) {
			details.add(Map.of("label", "生效条件", "value", String.join("；", conditions)));
		}
		Object warnings = validation.get("warnings");
		if (warnings instanceof List<?> list && !list.isEmpty()) {
			details.add(Map.of(
					"label", "提示",
					"value", String.join("；", list.stream().map(String::valueOf).toList())
			));
		}
		return details;
	}

	private void recordBackupRequestMessage(
			HttpExchange exchange,
			String bridgePath,
			Map<String, Object> body
	) {
		String actor = actorLabel(exchange);
		switch (bridgePath) {
			case "/api/v1/backups/create" -> service.publishMessage(
					"backup",
					"info",
					"已提交备份任务",
					actor + " 请求创建 Prime Backup 快照",
					"Prime Backup 会按当前运行模式协调保存并创建快照。任务队列和结果可通过备份页或游戏内 !!pb 命令查看。",
					List.of(
							Map.of("label", "操作者", "value", actor),
							Map.of("label", "备注", "value",
									stringValue(body.getOrDefault("comment", "UI 手动备份"))),
							Map.of("label", "运行模式", "value", service.config().mode().name())
					),
					null
			);
			case "/api/v1/backups/restore" -> service.publishMessage(
					"backup",
					"warning",
					"已提交备份恢复任务",
					actor + " 请求恢复备份 #" + stringValue(body.get("id")),
					"恢复前会先创建临时快照。托管模式会在停服并完成替换后重新启动服务器；恢复期间请勿手动操作世界文件。",
					List.of(
							Map.of("label", "备份 ID", "value", stringValue(body.get("id"))),
							Map.of("label", "操作者", "value", actor),
							Map.of("label", "运行模式", "value", service.config().mode().name())
					),
					null
			);
			case "/api/v1/backups/delete" -> service.publishMessage(
					"backup",
					"warning",
					"已提交删除备份任务",
					actor + " 请求删除备份 #" + stringValue(body.get("id")),
					"删除任务由 Prime Backup 执行，完成后对应数据库记录与可回收对象会按 PB 维护策略处理。此操作不可撤销。",
					List.of(
							Map.of("label", "备份 ID", "value", stringValue(body.get("id"))),
							Map.of("label", "操作者", "value", actor)
					),
					null
			);
			default -> {
			}
		}
	}

	private static String abbreviate(String value, int max) {
		if (value == null) {
			return "";
		}
		return value.length() <= max ? value : value.substring(0, Math.max(0, max - 1)) + "…";
	}

	private static int messageLimit(Map<String, String> query) {
		String raw = query.get("limit");
		if (raw == null || raw.isBlank()) {
			return 100;
		}
		try {
			return Math.max(1, Math.min(500, Integer.parseInt(raw.trim())));
		} catch (NumberFormatException ignored) {
			return 100;
		}
	}

	private static int parseInt(String value, int fallback) {
		try {
			return Integer.parseInt(String.valueOf(value).trim());
		} catch (Exception ignored) {
			return fallback;
		}
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> validateConfigChanges(Map<String, String> changes) {
		Map<String, Object> validation = service.config().validateChanges(changes);
		List<String> errors = new ArrayList<>((List<String>) validation.get("errors"));
		java.util.Set<String> changedFields = new java.util.HashSet<>();
		for (Map<String, Object> change : (List<Map<String, Object>>) validation.get("changes")) {
			if (Boolean.TRUE.equals(change.get("changed"))) {
				changedFields.add(String.valueOf(change.get("field")));
			}
		}
		boolean processRunning = service.process().state() != ProcessSupervisor.State.STOPPED;
		if (processRunning) {
			for (String field : List.of(
					"mode", "runtimeBackend", "workspaceDirectory", "serverDirectory",
					"serverJar", "memoryMb", "minecraftVersion", "bridgePort"
			)) {
				if (changedFields.contains(field)) {
					errors.add("修改 " + field + " 前请先停止 MCDR 与 Minecraft");
				}
			}
		}
		if (changedFields.contains("remoteLoginEnabled")
				&& Boolean.parseBoolean(changes.get("remoteLoginEnabled"))
				&& !service.users().hasEnabledUsers()) {
			errors.add("开启外部登录前至少需要一个启用的用户");
		}
		validation.put("errors", errors);
		validation.put("valid", errors.isEmpty());
		return validation;
	}

	private static String stringValue(Object value) {
		return value == null ? "" : String.valueOf(value);
	}

	private static int jsonInteger(Object value, String name) {
		if (value instanceof Number number) {
			double numberValue = number.doubleValue();
			if (!Double.isFinite(numberValue)
					|| numberValue != Math.rint(numberValue)
					|| numberValue < Integer.MIN_VALUE
					|| numberValue > Integer.MAX_VALUE) {
				throw new IllegalArgumentException(name + " must be an integer");
			}
			return number.intValue();
		}
		try {
			return Integer.parseInt(String.valueOf(value));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(name + " must be an integer");
		}
	}

	private static boolean booleanValue(Object value) {
		if (value instanceof Boolean bool) {
			return bool;
		}
		return Boolean.parseBoolean(String.valueOf(value));
	}

	private void playersSnapshotWithFallback(HttpExchange exchange, String method) throws IOException {
		if (!requireGet(exchange, method)) return;
		try {
			PythonBridgeClient.Response response = service.bridge().get("/api/v1/players");
			if (response.status() < 400) {
				sendRawJson(exchange, response.status(), response.body());
				return;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception ignored) {
		}
		sendJson(exchange, 200, OfflineAccessStore.players(service.config()));
	}

	private void permissionsSnapshotWithFallback(HttpExchange exchange, String method) throws IOException {
		if (!requireGet(exchange, method)) return;
		try {
			PythonBridgeClient.Response response = service.bridge().get("/api/v1/mcdr/permissions");
			if (response.status() < 400) {
				sendRawJson(exchange, response.status(), response.body());
				return;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception ignored) {
		}
		sendJson(exchange, 200, OfflineAccessStore.permissions(service.config()));
	}

	private void permissionActionWithFallback(HttpExchange exchange, String method) throws IOException {
		if (!requirePost(exchange, method)) return;
		Map<String, Object> body = readBody(exchange);
		String action = String.valueOf(body.getOrDefault("action", "")).trim().toLowerCase(java.util.Locale.ROOT);
		if (action.equals("set") || action.equals("remove")) {
			try {
				body.put("player", OfflineAccessStore.resolvePermissionPlayer(service.config(), body.get("player")));
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of(
						"error", "invalid_player",
						"message", e.getMessage()
				));
				return;
			}
		}
		try {
			PythonBridgeClient.Response response = service.bridge().post(
					"/api/v1/mcdr/permissions/action",
					body
			);
			if (response.status() < 400) {
				sendRawJson(exchange, response.status(), response.body());
				return;
			}
			if (response.status() < 500 && response.status() != 409) {
				sendRawJson(exchange, response.status(), response.body());
				return;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception ignored) {
		}
		sendMcdrNotRunning(exchange, "修改 MCDR 权限");
	}

	private void proxyGet(HttpExchange exchange, String method, String bridgePath) throws Exception {
		if (!requireGet(exchange, method)) {
			return;
		}
		String target = bridgePath;
		String rawQuery = exchange.getRequestURI().getRawQuery();
		if (rawQuery != null && !rawQuery.isBlank()) {
			target += (bridgePath.contains("?") ? "&" : "?") + rawQuery;
		}
		try {
			PythonBridgeClient.Response response = normalizeBridgeResponse(
					bridgePath,
					service.bridge().get(target)
			);
			sendRawJson(exchange, response.status(), response.body());
		} catch (IOException e) {
			sendMcdrNotRunning(exchange, bridgeOperationLabel(bridgePath));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			sendJson(exchange, 503, Map.of("error", "interrupted", "message", "MCDR Bridge 请求被中断"));
		}
	}

	private void proxyPost(HttpExchange exchange, String method, String bridgePath) throws Exception {
		if (!requirePost(exchange, method)) {
			return;
		}
		Map<String, Object> body = readBody(exchange);
		Map<String, Object> response;
		try {
			response = service.proxyBackupAction(bridgePath, body);
		} catch (IOException e) {
			sendMcdrNotRunning(exchange, bridgeOperationLabel(bridgePath));
			return;
		}
		String bridgeError = stringValue(response.get("error"));
		if ("mcdr_required".equals(bridgeError)) {
			sendMcdrNotRunning(exchange, bridgeOperationLabel(bridgePath));
			return;
		}
		if ("server_offline".equals(bridgeError)) {
			sendMinecraftNotRunning(exchange, bridgeOperationLabel(bridgePath));
			return;
		}
		int status = response.containsKey("error") ? 409 : 202;
		if (status == 202) {
			recordBackupRequestMessage(exchange, bridgePath, body);
		}
		sendJson(exchange, status, response);
	}

	private void playerWriteWithReadOnlyGuard(
			HttpExchange exchange,
			String method,
			String bridgePath
	) throws Exception {
		if (!requirePost(exchange, method)) return;
		if (!service.bridge().healthy()) {
			sendMcdrNotRunning(exchange, "修改玩家与访问控制");
			return;
		}
		proxyPostDirect(exchange, method, bridgePath);
	}

	private void proxyPostDirect(HttpExchange exchange, String method, String bridgePath) throws Exception {
		if (!requirePost(exchange, method)) {
			return;
		}
		Map<String, Object> body = readBody(exchange);
		try {
			PythonBridgeClient.Response response = normalizeBridgeResponse(
					bridgePath,
					service.bridge().post(bridgePath, body)
			);
			sendRawJson(exchange, response.status(), response.body());
		} catch (IOException e) {
			sendMcdrNotRunning(exchange, bridgeOperationLabel(bridgePath));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			sendJson(exchange, 503, Map.of("error", "interrupted", "message", "MCDR Bridge 请求被中断"));
		}
	}

	private void backupScheduleRoute(HttpExchange exchange, String method) throws IOException {
		Path configFile = service.runtime().bridgeConfigPath();
		Path pbFiles = service.config().serverDirectory().resolve("pb_files");
		if (!PluginAvailability.primeBackupEnabled(service.config().workspaceDirectory())) {
			sendJson(exchange, 409, Map.of(
					"error", "plugin_unavailable",
					"message", "PrimeBackup 插件未安装或已禁用，无法配置定时备份"
			));
			return;
		}
		if (method.equals("GET")) {
			try {
				Map<String, Object> output = new LinkedHashMap<>(BackupScheduleStore.read(configFile));
				output.put("mcdrOnline", Boolean.TRUE.equals(service.status().get("mcdrOnline")));
				output.put("runtimeAvailable", service.bridge().healthy());
				output.put("reloadRequired", false);
				sendJson(exchange, 200, output);
			} catch (IllegalArgumentException e) {
				sendJson(exchange, 400, Map.of("error", "invalid_backup_schedule", "message", e.getMessage()));
			} catch (IOException e) {
				sendJson(exchange, 500, Map.of("error", "backup_schedule_read_failed", "message", e.getMessage()));
			}
			return;
		}
		if (!method.equals("POST")) {
			methodNotAllowed(exchange);
			return;
		}
		try {
			Map<String, Object> body = readBody(exchange);
			Map<String, Object> output = new LinkedHashMap<>(
					BackupScheduleStore.write(configFile, body, pbFiles)
			);
			boolean bridgeOnline = service.bridge().healthy();
			boolean reloadRequested = false;
			String reloadMessage = "";
			if (bridgeOnline) {
				try {
					PythonBridgeClient.Response response = service.bridge().post(
							"/api/v1/plugins/reload",
							Map.of("id", "prime_backup")
					);
					reloadRequested = response.status() >= 200 && response.status() < 300;
					if (!reloadRequested) {
						reloadMessage = "定时备份配置已保存，但请求重载 PrimeBackup 插件失败";
					}
				} catch (IOException e) {
					reloadMessage = "定时备份配置已保存，但请求重载 PrimeBackup 插件失败";
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			} else {
				reloadMessage = "定时备份配置已保存；MCDR 当前未运行，下次启动时自动生效";
			}
			output.put("saved", true);
			output.put("mcdrOnline", bridgeOnline);
			output.put("runtimeAvailable", bridgeOnline);
			output.put("reloadRequested", reloadRequested);
			output.put("reloadRequired", !reloadRequested);
			output.put("message", reloadRequested
					? "定时备份配置已保存，已请求重载 PrimeBackup 插件"
					: reloadMessage);
			sendJson(exchange, 200, output);
		} catch (IllegalArgumentException e) {
			sendJson(exchange, 400, Map.of("error", "invalid_backup_schedule", "message", e.getMessage()));
		} catch (IOException e) {
			sendJson(exchange, 500, Map.of("error", "backup_schedule_save_failed", "message", e.getMessage()));
		}
	}

	private void get(HttpExchange exchange, String method, JsonSupplier supplier) throws IOException {
		if (!requireGet(exchange, method)) {
			return;
		}
		try {
			sendJson(exchange, 200, supplier.get());
		} catch (Exception e) {
			sendJson(exchange, 500, Map.of("error", "internal_error", "message", rootMessage(e)));
		}
	}

	private boolean requireGet(HttpExchange exchange, String method) throws IOException {
		if (!method.equals("GET")) {
			methodNotAllowed(exchange);
			return false;
		}
		return true;
	}

	private boolean requirePost(HttpExchange exchange, String method) throws IOException {
		if (!method.equals("POST")) {
			methodNotAllowed(exchange);
			return false;
		}
		return true;
	}

	private void methodNotAllowed(HttpExchange exchange) throws IOException {
		sendJson(exchange, 405, Map.of("error", "method_not_allowed"));
	}

	private boolean authorized(HttpExchange exchange) {
		if (!auth.isAuthenticated(exchange)) {
			return false;
		}
		return tokenMatches(exchange.getRequestHeaders().getFirst("X-PrimeBackup-Token"));
	}

	private boolean tokenMatches(String supplied) {
		return supplied != null && MessageDigest.isEqual(
				supplied.getBytes(StandardCharsets.UTF_8),
				service.config().token().getBytes(StandardCharsets.UTF_8)
		);
	}

	private Map<String, Object> readBody(HttpExchange exchange) throws IOException {
		String contentLength = exchange.getRequestHeaders().getFirst("Content-Length");
		if (contentLength != null && !contentLength.isBlank()) {
			try {
				if (Long.parseLong(contentLength) > MAX_REQUEST_BODY_BYTES) {
					throw new RequestBodyTooLargeException();
				}
			} catch (NumberFormatException ignored) {
			}
		}
		try (InputStream input = exchange.getRequestBody()) {
			byte[] bytes = input.readNBytes(MAX_REQUEST_BODY_BYTES + 1);
			if (bytes.length > MAX_REQUEST_BODY_BYTES) {
				throw new RequestBodyTooLargeException();
			}
			String raw = new String(bytes, StandardCharsets.UTF_8);
			if (raw.isBlank()) {
				return new LinkedHashMap<>();
			}
			Map<String, Object> value = GSON.fromJson(raw, MAP_TYPE.getType());
			return value == null ? new LinkedHashMap<>() : value;
		}
	}

	private static final class RequestBodyTooLargeException extends RuntimeException {
	}

	static Map<String, String> strings(Map<String, Object> source) {
		Map<String, String> output = new LinkedHashMap<>();
		source.forEach((key, value) -> {
			String text;
			if (value == null) {
				text = "";
			} else if (value instanceof Number number
					&& Double.isFinite(number.doubleValue())
					&& number.doubleValue() == Math.rint(number.doubleValue())) {
				text = Long.toString(number.longValue());
			} else {
				text = String.valueOf(value);
			}
			output.put(key, text);
		});
		return output;
	}

	private boolean serveUiAsset(
			HttpExchange exchange,
			String requestPath,
			String route,
			String resource,
			String contentType
	) throws IOException {
		if (!requestPath.equals(route)) {
			return false;
		}
		sendUi(exchange, resource, contentType);
		return true;
	}

	private void sendUi(HttpExchange exchange, String resource, String contentType) throws IOException {
		try (InputStream input = ManagerHttpApi.class.getResourceAsStream("/ui/" + resource)) {
			if (input == null) {
				sendJson(exchange, 404, Map.of("error", "missing_ui_resource"));
				return;
			}
			byte[] bytes = input.readAllBytes();
			if (resource.endsWith(".html") || resource.endsWith(".js") || resource.endsWith(".css")) {
				bytes = new String(bytes, StandardCharsets.UTF_8)
						.replace("__PRIME_BACKUP_TOKEN__", service.config().token())
						.replace("__PRIME_BACKUP_VERSION__", ManagerMain.VERSION)
						.replace("__PRIME_BACKUP_REPOSITORY_URL__", ManagerMain.GITHUB_URL)
						.getBytes(StandardCharsets.UTF_8);
			}
			Headers headers = exchange.getResponseHeaders();
			headers.set("Content-Type", contentType);
			headers.set("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
			headers.set("Pragma", "no-cache");
			headers.set("Expires", "0");
			headers.set("X-Content-Type-Options", "nosniff");
			headers.set("X-Frame-Options", "DENY");
			headers.set("Referrer-Policy", "no-referrer");
			headers.set("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
			headers.set("Cross-Origin-Resource-Policy", "same-origin");
			headers.set("Cross-Origin-Opener-Policy", "same-origin");
			headers.set("X-Permitted-Cross-Domain-Policies", "none");
			headers.set("Content-Security-Policy",
					"default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
							+ "connect-src 'self' ws: wss:; object-src 'none'; base-uri 'self'; "
							+ "form-action 'self'; frame-ancestors 'none'");
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream output = exchange.getResponseBody()) {
				output.write(bytes);
			}
		}
	}

	private void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
		sendRawJson(exchange, status, GSON.toJson(payload));
	}

	private void sendRawJson(HttpExchange exchange, int status, String json) throws IOException {
		String sanitized = PathPrivacy.sanitizeJson(json, service.config());
		byte[] bytes = sanitized.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
		exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
		exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
		exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
		exchange.getResponseHeaders().set("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
		exchange.getResponseHeaders().set("X-Permitted-Cross-Domain-Policies", "none");
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream output = exchange.getResponseBody()) {
			output.write(bytes);
		}
	}

	private void sendHostPathJson(HttpExchange exchange, int status, Object payload) throws IOException {
		byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
		exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
		exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
		exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
		exchange.getResponseHeaders().set("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
		exchange.getResponseHeaders().set("X-Permitted-Cross-Domain-Policies", "none");
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream output = exchange.getResponseBody()) {
			output.write(bytes);
		}
	}

	private static void redirect(HttpExchange exchange, String location) throws IOException {
		exchange.getResponseHeaders().set("Location", location);
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		exchange.sendResponseHeaders(302, -1);
	}

	private static Map<String, String> query(HttpExchange exchange) {
		Map<String, String> values = new HashMap<>();
		String raw = exchange.getRequestURI().getRawQuery();
		if (raw == null || raw.isBlank()) {
			return values;
		}
		for (String pair : raw.split("&")) {
			int split = pair.indexOf('=');
			String key = split < 0 ? pair : pair.substring(0, split);
			String value = split < 0 ? "" : pair.substring(split + 1);
			values.put(
					URLDecoder.decode(key, StandardCharsets.UTF_8),
					URLDecoder.decode(value, StandardCharsets.UTF_8)
			);
		}
		return values;
	}

	private static String rootMessage(Throwable error) {
		Throwable current = error;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
	}

	@Override
	public void close() {
		server.stop(0);
	}

	private interface JsonSupplier {
		Object get() throws Exception;
	}
}

