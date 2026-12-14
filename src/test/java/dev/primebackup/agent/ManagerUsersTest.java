/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagerUsersTest {
	@TempDir
	Path tempDirectory;

	@Test
	void migratesLegacySingleAdminCredentials() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		config.setAuthPassword("root", "legacy-password-123");
		Path usersFile = tempDirectory.resolve("manager-users.json");

		ManagerUsers users = ManagerUsers.load(usersFile, config);

		assertEquals(1, users.list().size());
		assertEquals("root", users.list().get(0).username());
		assertNotNull(users.authenticate("root", "legacy-password-123"));
		assertNull(users.authenticate("root", "wrong-password"));
		assertTrue(Files.isRegularFile(usersFile));
	}

	@Test
	void managesMultipleAccountsAndPreventsRemovingLastEnabledUserWhenRequired() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		ManagerUsers users = ManagerUsers.load(tempDirectory.resolve("manager-users.json"), config);

		users.create("alice", "Alice", "alice-password-1");
		assertThrows(IllegalArgumentException.class,
				() -> users.create("ALICE", "Duplicate", "alice-password-2"));
		assertThrows(IllegalStateException.class,
				() -> users.update("alice", null, false, true));

		users.create("bob", "Bob", "bob-password-12");
		users.update("alice", "Alice Admin", false, true);
		assertNull(users.authenticate("alice", "alice-password-1"));
		assertNotNull(users.authenticate("bob", "bob-password-12"));

		users.setPassword("alice", "alice-new-password");
		users.update("alice", null, true, true);
		assertNotNull(users.authenticate("ALICE", "alice-new-password"));
		assertEquals(2, users.list().size());
	}

	@Test
	void validatesStoresAndExportsPublicKeys() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		ManagerUsers users = ManagerUsers.load(tempDirectory.resolve("manager-users.json"), config);
		users.create("alice", "Alice", "alice-password-1");
		users.create("bob", "Bob", "bob-password-12");
		String aliceKey = publicKey("alice@example");
		String bobKey = publicKey("bob@example");

		ManagerUsers.UserSummary alice = users.addPublicKeys("alice", "Workstation", aliceKey);
		assertEquals(1, alice.publicKeys().size());
		assertTrue(alice.publicKeys().get(0).fingerprint().startsWith("SHA256:"));
		String authorizedKeys = Files.readString(users.authorizedKeysPath(), StandardCharsets.UTF_8);
		assertTrue(authorizedKeys.contains("user:alice"));
		assertTrue(authorizedKeys.contains("key:Workstation"));

		assertThrows(IllegalStateException.class,
				() -> users.addPublicKeys("bob", "Conflict", aliceKey));
		assertThrows(IllegalArgumentException.class,
				() -> users.addPublicKeys("bob", "Bad", "ssh-ed25519 not-a-key"));

		users.addPublicKeys("bob", "Laptop", bobKey);
		users.removePublicKey("alice", alice.publicKeys().get(0).id());
		assertTrue(users.find("alice").publicKeys().isEmpty());
		authorizedKeys = Files.readString(users.authorizedKeysPath(), StandardCharsets.UTF_8);
		assertFalse(authorizedKeys.contains("user:alice"));
		assertTrue(authorizedKeys.contains("user:bob"));
	}

	@Test
	void persistsUsersAndDisabledAccountsAreExcludedFromAuthorizedKeys() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		Path usersFile = tempDirectory.resolve("manager-users.json");
		ManagerUsers users = ManagerUsers.load(usersFile, config);
		users.create("alice", "Alice", "alice-password-1");
		users.create("bob", "Bob", "bob-password-12");
		users.addPublicKeys("alice", "Alice key", publicKey("alice@example"));
		users.update("alice", null, false, false);

		ManagerUsers reloaded = ManagerUsers.load(usersFile, config);
		assertEquals(2, reloaded.list().size());
		assertFalse(reloaded.isUserEnabled("alice"));
		assertTrue(reloaded.isUserEnabled("bob"));
		assertFalse(Files.readString(reloaded.authorizedKeysPath(), StandardCharsets.UTF_8).contains("user:alice"));
	}

	@Test
	void previewsPublicKeysAndDetectsExistingOwner() throws Exception {
		ManagerConfig config = ManagerConfig.load(tempDirectory.resolve("manager.properties"));
		ManagerUsers users = ManagerUsers.load(tempDirectory.resolve("manager-users.json"), config);
		users.create("alice", "Alice", "alice-password-1");
		String existingKey = publicKey("alice@example");
		users.addPublicKeys("alice", "Laptop", existingKey);
		List<ManagerUsers.PublicKeyPreview> previews = users.previewPublicKeys(
				existingKey + "\n" + publicKey("new-device@example")
		);
		assertEquals(2, previews.size());
		assertEquals("ssh-ed25519", previews.get(0).algorithm());
		assertEquals("alice", previews.get(0).owner());
		assertNull(previews.get(1).owner());
		assertTrue(previews.get(1).fingerprint().startsWith("SHA256:"));
	}

	private static String publicKey(String comment) {
		byte[] algorithm = "ssh-ed25519".getBytes(StandardCharsets.US_ASCII);
		byte[] key = new byte[32];
		int seed = Math.floorMod(comment.hashCode(), 200);
		for (int index = 0; index < key.length; index++) {
			key[index] = (byte) (index + seed + 1);
		}
		ByteBuffer buffer = ByteBuffer.allocate(4 + algorithm.length + 4 + key.length);
		buffer.putInt(algorithm.length);
		buffer.put(algorithm);
		buffer.putInt(key.length);
		buffer.put(key);
		return "ssh-ed25519 " + Base64.getEncoder().encodeToString(buffer.array()) + " " + comment;
	}
}
