package com.logisticmatica.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Store recovery (A1) and schematic file cleanup. */
class ShareStoreTest {
	private static final String HASH = "a".repeat(64);
	private static final String OTHER_HASH = "b".repeat(64);

	@TempDir Path root;

	@Test
	void savedProjectsLoadAgainAndLeaveAStartupBackup() throws IOException {
		ShareStore first = new ShareStore();
		first.open(this.root);
		this.writeBlob();
		first.put(project());
		first.saveNowAndWait();
		first.stop();

		ShareStore second = new ShareStore();
		second.open(this.root);
		assertEquals(1, second.projects().size());
		assertEquals(1, second.backups().size());
		second.stop();
	}

	@Test
	void corruptStoreFallsBackToTheNewestReadableBackup() throws IOException {
		ShareStore first = new ShareStore();
		first.open(this.root);
		this.writeBlob();
		first.put(project());
		first.saveNowAndWait();
		first.stop();
		// The next start takes the backup; then the live file gets damaged.
		ShareStore second = new ShareStore();
		second.open(this.root);
		second.stop();
		Files.writeString(this.root.resolve("projects.json"), "{\"projects\": [", StandardCharsets.UTF_8);

		ShareStore third = new ShareStore();
		third.open(this.root);

		assertEquals(1, third.projects().size());
		assertTrue(third.garbageCollectionAllowed());
		assertTrue(anyFileStartingWith("projects.json.corrupt-"));
		third.stop();
	}

	@Test
	void unreadableStoreWithoutBackupKeepsEverySchematicFile() throws IOException {
		Path blobs = Files.createDirectories(this.root.resolve("schematics"));
		Path orphan = blobs.resolve(OTHER_HASH + ".litematic");
		Files.write(orphan, new byte[] { 1, 2, 3 });
		Files.writeString(this.root.resolve("projects.json"), "not json at all", StandardCharsets.UTF_8);

		ShareStore store = new ShareStore();
		store.open(this.root);

		assertTrue(store.projects().isEmpty());
		assertFalse(store.garbageCollectionAllowed());
		assertTrue(Files.exists(orphan), "a damaged store must never trigger blob deletion");
		store.allowGarbageCollection();
		assertEquals(1, store.collectGarbage(0L).files());
		assertFalse(Files.exists(orphan));
	}

	@Test
	void cleanupRemovesOnlyUnreferencedBlobsAndTemporaryFiles() throws IOException {
		ShareStore store = new ShareStore();
		store.open(this.root);
		store.put(project());
		Path blobs = this.root.resolve("schematics");
		Path used = blobs.resolve(HASH + ".litematic");
		Path unused = blobs.resolve(OTHER_HASH + ".litematic");
		Path temp = blobs.resolve("upload.tmp");
		Path foreign = blobs.resolve("readme.txt");
		for (Path file : new Path[] { used, unused, temp, foreign }) Files.write(file, new byte[] { 7 });

		ShareStore.GarbageResult result = store.collectGarbage(0L);

		assertEquals(2, result.files());
		assertTrue(Files.exists(used));
		assertTrue(Files.exists(foreign));
		assertFalse(Files.exists(unused));
		assertFalse(Files.exists(temp));
		// A minimum age protects files that were written a moment ago.
		Files.write(unused, new byte[] { 7 });
		assertEquals(0, store.collectGarbage(60_000L).files());
		store.stop();
	}

	@Test
	void restoreKeepsTheReplacedStateAsAFile() throws IOException {
		ShareStore first = new ShareStore();
		first.open(this.root);
		this.writeBlob();
		first.put(project());
		first.saveNowAndWait();
		first.stop();
		ShareStore second = new ShareStore();
		second.open(this.root);
		second.put(project());
		second.saveNowAndWait();
		assertEquals(2, second.projects().size());

		assertEquals(1, second.restoreBackup(1));
		assertEquals(1, second.projects().size());
		assertTrue(anyFileStartingWith("projects.json.before-restore-"));
		second.stop();
	}

	private void writeBlob() throws IOException {
		Files.write(this.root.resolve("schematics").resolve(HASH + ".litematic"), new byte[] { 1 });
	}

	private boolean anyFileStartingWith(String prefix) throws IOException {
		try (Stream<Path> files = Files.list(this.root)) {
			return files.anyMatch(path -> path.getFileName().toString().startsWith(prefix));
		}
	}

	private static SharedProject project() {
		return new SharedProject(UUID.randomUUID(), UUID.randomUUID(), "Owner", "Project", "minecraft:overworld",
				0, 64, 0, 0, 0, HASH, 100);
	}
}
