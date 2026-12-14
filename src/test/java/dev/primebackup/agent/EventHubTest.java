/*
 * PrimeBackup Porting
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * Verifies short-lived WebSocket authentication tickets are single-use.
 */

package dev.primebackup.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventHubTest {
	@Test
	void issuesSingleUseTickets() {
		EventHub hub = new EventHub();
		String first = hub.issueTicket();
		String second = hub.issueTicket();
		assertNotEquals(first, second);
		assertTrue(hub.consumeTicket(first));
		assertFalse(hub.consumeTicket(first));
		assertTrue(hub.consumeTicket(second));
	}
}
