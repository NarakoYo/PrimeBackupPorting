/*
 * PrimeBackup Porting - Small JSON serialization helper for manager events and status payloads.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.lang.reflect.Array;
import java.util.Iterator;
import java.util.Map;

final class Json {
	private Json() {
	}

	static String write(Object value) {
		StringBuilder output = new StringBuilder(256);
		append(output, value);
		return output.toString();
	}

	private static void append(StringBuilder output, Object value) {
		if (value == null) {
			output.append("null");
		} else if (value instanceof String string) {
			quote(output, string);
		} else if (value instanceof Number || value instanceof Boolean) {
			output.append(value);
		} else if (value instanceof Map<?, ?> map) {
			output.append('{');
			Iterator<? extends Map.Entry<?, ?>> iterator = map.entrySet().iterator();
			while (iterator.hasNext()) {
				Map.Entry<?, ?> entry = iterator.next();
				quote(output, String.valueOf(entry.getKey()));
				output.append(':');
				append(output, entry.getValue());
				if (iterator.hasNext()) {
					output.append(',');
				}
			}
			output.append('}');
		} else if (value instanceof Iterable<?> iterable) {
			output.append('[');
			Iterator<?> iterator = iterable.iterator();
			while (iterator.hasNext()) {
				append(output, iterator.next());
				if (iterator.hasNext()) {
					output.append(',');
				}
			}
			output.append(']');
		} else if (value.getClass().isArray()) {
			output.append('[');
			for (int i = 0; i < Array.getLength(value); i++) {
				if (i > 0) {
					output.append(',');
				}
				append(output, Array.get(value, i));
			}
			output.append(']');
		} else {
			quote(output, value.toString());
		}
	}

	private static void quote(StringBuilder output, String value) {
		output.append('"');
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			switch (character) {
				case '"' -> output.append("\\\"");
				case '\\' -> output.append("\\\\");
				case '\b' -> output.append("\\b");
				case '\f' -> output.append("\\f");
				case '\n' -> output.append("\\n");
				case '\r' -> output.append("\\r");
				case '\t' -> output.append("\\t");
				default -> {
					if (character < 0x20) {
						output.append(String.format("\\u%04x", (int) character));
					} else {
						output.append(character);
					}
				}
			}
		}
		output.append('"');
	}
}

