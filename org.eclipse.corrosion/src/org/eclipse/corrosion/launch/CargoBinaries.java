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

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.corrosion.CorrosionPlugin;
import org.eclipse.corrosion.Messages;
import org.eclipse.corrosion.cargo.core.CargoTools;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Finds the binary of a Cargo package whose main file is a given file, for
 * example <code>scrambled</code> for <code>src/bin/scrambled.rs</code>. A
 * package with more than one binary needs <code>cargo run --bin</code>.
 * <p>
 * Only the package of the <code>Cargo.toml</code> of the project counts. A
 * project whose <code>Cargo.toml</code> is a virtual workspace manifest has no
 * binaries of its own.
 * </p>
 */
public final class CargoBinaries {

	private static final long TIMEOUT_SECONDS = 10;

	/**
	 * The binaries of each project, as long as the manifest and the files in
	 * <code>src/bin</code> do not change: Cargo is slow for the UI thread
	 */
	private static final Map<IProject, Binaries> CACHE = new ConcurrentHashMap<>();

	/** The projects that a background job examines now */
	private static final Set<IProject> PENDING = ConcurrentHashMap.newKeySet();

	/**
	 * The header of a <code>[[bin]]</code> table, also with spaces or quotes, for
	 * example <code>[[ "bin" ]]</code>
	 */
	private static final Pattern BIN_TABLE = Pattern.compile("^\\s*\\[\\[\\s*(bin|\"bin\"|'bin')\\s*\\]\\]", //$NON-NLS-1$
			Pattern.MULTILINE);

	/**
	 * @param state    the manifest and the files of <code>src/bin</code> that gave
	 *                 the binaries
	 * @param binaries the name of each binary, by its canonical main file; empty if
	 *                 the package has less than two binaries
	 */
	private record Binaries(String state, Map<Path, String> binaries) {
	}

	private CargoBinaries() {
	}

	/**
	 * @param resource a file, usually the file in the editor
	 * @return the name of the binary whose main file is the given file, if the
	 *         package of the project has more than one binary. Otherwise
	 *         <code>null</code>: then <code>cargo run</code> needs no
	 *         <code>--bin</code>.
	 */
	public static String binaryOf(IResource resource) {
		Lookup lookup = lookup(resource);
		if (lookup == null) {
			return null;
		}
		Binaries known = lookup.known() != null ? lookup.known() : load(lookup);
		return known == null ? null : known.binaries().get(lookup.file());
	}

	/**
	 * As {@link #binaryOf(IResource)}, but on the UI thread Cargo runs with the
	 * progress service, so that the workbench does not stop while it waits.
	 */
	public static String binaryOfWithProgress(IResource resource) {
		if (Display.getCurrent() == null || !PlatformUI.isWorkbenchRunning()) {
			return binaryOf(resource);
		}
		String[] binary = new String[1];
		try {
			PlatformUI.getWorkbench().getProgressService().busyCursorWhile(_ -> binary[0] = binaryOf(resource));
		} catch (InvocationTargetException e) {
			CorrosionPlugin.logError(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return binary[0];
	}

	/**
	 * As {@link #binaryOf(IResource)}, but does not wait for Cargo. For example the
	 * Run button and the context menus, which must answer fast, use it.
	 *
	 * @return the name of the binary, an empty string if the file is not the main
	 *         file of a binary of a package with several binaries, or an empty
	 *         {@link Optional} if Cargo did not examine the package yet: then a
	 *         background job examines it
	 */
	public static Optional<String> knownBinaryOf(IResource resource) {
		Lookup lookup = lookup(resource);
		if (lookup == null) {
			return Optional.of(""); //$NON-NLS-1$
		}
		if (lookup.known() != null) {
			return Optional.of(lookup.known().binaries().getOrDefault(lookup.file(), "")); //$NON-NLS-1$
		}
		if (!canHaveSeveralBinaries(lookup.project(), lookup.manifest())) {
			// Cargo does not run
			return Optional.of(load(lookup).binaries().getOrDefault(lookup.file(), "")); //$NON-NLS-1$
		}
		if (PENDING.add(lookup.project())) {
			Job job = Job.create(NLS.bind(Messages.CargoBinaries_findBinaries, lookup.project().getName()), _ -> {
				try {
					load(lookup);
				} finally {
					PENDING.remove(lookup.project());
				}
			});
			job.setSystem(true);
			job.schedule();
		}
		return Optional.empty();
	}

	/**
	 * @param file  the canonical path of the file
	 * @param known the binaries that are still correct, or <code>null</code>
	 */
	private record Lookup(IProject project, IFile manifest, String state, Path file, Binaries known) {
	}

	private static Lookup lookup(IResource resource) {
		if (!(resource instanceof IFile file) || !"rs".equals(file.getFileExtension()) //$NON-NLS-1$
				|| file.getLocation() == null) {
			return null;
		}
		IProject project = file.getProject();
		IFile manifest = project.getFile("Cargo.toml"); //$NON-NLS-1$
		if (!manifest.exists() || manifest.getLocation() == null || project.getLocation() == null) {
			return null;
		}
		String state = state(project, manifest);
		Binaries known = CACHE.get(project);
		return new Lookup(project, manifest, state, canonical(file.getLocation().toFile().toPath()),
				known != null && known.state().equals(state) ? known : null);
	}

	/**
	 * @return the binaries, which are also kept for later, or <code>null</code> if
	 *         Cargo fails: then the next lookup tries again
	 */
	private static Binaries load(Lookup lookup) {
		Map<Path, String> binaries = binaries(lookup.project(), lookup.manifest());
		if (binaries == null) {
			return null;
		}
		Binaries known = new Binaries(lookup.state(), binaries);
		CACHE.put(lookup.project(), known);
		return known;
	}

	/**
	 * @return text that changes when the project moves, when the manifest changes,
	 *         when <code>src/main.rs</code> is added or removed, or when a file is
	 *         added to or removed from <code>src/bin</code>
	 */
	private static String state(IProject project, IFile manifest) {
		StringBuilder state = new StringBuilder().append(project.getLocation()).append(' ')
				.append(manifest.getModificationStamp()).append(' ').append(manifest.getLocalTimeStamp()).append(' ')
				.append(project.getFile("src/main.rs").exists()); //$NON-NLS-1$
		IFolder bin = project.getFolder("src/bin"); //$NON-NLS-1$
		if (bin.exists()) {
			TreeSet<String> paths = new TreeSet<>();
			addPaths(bin, paths);
			paths.forEach(path -> state.append(' ').append(path));
		}
		return state.toString();
	}

	private static void addPaths(IContainer container, TreeSet<String> paths) {
		try {
			for (IResource member : container.members()) {
				paths.add(member.getProjectRelativePath().toString());
				if (member instanceof IFolder folder) {
					addPaths(folder, paths);
				}
			}
		} catch (CoreException e) {
			CorrosionPlugin.logError(e);
		}
	}

	/**
	 * @return the binaries, or <code>null</code> if Cargo fails
	 */
	private static Map<Path, String> binaries(IProject project, IFile manifest) {
		if (!canHaveSeveralBinaries(project, manifest)) {
			return Map.of(); // do not start Cargo for the usual package with one binary
		}
		File manifestFile = manifest.getLocation().toFile();
		String metadata = metadata(manifestFile, project.getLocation().toFile());
		return metadata == null ? null : binaries(metadata, manifestFile);
	}

	/**
	 * Cargo finds more binaries in <code>src/bin</code> and in the
	 * <code>[[bin]]</code> sections of the manifest
	 */
	private static boolean canHaveSeveralBinaries(IProject project, IFile manifest) {
		if (project.getFolder("src/bin").exists()) { //$NON-NLS-1$
			return true;
		}
		try {
			return hasBinTable(Files.readString(manifest.getLocation().toFile().toPath(), StandardCharsets.UTF_8));
		} catch (IOException e) {
			CorrosionPlugin.logError(e);
			return false;
		}
	}

	/**
	 * @return whether the manifest has a <code>[[bin]]</code> table
	 */
	static boolean hasBinTable(String manifest) {
		return BIN_TABLE.matcher(manifest).find();
	}

	/**
	 * @param metadata the output of <code>cargo metadata</code>
	 * @param manifest the manifest of the package
	 * @return the name of each binary of the package, by its canonical main file,
	 *         or an empty map if the package has less than two binaries
	 */
	static Map<Path, String> binaries(String metadata, File manifest) {
		JsonElement root;
		try {
			root = JsonParser.parseString(metadata);
		} catch (JsonParseException e) {
			CorrosionPlugin.logError(e);
			return Map.of();
		}
		if (!(root instanceof JsonObject object) || !(object.get("packages") instanceof JsonArray packages)) { //$NON-NLS-1$
			return Map.of();
		}
		Path wantedManifest = canonical(manifest.toPath());
		Map<Path, String> binaries = new HashMap<>();
		int count = 0;
		for (JsonElement packageElement : packages) {
			// In a workspace, Cargo lists all members: only the package counts
			if (!(packageElement instanceof JsonObject cargoPackage)
					|| !wantedManifest.equals(pathOf(cargoPackage.get("manifest_path"))) //$NON-NLS-1$
					|| !(cargoPackage.get("targets") instanceof JsonArray targets)) { //$NON-NLS-1$
				continue;
			}
			for (JsonElement targetElement : targets) {
				Path source = targetElement instanceof JsonObject target && isBinary(target)
						? pathOf(target.get("src_path")) //$NON-NLS-1$
						: null;
				if (source != null) {
					count++;
					// Several binaries can have the same main file: the first one runs
					binaries.putIfAbsent(source, ((JsonObject) targetElement).get("name").getAsString()); //$NON-NLS-1$
				}
			}
		}
		return count > 1 ? binaries : Map.of();
	}

	private static Path pathOf(JsonElement element) {
		return element != null && element.isJsonPrimitive() ? canonical(Path.of(element.getAsString())) : null;
	}

	private static boolean isBinary(JsonObject target) {
		if (!(target.get("kind") instanceof JsonArray kinds) || target.get("name") == null) { //$NON-NLS-1$ //$NON-NLS-2$
			return false;
		}
		for (JsonElement kind : kinds) {
			if (kind.isJsonPrimitive() && "bin".equals(kind.getAsString())) { //$NON-NLS-1$
				return true;
			}
		}
		return false;
	}

	private static Path canonical(Path path) {
		try {
			return path.toRealPath();
		} catch (IOException e) {
			return path.toAbsolutePath().normalize();
		}
	}

	/**
	 * @return the output of <code>cargo metadata --no-deps</code>, or
	 *         <code>null</code> if Cargo fails. Without the dependencies, Cargo
	 *         needs no network and answers fast.
	 */
	private static String metadata(File manifest, File directory) {
		Path output = null;
		try {
			// A file, not a pipe: reading a pipe would wait without the time limit
			output = Files.createTempFile("corrosion-metadata", ".json"); //$NON-NLS-1$ //$NON-NLS-2$
			Process process = new ProcessBuilder(CargoTools.getCargoCommand(), "metadata", "--no-deps", //$NON-NLS-1$ //$NON-NLS-2$
					"--format-version", "1", "--manifest-path", manifest.getAbsolutePath()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					.directory(directory).redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(output.toFile())
					.start();
			if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
				// Let the process end, so that it no longer holds the file open
				process.destroyForcibly().waitFor(1, TimeUnit.SECONDS);
				return null;
			}
			return process.exitValue() == 0 ? Files.readString(output, StandardCharsets.UTF_8) : null;
		} catch (IOException e) {
			CorrosionPlugin.logError(e);
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		} finally {
			if (output != null) {
				output.toFile().delete();
			}
		}
	}

	/**
	 * @return the default path of the executable of the binary, relative to the
	 *         workspace, as {@link org.eclipse.corrosion.debug.RustDebugDelegate}
	 *         uses it, for example <code>lab9/target/debug/scrambled</code>
	 */
	public static String executablePath(IProject project, String binary) {
		String path = project.getFullPath().append("target").append("debug").append(binary).makeRelative() //$NON-NLS-1$ //$NON-NLS-2$
				.toString();
		return Platform.OS_WIN32.equals(Platform.getOS()) ? path + ".exe" : path; //$NON-NLS-1$
	}
}
