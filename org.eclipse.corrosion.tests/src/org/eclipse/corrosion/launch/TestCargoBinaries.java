/*********************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.corrosion.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The binaries that {@link CargoBinaries} reads from the output of
 * <code>cargo metadata</code>
 */
class TestCargoBinaries {

	private static final Path ROOT = Path.of(System.getProperty("java.io.tmpdir"), "corrosion-binaries-test") //$NON-NLS-1$ //$NON-NLS-2$
			.toAbsolutePath();

	/**
	 * A workspace: package "app" with three binaries, and package "lib" with one
	 */
	private static final String METADATA = """
			{"packages": [
			  {"name": "app", "manifest_path": "%1$s/app/Cargo.toml", "targets": [
			    {"kind": ["bin"], "name": "app", "src_path": "%1$s/app/src/main.rs"},
			    {"kind": ["bin"], "name": "tool", "src_path": "%1$s/app/src/bin/tool/main.rs"},
			    {"kind": ["bin"], "name": "renamed", "src_path": "%1$s/app/src/bin/file.rs"},
			    {"kind": ["lib"], "name": "app", "src_path": "%1$s/app/src/lib.rs"},
			    {"kind": ["test"], "name": "it", "src_path": "%1$s/app/tests/it.rs"}]},
			  {"name": "lib", "manifest_path": "%1$s/lib/Cargo.toml", "targets": [
			    {"kind": ["bin"], "name": "lib", "src_path": "%1$s/lib/src/main.rs"}]}
			]}""".formatted(ROOT.toString().replace("\\", "\\\\")); //$NON-NLS-1$ //$NON-NLS-2$

	@Test
	void testBinariesOfThePackageOnly() {
		Map<Path, String> binaries = CargoBinaries.binaries(METADATA, file("app/Cargo.toml")); //$NON-NLS-1$
		assertEquals(Map.of(path("app/src/main.rs"), "app", //$NON-NLS-1$ //$NON-NLS-2$
				path("app/src/bin/tool/main.rs"), "tool", //$NON-NLS-1$ //$NON-NLS-2$
				path("app/src/bin/file.rs"), "renamed"), binaries); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	void testNoBinariesForOneBinary() {
		// The other member of the workspace has binaries, but they do not count
		assertTrue(CargoBinaries.binaries(METADATA, file("lib/Cargo.toml")).isEmpty()); //$NON-NLS-1$
	}

	@Test
	void testNoBinariesForInvalidOutput() {
		assertTrue(CargoBinaries.binaries("not json {", file("app/Cargo.toml")).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
		assertTrue(CargoBinaries.binaries("[]", file("app/Cargo.toml")).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	void testBinariesWithTheSameMainFile() {
		String metadata = """
				{"packages": [{"name": "app", "manifest_path": "%1$s/app/Cargo.toml", "targets": [
				  {"kind": ["bin"], "name": "first", "src_path": "%1$s/app/src/main.rs"},
				  {"kind": ["bin"], "name": "second", "src_path": "%1$s/app/src/main.rs"}]}
				]}""".formatted(ROOT.toString().replace("\\", "\\\\")); //$NON-NLS-1$ //$NON-NLS-2$
		// Two binaries need --bin: the first one runs
		assertEquals(Map.of(path("app/src/main.rs"), "first"), //$NON-NLS-1$ //$NON-NLS-2$
				CargoBinaries.binaries(metadata, file("app/Cargo.toml"))); //$NON-NLS-1$
	}

	@Test
	void testBinTable() {
		assertTrue(CargoBinaries.hasBinTable("[package]\nname = \"a\"\n\n[[bin]]\nname = \"b\"")); //$NON-NLS-1$
		assertTrue(CargoBinaries.hasBinTable("[[ bin ]]")); //$NON-NLS-1$
		assertTrue(CargoBinaries.hasBinTable("  [[\"bin\"]]")); //$NON-NLS-1$
		assertTrue(CargoBinaries.hasBinTable("[['bin']] # tool")); //$NON-NLS-1$
		assertFalse(CargoBinaries.hasBinTable("[[bench]]\n[[binary]]\n# [[bin]]")); //$NON-NLS-1$
	}

	private static File file(String relative) {
		return ROOT.resolve(relative).toFile();
	}

	private static Path path(String relative) {
		return ROOT.resolve(relative).normalize();
	}
}
