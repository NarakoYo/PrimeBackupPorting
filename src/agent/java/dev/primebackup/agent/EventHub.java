/*
 * PrimeBackup Porting - Serves authenticated browser event channels and single-use WebSocket connection tickets.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class EventHub {
	private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
	private static final long TICKET_TTL_MILLIS = 30_000L;
	private static final int MAX_PENDING_TICKETS = 256;
	private static final SecureRandom RANDOM = new SecureRandom();
	private final ManagerConfig config;
	private final Set<Client> clients = ConcurrentHashMap.newKeySet();
	private final Map<String, Long> tickets = new LinkedHashMap<>();

	EventHub() {
		this(null);
	}

	EventHub(ManagerConfig config) {
		this.config = config;
	}

	synchronized String issueTicket() {
		long now = System.currentTimeMillis();
		purgeExpiredTickets(now);
		while (tickets.size() >= MAX_PENDING_TICKETS) {
			Iterator<String> iterator = tickets.keySet().iterator();
			if (!iterator.hasNext()) {
				break;
			}
			iterator.next();
			iterator.remove();
		}
		byte[] random = new byte[24];
		RANDOM.nextBytes(random);
		String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
		tickets.put(ticket, now + TICKET_TTL_MILLIS);
		return ticket;
	}

	synchronized boolean consumeTicket(String ticket) {
		if (ticket == null || ticket.isBlank()) {
			return false;
		}
		long now = System.currentTimeMillis();
		purgeExpiredTickets(now);
		Long expiresAt = tickets.remove(ticket);
		return expiresAt != null && expiresAt >= now;
	}

	private void purgeExpiredTickets(long now) {
		tickets.entrySet().removeIf(entry -> entry.getValue() < now);
	}

	boolean isWebSocketRequest(HttpExchange exchange) {
		return "websocket".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Upgrade"));
	}

	void upgrade(HttpExchange exchange) throws IOException {
		String key = exchange.getRequestHeaders().getFirst("Sec-WebSocket-Key");
		if (key == null || key.isBlank()) {
			exchange.sendResponseHeaders(400, -1);
			exchange.close();
			return;
		}
		Headers headers = exchange.getResponseHeaders();
		headers.set("Upgrade", "websocket");
		headers.set("Connection", "Upgrade");
		headers.set("Sec-WebSocket-Accept", accept(key));
		exchange.sendResponseHeaders(101, -1);
		Client client = new Client(exchange.getResponseBody());
		clients.add(client);
		send(client, "{\"type\":\"connected\"}");
		try (InputStream input = exchange.getRequestBody()) {
			while (true) {
				int first = input.read();
				int second = input.read();
				if (first < 0 || second < 0) {
					break;
				}
				int opcode = first & 0x0F;
				boolean masked = (second & 0x80) != 0;
				long length = second & 0x7F;
				if (length == 126) {
					length = (readByte(input) << 8) | readByte(input);
				} else if (length == 127) {
					length = 0;
					for (int i = 0; i < 8; i++) {
						length = (length << 8) | readByte(input);
					}
				}
				if (length < 0 || length > 1024 * 1024) {
					break;
				}
				byte[] mask = new byte[4];
				if (masked) {
					readFully(input, mask);
				}
				byte[] payload = new byte[(int) length];
				readFully(input, payload);
				if (masked) {
					for (int i = 0; i < payload.length; i++) {
						payload[i] ^= mask[i & 3];
					}
				}
				if (opcode == 0x8) {
					sendFrame(client, 0x8, payload);
					break;
				}
				if (opcode == 0x9) {
					sendFrame(client, 0xA, payload);
				}
			}
		} catch (IOException ignored) {
		} finally {
			clients.remove(client);
			exchange.close();
		}
	}

	void broadcast(String json) {
		String safeJson = PathPrivacy.sanitizeJson(json, config);
		for (Client client : clients) {
			if (!send(client, safeJson)) {
				clients.remove(client);
			}
		}
	}

	private boolean send(Client client, String text) {
		return sendFrame(client, 0x1, text.getBytes(StandardCharsets.UTF_8));
	}

	private boolean sendFrame(Client client, int opcode, byte[] payload) {
		synchronized (client.lock) {
			try {
				OutputStream output = client.output;
				output.write(0x80 | opcode);
				if (payload.length < 126) {
					output.write(payload.length);
				} else if (payload.length <= 65535) {
					output.write(126);
					output.write((payload.length >>> 8) & 0xFF);
					output.write(payload.length & 0xFF);
				} else {
					output.write(127);
					for (int shift = 56; shift >= 0; shift -= 8) {
						output.write((payload.length >>> shift) & 0xFF);
					}
				}
				output.write(payload);
				output.flush();
				return true;
			} catch (IOException ignored) {
				return false;
			}
		}
	}

	private static int readByte(InputStream input) throws IOException {
		int value = input.read();
		if (value < 0) {
			throw new IOException("Unexpected end of WebSocket frame");
		}
		return value;
	}

	private static void readFully(InputStream input, byte[] buffer) throws IOException {
		int offset = 0;
		while (offset < buffer.length) {
			int read = input.read(buffer, offset, buffer.length - offset);
			if (read < 0) {
				throw new IOException("Unexpected end of WebSocket frame");
			}
			offset += read;
		}
	}

	private static String accept(String key) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-1");
			return Base64.getEncoder().encodeToString(
					digest.digest((key + WEBSOCKET_GUID).getBytes(StandardCharsets.US_ASCII))
			);
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private record Client(OutputStream output, Object lock) {
		private Client(OutputStream output) {
			this(output, new Object());
		}
	}
}

