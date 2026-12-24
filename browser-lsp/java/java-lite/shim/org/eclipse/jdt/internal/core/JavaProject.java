package org.eclipse.jdt.internal.core;

import java.util.Map;
import org.eclipse.core.resources.IProject;

public abstract class JavaProject extends JavaElement {
	public JavaProject(IProject project, JavaModel parent) {
	}

	public abstract Map<String, String> getOptions(boolean inherit);
}
