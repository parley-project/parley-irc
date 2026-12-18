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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.SSLContext;

import us.bringardner.parley.irc.protocol.IrcHubDecoder;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.core.setting.Records;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.setting.SettingType;

import us.bringardner.parley.files.credentials.CredentialRef;
import us.bringardner.parley.files.credentials.CredentialRequest;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.credentials.Credentials;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.net.server.ParleyServer;
import us.bringardner.parley.net.server.ServerManager;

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
 * The server can have a user registry (the {@code authenticationProvider} setting, or
 * {@link #setUserRegistry}) for its operators; without one it starts anyway, with no operators, and OPER is
 * refused (decision T69). OPER logs the client in against it and the permission {@code admin} makes an
 * operator (decision D48).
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
	/**
	 * The node's settings (name, description, motd, flood limits ...) are this server's settings too, under this prefix, as in
	 * {@code node.name}: what is given wins over the node's {@value IrcNode#SETTINGS_FILE}, which a node needs none of
	 */
	public static final String NODE_PREFIX = "node.";
	public static final String NUMERIC_005_ISUPPORT = "isupport";
	public static final String NUMERIC_005_BOUNCE = "bounce";
	/** RFC 7194 section 1 */
	public static final int DEFAULT_PORT = 6667;
	/** RFC 7194 section 1: the port for TLS from the first byte */
	public static final int DEFAULT_SECURE_PORT = 6697;
	/** For {@link us.bringardner.parley.files.credentials.CredentialRequest}s: parley.credentials.irc.* */
	public static final String CREDENTIALS_ID = "irc";

	private volatile IrcNode node;
	/** true when this server opened the node itself (from its data store), so it lets the node go when it stops */
	private volatile boolean nodeOpened;
	private volatile LinkDialer dialer;
	private volatile byte[] password;
	private volatile boolean isupport = true;
	private volatile boolean linkCompression;
	/** settings an application gave (settingDescriptors), which win over the properties */
	private final Map<String, String> applied = new ConcurrentHashMap<String, String>();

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
		// OPER logs in against the server's user registry (decision D48). Without one the server still starts,
		// with no operators: OPER is refused (decision T69)
		if( getUserRegistry() == null ) {
			logWarn("The IRC server "+getName()+" has no user registry, so it has no operators: OPER is refused. "
					+"Set "+propertyName(AUTHENTICATION_PROVIDER_PROPERTY)+" to the class name of a user registry to have them.");
		}
		IrcNode n = node;
		if( n == null ) {
			FileSource store = getDataStore();
			if( store == null ) {
				throw new IOException("Server "+getName()+" has no data store: set "+propertyName(PROPERTY_DATA_STORE)
						+" to the IRC node's folder, which can hold its "+IrcNode.SETTINGS_FILE);
			}
			n = IrcNode.open(store, this::resolveInDataStore, nodeSettingsGiven());
			node = n;
			nodeOpened = true;
		}
		String mode = setting(PROPERTY_NUMERIC_005, NUMERIC_005_ISUPPORT).trim().toLowerCase(Locale.ROOT);
		if( mode.equals(NUMERIC_005_ISUPPORT) ) {
			isupport = true;
		} else if( mode.equals(NUMERIC_005_BOUNCE) ) {
			isupport = false;
		} else {
			throw new IOException(propertyName(PROPERTY_NUMERIC_005)+" is "+mode+": it must be "+NUMERIC_005_ISUPPORT+" or "+NUMERIC_005_BOUNCE);
		}
		linkCompression = Boolean.parseBoolean(setting(PROPERTY_LINK_COMPRESSION, "false").trim());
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
		String value = setting(PROPERTY_PASSWORD, null);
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
		if( nodeOpened ) {
			// the node is made again, from the settings then given, the next time a server starts
			nodeOpened = false;
			IrcNode n = node;
			node = null;
			IrcNode.release(n);
		}
	}

	/** the node settings this server was given, by the node's names: what an application gave, else this server's properties */
	private Map<String, String> nodeSettingsGiven() {
		Map<String, String> ret = new java.util.TreeMap<String, String>();
		for (String name : IrcNode.KNOWN_SETTINGS) {
			String key = NODE_PREFIX+name;
			String v = applied.containsKey(key) ? applied.get(key) : getProperty(propertyName(key));
			if( v != null && !v.trim().isEmpty() ) {
				ret.put(name, v.trim());
			}
		}
		return ret;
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

	/**
	 * @param key a setting of this class (without the prefix)
	 * @param defaultValue what it is when neither an application nor the properties give it
	 * @return the value an application gave it, else the property, else the default; empty counts as not given
	 */
	String setting(String key, String defaultValue) {
		String ret = applied.containsKey(key) ? applied.get(key) : getProperty(propertyName(key));
		return ret == null || ret.trim().isEmpty() ? defaultValue : ret;
	}

	private void apply(String key, String value) {
		if( value == null || value.trim().isEmpty() ) {
			applied.put(key, "");
		} else {
			applied.put(key, value.trim());
		}
	}

	@Override
	public List<SettingDescriptor> getSettingDescriptors() {
		List<SettingDescriptor> ret = super.getSettingDescriptors();
		ret.add(SettingDescriptor.builder(PROPERTY_PASSWORD, SettingType.SECRET)
				.section(SettingSections.CONNECTIONS)
				.label("Connection password")
				.description("Where the password a client must send with PASS is kept: a reference such as @keychain:..., @file:... or @env:..., never the password itself. "
						+"Empty: PASS is accepted and ignored.")
				.setter(value -> apply(PROPERTY_PASSWORD, value))
				.getter(() -> setting(PROPERTY_PASSWORD, ""))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_NUMERIC_005, SettingType.CHOICE)
				.section("Identity")
				.label("Reply number 005")
				.description("What 005 means: isupport sends the server's features (RPL_ISUPPORT) after a client registers; bounce keeps 005 for RFC 2812's RPL_BOUNCE.")
				.defaultValue(NUMERIC_005_ISUPPORT)
				.allowed(NUMERIC_005_ISUPPORT, NUMERIC_005_BOUNCE)
				.advanced(true)
				.setter(value -> apply(PROPERTY_NUMERIC_005, value))
				.getter(() -> setting(PROPERTY_NUMERIC_005, NUMERIC_005_ISUPPORT))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LINKS, SettingType.RECORDS)
				.section("Links")
				.label("Servers to link to")
				.description("The IRC servers this one may dial, one record for each. The name is the server's name (what it calls itself).")
				.fields(
						SettingDescriptor.builder("name", SettingType.TEXT).label("Server name")
								.description("The name of the server to link to, as it names itself.").required(true).build(),
						SettingDescriptor.builder("host", SettingType.TEXT).label("Host")
								.description("Where to connect: a host name or an address.").required(true).build(),
						SettingDescriptor.builder("port", SettingType.WHOLE_NUMBER).label("Port")
								.description("The port to connect to. Empty is " + DEFAULT_PORT + ", or " + DEFAULT_SECURE_PORT + " with TLS.")
								.min(0).max(65535).build(),
						SettingDescriptor.builder("secure", SettingType.TRUE_FALSE).label("TLS")
								.description("true for TLS from the first byte (RFC 7194).").defaultValue("false").build(),
						SettingDescriptor.builder("password", SettingType.SECRET).label("Link password")
								.description("Where the password sent with PASS is kept: a reference such as @keychain:..., @file:... or @env:..., never the password itself.").build(),
						SettingDescriptor.builder("autoConnect", SettingType.TRUE_FALSE).label("Dial automatically")
								.description("true to dial when this server starts, and again after the link ends.").defaultValue("false").build())
				.sharable(false)
				.setter(value -> apply(PROPERTY_LINKS, value))
				.getter(() -> setting(PROPERTY_LINKS, ""))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LINK_RETRY, SettingType.WHOLE_NUMBER)
				.section("Links")
				.label("Dial again after")
				.description("Seconds before an automatic dial to another server is tried again after it failed. Each failure in a row doubles the wait, up to the longest wait.")
				.defaultValue("30")
				.min(1)
				.advanced(true)
				.setter(value -> apply(PROPERTY_LINK_RETRY, value))
				.getter(() -> setting(PROPERTY_LINK_RETRY, "30"))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LINK_RETRY_MAX, SettingType.WHOLE_NUMBER)
				.section("Links")
				.label("Longest wait to dial again")
				.description("Seconds, the most the wait between automatic dials grows to after failures in a row.")
				.defaultValue(String.valueOf(LinkDialer.DEFAULT_RETRY_MAX))
				.min(1)
				.advanced(true)
				.setter(value -> apply(PROPERTY_LINK_RETRY_MAX, value))
				.getter(() -> setting(PROPERTY_LINK_RETRY_MAX, String.valueOf(LinkDialer.DEFAULT_RETRY_MAX)))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LINK_COMPRESSION, SettingType.TRUE_FALSE)
				.section("Links")
				.label("Compress links")
				.description("Compress the links to and from this server when the other server wants it too (RFC 2813 section 5.3.1.1).")
				.defaultValue("false")
				.advanced(true)
				.setter(value -> apply(PROPERTY_LINK_COMPRESSION, value))
				.getter(() -> setting(PROPERTY_LINK_COMPRESSION, "false"))
				.build());
		addNodeDescriptors(ret);
		return ret;
	}

	private void node(List<SettingDescriptor> list, String name, SettingType type, String label, String description, String defaultValue,
			boolean advanced, Integer min) {
		node(list, name, type, label, description, defaultValue, advanced, min, false, true);
	}

	private void node(List<SettingDescriptor> list, String name, SettingType type, String label, String description, String defaultValue,
			boolean advanced, Integer min, boolean required, boolean sharable) {
		String key = NODE_PREFIX+name;
		SettingDescriptor.Builder b = SettingDescriptor.builder(key, type).label(label).description(description).advanced(advanced)
				.required(required).sharable(sharable).section(nodeSection(name))
				.setter(value -> apply(key, value))
				.getter(() -> setting(key, defaultValue == null ? "" : defaultValue));
		if( defaultValue != null ) {
			b.defaultValue(defaultValue);
		}
		if( min != null ) {
			b.min(min);
		}
		list.add(b.build());
	}

	/** The group of settings a setting of the node belongs to: who the server is, how fast clients may go, and the channels and names they take */
	private static String nodeSection(String name) {
		switch (name) {
		case IrcNode.PROPERTY_REGISTRATION_TIMEOUT:
		case IrcNode.PROPERTY_PING_INTERVAL:
		case IrcNode.PROPERTY_PING_TIMEOUT:
		case IrcNode.PROPERTY_FLOOD_PENALTY:
		case IrcNode.PROPERTY_FLOOD_LIMIT:
		case IrcNode.PROPERTY_MAX_SEND_QUEUE:
			return "Flood and timing";
		case IrcNode.PROPERTY_NICK_LENGTH:
		case IrcNode.PROPERTY_MAX_CHANNELS:
		case IrcNode.PROPERTY_WHOWAS_SIZE:
		case IrcNode.PROPERTY_NICK_DELAY:
		case IrcNode.PROPERTY_CHANNEL_DELAY:
		case IrcNode.PROPERTY_SAFE_LOOK_AHEAD:
		case IrcNode.PROPERTY_REOP_DELAY:
		case IrcNode.PROPERTY_RESERVATION_LIMIT:
			return "Channels and nicknames";
		default:
			return "Identity";
		}
	}

	/** the settings of the node this server serves: they are the ones the node's settings file may hold (see IrcNode.KNOWN_SETTINGS) */
	private void addNodeDescriptors(List<SettingDescriptor> ret) {
		node(ret, IrcNode.PROPERTY_NAME, SettingType.TEXT, "Server name",
				"The name this IRC server calls itself: a host name such as irc.example.com. It starts as irc in the primary domain of the "
				+ "administration. It is what clients and linked servers see, and it has to be the same name in the links of the servers "
				+ "that link to this one; it needs no DNS entry. Servers that link together each need their own.",
				"irc." + ServerManager.PRIMARY_DOMAIN, false, null, true, false);
		node(ret, IrcNode.PROPERTY_DESCRIPTION, SettingType.TEXT, "Description",
				"A line about this server, sent in the replies to INFO, LINKS and WHOIS. Empty: the server's name.", null, false, null);
		node(ret, IrcNode.PROPERTY_NETWORK, SettingType.TEXT, "Network name",
				"The name of the IRC network this server is part of, sent to clients. Empty: none.", null, false, null);
		node(ret, IrcNode.PROPERTY_MOTD, SettingType.FILE_PATH, "Message of the day",
				"The file with the message clients are shown when they connect. Plain text, one line of the message for each line of the file, kept inside this server's data store (a relative path) so whoever writes the message can change it without the administrator; a change is picked up within a few seconds, with no restart. Empty: none.", null, false, null);
		node(ret, IrcNode.PROPERTY_ADMIN_LOCATION_1, SettingType.TEXT, "Admin location 1",
				"The first line ADMIN answers with, usually where the server is.", null, true, null);
		node(ret, IrcNode.PROPERTY_ADMIN_LOCATION_2, SettingType.TEXT, "Admin location 2",
				"The second line ADMIN answers with, usually who runs it.", null, true, null);
		node(ret, IrcNode.PROPERTY_ADMIN_EMAIL, SettingType.TEXT, "Admin e-mail",
				"The address ADMIN answers with, to reach whoever runs the server.", null, true, null);
		node(ret, IrcNode.PROPERTY_NICK_LENGTH, SettingType.WHOLE_NUMBER, "Longest nickname",
				"How many characters a nickname may have.", String.valueOf(us.bringardner.parley.irc.protocol.IrcSyntax.RFC_NICKNAME_LENGTH), true, 1);
		node(ret, IrcNode.PROPERTY_REGISTRATION_TIMEOUT, SettingType.TIME_SPAN, "Time to register",
				"How long a new connection may take to register before it is ended.", "1m", true, null);
		node(ret, IrcNode.PROPERTY_PING_INTERVAL, SettingType.TIME_SPAN, "Ping a quiet client after",
				"How long a connection may be quiet before the server pings it.", "2m", true, null);
		node(ret, IrcNode.PROPERTY_PING_TIMEOUT, SettingType.TIME_SPAN, "Wait for the answer to a ping",
				"How long the server waits for the answer to a ping before it ends the connection.", "2m", true, null);
		node(ret, IrcNode.PROPERTY_FLOOD_PENALTY, SettingType.TIME_SPAN, "Flood penalty",
				"How far each message from a client moves its flood timer on (RFC 2813 section 5.8).", "2s", true, null);
		node(ret, IrcNode.PROPERTY_FLOOD_LIMIT, SettingType.TIME_SPAN, "Flood limit",
				"How far ahead a client's flood timer may run before its messages wait (RFC 2813 section 5.8).", "10s", true, null);
		node(ret, IrcNode.PROPERTY_MAX_SEND_QUEUE, SettingType.WHOLE_NUMBER, "Largest send queue",
				"How many bytes may wait to be sent to one client before it is ended.", String.valueOf(IrcNode.DEFAULT_MAX_SEND_QUEUE), true, 1);
		node(ret, IrcNode.PROPERTY_MAX_CHANNELS, SettingType.WHOLE_NUMBER, "Most channels for a user",
				"How many channels a user may be on at once.", String.valueOf(IrcNode.DEFAULT_MAX_CHANNELS), true, 1);
		node(ret, IrcNode.PROPERTY_WHOWAS_SIZE, SettingType.WHOLE_NUMBER, "Nicknames WHOWAS remembers",
				"How many departed nicknames WHOWAS remembers. 0 is none.", String.valueOf(IrcNode.DEFAULT_WHOWAS_SIZE), true, 0);
		node(ret, IrcNode.PROPERTY_NICK_DELAY, SettingType.WHOLE_NUMBER, "Nickname delay",
				"Seconds a nickname is kept for its user after a split or a KILL (RFC 2813 sections 4.1.6 and 5.7). 0 is off.", "0", true, 0);
		node(ret, IrcNode.PROPERTY_CHANNEL_DELAY, SettingType.WHOLE_NUMBER, "Channel delay",
				"Seconds a channel that lost an operator to a split stays unavailable (RFC 2811 sections 3.1 and 5.1). 0 is off.", "0", true, 0);
		node(ret, IrcNode.PROPERTY_SAFE_LOOK_AHEAD, SettingType.WHOLE_NUMBER, "Safe channel look-ahead",
				"Seconds a short name stays unavailable for new safe channels after a safe channel of that name lost members to a split "
				+ "(RFC 2811 section 5.2.3). It only applies with a channel delay.", String.valueOf(IrcNode.DEFAULT_SAFE_LOOK_AHEAD), true, 0);
		node(ret, IrcNode.PROPERTY_REOP_DELAY, SettingType.WHOLE_NUMBER, "Reop delay",
				"Seconds without an operator before mode r gives one back (RFC 2811 sections 4.2.7 and 5.2.5). 0 is off.", "0", true, 0);
		node(ret, IrcNode.PROPERTY_RESERVATION_LIMIT, SettingType.WHOLE_NUMBER, "Most reservations",
				"How many nicknames, and how many channels, the delays can keep at once.", String.valueOf(IrcNode.DEFAULT_RESERVATION_LIMIT), true, 1);
	}

	/** also what only this server can say is wrong: a password that is not a reference, a link that is not a server name */
	@Override
	public List<SettingProblem> validateSettings(Map<String, String> values) {
		List<SettingProblem> ret = new ArrayList<SettingProblem>(super.validateSettings(values));
		String password = values.get(propertyName(PROPERTY_PASSWORD));
		if( password != null && !password.trim().isEmpty() && !CredentialRef.isReference(password.trim()) ) {
			ret.add(new SettingProblem(propertyName(PROPERTY_PASSWORD),
					"must name where the password is kept (@keychain:..., @file:..., @env:...), not hold it"));
		}
		String nodeName = values.get(propertyName(NODE_PREFIX+IrcNode.PROPERTY_NAME));
		if( nodeName != null && !nodeName.trim().isEmpty() && !IrcNode.isServerName(nodeName.trim()) ) {
			ret.add(new SettingProblem(propertyName(NODE_PREFIX+IrcNode.PROPERTY_NAME),
					"must be the host name of this server: letters, digits, - and ., with at least one dot, such as irc.example.com"));
		}
		String links = values.get(propertyName(PROPERTY_LINKS));
		if( links != null && Records.isRecords(links) ) {
			try {
				for (Map<String, String> link : Records.parse(links)) {
					String name = link.get("name");
					if( name != null && !name.isEmpty() && !us.bringardner.parley.irc.protocol.IrcSyntax.isServerName(name) ) {
						ret.add(new SettingProblem(propertyName(PROPERTY_LINKS), name+" is not a server name"));
					}
					String ref = link.get("password");
					if( ref != null && !ref.isEmpty() && !CredentialRef.isReference(ref) ) {
						ret.add(new SettingProblem(propertyName(PROPERTY_LINKS),
								"the password of the link to "+name+" must name where it is kept (@keychain:..., @file:..., @env:...), not hold it"));
					}
				}
			} catch (IllegalArgumentException e) {
				// the descriptor has already said what is wrong with the form
			}
		} else if( links != null ) {
			for (String name : links.split(",")) {
				name = name.trim();
				if( !name.isEmpty() && !us.bringardner.parley.irc.protocol.IrcSyntax.isServerName(name) ) {
					ret.add(new SettingProblem(propertyName(PROPERTY_LINKS), name+" is not a server name"));
				}
			}
		}
		return ret;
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

	/** @return {@value #SHORT_NAME}: an administration tool starts the data store of this kind of server with it */
	@Override
	public String getShortName() {
		return SHORT_NAME;
	}

	/** The short name of this kind of server */
	public static final String SHORT_NAME = "irc";
}
