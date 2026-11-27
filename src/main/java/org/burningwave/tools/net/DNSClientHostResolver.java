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

import static org.burningwave.core.assembler.StaticComponentContainer.Driver;
import static org.burningwave.core.assembler.StaticComponentContainer.Fields;
import static org.burningwave.core.assembler.StaticComponentContainer.GlobalProperties;
import static org.burningwave.core.assembler.StaticComponentContainer.IterableObjectHelper;
import static org.burningwave.core.assembler.StaticComponentContainer.Strings;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Random;
import java.util.function.Supplier;

import org.burningwave.core.function.ThrowingBiFunction;
import org.burningwave.core.iterable.IterableObjectHelper.ResolveConfig;


/**
 * A {@link HostResolver} that resolves the host names and the addresses by querying a DNS server through UDP: by
 * default it asks for the IPv4 addresses, records of type A, and for the IPv6 addresses, records of type AAAA, of a
 * host name, and for the host names of an address through a reverse lookup, records of type PTR.
 * <pre>{@code
 * HostResolutionRequestInterceptor.INSTANCE.install(
 *     new DNSClientHostResolver("1.1.1.1"),
 *     DefaultHostResolver.INSTANCE
 * );
 * }</pre>
 * Each request waits for the response of the server for at most the time, in milliseconds, set by the property
 * {@code dns-client-host-resolver.default-timeout}, by default 10000, or 0 to wait without a limit: when the time
 * expires, the request fails with a {@link java.net.SocketTimeoutException}, like any other I/O error.
 */
@SuppressWarnings("unchecked")
public class DNSClientHostResolver implements HostResolver {

	/**
	 * The configuration of the resolvers.
	 */
	public static abstract class Configuration {

		/**
		 * The keys of the configuration properties of the resolvers.
		 */
		public static abstract class Key {

			static final String DEFAULT_TIMEOUT = "dns-client-host-resolver.default-timeout";

			private Key() {}

		}

		/**
		 * The default values of the configuration properties of the resolvers.
		 */
		public final static Map<String, Object> DEFAULT_VALUES;

		static {
			Map<String, Object> defaultValues = new HashMap<>();

			defaultValues.put(Key.DEFAULT_TIMEOUT, "10000");

			DEFAULT_VALUES = Collections.unmodifiableMap(defaultValues);
		}

		private Configuration() {}

	}

	/**
	 * The default port of the DNS servers, 53.
	 */
	public final static int DEFAULT_PORT;

	private static final String IPV6_DOMAIN;
	private static final String IPV4_DOMAIN;
	private static final short RECORD_TYPE_A;
	private static final short RECORD_TYPE_PTR;
	private static final short RECORD_TYPE_AAAA;

	/**
	 * Sends to the DNS server of a resolver the request for the IPv4 addresses, records of type A, of a host name, and
	 * returns the response.
	 */
	public static final ThrowingBiFunction<DNSClientHostResolver, String, byte[], IOException> IPV4_RETRIEVER;
	/**
	 * Sends to the DNS server of a resolver the request for the IPv6 addresses, records of type AAAA, of a host name,
	 * and returns the response.
	 */
	public static final ThrowingBiFunction<DNSClientHostResolver, String, byte[], IOException> IPV6_RETRIEVER;

	static {
		DEFAULT_PORT = 53;
		IPV6_DOMAIN = "ip6.arpa.";
		IPV4_DOMAIN = "in-addr.arpa.";
		RECORD_TYPE_A = 1;
		RECORD_TYPE_PTR = 12;
		RECORD_TYPE_AAAA = 28;
		IPV4_RETRIEVER = (dNSServerHostResolver, hostName) ->
			dNSServerHostResolver.sendRequest(hostName, RECORD_TYPE_A);
		IPV6_RETRIEVER = (dNSServerHostResolver, hostName) ->
			dNSServerHostResolver.sendRequest(hostName, RECORD_TYPE_AAAA);
	}

	private ThrowingBiFunction<DNSClientHostResolver, String, byte[], IOException>[] resolveHostForNameRequestSenders;

	private static Random requestIdGenerator;

	static {
		requestIdGenerator = new Random();
	}

	private InetAddress dNSServerIP;
	private int dNSServerPort;

	/**
	 * Creates a resolver that asks a DNS server, on the default port, for the IPv4 and the IPv6 addresses. If the
	 * address of the server cannot be resolved, this constructor throws an {@link UnknownHostException}, even though it
	 * does not declare it.
	 *
	 * @param dNSServerIP the address of the DNS server
	 */
	public DNSClientHostResolver(String dNSServerIP) {
		this(dNSServerIP, DEFAULT_PORT, IPV4_RETRIEVER, IPV6_RETRIEVER);
	}

	/**
	 * Creates a resolver that asks a DNS server for the IPv4 and the IPv6 addresses. If the address of the server
	 * cannot be resolved, this constructor throws an {@link UnknownHostException}, even though it does not declare it.
	 *
	 * @param dNSServerIP the address of the DNS server
	 * @param dNSServerPort the port of the DNS server
	 */
	public DNSClientHostResolver(String dNSServerIP, int dNSServerPort) {
		this(dNSServerIP, dNSServerPort, IPV4_RETRIEVER, IPV6_RETRIEVER);
	}

	/**
	 * Creates a resolver that asks a DNS server, on the default port, for the addresses of a host name through the
	 * given senders of requests, such as {@link #IPV4_RETRIEVER} and {@link #IPV6_RETRIEVER}. If the address of the
	 * server cannot be resolved, this constructor throws an {@link UnknownHostException}, even though it does not
	 * declare it.
	 *
	 * @param dNSServerIP the address of the DNS server
	 * @param resolveHostForNameRequestSenders the senders of the requests for the addresses of a host name: without
	 * senders, both the IPv4 and the IPv6 addresses are requested
	 */
	public DNSClientHostResolver(String dNSServerIP, ThrowingBiFunction<DNSClientHostResolver, String, byte[], IOException>... resolveHostForNameRequestSenders) {
		this(dNSServerIP, DEFAULT_PORT, resolveHostForNameRequestSenders);
	}

	/**
	 * Creates a resolver that asks a DNS server for the addresses of a host name through the given senders of requests,
	 * such as {@link #IPV4_RETRIEVER} and {@link #IPV6_RETRIEVER}. If the address of the server cannot be resolved,
	 * this constructor throws an {@link UnknownHostException}, even though it does not declare it.
	 *
	 * @param dNSServerIP the address of the DNS server
	 * @param dNSServerPort the port of the DNS server
	 * @param resolveHostForNameRequestSenders the senders of the requests for the addresses of a host name: without
	 * senders, both the IPv4 and the IPv6 addresses are requested
	 */
	public DNSClientHostResolver(String dNSServerIP, int dNSServerPort, ThrowingBiFunction<DNSClientHostResolver, String, byte[], IOException>... resolveHostForNameRequestSenders) {
		try {
			this.dNSServerIP = InetAddress.getByName(dNSServerIP);
		} catch (UnknownHostException exc) {
			Driver.throwException(exc);
		}
		this.dNSServerPort = dNSServerPort;
		this.resolveHostForNameRequestSenders = resolveHostForNameRequestSenders != null && resolveHostForNameRequestSenders.length > 0 ?
			resolveHostForNameRequestSenders :
			new ThrowingBiFunction[] {IPV4_RETRIEVER, IPV6_RETRIEVER};
	}

	/**
	 * Creates a resolver for each DNS server of a configuration, whose entries have the key {@code ip}, with the
	 * address of the server, the optional key {@code port}, with its port, and the key {@code ipTypeToSearchFor}, with
	 * the list of the types of addresses to ask for, {@code IPv4} or {@code IPv6}.
	 *
	 * @param configuration the supplier of the configuration
	 * @return the resolvers
	 */
	public static Collection<DNSClientHostResolver> newInstances(Supplier<Collection<Map<String, Object>>> configuration) {
		Collection<DNSClientHostResolver> dNSClientHostResolvers = new ArrayList<>();
		configuration.get().stream().forEach(serverMap ->
			dNSClientHostResolvers.add(
	            new DNSClientHostResolver(
	                (String)serverMap.get("ip"),
	                (Integer)serverMap.getOrDefault("port", DEFAULT_PORT),
					((List<String>)serverMap.get("ipTypeToSearchFor")).stream()
					.map(ipType -> Fields.getStaticDirect(DNSClientHostResolver.class, Strings.compile("{}_RETRIEVER", ipType.toUpperCase())))
					.map(ThrowingBiFunction.class::cast).toArray(size -> new ThrowingBiFunction[size])
	            )
	        )
	    );
		return dNSClientHostResolvers;
	}

	/**
	 * Returns the addresses of the host name of a request: see {@link #resolveHostForName(String)}.
	 *
	 * @param argumentMap the arguments of the request
	 * @return the addresses
	 */
	@Override
	public Collection<InetAddress> getAllAddressesForHostName(Map<String, Object> argumentMap) {
		return resolveHostForName((String)getMethodArguments(argumentMap)[0]);
	}

	/**
	 * Asks the DNS server for the addresses of a host name, through each sender of requests. If a request fails, this
	 * method throws its exception, even though it does not declare it.
	 *
	 * @param hostName the host name
	 * @return the addresses
	 */
	public Collection<InetAddress> resolveHostForName(String hostName) {
		try {
			Collection<InetAddress> addresses = new ArrayList<>();
			byte[][] responses = new byte[resolveHostForNameRequestSenders.length][];
			for (int i = 0; i < resolveHostForNameRequestSenders.length; i++) {
				responses[i] = resolveHostForNameRequestSenders[i].apply(this, hostName);
			}
	        Map<byte[], String> iPToDomainMap = new LinkedHashMap<>();
	        for (byte[] response : responses) {
	        	iPToDomainMap.putAll(parseResponse(response));
	        }
	        for (Entry<byte[], String> iPToDomain : iPToDomainMap.entrySet()) {
	        	addresses.add(InetAddress.getByAddress(iPToDomain.getValue(), iPToDomain.getKey()));
	        }
	        return addresses;
		} catch (Throwable exc) {
			return Driver.throwException(exc);
		}
	}

	private static int getDefaultTimeout() {
		return Integer.valueOf(
			IterableObjectHelper.resolveStringValue(
				ResolveConfig.forNamedKey(Configuration.Key.DEFAULT_TIMEOUT)
				.on(GlobalProperties)
				.withDefaultValues(Configuration.DEFAULT_VALUES)
			)
		);
	}

	private byte[] sendRequest(String hostName, int recordType) throws IOException {
		short ID = (short)requestIdGenerator.nextInt(32767);
		try (
			ByteArrayOutputStream requestContentStream = new ByteArrayOutputStream();
			DataOutputStream requestWrapper = new DataOutputStream(requestContentStream);
		) {
			short requestFlags = Short.parseShort("0000000100000000", 2);
			ByteBuffer byteBuffer = ByteBuffer.allocate(2).putShort(requestFlags);
			byte[] flagsByteArray = byteBuffer.array();

			short QDCOUNT = 1;
			short ANCOUNT = 0;
			short NSCOUNT = 0;
			short ARCOUNT = 0;

			requestWrapper.writeShort(ID);
			requestWrapper.write(flagsByteArray);
			requestWrapper.writeShort(QDCOUNT);
			requestWrapper.writeShort(ANCOUNT);
			requestWrapper.writeShort(NSCOUNT);
			requestWrapper.writeShort(ARCOUNT);

			String[] domainParts = hostName.split("\\.");

			for (int i = 0; i < domainParts.length; i++) {
			    byte[] domainBytes = domainParts[i].getBytes(StandardCharsets.UTF_8);
			    requestWrapper.writeByte(domainBytes.length);
			    requestWrapper.write(domainBytes);
			}
			requestWrapper.writeByte(0);
			requestWrapper.writeShort(recordType);
			requestWrapper.writeShort(1);
			byte[] dnsFrame = requestContentStream.toByteArray();
			DatagramPacket packet;
			byte[] response;
			try (DatagramSocket socket = new DatagramSocket()){
			    socket.setSoTimeout(getDefaultTimeout());
			    DatagramPacket dnsReqPacket = new DatagramPacket(dnsFrame, dnsFrame.length, dNSServerIP, dNSServerPort);
			    socket.send(dnsReqPacket);
			    response = new byte[1024];
			    packet = new DatagramPacket(response, response.length);
			    socket.receive(packet);
			}
			return response;
		}
	}

	private Map<byte[], String> parseResponse(byte[] responseContent) throws IOException {
		try (InputStream responseContentStream = new ByteArrayInputStream(responseContent);
			DataInputStream responseWrapper = new DataInputStream(responseContentStream)
		) {
			responseWrapper.skip(6);
			short ANCOUNT = responseWrapper.readShort();
			responseWrapper.skip(4);
			int recLen;
			while ((recLen = responseWrapper.readByte()) > 0) {
			    byte[] record = new byte[recLen];
			    for (int i = 0; i < recLen; i++) {
			        record[i] = responseWrapper.readByte();
			    }
			}
			responseWrapper.skip(4);
			byte firstBytes = responseWrapper.readByte();
			int firstTwoBits = (firstBytes & 0b11000000) >>> 6;
			Map<byte[], String> valueToDomainMap = new LinkedHashMap<>();
			try (ByteArrayOutputStream label = new ByteArrayOutputStream();) {
				for(int i = 0; i < ANCOUNT; i++) {
				    if(firstTwoBits == 3) {
				        byte currentByte = responseWrapper.readByte();
				        boolean stop = false;
				        byte[] newArray = Arrays.copyOfRange(responseContent, currentByte, responseContent.length);
				        try (InputStream responseSectionContentStream = new ByteArrayInputStream(newArray);
			        		DataInputStream responseSectionWrapper = new DataInputStream(responseSectionContentStream);
		        		) {
					        List<Byte> RDATA = new ArrayList<>();
					        List<String> DOMAINS = new ArrayList<>();
					        List<byte[]> labels = new ArrayList<>();
					        while(!stop) {
					            byte nextByte = responseSectionWrapper.readByte();
					            if(nextByte != 0) {
					                byte[] currentLabel = new byte[nextByte];
					                for(int j = 0; j < nextByte; j++) {
					                    currentLabel[j] = responseSectionWrapper.readByte();
					                }
					                label.write(currentLabel);
					                labels.add(currentLabel);
					            } else {
					                stop = true;
					                responseWrapper.skip(8);
					                int RDLENGTH = responseWrapper.readShort();
					                for(int s = 0; s < RDLENGTH; s++) {
					                	RDATA.add(responseWrapper.readByte());
					                }
					            }
					            DOMAINS.add(new String( label.toByteArray(), StandardCharsets.UTF_8));
					            label.reset();
					        }

					        StringBuilder domainSb = new StringBuilder();
					        byte[] address = new byte[RDATA.size()];
					        for(int j = 0; j < RDATA.size(); j++) {
					        	address[j] = RDATA.get(j);
					        }

					        for(String domainPart:DOMAINS) {
					            if(!domainPart.equals("")) {
					                domainSb.append(domainPart).append(".");
					            }
					        }
					        String domainFinal = domainSb.toString();
					        valueToDomainMap.put(
				        		address,
				        		domainFinal.substring(0, domainFinal.length()-1)
			        		);
				        }
				    }
				    firstBytes = responseWrapper.readByte();
				    firstTwoBits = (firstBytes & 0b11000000) >>> 6;
				}
			}
			return valueToDomainMap;
		}
	}


	/**
	 * Returns the host names of the address of a request: see {@link #resolveHostForAddress(byte[])}.
	 *
	 * @param argumentMap the arguments of the request
	 * @return the host names
	 */
	@Override
	public Collection<String> getAllHostNamesForHostAddress(Map<String, Object> argumentMap) {
		return resolveHostForAddress((byte[])getMethodArguments(argumentMap)[0]);
	}

	/**
	 * Asks the DNS server for the host names of an IP address in text format: see
	 * {@link #resolveHostForAddress(byte[])}.
	 *
	 * @param iPAddress the IP address
	 * @return the host names
	 */
	public Collection<String> resolveHostForAddress(String iPAddress) {
		return resolveHostForAddress(IPAddressUtil.INSTANCE.textToNumericFormat(iPAddress));
	}

	/**
	 * Asks the DNS server for the host names of an IP address through a reverse lookup, records of type PTR. If the
	 * request fails, this method throws its exception, even though it does not declare it.
	 *
	 * @param iPAddressAsBytes the IP address, 4 bytes for IPv4 or 16 for IPv6
	 * @return the host names
	 */
	public Collection<String> resolveHostForAddress(byte[] iPAddressAsBytes) {
		Map<byte[], String> iPToDomainMap = new LinkedHashMap<>();
		try {
			iPToDomainMap.putAll(parseResponse(sendRequest(iPAddressAsBytesToReversedString(iPAddressAsBytes), RECORD_TYPE_PTR)));
		} catch (IOException exc) {
			Driver.throwException(exc);
		}
		ArrayList<String> domains = new ArrayList<>();
		iPToDomainMap.forEach((key, value) -> {
			domains.add(hostNameAsBytesToString(key));
		});
		return domains;
	}

	private String iPAddressAsBytesToReversedString(byte[] iPAddressAsByte) {
		if (iPAddressAsByte.length != 4 && iPAddressAsByte.length != 16) {
			throw new IllegalArgumentException("array must contain 4 or 16 elements");
		}

		StringBuilder sb = new StringBuilder();
		if (iPAddressAsByte.length == 4) {
			for (int i = iPAddressAsByte.length - 1; i >= 0; i--) {
				sb.append(iPAddressAsByte[i] & 0xFF);
				if (i > 0) {
					sb.append(".");
				}
			}
		} else {
			int[] pieces = new int[2];
			for (int i = iPAddressAsByte.length - 1; i >= 0; i--) {
				pieces[0] = (iPAddressAsByte[i] & 0xFF) >> 4;
				pieces[1] = iPAddressAsByte[i] & 0xF;
				for (int j = pieces.length - 1; j >= 0; j--) {
					sb.append(Integer.toHexString(pieces[j]));
					if (i > 0 || j > 0) {
						sb.append(".");
					}
				}
			}
		}
		if (iPAddressAsByte.length == 4) {
			return sb.toString() + "." + IPV4_DOMAIN;
		} else {
			return sb.toString() + "." + IPV6_DOMAIN;
		}
	}

	private String hostNameAsBytesToString(byte[] hostNameAsBytes) {
		StringBuilder sb = new StringBuilder();
		int position = 0;
		while (true) {
			int len = hostNameAsBytes[position++];
			for (int i = position; i < position + len; i++) {
				int b = hostNameAsBytes[i] & 0xFF;
				if (b <= 0x20 || b >= 0x7f) {
					sb.append('\\');
					if (b < 10) {
						sb.append("00");
					} else if (b < 100) {
						sb.append('0');
					}
					sb.append(b);
				} else if (b == '"' || b == '(' || b == ')' || b == '.' || b == ';' || b == '\\' || b == '@' || b == '$') {
					sb.append('\\');
					sb.append((char) b);
				} else {
					sb.append((char) b);
				}
			}
			position += len;
			if (position < hostNameAsBytes.length && hostNameAsBytes[position] != 0) {
				sb.append(".");
			} else {
				break;
			}
		}
		return sb.toString();
	}
}