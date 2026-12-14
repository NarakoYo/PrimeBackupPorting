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
}
