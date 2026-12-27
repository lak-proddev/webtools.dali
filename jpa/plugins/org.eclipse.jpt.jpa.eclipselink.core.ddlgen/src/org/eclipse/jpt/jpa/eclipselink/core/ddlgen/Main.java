/*******************************************************************************
* Copyright (c) 2007, 2012 Oracle. All rights reserved.
* This program and the accompanying materials are made available under the
* terms of the Eclipse Public License 2.0, which accompanies this distribution
* and is available at https://www.eclipse.org/legal/epl-2.0/.
* 
* Contributors:
*     Oracle - initial API and implementation
*******************************************************************************/
package org.eclipse.jpt.jpa.eclipselink.core.ddlgen;

import static java.util.logging.Level.SEVERE;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;

import org.eclipse.persistence.config.PersistenceUnitProperties;
import org.eclipse.persistence.dynamic.DynamicClassLoader;

/** 
 * This class creates an EclipseLink <code>EntityManagerFactory</code>, 
 * and executes the DDL generator with the command set in the properties: 
 *     <code>eclipselink.ddl-generation.output-mode</code> 
 *     <code>eclipselink.application-location</code>
 * 
 * Current command-line arguments:
 *     [-pu puName] - persistence unit name
 *     [-p propertiesFilePath] - properties for EclipseLink EntityManager
 *     [-debug] - debug mode
 *     [-dynamic] - use the org.eclipse.persistence.dynamic.DynamicClassLoader
 *     [-jakarta] - use the jakarta.persistence API (EclipseLink 3.0 and later)
 *                  instead of the javax.persistence API
 * 
 * The persistence API is called by reflection, so that this one class works with
 * both APIs. Only the one used by the project is on the classpath.
 *  
 *  Example of a properties file:
 *  	eclipselink.jdbc.bind-parameters=false
 *  	eclipselink.jdbc.driver=org.apache.derby.jdbc.EmbeddedDriver
 *  	eclipselink.jdbc.url=jdbc\:derby\:c\:/derbydb/testdb;create\=true
 *  	eclipselink.jdbc.user=tran
 *  	eclipselink.jdbc.password=
 *  	eclipselink.logging.level=FINEST
 *  	eclipselink.logging.timestamp=false
 *  	eclipselink.logging.thread=false
 *  	eclipselink.logging.session=false
 *  	eclipselink.logging.exceptions=true
 *  	eclipselink.orm.throw.exceptions=true
 *  	eclipselink.ddl-generation.output-mode=database
 *  	eclipselink.ddl-generation=drop-and-create-tables
 *  	eclipselink.application-location=c\:/_Projects_/ExampleDDL
 */
public class Main
{
	private static final String JAVAX_PERSISTENCE = "javax.persistence"; //$NON-NLS-1$
	private static final String JAKARTA_PERSISTENCE = "jakarta.persistence"; //$NON-NLS-1$

	private Map<String, Object> eclipseLinkProperties;
	private String eclipseLinkPropertiesPath;
	private boolean isDebugMode;
	
	// ********** constructors **********
	
	public static void main(String[] args) {
		try {
			new Main().execute(args);
		}
		catch (Throwable t) {
			System.err.println("\nTable generation failed: " + t); //$NON-NLS-1$
			t.printStackTrace();
			// exit explicitly: threads left running by the JDBC driver must not keep the VM alive
			System.exit(1);
		}
	}

	private Main() {
		super();
	}

	// ********** behavior **********
	
	protected void execute(String[] args) throws Exception {
		try {
			this.initializeWith(args);
			this.generate(this.getPersistenceApi(args), this.getPUName(args));
		}
		finally {
			// the properties file holds the database password, so delete it after a failure too
			this.dispose();
		}
	}
	
	private void generate(String persistenceApi, String puName) throws Exception {
		System.out.println("Generating tables for persistence unit \"" + puName + "\" with " + persistenceApi); //$NON-NLS-1$ //$NON-NLS-2$

		Class<?> persistenceClass = this.loadClass(persistenceApi + ".Persistence"); //$NON-NLS-1$
		Class<?> factoryClass = this.loadClass(persistenceApi + ".EntityManagerFactory"); //$NON-NLS-1$
		Class<?> managerClass = this.loadClass(persistenceApi + ".EntityManager"); //$NON-NLS-1$

		Object factory = this.invoke(
				persistenceClass.getMethod("createEntityManagerFactory", String.class, Map.class), //$NON-NLS-1$
				null, puName, this.eclipseLinkProperties);
		// create an EM to generate schema.
		Object manager = this.invoke(factoryClass.getMethod("createEntityManager"), factory); //$NON-NLS-1$
		this.invoke(managerClass.getMethod("close"), manager); //$NON-NLS-1$
		this.invoke(factoryClass.getMethod("close"), factory); //$NON-NLS-1$
	}
	
	private Class<?> loadClass(String className) throws ClassNotFoundException {
		return Class.forName(className, true, Thread.currentThread().getContextClassLoader());
	}
	
	/**
	 * Call the method and throw the original exception if it fails,
	 * not the reflection wrapper.
	 */
	private Object invoke(Method method, Object target, Object... arguments) throws Exception {
		try {
			return method.invoke(target, arguments);
		}
		catch (InvocationTargetException e) {
			Throwable cause = e.getCause();
			if (cause instanceof Error) {
				throw (Error) cause;
			}
			throw (Exception) cause;
		}
	}
	
	private void initializeWith(String[] args) {
		this.isDebugMode = this.getDebugMode(args);
		this.eclipseLinkPropertiesPath = this.getEclipseLinkPropertiesPath(args);
		this.eclipseLinkProperties = this.getProperties(this.eclipseLinkPropertiesPath);
		this.setDynamicClassLoaderProperty(args);
	}

	private void setDynamicClassLoaderProperty(String[] args) {
		if(this.getEclipseLinkDynamic(args)) {
			this.eclipseLinkProperties.put(PersistenceUnitProperties.CLASSLOADER, this.buildDynamicClassLoader());
		}
	}

	private ClassLoader buildDynamicClassLoader() {
		return new DynamicClassLoader(Thread.currentThread().getContextClassLoader());
	}

	private void dispose() {
		if( ! this.isDebugMode && this.eclipseLinkPropertiesPath != null) {
			new File(this.eclipseLinkPropertiesPath).delete();
		}
	}
	
	private Map<String, Object> getProperties(String eclipseLinkPropertiesPath) {
		Set<Entry<Object, Object>> propertiesSet = null;
		try {
			propertiesSet = this.loadEclipseLinkProperties(eclipseLinkPropertiesPath);
		}
		catch (IOException e) {
			this.logMessage(SEVERE, "Missing: " + eclipseLinkPropertiesPath); //$NON-NLS-1$
			e.printStackTrace();
			this.generationFailed();
		}
		
		Map<String, Object> properties = new HashMap<String, Object>();
		for(Entry<Object, Object> property : propertiesSet) {
			properties.put((String) property.getKey(), property.getValue());
		}
		return properties;
	}

    private Set<Entry<Object, Object>> loadEclipseLinkProperties(String eclipseLinkPropertiesPath) throws IOException {
        Properties properties = new Properties();
        // close the file, or Windows cannot delete it later
        try (FileInputStream stream = new FileInputStream(eclipseLinkPropertiesPath)) {
            properties.load(stream);
        }
        return properties.entrySet();
	}
	
	private void generationFailed() {
		System.exit(1);
	}

	// ********** argument queries **********
    
	private String getPUName(String[] args) {
		return this.getArgumentValue("-pu", args); //$NON-NLS-1$
	}
	
	private String getEclipseLinkPropertiesPath(String[] args) {
		return this.getArgumentValue("-p", args); //$NON-NLS-1$
	}

	private boolean getDebugMode(String[] args) {
		return this.argumentExists("-debug", args); //$NON-NLS-1$
	}
	
	private boolean getEclipseLinkDynamic(String[] args) {
		return this.argumentExists("-dynamic", args); //$NON-NLS-1$
	}
	
	private String getPersistenceApi(String[] args) {
		return this.argumentExists("-jakarta", args) ? JAKARTA_PERSISTENCE : JAVAX_PERSISTENCE; //$NON-NLS-1$
	}
	
	private String getArgumentValue(String argument, String[] args) {
		for (int i = 0; i < args.length; i++) {
			String arg = args[i];
			if (arg.toLowerCase().equals(argument)) {
				int j = i + 1;
				if (j < args.length) {
					return args[j];
				}
			}
		}
		return null;
	}
	
	private boolean argumentExists(String argument, String[] args) {
		for (int i = 0; i < args.length; i++) {
			String arg = args[i];
			if (arg.toLowerCase().equals(argument)) {
				return true;
			}
		}
		return false;
	}

	// ********** argument queries **********
	
	public void logMessage(Level level, String message) {
		if(level == SEVERE) {
			System.err.println('\n' + message);
		}
		else {
			System.out.println('\n' + message);
		}
	}
}
