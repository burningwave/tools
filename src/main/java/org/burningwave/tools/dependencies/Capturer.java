/*
 * This file is part of Burningwave Tools.
 *
 * Author: Roberto Gentili
 *
 * Hosted at: https://github.com/burningwave/tools
 *
 * --
 *
 * The MIT License (MIT)
 *
 * Copyright (c) 2021 Roberto Gentili
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
 * documentation files (the "Software"), to deal in the Software without restriction, including without
 * limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
 * the Software, and to permit persons to whom the Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT
 * LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO
 * EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN
 * AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE
 * OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.burningwave.tools.dependencies;

import static org.burningwave.core.assembler.StaticComponentContainer.BackgroundExecutor;
import static org.burningwave.core.assembler.StaticComponentContainer.Driver;
import static org.burningwave.core.assembler.StaticComponentContainer.ManagedLoggerRepository;
import static org.burningwave.core.assembler.StaticComponentContainer.Paths;
import static org.burningwave.core.assembler.StaticComponentContainer.Streams;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.burningwave.core.Component;
import org.burningwave.core.assembler.ComponentContainer;
import org.burningwave.core.assembler.ComponentSupplier;
import org.burningwave.core.classes.ByteCodeHunter;
import org.burningwave.core.classes.JavaClass;
import org.burningwave.core.concurrent.QueuedTaskExecutor;
import org.burningwave.core.concurrent.QueuedTaskExecutor.Task;
import org.burningwave.core.function.TriConsumer;
import org.burningwave.core.io.FileSystemItem;

/**
 * Captures the dependencies of an application, that is the classes and the resources that it actually uses: it runs the
 * {@code main} method of a class through a {@link Sniffer}, which loads the classes and the resources from the given
 * class paths and records each one that the application requests, and it can store them in a folder, together with a
 * script that runs the application with only those dependencies:
 * <pre>{@code
 * Capturer.Result result = Capturer.getInstance().captureAndStore(
 *     "com.example.Main",
 *     Arrays.asList(System.getProperty("java.class.path").split(File.pathSeparator)),
 *     "C:/dependencies",
 *     true,
 *     0L
 * );
 * result.waitForTaskEnding();
 * }</pre>
 * The capture runs in background: {@link Result#waitForTaskEnding()} waits for its end.
 */
public class Capturer implements Component {
	/**
	 * The folder, inside the destination of the dependencies, where the classes of Burningwave are stored.
	 */
	protected static final String BURNINGWAVE_CLASSES_RELATIVE_DESTINATION_PATH = "[org.burningwave]";
	/**
	 * The folder, inside the destination of the dependencies, where the classes of ToolFactory are stored.
	 */
	protected static final String TOOLFACTORY_CLASSES_RELATIVE_DESTINATION_PATH = "[io.github.toolfactory]";
	ByteCodeHunter byteCodeHunter;

	Capturer(ByteCodeHunter byteCodeHunter) {
		this.byteCodeHunter = byteCodeHunter;
	}

	/**
	 * Creates a capturer that uses the byte code hunter of a component supplier of Burningwave Core.
	 *
	 * @param componentSupplier the component supplier
	 * @return the new capturer
	 */
	public static Capturer create(ComponentSupplier componentSupplier) {
		return new Capturer(componentSupplier.getByteCodeHunter());
	}

	/**
	 * Returns the capturer created with the component container of Burningwave Core, see
	 * {@link ComponentContainer#getInstance()}.
	 *
	 * @return the capturer
	 */
	public static Capturer getInstance() {
		return Holder.getCapturerInstance();
	}

	/**
	 * Captures the dependencies of an application by running the {@code main} method of a class without arguments: see
	 * {@link #capture(String, String[], Collection, TriConsumer, boolean, Long)}.
	 *
	 * @param mainClassName the name of the class whose {@code main} method starts the application
	 * @param baseClassPaths the class paths from which the classes and the resources are loaded
	 * @param resourceConsumer the consumer of each class and resource found, which receives its absolute path, its path
	 * relative to its class path and its content
	 * @param includeMainClass {@code true} to include the main class among the classes found
	 * @param continueToCaptureAfterSimulatorClassEndExecutionFor the time, in milliseconds, for which the capture goes
	 * on after the {@code main} method ends, or {@code null}
	 * @return the result, which is filled while the capture goes on
	 */
	public Result capture(String mainClassName, Collection<String> baseClassPaths,
			TriConsumer<String, String, ByteBuffer> resourceConsumer, boolean includeMainClass,
			Long continueToCaptureAfterSimulatorClassEndExecutionFor) {
		return capture(mainClassName, new String[0], baseClassPaths, resourceConsumer, includeMainClass,
				continueToCaptureAfterSimulatorClassEndExecutionFor);
	}

	/**
	 * Captures the dependencies of an application. In background, it loads the main class through a {@link Sniffer}
	 * that loads the classes and the resources from the base class paths, runs its {@code main} method and records each
	 * class and each resource that the application requests, passing its content to a consumer. After the {@code main}
	 * method ends, the capture can go on for a given time, for the classes and the resources that other threads request
	 * later. When the capture is started by
	 * {@link #captureAndStore(String, String[], Collection, String, boolean, Long)}, at the end it also writes, in the
	 * folder where the dependencies are stored, see {@link Result#getStore()}, a script that runs the application;
	 * called directly, this method has no such folder and writes no script.
	 *
	 * @param mainClassName the name of the class whose {@code main} method starts the application
	 * @param mainMethodArguments the arguments of the {@code main} method
	 * @param baseClassPaths the class paths from which the classes and the resources are loaded
	 * @param resourceConsumer the consumer of each class and resource found, which receives its absolute path, its path
	 * relative to its class path and its content
	 * @param includeMainClass {@code true} to include the main class among the classes found
	 * @param continueToCaptureAfterSimulatorClassEndExecutionFor the time, in milliseconds, for which the capture goes
	 * on after the {@code main} method ends, or {@code null}
	 * @return the result, which is filled while the capture goes on
	 */
	public Result capture(String mainClassName, String[] mainMethodArguments, Collection<String> baseClassPaths,
			TriConsumer<String, String, ByteBuffer> resourceConsumer, boolean includeMainClass,
			Long continueToCaptureAfterSimulatorClassEndExecutionFor) {
		return capture(mainClassName, mainMethodArguments, baseClassPaths, resourceConsumer, includeMainClass,
				continueToCaptureAfterSimulatorClassEndExecutionFor, null);
	}

	@SuppressWarnings("resource")
	Result capture(String mainClassName, String[] mainMethodArguments, Collection<String> baseClassPaths,
			TriConsumer<String, String, ByteBuffer> resourceConsumer, boolean includeMainClass,
			Long continueToCaptureAfterSimulatorClassEndExecutionFor, String destinationPath) {
		final Result result = new Result();
		final FileSystemItem store = destinationPath != null ? FileSystemItem.ofPath(destinationPath) : null;
		result.store = store;
		Function<JavaClass, Boolean> javaClassAdder = includeMainClass ? (javaClass) -> {
			result.put(javaClass);
			return true;
		} : (javaClass) -> {
			if (!javaClass.getName().equals(mainClassName)) {
				result.put(javaClass);
				return true;
			}
			return false;
		};
		result.findingTask = BackgroundExecutor.createTask(task -> {
			Class<?> cls;
			try (Sniffer resourceSniffer = new Sniffer(null).init(false, baseClassPaths, javaClassAdder,
					fileSystemItem -> {
						result.putResource(fileSystemItem);
						return true;
					}, resourceConsumer)) {
				try {
					cls = Class.forName(mainClassName, false, resourceSniffer);
					cls.getMethod("main", String[].class).invoke(null, (Object) mainMethodArguments);
					if (continueToCaptureAfterSimulatorClassEndExecutionFor != null
							&& continueToCaptureAfterSimulatorClassEndExecutionFor > 0) {
						Thread.sleep(continueToCaptureAfterSimulatorClassEndExecutionFor);
					}
				} catch (Throwable exc) {
					Driver.throwException(exc);
				} finally {
					if (store != null) {
						createExecutor(store.getAbsolutePath(), mainClassName, mainMethodArguments,
								UUID.randomUUID().toString());
					}
				}
			}
		}).submit();
		return result;
	}

	/**
	 * Captures the dependencies of an application by running the {@code main} method of a class without arguments, and
	 * stores them in a folder: see {@link #captureAndStore(String, String[], Collection, String, boolean, Long)}.
	 *
	 * @param mainClassName the name of the class whose {@code main} method starts the application
	 * @param baseClassPaths the class paths from which the classes and the resources are loaded
	 * @param destinationPath the folder where the dependencies are stored
	 * @param includeMainClass {@code true} to include the main class among the classes found
	 * @param continueToCaptureAfterSimulatorClassEndExecutionFor the time, in milliseconds, for which the capture goes
	 * on after the {@code main} method ends, or {@code null}
	 * @return the result, whose store is the folder
	 */
	public Result captureAndStore(String mainClassName, Collection<String> baseClassPaths, String destinationPath,
			boolean includeMainClass, Long continueToCaptureAfterSimulatorClassEndExecutionFor) {
		return captureAndStore(mainClassName, new String[0], baseClassPaths, destinationPath, includeMainClass,
				continueToCaptureAfterSimulatorClassEndExecutionFor);
	}

	/**
	 * Captures the dependencies of an application, as
	 * {@link #capture(String, String[], Collection, TriConsumer, boolean, Long)} does, and stores them in a folder. The
	 * classes of Burningwave and of ToolFactory go to the folders
	 * {@link #BURNINGWAVE_CLASSES_RELATIVE_DESTINATION_PATH} and
	 * {@link #TOOLFACTORY_CLASSES_RELATIVE_DESTINATION_PATH}, the other classes and resources go to folders named after
	 * their class paths, while the ones of the JDK are not stored; the files that already exist are not overwritten. At
	 * the end, the folder also contains a script, {@code executor-<id>.cmd} on Windows and {@code executor-<id>.sh} on
	 * the other systems, that runs the application with the stored dependencies.
	 *
	 * @param mainClassName the name of the class whose {@code main} method starts the application
	 * @param mainMethodArguments the arguments of the {@code main} method
	 * @param baseClassPaths the class paths from which the classes and the resources are loaded
	 * @param destinationPath the folder where the dependencies are stored
	 * @param includeMainClass {@code true} to include the main class among the classes found
	 * @param continueToCaptureAfterSimulatorClassEndExecutionFor the time, in milliseconds, for which the capture goes
	 * on after the {@code main} method ends, or {@code null}
	 * @return the result, whose store is the folder
	 */
	public Result captureAndStore(String mainClassName, String[] mainMethodArguments, Collection<String> baseClassPaths,
			String destinationPath, boolean includeMainClass,
			Long continueToCaptureAfterSimulatorClassEndExecutionFor) {
		return capture(mainClassName, mainMethodArguments, baseClassPaths, getStoreFunction(destinationPath),
				includeMainClass, continueToCaptureAfterSimulatorClassEndExecutionFor, destinationPath);
	}

	TriConsumer<String, String, ByteBuffer> getStoreFunction(String destinationPath) {
		// Exclude the runtime jdk library
		final String javaHome = Paths.clean(System.getProperty("java.home")) + "/";
		BiPredicate<String, FileSystemItem> storePredicate = (resourceAbsolutePath,
				fileSystemItem) -> !resourceAbsolutePath.startsWith(javaHome) && !fileSystemItem.exists();
		return (resourceAbsolutePath, resourceRelativePath, resourceContent) -> {
			String finalPath;
			if (resourceRelativePath.startsWith("io/github/toolfactory")) {
				finalPath = destinationPath + "/" + TOOLFACTORY_CLASSES_RELATIVE_DESTINATION_PATH;
			} else if (resourceRelativePath.startsWith("org/burningwave")) {
				finalPath = destinationPath + "/" + BURNINGWAVE_CLASSES_RELATIVE_DESTINATION_PATH;
			} else {
				finalPath = getStoreEntryBasePath(destinationPath, resourceAbsolutePath, resourceRelativePath);
			}
			FileSystemItem fileSystemItem = FileSystemItem.ofPath(finalPath + "/" + resourceRelativePath);
			if (storePredicate.test(resourceAbsolutePath, fileSystemItem)) {
				Streams.store(fileSystemItem.getAbsolutePath(), resourceContent);
				ManagedLoggerRepository.logInfo(getClass()::getName, "Resource {} has been stored to class path {}",
						resourceRelativePath, fileSystemItem.getAbsolutePath());
			}
		};
	}

	String getStoreEntryBasePath(String storeBasePath, String itemAbsolutePath, String ItemRelativePath) {
		String finalPath = itemAbsolutePath;
		if (finalPath.chars().filter(ch -> ch == '/').count() > 1) {
			finalPath = finalPath.substring(0, finalPath.lastIndexOf(ItemRelativePath) - 1)
					.substring(finalPath.indexOf("/") + 1);
			finalPath = "[" + finalPath.replace("/", "][") + "]";
		} else {
			finalPath = finalPath.replace("/", "");
		}
		return storeBasePath + "/" + getReducedPath(finalPath);
	}

	private String getReducedPath(String path) {
		int beginIndex = path.length();
		for (int levels = 0; levels < 3 && beginIndex > 0; levels++) {
			beginIndex = path.lastIndexOf("[", beginIndex - 1);
		}
		return beginIndex > 0 ? path.substring(beginIndex) : path;
	}

	void createExecutor(String destinationPath, String mainClassName, String[] mainMethodArguments,
			String executorSuffix) {
		if (System.getProperty("os.name").toLowerCase().contains("windows")) {
			createWindowsExecutor(destinationPath, mainClassName, mainMethodArguments, executorSuffix);
		} else {
			createUnixExecutor(destinationPath, mainClassName, mainMethodArguments, executorSuffix);
		}
	}

	void createWindowsExecutor(String destinationPath, String mainClassName, String[] mainMethodArguments,
			String executorSuffix) {
		try {
			Set<String> classPathSet = FileSystemItem.ofPath(destinationPath).refresh()
					.findInChildren(FileSystemItem.Criteria.forAllFileThat(FileSystemItem::isFolder)).stream()
					.map(fileSystemItem -> fileSystemItem.getAbsolutePath().replace(destinationPath + "/", "%~dp0"))
					.collect(Collectors.toSet());
			String externalExecutorForWindows = "@echo off\n\""
					+ FileSystemItem.ofPath(System.getProperty("java.home")).getAbsolutePath()
					+ "/bin/java\" -classpath \"" + String.join(File.pathSeparator, classPathSet)
					+ "\" " + mainClassName
					+ (mainMethodArguments.length > 0
							? " " + String.join(" ",
									toDoubleQuotedStringsForStringsThatContainEmptySpace(mainMethodArguments))
							: "");
			Files.write(java.nio.file.Paths.get(destinationPath + "/executor-" + executorSuffix + ".cmd"),
					externalExecutorForWindows.getBytes());
		} catch (Throwable exc) {
			ManagedLoggerRepository.logError(getClass()::getName, "Exception occurred", exc);
		}
	}

	void createUnixExecutor(String destinationPath, String mainClassName, String[] mainMethodArguments,
			String executorSuffix) {
		try {
			Set<String> classPathSet = FileSystemItem.ofPath(destinationPath).refresh()
					.findInChildren(FileSystemItem.Criteria.forAllFileThat(FileSystemItem::isFolder)).stream()
					.map(fileSystemItem -> fileSystemItem.getAbsolutePath()).collect(Collectors.toSet());
			String externalExecutorForUnix = FileSystemItem.ofPath(System.getProperty("java.home")).getAbsolutePath()
					+ "/bin/java -classpath " + String.join(File.pathSeparator, classPathSet) + " "
					+ mainClassName
					+ (mainMethodArguments.length > 0
							? " " + String.join(" ",
									toDoubleQuotedStringsForStringsThatContainEmptySpace(mainMethodArguments))
							: "");
			Files.write(java.nio.file.Paths.get(destinationPath + "/executor-" + executorSuffix + ".sh"),
					externalExecutorForUnix.getBytes());
		} catch (Throwable exc) {
			ManagedLoggerRepository.logError(getClass()::getName, "Exception occurred", exc);
		}
	}

	String[] toDoubleQuotedStringsForStringsThatContainEmptySpace(String[] values) {
		String[] newValues = new String[values.length];
		for (int i = 0; i < values.length; i++) {
			newValues[i] = values[i].contains(" ") ? "\"" + values[i] + "\"" : values[i];
		}
		return newValues;
	}

	/**
	 * The result of a capture: the classes and the resources found so far, the task that runs the capture and the
	 * folder where the dependencies are stored. Closing it aborts the capture and releases what it found.
	 */
	public static class Result implements Component {
		QueuedTaskExecutor.Task findingTask;
		Collection<FileSystemItem> resources;
		Collection<JavaClass> javaClasses;
		FileSystemItem store;

		Result() {
			this.javaClasses = new CopyOnWriteArrayList<>();
			this.resources = new CopyOnWriteArrayList<>();
		}

		/**
		 * Adds a resource to the resources found.
		 *
		 * @param fileSystemItem the resource
		 */
		public void putResource(FileSystemItem fileSystemItem) {
			resources.add(fileSystemItem);
		}

		JavaClass put(JavaClass javaClass) {
			javaClasses.add(javaClass);
			return javaClass;
		}

		/**
		 * Returns the classes found so far.
		 *
		 * @return the classes
		 */
		public Collection<JavaClass> getJavaClasses() {
			return javaClasses;
		}

		/**
		 * Returns the resources found so far.
		 *
		 * @return the resources
		 */
		public Collection<FileSystemItem> getResources() {
			return resources;
		}

		/**
		 * Returns the first class found that matches a predicate.
		 *
		 * @param predicate the predicate
		 * @return the class, or {@code null} if no class matches
		 */
		public JavaClass getJavaClass(Predicate<JavaClass> predicate) {
			return getJavaClasses().stream().filter(predicate).findFirst().orElseGet(() -> null);
		}

		/**
		 * Returns the resources found that match a predicate.
		 *
		 * @param predicate the predicate
		 * @return the resources
		 */
		public Collection<FileSystemItem> getResources(Predicate<FileSystemItem> predicate) {
			return getResources().stream().filter(predicate).collect(Collectors.toSet());
		}

		/**
		 * Returns the task that runs the capture.
		 *
		 * @return the task
		 */
		public Task getFindingTask() {
			return this.findingTask;
		}

		/**
		 * Waits for the end of the capture.
		 */
		public void waitForTaskEnding() {
			findingTask.waitForFinish();
		}

		/**
		 * Returns the folder where the dependencies are stored.
		 *
		 * @return the folder, or {@code null} if the result does not come from a {@code captureAndStore} method
		 */
		public FileSystemItem getStore() {
			return store;
		}

		/**
		 * Aborts the capture and releases the classes and the resources found.
		 */
		@Override
		public void close() {
			findingTask.abort();
			findingTask = null;
			resources.clear();
			resources = null;
			javaClasses.clear();
			javaClasses = null;
			store = null;
		}
	}

	static class Holder {
		static final Capturer CAPTURER_INSTANCE = Capturer.create(ComponentContainer.getInstance());

		static Capturer getCapturerInstance() {
			return CAPTURER_INSTANCE;
		}
	}
}
