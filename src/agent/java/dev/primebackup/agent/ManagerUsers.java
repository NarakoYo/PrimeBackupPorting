/*
 * PrimeBackup Porting - Manages salted password hashes, remote accounts, OpenSSH public keys, and authorized_keys export.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class ManagerUsers {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final int DEFAULT_ITERATIONS = 210000;
	private static final int MAX_PUBLIC_KEYS_PER_UPLOAD = 10;
	private static final int MAX_PUBLIC_KEYS_PER_USER = 32;
	private static final int MAX_PUBLIC_KEY_LENGTH = 8192;
	private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
	private static final Set<String> SUPPORTED_KEY_TYPES = Set.of(
			"ssh-ed25519",
			"ssh-rsa",
			"ecdsa-sha2-nistp256",
			"ecdsa-sha2-nistp384",
			"ecdsa-sha2-nistp521",
			"sk-ssh-ed25519@openssh.com",
			"sk-ecdsa-sha2-nistp256@openssh.com"
	);

	private final Path path;
	private final Path authorizedKeysPath;
	private State state;

	private ManagerUsers(Path path, Path authorizedKeysPath) {
		this.path = path;
		this.authorizedKeysPath = authorizedKeysPath;
	}

	static ManagerUsers load(Path path, ManagerConfig config) throws IOException {
		Path normalized = path.toAbsolutePath().normalize();
		Path parent = normalized.getParent();
		if (parent == null) {
			parent = Path.of(".").toAbsolutePath().normalize();
		}
		ManagerUsers users = new ManagerUsers(
				normalized,
				parent.resolve("auth").resolve("authorized_keys")
		);
		users.loadState(config);
		return users;
	}

	synchronized List<UserSummary> list() {
		List<UserSummary> result = new ArrayList<>();
		for (User user : state.users) {
			result.add(view(user));
		}
		result.sort(Comparator.comparing(UserSummary::username, String.CASE_INSENSITIVE_ORDER));
		return result;
	}

	synchronized UserSummary find(String username) {
		User user = findUnlocked(username);
		return user == null ? null : view(user);
	}

	synchronized boolean hasEnabledUsers() {
		for (User user : state.users) {
			if (user.enabled) {
				return true;
			}
		}
		return false;
	}

	synchronized boolean isUserEnabled(String username) {
		User user = findUnlocked(username);
		return user != null && user.enabled;
	}

	synchronized UserSummary authenticate(String username, String password) throws IOException {
		User user = findUnlocked(username);
		if (user == null || !user.enabled || password == null || !verifyPassword(user, password)) {
			return null;
		}
		user.lastLoginAt = Instant.now().toEpochMilli();
		saveUnlocked();
		return view(user);
	}

	synchronized UserSummary create(String username, String displayName, String password) throws IOException {
		String cleanUsername = validateUsername(username);
		if (findUnlocked(cleanUsername) != null) {
			throw new IllegalArgumentException("用户名已存在");
		}
		validatePassword(password);
		User user = new User();
		user.id = UUID.randomUUID().toString();
		user.username = cleanUsername;
		user.displayName = cleanDisplayName(displayName, cleanUsername);
		user.role = "admin";
		user.enabled = true;
		user.createdAt = Instant.now().toEpochMilli();
		setPassword(user, password);
		state.users.add(user);
		saveUnlocked();
		return view(user);
	}

	synchronized UserSummary update(
			String username,
			String displayName,
			Boolean enabled,
			boolean requireEnabledUser
	) throws IOException {
		User user = requireUser(username);
		if (displayName != null) {
			user.displayName = cleanDisplayName(displayName, user.username);
		}
		if (enabled != null && enabled != user.enabled) {
			if (!enabled && user.enabled && requireEnabledUser && enabledCountUnlocked() <= 1) {
				throw new IllegalStateException("至少需要保留一个启用的登录账号");
			}
			user.enabled = enabled;
		}
		saveUnlocked();
		exportAuthorizedKeysUnlocked();
		return view(user);
	}

	synchronized UserSummary setPassword(String username, String password) throws IOException {
		User user = requireUser(username);
		validatePassword(password);
		setPassword(user, password);
		saveUnlocked();
		return view(user);
	}

	synchronized void delete(String username, boolean requireEnabledUser) throws IOException {
		User user = requireUser(username);
		if (user.enabled && requireEnabledUser && enabledCountUnlocked() <= 1) {
			throw new IllegalStateException("至少需要保留一个启用的登录账号");
		}
		state.users.remove(user);
		saveUnlocked();
		exportAuthorizedKeysUnlocked();
	}

	synchronized UserSummary addPublicKeys(
			String username,
			String label,
			String keyText
	) throws IOException {
		User user = requireUser(username);
		List<String> keyLines = extractPublicKeyLines(keyText);

		String cleanLabel = cleanOptionalText(label, 80);
		for (String line : keyLines) {
			ParsedPublicKey parsed = parsePublicKeyLine(line);
			if (containsFingerprint(user, parsed.fingerprint)) {
				continue;
			}
			for (User other : state.users) {
				if (other != user && containsFingerprint(other, parsed.fingerprint)) {
					throw new IllegalStateException("该 SSH 公钥已绑定到其他用户");
				}
			}
			if (user.publicKeys.size() >= MAX_PUBLIC_KEYS_PER_USER) {
				throw new IllegalStateException("每个账号最多保存 " + MAX_PUBLIC_KEYS_PER_USER + " 个 SSH 公钥");
			}
			PublicKeyEntry entry = new PublicKeyEntry();
			entry.id = UUID.randomUUID().toString();
			entry.label = !cleanLabel.isEmpty()
					? cleanLabel
					: (!parsed.comment.isEmpty() ? parsed.comment : "SSH key");
			entry.algorithm = parsed.algorithm;
			entry.publicKey = parsed.algorithm + " " + parsed.base64Blob;
			entry.fingerprint = parsed.fingerprint;
			entry.comment = parsed.comment;
			entry.createdAt = Instant.now().toEpochMilli();
			user.publicKeys.add(entry);
		}
		saveUnlocked();
		exportAuthorizedKeysUnlocked();
		return view(user);
	}

	synchronized List<PublicKeyPreview> previewPublicKeys(String keyText) {
		List<PublicKeyPreview> previews = new ArrayList<>();
		for (String line : extractPublicKeyLines(keyText)) {
			ParsedPublicKey parsed = parsePublicKeyLine(line);
			String owner = null;
			for (User user : state.users) {
				if (containsFingerprint(user, parsed.fingerprint)) {
					owner = user.username;
					break;
				}
			}
			previews.add(new PublicKeyPreview(
					parsed.algorithm,
					parsed.fingerprint,
					parsed.comment,
					owner
			));
		}
		return previews;
	}

	private static List<String> extractPublicKeyLines(String keyText) {
		if (keyText == null || keyText.isBlank()) {
			throw new IllegalArgumentException("请上传或粘贴 SSH 公钥");
		}
		List<String> keyLines = new ArrayList<>();
		for (String line : keyText.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				continue;
			}
			keyLines.add(trimmed);
			if (keyLines.size() > MAX_PUBLIC_KEYS_PER_UPLOAD) {
				throw new IllegalArgumentException("一次最多上传 " + MAX_PUBLIC_KEYS_PER_UPLOAD + " 个 SSH 公钥");
			}
		}
		if (keyLines.isEmpty()) {
			throw new IllegalArgumentException("请上传或粘贴 SSH 公钥");
		}
		return keyLines;
	}

	synchronized UserSummary removePublicKey(String username, String keyId) throws IOException {
		User user = requireUser(username);
		String cleanKeyId = cleanOptionalText(keyId, 128);
		if (cleanKeyId.isEmpty()) {
			throw new IllegalArgumentException("缺少 SSH 公钥 ID");
		}
		boolean removed = user.publicKeys.removeIf(key -> cleanKeyId.equals(key.id));
		if (!removed) {
			throw new IllegalArgumentException("SSH 公钥不存在");
		}
		saveUnlocked();
		exportAuthorizedKeysUnlocked();
		return view(user);
	}

	synchronized String authorizedKeysContent() {
		StringBuilder output = new StringBuilder();
		output.append("# Managed by PrimeBackup Porting. Public keys only.\n");
		List<User> sortedUsers = new ArrayList<>(state.users);
		sortedUsers.sort(Comparator.comparing(user -> user.username.toLowerCase(Locale.ROOT)));
		for (User user : sortedUsers) {
			if (!user.enabled) {
				continue;
			}
			for (PublicKeyEntry key : user.publicKeys) {
				output.append(key.publicKey)
						.append(" user:").append(user.username);
				String label = cleanOptionalText(key.label, 80).replaceAll("\\s+", "_");
				if (!label.isEmpty()) {
					output.append(" key:").append(label);
				}
				output.append('\n');
			}
		}
		return output.toString();
	}

	synchronized Path authorizedKeysPath() {
		return authorizedKeysPath;
	}

	synchronized void exportAuthorizedKeys() throws IOException {
		exportAuthorizedKeysUnlocked();
	}

	static ParsedPublicKey parsePublicKeyLine(String line) {
		String value = line == null ? "" : line.trim();
		if (value.isEmpty() || value.length() > MAX_PUBLIC_KEY_LENGTH) {
			throw new IllegalArgumentException("SSH 公钥为空或长度超限");
		}
		String[] parts = value.split("\\s+", 3);
		if (parts.length < 2 || !SUPPORTED_KEY_TYPES.contains(parts[0])) {
			throw new IllegalArgumentException("仅支持 OpenSSH 公钥（如 ssh-ed25519、ssh-rsa、ecdsa-sha2-*）");
		}
		String algorithm = parts[0];
		String blobText = parts[1];
		byte[] blob;
		try {
			blob = Base64.getDecoder().decode(blobText);
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("SSH 公钥 Base64 内容无效");
		}
		if (blob.length < 32 || blob.length > 16384) {
			throw new IllegalArgumentException("SSH 公钥内容长度无效");
		}
		try {
			DataInputStream input = new DataInputStream(new ByteArrayInputStream(blob));
			int algorithmLength = input.readInt();
			if (algorithmLength <= 0 || algorithmLength > 128 || algorithmLength > input.available()) {
				throw new IllegalArgumentException("SSH 公钥格式无效");
			}
			byte[] embeddedAlgorithm = new byte[algorithmLength];
			input.readFully(embeddedAlgorithm);
			if (!algorithm.equals(new String(embeddedAlgorithm, StandardCharsets.US_ASCII))) {
				throw new IllegalArgumentException("SSH 公钥算法与内容不匹配");
			}
		} catch (IOException e) {
			throw new IllegalArgumentException("SSH 公钥格式无效");
		}
		String comment = parts.length == 3 ? cleanOptionalText(parts[2], 160) : "";
		String fingerprint = "SHA256:" + Base64.getUrlEncoder().withoutPadding()
				.encodeToString(sha256(blob));
		return new ParsedPublicKey(algorithm, blobText, comment, fingerprint);
	}

	private void loadState(ManagerConfig config) throws IOException {
		if (Files.isRegularFile(path) && Files.size(path) > 0) {
			try {
				State loaded = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), State.class);
				state = loaded == null ? new State() : loaded;
				normalizeState();
				return;
			} catch (RuntimeException e) {
				throw new IOException("无法读取用户数据库: " + path, e);
			}
		}
		state = new State();
		if (config.legacyAuthConfigured()) {
			User migrated = new User();
			migrated.id = UUID.randomUUID().toString();
			migrated.username = config.legacyAuthUsername();
			migrated.displayName = migrated.username;
			migrated.role = "admin";
			migrated.enabled = true;
			migrated.createdAt = Instant.now().toEpochMilli();
			migrated.passwordSalt = config.legacyAuthPasswordSalt();
			migrated.passwordHash = config.legacyAuthPasswordHash();
			migrated.passwordIterations = config.legacyAuthPasswordIterations();
			state.users.add(migrated);
			saveUnlocked();
		}
	}

	private void normalizeState() {
		if (state.version <= 0) {
			state.version = 1;
		}
		if (state.users == null) {
			state.users = new ArrayList<>();
		}
		for (User user : state.users) {
			if (user.id == null || user.id.isBlank()) {
				user.id = UUID.randomUUID().toString();
			}
			if (user.role == null || user.role.isBlank()) {
				user.role = "admin";
			}
			if (user.displayName == null || user.displayName.isBlank()) {
				user.displayName = user.username;
			}
			if (user.publicKeys == null) {
				user.publicKeys = new ArrayList<>();
			}
			if (user.passwordIterations <= 0) {
				user.passwordIterations = DEFAULT_ITERATIONS;
			}
		}
	}

	private User requireUser(String username) {
		User user = findUnlocked(username);
		if (user == null) {
			throw new IllegalArgumentException("用户不存在");
		}
		return user;
	}

	private User findUnlocked(String username) {
		if (username == null) {
			return null;
		}
		String clean = username.trim();
		for (User user : state.users) {
			if (user.username != null && user.username.equalsIgnoreCase(clean)) {
				return user;
			}
		}
		return null;
	}

	private int enabledCountUnlocked() {
		int count = 0;
		for (User user : state.users) {
			if (user.enabled) {
				count++;
			}
		}
		return count;
	}

	private static boolean containsFingerprint(User user, String fingerprint) {
		for (PublicKeyEntry key : user.publicKeys) {
			if (fingerprint.equals(key.fingerprint)) {
				return true;
			}
		}
		return false;
	}

	private static void setPassword(User user, String password) {
		byte[] salt = new byte[16];
		RANDOM.nextBytes(salt);
		user.passwordSalt = Base64.getEncoder().encodeToString(salt);
		user.passwordHash = Base64.getEncoder().encodeToString(
				passwordHash(password, salt, DEFAULT_ITERATIONS)
		);
		user.passwordIterations = DEFAULT_ITERATIONS;
	}

	private static boolean verifyPassword(User user, String password) {
		try {
			byte[] salt = Base64.getDecoder().decode(user.passwordSalt);
			byte[] expected = Base64.getDecoder().decode(user.passwordHash);
			byte[] actual = passwordHash(password, salt, user.passwordIterations);
			return MessageDigest.isEqual(expected, actual);
		} catch (RuntimeException e) {
			return false;
		}
	}

	private static byte[] passwordHash(String password, byte[] salt, int iterations) {
		if (password == null) {
			throw new IllegalArgumentException("密码不能为空");
		}
		try {
			PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
			return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
					.generateSecret(spec)
					.getEncoded();
		} catch (Exception e) {
			throw new IllegalStateException("PBKDF2 不可用", e);
		}
	}

	private static byte[] sha256(byte[] value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value);
		} catch (Exception e) {
			throw new IllegalStateException("SHA-256 不可用", e);
		}
	}

	private static String validateUsername(String username) {
		String value = username == null ? "" : username.trim();
		if (!USERNAME_PATTERN.matcher(value).matches()) {
			throw new IllegalArgumentException("用户名必须为 1-64 位字母、数字、点、下划线或连字符");
		}
		return value;
	}

	private static void validatePassword(String password) {
		if (password == null || password.length() < 10 || password.length() > 256) {
			throw new IllegalArgumentException("密码长度必须在 10-256 个字符之间");
		}
	}

	private static String cleanDisplayName(String value, String fallback) {
		String clean = cleanOptionalText(value, 80);
		return clean.isEmpty() ? fallback : clean;
	}

	private static String cleanOptionalText(String value, int maxLength) {
		if (value == null) {
			return "";
		}
		String clean = value
				.replace('\r', ' ')
				.replace('\n', ' ')
				.replace('\t', ' ')
				.replaceAll("[\\p{Cntrl}&&[^ ]]", "")
				.trim();
		return clean.length() > maxLength ? clean.substring(0, maxLength) : clean;
	}

	private UserSummary view(User user) {
		List<PublicKeyView> keys = new ArrayList<>();
		for (PublicKeyEntry key : user.publicKeys) {
			keys.add(new PublicKeyView(
					key.id,
					key.label,
					key.algorithm,
					key.fingerprint,
					key.comment,
					key.createdAt
			));
		}
		return new UserSummary(
				user.id,
				user.username,
				user.displayName,
				user.role,
				user.enabled,
				user.createdAt,
				user.lastLoginAt,
				List.copyOf(keys)
		);
	}

	private void saveUnlocked() throws IOException {
		Path parent = path.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
		Files.writeString(temporary, GSON.toJson(state), StandardCharsets.UTF_8);
		restrictFile(temporary);
		try {
			Files.move(
					temporary,
					path,
					StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.ATOMIC_MOVE
			);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
		}
		restrictFile(path);
	}

	private void exportAuthorizedKeysUnlocked() throws IOException {
		if (Files.isSymbolicLink(authorizedKeysPath)) {
			throw new IOException("Refusing to overwrite symbolic link authorized_keys");
		}
		Path parent = authorizedKeysPath.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Path temporary = authorizedKeysPath.resolveSibling(authorizedKeysPath.getFileName() + ".tmp");
		Files.writeString(temporary, authorizedKeysContent(), StandardCharsets.UTF_8);
		restrictFile(temporary);
		try {
			Files.move(
					temporary,
					authorizedKeysPath,
					StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.ATOMIC_MOVE
			);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(temporary, authorizedKeysPath, StandardCopyOption.REPLACE_EXISTING);
		}
		restrictFile(authorizedKeysPath);
	}

	private static void restrictFile(Path target) {
		try {
			Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-------"));
		} catch (IOException | UnsupportedOperationException ignored) {
		}
	}

	record PublicKeyView(
			String id,
			String label,
			String algorithm,
			String fingerprint,
			String comment,
			long createdAt
	) {
	}

	record UserSummary(
			String id,
			String username,
			String displayName,
			String role,
			boolean enabled,
			long createdAt,
			long lastLoginAt,
			List<PublicKeyView> publicKeys
	) {
	}

	record ParsedPublicKey(
			String algorithm,
			String base64Blob,
			String comment,
			String fingerprint
	) {
	}

	record PublicKeyPreview(
			String algorithm,
			String fingerprint,
			String comment,
			String owner
	) {
	}

	private static final class State {
		private int version = 1;
		private List<User> users = new ArrayList<>();
	}

	private static final class User {
		private String id;
		private String username;
		private String displayName;
		private String role;
		private boolean enabled;
		private long createdAt;
		private long lastLoginAt;
		private String passwordSalt;
		private String passwordHash;
		private int passwordIterations = DEFAULT_ITERATIONS;
		private List<PublicKeyEntry> publicKeys = new ArrayList<>();
	}

	private static final class PublicKeyEntry {
		private String id;
		private String label;
		private String algorithm;
		private String publicKey;
		private String fingerprint;
		private String comment;
		private long createdAt;
	}
}
