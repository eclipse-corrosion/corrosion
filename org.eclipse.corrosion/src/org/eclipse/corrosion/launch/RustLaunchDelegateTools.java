/*********************************************************************
 * Copyright (c) 2018, 2019 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Lucas Bullen (Red Hat Inc.) - Initial implementation
 *******************************************************************************/
package org.eclipse.corrosion.launch;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

import org.eclipse.cdt.debug.core.ICDTLaunchConfigurationConstants;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.variables.IStringVariableManager;
import org.eclipse.core.variables.VariablesPlugin;
import org.eclipse.corrosion.CorrosionPlugin;
import org.eclipse.corrosion.run.CargoRunDelegate;
import org.eclipse.corrosion.test.CargoTestDelegate;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.internal.ui.DebugUIPlugin;
import org.eclipse.debug.internal.ui.launchConfigurations.LaunchHistory;
import org.eclipse.debug.ui.IDebugUIConstants;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;

@SuppressWarnings("restriction") // The launch history has no public API
public class RustLaunchDelegateTools {

	public static final String CORROSION_DEBUG_LAUNCH_CONFIG_TYPE = "org.eclipse.corrosion.debug.RustDebugDelegate"; //$NON-NLS-1$
	public static final String PROJECT_ATTRIBUTE = ICDTLaunchConfigurationConstants.ATTR_PROJECT_NAME;
	public static final String OPTIONS_ATTRIBUTE = "OPTIONS"; //$NON-NLS-1$
	public static final String ARGUMENTS_ATTRIBUTE = "ARGUMENTS"; //$NON-NLS-1$
	/**
	 * Name of the Cargo binary that the configuration runs, for example "scrambled"
	 * for <code>src/bin/scrambled.rs</code>. Empty for the configuration of the
	 * project.
	 */
	public static final String BINARY_ATTRIBUTE = "BINARY"; //$NON-NLS-1$

	private RustLaunchDelegateTools() {
		throw new IllegalStateException("Utility class"); //$NON-NLS-1$
	}

	/**
	 * Sets the project of the launch configuration, and maps the configuration to
	 * the project, so that the platform knows which project a launch uses.
	 *
	 * @param configuration the configuration to change
	 * @param projectName   the name of the project, or an empty string
	 */
	public static void setProject(ILaunchConfigurationWorkingCopy configuration, String projectName) {
		configuration.setAttribute(PROJECT_ATTRIBUTE, projectName);
		IProject project = toProject(projectName);
		configuration.setMappedResources(project == null ? null : new IResource[] { project });
	}

	/**
	 * Returns the project of the launch configuration, or {@code null} if it names
	 * no valid project. The project does not have to exist.
	 */
	public static IProject getProject(ILaunchConfiguration configuration) throws CoreException {
		return toProject(configuration.getAttribute(PROJECT_ATTRIBUTE, "")); //$NON-NLS-1$
	}

	private static IProject toProject(String projectName) {
		if (projectName == null || projectName.isBlank()
				|| !ResourcesPlugin.getWorkspace().validateName(projectName, IResource.PROJECT).isOK()) {
			return null;
		}
		return ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
	}

	/**
	 * Returns the first resource from a structured selection
	 *
	 * @param selection
	 * @return First element in the selection or null if nothing is selected
	 */
	public static IResource firstResourceFromSelection(ISelection selection) {
		if (selection instanceof IStructuredSelection structuredSelection) {
			Iterator<?> selectionIterator = structuredSelection.iterator();
			while (selectionIterator.hasNext()) {
				IResource adapted = Adapters.adapt(selectionIterator.next(), IResource.class);
				if (adapted != null) {
					return adapted;
				}
			}
		}
		return null;
	}

	/**
	 * Returns the resource that is the input of the given editor
	 *
	 * @param editor
	 * @return The resource from the editor
	 */
	public static IResource resourceFromEditor(IEditorPart editor) {
		if (editor == null) {
			return null;
		}
		IEditorInput input = editor.getEditorInput();
		return input.getAdapter(IResource.class);
	}

	/**
	 * Converts the given relative path to a workspace resource and converts it to a
	 * {@code File} with the absolute path on the file system. If file does not
	 * exist in the workspace, the returned file will be based on the given relative
	 * path.
	 *
	 * @param path to a workspace resource
	 * @return File object of the given {@code path}, with an absolute path on the
	 *         file system
	 */
	public static File convertToAbsolutePath(String path) {
		final File file = new File(path);
		if (file.isAbsolute()) {
			return file;
		}
		final IResource filePath = ResourcesPlugin.getWorkspace().getRoot().findMember(path);
		if (filePath != null && filePath.exists()) {
			return filePath.getLocation().toFile();
		}
		return file;
	}

	/**
	 * Launches the given launch configuration
	 *
	 * @param launchConfig
	 * @param mode
	 */
	public static void launch(ILaunchConfiguration launchConfig, String mode) throws CoreException {
		// Eclipse adds only saved configurations to the launch history. Without the
		// history, "Run" and "Debug" cannot launch this configuration again.
		while (launchConfig instanceof ILaunchConfigurationWorkingCopy wc) {
			if (wc.getParent() == null && wc.getOriginal() != null && !wc.isDirty()) {
				launchConfig = wc.getOriginal(); // nothing changed, do not write the file again
			} else {
				// A copy of a new copy saves only into its parent, so save again
				launchConfig = wc.doSave();
			}
		}
		if (launchConfig != null) {
			launchConfig.launch(mode, new NullProgressMonitor());
		}
	}

	/**
	 * Returns the Cargo run or Cargo test configuration of the project of the given
	 * resource that was launched last, from the history of the "Run" launch group.
	 *
	 * @param resource
	 * @return The last launched configuration, or null if there is none
	 */
	public static ILaunchConfiguration lastRunOrTestConfiguration(IResource resource) {
		if (resource == null || resource.getProject() == null) {
			return null;
		}
		String projectName = resource.getProject().getName();
		LaunchHistory history = DebugUIPlugin.getDefault().getLaunchConfigurationManager()
				.getLaunchHistory(IDebugUIConstants.ID_RUN_LAUNCH_GROUP);
		if (history == null) {
			return null;
		}
		for (ILaunchConfiguration configuration : history.getCompleteLaunchHistory()) {
			if (!configuration.exists()) {
				continue; // deleted, and the history does not know it yet
			}
			try {
				String type = configuration.getType().getIdentifier();
				if ((CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE.equals(type)
						|| CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID.equals(type))
						&& configuration.getAttribute(PROJECT_ATTRIBUTE, "").equals(projectName)) { //$NON-NLS-1$
					return configuration;
				}
			} catch (CoreException e) {
				CorrosionPlugin.logError(e);
			}
		}
		return null;
	}

	/**
	 * Finds or creates a new launch configuration that matches the given search
	 * terms
	 *
	 * @param resource
	 * @param launchConfigurationType
	 * @return The matching launch configuration or a new launch configuration
	 *         working copy or null if unable to make a new one
	 */
	public static ILaunchConfiguration getLaunchConfiguration(IResource resource, String launchConfigurationType) {
		return getLaunchConfiguration(resource, launchConfigurationType, null);
	}

	/**
	 * Finds or creates a new launch configuration for one binary of the project of
	 * the given resource
	 *
	 * @param resource
	 * @param launchConfigurationType
	 * @param binary                  the binary, see {@link #BINARY_ATTRIBUTE}, or
	 *                                <code>null</code> for the configuration of the
	 *                                project
	 * @return The matching launch configuration or a new launch configuration
	 *         working copy or null if unable to make a new one. A new working copy
	 *         has the binary.
	 */
	public static ILaunchConfiguration getLaunchConfiguration(IResource resource, String launchConfigurationType,
			String binary) {
		ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
		ILaunchConfigurationType configType = launchManager.getLaunchConfigurationType(launchConfigurationType);
		String wantedBinary = binary == null ? "" : binary; //$NON-NLS-1$
		try {
			ILaunchConfiguration anyOfProject = null;
			for (ILaunchConfiguration launchConfiguration : findLaunchConfigurations(resource,
					launchConfigurationType)) {
				// A configuration for a single test is not the configuration of the project
				if (!launchConfiguration.getAttribute(CargoTestDelegate.TEST_NAME_ATTRIBUTE, "").isEmpty()) { //$NON-NLS-1$
					continue;
				}
				if (binaryOf(launchConfiguration).equals(wantedBinary)) {
					return launchConfiguration;
				}
				if (anyOfProject == null) {
					anyOfProject = launchConfiguration;
				}
			}
			// Without a binary, as before: for example "--bin" for the only binary
			if (binary == null && anyOfProject != null) {
				return anyOfProject;
			}
			String projectName = resource.getProject().getName();
			String configName = launchManager
					.generateLaunchConfigurationName(binary == null ? projectName : projectName + " " + binary); //$NON-NLS-1$
			ILaunchConfigurationWorkingCopy wc = configType.newInstance(null, configName);
			if (binary != null) {
				wc.setAttribute(BINARY_ATTRIBUTE, binary);
			}
			return wc;
		} catch (CoreException e) {
			CorrosionPlugin.logError(e);
		}
		return null;
	}

	/**
	 * Finds the launch configurations of the given type for the project of the
	 * given resource. Launch shortcuts give these configurations to Eclipse, so
	 * that "Run" can run the last used configuration.
	 *
	 * @param resource
	 * @param launchConfigurationType
	 * @return The matching launch configurations, or an empty array if there is no
	 *         resource or no matching configuration
	 */
	public static ILaunchConfiguration[] findLaunchConfigurations(IResource resource, String launchConfigurationType) {
		if (resource == null || resource.getProject() == null) {
			return new ILaunchConfiguration[0];
		}
		ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
		ILaunchConfigurationType configType = launchManager.getLaunchConfigurationType(launchConfigurationType);
		final String projectName = resource.getProject().getName();
		List<ILaunchConfiguration> result = new ArrayList<>();
		try {
			for (ILaunchConfiguration launchConfiguration : launchManager.getLaunchConfigurations(configType)) {
				// Skip private configurations, such as the ones that debug a test program
				if (launchConfiguration.getAttribute(PROJECT_ATTRIBUTE, "").equals(projectName) //$NON-NLS-1$
						&& !launchConfiguration.getAttribute(IDebugUIConstants.ATTR_PRIVATE, false)) {
					result.add(launchConfiguration);
				}
			}
		} catch (CoreException e) {
			CorrosionPlugin.logError(e);
		}
		return result.toArray(new ILaunchConfiguration[result.size()]);
	}

	/**
	 * Finds the launch configurations of the given type for the resource, as
	 * {@link #findLaunchConfigurations(IResource, String)}. For the main file of a
	 * binary of a package with several binaries, only the configurations of that
	 * binary: the Run button launches the configuration that it gets.
	 * <p>
	 * It does not wait for Cargo: until Cargo has examined the package, it gives no
	 * configurations. Then the platform uses the launch shortcut, which waits for
	 * Cargo.
	 * </p>
	 */
	public static ILaunchConfiguration[] findBinaryLaunchConfigurations(IResource resource,
			String launchConfigurationType) {
		Optional<String> known = CargoBinaries.knownBinaryOf(resource);
		if (known.isEmpty()) {
			return new ILaunchConfiguration[0];
		}
		ILaunchConfiguration[] all = findLaunchConfigurations(resource, launchConfigurationType);
		String binary = known.get();
		if (binary.isEmpty()) {
			return all;
		}
		List<ILaunchConfiguration> result = new ArrayList<>();
		for (ILaunchConfiguration configuration : all) {
			try {
				if (binaryOf(configuration).equals(binary)) {
					result.add(configuration);
				}
			} catch (CoreException e) {
				CorrosionPlugin.logError(e);
			}
		}
		return result.toArray(new ILaunchConfiguration[result.size()]);
	}

	/**
	 * @return the binary that the configuration runs, or an empty string. Cargo Run
	 *         uses the <code>--bin</code> option, which the user can change. Other
	 *         configurations have {@link #BINARY_ATTRIBUTE}.
	 */
	private static String binaryOf(ILaunchConfiguration configuration) throws CoreException {
		if (!CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE.equals(configuration.getType().getIdentifier())) {
			return configuration.getAttribute(BINARY_ATTRIBUTE, ""); //$NON-NLS-1$
		}
		String options = configuration.getAttribute(OPTIONS_ATTRIBUTE, ""); //$NON-NLS-1$
		try {
			// As Cargo Run does before it starts Cargo
			options = performVariableSubstitution(options);
		} catch (CoreException e) {
			// An unknown variable: Cargo Run cannot start, the option text counts
		}
		return binaryOfOptions(options.trim().split("\\s+")); //$NON-NLS-1$
	}

	private static String binaryOfOptions(String[] options) {
		for (int i = 0; i < options.length; i++) {
			if (options[i].startsWith("--bin=")) { //$NON-NLS-1$
				return options[i].substring("--bin=".length()); //$NON-NLS-1$
			}
			if (options[i].equals("--bin") && i + 1 < options.length) { //$NON-NLS-1$
				return options[i + 1];
			}
		}
		return ""; //$NON-NLS-1$
	}

	public static String performVariableSubstitution(String string) throws CoreException {
		IStringVariableManager manager = VariablesPlugin.getDefault().getStringVariableManager();
		return manager.performStringSubstitution(string);
	}

	/**
	 * Opens a non blocking error dialog
	 *
	 * @param title
	 * @param message
	 */
	public static void openError(String title, String message) {
		Display.getDefault().asyncExec(() -> {
			MessageDialog dialog = new MessageDialog(PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell(),
					title, null, message, MessageDialog.ERROR, 0, IDialogConstants.OK_LABEL);
			dialog.setBlockOnOpen(false);
			dialog.open();
		});
	}
}
