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

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Prefix;
import us.bringardner.parley.irc.protocol.Masks;
import us.bringardner.parley.irc.protocol.Numeric;

/**
 * The query commands of stage 1 step (c) for one client (decision D47): AWAY, ISON, USERHOST, WHO,
 * WHOIS, WHOWAS, VERSION, TIME, ADMIN, INFO and STATS (RFC 2812 sections 3.4, 3.6, 4.1, 4.8 and 4.9),
 * and WALLOPS (section 4.7). Like {@link ChannelCommands}, it is used from the one session's handler
 * calls, and other users are only read.
 *
 * @author Tony Bringardner
 */
class QueryCommands {

	/** The most nicknames USERHOST answers for (RFC 2812 section 4.8) */
	static final int MAX_USERHOST = 5;
	/** The longest list of channels in one RPL_WHOISCHANNELS, so the line stays under 512 bytes */
	private static final int MAX_CHANNEL_LIST = 350;
	private static final DateTimeFormatter LOCAL_TIME = DateTimeFormatter.ofPattern("EEEE MMMM d yyyy -- HH:mm:ss XXX", Locale.ROOT);

	private final ClientSession session;
	private final IrcNode node;

	QueryCommands(ClientSession session, IrcNode node) {
		this.session = session;
		this.node = node;
	}

	private IrcUser me() {
		return session.getUser();
	}

	private void numeric(Numeric numeric, String... params) {
		session.numeric(numeric, params);
	}

	private static List<String> split(String list) {
		List<String> ret = new ArrayList<String>();
		for (String s : list.split(",")) {
			if( !s.isEmpty() ) {
				ret.add(s);
			}
		}
		return ret;
	}

	/** Every nickname in the parameters, which may also hold several separated by spaces */
	private static List<String> nicknames(IrcMessage msg, int from) {
		List<String> ret = new ArrayList<String>();
		for (int i = from; i < msg.getParamCount(); i++) {
			for (String n : msg.getParam(i).split(" ")) {
				if( !n.isEmpty() ) {
					ret.add(n);
				}
			}
		}
		return ret;
	}

	/** @return true if the two users are on a channel together */
	private static boolean shareChannel(IrcUser a, IrcUser b) {
		for (IrcChannel ch : a.getChannels()) {
			if( ch.isMember(b) ) {
				return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------ AWAY, ISON, USERHOST

	/** RFC 2812 section 4.1: AWAY with a text marks the user away, without one back */
	void away(IrcMessage msg) {
		IrcUser u = me();
		if( msg.getParamCount() > 0 && !msg.getParam(0).isEmpty() ) {
			u.setAway(msg.getParam(0));
			numeric(Numeric.RPL_NOWAWAY, "You have been marked as being away");
		} else {
			u.setAway(null);
			numeric(Numeric.RPL_UNAWAY, "You are no longer marked as being away");
		}
	}

	/** RFC 2812 section 4.9: which of the nicknames are on */
	void ison(IrcMessage msg) {
		List<String> asked = nicknames(msg, 0);
		if( asked.isEmpty() ) {
			session.needParams(msg, 1);
			return;
		}
		List<String> on = new ArrayList<String>();
		for (String n : asked) {
			IrcUser u = node.findUser(n);
			if( u != null && !on.contains(u.getNickname()) ) {
				on.add(u.getNickname());
			}
		}
		numeric(Numeric.RPL_ISON, String.join(" ", on));
	}

	/** RFC 2812 section 4.8: {@code nick[*]=+|-user@host} for up to five nicknames */
	void userhost(IrcMessage msg) {
		List<String> asked = nicknames(msg, 0);
		if( asked.isEmpty() ) {
			session.needParams(msg, 1);
			return;
		}
		List<String> replies = new ArrayList<String>();
		for (String n : asked.subList(0, Math.min(MAX_USERHOST, asked.size()))) {
			IrcUser u = node.findUser(n);
			if( u != null ) {
				replies.add(u.getNickname()+(u.isOperator() ? "*" : "")+"="+(u.isAway() ? "-" : "+")+u.getUser()+"@"+u.getHost());
			}
		}
		numeric(Numeric.RPL_USERHOST, String.join(" ", replies));
	}

	// ------------------------------------------------------------------ WHO

	/**
	 * RFC 2812 section 3.6.1: {@code WHO [mask [o]]}. No mask, 0 or * means everyone the user may
	 * see. A channel name lists its members; any other mask is matched against the nickname, user
	 * name, host, server and real name. A user with mode i is left out unless the asker is on a
	 * channel with them (or is the user).
	 */
	void who(IrcMessage msg) {
		IrcUser u = me();
		String mask = msg.getParamCount() > 0 ? msg.getParam(0) : "*";
		boolean operatorsOnly = msg.getParamCount() > 1 && msg.getParam(1).equalsIgnoreCase("o");
		if( mask.isEmpty() || mask.equals("0") ) {
			mask = "*";
		}
		IrcChannel channel = node.findChannel(mask);
		if( channel != null ) {
			if( !(channel.isSecret() && !channel.isMember(u)) ) {
				boolean member = channel.isMember(u);
				for (IrcUser m : channel.getMembers()) {
					if( (m.isInvisible() && !member && m != u) || (operatorsOnly && !m.isOperator()) || channel.hides(u, m) ) {
						continue;
					}
					whoReply(channel, m);
				}
			}
		} else if( !IrcSyntax.looksLikeChannel(mask) ) {
			for (IrcUser other : node.getUsers()) {
				if( other.isInvisible() && other != u && !shareChannel(u, other) ) {
					continue;
				}
				if( operatorsOnly && !other.isOperator() ) {
					continue;
				}
				if( mask.equals("*") || matchesWho(mask, other) ) {
					whoReply(null, other);
				}
			}
		}
		numeric(Numeric.RPL_ENDOFWHO, mask, "End of WHO list");
	}

	private boolean matchesWho(String mask, IrcUser other) {
		return Masks.matches(mask, other.getNickname(), node.getCaseMapping())
				|| Masks.matches(mask, other.getUser(), node.getCaseMapping())
				|| Masks.matches(mask, other.getHost(), node.getCaseMapping())
				|| Masks.matches(mask, node.getName(), node.getCaseMapping())
				|| Masks.matches(mask, other.getRealName(), node.getCaseMapping());
	}

	// One RPL_WHOREPLY; with no channel asked for, the channel the asker may see that the user is on
	private void whoReply(IrcChannel asked, IrcUser other) {
		IrcUser u = me();
		IrcChannel shown = asked;
		if( shown == null ) {
			for (IrcChannel ch : other.getChannels()) {
				if( (!(ch.isSecret() || ch.isPrivate()) || ch.isMember(u)) && !ch.hides(u, other) ) {
					shown = ch;
					break;
				}
			}
		}
		StringBuilder flags = new StringBuilder(other.isAway() ? "G" : "H");
		if( other.isOperator() ) {
			flags.append('*');
		}
		if( shown != null ) {
			IrcChannel.Member m = shown.member(other);
			if( m != null ) {
				flags.append(m.prefix());
			}
		}
		numeric(Numeric.RPL_WHOREPLY, shown == null ? "*" : shown.getName(), other.getUser(), other.getHost(),
				other.getServerName(node.getName()), other.getNickname(), flags.toString(), other.getHopCount()+" "+other.getRealName());
	}

	// ------------------------------------------------------------------ WHOIS and WHOWAS

	/**
	 * RFC 2812 section 3.6.2: {@code WHOIS [target] mask[,mask...]}. A nickname without wildcards
	 * finds that user even if invisible; a mask with wildcards finds only the users who aren't.
	 */
	void whois(IrcMessage msg) {
		if( msg.getParamCount() < 1 ) {
			numeric(Numeric.ERR_NONICKNAMEGIVEN, "No nickname given");
			return;
		}
		String masks = msg.getParam(msg.getParamCount() > 1 ? 1 : 0);
		if( msg.getParamCount() > 1 && !session.isThisServer(msg.getParam(0)) && node.findUser(msg.getParam(0)) == null ) {
			// The target is a server, or a nickname (its server); this node has only itself
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(0), "No such server");
			return;
		}
		for (String mask : split(masks)) {
			boolean found = false;
			if( Masks.hasWildcards(mask) ) {
				for (IrcUser other : node.getUsers()) {
					if( !other.isInvisible() && Masks.matches(mask, other.getNickname(), node.getCaseMapping()) ) {
						whoisReplies(other);
						found = true;
					}
				}
			} else {
				IrcUser other = node.findUser(mask);
				if( other != null ) {
					whoisReplies(other);
					found = true;
				}
			}
			if( !found ) {
				numeric(Numeric.ERR_NOSUCHNICK, mask, "No such nick/channel");
			}
			numeric(Numeric.RPL_ENDOFWHOIS, mask, "End of WHOIS list");
		}
	}

	private void whoisReplies(IrcUser other) {
		IrcUser u = me();
		String nick = other.getNickname();
		numeric(Numeric.RPL_WHOISUSER, nick, other.getUser(), other.getHost(), "*", other.getRealName());
		// The channels the asker may know of: not secret or private ones it isn't on
		List<String> channels = new ArrayList<String>();
		for (IrcChannel ch : other.getChannels()) {
			if( ((ch.isSecret() || ch.isPrivate()) && !ch.isMember(u)) || ch.hides(u, other) ) {
				continue;
			}
			IrcChannel.Member m = ch.member(other);
			channels.add((m == null ? "" : m.prefix())+ch.getName());
		}
		StringBuilder line = new StringBuilder();
		for (String c : channels) {
			if( line.length() > 0 && line.length()+c.length()+1 > MAX_CHANNEL_LIST ) {
				numeric(Numeric.RPL_WHOISCHANNELS, nick, line.toString());
				line.setLength(0);
			}
			if( line.length() > 0 ) {
				line.append(' ');
			}
			line.append(c);
		}
		if( line.length() > 0 ) {
			numeric(Numeric.RPL_WHOISCHANNELS, nick, line.toString());
		}
		RemoteServer on = other instanceof RemoteUser ? ((RemoteUser)other).getServer() : null;
		numeric(Numeric.RPL_WHOISSERVER, nick, other.getServerName(node.getName()), on == null ? node.getDescription() : on.getInfo());
		if( other.isOperator() ) {
			numeric(Numeric.RPL_WHOISOPERATOR, nick, "is an IRC operator");
		}
		if( other.isAway() ) {
			numeric(Numeric.RPL_AWAY, nick, other.getAwayMessage());
		}
		long now = System.currentTimeMillis();
		numeric(Numeric.RPL_WHOISIDLE, nick, Long.toString(Math.max(0, now-other.getLastActive())/1000),
				Long.toString(other.getSignOn()/1000), "seconds idle, signon time");
	}

	/**
	 * RFC 2812 section 3.6.3: {@code WHOWAS nick[,nick...] [count [target]]}, newest first; count
	 * is the most entries for each nickname, none or a number below 1 means all of them.
	 */
	void whowas(IrcMessage msg) {
		if( msg.getParamCount() < 1 || msg.getParam(0).isEmpty() ) {
			numeric(Numeric.ERR_NONICKNAMEGIVEN, "No nickname given");
			return;
		}
		int count = 0;
		if( msg.getParamCount() > 1 ) {
			try {
				count = Integer.parseInt(msg.getParam(1));
			} catch (NumberFormatException e) {
				count = 0;
			}
		}
		if( msg.getParamCount() > 2 && !session.isThisServer(msg.getParam(2)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(2), "No such server");
			return;
		}
		for (String nick : new LinkedHashSet<String>(split(msg.getParam(0)))) {
			List<IrcNode.PastUser> past = node.history(nick, count);
			if( past.isEmpty() ) {
				numeric(Numeric.ERR_WASNOSUCHNICK, nick, "There was no such nickname");
			}
			for (IrcNode.PastUser p : past) {
				numeric(Numeric.RPL_WHOWASUSER, p.nick, p.user, p.host, "*", p.realName);
				numeric(Numeric.RPL_WHOISSERVER, p.nick, node.getName(),
						DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(p.left).atZone(ZoneId.systemDefault())));
			}
			numeric(Numeric.RPL_ENDOFWHOWAS, nick, "End of WHOWAS");
		}
	}

	// ------------------------------------------------------------------ VERSION, TIME, ADMIN, INFO, STATS

	// A target parameter: false (and 402 sent) if it isn't this server
	private boolean thisServer(IrcMessage msg, int index) {
		if( msg.getParamCount() > index && !session.isThisServer(msg.getParam(index)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(index), "No such server");
			return false;
		}
		return true;
	}

	/** RFC 2812 section 3.4.3; RPL_ISUPPORT follows when this server sends it (decision D4) */
	void version(IrcMessage msg) {
		if( !thisServer(msg, 0) ) {
			return;
		}
		numeric(Numeric.RPL_VERSION, node.getVersion()+".0", node.getName(), node.getDescription());
		session.sendIsupport();
	}

	/** RFC 2812 section 3.4.6 */
	void time(IrcMessage msg) {
		if( !thisServer(msg, 0) ) {
			return;
		}
		numeric(Numeric.RPL_TIME, node.getName(), LOCAL_TIME.format(Instant.now().atZone(ZoneId.systemDefault())));
	}

	/** RFC 2812 section 3.4.9; 423 when none of the node's admin settings is set (decision D47) */
	void admin(IrcMessage msg) {
		if( !thisServer(msg, 0) ) {
			return;
		}
		String loc1 = node.getAdminLine(IrcNode.PROPERTY_ADMIN_LOCATION_1);
		String loc2 = node.getAdminLine(IrcNode.PROPERTY_ADMIN_LOCATION_2);
		String email = node.getAdminLine(IrcNode.PROPERTY_ADMIN_EMAIL);
		if( loc1 == null && loc2 == null && email == null ) {
			numeric(Numeric.ERR_NOADMININFO, node.getName(), "No administrative info available");
			return;
		}
		numeric(Numeric.RPL_ADMINME, node.getName(), "Administrative info");
		numeric(Numeric.RPL_ADMINLOC1, loc1 == null ? "" : loc1);
		numeric(Numeric.RPL_ADMINLOC2, loc2 == null ? "" : loc2);
		numeric(Numeric.RPL_ADMINEMAIL, email == null ? "" : email);
	}

	/** RFC 2812 section 3.4.10 */
	void info(IrcMessage msg) {
		if( !thisServer(msg, 0) ) {
			return;
		}
		List<String> lines = Arrays.asList(
				node.getVersion(),
				"A Parley IRC server (RFC 2810 to 2813, RFC 7194)",
				"Up since "+DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(node.getCreated()).atZone(ZoneId.systemDefault())),
				"Server name: "+node.getName());
		for (String line : lines) {
			numeric(Numeric.RPL_INFO, line);
		}
		numeric(Numeric.RPL_ENDOFINFO, "End of INFO list");
	}

	/**
	 * RFC 2812 section 3.4.4: {@code STATS [query [target]]}. Answers l (links: one line for each link of this server
	 * ), m (commands used: command, count, bytes, remote count), o (operator lines:
	 * operators come from the user registry, so none are listed) and u (uptime); any other
	 * letter gets only the end of the report.
	 */
	void stats(IrcMessage msg) {
		if( !thisServer(msg, 1) ) {
			return;
		}
		String query = msg.getParamCount() > 0 && !msg.getParam(0).isEmpty() ? msg.getParam(0).substring(0, 1) : "*";
		switch (query) {
			case "m":
				for (Object[] c : node.commandStats()) {
					numeric(Numeric.RPL_STATSCOMMANDS, (String)c[0], c[1].toString(), c[2].toString(), "0");
				}
				break;
			case "l":
				// RFC 2812 section 3.4.4: the links of this server, with what has gone over each
				for (ClientSession link : node.getLinks()) {
					long[] t = link.getTraffic();
					numeric(Numeric.RPL_STATSLINKINFO, link.getLink().getPeer().getName(), "0", Long.toString(t[0]), Long.toString(t[1]/1024),
							Long.toString(t[2]), Long.toString(t[3]/1024), Long.toString(t[4]/1000));
				}
				break;
			case "u": {
				long s = Math.max(0, System.currentTimeMillis()-node.getCreated())/1000;
				numeric(Numeric.RPL_STATSUPTIME, String.format(Locale.ROOT, "Server Up %d days %d:%02d:%02d",
						s/86400, (s%86400)/3600, (s%3600)/60, s%60));
				break;
			}
			default:
				break;
		}
		numeric(Numeric.RPL_ENDOFSTATS, query, "End of STATS report");
	}

	/**
	 * RFC 2812 section 3.4.5: {@code LINKS [[remote server] server mask]}: the servers of the network this server knows,
	 * with the hop count and the description. Asking another server is not supported.
	 */
	void links(IrcMessage msg) {
		if( !thisServer(msg, msg.getParamCount() > 1 ? 0 : 1) ) {
			return;
		}
		String mask = msg.getParamCount() > 0 ? msg.getParam(msg.getParamCount()-1) : "*";
		if( node.getCaseMapping().equals(mask, "*") || Masks.matches(mask, node.getName(), node.getCaseMapping()) ) {
			numeric(Numeric.RPL_LINKS, mask, node.getName(), "0 "+node.getDescription());
		}
		for (RemoteServer s : node.getServers()) {
			if( Masks.matches(mask, s.getName(), node.getCaseMapping()) ) {
				numeric(Numeric.RPL_LINKS, mask, s.getName(), s.getHopCount()+" "+s.getInfo());
			}
		}
		numeric(Numeric.RPL_ENDOFLINKS, mask, "End of LINKS list");
	}

	// ------------------------------------------------------------------ SUMMON, USERS, TRACE

	/** RFC 2812 section 4.5: this server has no users' terminals to summon, so it is disabled (reply 445) */
	void summon(IrcMessage msg) {
		if( msg.getParamCount() < 1 ) {
			numeric(Numeric.ERR_NORECIPIENT, "No recipient given (SUMMON)");
			return;
		}
		if( msg.getParamCount() > 1 && !session.isThisServer(msg.getParam(1)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(1), "No such server");
			return;
		}
		numeric(Numeric.ERR_SUMMONDISABLED, "SUMMON has been disabled");
	}

	/** RFC 2812 section 4.6: there is no list of users logged in to the host, so it is disabled (reply 446) */
	void users(IrcMessage msg) {
		if( !thisServer(msg, 0) ) {
			return;
		}
		numeric(Numeric.ERR_USERSDISABLED, "USERS has been disabled");
	}

	/**
	 * RFC 2812 section 3.4.8: {@code TRACE [target]}: the route to the target and what this server has
	 * connected: its links (206), and its own users (205, or 204 for operators) which only an operator is shown, all
	 * ended by 262. The target is a server or the nickname of a user.
	 */
	void trace(IrcMessage msg) {
		String target = msg.getParamCount() > 0 ? msg.getParam(0) : null;
		String version = node.getVersion()+".0";
		if( target != null && !session.isThisServer(target) ) {
			IrcUser u = node.findUser(target);
			RemoteServer rs = u == null ? node.findServerByMask(target) : null;
			if( u != null && !(u instanceof RemoteUser) ) {
				numeric(u.isOperator() ? Numeric.RPL_TRACEOPERATOR : Numeric.RPL_TRACEUSER, "User", "0", u.getNickname()+"["+u.getUser()+"@"+u.getHost()+"]");
				numeric(Numeric.RPL_TRACEEND, node.getName(), version, "End of TRACE");
			} else if( u != null || rs != null ) {
				// Another server's: the first server on the way to it is a link of this one
				RemoteServer next = rs != null ? rs : ((RemoteUser)u).getServer();
				numeric(Numeric.RPL_TRACELINK, "Link", version, next.getName(), "V"+version);
				numeric(Numeric.RPL_TRACEEND, next.getName(), version, "End of TRACE");
			} else {
				numeric(Numeric.ERR_NOSUCHSERVER, target, "No such server");
			}
			return;
		}
		for (RemoteServer s : node.getServers()) {
			if( s.getHopCount() == 1 ) {
				numeric(Numeric.RPL_TRACESERVER, "Serv", "0", "1S 0C", s.getName(), "*!*@"+node.getName(), "V"+version);
			}
		}
		if( me().isOperator() ) {
			for (IrcUser u : node.getUsers()) {
				if( u instanceof RemoteUser || u.isService() ) {
					continue;
				}
				numeric(u.isOperator() ? Numeric.RPL_TRACEOPERATOR : Numeric.RPL_TRACEUSER, "User", "0", u.getNickname()+"["+u.getUser()+"@"+u.getHost()+"]");
			}
		}
		numeric(Numeric.RPL_TRACEEND, node.getName(), version, "End of TRACE");
	}

	// ------------------------------------------------------------------ WALLOPS

	/**
	 * RFC 2812 section 4.7: a message to every user with user mode w. Only operators may send it
	 * (decision D47); RFC 2812 leaves that open for clients.
	 */
	void wallops(IrcMessage msg) {
		if( !session.needParams(msg, 1) ) {
			return;
		}
		IrcUser u = me();
		if( !u.isOperator() ) {
			numeric(Numeric.ERR_NOPRIVILEGES, "Permission Denied- You're not an IRC operator");
			return;
		}
		IrcMessage out = IrcMessage.of(u.getPrefix(), "WALLOPS", Collections.singletonList(msg.getParam(0)));
		for (IrcUser other : node.getUsers()) {
			if( other.hasMode('w') && !(other instanceof RemoteUser) ) {
				other.send(out);
			}
		}
		// each other server once; it tells its own users (RFC 2813 section 4)
		node.sendToLinks(out.withPrefix(Prefix.server(u.getNickname())), null);
	}
}
