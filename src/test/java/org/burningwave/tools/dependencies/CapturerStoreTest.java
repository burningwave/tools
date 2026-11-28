package org.burningwave.tools.dependencies;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class CapturerStoreTest {

	@Test
	public void getStoreEntryBasePathOfAClassPathWithMoreThanThreeLevels() {
		assertEquals(
			"C:/dependencies/[b][c][d]",
			Capturer.getInstance().getStoreEntryBasePath(
				"C:/dependencies", "/a/b/c/d/org/example/Main.class", "org/example/Main.class"
			)
		);
	}

	@Test
	public void getStoreEntryBasePathOfAClassPathWithFewerThanThreeLevels() {
		Capturer capturer = Capturer.getInstance();
		assertEquals(
			"C:/dependencies/[app][app.jar]",
			capturer.getStoreEntryBasePath(
				"C:/dependencies", "/app/app.jar/org/example/Main.class", "org/example/Main.class"
			)
		);
		assertEquals(
			"C:/dependencies/[classes]",
			capturer.getStoreEntryBasePath(
				"C:/dependencies", "C:/classes/org/example/Main.class", "org/example/Main.class"
			)
		);
	}

}
