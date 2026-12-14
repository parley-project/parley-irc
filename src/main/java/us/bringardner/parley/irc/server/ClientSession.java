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
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import us.bringardner.parley.irc.protocol.IrcFormatException;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Masks;
import us.bringardner.parley.irc.protocol.Numeric;
import us.bringardner.parley.irc.protocol.Prefix;
import us.bringardner.parley.net.nio.INioConnection;
import us.bringardner.parley.net.nio.INioHandler;

/**
 * One client connection (decision D17): registration (PASS, NICK, USER, RFC 2812 section 3.1),
 * the welcome replies, and the commands of stage 1 step (a): QUIT, PING, PONG, MOTD, LUSERS and
 * MODE for user modes. Step (b)'s channels and messages are {@link ChannelCommands}, step (c)'s
 * queries are {@link QueryCommands}. Any other
 * command gets 421 ERR_UNKNOWNCOMMAND (CAP too, decision D8).
 * <p>
 * A user's NICK, and their QUIT (or any other end of the connection), go to everyone on their
 * channels.
 * <p>
 * Timers use the connection's deadline: the registration timeout, the answer to the server's
 * PING, and flood control (RFC 2812 section 5.8: each message moves the client's timer
 * floodPenalty on; while it is more than floodLimit ahead of the clock, the session stops
 * reading and holds the messages it already has).
 * <p>
 * The handler calls of one connection never overlap (parley-net); other sessions only call
 * {@link #send(IrcMessage)}, which may be called from any thread.
 *
 * @author Tony Bringardner
 */
public class ClientSession implements INioHandler {

	/** Commands a client may send before it registers (RFC 2812 section 3.1) */
	private static final List<String> BEFORE_REGISTRATION = java.util.Arrays.asList("PASS", "SERVER", "NICK", "USER", "SERVICE", "QUIT", "PING", "PONG");
	/** The commands of later steps: before registering they get 451, after it 421 until they are built */
	private static final List<String> KNOWN = java.util.Arrays.asList("MOTD", "LUSERS", "MODE",
			"JOIN", "PART", "TOPIC", "NAMES", "LIST", "INVITE", "KICK", "PRIVMSG", "NOTICE",
			"AWAY", "ISON", "USERHOST", "WHO", "WHOIS", "WHOWAS", "VERSION", "TIME", "ADMIN", "INFO", "STATS", "WALLOPS",
			"OPER", "KILL", "SQUERY", "SERVLIST", "CONNECT", "SQUIT", "LINKS", "TRACE", "SUMMON", "USERS", "REHASH", "DIE", "RESTART");
	/** What a service may not do: it is not a user, so it joins no channel (RFC 2812 section 3.1.6) */
	private static final List<String> NOT_FOR_SERVICES = java.util.Arrays.asList("NICK", "JOIN", "PART", "TOPIC", "INVITE", "KICK");
	private static final DateTimeFormatter CREATED = DateTimeFormatter.ofPattern("EEE MMM d yyyy 'at' HH:mm:ss 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);

	private final IrcServer server;
	private volatile IrcNode node;
	private volatile INioConnection connection;
	private volatile String host = "unknown";
	private volatile String nick;
	private volatile IrcUser user;
	private volatile boolean closing;
	private volatile String quitReason;
	private ChannelCommands channels;
	private QueryCommands queries;
	private OperatorCommands operators;
	private ServiceCommands services;
	// Set once the user has gone into the node's WHOWAS history
	private boolean remembered;

	// Set once the connection has registered as a link to another server (decision D72)
	private volatile ServerLink link;

	// Registration
	private String password;
	private String passVersion;
	private String passFlags;
	private String passOptions;
	// RFC 2813 section 5.3.1.1: set once the link is compressed
	private final Object compressLock = new Object();
	private LinkCompression.Out compressOut;
	private LinkCompression.In compressIn;
	private String userName;
	private String realName;
	private int userModeBits;
	private boolean countedUnregistered;

	// Timers (System.currentTimeMillis() times, 0 = not running)
	private long registrationDue;
	private long pingDue;
	private long floodDue;

	// Flood control (RFC 2812 section 5.8)
	private long floodTimer;
	private final ArrayDeque<IrcMessage> held = new ArrayDeque<IrcMessage>();

	// Set for a connection this server dialed to link to another server (decision D76), and the password for its PASS
	private final LinkDialer.Target outgoing;
	private final String outgoingPassword;

	// What STATS l shows for a link
	private final java.util.concurrent.atomic.AtomicLong sentMessages = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong sentBytes = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong receivedMessages = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong receivedBytes = new java.util.concurrent.atomic.AtomicLong();
	private final long opened = System.currentTimeMillis();

	public ClientSession(IrcServer server) {
		this(server, null, null);
	}

	/** The session of a connection this server made to link to the server of the target */
	ClientSession(IrcServer server, LinkDialer.Target outgoing, String password) {
		this.server = server;
		this.outgoing = outgoing;
		this.outgoingPassword = password;
	}

	/** @return {messages sent, bytes sent, messages received, bytes received, milliseconds open} */
	long[] getTraffic() {
		return new long[] {sentMessages.get(), sentBytes.get(), receivedMessages.get(), receivedBytes.get(), System.currentTimeMillis()-opened};
	}

	// ------------------------------------------------------------------ connection events

	@Override
	public void onConnect(INioConnection connection) throws Exception {
		this.connection = connection;
		this.node = server.getNode();
		this.channels = new ChannelCommands(this, node);
		this.queries = new QueryCommands(this, node);
		this.operators = new OperatorCommands(this, node);
		this.services = new ServiceCommands(this, node);
		this.host = hostOf(connection.getRemoteAddress());
		node.connectionOpened();
		countedUnregistered = true;
		registrationDue = now()+node.getRegistrationTimeout();
		updateDeadline();
		if( outgoing != null ) {
			// RFC 2813 section 4.1: the server that dials goes first with PASS and SERVER; it logs in as this server's name (D73)
			List<String> pass = new java.util.ArrayList<String>(java.util.Arrays.asList(outgoingPassword, ServerLink.VERSION, ServerLink.FLAGS));
			String options = ServerLink.options(node, server.isLinkCompression());
			if( !options.isEmpty() ) {
				pass.add(options);
			}
			send(IrcMessage.of(null, "PASS", pass));
			send(IrcMessage.of(null, "SERVER", java.util.Arrays.asList(node.getName(), "1", "1", node.getDescription())));
		}
	}

	/**
	 * The client's address as its host (no DNS lookup): an IPv6 address starting with ':' gets a
	 * '0' in front so it can be a message parameter.
	 */
	static String hostOf(SocketAddress address) {
		if( !(address instanceof InetSocketAddress) || ((InetSocketAddress)address).getAddress() == null ) {
			return "unknown";
		}
		String ret = ((InetSocketAddress)address).getAddress().getHostAddress();
		int scope = ret.indexOf('%');
		if( scope > 0 ) {
			ret = ret.substring(0, scope);
		}
		return ret.startsWith(":") ? "0"+ret : ret;
	}

	@Override
	public void onMessage(INioConnection connection, ByteBuffer frame) throws Exception {
		if( closing ) {
			return;
		}
		IrcMessage msg;
		try {
			msg = IrcMessage.parse(frame);
		} catch (IrcFormatException e) {
			// RFC 2812 section 3: a message that can't be parsed is ignored
			server.logDebug(() -> "Ignoring a bad message from "+host+": "+e.getMessage());
			return;
		}
		receivedMessages.incrementAndGet();
		receivedBytes.addAndGet(frame.limit());
		if( pingDue != 0 ) {
			// Anything from the client shows it is still there
			pingDue = 0;
			updateDeadline();
		}
		long now = now();
		if( link != null ) {
			// a server isn't held back by flood control (that is for users)
			handle(msg);
			return;
		}
		if( floodTimer < now ) {
			floodTimer = now;
		}
		if( !held.isEmpty() || floodTimer-now > node.getFloodLimit() ) {
			held.add(msg);
			if( !connection.isReadingPaused() ) {
				connection.pauseReading();
			}
			floodDue = floodTimer-node.getFloodLimit();
			updateDeadline();
			return;
		}
		floodTimer += node.getFloodPenalty();
		handle(msg);
	}

	/** Quiet for the node's pingInterval: ask a registered client whether it is still there */
	@Override
	public void onIdle(INioConnection connection) throws Exception {
		node.reopCheck();
		if( (user != null || link != null) && pingDue == 0 && !closing ) {
			send(IrcMessage.of(node.getPrefix(), "PING", java.util.Collections.singletonList(node.getName())));
			pingDue = now()+node.getPingTimeout();
			updateDeadline();
		}
	}

	@Override
	public void onDeadline(INioConnection connection) throws Exception {
		if( closing ) {
			return;
		}
		long now = now();
		if( floodDue != 0 && now >= floodDue ) {
			floodDue = 0;
			releaseHeld();
			if( closing ) {
				return;
			}
		}
		if( registrationDue != 0 && now >= registrationDue ) {
			registrationDue = 0;
			closeLink("Registration timed out");
			return;
		}
		if( pingDue != 0 && now >= pingDue ) {
			pingDue = 0;
			closeLink("Ping timeout: "+(node.getPingTimeout()/1000)+" seconds");
			return;
		}
		updateDeadline();
	}

	// Handle the held messages the flood timer allows now; read again once none are left
	private void releaseHeld() throws IOException {
		while( !held.isEmpty() && !closing ) {
			long now = now();
			if( floodTimer < now ) {
				floodTimer = now;
			}
			if( floodTimer-now > node.getFloodLimit() ) {
				floodDue = floodTimer-node.getFloodLimit();
				return;
			}
			floodTimer += node.getFloodPenalty();
			handle(held.poll());
		}
		if( held.isEmpty() && connection.isReadingPaused() ) {
			connection.resumeReading();
		}
	}

	@Override
	public void onError(INioConnection connection, Throwable error) {
		server.logDebug(() -> "Error on "+connection+": "+error);
	}

	@Override
	public void onClose(INioConnection connection) {
		IrcNode n = node;
		if( n == null ) {
			return;
		}
		if( countedUnregistered ) {
			countedUnregistered = false;
			n.connectionRegisteredOrClosed();
		}
		IrcUser u = user;
		if( u != null ) {
			// QUIT went out when the link was closed; this covers a connection that just ended
			ChannelCommands.quit(u, quitReason == null ? "Connection closed" : quitReason);
			remember(u);
		}
		ServerLink l = link;
		if( l != null ) {
			l.cut(quitReason == null ? "Connection closed" : quitReason);
		}
		n.releaseNick(this, nick);
		endCompression();
		if( outgoing != null && !server.isStopping() ) {
			LinkDialer d = server.getDialer();
			if( d != null ) {
				d.linkEnded(outgoing);
			}
		}
	}

	// Set the connection's deadline to the first timer due
	private void updateDeadline() {
		long first = 0;
		for (long due : new long[] {registrationDue, pingDue, floodDue}) {
			if( due != 0 && (first == 0 || due < first) ) {
				first = due;
			}
		}
		if( first == 0 ) {
			connection.clearDeadline();
		} else {
			connection.setDeadline(Math.max(1, first-now()));
		}
	}

	private static long now() {
		return System.currentTimeMillis();
	}

	// ------------------------------------------------------------------ commands

	private void handle(IrcMessage msg) throws IOException {
		if( msg.isNumeric() ) {
			// Clients don't send numerics; ignored
			return;
		}
		ServerLink l = link;
		if( l != null ) {
			l.handle(msg);
			return;
		}
		String cmd = msg.getCommand().toUpperCase(Locale.ROOT);
		if( outgoing != null && cmd.equals("ERROR") ) {
			// the server we dialed refused the link
			server.logInfo("Link to "+outgoing.name+" refused: "+(msg.getParamCount() > 0 ? msg.getParam(0) : ""));
			closeLink("Link refused");
			return;
		}
		if( user == null && !BEFORE_REGISTRATION.contains(cmd) ) {
			if( KNOWN.contains(cmd) ) {
				numeric(Numeric.ERR_NOTREGISTERED, "You have not registered");
			} else {
				unknown(cmd);
			}
			return;
		}
		node.countCommand(cmd, msg.toBytes().remaining());
		if( user != null && user.isService() && NOT_FOR_SERVICES.contains(cmd) ) {
			numeric(Numeric.ERR_RESTRICTED, "Your connection is restricted!");
			return;
		}
		switch (cmd) {
			case "PASS":   pass(msg); break;
			case "SERVER": server(msg); break;
			case "NICK":   nick(msg); break;
			case "USER":   user(msg); break;
			case "QUIT":   quit(msg); break;
			case "PING":   ping(msg); break;
			case "PONG":   pong(msg); break;
			case "MOTD":   motd(msg); break;
			case "LUSERS": lusers(msg); break;
			case "MODE":   mode(msg); break;
			case "JOIN":   channels.join(msg); break;
			case "PART":   channels.part(msg); break;
			case "TOPIC":  channels.topic(msg); break;
			case "NAMES":  channels.names(msg); break;
			case "LIST":   channels.list(msg); break;
			case "INVITE": channels.invite(msg); break;
			case "KICK":   channels.kick(msg); break;
			case "PRIVMSG": channels.message(msg, false); break;
			case "NOTICE": channels.message(msg, true); break;
			case "AWAY":   queries.away(msg); break;
			case "ISON":   queries.ison(msg); break;
			case "USERHOST": queries.userhost(msg); break;
			case "WHO":    queries.who(msg); break;
			case "WHOIS":  queries.whois(msg); break;
			case "WHOWAS": queries.whowas(msg); break;
			case "VERSION": queries.version(msg); break;
			case "TIME":   queries.time(msg); break;
			case "ADMIN":  queries.admin(msg); break;
			case "INFO":   queries.info(msg); break;
			case "STATS":  queries.stats(msg); break;
			case "LINKS":  queries.links(msg); break;
			case "TRACE":  queries.trace(msg); break;
			case "REHASH": operators.rehash(msg); break;
			case "DIE":    operators.die(msg); break;
			case "RESTART": operators.restart(msg); break;
			case "SUMMON": queries.summon(msg); break;
			case "USERS":  queries.users(msg); break;
			case "CONNECT": operators.connect(msg); break;
			case "SQUIT":  operators.squit(msg); break;
			case "WALLOPS": queries.wallops(msg); break;
			case "OPER":   operators.oper(msg); break;
			case "KILL":   operators.kill(msg); break;
			case "SERVICE": service(msg); break;
			case "SQUERY": services.squery(msg); break;
			case "SERVLIST": services.servlist(msg); break;
			default:       unknown(cmd); break;
		}
	}

	void logDebug(String text) {
		server.logDebug(() -> text);
	}

	void unknown(String cmd) {
		numeric(Numeric.ERR_UNKNOWNCOMMAND, cmd, "Unknown command");
	}

	boolean needParams(IrcMessage msg, int count) {
		if( msg.getParamCount() < count ) {
			numeric(Numeric.ERR_NEEDMOREPARAMS, msg.getCommand().toUpperCase(Locale.ROOT), "Not enough parameters");
			return false;
		}
		return true;
	}

	/** RFC 2812 section 3.1.1 */
	private void pass(IrcMessage msg) {
		if( user != null ) {
			numeric(Numeric.ERR_ALREADYREGISTRED, "Unauthorized command (already registered)");
			return;
		}
		if( needParams(msg, 1) ) {
			password = msg.getParam(0);
			// a server's PASS has the version and the flags too (RFC 2813 section 4.1.1)
			passVersion = msg.getParamCount() > 1 ? msg.getParam(1) : null;
			passFlags = msg.getParamCount() > 2 ? msg.getParam(2) : null;
			passOptions = msg.getParamCount() > 3 ? msg.getParam(3) : "";
		}
	}

	/**
	 * RFC 2813 sections 4.1.2 and 5.3: {@code SERVER name hopcount token info} after a PASS with
	 * its version and flags registers the connection as a link to another server (decision D72).
	 * The peer logs in as the principal named by the server name, with the PASS password, and
	 * needs the {@link IrcNode#PERMISSION_LINK} permission (D73).
	 */
	private void server(IrcMessage msg) throws IOException {
		if( user != null || userName != null || nick != null || link != null ) {
			numeric(Numeric.ERR_ALREADYREGISTRED, "Unauthorized command (already registered)");
			return;
		}
		if( password == null || passVersion == null || passVersion.length() < 4 || !passVersion.substring(0, 4).chars().allMatch(Character::isDigit) ) {
			closeLink("PASS with a password, a version and flags must come before SERVER");
			return;
		}
		if( msg.getParamCount() < 4 ) {
			closeLink("SERVER needs a name, a hop count, a token and an info");
			return;
		}
		String name = msg.getParam(0);
		int hops;
		int token;
		try {
			hops = Integer.parseInt(msg.getParam(1));
			token = Integer.parseInt(msg.getParam(2));
		} catch (NumberFormatException e) {
			hops = -1;
			token = -1;
		}
		if( !IrcSyntax.isServerName(name) || hops < 0 || token < 0 ) {
			closeLink("Bad SERVER message");
			return;
		}
		String given = password;
		password = null;
		if( outgoing != null ) {
			// this server dialed: the answer must come from the server it meant to reach (the server that answered
			// proved itself by its own registry, and by its certificate when the link is secure)
			if( !node.getCaseMapping().equals(name, outgoing.name) ) {
				closeLink("Expected server "+outgoing.name+", not "+name);
				return;
			}
		} else {
			OperatorCommands.Login login = operators.login(name, given, IrcNode.PERMISSION_LINK, "SERVER");
			if( login != OperatorCommands.Login.ALLOWED ) {
				closeLink(login == OperatorCommands.Login.WRONG ? "Access denied (password mismatch)" : "Access denied (no permission to link)");
				return;
			}
		}
		List<String> peerOptions = ServerLink.optionList(passOptions);
		if( peerOptions.contains(ServerLink.OPTION_P) && !node.hasProtections() ) {
			// RFC 2813 section 5.3.1.2: the peer requires the protections of every server it links to
			closeLink("Server protections are required (nickname delay and flood control)");
			return;
		}
		ServerLink l = new ServerLink(this, node);
		boolean compress = server.isLinkCompression() && peerOptions.contains(ServerLink.OPTION_Z);
		String refused = l.register(name, hops, token, msg.getParam(3), given, outgoing == null, compress);
		if( refused != null ) {
			closeLink(refused);
			return;
		}
		link = l;
		registrationDue = 0;
		updateDeadline();
		if( countedUnregistered ) {
			countedUnregistered = false;
			node.connectionRegisteredOrClosed();
		}
	}

	/**
	 * RFC 2812 section 3.1.6: {@code SERVICE nickname reserved distribution type reserved info}. The
	 * nickname is the login name and the PASS before it the password, checked as OPER's are (decision
	 * D50: the user registry, and the {@code admin} permission). That login replaces the connection
	 * password. A service is in the nickname space but is not counted or listed as a user.
	 */
	private void service(IrcMessage msg) throws IOException {
		if( user != null || userName != null ) {
			numeric(Numeric.ERR_ALREADYREGISTRED, "Unauthorized command (already registered)");
			return;
		}
		if( !needParams(msg, 6) ) {
			return;
		}
		String n = msg.getParam(0);
		if( !IrcSyntax.isNickname(n, node.getNickLength()) || n.equalsIgnoreCase("anonymous") ) {
			numeric(Numeric.ERR_ERRONEUSNICKNAME, n, "Erroneous nickname");
			return;
		}
		OperatorCommands.Login login = password == null ? OperatorCommands.Login.DENIED : operators.adminLogin(n, password, "SERVICE");
		password = null;
		if( login != OperatorCommands.Login.ALLOWED ) {
			if( login == OperatorCommands.Login.WRONG ) {
				numeric(Numeric.ERR_PASSWDMISMATCH, "Password incorrect");
			} else {
				numeric(Numeric.ERR_NOSERVICEHOST, "No service host");
			}
			if( connection.isTooManyLoginFailures() ) {
				closeLink("Too many failed SERVICE attempts");
			}
			return;
		}
		String old = nick;
		if( !n.equals(old) && !node.claimNick(this, old, n) ) {
			numeric(Numeric.ERR_NICKNAMEINUSE, n, "Nickname is already in use");
			return;
		}
		nick = n;
		userName = n;
		realName = msg.getParam(5);
		IrcUser u = new IrcUser(this, n, n, host, realName);
		u.becomeService(msg.getParam(2), msg.getParam(3), msg.getParam(5));
		registrationDue = 0;
		updateDeadline();
		if( countedUnregistered ) {
			countedUnregistered = false;
			node.connectionRegisteredOrClosed();
		}
		user = u;
		node.addUser(u);
		// the other servers get to know the service (RFC 2813 section 4.1.4), those the distribution mask lets
		for (ClientSession link : node.getLinks()) {
			ServerLink l = link.getLink();
			if( l.distributionAllows(u, node.getName()) && l.distributionAllows(u, l.getPeer().getName()) ) {
				link.send(ServerLink.serviceMessage(u, 1, 1));
			}
		}
		String name = node.getName();
		String version = node.getVersion();
		numeric(Numeric.RPL_YOURESERVICE, "You are service "+n);
		numeric(Numeric.RPL_YOURHOST, "Your host is "+name+", running version "+version);
		numeric(Numeric.RPL_CREATED, "This server was created "+CREATED.format(Instant.ofEpochMilli(node.getCreated())));
		numeric(Numeric.RPL_MYINFO, name, version, IrcNode.USER_MODES, IrcNode.CHANNEL_MODES);
	}

	/** RFC 2812 section 3.1.2 */
	private void nick(IrcMessage msg) throws IOException {
		if( msg.getParamCount() < 1 || msg.getParam(0).isEmpty() ) {
			numeric(Numeric.ERR_NONICKNAMEGIVEN, "No nickname given");
			return;
		}
		String n = msg.getParam(0);
		// "anonymous" is the origin of an anonymous channel's messages: no user may have it (RFC 2811 section 4.2.1)
		if( !IrcSyntax.isNickname(n, node.getNickLength()) || n.equalsIgnoreCase("anonymous") ) {
			numeric(Numeric.ERR_ERRONEUSNICKNAME, n, "Erroneous nickname");
			return;
		}
		IrcUser u = user;
		if( u != null && u.isRestricted() ) {
			numeric(Numeric.ERR_RESTRICTED, "Your connection is restricted!");
			return;
		}
		String old = nick;
		if( n.equals(old) ) {
			return;
		}
		if( !node.claimNick(this, old, n) ) {
			numeric(Numeric.ERR_NICKNAMEINUSE, n, "Nickname is already in use");
			return;
		}
		nick = n;
		if( u != null ) {
			Prefix from = u.getPrefix();
			node.remember(u.getNickname(), u.getUser(), u.getHost(), u.getRealName(), n);
			u.setNickname(n);
			ChannelCommands.nickChanged(u, IrcMessage.of(from, "NICK", java.util.Collections.singletonList(n)));
		} else {
			tryRegister();
		}
	}

	/**
	 * RFC 2812 section 3.1.3: {@code USER user mode unused :realname}. In RFC 1459's form the
	 * second parameter is a host name; one that isn't a number is read as mode 0.
	 */
	private void user(IrcMessage msg) throws IOException {
		if( user != null || userName != null ) {
			numeric(Numeric.ERR_ALREADYREGISTRED, "Unauthorized command (already registered)");
			return;
		}
		if( !needParams(msg, 4) ) {
			return;
		}
		String u = msg.getParam(0);
		if( !IrcSyntax.isUser(u) ) {
			numeric(Numeric.ERR_NEEDMOREPARAMS, "USER", "Not enough parameters");
			return;
		}
		try {
			userModeBits = Integer.parseInt(msg.getParam(1));
		} catch (NumberFormatException e) {
			userModeBits = 0;
		}
		userName = u;
		realName = msg.getParam(3);
		tryRegister();
	}

	// Register once both NICK and USER have come
	private void tryRegister() throws IOException {
		if( user != null || nick == null || userName == null ) {
			return;
		}
		if( !server.checkPassword(password) ) {
			// The framework counts it, delays the reply and bans an address that keeps failing
			connection.refuseLogin("wrong connection password");
			numeric(Numeric.ERR_PASSWDMISMATCH, "Password incorrect");
			closeLink("Bad password");
			return;
		}
		IrcUser u = new IrcUser(this, nick, userName, host, realName);
		// RFC 2812 section 3.1.3: bit 2 sets 'w', bit 3 sets 'i'
		if( (userModeBits & 4) != 0 ) {
			u.setMode('w');
		}
		if( (userModeBits & 8) != 0 ) {
			u.setMode('i');
		}
		registrationDue = 0;
		updateDeadline();
		if( countedUnregistered ) {
			countedUnregistered = false;
			node.connectionRegisteredOrClosed();
		}
		user = u;
		node.addUser(u);
		// the other servers get to know the user (RFC 2813 section 4.1.3): hop count 1, this server's token is 1
		node.sendToLinks(ServerLink.nickMessage(u, 1, 1), null);
		welcome(u);
	}

	/** 001-004, 005 (unless it is RPL_BOUNCE), LUSERS and the MOTD (RFC 2812 section 5.1) */
	private void welcome(IrcUser u) {
		String name = node.getName();
		String version = node.getVersion();
		numeric(Numeric.RPL_WELCOME, "Welcome to the Internet Relay Network "+u.getPrefix());
		numeric(Numeric.RPL_YOURHOST, "Your host is "+name+", running version "+version);
		numeric(Numeric.RPL_CREATED, "This server was created "+CREATED.format(Instant.ofEpochMilli(node.getCreated())));
		numeric(Numeric.RPL_MYINFO, name, version, IrcNode.USER_MODES, IrcNode.CHANNEL_MODES);
		sendIsupport();
		sendLusers();
		sendMotd();
		if( !u.getModes().equals("+") ) {
			send(IrcMessage.of(u.getPrefix(), "MODE", java.util.Arrays.asList(u.getNickname(), u.getModes())));
		}
	}

	/** RPL_ISUPPORT, unless this server's 005 is RPL_BOUNCE (decisions D4, D28) */
	void sendIsupport() {
		if( server.isIsupport() ) {
			for (List<String> tokens : isupportLines()) {
				tokens.add("are supported by this server");
				numeric(Numeric.RPL_ISUPPORT, tokens.toArray(new String[0]));
			}
		}
	}

	/** The RPL_ISUPPORT tokens, at most 13 to a line */
	private List<List<String>> isupportLines() {
		List<String> all = new ArrayList<String>();
		all.add("CASEMAPPING="+node.getCaseMapping().getName());
		all.add("CHANTYPES=#&+!");
		all.add("CHANLIMIT=#&:"+node.getMaxChannels());
		all.add("PREFIX=(ov)@+");
		all.add("CHANMODES=beI,k,l,aimnpqrst");
		all.add("CHANNELLEN="+IrcSyntax.MAX_CHANNEL_LENGTH);
		all.add("MODES="+ChannelCommands.MAX_MODE_PARAMS);
		all.add("NICKLEN="+node.getNickLength());
		String network = node.getNetwork();
		if( network != null && network.indexOf(' ') < 0 ) {
			all.add("NETWORK="+network);
		}
		List<List<String>> ret = new ArrayList<List<String>>();
		for (int i = 0; i < all.size(); i += 13) {
			ret.add(new ArrayList<String>(all.subList(i, Math.min(all.size(), i+13))));
		}
		return ret;
	}

	/** RFC 2812 section 3.1.7 */
	private void quit(IrcMessage msg) {
		String reason = msg.getParamCount() > 0 && !msg.getParam(0).isEmpty() ? "Quit: "+msg.getParam(0) : "Client Quit";
		closeLink(reason);
	}

	/** RFC 2812 section 3.7.2 */
	private void ping(IrcMessage msg) {
		if( msg.getParamCount() < 1 || msg.getParam(0).isEmpty() ) {
			numeric(Numeric.ERR_NOORIGIN, "No origin specified");
			return;
		}
		if( msg.getParamCount() > 1 && !isThisServer(msg.getParam(1)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(1), "No such server");
			return;
		}
		send(IrcMessage.of(node.getPrefix(), "PONG", java.util.Arrays.asList(node.getName(), msg.getParam(0))));
	}

	/** RFC 2812 section 3.7.3; that the client sent anything has already been noted */
	private void pong(IrcMessage msg) {
		if( msg.getParamCount() < 1 || msg.getParam(0).isEmpty() ) {
			numeric(Numeric.ERR_NOORIGIN, "No origin specified");
		}
	}

	/** RFC 2812 section 3.4.1 */
	private void motd(IrcMessage msg) {
		if( msg.getParamCount() > 0 && !isThisServer(msg.getParam(0)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(0), "No such server");
			return;
		}
		sendMotd();
	}

	private void sendMotd() {
		List<String> lines = node.getMotd();
		if( lines == null ) {
			numeric(Numeric.ERR_NOMOTD, "MOTD File is missing");
			return;
		}
		numeric(Numeric.RPL_MOTDSTART, "- "+node.getName()+" Message of the day - ");
		for (String line : lines) {
			numeric(Numeric.RPL_MOTD, "- "+line);
		}
		numeric(Numeric.RPL_ENDOFMOTD, "End of MOTD command");
	}

	/** RFC 2812 section 3.4.2; with no other servers the mask changes nothing */
	private void lusers(IrcMessage msg) {
		if( msg.getParamCount() > 1 && !isThisServer(msg.getParam(1)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(1), "No such server");
			return;
		}
		sendLusers();
	}

	/** RPL_LUSERCLIENT and RPL_LUSERME always; the others only when their count isn't 0 */
	private void sendLusers() {
		numeric(Numeric.RPL_LUSERCLIENT, "There are "+node.getUserCount()+" users and "+node.getServiceCount()+" services on "+(1+node.getServers().size())+" servers");
		int ops = node.getOperatorCount();
		if( ops > 0 ) {
			numeric(Numeric.RPL_LUSEROP, Integer.toString(ops), "operator(s) online");
		}
		int unknown = node.getUnregisteredCount();
		if( unknown > 0 ) {
			numeric(Numeric.RPL_LUSERUNKNOWN, Integer.toString(unknown), "unknown connection(s)");
		}
		int channels = node.getChannelCount();
		if( channels > 0 ) {
			numeric(Numeric.RPL_LUSERCHANNELS, Integer.toString(channels), "channels formed");
		}
		numeric(Numeric.RPL_LUSERME, "I have "+node.getLocalUserCount()+" clients and "+node.getLinks().size()+" servers");
	}

	/** RFC 2812 section 3.1.5 (user modes); a channel's are {@link ChannelCommands#mode(IrcMessage)} */
	private void mode(IrcMessage msg) {
		if( !needParams(msg, 1) ) {
			return;
		}
		String target = msg.getParam(0);
		if( IrcSyntax.looksLikeChannel(target) ) {
			channels.mode(msg);
			return;
		}
		IrcUser u = user;
		if( !node.getCaseMapping().equals(target, u.getNickname()) ) {
			numeric(Numeric.ERR_USERSDONTMATCH, "Cant change mode for other users");
			return;
		}
		if( msg.getParamCount() == 1 ) {
			numeric(Numeric.RPL_UMODEIS, u.getModes());
			return;
		}
		StringBuilder changes = new StringBuilder();
		char sign = '+';
		char written = 0;
		boolean unknownFlag = false;
		for (int i = 1; i < msg.getParamCount(); i++) {
			for (char c : msg.getParam(i).toCharArray()) {
				if( c == '+' || c == '-' ) {
					sign = c;
					continue;
				}
				if( IrcNode.USER_MODES.indexOf(c) < 0 ) {
					unknownFlag = true;
					continue;
				}
				boolean changed = false;
				switch (c) {
					case 'a':
						// Set and cleared only by AWAY
						break;
					case 'o': case 'O':
						// Only OPER sets these; a user may give them up
						changed = sign == '-' && u.clearMode(c);
						break;
					case 'r':
						// A restricted user can't lift it
						changed = sign == '+' && u.setMode(c);
						break;
					default:
						changed = sign == '+' ? u.setMode(c) : u.clearMode(c);
						break;
				}
				if( changed ) {
					if( written != sign ) {
						changes.append(sign);
						written = sign;
					}
					changes.append(c);
				}
			}
		}
		if( unknownFlag ) {
			numeric(Numeric.ERR_UMODEUNKNOWNFLAG, "Unknown MODE flag");
		}
		if( changes.length() > 0 ) {
			send(IrcMessage.of(u.getPrefix(), "MODE", java.util.Arrays.asList(u.getNickname(), changes.toString())));
		}
	}

	// A server parameter (MOTD, LUSERS, PING): this server's name, or a mask matching it
	boolean isThisServer(String name) {
		return node.getCaseMapping().equals(name, node.getName()) || Masks.matches(name, node.getName(), node.getCaseMapping());
	}

	// Put the user in the node's WHOWAS history, once
	private void remember(IrcUser u) {
		if( !remembered ) {
			remembered = true;
			node.remember(u.getNickname(), u.getUser(), u.getHost(), u.getRealName());
		}
	}

	// ------------------------------------------------------------------ sending

	/** Send a numeric reply to this client: {@code :server NNN nick params...} */
	void numeric(Numeric numeric, String... params) {
		String n = nick;
		send(IrcMessage.numeric(node.getPrefix(), numeric, n == null ? "*" : n, params));
	}

	/**
	 * Queue a message for this client; one that has more than the node's maxSendQueue waiting is
	 * dropped. May be called from any thread.
	 */
	public void send(IrcMessage msg) {
		INioConnection c = connection;
		if( c == null || closing ) {
			return;
		}
		if( c.getPendingWriteBytes() > node.getMaxSendQueue() ) {
			server.logInfo("Max SendQ exceeded, closing "+c);
			quitReason = "Max SendQ exceeded";
			closing = true;
			c.close();
			return;
		}
		try {
			ByteBuffer bytes = msg.toBytes();
			sentMessages.incrementAndGet();
			sentBytes.addAndGet(bytes.remaining());
			// one thread at a time, so that the messages are compressed in the order they are written
			synchronized (compressLock) {
				LinkCompression.Out out = compressOut;
				c.write(out == null ? bytes : out.compress(bytes));
			}
		} catch (IOException e) {
			// closed or closing
		}
	}

	/**
	 * Send ERROR and close once it has been sent (RFC 2812 sections 3.1.7, 3.7.4). Synchronized,
	 * because KILL ends another user's link from the killer's connection.
	 */
	synchronized void closeLink(String reason) {
		if( closing ) {
			return;
		}
		ServerLink l = link;
		if( l != null ) {
			// RFC 2813 section 4.1.6: the peer is told which server is cut off, before the ERROR
			l.closing(reason);
		}
		send(IrcMessage.of(null, "ERROR", java.util.Collections.singletonList("Closing Link: "+host+" ("+reason+")")));
		closing = true;
		quitReason = reason;
		if( l != null ) {
			l.cut(reason);
		}
		IrcUser u = user;
		if( u != null ) {
			ChannelCommands.quit(u, reason);
			remember(u);
		}
		// The nickname is free at once, not when the socket has finished closing
		node.releaseNick(this, nick);
		connection.closeAfterFlush();
	}

	// ------------------------------------------------------------------ for other sessions

	IrcServer getServer() {
		return server;
	}

	IrcNode getNode() {
		return node;
	}

	/**
	 * RFC 2813 section 5.3.1.1: from here on what is sent and what is received is compressed. The last message that
	 * isn't is the SERVER of the server that answers (decision D96).
	 */
	void startCompression() {
		INioConnection c = connection;
		synchronized (compressLock) {
			compressOut = new LinkCompression.Out();
			compressIn = new LinkCompression.In(c.getDecoder());
			c.setDecoder(compressIn);
		}
	}

	/** @return true if the link is compressed */
	boolean isCompressed() {
		return compressOut != null;
	}

	private void endCompression() {
		synchronized (compressLock) {
			if( compressOut != null ) {
				compressOut.end();
				compressOut = null;
			}
		}
		LinkCompression.In in = compressIn;
		if( in != null ) {
			in.end();
		}
	}

	/** @return what this connection is as a link to another server, or null if it isn't one */
	ServerLink getLink() {
		return link;
	}

	/** @return the nickname, or null before NICK */
	public String getNickname() {
		return nick;
	}

	/** @return the registered user, or null before registration */
	public IrcUser getUser() {
		return user;
	}

	public String getHost() {
		return host;
	}

	public INioConnection getConnection() {
		return connection;
	}
}
