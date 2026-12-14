package dev.primebackup.agent;

enum RunMode {
	MANAGED,
	ATTACHED;

	static RunMode parse(String value) {
		try {
			return valueOf(value == null ? "MANAGED" : value.toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException ignored) {
			return MANAGED;
		}
	}
}

