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
package org.burningwave.tools.net;

import static org.burningwave.core.assembler.StaticComponentContainer.Fields;
import static org.burningwave.core.assembler.StaticComponentContainer.GlobalProperties;
import static org.burningwave.core.assembler.StaticComponentContainer.IterableObjectHelper;
import static org.burningwave.core.assembler.StaticComponentContainer.Methods;
import static org.burningwave.core.assembler.StaticComponentContainer.Strings;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.burningwave.core.classes.FieldCriteria;
import org.burningwave.core.iterable.IterableObjectHelper.ResolveConfig;

/**
 * Intercepts the requests that the JVM makes, through {@link InetAddress}, to resolve host names and IP addresses, and
 * passes them to a chain of {@link HostResolver}s, which replaces the name service of the JVM:
 * <pre>{@code
 * HostResolutionRequestInterceptor.INSTANCE.install(
 *     new MappedHostResolver(Collections.singletonMap("my.host", "127.0.0.1")),
 *     DefaultHostResolver.INSTANCE
 * );
 * InetAddress address = InetAddress.getByName("my.host");
 * HostResolutionRequestInterceptor.INSTANCE.uninstall();
 * }</pre>
 * The resolvers are queried in order: on JDK 9 and later the addresses found by all of them are returned together and
 * the host name of an address is the first one found, while on JDK 8, whose {@link InetAddress} has a list of name
 * services, the first resolver that knows the host name or the address answers. {@link DefaultHostResolver} keeps the
 * resolution of the JVM available in the chain.
 */
public class HostResolutionRequestInterceptor {

	/**
	 * The configuration of the interceptor.
	 */
	public static abstract class Configuration {

		/**
		 * The keys of the configuration properties of the interceptor.
		 */
		public static abstract class Key {

			static final String INSTALL_DEFAULT_TIMEOUT = "host-resolution-request-interceptor.install.default-timeout";
			static final String INSTALL_DEFAULT_SLEEPING_TIME = "host-resolution-request-interceptor.install.default-sleeping-time";

			private Key() {}

		}

		/**
		 * The default values of the configuration properties of the interceptor.
		 */
		public final static Map<String, Object> DEFAULT_VALUES;

		static {
			Map<String, Object> defaultValues = new HashMap<>();

			defaultValues.put(Key.INSTALL_DEFAULT_TIMEOUT, "-1");
			defaultValues.put(Key.INSTALL_DEFAULT_SLEEPING_TIME, "250");

			DEFAULT_VALUES = Collections.unmodifiableMap(defaultValues);
		}

		private Configuration() {}

	}

	/**
	 * The instance of this class.
	 */
	public static final HostResolutionRequestInterceptor INSTANCE;
	private static final Function<HostResolutionRequestInterceptor, Object> proxySupplier;
	private static final Function<Collection<InetAddress>, Object> getAllAddressesForHostNameResultConverter;
	private static final Object cacheOne;
	private static final Object cacheTwo;

	Collection<HostResolver> resolvers;


	static {
		proxySupplier = Collection.class.isAssignableFrom(DefaultHostResolver.nameServiceFieldClass) ?
			HostResolutionRequestInterceptor::buildProxies:
			HostResolutionRequestInterceptor::buildProxy;
		Field cacheOneField = Fields.findOne(FieldCriteria.withoutConsideringParentClasses().name(fieldName -> {
			return fieldName.equals("cache") || fieldName.equals("addressCache");
		}), DefaultHostResolver.inetAddressClass);
		if (cacheOneField.getName().equals("addressCache")) {
			cacheOne = Fields.getDirect(Fields.getStaticDirect(cacheOneField), "cache");
			cacheTwo = Fields.getDirect(Fields.getStaticDirect(DefaultHostResolver.inetAddressClass, "negativeCache"), "cache");
		} else {
			cacheOne = Fields.getStaticDirect(DefaultHostResolver.inetAddressClass, "cache");
			cacheTwo = Fields.getStaticDirect(DefaultHostResolver.inetAddressClass, "expirySet");
		}
		getAllAddressesForHostNameResultConverter = DefaultHostResolver.getAllAddressesForHostNameMethod.getReturnType().equals(InetAddress[].class) ?
			addresses ->
				addresses.toArray(new InetAddress[addresses.size()]) :
			addresses ->
				addresses.stream();
		INSTANCE = new HostResolutionRequestInterceptor();
	}

	private HostResolutionRequestInterceptor() {}

	/**
	 * Installs a chain of resolvers, as {@link #install(long, long, HostResolver...)} does, waiting for a
	 * {@link MappedHostResolver} for the time, in milliseconds, set by the property
	 * {@code host-resolution-request-interceptor.install.default-timeout}, by default -1, that is without a time limit,
	 * and checking it at the interval, in milliseconds, set by the property
	 * {@code host-resolution-request-interceptor.install.default-sleeping-time}, by default 250.
	 *
	 * @param resolvers the resolvers, in the order in which they are queried
	 * @return this interceptor
	 */
	public HostResolutionRequestInterceptor install(HostResolver... resolvers) {
		return install(
			getLongConfigValue(Configuration.Key.INSTALL_DEFAULT_TIMEOUT),
			getLongConfigValue(Configuration.Key.INSTALL_DEFAULT_SLEEPING_TIME),
			resolvers
		);
	}

	/**
	 * Installs a chain of resolvers in place of the name service of the JVM. If one of the resolvers is a
	 * {@link MappedHostResolver}, this method then waits until the first of them is ready, see
	 * {@link MappedHostResolver#isReady(HostResolutionRequestInterceptor)}, checking it at regular intervals. If there
	 * are no resolvers or one of them is {@code null}, this method throws an {@link IllegalArgumentException}.
	 *
	 * @param timeout the maximum time to wait for the {@link MappedHostResolver}, in milliseconds, or a negative number
	 * to wait without a limit
	 * @param sleepingTime the time between two checks, in milliseconds
	 * @param resolvers the resolvers, in the order in which they are queried
	 * @return this interceptor
	 */
	public HostResolutionRequestInterceptor install(long timeout, long sleepingTime, HostResolver... resolvers) {
		this.resolvers = checkResolvers(resolvers);
		synchronized (DefaultHostResolver.nameServices) {
	        Fields.setStaticDirect(
	    		DefaultHostResolver.nameServiceField,
	    		proxySupplier.apply(this)
			);
		}
        this.resolvers.stream().filter(MappedHostResolver.class::isInstance).findFirst()
        .map(MappedHostResolver.class::cast).ifPresent(hostResolver -> {
    		Long startTime = System.currentTimeMillis();
    		Long expirationTime = startTime + timeout;
    		while (!hostResolver.isReady(this) && (timeout < 0 || expirationTime > System.currentTimeMillis())) {
    			try {
    				Thread.sleep(sleepingTime);
    			} catch (InterruptedException exc) {}
    		}
        });
        return this;
    }

	/**
	 * Restores the name service of the JVM and clears the caches of the resolutions.
	 *
	 * @return this interceptor
	 */
	public HostResolutionRequestInterceptor uninstall() {
        Object nameServices;
		if (Collection.class.isAssignableFrom(DefaultHostResolver.nameServiceFieldClass)) {
			nameServices = DefaultHostResolver.nameServices;
        } else {
        	nameServices = DefaultHostResolver.nameServices.iterator().next();
        }
		synchronized (DefaultHostResolver.nameServices) {
			Fields.setStaticDirect(DefaultHostResolver.nameServiceField, nameServices);
			clearCache();
		}
        return this;
	}

	/**
	 * Clears the caches in which the JVM keeps the addresses resolved and the resolutions that failed.
	 */
	public void clearCache() {
		synchronized (DefaultHostResolver.nameServices) {
			Methods.invokeDirect(cacheOne, "clear");
			Methods.invokeDirect(cacheTwo, "clear");
		}
	}

	private Collection<HostResolver> checkResolvers(HostResolver[] resolvers) {
		if (resolvers == null || resolvers.length < 1) {
			throw new IllegalArgumentException("Resolvers are required");
		}
		Collection<HostResolver> resolverList = new ArrayList<>();
		for (int index = 0; index < resolvers.length; index++) {
			if (resolvers[index] == null) {
				throw new IllegalArgumentException(Strings.compile("Resolver at index [{}] is null", index));
			}
			resolverList.add(resolvers[index]);
		}
		return resolverList;
	}

	private long getLongConfigValue(String key) {
		return Long.valueOf(
			IterableObjectHelper.resolveStringValue(
				ResolveConfig.forNamedKey(key)
				.on(GlobalProperties)
				.withDefaultValues(Configuration.DEFAULT_VALUES)
			)
		);
	}

	private List<Object> buildProxies() {
		List<Object> proxies = new ArrayList<>();
		for (HostResolver resolver : resolvers) {
			if (resolver instanceof DefaultHostResolver) {
				for (Object nameService : DefaultHostResolver.nameServices) {
					proxies.add(
						Proxy.newProxyInstance(
							DefaultHostResolver.nameServiceClass.getClassLoader(),
							new Class<?>[] { DefaultHostResolver.nameServiceClass },
							buildOneToOneInvocationHandler(resolver, nameService)
						)
					);
				}
			} else {
				proxies.add(
					Proxy.newProxyInstance(
						DefaultHostResolver.nameServiceClass.getClassLoader(),
						new Class<?>[] { DefaultHostResolver.nameServiceClass },
						buildOneToOneInvocationHandler(resolver, null)
					)
				);
			}
		}
		return proxies;
	}

	/**
	 * Returns the invocation handler of a proxy of the name service of the JVM that passes the requests to a single
	 * resolver.
	 *
	 * @param resolver the resolver
	 * @param nameService a name service of the JVM, passed to the resolver in the entry {@code nameServices} of the
	 * arguments of the requests, or {@code null}
	 * @return the invocation handler
	 */
	public InvocationHandler buildOneToOneInvocationHandler(HostResolver resolver, Object nameService) {
		Function<Object[], Map<String, Object>> argumentMapBuilder =
			nameService != null ?
				arguments -> {
					Map<String, Object> argumentMap = buildArgumentMap(arguments);
					argumentMap.put("nameServices", Arrays.asList(nameService));
					return argumentMap;
				}:
				this::buildArgumentMap;

		return (proxy, method, arguments) -> {
			String methodName = method.getName();
			if (methodName.equals(DefaultHostResolver.getAllAddressesForHostNameMethod.getName())) {
				return getAllAddressesForHostNameResultConverter.apply(
					resolver.checkAndGetAllAddressesForHostName(argumentMapBuilder.apply(arguments))
				);
		    } else if (methodName.equals(DefaultHostResolver.getAllHostNamesForHostAddressMethod.getName())) {
		    	return resolver.checkAndGetAllHostNamesForHostAddress(argumentMapBuilder.apply(arguments)).iterator().next();
		    }
			Object toRet = resolver.handle(method, arguments);
			if (toRet != null) {
				return toRet;
			}
			throw new UnsupportedOperationException(method.getName() + " is not supported");
		};
	}

	private Object buildProxy() {
		return Proxy.newProxyInstance(
			DefaultHostResolver.nameServiceClass.getClassLoader(),
			new Class<?>[] { DefaultHostResolver.nameServiceClass },
			(proxy, method, arguments) -> {
	    		String methodName = method.getName();
	    		if (methodName.equals(DefaultHostResolver.getAllAddressesForHostNameMethod.getName())) {
	    			return getAllAddressesForHostName(arguments);
	            } else if (methodName.equals(DefaultHostResolver.getAllHostNamesForHostAddressMethod.getName())) {
	            	return getAllHostNamesForHostAddress(arguments).iterator().next();
	            }
	    		for (HostResolver resolver : resolvers) {
	    			Object toRet = resolver.handle(method, arguments);
	    			if (toRet != null) {
	    				return toRet;
	    			}
	    		}
	    		throw new UnsupportedOperationException(method.getName() + " is not supported");
	        }
		);
	}

	private Object getAllAddressesForHostName(
		Object... args
	) throws Throwable {
		Collection<InetAddress> addresses = new ArrayList<>();
		Map<String, Object> argumentMap = buildArgumentMap(args);
		for (HostResolver resolver : resolvers) {
			try {
				addresses.addAll(resolver.checkAndGetAllAddressesForHostName(argumentMap));
			} catch (UnknownHostException exc) {

			}
		}
		if (addresses.isEmpty()) {
			throw new UnknownHostException((String)args[0]);
		}
		return getAllAddressesForHostNameResultConverter.apply(addresses);
	}

	private Map<String, Object> buildArgumentMap(Object[] args) {
		Map<String, Object> arguments = new LinkedHashMap<>();
		arguments.put("methodArguments", args);
		return arguments;
	}


	private Collection<String> getAllHostNamesForHostAddress(
		Object... args
	) throws Throwable {
		Collection<String> hostNames = new ArrayList<>();
		Map<String, Object> argumentMap = buildArgumentMap(args);
		for (HostResolver resolver : resolvers) {
			try {
				hostNames.addAll(resolver.checkAndGetAllHostNamesForHostAddress(argumentMap));
			} catch (UnknownHostException exc) {

			}
		}
		if (hostNames.isEmpty()) {
			throw new UnknownHostException(IPAddressUtil.INSTANCE.numericToTextFormat((byte[])args[0]));
		}
		return hostNames;
	}

}