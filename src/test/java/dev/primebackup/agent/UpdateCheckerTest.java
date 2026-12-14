/*
 * PrimeBackup Porting - Automated regression tests for the corresponding PrimeBackup Porting component.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateCheckerTest {
	@Test
	void comparesSemanticVersionsAndPrereleaseChannels() {
		assertTrue(UpdateChecker.compareVersions("0.8.0-alpha", "0.7.9") > 0);
		assertTrue(UpdateChecker.compareVersions("0.8.0-beta", "0.8.0-alpha") > 0);
		assertTrue(UpdateChecker.compareVersions("0.8.0", "0.8.0-beta") > 0);
		assertTrue(UpdateChecker.compareVersions("0.8.0-alpha.2", "0.8.0-alpha.1") > 0);
		assertTrue(UpdateChecker.compareVersions("0.8.1-alpha", "0.8.0") > 0);
		assertEquals(0, UpdateChecker.compareVersions("v0.8.0", "0.8.0"));
	}

	@Test
	void selectsHighestPublishedReleaseAndIgnoresDrafts() {
		JsonArray releases = JsonParser.parseString("""
				[
				  {"tag_name":"v0.9.0","draft":true,"prerelease":true},
				  {"tag_name":"v0.7.9","draft":false,"prerelease":false},
				  {"tag_name":"v0.8.0-alpha","draft":false,"prerelease":true},
				  {"tag_name":"v0.8.0-beta","draft":false,"prerelease":true}
				]
				""").getAsJsonArray();
		JsonObject latest = UpdateChecker.selectLatestRelease(releases);
		assertEquals("v0.8.0-beta", latest.get("tag_name").getAsString());
	}

	@Test
	void statusReportsCurrentVersionAndPrivateRepositoryUrl() {
		UpdateChecker checker = new UpdateChecker("NarakoYo/PrimeBackupPorting");
		Map<String, Object> status = checker.status();
		assertEquals(ManagerMain.VERSION, status.get("currentVersion"));
		assertEquals("NarakoYo/PrimeBackupPorting", status.get("repository"));
		assertEquals(
				"https://github.com/NarakoYo/PrimeBackupPorting",
				status.get("repositoryUrl")
		);
		assertEquals(false, status.get("checked"));
	}

	@Test
	void selectsVersionedJarAndChecksumAssets() {
		JsonObject release = JsonParser.parseString("""
				{
				  "assets": [
				    {"name":"notes.txt","browser_download_url":"https://example.test/notes.txt"},
				    {"name":"primebackup-server-porting-9.9.0-test.jar","browser_download_url":"https://example.test/mod.jar"},
				    {"name":"primebackup-server-porting-9.9.0-test.jar.sha256","browser_download_url":"https://example.test/mod.jar.sha256"}
				  ]
				}
				""").getAsJsonObject();
		JsonObject jar = UpdateChecker.selectJarAsset(release, "9.9.0-test");
		assertEquals("primebackup-server-porting-9.9.0-test.jar", jar.get("name").getAsString());
		JsonObject checksum = UpdateChecker.findChecksumAsset(
				release,
				"primebackup-server-porting-9.9.0-test.jar"
		);
		assertEquals(
				"primebackup-server-porting-9.9.0-test.jar.sha256",
				checksum.get("name").getAsString()
		);
	}
}
