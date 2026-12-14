package dev.primebackup.agent;

enum RuntimeBackend {
	BUNDLED_CPYTHON,
	SYSTEM_PYTHON,
	GRAALPY;

	static RuntimeBackend parse(String value) {
		try {
			return valueOf(value == null ? "BUNDLED_CPYTHON" : value.toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException ignored) {
			return BUNDLED_CPYTHON;
		}
	}
}

