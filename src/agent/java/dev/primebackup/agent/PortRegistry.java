/*
 * PrimeBackup Porting - Reserves per-instance locks and validates manager and bridge ports without rewriting conflicts.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.agent;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

final class PortRegistry implements AutoCloseable {
	private final Path lockDirectory;
	private final List<HeldLock> heldLocks = new ArrayList<>();
	private FileChannel instanceChannel;
	private FileLock instanceLock;

	PortRegistry(Path lockDirectory) {
		this.lockDirectory = lockDirectory.toAbsolutePath().normalize();
	}

	boolean reserveInstance(Path configPath) throws IOException {
		Files.createDirectories(lockDirectory);
		String id;
		try {
			id = HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(
							configPath.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8)
					)
			).substring(0, 20);
		} catch (Exception e) {
			throw new IOException("Failed to create instance fingerprint", e);
		}
		Path path = lockDirectory.resolve("instance-" + id + ".lock");
		instanceChannel = FileChannel.open(
				path,
				StandardOpenOption.CREATE,
				StandardOpenOption.WRITE
		);
		try {
			instanceLock = instanceChannel.tryLock();
		} catch (OverlappingFileLockException e) {
			instanceLock = null;
		}
		if (instanceLock == null) {
			instanceChannel.close();
			instanceChannel = null;
			return false;
		}
		instanceChannel.truncate(0);
		instanceChannel.write(ByteBuffer.wrap(
				Long.toString(ProcessHandle.current().pid()).getBytes(StandardCharsets.US_ASCII)
		));
		instanceChannel.force(true);
		return true;
	}

	void reserveConfigured(int port, String bindHost) throws IOException {
		if (port < 1 || port > 65535) {
			throw new IOException("Configured TCP port is outside 1-65535: " + port);
		}
		HeldLock held = reservePort(port);
		if (held == null) {
			throw new IOException("Configured TCP port " + port + " is already reserved by another PrimeBackup instance");
		}
		if (!canBind(port, bindHost)) {
			held.close();
			throw new IOException("Configured TCP port " + port + " is already in use");
		}
		heldLocks.add(held);
	}

	private HeldLock reservePort(int port) throws IOException {
		Path path = lockDirectory.resolve("port-" + port + ".lock");
		FileChannel channel = FileChannel.open(
				path,
				StandardOpenOption.CREATE,
				StandardOpenOption.WRITE
		);
		FileLock lock;
		try {
			lock = channel.tryLock();
		} catch (OverlappingFileLockException e) {
			lock = null;
		}
		if (lock == null) {
			channel.close();
			return null;
		}
		return new HeldLock(path, channel, lock);
	}

	static boolean canBind(int port, String host) {
		try (ServerSocket socket = new ServerSocket()) {
			socket.setReuseAddress(false);
			InetAddress address = host == null || host.isBlank() || host.equals("0.0.0.0")
					? null
					: InetAddress.getByName(host);
			socket.bind(address == null
					? new InetSocketAddress(port)
					: new InetSocketAddress(address, port));
			return true;
		} catch (IOException e) {
			return false;
		}
	}

	@Override
	public void close() {
		for (HeldLock held : heldLocks) {
			held.close();
		}
		heldLocks.clear();
		try {
			if (instanceLock != null) {
				instanceLock.release();
			}
		} catch (IOException ignored) {
		}
		try {
			if (instanceChannel != null) {
				instanceChannel.close();
			}
		} catch (IOException ignored) {
		}
	}

	private record HeldLock(Path path, FileChannel channel, FileLock lock) {
		void close() {
			try {
				lock.release();
			} catch (IOException ignored) {
			}
			try {
				channel.close();
			} catch (IOException ignored) {
			}
		}
	}
}
