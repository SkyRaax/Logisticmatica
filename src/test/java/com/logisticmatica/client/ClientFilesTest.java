package com.logisticmatica.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientFilesTest {
	@TempDir Path dir;

	@Test
	void missingFileReadsAsEmptyWithoutCopy() {
		ClientFiles.ReadResult result = ClientFiles.read(this.dir.resolve("absent.json"));
		assertNull(result.element());
		assertNull(result.corruptCopy());
	}

	@Test
	void corruptFileIsKeptAsCopyAndOriginalStaysUntouched() throws IOException {
		Path file = this.dir.resolve("containers.json");
		Files.writeString(file, "{\"broken\": [", StandardCharsets.UTF_8);

		ClientFiles.ReadResult result = ClientFiles.read(file);

		assertNull(result.element());
		assertNotNull(result.corruptCopy());
		assertTrue(result.corruptCopy().getFileName().toString().startsWith("containers.json.corrupt-"));
		assertEquals("{\"broken\": [", Files.readString(result.corruptCopy(), StandardCharsets.UTF_8));
		assertTrue(Files.isRegularFile(file));
	}

	@Test
	void writeIsAtomicAndRoundTrips() throws Exception {
		Path file = this.dir.resolve("nested").resolve("substitutions.json");
		JsonObject root = new JsonObject();
		root.addProperty("version", 2);

		ClientFiles.await(ClientFiles.writeLater(root, file));

		ClientFiles.ReadResult result = ClientFiles.read(file);
		assertEquals(root, result.element());
		assertNull(result.corruptCopy());
		try (Stream<Path> files = Files.list(file.getParent())) {
			assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
		}
	}
}
