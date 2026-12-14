/*
 * PrimeBackup Porting - Calls the authenticated local MCDR Bridge HTTP API from the isolated manager.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

final class PythonBridgeClient {
	private static final Gson GSON = new Gson();
	private final ManagerConfig config;
	private final HttpClient client = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(3))
			.build();

	PythonBridgeClient(ManagerConfig config) {
		this.config = config;
	}

	boolean healthy() {
		try {
			Response response = request("GET", "/health", null);
			return response.status() == 200;
		} catch (Exception ignored) {
			return false;
		}
	}

	Response get(String path) throws IOException, InterruptedException {
		return request("GET", path, null);
	}

	Response post(String path, Map<String, ?> body) throws IOException, InterruptedException {
		return request("POST", path, Json.write(body));
	}

	Response postQuery(String path, Map<String, String> values) throws IOException, InterruptedException {
		String query = values.entrySet().stream()
				.map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
				.reduce((left, right) -> left + "&" + right)
				.orElse("");
		return request("POST", path + (query.isBlank() ? "" : "?" + query), "{}");
	}

	private Response request(String method, String path, String body) throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + config.bridgePort() + path))
				.timeout(Duration.ofSeconds(30))
				.header("X-PrimeBackup-Token", config.bridgeToken())
				.header("Content-Type", "application/json");
		if (method.equals("GET")) {
			request.GET();
		} else {
			request.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body, StandardCharsets.UTF_8));
		}
		HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		return new Response(response.statusCode(), response.body());
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	record Response(int status, String body) {
		@SuppressWarnings("unchecked")
		Map<String, Object> asMap() {
			try {
				return GSON.fromJson(body, new TypeToken<Map<String, Object>>() { }.getType());
			} catch (Exception ignored) {
				return Map.of("raw", body, "status", status);
			}
		}
	}
}

