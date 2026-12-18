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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.core.BuildInfo;
import us.bringardner.parley.core.SettingsFile;
import us.bringardner.parley.core.cache.ExpiringCache;
import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.io.IoUtils;
import us.bringardner.parley.irc.protocol.CaseMapping;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Prefix;

/**
 * The RFC's "IRC server" (RFC 2812 section 1.1): its name, its users and its channels, shared by
 * every {@link IrcServer} that is given it (decisions D6, D45). An {@code IrcServer} is a Parley
 * server like any other; the node is what those servers share, not a second kind of server.
 * <p>
 * A node lives in a folder, which is the DataStore of the server that opens it (decision D45): its
 * settings are in the fixed file {@value #SETTINGS_FILE} inside that folder (decisions D19, D42),
 * and the other files it keeps (the MOTD now) are named by its settings. Servers share a node when
 * they are given the same DataStore. Inside the file the names have no prefix:
 * <ul>
 * <li>{@code name}: the server's name, e.g. irc.example.net; required, no default</li>
 * <li>{@code description}: for LINKS and WHOIS (default: the name)</li>
 * <li>{@code network}: the network's name, sent as NETWORK in 005 (default: none)</li>
 * <li>{@code motd}: the message of the day's file: a path inside the DataStore, or a
 *     {@code filesource:} URL used as it is. None: an empty message of the day (375 and 376, never an error)</li>
 * <li>{@code nickLength}: the longest nickname (default 9, RFC 2812)</li>
 * <li>{@code registrationTimeout}: how long a connection has to register (default 60s)</li>
 * <li>{@code pingInterval}: quiet time before the server sends PING (default 2m)</li>
 * <li>{@code pingTimeout}: how long the client has to answer it (default 2m)</li>
 * <li>{@code floodPenalty}, {@code floodLimit}: flood control (RFC 2813 section 5.8, defaults 2s
 *     and 10s)</li>
 * <li>{@code maxSendQueue}: bytes waiting to be sent to a client before it is dropped
 *     (default 1048576)</li>
 * <li>{@code maxChannels}: the most channels a user may be on at once (default 10)</li>
 * <li>{@code whowasSize}: how many departed nicknames WHOWAS remembers (default 100; 0 turns it off)</li>
 * <li>{@code nickDelay}: seconds a nickname is kept for its user after a split or a KILL (default 0, off)</li>
 * <li>{@code channelDelay}: seconds a channel that lost an operator to a split stays unavailable (default 0, off)</li>
 * <li>{@code reservationLimit}: how many nicknames, and how many channels, the delays above can keep at once (default 10000);
 *     when one is full the entry used least recently is dropped, which ends that delay early</li>
 * <li>{@code reopDelay}: seconds without an operator before mode r gives one back (default 0, off)</li>
 * <li>{@code adminLocation1}, {@code adminLocation2}, {@code adminEmail}: what ADMIN shows
 *     (none set: 423 ERR_NOADMININFO)</li>
 * </ul>
 * The settings file is read the way every Parley settings file is: {@code parley.include=other.properties} brings in another file
 * (the settings after it win), and the warning for an unknown setting names the file it is in.
 * Durations carry their unit (250ms, 30s, 5m, 1h); a bare number is milliseconds. The settings
 * are read once, when the node is made. A name the node doesn't know is logged as a warning, naming
 * the file, and ignored (decision D37), so a misspelled setting doesn't silently give its default.
 * <p>
 * Use {@link #open(FileSource, PathResolver)} so servers with the same DataStore share one node, or
 * make one with {@link #IrcNode(Properties)} and give it to each server
 * ({@link IrcServer#setNode(IrcNode)}).
 *
 * @author Tony Bringardner
 */
public class IrcNode extends BaseObject {

	public static final String PROPERTY_NAME = "name";
	public static final String PROPERTY_DESCRIPTION = "description";
	public static final String PROPERTY_NETWORK = "network";
	public static final String PROPERTY_MOTD = "motd";
	public static final String PROPERTY_NICK_LENGTH = "nickLength";
	public static final String PROPERTY_REGISTRATION_TIMEOUT = "registrationTimeout";
	public static final String PROPERTY_PING_INTERVAL = "pingInterval";
	public static final String PROPERTY_PING_TIMEOUT = "pingTimeout";
	public static final String PROPERTY_FLOOD_PENALTY = "floodPenalty";
	public static final String PROPERTY_FLOOD_LIMIT = "floodLimit";
	public static final String PROPERTY_MAX_SEND_QUEUE = "maxSendQueue";
	public static final String PROPERTY_MAX_CHANNELS = "maxChannels";
	public static final String PROPERTY_WHOWAS_SIZE = "whowasSize";
	/** Seconds a nickname is kept for its user after a split or a KILL (RFC 2813 4.1.6, 5.7); 0 is off */
	public static final String PROPERTY_NICK_DELAY = "nickDelay";
	/** Seconds a channel that lost an operator to a split stays unavailable (RFC 2811 3.1, 5.1); 0 is off */
	public static final String PROPERTY_CHANNEL_DELAY = "channelDelay";
	/**
	 * Seconds a short name stays unavailable for new safe channels after a safe channel of that name lost members to a split
	 * (RFC 2811 section 5.2.3, the look-ahead); it only applies with a channel delay, and is never shorter than it. Default 3 days.
	 */
	public static final String PROPERTY_SAFE_LOOK_AHEAD = "safeChannelLookAhead";
	public static final int DEFAULT_SAFE_LOOK_AHEAD = 3*24*3600;
	/** Seconds without an operator before mode r gives one back (RFC 2811 4.2.7, 5.2.5); 0 is off */
	public static final String PROPERTY_REOP_DELAY = "reopDelay";
	/** How many nicknames, and how many channels, the delays can keep at once; the one used least recently goes when it is full */
	public static final String PROPERTY_RESERVATION_LIMIT = "reservationLimit";
	public static final int DEFAULT_RESERVATION_LIMIT = 10_000;
	public static final String PROPERTY_ADMIN_LOCATION_1 = "adminLocation1";
	public static final String PROPERTY_ADMIN_LOCATION_2 = "adminLocation2";
	public static final String PROPERTY_ADMIN_EMAIL = "adminEmail";

	/** The node's settings file, in its folder (decisions D39, D42) */
	public static final String SETTINGS_FILE = "node.properties";

	/** Every name the node's settings may hold (decision D37) */
	public static final Set<String> KNOWN_SETTINGS = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
			PROPERTY_NAME, PROPERTY_DESCRIPTION, PROPERTY_NETWORK, PROPERTY_MOTD, PROPERTY_NICK_LENGTH,
			PROPERTY_REGISTRATION_TIMEOUT, PROPERTY_PING_INTERVAL, PROPERTY_PING_TIMEOUT,
			PROPERTY_FLOOD_PENALTY, PROPERTY_FLOOD_LIMIT, PROPERTY_MAX_SEND_QUEUE, PROPERTY_MAX_CHANNELS,
			PROPERTY_WHOWAS_SIZE, PROPERTY_NICK_DELAY, PROPERTY_CHANNEL_DELAY, PROPERTY_SAFE_LOOK_AHEAD, PROPERTY_REOP_DELAY,
			PROPERTY_RESERVATION_LIMIT, PROPERTY_ADMIN_LOCATION_1, PROPERTY_ADMIN_LOCATION_2, PROPERTY_ADMIN_EMAIL)));

	public static final long DEFAULT_REGISTRATION_TIMEOUT = 60_000;
	/** The node's name when its settings don't give one (decision T68) */
	public static final String DEFAULT_NAME = "irc.localhost";
	public static final long DEFAULT_PING_INTERVAL = 120_000;
	public static final long DEFAULT_PING_TIMEOUT = 120_000;
	/** RFC 2813 section 5.8: each message moves the client's timer 2 seconds on */
	public static final long DEFAULT_FLOOD_PENALTY = 2_000;
	/** RFC 2813 section 5.8: a client's timer may run up to 10 seconds ahead */
	public static final long DEFAULT_FLOOD_LIMIT = 10_000;
	public static final int DEFAULT_MAX_SEND_QUEUE = 1024*1024;
	/** The most channels a user may be on at once (sent as CHANLIMIT) */
	public static final int DEFAULT_MAX_CHANNELS = 10;
	/** How many departed nicknames WHOWAS remembers */
	public static final int DEFAULT_WHOWAS_SIZE = 100;
	/** The user modes this server knows (RFC 2812 section 3.1.5) */
	public static final String USER_MODES = "aiwroOs";
	/** The channel modes of stage 1 (RFC 2811 section 4) */
	public static final String CHANNEL_MODES = "biklmnopstv";

	/** The longest MOTD line sent (RFC 2812 section 3.4.1) */
	private static final int MOTD_LINE_LENGTH = 80;

	private static final ConcurrentHashMap<String, IrcNode> OPEN = new ConcurrentHashMap<String, IrcNode>();

	/**
	 * Turns the text of a setting that names a file into a FileSource. The server does it, because
	 * only a server knows how its DataStore is used ({@code resolveInDataStore}).
	 */
	@FunctionalInterface
	public interface PathResolver {
		FileSource resolve(String text) throws IOException;
	}

	private final FileSource folder;
	private final PathResolver resolver;
	private final String location;
	private final List<String> unknownSettings;
	private final String name;
	private final Prefix prefix;
	private final long created = System.currentTimeMillis();
	private final CaseMapping caseMapping = CaseMapping.RFC1459;
	private volatile List<String> motd;
	private final int nickLength;
	private final long registrationTimeout;
	private final long pingInterval;
	private final long pingTimeout;
	private final long floodPenalty;
	private final long floodLimit;
	private final int maxSendQueue;
	private final int maxChannels;
	private final int whowasSize;
	private final long nickDelay;
	private final long channelDelay;
	private final long safeLookAhead;
	private final long reopDelay;
	private final int reservationLimit;

	/** A nickname that was in use: what WHOWAS answers (RFC 2812 section 3.6.3) */
	static final class PastUser {
		final String nick;
		final String user;
		final String host;
		final String realName;
		final long left = System.currentTimeMillis();
		/** the nickname it was changed to, or null if the user left */
		final String changedTo;

		PastUser(String nick, String user, String host, String realName, String changedTo) {
			this.changedTo = changedTo;
			this.nick = nick;
			this.user = user;
			this.host = host;
			this.realName = realName;
		}
	}

	// Newest first, at most whowasSize
	private final java.util.ArrayDeque<PastUser> history = new java.util.ArrayDeque<PastUser>();
	// What STATS m shows: for each command the times it was used and the bytes it came in
	private final ConcurrentHashMap<String, long[]> commandCounts = new ConcurrentHashMap<String, long[]>();

	// Nicknames in use, registered or not, by their case-folded form
	private final ConcurrentHashMap<String, ClientSession> nicks = new ConcurrentHashMap<String, ClientSession>();
	private final ConcurrentHashMap<String, IrcUser> users = new ConcurrentHashMap<String, IrcUser>();
	private final AtomicInteger unregistered = new AtomicInteger();
	private final ConcurrentHashMap<String, IrcChannel> channels = new ConcurrentHashMap<String, IrcChannel>();

	/** The settings this node was made with: they are read before the system properties and the properties files */
	private final Properties nodeSettings;

	/**
	 * A node from its settings (see the class comment).
	 *
	 * @param settings the node's settings
	 * @throws IOException if the name is missing or not a valid server name, or the MOTD can't be read
	 */
	public IrcNode(Properties settings) throws IOException {
		this(settings, null, null);
	}

	/**
	 * A node from its settings, with its folder and the way to find the files they name.
	 *
	 * @param settings the node's settings
	 * @param folder the node's folder (the DataStore), or null
	 * @param resolver finds a file from the text of a setting; null: the text is a path or
	 *        {@code filesource:} URL as {@link FileSource#of(String)} reads it
	 * @throws IOException if the name is missing or not a valid server name, or the MOTD can't be read
	 */
	public IrcNode(Properties settings, FileSource folder, PathResolver resolver) throws IOException {
		this(settings, null, folder, resolver);
	}

	/**
	 * A node from settings read from its settings file: {@code origins} says which file each is in (the settings file, or a file it
	 * includes), as {@link SettingsFile#getOrigins()} does, so a warning can name it.
	 */
	private IrcNode(Properties settings, Map<String, String> origins, FileSource folder, PathResolver resolver) throws IOException {
		if( settings == null ) {
			settings = new Properties();
		}
		this.nodeSettings = settings;
		setPropertyPrefix("");
		this.folder = folder;
		this.resolver = resolver;
		this.location = folder == null ? null : folder.getChild(SETTINGS_FILE).getAbsolutePath();
		unknownSettings = findUnknown(settings, origins);
		String n = getProperty(PROPERTY_NAME);
		if( n == null || n.trim().isEmpty() ) {
			n = DEFAULT_NAME;
			logWarn("The IRC node"+where()+" has no "+PROPERTY_NAME+", so its name is "+DEFAULT_NAME+": set "+PROPERTY_NAME
					+" in "+SETTINGS_FILE+", or the server's "+IrcServer.NODE_PREFIX+PROPERTY_NAME+" setting, to give it the name of its host");
		}
		n = n.trim();
		if( !isServerName(n) ) {
			throw new IOException("The IRC node's "+PROPERTY_NAME+" ("+n+")"+where()+" isn't a valid server name");
		}
		name = n;
		prefix = Prefix.server(name);
		nickLength = Math.max(1, getIntProperty(PROPERTY_NICK_LENGTH, IrcSyntax.RFC_NICKNAME_LENGTH));
		registrationTimeout = getDuration(PROPERTY_REGISTRATION_TIMEOUT, DEFAULT_REGISTRATION_TIMEOUT);
		pingInterval = getDuration(PROPERTY_PING_INTERVAL, DEFAULT_PING_INTERVAL);
		pingTimeout = getDuration(PROPERTY_PING_TIMEOUT, DEFAULT_PING_TIMEOUT);
		floodPenalty = Math.max(0, getDuration(PROPERTY_FLOOD_PENALTY, DEFAULT_FLOOD_PENALTY));
		floodLimit = Math.max(0, getDuration(PROPERTY_FLOOD_LIMIT, DEFAULT_FLOOD_LIMIT));
		maxSendQueue = getIntProperty(PROPERTY_MAX_SEND_QUEUE, DEFAULT_MAX_SEND_QUEUE);
		maxChannels = Math.max(1, getIntProperty(PROPERTY_MAX_CHANNELS, DEFAULT_MAX_CHANNELS));
		whowasSize = Math.max(0, getIntProperty(PROPERTY_WHOWAS_SIZE, DEFAULT_WHOWAS_SIZE));
		nickDelay = Math.max(0, getIntProperty(PROPERTY_NICK_DELAY, 0))*1000L;
		channelDelay = Math.max(0, getIntProperty(PROPERTY_CHANNEL_DELAY, 0))*1000L;
		reopDelay = Math.max(0, getIntProperty(PROPERTY_REOP_DELAY, 0))*1000L;
		safeLookAhead = Math.max(0, getIntProperty(PROPERTY_SAFE_LOOK_AHEAD, DEFAULT_SAFE_LOOK_AHEAD))*1000L;
		reservationLimit = Math.max(1, getIntProperty(PROPERTY_RESERVATION_LIMIT, DEFAULT_RESERVATION_LIMIT));
		reserved = new ExpiringCache<String, Boolean>(reservationLimit, this::nanos);
		delayed = new ExpiringCache<String, Boolean>(reservationLimit, this::nanos);
		motd = readMotd();
	}

	/**
	 * The node in a folder: the same node for every caller that names the same folder, so the
	 * servers of one JVM that share a DataStore share it (decisions D24, D45).
	 *
	 * @param dir the node's folder, a server's DataStore; its settings are in
	 *        {@value #SETTINGS_FILE} inside it
	 * @param resolver finds the files the settings name (the server's {@code resolveInDataStore})
	 * @throws IOException if the settings file can't be read or its settings are wrong
	 */
	public static IrcNode open(FileSource dir, PathResolver resolver) throws IOException {
		return open(dir, resolver, Collections.<String, String>emptyMap());
	}

	/**
	 * Like {@link #open(FileSource, PathResolver)}, with settings the server was given (by an application, or in its own
	 * properties) that win over the ones in the node's settings file. Each call that returns a node must be matched by a
	 * {@link #release(IrcNode)} when the server stops, and the node is made again, from the file and the settings then given,
	 * when its last server has stopped. A server that opens a node other servers already use gets that node, with the
	 * settings it was made with, and a warning when the settings this server gave are not the same.
	 *
	 * @param overrides the node settings the server was given, by name (see {@link #KNOWN_SETTINGS}); empty ones are not given
	 */
	public static IrcNode open(FileSource dir, PathResolver resolver, Map<String, String> overrides) throws IOException {
		if( dir == null ) {
			throw new IOException("No IRC node folder");
		}
		Map<String, String> given = new java.util.TreeMap<String, String>();
		if( overrides != null ) {
			overrides.forEach((k, v) -> {
				if( v != null && !v.trim().isEmpty() ) {
					given.put(k, v.trim());
				}
			});
		}
		String key = dir.getAbsolutePath();
		synchronized (OPEN) {
			IrcNode ret = OPEN.get(key);
			if( ret == null ) {
				SettingsFile file = load(dir);
				Properties settings = new Properties();
				if( file != null ) {
					settings.putAll(file.getProperties());
				}
				settings.putAll(given);
				ret = new IrcNode(settings, file == null ? null : file.getOrigins(), dir, resolver);
				ret.given = given;
				OPEN.put(key, ret);
			} else if( !given.equals(ret.given) ) {
				ret.logWarn("The IRC node"+ret.where()+" is already running for another server, with its settings: the settings this server gives it are ignored until every server that uses it has stopped");
			}
			ret.uses++;
			return ret;
		}
	}

	/** What a server does when it stops, for each node it opened: the node is forgotten when no server uses it any more */
	public static void release(IrcNode node) {
		if( node == null || node.folder == null ) {
			return;
		}
		synchronized (OPEN) {
			if( --node.uses <= 0 ) {
				OPEN.remove(node.folder.getAbsolutePath(), node);
			}
		}
	}

	/** the settings the servers gave when the node was made (they win over the file's), by name */
	private volatile Map<String, String> given = Collections.emptyMap();
	/** how many servers have it open */
	private int uses;

	/**
	 * The node's settings file, read the way every Parley settings file is (core's {@link BaseObject#readSettingsFile}):
	 * {@code parley.include} brings in other files (its name may have {@code ${name}} variables), and the file says which file each
	 * setting is in, or null when the folder has no settings file
	 */
	private static SettingsFile load(FileSource dir) throws IOException {
		if( !dir.isDirectory() ) {
			throw new IOException("The IRC node's folder "+dir.getAbsolutePath()+" doesn't exist or isn't a folder");
		}
		FileSource file = dir.getChild(SETTINGS_FILE);
		if( !file.exists() ) {
			// a node needs no settings file: every setting has a default (decision T68)
			return null;
		}
		return readSettingsFile(file.toURI().toString());
	}

	/** A file the node keeps, from the text of the setting that names it */
	private FileSource nodeFile(String text) throws IOException {
		return resolver == null ? FileSource.of(text) : resolver.resolve(text);
	}

	private List<String> findUnknown(Properties settings, Map<String, String> origins) {
		List<String> ret = new ArrayList<String>();
		for (String n : new TreeSet<String>(settings.stringPropertyNames())) {
			if( !KNOWN_SETTINGS.contains(n) ) {
				ret.add(n);
				String origin = origins == null ? null : origins.get(n);
				logWarn("The IRC node's settings"+(location == null ? "" : " file "+location)
						+" has an unknown setting, "+n+(origin == null || origin.equals(location) ? "" : " (in "+origin+")")+"; it is ignored");
			}
		}
		return Collections.unmodifiableList(ret);
	}

	private String where() {
		return location == null ? "" : " ("+location+")";
	}

	/**
	 * {@code servername = hostname}: letters, digits, '-' and '.', with at least one '.', at most
	 * 63 characters (RFC 2812 sections 1.1 and 2.3.1).
	 */
	static boolean isServerName(String n) {
		if( n.length() > 63 || n.indexOf('.') < 0 || n.startsWith(".") || n.endsWith(".") ) {
			return false;
		}
		for (int i = 0; i < n.length(); i++) {
			char c = n.charAt(i);
			if( !IrcSyntax.isLetter(c) && !IrcSyntax.isDigit(c) && c != '-' && c != '.' ) {
				return false;
			}
		}
		return true;
	}

	// ------------------------------------------------------------------ settings

	/** @return the node's settings file, or null when the node has no folder */
	public String getLocation() {
		return location;
	}

	/** @return the node's folder, or null when it was made from Properties alone */
	public FileSource getFolder() {
		return folder;
	}

	/** @return the names in the node's settings that it doesn't know, sorted (decision D37) */
	public List<String> getUnknownSettings() {
		return unknownSettings;
	}

	public String getName() {
		return name;
	}

	/** @return the prefix of the messages this server sends ({@code :name}) */
	public Prefix getPrefix() {
		return prefix;
	}

	public String getDescription() {
		return getProperty(PROPERTY_DESCRIPTION, name);
	}

	/** @return the network's name, or null */
	public String getNetwork() {
		String n = getProperty(PROPERTY_NETWORK);
		return n == null || n.trim().isEmpty() ? null : n.trim();
	}

	/** @return this server's version, e.g. parley-irc-2.0.1-SNAPSHOT (decision D45) */
	public String getVersion() {
		BuildInfo info = BuildInfo.of("parley-irc");
		return "parley-irc-"+(info.isKnown() ? info.getVersion() : "dev");
	}

	/** @return when the node was made (System.currentTimeMillis() time) */
	public long getCreated() {
		return created;
	}

	public CaseMapping getCaseMapping() {
		return caseMapping;
	}

	public int getNickLength() {
		return nickLength;
	}

	public long getRegistrationTimeout() {
		return registrationTimeout;
	}

	public long getPingInterval() {
		return pingInterval;
	}

	public long getPingTimeout() {
		return pingTimeout;
	}

	public long getFloodPenalty() {
		return floodPenalty;
	}

	public long getFloodLimit() {
		return floodLimit;
	}

	public int getMaxSendQueue() {
		return maxSendQueue;
	}

	public int getMaxChannels() {
		return maxChannels;
	}

	public int getWhowasSize() {
		return whowasSize;
	}

	/** @return the setting's text (adminLocation1, adminLocation2, adminEmail), or null if none */
	String getAdminLine(String setting) {
		String v = getProperty(setting);
		return v == null || v.trim().isEmpty() ? null : v.trim();
	}

	// ------------------------------------------------------------------ WHOWAS and STATS m

	/** Remember a nickname that is no longer in use (it changed, or its user left) */
	void remember(String nick, String user, String host, String realName) {
		remember(nick, user, host, realName, null);
	}

	/** Remember a nickname a user has changed away from; {@code changedTo} is what it became (null if it left) */
	void remember(String nick, String user, String host, String realName, String changedTo) {
		if( whowasSize == 0 ) {
			return;
		}
		synchronized (history) {
			history.addFirst(new PastUser(nick, user, host, realName, changedTo));
			while( history.size() > whowasSize ) {
				history.removeLast();
			}
		}
	}

	/**
	 * RFC 2813 section 5.6: the user with this nickname, or if none has it, the user who had it and changed
	 * it (a message from another server may have crossed the change). Null if the nickname is not known.
	 */
	IrcUser findUserOrPast(String nick) {
		IrcUser u = findUser(nick);
		for (int hops = 0; u == null && hops < 5 && nick != null; hops++) {
			List<PastUser> past = history(nick, 1);
			if( past.isEmpty() || past.get(0).changedTo == null ) {
				return null;
			}
			nick = past.get(0).changedTo;
			u = findUser(nick);
		}
		return u;
	}

	// ------------------------------------------------------------------ delays after a split (RFC 2811 5.1, RFC 2813 5.7)

	/** Nicknames kept for a lost user; an entry lives for the nickname delay (a cache, so its size is bounded) */
	private final ExpiringCache<String, Boolean> reserved;
	/** Channels, and safe-channel short names (with !! in front), that can't be made yet */
	private final ExpiringCache<String, Boolean> delayed;

	private long now() {
		return clock.millis();
	}

	/** The node's clock in nanoseconds, for the caches; a clock set with setClock is used by them */
	private long nanos() {
		return clock.millis()*1_000_000L;
	}

	private static long nanosOf(long millis) {
		return millis*1_000_000L;
	}

	/** @return how many nicknames, and how many channels, the delays can keep at once */
	public int getReservationLimit() {
		return reservationLimit;
	}

	/** @return seconds, as set; 0 is off */
	public long getNickDelay() {
		return nickDelay/1000;
	}

	/** @return seconds, as set; 0 is off */
	public long getChannelDelay() {
		return channelDelay/1000;
	}

	/**
	 * RFC 2813 section 5.3.1.2: the protections the P option of PASS stands for are the nickname delay (section 5.7) and flood
	 * control (section 5.8); this server has them if both are on
	 */
	public boolean hasProtections() {
		return nickDelay > 0 && floodPenalty > 0;
	}

	/** @return seconds, as set */
	public long getSafeLookAhead() {
		return safeLookAhead/1000;
	}

	/** @return seconds, as set; 0 is off */
	public long getReopDelay() {
		return reopDelay/1000;
	}

	/** A nickname whose user was lost to a split or killed can't be taken for the nickname delay */
	void reserveNick(String nick) {
		if( nickDelay > 0 && nick != null ) {
			reserved.put(caseMapping.toLowerCase(nick), Boolean.TRUE, nanosOf(nickDelay), reserved.generation());
		}
	}

	/** @return true if the nickname is kept for a user who was lost */
	boolean isReserved(String nick) {
		return reserved.get(caseMapping.toLowerCase(nick)) != null;
	}

	/** A user of another server has the nickname: the network is healing, and the reservation is over */
	void releaseReserved(String nick) {
		reserved.remove(caseMapping.toLowerCase(nick));
	}

	/** A channel that lost an operator to a split and has no member can't be made here for the channel delay */
	void delayChannel(String name) {
		if( channelDelay > 0 ) {
			delayed.put(caseMapping.toLowerCase(name), Boolean.TRUE, nanosOf(channelDelay), delayed.generation());
		}
	}

	/** @return true if local users can't make the channel yet (RFC 2811 section 5.1) */
	boolean isChannelDelayed(String name) {
		return delayed.get(caseMapping.toLowerCase(name)) != null;
	}

	/**
	 * A safe channel lost members to a split: no new safe channel gets its short name for the channel delay, or for the look-ahead
	 * when that is longer (RFC 2811 sections 5.2.2 and 5.2.3). A user of this server can still join the old channel if it is there.
	 */
	void delaySafeName(String shortName) {
		if( channelDelay > 0 ) {
			delayed.put("!!"+caseMapping.toLowerCase(shortName), Boolean.TRUE, nanosOf(Math.max(channelDelay, safeLookAhead)),
					delayed.generation());
		}
	}

	/** @return true if a new safe channel can't be made with this short name yet */
	boolean isSafeNameDelayed(String shortName) {
		return isChannelDelayed("!!"+shortName);
	}

	/** A user of another server joined the channel: it exists again, and the delay is over (RFC 2811 section 5.1) */
	void clearChannelDelay(String name) {
		delayed.remove(caseMapping.toLowerCase(name));
	}

	// ------------------------------------------------------------------ reop (RFC 2811 4.2.7 and 5.2.5)

	private final java.util.Random random = new java.util.Random();

	/**
	 * Give an operator back to the channels with mode r that have had none for the reop delay and a random
	 * wait after it (RFC 2811 section 5.2.5). It is called when a connection is idle: the node has no timer of its own.
	 * With five members or fewer all of them are opped, else the member with the least nickname (every server
	 * picks the same one); only a server that has a member of the channel acts, and tells the others.
	 */
	void reopCheck() {
		if( reopDelay <= 0 ) {
			return;
		}
		long now = now();
		for (IrcChannel ch : getChannels()) {
			if( !ch.isSafe() ) {
				continue;
			}
			List<IrcUser> opped = null;
			synchronized (ch) {
				if( !ch.hasFlag('r') || ch.getMemberCount() == 0 || ch.hasOperator() ) {
					ch.setNoOpSince(0, 0);
					continue;
				}
				if( ch.getNoOpSince() == 0 ) {
					// the wait begins now, plus a random time so that the servers don't all act at once
					ch.setNoOpSince(now, (long)(random.nextDouble()*reopDelay/4));
					continue;
				}
				if( now < ch.getNoOpSince()+reopDelay+ch.getReopJitter() ) {
					continue;
				}
				boolean local = false;
				for (IrcUser u : ch.getMembers()) {
					local |= !(u instanceof RemoteUser);
				}
				if( !local ) {
					continue;
				}
				List<IrcUser> members = ch.getMembers();
				if( members.size() > 5 ) {
					IrcUser least = members.get(0);
					for (IrcUser u : members) {
						if( caseMapping.toLowerCase(u.getNickname()).compareTo(caseMapping.toLowerCase(least.getNickname())) < 0 ) {
							least = u;
						}
					}
					members = java.util.Collections.singletonList(least);
				}
				List<String> params = new ArrayList<String>();
				params.add(ch.getName());
				StringBuilder modes = new StringBuilder("+");
				for (IrcUser u : members) {
					ch.member(u).op = true;
					modes.append('o');
				}
				params.add(modes.toString());
				for (IrcUser u : members) {
					params.add(u.getNickname());
				}
				ch.setNoOpSince(0, 0);
				IrcMessage msg = IrcMessage.of(getPrefix(), "MODE", params);
				ch.send(msg, null);
				sendToLinks(msg, null);
			}
		}
	}

	/** @return what is remembered of a nickname (any case), newest first, at most max (all if max is 0 or less) */
	List<PastUser> history(String nick, int max) {
		List<PastUser> ret = new ArrayList<PastUser>();
		synchronized (history) {
			for (PastUser p : history) {
				if( caseMapping.equals(p.nick, nick) ) {
					ret.add(p);
					if( max > 0 && ret.size() >= max ) {
						break;
					}
				}
			}
		}
		return ret;
	}

	/** Count a command a client sent, for STATS m */
	void countCommand(String command, int bytes) {
		long[] c = commandCounts.computeIfAbsent(command, k -> new long[2]);
		synchronized (c) {
			c[0]++;
			c[1] += bytes;
		}
	}

	/** @return command, times used and bytes, sorted by command */
	List<Object[]> commandStats() {
		List<Object[]> ret = new ArrayList<Object[]>();
		for (String cmd : new TreeSet<String>(commandCounts.keySet())) {
			long[] c = commandCounts.get(cmd);
			synchronized (c) {
				ret.add(new Object[] {cmd, c[0], c[1]});
			}
		}
		return ret;
	}

	// ------------------------------------------------------------------ MOTD

	/** How often the message of the day's file is looked at to see if it changed: at most this often, however many clients ask */
	static final long MOTD_CHECK_NANOS = 2_000_000_000L;

	/** what the file was like when it was last read: when it changed and its size, or {@code none} when there is no file */
	private volatile String motdStamp = "";
	private volatile long motdChecked;

	/**
	 * @return the message of the day's lines (at most 80 characters each), or null if there is none. The file may be
	 *         changed or made or removed while the server runs by someone who is not its administrator, so it is read
	 *         again when it has changed.
	 */
	public List<String> getMotd() {
		long now = nanos();
		if( now - motdChecked >= MOTD_CHECK_NANOS ) {
			synchronized (this) {
				if( now - motdChecked >= MOTD_CHECK_NANOS ) {
					motdChecked = now;
					try {
						if( !motdStamp().equals(motdStamp) ) {
							motd = readMotd();
						}
					} catch (IOException e) {
						// the one that was read before stays; the stamp is kept so this is said once for each change
						logWarn("The MOTD can't be read, the old one is kept: "+e);
						try {
							motdStamp = motdStamp();
						} catch (IOException again) {
							// still can't be looked at: tried again at the next check
						}
					}
				}
			}
		}
		return motd;
	}

	private String motdStamp() throws IOException {
		String path = getProperty(PROPERTY_MOTD);
		if( path == null || path.trim().isEmpty() ) {
			return "none";
		}
		FileSource file = nodeFile(path.trim());
		return file.exists() ? file.lastModified()+":"+file.length() : "none";
	}

	/**
	 * Read the message of the day again.
	 * @throws IOException if the file is named but can't be read
	 */
	public void reloadMotd() throws IOException {
		motd = readMotd();
	}

	private List<String> readMotd() throws IOException {
		motdStamp = motdStamp();
		String path = getProperty(PROPERTY_MOTD);
		if( path == null || path.trim().isEmpty() ) {
			return null;
		}
		FileSource file = nodeFile(path.trim());
		if( !file.exists() ) {
			logWarn("The MOTD file "+file.getAbsolutePath()+" doesn't exist; clients are sent an empty message of the day");
			return null;
		}
		byte[] data;
		try (InputStream in = file.getInputStream()) {
			data = in.readAllBytes();
		}
		List<String> ret = new ArrayList<String>();
		try (BufferedReader r = new BufferedReader(new StringReader(IoUtils.decodeUtf8OrLatin1(data)))) {
			String line;
			while( (line = r.readLine()) != null ) {
				while( line.length() > MOTD_LINE_LENGTH ) {
					ret.add(line.substring(0, MOTD_LINE_LENGTH));
					line = line.substring(MOTD_LINE_LENGTH);
				}
				ret.add(line);
			}
		}
		return Collections.unmodifiableList(ret);
	}

	// ------------------------------------------------------------------ nicknames and users

	/**
	 * Take a nickname for a session, giving up the one it had.
	 *
	 * @return true if the nickname was free (or already the session's)
	 */
	boolean claimNick(ClientSession session, String oldNick, String newNick) {
		String key = caseMapping.toLowerCase(newNick);
		if( users.get(key) instanceof RemoteUser ) {
			// a user of another server has it
			return false;
		}
		if( isReserved(newNick) ) {
			// its user was lost to a split or killed, and may be back (RFC 2813 section 5.7)
			return false;
		}
		ClientSession owner = nicks.putIfAbsent(key, session);
		if( owner != null && owner != session ) {
			return false;
		}
		if( oldNick != null ) {
			String oldKey = caseMapping.toLowerCase(oldNick);
			if( !oldKey.equals(key) ) {
				nicks.remove(oldKey, session);
				IrcUser u = users.remove(oldKey);
				if( u != null ) {
					users.put(key, u);
				}
			}
		}
		return true;
	}

	void releaseNick(ClientSession session, String nick) {
		if( nick != null ) {
			String key = caseMapping.toLowerCase(nick);
			nicks.remove(key, session);
			IrcUser u = users.get(key);
			if( u != null && u.getSession() == session ) {
				users.remove(key, u);
			}
		}
	}

	// ------------------------------------------------------------------ the other servers (decision D74)

	/** The permission a server's principal needs in the user registry to link to this one (decision D73) */
	public static final String PERMISSION_LINK = "irc.link";

	private final java.util.Map<String, RemoteServer> servers = new java.util.LinkedHashMap<String, RemoteServer>();

	/**
	 * Add a server of the network to the table (RFC 2813 section 4.1.2).
	 *
	 * @return it, or null if this server or one with that name is known already: adding it would make a loop in
	 *         the tree
	 */
	synchronized RemoteServer addServer(String serverName, int hopCount, int token, String info, ClientSession link, RemoteServer parent) {
		String key = caseMapping.toLowerCase(serverName);
		if( key.equals(caseMapping.toLowerCase(name)) || servers.containsKey(key) ) {
			return null;
		}
		RemoteServer ret = new RemoteServer(serverName, hopCount, token, info, link, parent);
		servers.put(key, ret);
		return ret;
	}

	/** @return the server with this name (any case), or null; this server is not in the table */
	public synchronized RemoteServer findServer(String serverName) {
		return serverName == null ? null : servers.get(caseMapping.toLowerCase(serverName));
	}

	/** @return the servers of the network but this one, in the order they became known */
	public synchronized List<RemoteServer> getServers() {
		return new ArrayList<RemoteServer>(servers.values());
	}

	/** @return the links to other servers: the peers, in the order they linked */
	public synchronized List<ClientSession> getLinks() {
		List<ClientSession> ret = new ArrayList<ClientSession>();
		for (RemoteServer s : servers.values()) {
			if( s.isPeer() ) {
				ret.add(s.getLink());
			}
		}
		return ret;
	}

	/**
	 * Take a server and every server behind it off the table.
	 *
	 * @return them, the server first, each before the servers it introduced
	 */
	synchronized List<RemoteServer> removeServer(RemoteServer server) {
		List<RemoteServer> ret = new ArrayList<RemoteServer>();
		if( servers.remove(caseMapping.toLowerCase(server.getName()), server) ) {
			ret.add(server);
			// the table is in the order the servers became known, so a server comes after its parent
			for (RemoteServer s : new ArrayList<RemoteServer>(servers.values())) {
				for (RemoteServer p = s.getParent(); p != null; p = p.getParent()) {
					if( p == server ) {
						servers.remove(caseMapping.toLowerCase(s.getName()), s);
						ret.add(s);
						break;
					}
				}
			}
		}
		return ret;
	}

	/** Add a user of another server (RFC 2813 section 4.1.3) */
	void addRemoteUser(RemoteUser user) {
		users.put(caseMapping.toLowerCase(user.getNickname()), user);
	}

	/** Take a user off the node (not off its channels) */
	void removeUser(IrcUser user) {
		users.remove(caseMapping.toLowerCase(user.getNickname()), user);
	}

	/** A user of another server has a new nickname */
	void renameRemoteUser(RemoteUser user, String newNick) {
		users.remove(caseMapping.toLowerCase(user.getNickname()), user);
		user.setNickname(newNick);
		users.put(caseMapping.toLowerCase(newNick), user);
	}

	/** @return the users of other servers connected to these servers, taken off the node (a link went away) */
	List<RemoteUser> removeUsersOf(List<RemoteServer> gone) {
		List<RemoteUser> ret = new ArrayList<RemoteUser>();
		for (IrcUser u : new ArrayList<IrcUser>(users.values())) {
			if( u instanceof RemoteUser && gone.contains(((RemoteUser)u).getServer()) ) {
				// a channel that loses an operator to the split and is left with no member is kept for the delay (RFC 2811 5.1)
				List<IrcChannel> lostOp = new ArrayList<IrcChannel>();
				for (IrcChannel ch : u.getChannels()) {
					if( ch.getName().charAt(0) == '#' && ch.isOperator(u) ) {
						lostOp.add(ch);
					} else if( ch.isSafe() ) {
						// a safe channel is tracked whoever left it (RFC 2811 section 5.2.2)
						delaySafeName(ch.getShortName());
					}
				}
				dropRemoteUser((RemoteUser)u, "Net split");
				reserveNick(u.getNickname());
				for (IrcChannel ch : lostOp) {
					if( ch.isGone() ) {
						delayChannel(ch.getName());
					}
				}
				ret.add((RemoteUser)u);
			}
		}
		return ret;
	}

	/** A user of another server is gone: the members of its channels are told (QUIT) and it leaves them and the node */
	void dropRemoteUser(RemoteUser user, String reason) {
		ChannelCommands.quit(user, reason);
		removeUser(user);
	}

	/** @return the users connected to this server, services not counted */
	public int getLocalUserCount() {
		int ret = 0;
		for (IrcUser u : users.values()) {
			if( !(u instanceof RemoteUser) && !u.isService() ) {
				ret++;
			}
		}
		return ret;
	}

	/** Send a message to every link but one (null: all) */
	/** A WALLOPS from this server to the users that want them and to the other servers (RFC 2812 sections 3.1.8 and 3.4.7) */
	void wallopsFromHere(String text) {
		IrcMessage out = IrcMessage.of(getPrefix(), "WALLOPS", java.util.Collections.singletonList(text));
		for (IrcUser u : getUsers()) {
			if( u.hasMode('w') && !(u instanceof RemoteUser) ) {
				u.send(out);
			}
		}
		sendToLinks(out, null);
	}

	/** @return the first server known to this one whose name matches the mask (RFC 2812 section 3.4.7), or null */
	RemoteServer findServerByMask(String mask) {
		for (RemoteServer s : getServers()) {
			if( us.bringardner.parley.irc.protocol.Masks.matches(mask, s.getName(), caseMapping) ) {
				return s;
			}
		}
		return null;
	}

	void sendToLinks(IrcMessage msg, ClientSession except) {
		for (ClientSession link : getLinks()) {
			if( link != except ) {
				link.send(msg);
			}
		}
	}

	void addUser(IrcUser user) {
		users.put(caseMapping.toLowerCase(user.getNickname()), user);
	}

	/** @return the user with this nickname (any case), or null */
	public IrcUser findUser(String nick) {
		return nick == null ? null : users.get(caseMapping.toLowerCase(nick));
	}

	/** @return the registered users, not the services (a snapshot) */
	public Collection<IrcUser> getUsers() {
		List<IrcUser> ret = new ArrayList<IrcUser>();
		for (IrcUser u : users.values()) {
			if( !u.isService() ) {
				ret.add(u);
			}
		}
		return Collections.unmodifiableList(ret);
	}

	/** @return the registered services (a snapshot) */
	public Collection<IrcUser> getServices() {
		List<IrcUser> ret = new ArrayList<IrcUser>();
		for (IrcUser u : users.values()) {
			if( u.isService() ) {
				ret.add(u);
			}
		}
		return Collections.unmodifiableList(ret);
	}

	public int getUserCount() {
		return users.size()-getServiceCount();
	}

	public int getServiceCount() {
		int ret = 0;
		for (IrcUser u : users.values()) {
			if( u.isService() ) {
				ret++;
			}
		}
		return ret;
	}

	public int getOperatorCount() {
		int ret = 0;
		for (IrcUser u : users.values()) {
			if( u.isOperator() ) {
				ret++;
			}
		}
		return ret;
	}

	/** @return connections that haven't registered yet */
	public int getUnregisteredCount() {
		return unregistered.get();
	}

	void connectionOpened() {
		unregistered.incrementAndGet();
	}

	void connectionRegisteredOrClosed() {
		unregistered.decrementAndGet();
	}

	// ------------------------------------------------------------------ channels

	/** @return the number of channels */
	public int getChannelCount() {
		return channels.size();
	}

	/** @return the channel with this name (any case), or null */
	public IrcChannel findChannel(String name) {
		return name == null ? null : channels.get(caseMapping.toLowerCase(name));
	}

	/** @return the channels (a copy) */
	public List<IrcChannel> getChannels() {
		return new ArrayList<IrcChannel>(channels.values());
	}

	/**
	 * The channel to join, made if it doesn't exist. The caller locks it and checks
	 * {@link IrcChannel#isGone()}: a channel whose last member left in between is gone, and the
	 * caller asks again.
	 */
	IrcChannel channelToJoin(String name) {
		return channels.computeIfAbsent(caseMapping.toLowerCase(name), k -> new IrcChannel(this, name));
	}

	private volatile java.time.Clock clock = java.time.Clock.systemUTC();

	/** @param clock where the channel IDs of new safe channels get the time from (tests set it) */
	public void setClock(java.time.Clock clock) {
		this.clock = clock;
	}

	/**
	 * Make a safe channel (RFC 2811 section 3.2): its name is '!', a channel ID made from the time
	 * ({@link ChannelIds}) and the short name (decision D65). Two channels made in the same second have
	 * the same ID and different short names.
	 *
	 * @param shortName the part of the name after the ID
	 * @return the new, empty channel, or null if a safe channel with that short name exists (RFC 2811
	 *         sections 3.2 and 5.2.4); the caller locks it and joins it, or lets it go with
	 *         {@link #channelEmptied(IrcChannel)}
	 */
	synchronized IrcChannel createSafeChannel(String shortName) {
		if( isSafeNameDelayed(shortName) ) {
			return null;
		}
		for (IrcChannel c : channels.values()) {
			if( c.isSafe() && caseMapping.equals(c.getShortName(), shortName) ) {
				return null;
			}
		}
		// (two channels made in the same second get the same ID, with different short names: no clash)
		IrcChannel ret = new IrcChannel(this, "!"+ChannelIds.of(clock.millis()/1000)+shortName);
		channels.put(caseMapping.toLowerCase(ret.getName()), ret);
		return ret;
	}

	/** Called with the channel's lock held, when its last member has left */
	void channelEmptied(IrcChannel channel) {
		channel.markGone();
		channels.remove(caseMapping.toLowerCase(channel.getName()), channel);
	}

	@Override
	public String toString() {
		return "IrcNode "+name+where();
	}

	/** A node's own settings first, then what every object reads (system properties, properties files) */
	@Override
	public String getProperty(String propertyName, String defaultValue) {
		String ret = nodeSettings == null ? null : nodeSettings.getProperty(propertyName);
		return ret != null ? ret : super.getProperty(propertyName, defaultValue);
	}
}
