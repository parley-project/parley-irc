/**
 * <PRE>
 *
 * Copyright Tony Bringardner 2026 <A href="http://bringardner.com/tony">Tony Bringardner</A>
 *
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *
 *
 *	@author Tony Bringardner
 *
 *
 */
package us.bringardner.parley.irc.server;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import us.bringardner.parley.irc.protocol.IrcHubDecoder;
import us.bringardner.parley.files.credentials.CredentialRef;
import us.bringardner.parley.files.credentials.CredentialRequest;
import us.bringardner.parley.files.credentials.Credentials;
import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubConnectSettings;
import us.bringardner.parley.core.setting.Records;
import us.bringardner.parley.net.client.UpstreamHealth;

/**
 * The links this server dials (decision D76, RFC 2813 section 5.3, RFC 2812 section 3.4.7). The servers it
 * may dial are settings of the IRC server, each by the name of the server it links to:
 * <ul>
 * <li>{@code <prefix>.links}: either records, {@code name=irc2.example,host=...,port=...,secure=...,password=...,autoConnect=...;name=...}
 * (see {@link us.bringardner.parley.core.setting.Records}; the fields are the ones below without the {@code link.<name>.}), or the older
 * form: the names, separated by commas, with the settings below for each</li>
 * <li>{@code <prefix>.link.<name>.host}: where to connect (required)</li>
 * <li>{@code <prefix>.link.<name>.port}: the port (default 6667, or 6697 with TLS)</li>
 * <li>{@code <prefix>.link.<name>.secure}: true for TLS from the first byte (RFC 7194; default false)</li>
 * <li>{@code <prefix>.link.<name>.password}: where the password for PASS is kept, a credential reference
 * such as {@code @keychain:...}; never the password itself</li>
 * <li>{@code <prefix>.link.<name>.autoConnect}: true to dial at start and again after the link ends (default false)</li>
 * <li>{@code <prefix>.linkRetry}: seconds before an automatic dial is tried again (default 30)</li>
 * <li>{@code <prefix>.linkRetryMax}: the longest wait (default 600 seconds): each failure in a row doubles the wait, from
 * linkRetry up to this, and a link that comes up ends it (decision D105; parley-net's {@link UpstreamHealth})</li>
 * </ul>
 * The connections are made on the server's hub and are served by a {@link ClientSession} that sends PASS and SERVER first.
 * A dial waits for the network on a thread of its own; the thread that retries automatic dials exists only when a server
 * has autoConnect.
 *
 * @author Tony Bringardner
 */
final class LinkDialer implements Closeable {

	/** A server this one may dial */
	static final class Target {
		final String name;
		final String host;
		final int port;
		final boolean secure;
		final String passwordRef;
		final boolean autoConnect;
		/** How many dials in a row failed, and how long to wait for the next (only the hold-off is used) */
		final UpstreamHealth health;

		Target(String name, String host, int port, boolean secure, String passwordRef, boolean autoConnect, UpstreamHealth health) {
			this.name = name;
			this.host = host;
			this.port = port != 0 ? port : secure ? IrcServer.DEFAULT_SECURE_PORT : IrcServer.DEFAULT_PORT;
			this.secure = secure;
			this.passwordRef = passwordRef;
			this.autoConnect = autoConnect;
			this.health = health;
		}
	}

	/** Seconds, the longest wait between automatic dials unless linkRetryMax says otherwise */
	static final long DEFAULT_RETRY_MAX = 600;

	private final IrcServer server;
	private final Map<String, Target> targets = new LinkedHashMap<String, Target>();
	// Connecting can wait for the network, so it is done off the caller's thread; a thread for each dial that is going on
	private final ExecutorService dials = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "irc-dial");
		t.setDaemon(true);
		return t;
	});
	private final Set<String> dialing = new HashSet<String>();
	private final long retryMillis;
	private final ScheduledExecutorService timer;
	private volatile boolean closed;

	/**
	 * Read the settings.
	 *
	 * @throws IOException if a setting is wrong (a name that isn't a server name, no host, a password that is not a reference)
	 */
	LinkDialer(IrcServer server) throws IOException {
		this.server = server;
		long retry = seconds(IrcServer.PROPERTY_LINK_RETRY, 30);
		retryMillis = retry*1000;
		// the first failure waits linkRetry, each failure in a row doubles it, up to linkRetryMax; a link that comes up ends it
		long retryMax = Math.max(retry, seconds(IrcServer.PROPERTY_LINK_RETRY_MAX, DEFAULT_RETRY_MAX))*1000;
		UpstreamHealth.SimplePolicy policy = new UpstreamHealth.SimplePolicy().setMaxTries(0).setMinHoldOff(retryMillis).setMaxHoldOff(retryMax);
		String list = server.setting(IrcServer.PROPERTY_LINKS, null);
		boolean auto = false;
		if( list != null && Records.isRecords(list) ) {
			// links as records: name=irc2.example,host=...,port=...,secure=...,password=...,autoConnect=...
			List<Map<String, String>> records;
			try {
				records = Records.parse(list);
			} catch (IllegalArgumentException e) {
				throw new IOException(server.propertyName(IrcServer.PROPERTY_LINKS)+": "+e.getMessage());
			}
			for (Map<String, String> r : records) {
				auto |= addTarget(r.get("name"), server.propertyName(IrcServer.PROPERTY_LINKS)+" record "+r.get("name")+" ",
						r.get("host"), r.get("port"), r.get("secure"), r.get("password"), r.get("autoConnect"), policy);
			}
		} else if( list != null ) {
			for (String name : list.split(",")) {
				name = name.trim();
				if( name.isEmpty() ) {
					continue;
				}
				String p = server.propertyName("link."+name+".");
				auto |= addTarget(name, p, server.getProperty(p+"host"), server.getProperty(p+"port"), server.getProperty(p+"secure"),
						server.getProperty(p+"password"), server.getProperty(p+"autoConnect"), policy);
			}
		}
		timer = auto ? Executors.newSingleThreadScheduledExecutor(run -> {
			Thread t = new Thread(run, "irc-links");
			t.setDaemon(true);
			return t;
		}) : null;
	}

	/** @return true if the link is dialed automatically; where is what the messages call the link's settings */
	private boolean addTarget(String name, String where, String host, String portText, String secureText, String ref, String autoText,
			UpstreamHealth.SimplePolicy policy) throws IOException {
		if( name == null || !us.bringardner.parley.irc.protocol.IrcSyntax.isServerName(name) ) {
			throw new IOException(server.propertyName(IrcServer.PROPERTY_LINKS)+" names "+name+", which is not a server name");
		}
		if( host == null || host.trim().isEmpty() ) {
			throw new IOException("The link to "+name+" has no host: set "+where+"host");
		}
		int port = 0;
		if( portText != null && !portText.trim().isEmpty() ) {
			try {
				port = Integer.parseInt(portText.trim());
			} catch (NumberFormatException e) {
				throw new IOException(where+"port is "+portText+": it must be a number");
			}
		}
		if( ref != null && !ref.isEmpty() && !CredentialRef.isReference(ref) ) {
			throw new IOException(where+"password must name where the password is kept (@keychain:..., @file:..., @env:...), not hold it");
		}
		boolean autoConnect = autoText != null && Boolean.parseBoolean(autoText.trim());
		targets.put(name.toLowerCase(Locale.ROOT), new Target(name, host.trim(), port,
				secureText != null && Boolean.parseBoolean(secureText.trim()), ref == null || ref.isEmpty() ? null : ref, autoConnect,
				new UpstreamHealth(policy)));
		return autoConnect;
	}

	/** A setting that is a number of seconds */
	private long seconds(String property, long defaultValue) throws IOException {
		String r = server.setting(property, null);
		if( r == null || r.trim().isEmpty() ) {
			return defaultValue;
		}
		try {
			return Math.max(1, Long.parseLong(r.trim()));
		} catch (NumberFormatException e) {
			throw new IOException(server.propertyName(property)+" is "+r+": it must be a number of seconds");
		}
	}

	/** @return the names of the servers that may be dialed */
	List<String> names() {
		List<String> ret = new ArrayList<String>();
		for (Target t : targets.values()) {
			ret.add(t.name);
		}
		return ret;
	}

	/** @return the setting for this name (any case), or null */
	Target find(String name) {
		return name == null ? null : targets.get(name.toLowerCase(Locale.ROOT));
	}

	/** Dial the servers with autoConnect, once the server has started */
	void start() {
		for (Target t : targets.values()) {
			if( t.autoConnect ) {
				schedule(t, 0);
			}
		}
	}

	private void schedule(Target t, long delay) {
		if( closed || timer == null ) {
			return;
		}
		try {
			timer.schedule(() -> {
				try {
					connect(t.name);
				} catch (IOException e) {
					server.logInfo("Link to "+t.name+": "+e.getMessage());
					failed(t);
				}
			}, delay, TimeUnit.MILLISECONDS);
		} catch (java.util.concurrent.RejectedExecutionException e) {
			// closed
		}
	}

	/** The server answered with its own SERVER: the link is up, and the failures before it are forgotten */
	void linked(Target t) {
		t.health.succeeded(System.currentTimeMillis());
	}

	/** A dial failed, or a link ended before the server answered: it counts as a failure, and the next dial waits longer */
	void failed(Target t) {
		t.health.failed();
		if( t.autoConnect ) {
			long wait = nextDelay(t);
			server.logInfo("Link to "+t.name+": the next try is in "+(wait/1000)+" seconds ("+t.health.getConsecutiveFailures()+" in a row)");
			schedule(t, wait);
		}
	}

	/** A link this server dialed has ended: try again later if it should */
	void linkEnded(Target t, boolean wasUp) {
		if( !wasUp ) {
			failed(t);
		} else if( t.autoConnect ) {
			schedule(t, retryMillis);
		}
	}

	/** @return milliseconds to wait before the next automatic dial: what is left of the hold-off the failures so far have earned */
	long nextDelay(Target t) {
		return Math.max(0, t.health.getInactiveUntil()-System.currentTimeMillis());
	}

	private String password(Target t) throws IOException {
		if( t.passwordRef == null ) {
			return "";
		}
		char[] secret = Credentials.secret(t.passwordRef, new CredentialRequest(IrcServer.CREDENTIALS_ID, "link."+t.name+".password", null, null));
		try {
			return new String(secret);
		} finally {
			Arrays.fill(secret, '\0');
		}
	}

	/**
	 * Dial a server and start the link: the connection is made at once (the answer is not waited for) and its session sends
	 * PASS and SERVER; the link is registered when the server answers with its own.
	 *
	 * @return completes when the connection is made, or fails with why not
	 * @throws IOException if there is no such server, it is linked or being dialed already, or the password can't be read
	 */
	CompletableFuture<Void> connect(String name) throws IOException {
		Target t = find(name);
		if( t == null ) {
			throw new IOException("No server named "+name+" is set to be linked");
		}
		IrcNode node = server.getNode();
		if( closed || node == null ) {
			throw new IOException("The server is not running");
		}
		if( node.findServer(t.name) != null ) {
			throw new IOException(t.name+" is linked already");
		}
		synchronized (dialing) {
			if( !dialing.add(t.name.toLowerCase(Locale.ROOT)) ) {
				throw new IOException("Already connecting to "+t.name);
			}
		}
		Hub hub = server.getHub();
		CompletableFuture<Void> ret = new CompletableFuture<Void>();
		// however the dial ends, it is over
		ret.whenComplete((v, e) -> {
			synchronized (dialing) {
				dialing.remove(t.name.toLowerCase(Locale.ROOT));
			}
		});
		try {
			if( hub == null ) {
				throw new IOException("The server is not running");
			}
			String password = password(t);
			HubConnectSettings settings = new HubConnectSettings(t.host, t.port).secure(t.secure)
					.factory(connection -> {
						IrcHubDecoder decoder = new IrcHubDecoder();
						connection.setDecoder(decoder);
						return new HubClientProcessor(new ClientSession(server, t, password), connection, decoder, ret, t.secure);
					});
			dials.execute(() -> {
				try {
					hub.connect(settings);
				} catch (IOException | RuntimeException e) {
					// the connection was never made: no session to say so
					if( ret.completeExceptionally(e) ) {
						failed(t);
					}
				}
			});
		} catch (IOException | RuntimeException e) {
			ret.completeExceptionally(e);
			throw e;
		}
		return ret;
	}

	@Override
	public void close() {
		closed = true;
		if( timer != null ) {
			timer.shutdownNow();
		}
		dials.shutdownNow();
	}
}
