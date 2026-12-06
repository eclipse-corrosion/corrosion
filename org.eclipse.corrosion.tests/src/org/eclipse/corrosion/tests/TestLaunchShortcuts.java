/*********************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.corrosion.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Optional;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.eclipse.cdt.debug.core.ICDTLaunchConfigurationConstants;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.variables.IStringVariableManager;
import org.eclipse.core.variables.IValueVariable;
import org.eclipse.core.variables.VariablesPlugin;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.expressions.EvaluationContext;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.corrosion.debug.RustDebugDelegate;
import org.eclipse.corrosion.launch.CargoBinaries;
import org.eclipse.corrosion.launch.RustLaunchDelegateTools;
import org.eclipse.corrosion.launch.SingleTestLaunchShortcut;
import org.eclipse.corrosion.launch.TestAtCursor;
import org.eclipse.corrosion.run.CargoRunDelegate;
import org.eclipse.corrosion.test.CargoTestDelegate;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.Launch;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.debug.internal.ui.DebugUIPlugin;
import org.eclipse.debug.internal.ui.launchConfigurations.LaunchShortcutExtension;
import org.eclipse.debug.ui.IDebugUIConstants;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.widgets.Display;
import org.eclipse.unittest.model.ITestElement;
import org.eclipse.unittest.model.ITestRunSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests how the Rust launch shortcuts give their launch configurations to
 * Eclipse, so that "Run" (Ctrl+F11) and "Debug" (F11) launch the last used
 * configuration.
 */
@SuppressWarnings("restriction")
class TestLaunchShortcuts extends AbstractCorrosionTest {

	/** A package with the binaries "two_binaries" (src/main.rs) and "other" */
	private static final String TWO_BINARIES_PROJECT_NAME = "two_binaries"; //$NON-NLS-1$

	private final List<ILaunchConfiguration> configurations = new ArrayList<>();
	private final List<ILaunch> launches = new ArrayList<>();

	@AfterEach
	void deleteConfigurations() throws CoreException {
		ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
		for (ILaunch launch : launchManager.getLaunches()) {
			if (launches.contains(launch) || configurations.contains(launch.getLaunchConfiguration())) {
				launchManager.removeLaunch(launch);
			}
		}
		for (ILaunchConfiguration configuration : configurations) {
			configuration.delete();
		}
	}

	@Test
	void testShortcutGivesConfigurationsOfSelectedProjectOnly() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		ILaunchConfiguration config = save(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, project.getName(), false);
		save(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "otherProject", false); //$NON-NLS-1$
		save(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, project.getName(), true); // private

		assertArrayEquals(new ILaunchConfiguration[] { config },
				new CargoRunDelegate().getLaunchConfigurations(new StructuredSelection(project)));
		// A file of the project gives the configurations of its project
		assertArrayEquals(new ILaunchConfiguration[] { config }, new CargoRunDelegate()
				.getLaunchConfigurations(new StructuredSelection(project.getFile("src/main.rs")))); //$NON-NLS-1$
		assertEquals(0, new CargoRunDelegate().getLaunchConfigurations(StructuredSelection.EMPTY).length);
	}

	@Test
	void testEachShortcutGivesItsOwnType() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		ILaunchConfiguration run = save(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, project.getName(), false);
		ILaunchConfiguration test = save(CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID, project.getName(), false);
		ILaunchConfiguration debug = save(RustLaunchDelegateTools.CORROSION_DEBUG_LAUNCH_CONFIG_TYPE, project.getName(),
				false);
		StructuredSelection selection = new StructuredSelection(project);

		assertArrayEquals(new ILaunchConfiguration[] { run },
				new CargoRunDelegate().getLaunchConfigurations(selection));
		assertArrayEquals(new ILaunchConfiguration[] { test },
				new CargoTestDelegate().getLaunchConfigurations(selection));
		assertArrayEquals(new ILaunchConfiguration[] { debug },
				new RustDebugDelegate().getLaunchConfigurations(selection));
	}

	@Test
	void testLaunchSavesTheConfiguration() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
		ILaunchConfigurationWorkingCopy wc = launchManager
				.getLaunchConfigurationType(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE)
				.newInstance(null, launchManager.generateLaunchConfigurationName(getClass().getSimpleName()));
		wc.setAttribute(RustLaunchDelegateTools.PROJECT_ATTRIBUTE, project.getName());

		RustLaunchDelegateTools.launch(wc, ILaunchManager.RUN_MODE);

		// Eclipse adds only saved configurations to the launch history
		ILaunchConfiguration[] saved = RustLaunchDelegateTools.findLaunchConfigurations(project,
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE);
		configurations.addAll(Arrays.asList(saved));
		assertEquals(1, saved.length);
		assertEquals(wc.getName(), saved[0].getName());
		assertFalse(saved[0].isWorkingCopy());
		waitForLaunchEnd(saved[0]);
	}

	@Test
	void testTestShortcutSavesNewConfiguration() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);

		// The test shortcut launches a copy of a new working copy
		new CargoTestDelegate().launch(new StructuredSelection(project), ILaunchManager.RUN_MODE);

		ILaunchConfiguration[] saved = RustLaunchDelegateTools.findLaunchConfigurations(project,
				CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID);
		configurations.addAll(Arrays.asList(saved));
		assertEquals(1, saved.length);
		assertFalse(saved[0].isWorkingCopy());
		waitForLaunchEnd(saved[0]);
	}

	@Test
	void testBinaryOfFile() throws IOException, CoreException {
		IProject twoBinaries = getProject(TWO_BINARIES_PROJECT_NAME);
		assertEquals("two_binaries", CargoBinaries.binaryOf(twoBinaries.getFile("src/main.rs"))); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("other", CargoBinaries.binaryOf(twoBinaries.getFile("src/bin/other.rs"))); //$NON-NLS-1$ //$NON-NLS-2$
		assertNull(CargoBinaries.binaryOf(twoBinaries.getFile("Cargo.toml"))); //$NON-NLS-1$
		assertNull(CargoBinaries.binaryOf(twoBinaries));
		// One binary: "cargo run" needs no --bin
		assertNull(CargoBinaries.binaryOf(getProject(BASIC_PROJECT_NAME).getFile("src/main.rs"))); //$NON-NLS-1$
	}

	@Test
	void testRunShortcutRunsTheBinaryOfTheFile() throws IOException, CoreException {
		IProject project = getProject(TWO_BINARIES_PROJECT_NAME);
		IResource other = project.getFile("src/bin/other.rs"); //$NON-NLS-1$

		new CargoRunDelegate().launch(new StructuredSelection(other), ILaunchManager.RUN_MODE);

		ILaunchConfiguration[] saved = RustLaunchDelegateTools.findLaunchConfigurations(project,
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE);
		configurations.addAll(Arrays.asList(saved));
		assertEquals(1, saved.length);
		ILaunchConfiguration config = saved[0];
		IProcess process;
		try {
			assertEquals("other", config.getAttribute(RustLaunchDelegateTools.BINARY_ATTRIBUTE, "")); //$NON-NLS-1$ //$NON-NLS-2$
			assertEquals("--bin other", config.getAttribute(RustLaunchDelegateTools.OPTIONS_ATTRIBUTE, "")); //$NON-NLS-1$ //$NON-NLS-2$
			assertEquals(project.getName() + " other", config.getName()); //$NON-NLS-1$
		} finally {
			// Lets "cargo" end before the project is deleted
			process = endedProcess(config);
		}
		// Without --bin, Cargo ends with an error
		assertTrue(process.getAttribute(IProcess.ATTR_CMDLINE).contains(" run --bin other "), //$NON-NLS-1$
				process.getAttribute(IProcess.ATTR_CMDLINE));
		assertEquals(0, process.getExitValue());

		// The same file gives the same configuration again
		assertEquals(config, RustLaunchDelegateTools.getLaunchConfiguration(other,
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "other")); //$NON-NLS-1$
		// The main file is another binary, with another configuration
		IResource mainFile = project.getFile("src/main.rs"); //$NON-NLS-1$
		ILaunchConfiguration main = RustLaunchDelegateTools.getLaunchConfiguration(mainFile,
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "two_binaries"); //$NON-NLS-1$
		assertTrue(main.isWorkingCopy(), "a new configuration for the main binary is expected"); //$NON-NLS-1$
		// The Run button launches what the shortcut gives: only the configuration of
		// the binary
		assertArrayEquals(new ILaunchConfiguration[] { config },
				new CargoRunDelegate().getLaunchConfigurations(new StructuredSelection(other)));
		assertEquals(0, new CargoRunDelegate().getLaunchConfigurations(new StructuredSelection(mainFile)).length);
		// A file that is not the main file of a binary gives all configurations
		assertArrayEquals(new ILaunchConfiguration[] { config },
				new CargoRunDelegate().getLaunchConfigurations(new StructuredSelection(project)));
		// Without a binary, as before: any configuration of the project
		assertEquals(config,
				RustLaunchDelegateTools.getLaunchConfiguration(project, CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE));
	}

	@Test
	void testBinOptionDecidesTheBinaryOfCargoRun() throws IOException, CoreException {
		IProject project = getProject(TWO_BINARIES_PROJECT_NAME);
		ILaunchConfigurationWorkingCopy wc = DebugPlugin.getDefault().getLaunchManager()
				.getLaunchConfigurationType(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE)
				.newInstance(null, getClass().getSimpleName());
		RustLaunchDelegateTools.setProject(wc, project.getName());
		// Made for "other", then the user changed the option
		wc.setAttribute(RustLaunchDelegateTools.BINARY_ATTRIBUTE, "other"); //$NON-NLS-1$
		wc.setAttribute(RustLaunchDelegateTools.OPTIONS_ATTRIBUTE, "--bin=two_binaries"); //$NON-NLS-1$
		ILaunchConfiguration edited = wc.doSave();
		configurations.add(edited);

		assertEquals(edited, RustLaunchDelegateTools.getLaunchConfiguration(project.getFile("src/main.rs"), //$NON-NLS-1$
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "two_binaries")); //$NON-NLS-1$
		assertTrue(RustLaunchDelegateTools.getLaunchConfiguration(project.getFile("src/bin/other.rs"), //$NON-NLS-1$
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "other").isWorkingCopy()); //$NON-NLS-1$
	}

	@Test
	void testAddedMainFileIsANewBinary() throws IOException, CoreException {
		IProject project = getProject(TWO_BINARIES_PROJECT_NAME);
		IFile main = project.getFile("src/main.rs"); //$NON-NLS-1$
		IFile other = project.getFile("src/bin/other.rs"); //$NON-NLS-1$
		assertEquals("other", CargoBinaries.binaryOf(other)); //$NON-NLS-1$
		byte[] content = main.readAllBytes();
		main.delete(true, null);
		assertNull(CargoBinaries.binaryOf(other), "one binary needs no --bin"); //$NON-NLS-1$
		// Cargo.toml does not change, but there are two binaries again
		main.create(content, true, false, null);
		assertEquals("other", CargoBinaries.binaryOf(other)); //$NON-NLS-1$
	}

	@Test
	void testKnownBinaryDoesNotWaitForCargo() throws IOException, CoreException {
		IFile other = getProject(TWO_BINARIES_PROJECT_NAME).getFile("src/bin/other.rs"); //$NON-NLS-1$
		// The first call can give null, and a background job asks Cargo
		waitUntil(Display.getDefault(), Duration.ofSeconds(60), () -> CargoBinaries.knownBinaryOf(other).isPresent());
		assertEquals(Optional.of("other"), CargoBinaries.knownBinaryOf(other)); //$NON-NLS-1$
		// A package with one binary needs no Cargo, so the answer comes at once
		assertEquals(Optional.of(""), //$NON-NLS-1$
				CargoBinaries.knownBinaryOf(getProject(BASIC_PROJECT_NAME).getFile("src/main.rs"))); //$NON-NLS-1$
	}

	@Test
	void testBinOptionWithVariable() throws IOException, CoreException {
		IProject project = getProject(TWO_BINARIES_PROJECT_NAME);
		IStringVariableManager variables = VariablesPlugin.getDefault().getStringVariableManager();
		IValueVariable variable = variables.newValueVariable("corrosion_test_binary", null, true, "other"); //$NON-NLS-1$ //$NON-NLS-2$
		variables.addVariables(new IValueVariable[] { variable });
		try {
			ILaunchConfigurationWorkingCopy wc = DebugPlugin.getDefault().getLaunchManager()
					.getLaunchConfigurationType(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE)
					.newInstance(null, getClass().getSimpleName());
			RustLaunchDelegateTools.setProject(wc, project.getName());
			wc.setAttribute(RustLaunchDelegateTools.OPTIONS_ATTRIBUTE, "--bin ${corrosion_test_binary}"); //$NON-NLS-1$
			ILaunchConfiguration withVariable = wc.doSave();
			configurations.add(withVariable);

			assertEquals(withVariable, RustLaunchDelegateTools.getLaunchConfiguration(
					project.getFile("src/bin/other.rs"), CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "other")); //$NON-NLS-1$ //$NON-NLS-2$
		} finally {
			variables.removeVariables(new IValueVariable[] { variable });
		}
	}

	@Test
	void testConfigurationWithBinOptionIsUsedForTheBinary() throws IOException, CoreException {
		IProject project = getProject(TWO_BINARIES_PROJECT_NAME);
		ILaunchConfigurationWorkingCopy wc = DebugPlugin.getDefault().getLaunchManager()
				.getLaunchConfigurationType(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE)
				.newInstance(null, getClass().getSimpleName());
		RustLaunchDelegateTools.setProject(wc, project.getName());
		// Made before configurations had a binary
		wc.setAttribute(RustLaunchDelegateTools.OPTIONS_ATTRIBUTE, "--release --bin other"); //$NON-NLS-1$
		ILaunchConfiguration old = wc.doSave();
		configurations.add(old);

		assertEquals(old, RustLaunchDelegateTools.getLaunchConfiguration(project.getFile("src/bin/other.rs"), //$NON-NLS-1$
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "other")); //$NON-NLS-1$
		assertTrue(RustLaunchDelegateTools.getLaunchConfiguration(project.getFile("src/main.rs"), //$NON-NLS-1$
				CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, "two_binaries").isWorkingCopy()); //$NON-NLS-1$
	}

	@Test
	void testDebugConfigurationOfBinary() throws IOException, CoreException {
		IProject project = getProject(TWO_BINARIES_PROJECT_NAME);
		ILaunchConfiguration config = RustDebugDelegate.getLaunchConfiguration(project.getFile("src/bin/other.rs")); //$NON-NLS-1$
		assertTrue(config.isWorkingCopy());
		assertEquals("other", config.getAttribute(RustLaunchDelegateTools.BINARY_ATTRIBUTE, "")); //$NON-NLS-1$ //$NON-NLS-2$
		String program = config.getAttribute(ICDTLaunchConfigurationConstants.ATTR_PROGRAM_NAME, ""); //$NON-NLS-1$
		assertTrue(program.equals(project.getName() + "/target/debug/other") //$NON-NLS-1$
				|| program.equals(project.getName() + "/target/debug/other.exe"), program); //$NON-NLS-1$
	}

	/** Waits for the end of the process of a launch of the configuration */
	private static IProcess endedProcess(ILaunchConfiguration config) throws DebugException {
		ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
		IProcess[] ended = new IProcess[1];
		waitUntil(Display.getDefault(), Duration.ofSeconds(120), () -> {
			for (ILaunch launch : launchManager.getLaunches()) {
				if (config.equals(launch.getLaunchConfiguration()) && launch.getProcesses().length > 0
						&& launch.getProcesses()[0].isTerminated()) {
					ended[0] = launch.getProcesses()[0];
					return true;
				}
			}
			return false;
		});
		assertNotNull(ended[0], "the launch has not ended"); //$NON-NLS-1$
		return ended[0];
	}

	/** Lets "cargo" end before the project is deleted */
	private static void waitForLaunchEnd(ILaunchConfiguration config) {
		ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
		waitUntil(Display.getDefault(), Duration.ofSeconds(60), () -> Arrays.stream(launchManager.getLaunches())
				.filter(launch -> config.equals(launch.getLaunchConfiguration())).allMatch(ILaunch::isTerminated));
	}

	@Test
	void testProjectTestConfigurationIsNotASingleTestConfiguration() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		ILaunchConfiguration singleTest = CargoTestDelegate.getSingleTestConfiguration(project,
				new TestAtCursor("tests::it_works", "--lib", "--exact")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		configurations.add(singleTest);

		ILaunchConfiguration forProject = RustLaunchDelegateTools.getLaunchConfiguration(project,
				CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID);
		assertTrue(forProject.isWorkingCopy(), "a new configuration for all tests is expected"); //$NON-NLS-1$

		ILaunchConfiguration allTests = save(CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID, project.getName(),
				false);
		assertEquals(allTests, RustLaunchDelegateTools.getLaunchConfiguration(project,
				CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID));
	}

	@Test
	void testSingleTestConfiguration() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		TestAtCursor test = new TestAtCursor("tests::it_works", "--package basic --lib", "--exact"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		ILaunchConfiguration config = CargoTestDelegate.getSingleTestConfiguration(project, test);
		configurations.add(config);

		assertFalse(config.isWorkingCopy(), "the configuration must be saved for the launch history"); //$NON-NLS-1$
		assertEquals(project.getName(), config.getAttribute(RustLaunchDelegateTools.PROJECT_ATTRIBUTE, "")); //$NON-NLS-1$
		assertEquals("tests::it_works", config.getAttribute(CargoTestDelegate.TEST_NAME_ATTRIBUTE, "")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("--package basic --lib", config.getAttribute(RustLaunchDelegateTools.OPTIONS_ATTRIBUTE, "")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("--exact", config.getAttribute(RustLaunchDelegateTools.ARGUMENTS_ATTRIBUTE, "")); //$NON-NLS-1$ //$NON-NLS-2$
		assertFalse(config.getName().contains("::"), "\"::\" is not permitted in a configuration name"); //$NON-NLS-1$ //$NON-NLS-2$

		// The same test gives the same configuration
		assertEquals(config, CargoTestDelegate.getSingleTestConfiguration(project, test));

		// Other arguments, for example without --exact, give a different configuration
		ILaunchConfiguration other = CargoTestDelegate.getSingleTestConfiguration(project,
				new TestAtCursor("tests::it_works", "--package basic --lib", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		configurations.add(other);
		assertFalse(config.equals(other));
		assertEquals("", other.getAttribute(RustLaunchDelegateTools.ARGUMENTS_ATTRIBUTE, "x")); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	void testDebugShortcutDebugsProgramIfNoTestRanLast() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		ILaunchConfiguration debugConfig = save(RustLaunchDelegateTools.CORROSION_DEBUG_LAUNCH_CONFIG_TYPE,
				project.getName(), false);
		ILaunchConfiguration runConfig = save(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, project.getName(), false);
		addToLaunchHistory(runConfig);

		assertArrayEquals(new ILaunchConfiguration[] { debugConfig },
				new RustDebugDelegate().getLaunchConfigurations(new StructuredSelection(project)));
	}

	@Test
	void testDebugShortcutDebugsTestIfTestRanLast() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		save(RustLaunchDelegateTools.CORROSION_DEBUG_LAUNCH_CONFIG_TYPE, project.getName(), false);
		ILaunchConfiguration runConfig = save(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, project.getName(), false);
		ILaunchConfiguration testConfig = save(CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID, project.getName(),
				false);
		addToLaunchHistory(runConfig);
		addToLaunchHistory(testConfig);

		assertEquals(testConfig, RustLaunchDelegateTools.lastRunOrTestConfiguration(project));
		assertArrayEquals(new ILaunchConfiguration[] { testConfig },
				new RustDebugDelegate().getLaunchConfigurations(new StructuredSelection(project)));
	}

	@Test
	void testSingleTestShortcutIsOnlyForRustFiles() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		LaunchShortcutExtension shortcut = shortcut("org.eclipse.corrosion.test.singleTestShortcut"); //$NON-NLS-1$
		assertEquals(Set.of(ILaunchManager.RUN_MODE, ILaunchManager.DEBUG_MODE), shortcut.getModes());
		assertTrue(isEnabled(shortcut, project.getFile("src/main.rs"))); //$NON-NLS-1$
		assertFalse(isEnabled(shortcut, project.getFile("Cargo.toml"))); //$NON-NLS-1$
		assertFalse(isEnabled(shortcut, project));
		// No configurations, so that "Run" (Ctrl+F11) does not ask rust-analyzer
		assertEquals(0, new SingleTestLaunchShortcut()
				.getLaunchConfigurations(new StructuredSelection(project.getFile("src/main.rs"))).length); //$NON-NLS-1$
	}

	@Test
	void testCargoTestShortcutCanDebug() {
		assertTrue(shortcut("org.eclipse.corrosion.test.Shortcut").getModes().contains(ILaunchManager.DEBUG_MODE)); //$NON-NLS-1$
	}

	private static LaunchShortcutExtension shortcut(String id) {
		return DebugUIPlugin.getDefault().getLaunchConfigurationManager().getLaunchShortcuts().stream()
				.filter(shortcut -> id.equals(shortcut.getId())).findFirst().orElseThrow();
	}

	/** Evaluates the enablement of the Run As menu for the resource */
	private static boolean isEnabled(LaunchShortcutExtension shortcut, IResource resource) throws CoreException {
		EvaluationContext context = new EvaluationContext(null, List.of(resource));
		context.addVariable("selection", List.of(resource)); //$NON-NLS-1$
		return shortcut.evalEnablementExpression(context, shortcut.getContextualLaunchEnablementExpression());
	}

	@Test
	void testUnitTestViewElementGivesCargoProject() throws IOException, CoreException {
		IProject project = getProject(BASIC_PROJECT_NAME);
		ILaunchConfiguration testConfig = save(CargoTestDelegate.CARGO_TEST_LAUNCH_CONFIG_TYPE_ID, project.getName(),
				false);
		assertEquals(project, Adapters.adapt(testElement(testConfig), IResource.class));

		// The adapter is only for Cargo tests
		ILaunchConfiguration runConfig = save(CargoRunDelegate.CARGO_RUN_LAUNCH_CONFIG_TYPE, project.getName(), false);
		assertNull(Adapters.adapt(testElement(runConfig), IResource.class));
	}

	private ILaunchConfiguration save(String type, String projectName, boolean isPrivate) throws CoreException {
		ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
		ILaunchConfigurationWorkingCopy wc = launchManager.getLaunchConfigurationType(type).newInstance(null,
				launchManager.generateLaunchConfigurationName(getClass().getSimpleName()));
		wc.setAttribute(RustLaunchDelegateTools.PROJECT_ATTRIBUTE, projectName);
		if (isPrivate) {
			wc.setAttribute(IDebugUIConstants.ATTR_PRIVATE, true);
		}
		ILaunchConfiguration config = wc.doSave();
		configurations.add(config);
		return config;
	}

	/**
	 * Adds a launch of the configuration to the launch manager without a process.
	 * The launch history of the "Run" group then has the configuration first.
	 */
	private void addToLaunchHistory(ILaunchConfiguration config) {
		// Make sure that the launch history exists and listens to launches
		DebugUIPlugin.getDefault().getLaunchConfigurationManager()
				.getLaunchHistory(IDebugUIConstants.ID_RUN_LAUNCH_GROUP);
		ILaunch launch = new Launch(config, ILaunchManager.RUN_MODE, null);
		launches.add(launch);
		DebugPlugin.getDefault().getLaunchManager().addLaunch(launch);
		waitUntil(Display.getDefault(), Duration.ofSeconds(5),
				() -> config.equals(DebugUIPlugin.getDefault().getLaunchConfigurationManager()
						.getLaunchHistory(IDebugUIConstants.ID_RUN_LAUNCH_GROUP).getRecentLaunch()));
	}

	/** A test of the unit test view, with a test run of the configuration */
	private static ITestElement testElement(ILaunchConfiguration config) {
		ILaunch launch = new Launch(config, ILaunchManager.RUN_MODE, null);
		Object[] session = new Object[1];
		session[0] = Proxy.newProxyInstance(TestLaunchShortcuts.class.getClassLoader(),
				new Class<?>[] { ITestRunSession.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getLaunch" -> launch; //$NON-NLS-1$
				case "getTestRunSession" -> session[0]; //$NON-NLS-1$
				case "hashCode" -> System.identityHashCode(proxy); //$NON-NLS-1$
				case "equals" -> proxy == args[0]; //$NON-NLS-1$
				case "toString" -> "test run of " + config.getName(); //$NON-NLS-1$ //$NON-NLS-2$
				default -> null;
				});
		return (ITestElement) session[0];
	}
}
