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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * A {@link HostResolver} that resolves the host names through a map from host names to IP addresses, like a hosts file:
 * <pre>{@code
 * Map<String, Object> hosts = new LinkedHashMap<>();
 * hosts.put("ip", "127.0.0.1");
 * hosts.put("hostnames", Arrays.asList("my.host", "my.other.host"));
 * MappedHostResolver resolver = new MappedHostResolver(() -> Arrays.asList(hosts));
 * }</pre>
 */
@SuppressWarnings("unchecked")
public class MappedHostResolver implements HostResolver {
	/**
	 * The IP addresses, by host name.
	 */
	protected Map<String, String> hostAliases;

	/**
	 * Creates a resolver whose map is built from the entries returned by the given suppliers, as in a YAML
	 * configuration: each entry has the key {@code ip}, with an IP address, and the key {@code hostnames}, with the
	 * host names mapped to it. If an IP address is not valid, this constructor throws an
	 * {@link IllegalArgumentException}.
	 *
	 * @param hostAliasesYAMLFormatSuppliers the suppliers of the entries
	 */
	@SafeVarargs
	public MappedHostResolver(Supplier<List<Map<String, Object>>>... hostAliasesYAMLFormatSuppliers) {
		this(Arrays.asList(hostAliasesYAMLFormatSuppliers));
	}

	/**
	 * Creates a resolver whose map is built from the entries returned by the given suppliers: see
	 * {@link #MappedHostResolver(Supplier...)}.
	 *
	 * @param hostAliasesYAMLFormatSuppliers the suppliers of the entries
	 */
	public MappedHostResolver(Collection<Supplier<List<Map<String, Object>>>> hostAliasesYAMLFormatSuppliers) {
		Map<String, String> hostAliases = new LinkedHashMap<>();
		for (Supplier<List<Map<String, Object>>> hostAliasesYAMLFormatSupplier : hostAliasesYAMLFormatSuppliers) {
			for (Map<String, Object> addressesForIp : hostAliasesYAMLFormatSupplier.get()) {
				String iPAddress = checkIPAddress((String)addressesForIp.get("ip"));
				Collection<String> hostNames = (Collection<String>)addressesForIp.get("hostnames");
				for (String hostName : hostNames) {
					hostAliases.put(hostName, iPAddress);
				}
			}
		}
		this.hostAliases = hostAliases;
	}

	/**
	 * Creates a resolver with a copy of a map from host names to IP addresses. If an IP address is not valid, this
	 * constructor throws an {@link IllegalArgumentException}.
	 *
	 * @param hostAliases the map
	 */
	public MappedHostResolver(Map<String, String> hostAliases) {
		this.hostAliases = new LinkedHashMap<>(hostAliases);
		this.hostAliases.values().forEach(MappedHostResolver::checkIPAddress);
    }

	private static String checkIPAddress(String iPAddress) {
		if (iPAddress == null || IPAddressUtil.INSTANCE.textToNumericFormat(iPAddress) == null) {
			throw new IllegalArgumentException("IP address [" + iPAddress + "] is not valid");
		}
		return iPAddress;
	}


	/**
	 * Returns the address mapped to the host name of a request.
	 *
	 * @param argumentMap the arguments of the request
	 * @return the address, or an empty collection if the host name is not mapped
	 */
	@Override
	public Collection<InetAddress> getAllAddressesForHostName(Map<String, Object> argumentMap) {
		String hostName = (String)getMethodArguments(argumentMap)[0];
		Collection<InetAddress> addresses = new ArrayList<>();
		String iPAddress = hostAliases.get(hostName);
		if (iPAddress != null) {
			try {
				addresses.add(InetAddress.getByAddress(hostName, IPAddressUtil.INSTANCE.textToNumericFormat(iPAddress)));
			} catch (UnknownHostException e) {

			}
		}
		return addresses;
	}

	/**
	 * Returns the host names mapped to the address of a request.
	 *
	 * @param argumentMap the arguments of the request
	 * @return the host names, empty if no host name is mapped to the address
	 */
	@Override
	public Collection<String> getAllHostNamesForHostAddress(Map<String, Object> argumentMap) {
		byte[] address = (byte[])getMethodArguments(argumentMap)[0];
		Collection<String> hostNames = new ArrayList<>();
		String iPAddress = IPAddressUtil.INSTANCE.numericToTextFormat(address);
		for (Map.Entry<String, String> addressForIp : hostAliases.entrySet()) {
			if (addressForIp.getValue().equals(iPAddress)) {
				hostNames.add(addressForIp.getKey());
			}
		}
		return hostNames;
	}

	/**
	 * Maps a host name to an IP address. If the IP address is not valid, this method throws an
	 * {@link IllegalArgumentException}.
	 *
	 * @param hostname the host name
	 * @param iP the IP address
	 * @return this resolver
	 */
	public synchronized MappedHostResolver putHost(String hostname, String iP) {
		checkIPAddress(iP);
		Map<String, String> hostAliases = new LinkedHashMap<>(this.hostAliases);
		hostAliases.put(hostname, iP);
		this.hostAliases = hostAliases;
		return this;
	}

	/**
	 * Removes the mapping of a host name.
	 *
	 * @param hostname the host name
	 * @return this resolver
	 */
	public synchronized MappedHostResolver removeHost(String hostname) {
		Map<String, String> hostAliases = new LinkedHashMap<>(this.hostAliases);
		hostAliases.remove(hostname);
		this.hostAliases = hostAliases;
		return this;
	}

	/**
	 * Removes the mappings of all the host names mapped to an IP address.
	 *
	 * @param iP the IP address
	 * @return this resolver
	 */
	public synchronized MappedHostResolver removeHostForIP(String iP) {
		Map<String, String> hostAliases = new LinkedHashMap<>(this.hostAliases);
		Iterator<Map.Entry<String, String>> hostAliasesIterator = hostAliases.entrySet().iterator();
		while (hostAliasesIterator.hasNext()) {
			Map.Entry<String, String> host = hostAliasesIterator.next();
			if (host.getValue().equals(iP)) {
				hostAliasesIterator.remove();
			}
		}
		this.hostAliases = hostAliases;
		return this;
	}

	/**
	 * Tells whether this resolver is installed in an interceptor and the JVM already resolves all its host names, see
	 * {@link #obtainsResponseForMappedHost()}.
	 *
	 * @param hostResolverService the interceptor
	 * @return {@code true} if this resolver is ready
	 */
	@Override
	public boolean isReady(HostResolutionRequestInterceptor hostResolverService) {
		return HostResolver.super.isReady(hostResolverService) && obtainsResponseForMappedHost();
	}

	/**
	 * Tells whether the JVM resolves all the mapped host names: if the map is empty, it checks a temporary random host
	 * name mapped to {@code 127.0.0.1}.
	 *
	 * @return {@code true} if all the host names are resolved
	 */
	protected synchronized boolean obtainsResponseForMappedHost() {
		String hostNameForTest = null;
		if (hostAliases.isEmpty()) {
			putHost(hostNameForTest = UUID.randomUUID().toString(), "127.0.0.1");
		}
		try {
			for (String hostname : hostAliases.keySet()) {
				InetAddress.getByName(hostname);
			}
			return true;
		} catch (UnknownHostException exc) {
			return false;
		} finally {
			if (hostNameForTest != null) {
				removeHost(hostNameForTest);
			}
		}
	}

}
