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
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

import us.bringardner.parley.files.credentials.CredentialRef;
import us.bringardner.parley.files.credentials.CredentialRequest;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.credentials.Credentials;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.net.nio.NioServer;

/**
 * An IRC server: a Parley server on one port, serving the clients of an {@link IrcNode} (decisions
 * D6, D17, D45). Like any Parley server, several can run in one deployment, each on its own port
 * with its own settings; TLS is one of those settings. Built on parley-net's {@link NioServer}: each
 * connection gets a {@link ClientSession} and its input is split into messages by
 * {@link IrcMessage#newDecoder()}.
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
public class IrcServer extends NioServer {

	/** The default prefix of the settings (parley.irc.port ...) */
	public static final String PROPERTY_PREFIX = "parley.irc";
	public static final String PROPERTY_PASSWORD = "password";
	public static final String PROPERTY_NUMERIC_005 = "numeric005";
	/** true or false: whether this server runs (a server made with {@link #setEnabledByDefault} false runs only when this is true) */
	public static final String PROPERTY_ENABLED = "enabled";
	public static final String NUMERIC_005_ISUPPORT = "isupport";
	public static final String NUMERIC_005_BOUNCE = "bounce";
	/** RFC 7194 section 1 */
	public static final int DEFAULT_PORT = 6667;
	/** For {@link us.bringardner.parley.files.credentials.CredentialRequest}s: parley.credentials.irc.* */
	public static final String CREDENTIALS_ID = "irc";

	private volatile IrcNode node;
	private volatile byte[] password;
	private volatile boolean isupport = true;
	private volatile boolean enabledByDefault = true;
	private volatile boolean secureByDefault;

	/** Why a server did not start, when its settings say it is not to run: not a failure */
	public static class NotEnabledException extends IOException {
		private static final long serialVersionUID = 1L;

		public NotEnabledException(String message) {
			super(message);
		}
	}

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
		setHandlerFactory(() -> new ClientSession(this));
		setDecoderFactory(IrcMessage::newDecoder);
	}

	/**
	 * @param enabled whether the server runs when {@code <prefix>.enabled} isn't set (true unless changed);
	 *        read when the server starts
	 */
	public void setEnabledByDefault(boolean enabled) {
		this.enabledByDefault = enabled;
	}

	/** @param secure whether the server is secure when {@code <prefix>.secure} isn't set; read when the server starts */
	public void setSecureByDefault(boolean secure) {
		this.secureByDefault = secure;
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
		} catch (NotEnabledException e) {
			logInfo("Server "+getName()+" is off: "+e.getMessage());
			return e;
		} catch (IOException e) {
			logError("Server "+getName()+" not started: "+e.getMessage(), e);
			return e;
		}
	}

	private synchronized void prepare() throws IOException {
		// every decision is made here, once the settings file has been read (not when the server is made)
		String enabled = getProperty(propertyName(PROPERTY_ENABLED));
		boolean on = enabled == null || enabled.trim().isEmpty() ? enabledByDefault : Boolean.parseBoolean(enabled.trim());
		if( !on ) {
			throw new NotEnabledException("it runs only when "+propertyName(PROPERTY_ENABLED)+" is true");
		}
		if( secureByDefault && getProperty(propertyName("secure")) == null ) {
			setSecure(true);
		}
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
		password = readPassword();
		setMaxIdleTime(n.getPingInterval());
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

	/** @return the node this server serves, null before it is set or the server starts */
	public IrcNode getNode() {
		return node;
	}

	/** @param node the node to serve, instead of the one in the DataStore */
	public void setNode(IrcNode node) {
		this.node = node;
	}

	/** @return true if 005 is RPL_ISUPPORT, false if it is RPL_BOUNCE */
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
