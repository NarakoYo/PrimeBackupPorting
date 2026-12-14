/*
 * PrimeBackup Porting - Handles loopback trust checks, remote password sessions, throttling, and session revocation.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class ManagerAuth {
	private static final String COOKIE_NAME = "primebackup_session";
	private static final long SESSION_TTL_SECONDS = 12 * 60 * 60;
	private static final int MAX_FAILURES = 8;
	private static final long FAILURE_WINDOW_SECONDS = 300;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final ManagerConfig config;
	private final ManagerUsers users;
	private final Map<String, Session> sessions = new ConcurrentHashMap<>();
	private final Map<String, FailureState> failures = new ConcurrentHashMap<>();

	ManagerAuth(ManagerConfig config, ManagerUsers users) {
		this.config = config;
		this.users = users;
	}

	boolean isLocal(HttpExchange exchange) {
		InetSocketAddress remote = exchange.getRemoteAddress();
		boolean proxied = exchange.getRequestHeaders().getFirst("X-Forwarded-For") != null
				|| exchange.getRequestHeaders().getFirst("Forwarded") != null
				|| exchange.getRequestHeaders().getFirst("X-Real-IP") != null
				|| exchange.getRequestHeaders().getFirst("CF-Connecting-IP") != null;
		return !proxied
				&& remote != null
				&& remote.getAddress() != null
				&& remote.getAddress().isLoopbackAddress()
				&& isLoopbackHost(exchange);
	}

	private static boolean isLoopbackHost(HttpExchange exchange) {
		String header = exchange.getRequestHeaders().getFirst("Host");
		if (header == null || header.isBlank()) {
			return false;
		}
		String host = header.trim().toLowerCase(Locale.ROOT);
		if (host.startsWith("[")) {
			int end = host.indexOf(']');
			return end > 1 && host.substring(1, end).equals("::1");
		}
		int colon = host.indexOf(':');
		if (colon >= 0) {
			if (host.indexOf(':', colon + 1) >= 0) {
				return false;
			}
			host = host.substring(0, colon);
		}
		if (host.equals("localhost")) {
			return true;
		}
		String[] parts = host.split("\\.", -1);
		if (parts.length != 4 || !parts[0].equals("127")) {
			return false;
		}
		for (String part : parts) {
			if (part.isEmpty() || part.length() > 3) {
				return false;
			}
			int octet;
			try {
				octet = Integer.parseInt(part);
			} catch (NumberFormatException e) {
				return false;
			}
			if (octet < 0 || octet > 255) {
				return false;
			}
		}
		return true;
	}

	boolean isAuthenticated(HttpExchange exchange) {
		if (isLocal(exchange)) {
			return true;
		}
		if (!config.remoteLoginEnabled()) {
			return false;
		}
		Session session = session(exchange);
		if (session == null || session.expiresAt <= Instant.now().getEpochSecond()) {
			return false;
		}
		if (!users.isUserEnabled(session.username)) {
			sessions.remove(session.id);
			return false;
		}
		return true;
	}

	ManagerUsers.UserSummary login(
			HttpExchange exchange,
			String username,
			String password
	) throws IOException {
		if (!config.remoteLoginEnabled()) {
			return null;
		}
		String address = exchange.getRemoteAddress() == null
				|| exchange.getRemoteAddress().getAddress() == null
				? "unknown"
				: exchange.getRemoteAddress().getAddress().getHostAddress();
		FailureState failure = failures.computeIfAbsent(address, ignored -> new FailureState());
		long now = Instant.now().getEpochSecond();
		synchronized (failure) {
			if (failure.blockedUntil > now) {
				return null;
			}
			if (failure.windowStarted + FAILURE_WINDOW_SECONDS < now) {
				failure.windowStarted = now;
				failure.count = 0;
			}
			ManagerUsers.UserSummary user = users.authenticate(username, password);
			if (user == null) {
				failure.count++;
				if (failure.count >= MAX_FAILURES) {
					failure.blockedUntil = now + FAILURE_WINDOW_SECONDS;
				}
				return null;
			}
			failure.count = 0;
			byte[] token = new byte[32];
			RANDOM.nextBytes(token);
			String id = Base64.getUrlEncoder().withoutPadding().encodeToString(token);
			Session session = new Session(
					id,
					user.id(),
					user.username(),
					now,
					now + SESSION_TTL_SECONDS
			);
			sessions.put(id, session);
			String secure = "https".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Forwarded-Proto"))
					? "; Secure"
					: "";
			exchange.getResponseHeaders().set(
					"Set-Cookie",
					COOKIE_NAME + "=" + id + "; Path=/; HttpOnly; SameSite=Strict; Max-Age="
							+ SESSION_TTL_SECONDS + secure
			);
			return user;
		}
	}

	SessionInfo sessionInfo(HttpExchange exchange) {
		if (isLocal(exchange)) {
			return new SessionInfo(
					null,
					"本机管理员",
					"local",
					"admin",
					true,
					0L,
					0L
			);
		}
		if (!config.remoteLoginEnabled() || !isAuthenticated(exchange)) {
			return null;
		}
		Session session = session(exchange);
		if (session == null) {
			return null;
		}
		ManagerUsers.UserSummary user = users.find(session.username);
		if (user == null) {
			return null;
		}
		return new SessionInfo(
				session.id,
				user.displayName(),
				user.username(),
				user.role(),
				false,
				session.createdAt,
				session.expiresAt
		);
	}

	void logout(HttpExchange exchange) {
		String id = sessionId(exchange);
		if (id != null) {
			sessions.remove(id);
		}
		exchange.getResponseHeaders().set(
				"Set-Cookie",
				COOKIE_NAME + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0"
		);
	}

	void invalidateAll() {
		sessions.clear();
	}

	int invalidateUser(String username) {
		if (username == null || username.isBlank()) {
			return 0;
		}
		int removed = 0;
		for (Map.Entry<String, Session> entry : sessions.entrySet()) {
			if (entry.getValue().username.equalsIgnoreCase(username)
					&& sessions.remove(entry.getKey(), entry.getValue())) {
				removed++;
			}
		}
		return removed;
	}

	int sessionCount(String username) {
		if (username == null || username.isBlank()) {
			return 0;
		}
		long now = Instant.now().getEpochSecond();
		int count = 0;
		for (Map.Entry<String, Session> entry : sessions.entrySet()) {
			Session session = entry.getValue();
			if (session.expiresAt <= now || !users.isUserEnabled(session.username)) {
				sessions.remove(entry.getKey(), session);
				continue;
			}
			if (session.username.equalsIgnoreCase(username)) {
				count++;
			}
		}
		return count;
	}

	private Session session(HttpExchange exchange) {
		String id = sessionId(exchange);
		if (id == null) {
			return null;
		}
		Session session = sessions.get(id);
		if (session != null && session.expiresAt <= Instant.now().getEpochSecond()) {
			sessions.remove(id);
			return null;
		}
		return session;
	}

	private static String sessionId(HttpExchange exchange) {
		String cookies = exchange.getRequestHeaders().getFirst("Cookie");
		if (cookies == null || cookies.isBlank()) {
			return null;
		}
		for (String cookie : cookies.split(";")) {
			String[] parts = cookie.trim().split("=", 2);
			if (parts.length == 2 && parts[0].equals(COOKIE_NAME)) {
				return parts[1];
			}
		}
		return null;
	}

	record SessionInfo(
			String sessionId,
			String displayName,
			String username,
			String role,
			boolean local,
			long createdAt,
			long expiresAt
	) {
	}

	private static final class Session {
		private final String id;
		private final String userId;
		private final String username;
		private final long createdAt;
		private final long expiresAt;

		private Session(
				String id,
				String userId,
				String username,
				long createdAt,
				long expiresAt
		) {
			this.id = id;
			this.userId = userId;
			this.username = username;
			this.createdAt = createdAt;
			this.expiresAt = expiresAt;
		}
	}

	private static final class FailureState {
		private long windowStarted = Instant.now().getEpochSecond();
		private long blockedUntil;
		private int count;
	}
}
