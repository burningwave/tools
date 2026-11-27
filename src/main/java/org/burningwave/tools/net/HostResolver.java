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

import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collection;
import java.util.Map;

/**
 * Resolves host names to IP addresses and IP addresses to host names on behalf of the JVM: once installed through
 * {@link HostResolutionRequestInterceptor}, the resolvers receive the requests made through {@link InetAddress}. The
 * methods receive the arguments of the intercepted request in a map, whose entry {@code methodArguments} holds them as
 * an array: the host name for {@link #getAllAddressesForHostName(Map)} and the address, as bytes, for
 * {@link #getAllHostNamesForHostAddress(Map)}.
 */
public interface HostResolver {

	/**
	 * Returns the addresses of the host name of a request, as {@link #getAllAddressesForHostName(Map)} does, but throws
	 * an exception if there are none.
	 *
	 * @param argumentMap the arguments of the request
	 * @return the addresses
	 * @throws UnknownHostException if the host name has no address
	 */
	public default Collection<InetAddress> checkAndGetAllAddressesForHostName(Map<String, Object> argumentMap) throws UnknownHostException {
		String hostName = (String)getMethodArguments(argumentMap)[0];
		Collection<InetAddress> addresses = getAllAddressesForHostName(argumentMap);
		if (addresses.isEmpty()) {
			throw new UnknownHostException(hostName);
		}
		return addresses;
	}

	/**
	 * Returns the host names of the address of a request, as {@link #getAllHostNamesForHostAddress(Map)} does, but
	 * throws an exception if there are none.
	 *
	 * @param argumentMap the arguments of the request
	 * @return the host names
	 * @throws UnknownHostException if the address has no host name
	 */
	public default  Collection<String> checkAndGetAllHostNamesForHostAddress(Map<String, Object> argumentMap) throws UnknownHostException {
		byte[] address = (byte[])getMethodArguments(argumentMap)[0];
		Collection<String> hostNames = getAllHostNamesForHostAddress(argumentMap);
		if (hostNames.isEmpty()) {
			throw new UnknownHostException(IPAddressUtil.INSTANCE.numericToTextFormat(address));
		}
		return hostNames;
	}

	/**
	 * Returns the addresses of the host name of a request.
	 *
	 * @param arguments the arguments of the request, see {@link #getMethodArguments(Map)}
	 * @return the addresses, empty if this resolver does not know the host name
	 */
	public Collection<InetAddress> getAllAddressesForHostName(Map<String, Object> arguments);

	/**
	 * Returns the host names of the address of a request.
	 *
	 * @param arguments the arguments of the request, see {@link #getMethodArguments(Map)}
	 * @return the host names, empty if this resolver does not know the address
	 */
	public Collection<String> getAllHostNamesForHostAddress(Map<String, Object> arguments);

	/**
	 * Tells whether this resolver is ready to serve the requests intercepted by an interceptor: by default, it is ready
	 * when it is among the resolvers that the interceptor has installed.
	 *
	 * @param hostResolverService the interceptor
	 * @return {@code true} if this resolver is ready
	 */
	public default boolean isReady(HostResolutionRequestInterceptor hostResolverService) {
		return hostResolverService.resolvers.contains(this);
	}

	/**
	 * Handles a request to the name service of the JVM other than the resolution of a host name or of an address: by
	 * default it throws an {@link UnsupportedOperationException}.
	 *
	 * @param method the method of the name service
	 * @param arguments the arguments of the method
	 * @return the result of the request, or {@code null} if this resolver does not handle it
	 * @throws Throwable if the request fails
	 */
	public default Object handle(Method method, Object... arguments) throws Throwable {
		throw new UnsupportedOperationException(method.getName() + " is not supported");
	}

	/**
	 * Returns the arguments of the intercepted request, held by the entry {@code methodArguments} of a map.
	 *
	 * @param arguments the map of the arguments of the request
	 * @return the arguments of the request
	 */
	public default Object[] getMethodArguments(Map<String, Object> arguments) {
		return (Object[])arguments.get("methodArguments");
	}
}