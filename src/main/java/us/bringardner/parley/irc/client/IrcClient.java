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
package us.bringardner.parley.irc.client;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import us.bringardner.parley.irc.protocol.CaseMapping;
import us.bringardner.parley.irc.protocol.IrcFormatException;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Prefix;
import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.core.hub.HubConnectSettings;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.irc.protocol.IrcHubDecoder;
import us.bringardner.parley.net.nio.ChannelHub;

/**
 * An IRC client (RFC 2812, RFC 7194), on a parley-net hub ({@link ChannelHub}): the hub reads, and writes
 * may be made from any thread (decision D5). Set the nickname and the server, add an
 * {@link IrcListener}, then {@link #connect()}, which returns once the server has registered the
 * client (001). It answers PING itself, follows its own nickname through 433 and NICK, and knows
 * the channels it is on, their topics and their members.
 * <p>
 * TLS: {@link #setSecure(boolean)} speaks TLS from the first byte (the ircs port 6697 of RFC
 * 7194), and the server's certificate must match the host name unless
 * {@link #setVerifyHostname(boolean)} turns that off. Trust managers and client certificates are
 * those of this client, which is a {@code SecureBaseObject}.
 * <pre>
 * try (IrcClient irc = new IrcClient()) {
 *     irc.setHost("irc.example.net");
 *     irc.setNick("tony");
 *     irc.addListener(new IrcListener() {
 *         public void onPrivmsg(Prefix from, String target, String text) {
 *             System.out.println(from.getNickname()+": "+text);
 *         }
 *     });
 *     irc.connect();
 *     irc.join("#talk");
 *     irc.privmsg("#talk", "hello");
 * }
 * </pre>
 *
 * @author Tony Bringardner
 */
public class IrcClient extends SecureBaseObject implements Closeable {

	/** RFC 7194 section 1: the plain port */
	public static final int DEFAULT_PORT = 6667;
	/** RFC 7194 section 1: the port for TLS from the first byte */
	public static final int DEFAULT_SECURE_PORT = 6697;
	/** Text a message is cut to before it is sent: a whole line may not pass 512 bytes with its prefix */
	static final int MAX_TEXT_BYTES = 400;
	/** How long quit() waits for the server to close the link (milliseconds) */
	static final int QUIT_WAIT = 2000;

	// made when the client first connects, closed by close()
	private ChannelHub hub;
	private final List<IrcListener> listeners = new CopyOnWriteArrayList<IrcListener>();

	// Settings
	private String host = "localhost";
	private int port;
	private boolean secure;
	private boolean verifyHostname = true;
	private String nick;
	private final List<String> alternateNicks = new ArrayList<String>();
	private String user;
	private String realName = "Parley IRC";
	private String password;
	private long registrationTimeout = 30000;

	// State
	private volatile HubConnection connection;
	private volatile CompletableFuture<String> registration = new CompletableFuture<String>();
	// completes when the connection has closed
	private volatile CompletableFuture<Void> closed = new CompletableFuture<Void>();
	private volatile String currentNick;
	private volatile CaseMapping caseMapping = CaseMapping.RFC1459;
	private volatile boolean registered;
	private boolean connecting;
	private volatile boolean disconnectedTold;
	private volatile String errorText;
	private int nickTries;
	private final Map<String, ChannelState> channels = new LinkedHashMap<String, ChannelState>();

	/** What the client knows of a channel it is on */
	private static final class ChannelState {
		final String name;
		String topic = "";
		// nickname to its prefixes (@ and +)
		final Map<String, String> members = new LinkedHashMap<String, String>();

		ChannelState(String name) {
			this.name = name;
		}
	}

	// ------------------------------------------------------------------ settings

	public synchronized String getHost() {
		return host;
	}

	public synchronized void setHost(String host) {
		this.host = host;
	}

	/** @return the port, or the default for the setting of secure when none was set */
	public synchronized int getPort() {
		return port != 0 ? port : secure ? DEFAULT_SECURE_PORT : DEFAULT_PORT;
	}

	/** @param port the port, or 0 for the default (6667, or 6697 when secure) */
	public synchronized void setPort(int port) {
		this.port = port;
	}

	public synchronized boolean isSecure() {
		return secure;
	}

	public synchronized void setSecure(boolean secure) {
		this.secure = secure;
	}

	public synchronized boolean isVerifyHostname() {
		return verifyHostname;
	}

	public synchronized void setVerifyHostname(boolean verifyHostname) {
		this.verifyHostname = verifyHostname;
	}

	public synchronized String getNick() {
		return currentNick != null ? currentNick : nick;
	}

	/** The nickname to register with */
	public synchronized void setNick(String nick) {
		this.nick = nick;
	}

	/** Nicknames to try, in order, when the server says the nickname is in use while registering */
	public synchronized void setAlternateNicks(String... nicks) {
		alternateNicks.clear();
		alternateNicks.addAll(Arrays.asList(nicks));
	}

	public synchronized String getUser() {
		return user != null ? user : nick;
	}

	/** The user name of USER; the nickname when none is set */
	public synchronized void setUser(String user) {
		this.user = user;
	}

	public synchronized String getRealName() {
		return realName;
	}

	public synchronized void setRealName(String realName) {
		this.realName = realName;
	}

	/** The connection password PASS sends before registering; none when null */
	public synchronized void setPassword(String password) {
		this.password = password;
	}

	public synchronized long getRegistrationTimeout() {
		return registrationTimeout;
	}

	/** How long {@link #connect()} waits for the server to register the client (milliseconds) */
	public synchronized void setRegistrationTimeout(long milliSeconds) {
		this.registrationTimeout = milliSeconds;
	}

	public void addListener(IrcListener listener) {
		listeners.add(listener);
	}

	public void removeListener(IrcListener listener) {
		listeners.remove(listener);
	}

	// ------------------------------------------------------------------ connecting

	/**
	 * Connect and register: PASS (if there is a password), NICK and USER, then wait for 001. A
	 * nickname that is in use is replaced by the next alternate, then by the nickname with '_' added
	 * (three times). Not to be called from a listener.
	 *
	 * @throws IOException if the connection fails, the server refuses the registration (432, 433,
	 * 464, 465 or ERROR) or doesn't answer in {@link #setRegistrationTimeout(long)}
	 */
	public void connect() throws IOException {
		String connectHost;
		int connectPort;
		long timeout;
		// The lock is not held while connecting: the handler reads the settings on the reactor thread
		synchronized (this) {
			if( connecting || connection != null && connection.isOpen() ) {
				throw new IOException("already connected");
			}
			if( nick == null || nick.isEmpty() ) {
				throw new IOException("no nickname set");
			}
			connecting = true;
			registration = new CompletableFuture<String>();
			closed = new CompletableFuture<Void>();
			registered = false;
			disconnectedTold = false;
			errorText = null;
			currentNick = nick;
			nickTries = 0;
			connectHost = host;
			connectPort = getPort();
			timeout = registrationTimeout;
			startHub();
		}
		synchronized (channels) {
			channels.clear();
		}
		try {
			connect(connectHost, connectPort, timeout);
			awaitRegistration(timeout);
		} finally {
			synchronized (this) {
				connecting = false;
			}
		}
	}

	// The hub has TLS for the client from its own settings: trust managers, client certificate, protocol
	private void startHub() {
		if( hub == null ) {
			hub = new ChannelHub("irc-client", new HubOwner() {
				@Override
				public HubTlsProfile getTlsProfile(us.bringardner.parley.core.hub.HubListener listener) {
					return new HubTlsProfile() {
						@Override
						public javax.net.ssl.SSLContext getSslContext() {
							try {
								return IrcClient.this.getSSLContext();
							} catch (IOException e) {
								throw new IllegalStateException("TLS can't be used: "+e.getMessage(), e);
							}
						}

						@Override
						public boolean isHostnameVerified() {
							return verifyHostname;
						}
					};
				}
			});
		}
	}

	private void connect(String connectHost, int connectPort, long timeout) throws IOException {
		boolean tls;
		synchronized (this) {
			tls = secure;
		}
		HubConnectSettings settings = new HubConnectSettings(connectHost, connectPort).secure(tls).connectTimeout(timeout)
				.factory(c -> {
					IrcHubDecoder decoder = new IrcHubDecoder();
					c.setDecoder(decoder);
					return new Handler();
				});
		connection = hub.connect(settings);
	}

	private void awaitRegistration(long registrationTimeout) throws IOException {
		try {
			registration.get(registrationTimeout, TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			connection.close();
			throw new IOException("the server didn't register the client in "+registrationTimeout+" ms");
		} catch (ExecutionException e) {
			connection.close();
			Throwable cause = e.getCause();
			throw cause instanceof IOException ? (IOException)cause : new IOException(cause);
		} catch (InterruptedException e) {
			connection.close();
			Thread.currentThread().interrupt();
			throw new IOException("interrupted while registering");
		}
	}

	/** @return true once the server has registered the client, until the connection ends */
	public boolean isConnected() {
		HubConnection c = connection;
		return registered && c != null && c.isOpen();
	}

	/**
	 * QUIT with the reason (RFC 2812 section 3.1.7). The server closes the link when it has the
	 * QUIT, so this waits up to {@value #QUIT_WAIT} ms for that, and closes the connection itself if
	 * it doesn't. Not to be called from a listener.
	 */
	public void quit(String reason) throws IOException {
		HubConnection c = connection;
		if( c == null || !c.isOpen() ) {
			return;
		}
		if( reason == null || reason.isEmpty() ) {
			send(IrcMessage.of("QUIT"));
		} else {
			send(IrcMessage.of("QUIT", reason));
		}
		try {
			closed.get(QUIT_WAIT, TimeUnit.MILLISECONDS);
		} catch (TimeoutException | ExecutionException e) {
			c.close();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			c.close();
		}
	}

	/** Close the connection and the client's reactor; safe to call again */
	@Override
	public void close() {
		HubConnection c = connection;
		if( c != null ) {
			c.close();
		}
		ChannelHub h;
		synchronized (this) {
			h = hub;
			hub = null;
		}
		if( h != null ) {
			h.close();
		}
	}

	// ------------------------------------------------------------------ what the client knows

	/** @return the names of the channels the client is on, in the order it joined them */
	public List<String> getChannelNames() {
		synchronized (channels) {
			List<String> ret = new ArrayList<String>();
			for (ChannelState ch : channels.values()) {
				ret.add(ch.name);
			}
			return ret;
		}
	}

	public boolean isOn(String channel) {
		synchronized (channels) {
			return channels.containsKey(caseMapping.toLowerCase(channel));
		}
	}

	/** @return the channel's topic, "" if it has none or the client isn't on it */
	public String getTopic(String channel) {
		synchronized (channels) {
			ChannelState ch = channels.get(caseMapping.toLowerCase(channel));
			return ch == null ? "" : ch.topic;
		}
	}

	/** @return the nicknames on the channel, without @ or +, in the order the server listed them */
	public Set<String> getMembers(String channel) {
		synchronized (channels) {
			ChannelState ch = channels.get(caseMapping.toLowerCase(channel));
			return ch == null ? Collections.<String>emptySet() : new LinkedHashSet<String>(ch.members.keySet());
		}
	}

	/** @return the channel prefixes of the nickname on the channel ("@", "+", "@+" or "") */
	public String getMemberPrefixes(String channel, String memberNick) {
		synchronized (channels) {
			ChannelState ch = channels.get(caseMapping.toLowerCase(channel));
			if( ch == null ) {
				return "";
			}
			String ret = ch.members.get(caseMapping.toLowerCase(memberNick));
			return ret == null ? "" : ret;
		}
	}

	// ------------------------------------------------------------------ commands

	/** Send any message */
	public void send(IrcMessage msg) throws IOException {
		HubConnection c = connection;
		if( c == null || !c.isOpen() ) {
			throw new IOException("not connected");
		}
		put(c, msg);
	}

	private static void put(HubConnection c, IrcMessage msg) throws IOException {
		ByteBuffer b = msg.toBytes();
		byte[] bytes = new byte[b.remaining()];
		b.get(bytes);
		c.write(bytes);
	}

	/** Send a line as it is, without its CR LF */
	public void raw(String line) throws IOException {
		send(IrcMessage.parse(line));
	}

	/** RFC 2812 section 3.3.1; text with line breaks, or too long for one line, goes out as several messages */
	public void privmsg(String target, String text) throws IOException {
		text(IrcMessage.of("PRIVMSG", target, ""), target, text);
	}

	/** RFC 2812 section 3.3.2 */
	public void notice(String target, String text) throws IOException {
		text(IrcMessage.of("NOTICE", target, ""), target, text);
	}

	/** A CTCP ACTION ("/me"), as a PRIVMSG */
	public void action(String target, String text) throws IOException {
		send(IrcMessage.of("PRIVMSG", target, "\u0001ACTION "+text+"\u0001"));
	}

	private void text(IrcMessage template, String target, String text) throws IOException {
		for (String line : text.split("\r?\n|\r")) {
			for (String part : cut(line)) {
				send(IrcMessage.of(template.getCommand(), target, part));
			}
		}
	}

	/** Cut a line into pieces of at most {@link #MAX_TEXT_BYTES} UTF-8 bytes, between characters */
	static List<String> cut(String line) {
		List<String> ret = new ArrayList<String>();
		if( line.isEmpty() ) {
			return ret;
		}
		StringBuilder part = new StringBuilder();
		int bytes = 0;
		for (int i = 0; i < line.length(); ) {
			int cp = line.codePointAt(i);
			int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
			if( bytes+len > MAX_TEXT_BYTES ) {
				ret.add(part.toString());
				part.setLength(0);
				bytes = 0;
			}
			part.appendCodePoint(cp);
			bytes += len;
			i += Character.charCount(cp);
		}
		ret.add(part.toString());
		return ret;
	}

	public void join(String channel) throws IOException {
		send(IrcMessage.of("JOIN", channel));
	}

	public void join(String channel, String key) throws IOException {
		send(IrcMessage.of("JOIN", channel, key));
	}

	public void part(String channel, String reason) throws IOException {
		if( reason == null || reason.isEmpty() ) {
			send(IrcMessage.of("PART", channel));
		} else {
			send(IrcMessage.of("PART", channel, reason));
		}
	}

	/** Ask for a new nickname; the client's nickname changes when the server sends NICK */
	public void nick(String newNick) throws IOException {
		send(IrcMessage.of("NICK", newNick));
	}

	/** Ask for the topic (null text) or set it */
	public void topic(String channel, String text) throws IOException {
		if( text == null ) {
			send(IrcMessage.of("TOPIC", channel));
		} else {
			send(IrcMessage.of("TOPIC", channel, text));
		}
	}

	/** MODE target [modes and parameters]: {@code mode("#talk", "+o", "bob")} */
	public void mode(String target, String... modes) throws IOException {
		List<String> params = new ArrayList<String>();
		params.add(target);
		params.addAll(Arrays.asList(modes));
		send(IrcMessage.of(null, "MODE", params));
	}

	public void names(String channel) throws IOException {
		send(channel == null ? IrcMessage.of("NAMES") : IrcMessage.of("NAMES", channel));
	}

	public void list() throws IOException {
		send(IrcMessage.of("LIST"));
	}

	public void who(String mask) throws IOException {
		send(IrcMessage.of("WHO", mask));
	}

	public void whois(String nickOrMask) throws IOException {
		send(IrcMessage.of("WHOIS", nickOrMask));
	}

	/** AWAY with a text, or without one to come back */
	public void away(String text) throws IOException {
		send(text == null || text.isEmpty() ? IrcMessage.of("AWAY") : IrcMessage.of("AWAY", text));
	}

	public void invite(String nickToInvite, String channel) throws IOException {
		send(IrcMessage.of("INVITE", nickToInvite, channel));
	}

	public void kick(String channel, String nickToKick, String reason) throws IOException {
		if( reason == null || reason.isEmpty() ) {
			send(IrcMessage.of("KICK", channel, nickToKick));
		} else {
			send(IrcMessage.of("KICK", channel, nickToKick, reason));
		}
	}

	public void oper(String name, String operPassword) throws IOException {
		send(IrcMessage.of("OPER", name, operPassword));
	}

	// ------------------------------------------------------------------ messages from the server

	private final class Handler implements HubProcessor {

		@Override
		public void onConnect(HubConnection c) {
			String pass;
			String n;
			String u;
			String r;
			synchronized (IrcClient.this) {
				pass = password;
				n = nick;
				u = getUser();
				r = realName;
			}
			try {
				if( pass != null ) {
					put(c, IrcMessage.of("PASS", pass));
				}
				put(c, IrcMessage.of("NICK", n));
				put(c, IrcMessage.of("USER", u, "0", "*", r));
			} catch (IOException e) {
				onError(c, e);
			}
		}

		// what the handler could not do (a write that failed, a message that broke it) ends the connection
		@Override
		public void onError(HubConnection c, Throwable error) {
			if( errorText == null ) {
				errorText = String.valueOf(error.getMessage() != null ? error.getMessage() : error);
			}
			c.close();
		}

		@Override
		public void onMessage(HubConnection c, Object message) {
			if( message == IrcHubDecoder.SKIPPED ) {
				return;
			}
			IrcMessage msg;
			try {
				msg = IrcMessage.parse((ByteBuffer)message);
			} catch (IrcFormatException e) {
				// RFC 2812 section 3: a message that can't be parsed is ignored
				return;
			}
			try {
				handle(c, msg);
			} catch (IOException e) {
				onError(c, e);
			}
		}

		@Override
		public void onIdle(HubConnection c) {
			// A quiet connection is normal in IRC: the server pings when it wants to know
		}

		@Override
		public void onClose(HubConnection c) {
			String reason = errorText != null ? errorText : "Connection closed";
			registration.completeExceptionally(new IOException(registered ? reason : "the connection closed before the server registered the client: "+reason));
			registered = false;
			closed.complete(null);
			if( !disconnectedTold ) {
				disconnectedTold = true;
				for (IrcListener l : listeners) {
					l.onDisconnected(reason);
				}
			}
		}
	}

	private void handle(HubConnection c, IrcMessage msg) throws IOException {
		for (IrcListener l : listeners) {
			l.onMessage(msg);
		}
		if( msg.isNumeric() ) {
			numeric(c, msg);
			return;
		}
		Prefix from = msg.getPrefix();
		switch (msg.getCommand().toUpperCase(java.util.Locale.ROOT)) {
			case "PING":
				put(c, IrcMessage.of("PONG", msg.getParamCount() > 0 ? msg.getParam(0) : ""));
				break;
			case "ERROR":
				errorText = msg.getParamCount() > 0 ? msg.getLastParam() : "ERROR";
				break;
			case "PRIVMSG":
				if( msg.getParamCount() >= 2 ) {
					for (IrcListener l : listeners) {
						l.onPrivmsg(from, msg.getParam(0), msg.getParam(1));
					}
				}
				break;
			case "NOTICE":
				if( msg.getParamCount() >= 2 ) {
					for (IrcListener l : listeners) {
						l.onNotice(from, msg.getParam(0), msg.getParam(1));
					}
				}
				break;
			case "JOIN":
				joined(from, msg);
				break;
			case "PART":
				parted(from, msg);
				break;
			case "QUIT":
				quitted(from, msg);
				break;
			case "KICK":
				kicked(from, msg);
				break;
			case "NICK":
				nickChanged(from, msg);
				break;
			case "TOPIC":
				if( msg.getParamCount() >= 2 ) {
					setTopic(msg.getParam(0), msg.getParam(1));
					for (IrcListener l : listeners) {
						l.onTopic(from, msg.getParam(0), msg.getParam(1));
					}
				}
				break;
			case "MODE":
				if( msg.getParamCount() >= 2 ) {
					mode(from, msg);
				}
				break;
			case "INVITE":
				if( msg.getParamCount() >= 2 ) {
					for (IrcListener l : listeners) {
						l.onInvite(from, msg.getParam(0), msg.getParam(1));
					}
				}
				break;
			default:
				break;
		}
	}

	private boolean isMe(String name) {
		String me = currentNick;
		return me != null && name != null && caseMapping.equals(me, name);
	}

	private void joined(Prefix who, IrcMessage msg) {
		if( who == null || msg.getParamCount() < 1 ) {
			return;
		}
		String channel = msg.getParam(0);
		synchronized (channels) {
			String key = caseMapping.toLowerCase(channel);
			ChannelState ch = channels.get(key);
			if( ch == null && isMe(who.getNickname()) ) {
				ch = new ChannelState(channel);
				channels.put(key, ch);
			}
			if( ch != null ) {
				ch.members.put(caseMapping.toLowerCase(who.getNickname()), "");
			}
		}
		for (IrcListener l : listeners) {
			l.onJoin(who, channel);
		}
	}

	private void parted(Prefix who, IrcMessage msg) {
		if( who == null || msg.getParamCount() < 1 ) {
			return;
		}
		String channel = msg.getParam(0);
		removeMember(channel, who.getNickname());
		String reason = msg.getParamCount() > 1 ? msg.getParam(1) : "";
		for (IrcListener l : listeners) {
			l.onPart(who, channel, reason);
		}
	}

	private void kicked(Prefix by, IrcMessage msg) {
		if( msg.getParamCount() < 2 ) {
			return;
		}
		String channel = msg.getParam(0);
		removeMember(channel, msg.getParam(1));
		String reason = msg.getParamCount() > 2 ? msg.getParam(2) : "";
		for (IrcListener l : listeners) {
			l.onKick(by, channel, msg.getParam(1), reason);
		}
	}

	// Someone left a channel; if it was this client, the channel goes
	private void removeMember(String channel, String name) {
		synchronized (channels) {
			String key = caseMapping.toLowerCase(channel);
			if( isMe(name) ) {
				channels.remove(key);
			} else {
				ChannelState ch = channels.get(key);
				if( ch != null ) {
					ch.members.remove(caseMapping.toLowerCase(name));
				}
			}
		}
	}

	private void quitted(Prefix who, IrcMessage msg) {
		if( who == null ) {
			return;
		}
		String key = caseMapping.toLowerCase(who.getNickname());
		synchronized (channels) {
			for (ChannelState ch : channels.values()) {
				ch.members.remove(key);
			}
		}
		String reason = msg.getParamCount() > 0 ? msg.getParam(0) : "";
		for (IrcListener l : listeners) {
			l.onQuit(who, reason);
		}
	}

	private void nickChanged(Prefix who, IrcMessage msg) {
		if( who == null || msg.getParamCount() < 1 ) {
			return;
		}
		String newNick = msg.getParam(0);
		String oldKey = caseMapping.toLowerCase(who.getNickname());
		boolean me = isMe(who.getNickname());
		synchronized (channels) {
			for (ChannelState ch : channels.values()) {
				String prefixes = ch.members.remove(oldKey);
				if( prefixes != null ) {
					ch.members.put(caseMapping.toLowerCase(newNick), prefixes);
				}
			}
		}
		if( me ) {
			currentNick = newNick;
		}
		for (IrcListener l : listeners) {
			l.onNick(who, newNick);
		}
	}

	private void setTopic(String channel, String topic) {
		synchronized (channels) {
			ChannelState ch = channels.get(caseMapping.toLowerCase(channel));
			if( ch != null ) {
				ch.topic = topic;
			}
		}
	}

	// MODE: a member's o or v on a channel changes the prefixes the client shows
	private void mode(Prefix who, IrcMessage msg) {
		String target = msg.getParam(0);
		List<String> modes = new ArrayList<String>(msg.getParams().subList(1, msg.getParamCount()));
		if( IrcSyntax.looksLikeChannel(target) ) {
			memberModes(target, modes);
		}
		for (IrcListener l : listeners) {
			l.onMode(who, target, modes);
		}
	}

	// Apply +o, -o, +v and -v (with their nicknames) to the channel's members
	private void memberModes(String channel, List<String> modes) {
		if( modes.isEmpty() ) {
			return;
		}
		synchronized (channels) {
			ChannelState ch = channels.get(caseMapping.toLowerCase(channel));
			if( ch == null ) {
				return;
			}
			boolean add = true;
			int param = 1;
			for (char m : modes.get(0).toCharArray()) {
				if( m == '+' ) {
					add = true;
				} else if( m == '-' ) {
					add = false;
				} else if( m == 'o' || m == 'v' ) {
					if( param < modes.size() ) {
						String key = caseMapping.toLowerCase(modes.get(param++));
						String old = ch.members.get(key);
						if( old != null ) {
							String sign = m == 'o' ? "@" : "+";
							String now = old.replace(sign, "");
							ch.members.put(key, add ? (m == 'o' ? sign+now : now+sign) : now);
						}
					}
				} else if( add && (m == 'k' || m == 'l') || m == 'b' ) {
					// these take a parameter when set (k, l) or always (b)
					param++;
				} else if( !add && m == 'k' ) {
					param++;
				}
			}
		}
	}

	private void numeric(HubConnection c, IrcMessage msg) throws IOException {
		int code = msg.getNumericCode();
		switch (code) {
			case 1:
				if( !registered ) {
					if( msg.getParamCount() > 0 ) {
						currentNick = msg.getParam(0);
					}
					registered = true;
					registration.complete(currentNick);
					for (IrcListener l : listeners) {
						l.onRegistered(currentNick, msg);
					}
				}
				return;
			case 5:
				isupport(msg);
				return;
			case 332:
				if( msg.getParamCount() >= 3 ) {
					setTopic(msg.getParam(1), msg.getParam(2));
				}
				break;
			case 331:
				if( msg.getParamCount() >= 2 ) {
					setTopic(msg.getParam(1), "");
				}
				break;
			case 353:
				names(msg);
				break;
			case 432:
			case 433:
				if( !registered ) {
					nextNick(c, msg);
					return;
				}
				break;
			case 464:
			case 465:
				if( !registered ) {
					registration.completeExceptionally(new IOException(msg.getLastParam()));
					c.close();
					return;
				}
				break;
			default:
				break;
		}
		for (IrcListener l : listeners) {
			l.onNumeric(msg);
		}
	}

	// RPL_ISUPPORT: only the case mapping matters to the client
	private void isupport(IrcMessage msg) {
		for (int i = 1; i < msg.getParamCount()-1; i++) {
			String token = msg.getParam(i);
			if( token.startsWith("CASEMAPPING=") ) {
				String name = token.substring("CASEMAPPING=".length());
				for (CaseMapping m : CaseMapping.values()) {
					if( m.getName().equals(name) ) {
						caseMapping = m;
					}
				}
			}
		}
	}

	// RPL_NAMREPLY: nick, = or * or @, channel, then the names with their prefixes
	private void names(IrcMessage msg) {
		if( msg.getParamCount() < 4 ) {
			return;
		}
		synchronized (channels) {
			ChannelState ch = channels.get(caseMapping.toLowerCase(msg.getParam(2)));
			if( ch == null ) {
				return;
			}
			for (String entry : msg.getParam(3).trim().split(" +")) {
				int i = 0;
				while( i < entry.length() && (entry.charAt(i) == '@' || entry.charAt(i) == '+') ) {
					i++;
				}
				if( i < entry.length() ) {
					ch.members.put(caseMapping.toLowerCase(entry.substring(i)), entry.substring(0, i));
				}
			}
		}
	}

	// 432 or 433 while registering: the next alternate, then the nickname with '_' added
	private void nextNick(HubConnection c, IrcMessage msg) throws IOException {
		String next = null;
		synchronized (this) {
			int tried = nickTries++;
			if( tried < alternateNicks.size() ) {
				next = alternateNicks.get(tried);
			} else if( msg.getNumericCode() == 433 && tried-alternateNicks.size() < 3 ) {
				next = currentNick+"_";
			}
			if( next != null ) {
				currentNick = next;
			}
		}
		if( next == null ) {
			registration.completeExceptionally(new IOException(msg.getNumericCode() == 433 ? "nickname in use: "+currentNick : "erroneous nickname: "+currentNick));
			c.close();
		} else {
			put(c, IrcMessage.of("NICK", next));
		}
	}
}
