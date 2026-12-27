/*******************************************************************************
 * Copyright (c) 2008, 2013 Oracle. All rights reserved.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0, which accompanies this distribution
 * and is available at https://www.eclipse.org/legal/epl-2.0/.
 *
 * Contributors:
 *     Oracle - initial API and implementation
 ******************************************************************************/
package org.eclipse.jpt.jpa.eclipselink.core.internal.ddlgen;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Properties;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.IRuntimeClasspathEntry;
import org.eclipse.jpt.common.core.internal.gen.AbstractJptGenerator;
import org.eclipse.jpt.common.core.internal.utility.JavaProjectTools;
import org.eclipse.jpt.common.core.resource.xml.JptXmlResource;
import org.eclipse.jpt.jpa.core.JpaPlatform;
import org.eclipse.jpt.jpa.core.JpaProject;
import org.eclipse.jpt.jpa.core.context.persistence.PersistenceXmlEnumValue;
import org.eclipse.jpt.jpa.db.ConnectionProfile;
import org.eclipse.jpt.jpa.eclipselink.core.JptJpaEclipseLinkCoreMessages;
import org.eclipse.jpt.jpa.eclipselink.core.context.persistence.EclipseLinkConnection;
import org.eclipse.jpt.jpa.eclipselink.core.context.persistence.EclipseLinkCustomization;
import org.eclipse.jpt.jpa.eclipselink.core.context.persistence.EclipseLinkDdlGenerationType;
import org.eclipse.jpt.jpa.eclipselink.core.context.persistence.EclipseLinkLogging;
import org.eclipse.jpt.jpa.eclipselink.core.context.persistence.EclipseLinkLoggingLevel;
import org.eclipse.jpt.jpa.eclipselink.core.context.persistence.EclipseLinkOutputMode;
import org.eclipse.jpt.jpa.eclipselink.core.context.persistence.EclipseLinkSchemaGeneration;
import org.eclipse.jpt.jpa.eclipselink.core.internal.EclipseLinkJpaPlatformFactory2_1;
import org.eclipse.jpt.jpa.eclipselink.core.internal.EclipseLinkJpaPlatformFactory.EclipseLinkJpaPlatformVersion;
import org.eclipse.jpt.jpa.eclipselink.core.internal.plugin.JptJpaEclipseLinkCorePlugin;
import org.eclipse.osgi.util.ManifestElement;
import org.eclipse.osgi.util.NLS;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleException;

public abstract class EclipseLinkAbstractDDLGenerator extends AbstractJptGenerator
{
	public static final String LAUNCH_CONFIG_NAME = "Dali EclipseLink Table Generation";   //$NON-NLS-1$
	public static final String DDL_GEN_PACKAGE_NAME = "org.eclipse.jpt.jpa.eclipselink.core.ddlgen";   //$NON-NLS-1$
	public static final String ECLIPSELINK_DDL_GEN_CLASS = DDL_GEN_PACKAGE_NAME + ".Main";	  //$NON-NLS-1$
	public static final String ECLIPSELINK_DDL_GEN_JAR_PREFIX = DDL_GEN_PACKAGE_NAME + "_";	//$NON-NLS-1$
	public static final String BUNDLE_CLASSPATH = "Bundle-ClassPath";	  //$NON-NLS-1$
	public static final String PROPERTIES_FILE_NAME = "login.properties";	  //$NON-NLS-1$
	public static final String TRUE = "true";	  //$NON-NLS-1$
	public static final String FALSE = "false";	  //$NON-NLS-1$
	public static final String NONE = "NONE";	  //$NON-NLS-1$
	private static final String DYNAMIC_PROGRAM_ARGUMENT = "-dynamic"; 	  //$NON-NLS-1$
	private static final String JAKARTA_PROGRAM_ARGUMENT = "-jakarta"; 	  //$NON-NLS-1$

	private static final String TRACE_OPTION = "DDLGenerator"; //$NON-NLS-1$

	private final String puName;
	private final JpaProject jpaProject;
	private final EclipseLinkOutputMode outputMode;

	// ********** constructors **********

	protected EclipseLinkAbstractDDLGenerator(String puName, JpaProject jpaProject, EclipseLinkOutputMode outputMode) {
		super(JavaCore.create(jpaProject.getProject()));
		this.puName = puName;
		this.jpaProject = jpaProject;
		this.outputMode = outputMode;
	}

	// ********** overrides **********

	@Override
	protected String getLaunchConfigName() {
		return LAUNCH_CONFIG_NAME;
	}

	@Override
	protected String getMainType() {
		return ECLIPSELINK_DDL_GEN_CLASS;
	}

	@Override
	protected String getBootstrapJarPrefix() {
		return ECLIPSELINK_DDL_GEN_JAR_PREFIX;
	}

	/**
	 * Use the jar of the active bundle. An update can leave older versions in the
	 * plugins directory, and searching it by name could return one of those.
	 */
	@Override
	protected IPath buildBootstrapJarPath() {
		if ( ! Platform.inDevelopmentMode()) {
			Bundle bundle = Platform.getBundle(DDL_GEN_PACKAGE_NAME);
			IPath path = (bundle == null) ? null : this.getClassPath(bundle);
			if (path != null && path.toFile().isFile()) {
				return path;
			}
		}
		return super.buildBootstrapJarPath();
	}
	
	@Override
	protected void preGenerate(IProgressMonitor monitor) {
		// check first, so that a failure leaves the connection and the project untouched
		this.checkJakartaClasspath();

		SubMonitor sm = SubMonitor.convert(monitor, 2);
		//disconnect since the runtime provider will need to connect to generate the tables
		ConnectionProfile cp = this.getConnectionProfile();
		if (cp != null) {
			cp.disconnect();
			sm.worked(1);
		}
		sm.setWorkRemaining(1);
		this.saveLoginProperties();
		sm.worked(1);
	}
	
	@Override
	protected void postGenerate(boolean generationSuccessful) {
		super.postGenerate(generationSuccessful);
		
		this.reconnect();
	}

	// ********** Setting Launch Configuration **********

	@Override
	protected void specifyProgramArguments() {
		StringBuffer programArguments = new StringBuffer();
		this.appendProgramArguments(programArguments);
		this.getLaunchConfig().setAttribute(IJavaLaunchConfigurationConstants.ATTR_PROGRAM_ARGUMENTS, programArguments.toString());
	}

	// ********** Main arguments **********

	protected void appendProgramArguments(StringBuffer programArguments) {
		this.appendPuNameArgument(programArguments);
		this.appendPropertiesFileArgument(programArguments);
		this.appendDebugArgument(programArguments);
		this.appendDynamicArgument(programArguments);
		this.appendJakartaArgument(programArguments);
	}

	private void appendPuNameArgument(StringBuffer sb) {
		sb.append(" -pu \""); //$NON-NLS-1$
		sb.append(this.puName);
		sb.append("\"");	  //$NON-NLS-1$
	}

	private void appendPropertiesFileArgument(StringBuffer sb) {
		sb.append(" -p \""); //$NON-NLS-1$
		sb.append(this.getProjectLocation()).append("/").append(PROPERTIES_FILE_NAME).append("\""); //$NON-NLS-1$ //$NON-NLS-2$
	}

	protected void appendDynamicArgument(StringBuffer sb) {
		EclipseLinkJpaPlatformVersion jpaVersion = (EclipseLinkJpaPlatformVersion) this.jpaProject.getJpaPlatform().getJpaVersion();
		if (jpaVersion.isCompatibleWithEclipseLinkVersion(EclipseLinkJpaPlatformFactory2_1.VERSION)) {
			sb.append(' ').append(DYNAMIC_PROGRAM_ARGUMENT);
		}
	}

	private void appendJakartaArgument(StringBuffer sb) {
		if (this.isJakartaProject()) {
			sb.append(' ').append(JAKARTA_PROGRAM_ARGUMENT);
		}
	}

	@Override
	protected List<String> buildClasspath() throws CoreException {
		List<String> classpath = new ArrayList<String>();
		// DDL_GEN jar
		classpath.add(this.getBootstrapJarClasspathEntry().getMemento());
		// Default Project classpath
		classpath.add(this.getDefaultProjectClasspathEntry().getMemento());
		// Osgi Bundles
		classpath.addAll(this.getPersistenceOsgiBundlesMemento());
		// JDBC jar
		classpath.add(this.getJdbcJarClasspathEntry().getMemento());
		// System Library  
		classpath.add(this.getSystemLibraryClasspathEntry().getMemento());
		// meta-inf
		if(this.metaInfIsNotOnClasspath()) {
			classpath.add(this.getMetaInfClasspathEntry().getMemento());
		}
		this.trace("classpath: {0}", classpath); //$NON-NLS-1$
		return classpath;
	}

	// ********** behavior **********

	//reconnect since we disconnected in preGenerate();
	//ensure the project is fully updated before validating - bug 277236
	protected void reconnect() {
		ConnectionProfile cp = this.getConnectionProfile();
		if (cp != null) {
			cp.connect();
		}
	}

	// ********** ClasspathEntry **********

	private IRuntimeClasspathEntry getJdbcJarClasspathEntry() {
		return getArchiveClasspathEntry(this.buildJdbcJarPath());
	}
	
	private IRuntimeClasspathEntry getBundleClasspathEntry(String bundleId) {
		IPath persistClasspath = this.getBundleClasspath(bundleId);
		IRuntimeClasspathEntry bundleEntry = getArchiveClasspathEntry(persistClasspath);
		
		return bundleEntry;
	}

	private IRuntimeClasspathEntry getMetaInfClasspathEntry() {
		return getVariableRuntimeClasspathEntry(this.getMetaInfPath());
	}

	// ********** EclipseLink properties **********
	
	protected void buildConnectionProperties(Properties properties) {
		this.putProperty(properties,  
			EclipseLinkConnection.ECLIPSELINK_BIND_PARAMETERS,
			FALSE);
	}
	
	private void buildLoggingProperties(Properties properties) {
		this.putProperty(properties,
			EclipseLinkLogging.ECLIPSELINK_LEVEL,
			EclipseLinkLoggingLevel.fine);
		this.putProperty(properties,
			EclipseLinkLogging.ECLIPSELINK_TIMESTAMP,
			FALSE);
		this.putProperty(properties,
			EclipseLinkLogging.ECLIPSELINK_THREAD,
			FALSE);
		this.putProperty(properties,
			EclipseLinkLogging.ECLIPSELINK_SESSION,
			FALSE);
		this.putProperty(properties,
			EclipseLinkLogging.ECLIPSELINK_EXCEPTIONS,
			TRUE);
	}
	
	protected void buildCustomizationProperties(Properties properties) {
		this.putProperty(properties,
			EclipseLinkCustomization.ECLIPSELINK_THROW_EXCEPTIONS,
			TRUE);
	}
	
	protected void putProperty(Properties properties, String key, String value) {
		properties.put(key, (value == null) ? "" : value);	  //$NON-NLS-1$
	}

	protected void putProperty(Properties properties, String key, PersistenceXmlEnumValue value) {
		this.putProperty(properties, key, this.getPropertyStringValueOf(value));
	}

	/**
	 * Returns the Property string value of the given property value.
	 */
	protected String getPropertyStringValueOf(PersistenceXmlEnumValue value) {
		return (value == null) ? null : value.getPropertyValue();
	}

	protected void buildAllProperties(Properties properties) {
		this.buildConnectionProperties(properties);
		this.buildConnectionPoolingProperties(properties);
		this.buildLoggingProperties(properties);
		this.buildCustomizationProperties(properties);
		this.buildDDLModeProperties(properties);
		this.buildProjectLocationProperty(properties);
	}

	// ********** private methods **********
	
	private void buildProjectLocationProperty(Properties properties) {
		this.putProperty(properties, 
			EclipseLinkSchemaGeneration.ECLIPSELINK_APPLICATION_LOCATION,
			this.getProjectLocation());
	}
	
	private void buildDDLModeProperties(Properties properties) {
		this.putProperty(properties,  
			EclipseLinkSchemaGeneration.ECLIPSELINK_DDL_GENERATION_OUTPUT_MODE,
			this.outputMode);
		
		this.putProperty(properties,  
			EclipseLinkSchemaGeneration.ECLIPSELINK_DDL_GENERATION_TYPE,
			EclipseLinkDdlGenerationType.drop_and_create_tables);

		this.putProperty(properties,  
			EclipseLinkSchemaGeneration.ECLIPSELINK_CREATE_FILE_NAME,
			EclipseLinkSchemaGeneration.DEFAULT_SCHEMA_GENERATION_CREATE_FILE_NAME);
		this.putProperty(properties,  
			EclipseLinkSchemaGeneration.ECLIPSELINK_DROP_FILE_NAME,
			EclipseLinkSchemaGeneration.DEFAULT_SCHEMA_GENERATION_DROP_FILE_NAME);
	}
	
	private void buildConnectionPoolingProperties(Properties properties) {
		this.putProperty(properties,
			EclipseLinkConnection.ECLIPSELINK_READ_CONNECTIONS_SHARED,
			TRUE);
	}
	
	private void saveLoginProperties() {
		String propertiesFile  = this.getProjectLocation() + "/" + PROPERTIES_FILE_NAME; 	  //$NON-NLS-1$

		Properties elProperties = new Properties();

		this.buildAllProperties(elProperties);
		FileOutputStream stream = null;
	    try {
	        File file = new File(propertiesFile);
			if (!file.exists() && ! file.createNewFile()) {
				throw new RuntimeException("createNewFile() failed: " + file); //$NON-NLS-1$
			}
	        stream = new FileOutputStream(file);
	        elProperties.store(stream, null);
	    }
	    catch (Exception e) {
	    	String message = "Error saving: " + propertiesFile; //$NON-NLS-1$
			throw new RuntimeException(message, e);
		}
	    finally {
	    	this.closeStream(stream);
	    }
	}
	
	private void closeStream(OutputStream stream) {
    	if (stream != null) {
    		try {
				stream.close();
			}
			catch (IOException e) {
				throw new RuntimeException(e);
			}
    	}		
	}
	
	private IPath getMetaInfPath() {
		JptXmlResource persistenceXmlResource = this.jpaProject.getPersistenceXmlResource();
		IPath persistenceXmlPath = persistenceXmlResource.getFile().getLocation();
		return persistenceXmlPath.removeLastSegments(2);
	}
	
	private boolean metaInfIsNotOnClasspath() {
		JptXmlResource persistenceXmlResource = this.jpaProject.getPersistenceXmlResource();
		return ! this.jpaProject.getJavaProject().isOnClasspath(persistenceXmlResource.getFile());
	}
	
	private IPath buildJdbcJarPath() {
		return new Path(this.getJpaProjectConnectionDriverJarList());
	}
	
	private String getJpaProjectConnectionDriverJarList() {
		ConnectionProfile cp = this.getConnectionProfile();
		return (cp == null) ? "" : cp.getDriverJarList(); //$NON-NLS-1$
	}


	// ********** Queries **********
	
	protected JpaPlatform getPlatform() {
		return this.jpaProject.getJpaPlatform();
	}
	
	protected ConnectionProfile getConnectionProfile() {
		return this.jpaProject.getConnectionProfile();
	}
	

	// ********** Bundles *********

	/**
	 * Return the EclipseLink bundles to add after the project's own classpath.
	 * They are EclipseLink 2.7, which only works with <code>javax.persistence</code>,
	 * so a Jakarta project has to bring its own EclipseLink.
	 * 
	 * @see #checkJakartaClasspath()
	 */
	private Collection<String> getPersistenceOsgiBundlesMemento() throws CoreException {

		Collection<String> result = new ArrayList<String>();
		if (this.isJakartaProject()) {
			return result;
		}
		String persistenceBundle = this.getJavaxPersistenceBundleName();
		if (persistenceBundle == null) {
			this.trace("no javax.persistence bundle found: using only the EclipseLink of project {0}", this.getProject().getName()); //$NON-NLS-1$
		}
		else {
			result.add(this.getBundleClasspathEntry(persistenceBundle).getMemento());
			result.add(this.getBundleClasspathEntry(ORG_ECLIPSE_PERSISTENCE_CORE_BUNDLE).getMemento());
			result.add(this.getBundleClasspathEntry(ORG_ECLIPSE_PERSISTENCE_ASM_BUNDLE).getMemento());
			result.add(this.getBundleClasspathEntry(ORG_ECLIPSE_PERSISTENCE_ANTLR_BUNDLE).getMemento());
			result.add(this.getBundleClasspathEntry(ORG_ECLIPSE_PERSISTENCE_JPA_BUNDLE).getMemento());
			// parses the named queries; it needs Java 17, but is not loaded if there are none
			result.add(this.getBundleClasspathEntry(ORG_ECLIPSE_PERSISTENCE_JPQL_BUNDLE).getMemento());
		}
		return result;
	}
	
	private IPath getBundleClasspath(String pluginID) {
		Bundle bundle = Platform.getBundle(pluginID);
		if (bundle == null) {
			throw new RuntimeException(pluginID + " cannot be retrieved from the Platform"); //$NON-NLS-1$
		}
		return this.getClassPath(bundle);
	}

	private IPath getClassPath(Bundle bundle) {
		String path = bundle.getHeaders().get(BUNDLE_CLASSPATH);
		if (path == null) {
			path = ".";	  //$NON-NLS-1$
		}
		ManifestElement[] elements = null;
		try {
			elements = ManifestElement.parseHeader(BUNDLE_CLASSPATH, path);
		}
		catch (BundleException e) {
			throw new RuntimeException("Error parsing bundle header: " + bundle, e); //$NON-NLS-1$
		}
		if (elements != null) {
			for (int i = 0; i < elements.length; ++i) {
				ManifestElement element = elements[i];
				String value = element.getValue();
				if (".".equals(value)) {	  //$NON-NLS-1$
					value = "/";		//$NON-NLS-1$
				}
				URL url = bundle.getEntry(value);
				if (url != null) {
					try {
						URL resolvedURL = FileLocator.resolve(url);
						String filestring = FileLocator.toFileURL(resolvedURL).getFile();
		                if (filestring.startsWith("file:")) {	//$NON-NLS-1$
		                	filestring = filestring.substring(filestring.indexOf(':') + 1);
		                }
		                if (filestring.endsWith("!/")) {		//$NON-NLS-1$
		                	filestring = filestring.substring(0, filestring.lastIndexOf('!'));
		                }
						File file = new File(filestring);
						String filePath = file.getCanonicalPath();
						return new Path(filePath);
					}
					catch (IOException e) {
						throw new RuntimeException("Error locating bundle: " + bundle, e); //$NON-NLS-1$
					}
				}
			}
		}
		return null;
	}
	
	/**
	 * Return the name of the bundle that provides the <code>javax.persistence</code>
	 * packages, or <code>null</code> if there is none.
	 */
	private String getJavaxPersistenceBundleName() {
		if (Platform.getBundle(JAVAX_PERSISTENCE_BUNDLE) != null) {
			return JAVAX_PERSISTENCE_BUNDLE;
		}
		// jakarta.persistence 2.x still has the javax.persistence packages, 3.0 and later do not
		Bundle bundle = Platform.getBundle(JAKARTA_PERSISTENCE_BUNDLE);
		return (bundle != null && bundle.getVersion().getMajor() < 3) ? JAKARTA_PERSISTENCE_BUNDLE : null;
	}

	/**
	 * A Jakarta project needs the Jakarta Persistence API and EclipseLink on its own
	 * classpath. Report it clearly if they are missing, instead of failing in the launched VM.
	 */
	private void checkJakartaClasspath() {
		if ( ! this.isJakartaProject()) {
			return;
		}
		for (String typeName : JAKARTA_REQUIRED_TYPES) {
			if (JavaProjectTools.findType(this.getJavaProject(), typeName) == null) {
				this.trace("type not found on the project classpath: {0}", typeName); //$NON-NLS-1$
				throw new IllegalStateException(NLS.bind(
						JptJpaEclipseLinkCoreMessages.ECLIPSELINK_DDL_GENERATOR__JAKARTA_ECLIPSELINK_MISSING,
						this.getProject().getName()));
			}
		}
	}

	private void trace(String message, Object... args) {
		JptJpaEclipseLinkCorePlugin.instance().trace(TRACE_OPTION, message, args);
	}

	/**
	 * Returns true if the current JPA project uses the Jakarta persistence namespace (JPA 3.x).
	 * Subclasses can use this to select the correct property keys at runtime.
	 */
	protected boolean isJakartaProject() {
		return JpaProject.isAboveJpa30(this.jpaProject.getProject());
	}

	// ********** constants **********

	private static final String JAVAX_PERSISTENCE_BUNDLE   = "javax.persistence";				//$NON-NLS-1$
	private static final String JAKARTA_PERSISTENCE_BUNDLE = "jakarta.persistence";			//$NON-NLS-1$
	private static final String ORG_ECLIPSE_PERSISTENCE_CORE_BUNDLE = "org.eclipse.persistence.core";	//$NON-NLS-1$
	private static final String ORG_ECLIPSE_PERSISTENCE_ASM_BUNDLE = "org.eclipse.persistence.asm";	//$NON-NLS-1$
	private static final String ORG_ECLIPSE_PERSISTENCE_ANTLR_BUNDLE = "org.eclipse.persistence.antlr";	//$NON-NLS-1$
	private static final String ORG_ECLIPSE_PERSISTENCE_JPA_BUNDLE = "org.eclipse.persistence.jpa";	//$NON-NLS-1$
	private static final String ORG_ECLIPSE_PERSISTENCE_JPQL_BUNDLE = "org.eclipse.persistence.jpa.jpql";	//$NON-NLS-1$

	private static final String[] JAKARTA_REQUIRED_TYPES = {
			"jakarta.persistence.Persistence", //$NON-NLS-1$
			"org.eclipse.persistence.dynamic.DynamicClassLoader", //$NON-NLS-1$
			"org.eclipse.persistence.jpa.PersistenceProvider" //$NON-NLS-1$
		};
}
