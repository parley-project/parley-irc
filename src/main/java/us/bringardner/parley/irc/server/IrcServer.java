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

import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

import javax.net.ssl.SSLContext;

import us.bringardner.parley.irc.protocol.IrcHubDecoder;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubTlsProfile;

import us.bringardner.parley.files.credentials.CredentialRef;
import us.bringardner.parley.files.credentials.CredentialRequest;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.credentials.Credentials;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.net.server.ParleyServer;

/**
 * An IRC server: a Parley server on one port, serving the clients of an {@link IrcNode} (decisions
 * D6, D17, D45). Like any Parley server, several can run in one deployment, each on its own port
 * with its own settings; TLS is one of those settings. Built on parley-net's {@link ParleyServer}, so it
 * can listen on several ports, each secure or not: each connection the hub gives it gets a {@link ClientSession} and its
 * input is split into messages by {@link IrcMessage#newDecoder()}. The links it dials ({@link LinkDialer}) are made
 * on the hub.
 * <p>
 * All the server's storage is in its DataStore (the {@code dataStore} setting, or
 * {@link #setDataStore}): the IRC node's folder is the DataStore, with the node's
 * {@value IrcNode#SETTINGS_FILE} at its root. Servers given the same DataStore share one node. A
 * server without a DataStore needs {@link #setNode(IrcNode)} to give it the node.
 * <p>
 * Settings, under the server's prefix ({@value #PROPERTY_PREFIX} by default):
 * <ul>
 * <li>{@code port}: default {@value #DEFAULT_PORT} (decision D18)</li>
 * <li>{@code password}: where the connection password PASS must give is kept, a reference
 *     ({@code @keychain:...}, {@code @file:...}, {@code @env:...}), never the password itself: a
 *     plain value stops the server from starting. None: PASS is accepted and ignored
 *     (decisions D21, D36)</li>
 * <li>{@code numeric005}: {@code isupport} (the default) sends RPL_ISUPPORT after registering;
 *     {@code bounce} keeps 005 for RFC 2812's RPL_BOUNCE (decisions D4, D11)</li>
 * </ul>
 * plus the settings of every parley-net server (dataStore, bindAddress, maxConnections,
 * maxConnectionsPerClient, allowedClients ...).
 * <p>
 * The server needs a user registry (the {@code authenticationProvider} setting, or
 * {@link #setUserRegistry}); without one it doesn't start. OPER logs the client in against it and
 * the permission {@code admin} makes an operator (decision D48).
 * <p>
 * IRC clients don't log in, so the server's loginTimeLimit doesn't apply; the node's
 * registrationTimeout does instead. A wrong PASS is a refused login to the framework
 * ({@code refuseLogin}), so repeated failures from one address are slowed and banned as they are
 * for every other Parley server.
 *
 * @author Tony Bringardner
 */
public class IrcServer extends ParleyServer {

	/** The default prefix of the settings (parley.irc.port ...) */
	public static final String PROPERTY_PREFIX = "parley.irc";
	public static final String PROPERTY_PASSWORD = "password";
	public static final String PROPERTY_NUMERIC_005 = "numeric005";
	/** The names of the servers this one may dial, separated by commas (see {@link LinkDialer}) */
	public static final String PROPERTY_LINKS = "links";
	/** Seconds before an automatic dial is tried again (default 30) */
	public static final String PROPERTY_LINK_RETRY = "linkRetry";
	/** Seconds, the longest wait before an automatic dial is tried again after failures in a row (default 600) */
	public static final String PROPERTY_LINK_RETRY_MAX = "linkRetryMax";
	/** true: links to and from this server are compressed when the other server wants it too (RFC 2813 section 5.3.1.1; default false) */
	public static final String PROPERTY_LINK_COMPRESSION = "linkCompression";
	public static final String NUMERIC_005_ISUPPORT = "isupport";
	public static final String NUMERIC_005_BOUNCE = "bounce";
	/** RFC 7194 section 1 */
	public static final int DEFAULT_PORT = 6667;
	/** RFC 7194 section 1: the port for TLS from the first byte */
	public static final int DEFAULT_SECURE_PORT = 6697;
	/** For {@link us.bringardner.parley.files.credentials.CredentialRequest}s: parley.credentials.irc.* */
	public static final String CREDENTIALS_ID = "irc";

	private volatile IrcNode node;
	private volatile LinkDialer dialer;
	private volatile byte[] password;
	private volatile boolean isupport = true;
	private volatile boolean linkCompression;

	/** A server with the {@value #PROPERTY_PREFIX} settings */
	public IrcServer() {
		this(PROPERTY_PREFIX, DEFAULT_PORT);
	}

	/**
	 * @param prefix the prefix of this server's settings, e.g. parley.irc
	 * @param defaultPort the port when {@code <prefix>.port} isn't set
	 */
	public IrcServer(String prefix, int defaultPort) {
		setPropertyPrefix(prefix);
		setName(prefix);
		// not setPort: the port setting is read when the server starts, after its settings file
		setDefaultPort(defaultPort);
		setProcessorFactory((connection, session) -> {
			IrcHubDecoder decoder = new IrcHubDecoder();
			connection.setDecoder(decoder);
			return new HubClientProcessor(new ClientSession(this), connection, session, decoder);
		});
	}

	/**
	 * A link this server dials over TLS needs no key store of its own: with none, the connection gets a profile that trusts
	 * what the server's trust managers do (the framework gives none without a key store, as it can't offer TLS then).
	 */
	@Override
	public HubTlsProfile getTlsProfile(HubListener listener) {
		HubTlsProfile ret = super.getTlsProfile(listener);
		if( ret != null || listener != null ) {
			return ret;
		}
		return new HubTlsProfile() {
			@Override
			public SSLContext getSslContext() {
				try {
					SSLContext c = SSLContext.getInstance(getProtocol());
					c.init(null, getTrustManagers(), getSecureRandom());
					return c;
				} catch (GeneralSecurityException e) {
					throw new IllegalStateException("TLS can't be used: "+e.getMessage(), e);
				}
			}
		};
	}

	/**
	 * A quiet connection is not ended: the server pings it after the node's pingInterval and ends it when the PONG doesn't come
	 * (see {@link HubClientProcessor}). The framework's maxIdleTime ends a connection at once, so it is off unless it is set.
	 */
	@Override
	protected long getDefaultMaxIdleTime() {
		return 0;
	}

	/** IRC clients register instead of logging in (decision D22) */
	@Override
	protected boolean isLoginRequired() {
		return false;
	}

	/**
	 * Once the framework has made the DataStore: find the node in it and read this server's
	 * settings. A problem with them stops the server, with the reason.
	 */
	@Override
	protected Throwable prepareToStart() {
		Throwable ret = super.prepareToStart();
		if( ret != null ) {
			return ret;
		}
		try {
			prepare();
			return null;
		} catch (IOException e) {
			logError("Server "+getName()+" not started: "+e.getMessage(), e);
			return e;
		}
	}

	private synchronized void prepare() throws IOException {
		// OPER logs in against the server's user registry (decision D48), so one is required
		if( getUserRegistry() == null ) {
			String setting = propertyName(AUTHENTICATION_PROVIDER_PROPERTY);
			throw new IOException("The IRC server "+getName()+" was not started because it has no user registry. "
					+"An IRC server needs one: the OPER command checks an operator's name and password against it, "
					+"and only a user who holds the 'admin' permission there becomes an IRC operator. "
					+"To fix it, set "+setting+" to the class name of a user registry "
					+"(for example us.bringardner.parley.net.server.PropertiesUserRegistry), "
					+"or call setUserRegistry(...) before starting the server.");
		}
		IrcNode n = node;
		if( n == null ) {
			FileSource store = getDataStore();
			if( store == null ) {
				throw new IOException("Server "+getName()+" has no data store: set "+propertyName(PROPERTY_DATA_STORE)
						+" to the IRC node's folder, which holds its "+IrcNode.SETTINGS_FILE);
			}
			n = IrcNode.open(store, this::resolveInDataStore);
			node = n;
		}
		String mode = getProperty(propertyName(PROPERTY_NUMERIC_005), NUMERIC_005_ISUPPORT).trim().toLowerCase(Locale.ROOT);
		if( mode.equals(NUMERIC_005_ISUPPORT) ) {
			isupport = true;
		} else if( mode.equals(NUMERIC_005_BOUNCE) ) {
			isupport = false;
		} else {
			throw new IOException(propertyName(PROPERTY_NUMERIC_005)+" is "+mode+": it must be "+NUMERIC_005_ISUPPORT+" or "+NUMERIC_005_BOUNCE);
		}
		linkCompression = Boolean.parseBoolean(getProperty(propertyName(PROPERTY_LINK_COMPRESSION), "false").trim());
		password = readPassword();
		LinkDialer old = dialer;
		if( old != null ) {
			old.close();
		}
		LinkDialer d = new LinkDialer(this);
		dialer = d;
		d.start();
	}

	private byte[] readPassword() throws IOException {
		String value = getProperty(propertyName(PROPERTY_PASSWORD));
		if( value == null || value.isEmpty() ) {
			return null;
		}
		if( !CredentialRef.isReference(value) ) {
			throw new IOException(propertyName(PROPERTY_PASSWORD)+" must name where the password is kept (@keychain:..., @file:..., @env:...), not hold it");
		}
		char[] secret = Credentials.secret(value, new CredentialRequest(CREDENTIALS_ID, PROPERTY_PASSWORD, null, null));
		try {
			java.nio.ByteBuffer b = StandardCharsets.UTF_8.encode(CharBuffer.wrap(secret));
			byte[] ret = new byte[b.remaining()];
			b.get(ret);
			return ret;
		} finally {
			Arrays.fill(secret, '\0');
		}
	}

	/** @return the servers this one may dial (decision D76), null before the server is prepared */
	LinkDialer getDialer() {
		return dialer;
	}

	@Override
	public void stop() {
		LinkDialer d = dialer;
		if( d != null ) {
			d.close();
		}
		super.stop();
	}

	/** @return the node this server serves, null before it is set or the server starts */
	public IrcNode getNode() {
		return node;
	}

	/** @param node the node to serve, instead of the one in the DataStore */
	public void setNode(IrcNode node) {
		this.node = node;
	}

	/**
	 * What the host application does when an IRC operator sends REHASH, DIE or RESTART (RFC 2812 sections 4.1 to 4.3;
	 * decision D98). The server never stops or restarts anything itself: it asks the host, which decides.
	 */
	@FunctionalInterface
	public interface OperatorHook {
		/** @param operator the nickname of the operator who sent the command */
		void run(String operator);
	}

	private volatile OperatorHook rehashHook;
	private volatile OperatorHook dieHook;
	private volatile OperatorHook restartHook;

	/** Called after the server has read its message of the day again, so the host can read what else it has; may be null */
	public void setRehashHook(OperatorHook hook) {
		rehashHook = hook;
	}

	/** Called when an operator sends DIE; with none set DIE is an unknown command (421). May be null */
	public void setDieHook(OperatorHook hook) {
		dieHook = hook;
	}

	/** Called when an operator sends RESTART; with none set RESTART is an unknown command (421). May be null */
	public void setRestartHook(OperatorHook hook) {
		restartHook = hook;
	}

	OperatorHook getRehashHook() {
		return rehashHook;
	}

	OperatorHook getDieHook() {
		return dieHook;
	}

	OperatorHook getRestartHook() {
		return restartHook;
	}

	/** @return true if 005 is RPL_ISUPPORT, false if it is RPL_BOUNCE */
	public boolean isLinkCompression() {
		return linkCompression;
	}

	public boolean isIsupport() {
		return isupport;
	}

	/** @return true if PASS must give the connection password */
	public boolean isPasswordRequired() {
		return password != null;
	}

	/** @return true if the password PASS gave is this server's (always true when there is none) */
	boolean checkPassword(String given) {
		byte[] p = password;
		if( p == null ) {
			return true;
		}
		return given != null && MessageDigest.isEqual(p, given.getBytes(StandardCharsets.UTF_8));
	}
}
