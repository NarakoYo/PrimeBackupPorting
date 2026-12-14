/*
 * PrimeBackup Porting - Fabric mod entrypoint that registers lifecycle hooks and reports the loaded version.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PrimeBackupPorting implements ModInitializer {
	public static final String MOD_ID = "primebackup";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		PrimeBackupHooks.register();
		String version = FabricLoader.getInstance()
				.getModContainer(MOD_ID)
				.map(container -> container.getMetadata().getVersion().getFriendlyString())
				.orElse("unknown");
		LOGGER.info("PrimeBackup Porting {} initialized", version);
	}
}

