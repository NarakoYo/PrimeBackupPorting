/*
 * PrimeBackup Porting - Safely inspects existing server launch scripts to recover original Java arguments.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class StartupScriptDiscovery {
	private static final int MAX_WRAPPER_DEPTH = 4;
	private static final int MAX_SCRIPT_BYTES = 512 * 1024;
	private static final int MAX_LINES = 4000;
	private static final Set<String> SCRIPT_EXTENSIONS = Set.of(".bat", ".cmd", ".sh", ".ps1");
	private static final List<String> PREFERRED_NAMES = List.of(
			"start.bat", "start.cmd", "start-server.bat", "run.bat", "launch.bat", "server.bat",
			"start.sh", "start-server.sh", "run.sh", "launch.sh", "server.sh",
			"start.ps1", "start-server.ps1", "run.ps1"
	);
	private static final Pattern WINDOWS_VARIABLE = Pattern.compile("%([A-Za-z_][A-Za-z0-9_]*)%");
	private static final Pattern SHELL_BRACE_VARIABLE = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
	private static final Pattern SHELL_VARIABLE = Pattern.compile("\\$([A-Za-z_][A-Za-z0-9_]*)");
	private static final Pattern POSITIONAL_ARGUMENT = Pattern.compile("%[1-9*]|\\$\\{[@*]\\}|\\$[@*]");

	private StartupScriptDiscovery() {
	}

	static Result discover(Path serverDirectory) {
		Path root = serverDirectory.toAbsolutePath().normalize();
		List<String> warnings = new ArrayList<>();
		if (!Files.isDirectory(root)) {
			warnings.add("服务器目录不存在，无法扫描启动脚本");
			return Result.empty(warnings);
		}

		List<Path> candidates = candidateScripts(root);
		if (candidates.isEmpty()) {
			warnings.add("服务器根目录未发现 .bat、.cmd 或 .sh 启动脚本");
			return Result.empty(warnings);
		}

		Set<Path> visited = new LinkedHashSet<>();
		List<Candidate> found = new ArrayList<>();
		for (Path candidate : candidates) {
			parseScript(root, candidate, visited, 0, shortName(root, candidate), found, warnings);
		}
		found.sort(Comparator.comparingDouble(Candidate::confidence).reversed()
				.thenComparingInt(candidate -> candidate.order));
		if (found.isEmpty()) {
			Path first = candidates.getFirst();
			return new Result(
					first,
					scriptType(first),
					shortName(root, first),
					List.of(),
					null,
					null,
					null,
					Map.of(),
					0.0,
					List.of("已检测到原启动脚本，但未找到可可靠解析的 Java 启动命令"),
					0
			);
		}
		Candidate best = found.getFirst();
		return new Result(
				best.scriptPath,
				best.scriptType,
				best.source,
				best.command,
				best.java,
				best.jar,
				best.mainClass,
				best.memory,
				best.confidence,
				best.warnings,
				best.order
		);
	}

	private static List<Path> candidateScripts(Path root) {
		List<Path> result = new ArrayList<>();
		try (var stream = Files.list(root)) {
			stream.filter(Files::isRegularFile)
					.filter(path -> SCRIPT_EXTENSIONS.contains(extension(path)))
					.filter(path -> !isPrimeBackupGenerated(path))
					.forEach(result::add);
		} catch (IOException ignored) {
			return List.of();
		}
		result.sort(Comparator
				.comparingInt((Path path) -> preferredIndex(path.getFileName().toString()))
				.thenComparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)));
		return result;
	}

	private static boolean isPrimeBackupGenerated(Path path) {
		String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
		return name.contains("primebackup");
	}

	private static int preferredIndex(String name) {
		int index = PREFERRED_NAMES.indexOf(name.toLowerCase(Locale.ROOT));
		return index < 0 ? Integer.MAX_VALUE : index;
	}

	private static void parseScript(
			Path serverRoot,
			Path script,
			Set<Path> visited,
			int depth,
			String sourceChain,
			List<Candidate> found,
			List<String> globalWarnings
	) {
		Path normalized = script.toAbsolutePath().normalize();
		if (depth > MAX_WRAPPER_DEPTH || !normalized.startsWith(serverRoot)) {
			return;
		}
		if (!visited.add(normalized)) {
			return;
		}
		if (!Files.isRegularFile(normalized)) {
			globalWarnings.add("启动脚本不存在：" + shortName(serverRoot, normalized));
			return;
		}

		String type = scriptType(normalized);
		List<String> lines;
		try {
			long size = Files.size(normalized);
			if (size > MAX_SCRIPT_BYTES) {
				globalWarnings.add("启动脚本过大，已跳过：" + shortName(serverRoot, normalized));
				return;
			}
			lines = logicalLines(readScript(normalized), type);
		} catch (IOException e) {
			globalWarnings.add("无法读取启动脚本 " + shortName(serverRoot, normalized) + "：" + e.getMessage());
			return;
		}

		Map<String, String> variables = new LinkedHashMap<>();
		int order = 0;
		for (String raw : lines.subList(0, Math.min(lines.size(), MAX_LINES))) {
			order++;
			String line = raw.strip();
			if (line.isEmpty() || isComment(line)) {
				continue;
			}
			if (captureVariable(line, type, normalized, variables)) {
				continue;
			}
			String unwrapped = stripBatchPrefix(line);
			if (unwrapped.isEmpty() || startsWithShellBuiltin(unwrapped)) {
				continue;
			}

			List<String> tokens = tokenize(unwrapped);
			int javaIndex = findJavaToken(tokens, normalized, variables);
			if (javaIndex >= 0) {
				List<String> expandedTokens = new ArrayList<>();
				for (String token : tokens) {
					expandedTokens.add(expandVariables(token, normalized, variables));
				}
				Candidate candidate = buildCandidate(
						serverRoot,
						normalized,
						type,
						sourceChain,
						expandedTokens,
						javaIndex,
						order
				);
				if (candidate != null) {
					found.add(candidate);
				}
				continue;
			}

			Path wrapper = findWrapper(normalized, serverRoot, expandedTokens(tokens, normalized, variables));
			if (wrapper != null) {
				String nextChain = sourceChain + " -> " + shortName(serverRoot, wrapper);
				parseScript(serverRoot, wrapper, visited, depth + 1, nextChain, found, globalWarnings);
			}
		}
	}

	private static List<String> expandedTokens(
			List<String> tokens,
			Path script,
			Map<String, String> variables
	) {
		List<String> result = new ArrayList<>();
		for (String token : tokens) {
			result.add(expandVariables(token, script, variables));
		}
		return result;
	}

	private static String readScript(Path script) throws IOException {
		byte[] bytes = Files.readAllBytes(script);
		int offset = 0;
		if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
			return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
		}
		if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
			return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
		}
		if (bytes.length >= 3
				&& (bytes[0] & 0xFF) == 0xEF
				&& (bytes[1] & 0xFF) == 0xBB
				&& (bytes[2] & 0xFF) == 0xBF) {
			offset = 3;
		}
		return new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8);
	}

	private static List<String> logicalLines(String text, String type) {
		String[] rawLines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
		List<String> result = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		for (String raw : rawLines) {
			String line = raw.stripTrailing();
			boolean batch = type.equals("bat") || type.equals("cmd");
			if (batch && endsWithUnescaped(line, '^')) {
				current.append(line, 0, line.length() - 1).append(' ');
				continue;
			}
			if (!batch && endsWithUnescaped(line, '\\')) {
				current.append(line, 0, line.length() - 1).append(' ');
				continue;
			}
			if (!current.isEmpty()) {
				current.append(line);
				result.add(current.toString());
				current.setLength(0);
			} else {
				result.add(line);
			}
		}
		if (!current.isEmpty()) {
			result.add(current.toString());
		}
		return result;
	}

	private static boolean endsWithUnescaped(String value, char marker) {
		int count = 0;
		for (int i = value.length() - 1; i >= 0 && value.charAt(i) == marker; i--) {
			count++;
		}
		return count % 2 == 1;
	}

	private static boolean isComment(String line) {
		String lower = line.toLowerCase(Locale.ROOT);
		return lower.startsWith("#")
				|| lower.startsWith("::")
				|| lower.startsWith("rem ")
				|| lower.equals("rem");
	}

	private static String stripBatchPrefix(String line) {
		String value = line.strip();
		while (value.startsWith("@")) {
			value = value.substring(1).strip();
		}
		String lower = value.toLowerCase(Locale.ROOT);
		if (lower.startsWith("call ")) {
			value = value.substring(5).strip();
		} else if (lower.startsWith("exec ")) {
			value = value.substring(5).strip();
		} else if (value.startsWith("& ")) {
			value = value.substring(2).strip();
		}
		return value;
	}

	private static boolean startsWithShellBuiltin(String line) {
		String lower = line.toLowerCase(Locale.ROOT);
		for (String prefix : List.of(
				"echo ", "echo.", "title ", "pause", "goto ", "exit", "setlocal", "endlocal",
				"cd ", "chdir ", "pushd ", "popd", "chcp "
		)) {
			if (lower.equals(prefix.strip()) || lower.startsWith(prefix)) {
				return true;
			}
		}
		return false;
	}

	private static boolean captureVariable(
			String line,
			String type,
			Path script,
			Map<String, String> variables
	) {
		String value = stripBatchPrefix(line);
		boolean batch = type.equals("bat") || type.equals("cmd");
		if (batch) {
			String lower = value.toLowerCase(Locale.ROOT);
			if (!lower.startsWith("set ")) {
				return false;
			}
			String assignment = value.substring(4).strip();
			if (assignment.startsWith("\"") && assignment.endsWith("\"") && assignment.length() >= 2) {
				assignment = assignment.substring(1, assignment.length() - 1);
			}
			int equals = assignment.indexOf('=');
			if (equals <= 0) {
				return true;
			}
			String name = assignment.substring(0, equals).trim().toUpperCase(Locale.ROOT);
			String rawValue = assignment.substring(equals + 1);
			if (name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
				variables.put(name, expandVariables(rawValue, script, variables));
			}
			return true;
		}

		if (value.startsWith("export ")) {
			value = value.substring("export ".length()).strip();
		}
		if (value.startsWith("$") && value.contains("=")) {
			int equals = value.indexOf('=');
			String name = value.substring(1, equals).trim();
			if (name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
				String rawValue = stripQuotes(value.substring(equals + 1).strip());
				variables.put(name, shellDirectoryExpression(rawValue, script)
						? script.getParent().toString()
						: expandVariables(rawValue, script, variables));
				return true;
			}
		}
		int equals = value.indexOf('=');
		if (equals > 0 && value.substring(0, equals).matches("[A-Za-z_][A-Za-z0-9_]*")) {
			String name = value.substring(0, equals);
			String rawValue = stripQuotes(value.substring(equals + 1).strip());
			variables.put(name, shellDirectoryExpression(rawValue, script)
					? script.getParent().toString()
					: expandVariables(rawValue, script, variables));
			return true;
		}
		return false;
	}

	private static boolean shellDirectoryExpression(String value, Path script) {
		String compact = value.replace(" ", "");
		return compact.equals("$(dirname\"$0\")")
				|| compact.equals("$(cd\"$(dirname\"$0\")\"&&pwd)")
				|| compact.equals("`dirname\"$0\"`");
	}

	private static String stripQuotes(String value) {
		if (value.length() >= 2
				&& ((value.startsWith("\"") && value.endsWith("\""))
				|| (value.startsWith("'") && value.endsWith("'")))) {
			return value.substring(1, value.length() - 1);
		}
		return value;
	}

	private static String expandVariables(String token, Path script, Map<String, String> variables) {
		String result = token;
		String scriptDir = script.getParent().toString();
		String separator = System.getProperty("file.separator");
		if (!scriptDir.endsWith(separator)) {
			scriptDir += separator;
		}
		result = result.replace("%~dp0", scriptDir);
		result = result.replace("%~dp0%", scriptDir);
		result = result.replace("%CD%", script.getParent().toString());
		result = result.replace("%CD%\\", script.getParent().toString() + separator);
		result = result.replace("$(dirname \"$0\")", script.getParent().toString());

		for (Map.Entry<String, String> entry : variables.entrySet()) {
			result = replaceIgnoreCase(result, "%" + entry.getKey() + "%", entry.getValue());
			result = result.replace("$" + entry.getKey(), entry.getValue());
			result = result.replace("${" + entry.getKey() + "}", entry.getValue());
		}
		result = replaceEnvironment(result, WINDOWS_VARIABLE, false);
		result = replaceEnvironment(result, SHELL_BRACE_VARIABLE, true);
		result = replaceEnvironment(result, SHELL_VARIABLE, true);
		return result;
	}

	private static String replaceIgnoreCase(String value, String needle, String replacement) {
		if (needle.isEmpty()) {
			return value;
		}
		int index = value.toLowerCase(Locale.ROOT).indexOf(needle.toLowerCase(Locale.ROOT));
		if (index < 0) {
			return value;
		}
		StringBuilder output = new StringBuilder();
		int start = 0;
		String lowerValue = value.toLowerCase(Locale.ROOT);
		String lowerNeedle = needle.toLowerCase(Locale.ROOT);
		while (index >= 0) {
			output.append(value, start, index).append(replacement);
			start = index + needle.length();
			index = lowerValue.indexOf(lowerNeedle, start);
		}
		output.append(value, start, value.length());
		return output.toString();
	}

	private static String replaceEnvironment(String value, Pattern pattern, boolean shell) {
		Matcher matcher = pattern.matcher(value);
		StringBuilder output = new StringBuilder();
		while (matcher.find()) {
			String name = matcher.group(1);
			String replacement = variableValue(name);
			if (replacement == null) {
				matcher.appendReplacement(output, Matcher.quoteReplacement(matcher.group()));
			} else {
				matcher.appendReplacement(output, Matcher.quoteReplacement(replacement));
			}
		}
		matcher.appendTail(output);
		return output.toString();
	}

	private static String variableValue(String name) {
		String value = System.getenv(name);
		if (value != null) {
			return value;
		}
		if (name.equalsIgnoreCase("JAVA_HOME")) {
			return null;
		}
		for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
			if (entry.getKey().equalsIgnoreCase(name)) {
				return entry.getValue();
			}
		}
		return null;
	}

	private static List<String> tokenize(String line) {
		List<String> tokens = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		char quote = 0;
		boolean tokenStarted = false;
		for (int i = 0; i < line.length(); i++) {
			char character = line.charAt(i);
			if (quote != 0) {
				if (character == quote) {
					quote = 0;
				} else {
					current.append(character);
				}
				continue;
			}
			if (character == '"' || character == '\'') {
				quote = character;
				tokenStarted = true;
				continue;
			}
			if (Character.isWhitespace(character)) {
				if (tokenStarted) {
					tokens.add(current.toString());
					current.setLength(0);
					tokenStarted = false;
				}
				continue;
			}
			current.append(character);
			tokenStarted = true;
		}
		if (tokenStarted) {
			tokens.add(current.toString());
		}
		return tokens;
	}

	private static int findJavaToken(List<String> tokens, Path script, Map<String, String> variables) {
		for (int i = 0; i < tokens.size(); i++) {
			String expanded = expandVariables(stripQuotes(tokens.get(i)), script, variables);
			String basename = expanded.replace('\\', '/');
			int slash = basename.lastIndexOf('/');
			if (slash >= 0) {
				basename = basename.substring(slash + 1);
			}
			String lower = basename.toLowerCase(Locale.ROOT);
			if (lower.equals("java") || lower.equals("java.exe")
					|| lower.equals("javaw") || lower.equals("javaw.exe")) {
				return i;
			}
		}
		return -1;
	}

	private static Candidate buildCandidate(
			Path serverRoot,
			Path script,
			String type,
			String sourceChain,
			List<String> tokens,
			int javaIndex,
			int order
	) {
		List<String> warnings = new ArrayList<>();
		List<String> command = new ArrayList<>();
		String javaToken = tokens.get(javaIndex);
		String resolvedJava = resolveJava(javaToken, script, warnings);
		command.add(resolvedJava);

		String jar = null;
		String mainClass = null;
		Map<String, String> memory = new LinkedHashMap<>();
		boolean invalid = false;

		for (int i = javaIndex + 1; i < tokens.size(); i++) {
			String token = tokens.get(i);
			if (POSITIONAL_ARGUMENT.matcher(token).matches()) {
				warnings.add("已忽略原脚本的额外参数占位符：" + token);
				continue;
			}
			if (containsUnresolvedVariable(token)) {
				warnings.add("无法解析脚本变量：" + token);
				invalid = true;
				break;
			}
			String lower = token.toLowerCase(Locale.ROOT);
			if (lower.startsWith("-xms") || lower.startsWith("-xmx")) {
				memory.put(lower.substring(1, 4).equals("xms") ? "xms" : "xmx", token.substring(4));
				command.add(token);
				continue;
			}
			if (token.equals("-jar")) {
				command.add(token);
				if (i + 1 >= tokens.size()) {
					warnings.add("-jar 后缺少服务器 JAR 路径");
					invalid = true;
					break;
				}
				String rawJar = tokens.get(++i);
				Path resolvedJar = resolvePath(serverRoot, script, rawJar);
				if (resolvedJar == null || !Files.isRegularFile(resolvedJar)) {
					warnings.add("原脚本中的服务器 JAR 不存在：" + rawJar);
					invalid = true;
					break;
				}
				jar = resolvedJar.toString();
				command.add(jar);
				continue;
			}
			if (token.equals("-cp") || token.equals("-classpath")) {
				command.add(token);
				if (i + 1 >= tokens.size()) {
					warnings.add(token + " 后缺少类路径");
					invalid = true;
					break;
				}
				String rawClasspath = tokens.get(++i);
				String resolvedClasspath = resolveClasspath(serverRoot, script, rawClasspath, type, warnings);
				if (resolvedClasspath == null) {
					invalid = true;
					break;
				}
				command.add(resolvedClasspath);
				if (i + 1 < tokens.size() && !tokens.get(i + 1).startsWith("-")) {
					mainClass = tokens.get(++i);
					command.add(mainClass);
				}
				continue;
			}
			if (token.startsWith("@") && token.length() > 1) {
				Path argFile = resolvePath(serverRoot, script, token.substring(1));
				if (argFile == null || !Files.isRegularFile(argFile)) {
					warnings.add("原脚本中的 @参数文件不存在：" + token);
					invalid = true;
					break;
				}
				command.add("@" + argFile);
				continue;
			}
			command.add(token);
		}

		if (invalid || command.size() <= 1 || (jar == null && mainClass == null)) {
			return null;
		}
		boolean hasJar = jar != null;
		boolean javaLooksLocal = javaToken.equals("java") || javaToken.equals("java.exe")
				|| javaToken.equals("javaw") || javaToken.equals("javaw.exe")
				|| Files.isRegularFile(Path.of(resolvedJava));
		if (!javaLooksLocal) {
			warnings.add("无法确认原脚本使用的 Java 路径，已回退到当前管理器 Java");
		}

		double confidence = 0.55;
		if (hasJar) {
			confidence += 0.20;
		}
		if (mainClass != null) {
			confidence += 0.15;
		}
		if (jar != null) {
			String jarName = Path.of(jar).getFileName().toString().toLowerCase(Locale.ROOT);
			if (jarName.contains("server") || jarName.contains("fabric")
					|| jarName.contains("forge") || jarName.contains("paper")
					|| jarName.contains("bukkit") || jarName.contains("quilt")) {
				confidence += 0.10;
			}
		}
		if (command.stream().anyMatch(part -> part.equalsIgnoreCase("nogui")
				|| part.equalsIgnoreCase("--nogui"))) {
			confidence += 0.10;
		}
		if (!memory.isEmpty()) {
			confidence += 0.05;
		}
		if (warnings.isEmpty()) {
			confidence += 0.05;
		}
		confidence = Math.min(0.99, confidence);
		return new Candidate(
				script,
				type,
				sourceChain,
				command,
				resolvedJava,
				jar,
				mainClass,
				memory,
				confidence,
				warnings,
				order
		);
	}

	private static String resolveJava(String token, Path script, List<String> warnings) {
		String value = expandVariables(stripQuotes(token), script, Map.of());
		if (containsUnresolvedVariable(value)) {
			warnings.add("原脚本中的 Java 路径使用了未定义的变量：" + token);
			return currentManagerJava();
		}
		String lower = value.toLowerCase(Locale.ROOT);
		if (lower.equals("java") || lower.equals("java.exe")
				|| lower.equals("javaw") || lower.equals("javaw.exe")) {
			return value;
		}
		Path path = Path.of(value);
		if (!path.isAbsolute()) {
			path = script.getParent().resolve(path).normalize();
		}
		if (Files.isRegularFile(path)) {
			return path.toString();
		}
		warnings.add("原脚本中的 Java 可执行文件不存在，已改用当前管理器 Java：" + token);
		return currentManagerJava();
	}

	private static String currentManagerJava() {
		Path javaHome = Path.of(System.getProperty("java.home"));
		Path candidate = javaHome.resolve("bin").resolve(
				System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
						? "java.exe"
						: "java"
		);
		return Files.isRegularFile(candidate) ? candidate.toString() : "java";
	}

	private static Path resolvePath(Path serverRoot, Path script, String raw) {
		String value = expandVariables(stripQuotes(raw), script, Map.of());
		if (containsUnresolvedVariable(value) || value.isBlank()) {
			return null;
		}
		Path path;
		try {
			path = Path.of(value);
		} catch (RuntimeException e) {
			return null;
		}
		if (!path.isAbsolute()) {
			path = script.getParent().resolve(path);
		}
		path = path.toAbsolutePath().normalize();
		if (Files.isRegularFile(path)) {
			return path;
		}
		Path fallback = serverRoot.resolve(value).toAbsolutePath().normalize();
		return Files.isRegularFile(fallback) ? fallback : path;
	}

	private static String resolveClasspath(
			Path serverRoot,
			Path script,
			String rawClasspath,
			String type,
			List<String> warnings
	) {
		String value = expandVariables(stripQuotes(rawClasspath), script, Map.of());
		if (containsUnresolvedVariable(value)) {
			warnings.add("无法解析类路径变量：" + rawClasspath);
			return null;
		}
		String separator = type.equals("sh") ? ":" : ";";
		String[] entries = value.split(Pattern.quote(separator));
		List<String> resolved = new ArrayList<>();
		boolean anyExists = false;
		for (String entry : entries) {
			Path path = resolvePath(serverRoot, script, entry);
			if (path != null && Files.exists(path)) {
				resolved.add(path.toString());
				anyExists = true;
			} else {
				resolved.add(entry);
			}
		}
		if (!anyExists) {
			warnings.add("原脚本中的类路径文件均不存在：" + rawClasspath);
			return null;
		}
		return String.join(java.io.File.pathSeparator, resolved);
	}

	private static boolean containsUnresolvedVariable(String value) {
		return WINDOWS_VARIABLE.matcher(value).find()
				|| SHELL_BRACE_VARIABLE.matcher(value).find()
				|| SHELL_VARIABLE.matcher(value).find();
	}

	private static Path findWrapper(
			Path script,
			Path serverRoot,
			List<String> tokens
	) {
		int start = 0;
		while (start < tokens.size()) {
			String lower = tokens.get(start).toLowerCase(Locale.ROOT);
			if (lower.equals("call") || lower.equals("exec") || lower.equals("bash")
					|| lower.equals("sh") || lower.equals("source") || lower.equals(".")
					|| lower.equals("cmd") || lower.equals("/c")) {
				start++;
			} else {
				break;
			}
		}
		for (int i = start; i < tokens.size(); i++) {
			String token = tokens.get(i);
			if (token.startsWith("-")) {
				continue;
			}
			String lower = token.toLowerCase(Locale.ROOT);
			if (!lower.endsWith(".bat") && !lower.endsWith(".cmd")
					&& !lower.endsWith(".sh") && !lower.endsWith(".ps1")) {
				continue;
			}
			if (containsUnresolvedVariable(token)) {
				return null;
			}
			Path candidate;
			try {
				candidate = Path.of(token);
			} catch (RuntimeException e) {
				return null;
			}
			if (!candidate.isAbsolute()) {
				candidate = script.getParent().resolve(candidate);
			}
			candidate = candidate.toAbsolutePath().normalize();
			if (candidate.startsWith(serverRoot) && Files.isRegularFile(candidate)) {
				return candidate;
			}
		}
		return null;
	}

	private static String extension(Path path) {
		String name = path.getFileName().toString();
		int dot = name.lastIndexOf('.');
		return dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
	}

	private static String scriptType(Path path) {
		String extension = extension(path);
		return extension.startsWith(".") ? extension.substring(1) : extension;
	}

	private static String shortName(Path root, Path path) {
		try {
			return root.relativize(path.toAbsolutePath().normalize()).toString();
		} catch (RuntimeException e) {
			return path.getFileName().toString();
		}
	}

	record Result(
			Path scriptPath,
			String scriptType,
			String source,
			List<String> command,
			String java,
			String jar,
			String mainClass,
			Map<String, String> memory,
			double confidence,
			List<String> warnings,
			int order
	) {
		static Result empty(List<String> warnings) {
			return new Result(
					null, null, null, List.of(), null, null, null,
					Map.of(), 0.0, List.copyOf(warnings), Integer.MAX_VALUE
			);
		}

		boolean usable() {
			return command != null && !command.isEmpty() && confidence >= 0.65;
		}

		Map<String, Object> toReport(boolean used, String reason) {
			Map<String, Object> output = new LinkedHashMap<>();
			output.put("scriptPath", scriptPath == null ? null : scriptPath.toString());
			output.put("scriptType", scriptType);
			output.put("source", source);
			output.put("command", command);
			output.put("java", java);
			output.put("jar", jar);
			output.put("mainClass", mainClass);
			output.put("memory", memory);
			output.put("confidence", Math.round(confidence * 100.0) / 100.0);
			output.put("warnings", warnings);
			output.put("discoveredAt", Instant.now().toString());
			output.put("used", used);
			output.put("reason", reason);
			return output;
		}
	}

	private record Candidate(
			Path scriptPath,
			String scriptType,
			String source,
			List<String> command,
			String java,
			String jar,
			String mainClass,
			Map<String, String> memory,
			double confidence,
			List<String> warnings,
			int order
	) {
	}
}
