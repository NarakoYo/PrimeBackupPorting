/*
 * PrimeBackup Porting - Tracks attached-mode save and backup requests until the Fabric client acknowledges them.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

record ControlJob(String id, String action, String reason) {
}

