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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.Masks;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Prefix;

/**
 * What a {@link ClientSession} is when its connection is a link to another server instead of a
 * user (RFC 2813 section 4.1; decisions D72 to D74). It is made when the connection has sent PASS
 * and then SERVER and the peer has logged in with the link permission (D73).
 * <p>
 * This step keeps the table of servers (the spanning tree) and nothing else of the network's
 * state: SERVER introduces a server behind the peer, SQUIT takes one away, and a closed link
 * takes the servers behind it away.
 *
 * @author Tony Bringardner
 */
final class ServerLink {

	/** PASS's version: 2.10 (RFC 2813 section 4.1.1), with no patch level */
	static final String VERSION = "0210";
	/** PASS's flags: the implementation's name, '|', its flags (none) */
	static final String FLAGS = "parley-irc|";
	/** RFC 2813 section 4.1.1: the options of PASS: link compression, and protections the other server must have too */
	static final String OPTION_Z = "Z";
	static final String OPTION_P = "P";

	/** @return the options this server puts in its PASS: Z if it wants compression, P if it has the protections */
	static String options(IrcNode node, boolean compression) {
		return (compression ? OPTION_Z : "")+(node.hasProtections() ? OPTION_P : "");
	}

	/** @return the options of a PASS, one for each character */
	static List<String> optionList(String options) {
		List<String> ret = new java.util.ArrayList<String>();
		if( options != null ) {
			for (char c : options.toCharArray()) {
				ret.add(String.valueOf(c));
			}
		}
		return ret;
	}

	private final ClientSession session;
	private final IrcNode node;
	private RemoteServer peer;
	private boolean cut;
	// The servers by the tokens the peer gave them (unique on the link, RFC 2813 section 4.1.2)
	private final Map<Integer, RemoteServer> inTokens = new HashMap<Integer, RemoteServer>();
	// The tokens this server gives the servers it introduces to the peer; 1 is this server
	private final Map<String, Integer> outTokens = new HashMap<String, Integer>();
	private int nextToken = 2;

	ServerLink(ClientSession session, IrcNode node) {
		this.session = session;
		this.node = node;
	}

	/** @return the peer, or null before it is registered */
	RemoteServer getPeer() {
		return peer;
	}

	private void send(String prefix, String command, String... params) {
		session.send(IrcMessage.of(prefix == null ? null : Prefix.server(prefix), command, Arrays.asList(params)));
	}

	/**
	 * Register the peer once it has logged in: put it in the table, answer with this server's PASS
	 * and SERVER, tell it the servers this one knows of (RFC 2813 section 5.3.2: the servers come
	 * first), and tell the other links of the new server.
	 *
	 * @param password what the peer sent in PASS
	 * @param answer true for a peer that dialed this server (it is answered with PASS and SERVER); false for
	 *            one this server dialed, which has been sent them already
	 * @return null, or why the link is refused (the connection is closed with it)
	 */
	String register(String name, int hopCount, int token, String info, String password, boolean answer, boolean compress) {
		RemoteServer added = node.addServer(name, 1, token, info, session, null);
		if( added == null ) {
			// RFC 2813 section 4.1.2: a server that is known already would make a loop; close this connection
			return "Server "+name+" is already known";
		}
		peer = added;
		inTokens.put(token, added);
		// A password for the peer is not configured yet (outgoing links, decision D76): the one it
		// logged in with goes back, which only shows the peer that this server has seen it
		if( answer ) {
			// Z only when the peer asked for it too (RFC 2813 section 5.3.1.1)
			String options = options(node, compress);
			if( options.isEmpty() ) {
				send(null, "PASS", password, VERSION, FLAGS);
			} else {
				send(null, "PASS", password, VERSION, FLAGS, options);
			}
			// RFC 1459's form, name hop info: every server accepts it, and ngIRCd refuses RFC 2813's with a token to register (D116)
			send(null, "SERVER", node.getName(), "1", node.getDescription());
		}
		if( compress ) {
			session.startCompression();
		}
		for (RemoteServer s : node.getServers()) {
			if( s != added ) {
				introduce(s);
			}
		}
		// then the users (RFC 2813 section 5.3.2)
		// (the services after the users: NICK and SERVICE are both clients, section 5.3.2)
		for (IrcUser u : node.getUsers()) {
			session.send(nickMessage(u, u.getHopCount()+1, u instanceof RemoteUser ? tokenFor(((RemoteUser)u).getServer()) : 1, node.getName()));
		}
		for (IrcUser s : node.getServices()) {
			if( distributionAllows(s, peer.getName()) ) {
				session.send(serviceMessage(s, s.getHopCount()+1, s instanceof RemoteUser ? tokenFor(((RemoteUser)s).getServer()) : 1));
			}
		}
		burstChannels();
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				other.getLink().introduce(added);
			}
		}
		return null;
	}

	/** RFC 2813 section 5.3.2: last the channels, NJOIN for the members and MODE for the modes */
	private void burstChannels() {
		Prefix me = Prefix.server(node.getName());
		for (IrcChannel ch : node.getChannels()) {
			if( ch.isLocalOnly() || ch.isModeless() && ch.getMemberCount() == 0 ) {
				continue;
			}
			synchronized (ch) {
				List<String> names = new ArrayList<String>();
				for (IrcUser u : ch.getMembers()) {
					IrcChannel.Member m = ch.member(u);
					names.add((m.creator ? "@@" : m.op ? "@" : "")+(m.voice ? "+" : "")+u.getNickname());
				}
				for (int i = 0; i < names.size(); i += 10) {
					session.send(IrcMessage.of(me, "NJOIN", Arrays.asList(ch.getName(), String.join(",", names.subList(i, Math.min(names.size(), i+10))))));
				}
				if( !ch.isModeless() ) {
					List<String> modes = new ArrayList<String>();
					modes.add(ch.getName());
					modes.addAll(ch.modes(true));
					if( modes.get(1).length() > 1 ) {
						session.send(IrcMessage.of(me, "MODE", modes));
					}
				}
				for (char list : new char[] {'b', 'e', 'I'}) {
					for (String mask : ch.getList(list)) {
						session.send(IrcMessage.of(me, "MODE", Arrays.asList(ch.getName(), "+"+list, mask)));
					}
				}
			}
		}
	}

	/** RFC 2813 section 4.1.3: {@code NICK nickname hopcount username host servertoken umode realname} */
	/** RFC 2813 section 4.1.4: {@code SERVICE servicename servertoken distribution type hopcount :info} */
	static IrcMessage serviceMessage(IrcUser s, int hopCount, int token) {
		IrcUser.ServiceInfo info = s.getService();
		return IrcMessage.of(null, "SERVICE", Arrays.asList(s.getNickname(), Integer.toString(token), info.getDistribution(),
				info.getType(), Integer.toString(hopCount), info.getInfo()));
	}

	/**
	 * RFC 2813 section 4.1.4: a server may know a service only if every server on the way to it matches the
	 * distribution mask. The server that sends it checks the server it sends to (and itself, for a service of its own).
	 */
	boolean distributionAllows(IrcUser service, String serverName) {
		return Masks.matches(service.getService().getDistribution(), serverName, node.getCaseMapping());
	}

	/** The NICK of RFC 2813 section 4.1.3, with the name of the user's server as prefix (ngIRCd refuses it without one, D116) */
	static IrcMessage nickMessage(IrcUser u, int hopCount, int token, String thisServer) {
		return IrcMessage.of(Prefix.server(u.getServerName(thisServer)), "NICK", Arrays.asList(u.getNickname(), Integer.toString(hopCount), u.getUser(), u.getHost(),
				Integer.toString(token), u.getModes(), u.getRealName()));
	}

	// The token this link uses for a server (given when it was introduced to it); the peer's is the one it gave itself
	private int tokenFor(RemoteServer s) {
		Integer ret = outTokens.get(s.getName());
		return ret == null ? 1 : ret;
	}



	// Tell the peer of a server it can be reached through this server (the burst, and a new server)
	private void introduce(RemoteServer s) {
		int token = nextToken++;
		outTokens.put(s.getName(), token);
		String from = s.getParent() == null ? node.getName() : s.getParent().getName();
		send(from, "SERVER", s.getName(), Integer.toString(s.getHopCount()+1), Integer.toString(token), s.getInfo());
	}

	/** Handle what the peer sends once it is registered */
	void handle(IrcMessage msg) {
		String cmd = msg.getCommand().toUpperCase(Locale.ROOT);
		switch (cmd) {
			case "SERVER":
				server(msg);
				break;
			case "SQUIT":
				squit(msg);
				break;
			case "NICK":
				nick(msg);
				break;
			case "SERVICE":
				service(msg);
				break;
			case "SQUERY":
				squery(msg);
				break;
			case "CONNECT":
				connect(msg);
				break;
			case "QUIT":
				quit(msg);
				break;
			case "KILL":
				kill(msg);
				break;
			case "PRIVMSG":
			case "NOTICE":
				message(msg, cmd);
				break;
			case "MODE":
				mode(msg);
				break;
			case "WALLOPS":
				wallops(msg);
				break;
			case "JOIN":
				join(msg);
				break;
			case "NJOIN":
				njoin(msg);
				break;
			case "PART":
				part(msg);
				break;
			case "KICK":
				kick(msg);
				break;
			case "TOPIC":
				topic(msg);
				break;
			case "INVITE":
				invite(msg);
				break;
			case "PING":
				if( msg.getParamCount() > 0 ) {
					send(node.getName(), "PONG", node.getName(), msg.getParam(0));
				}
				break;
			case "PONG":
				// that anything arrived has been noted
				break;
			case "ERROR":
				session.closeLink("Error from "+peer.getName()+": "+(msg.getParamCount() > 0 ? msg.getParam(0) : ""));
				break;
			default:
				// The users and channels of the network come with the next steps (decision D72)
				session.logDebug("Ignoring "+cmd+" from "+peer.getName());
				break;
		}
	}

	/** @return the server a message comes from: no prefix or the peer's name is the peer; else a server behind the peer; else null */
	private RemoteServer origin(IrcMessage msg) {
		Prefix p = msg.getPrefix();
		if( p == null || node.getCaseMapping().equals(p.getName(), peer.getName()) ) {
			return peer;
		}
		RemoteServer ret = node.findServer(p.getName());
		return ret != null && ret.getLink() == session ? ret : null;
	}

	/** RFC 2813 section 4.1.2: {@code :server SERVER name hopcount token info}, a server behind the peer */
	private void server(IrcMessage msg) {
		RemoteServer from = origin(msg);
		if( from == null ) {
			session.closeLink("Unknown origin "+msg.getPrefix());
			return;
		}
		if( msg.getParamCount() < 4 ) {
			session.closeLink("SERVER needs a name, a hop count, a token and an info");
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
		if( !IrcSyntax.isServerName(name) || hops < 1 || token < 0 ) {
			session.closeLink("Bad SERVER message");
			return;
		}
		if( inTokens.containsKey(token) ) {
			session.closeLink("Token "+token+" is in use on this link");
			return;
		}
		RemoteServer added = node.addServer(name, hops, token, msg.getParam(3), session, from);
		if( added == null ) {
			// RFC 2813 section 4.1.2: the connection it came on is closed, or the tree would have a loop
			session.closeLink("Server "+name+" is already known");
			return;
		}
		inTokens.put(token, added);
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				other.getLink().introduce(added);
			}
		}
	}

	/** RFC 2813 section 4.1.6: {@code SQUIT server comment}, a server behind the peer, or the peer or this server */
	/** An operator of another server asked for this one to dial (or for a server beyond) */
	private void connect(IrcMessage msg) {
		RemoteUser from = userOrigin(msg);
		if( from == null || !from.hasMode('o') || msg.getParamCount() < 1 ) {
			return;
		}
		String remote = msg.getParamCount() > 2 ? msg.getParam(2) : "";
		if( !remote.isEmpty() && !Masks.matches(remote, node.getName(), node.getCaseMapping()) ) {
			RemoteServer next = node.findServerByMask(remote);
			if( next != null && next.getLink() != session ) {
				next.getLink().send(msg);
			} else {
				from.send(IrcMessage.numeric(node.getPrefix(), us.bringardner.parley.irc.protocol.Numeric.ERR_NOSUCHSERVER, from.getNickname(), remote, "No such server"));
			}
			return;
		}
		String target = msg.getParam(0);
		// RFC 2812 section 3.4.7: a remote CONNECT is told to the users that want WALLOPS
		node.wallopsFromHere("Remote CONNECT "+target+" "+(msg.getParamCount() > 1 ? msg.getParam(1) : "")+" from "+from.getNickname());
		OperatorCommands.dial(session, target, text ->
				from.send(IrcMessage.of(node.getPrefix(), "NOTICE", Arrays.asList(from.getNickname(), text))));
	}

	private void squit(IrcMessage msg) {
		if( msg.getPrefix() != null && node.findUser(msg.getPrefix().getName()) != null ) {
			operatorSquit(msg);
			return;
		}
		RemoteServer from = origin(msg);
		if( from == null ) {
			session.closeLink("Unknown origin "+msg.getPrefix());
			return;
		}
		if( msg.getParamCount() < 1 ) {
			return;
		}
		String comment = msg.getParamCount() > 1 ? msg.getParam(1) : "No reason";
		String name = msg.getParam(0);
		if( node.getCaseMapping().equals(name, node.getName()) ) {
			session.closeLink("SQUIT "+name+": "+comment);
			return;
		}
		RemoteServer target = node.findServer(name);
		if( target == null || target.getLink() != session ) {
			// unknown here, or not on this link: nothing to take away
			return;
		}
		if( target == peer ) {
			session.closeLink("SQUIT "+name+": "+comment);
			return;
		}
		List<RemoteServer> gone = node.removeServer(target);
		node.removeUsersOf(gone);
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				for (RemoteServer s : gone) {
					other.getLink().send(from.getName(), "SQUIT", s.getName(), comment);
				}
			}
		}
	}

	// ------------------------------------------------------------------ users of the other servers (decision D80)

	/**
	 * @return the user a message comes from, or null if there is none. A nickname that is not known
	 *         is dropped; a user of another link or of this server comes with a KILL for it to every
	 *         server (RFC 2813 section 3.3).
	 */
	private RemoteUser userOrigin(IrcMessage msg) {
		Prefix p = msg.getPrefix();
		if( p == null ) {
			return null;
		}
		IrcUser u = node.findUser(p.getName());
		if( u == null ) {
			return null;
		}
		if( u instanceof RemoteUser && ((RemoteUser)u).getServer().getLink() == session ) {
			return (RemoteUser)u;
		}
		kill(u, "Wrong link for "+u.getNickname());
		return null;
	}

	/** KILL a user everywhere: the servers are told, and a user of this server is disconnected */
	/** :operator SQUIT server :comment, RFC 2812 section 3.1.8, on its way to the server that is to break its link */
	private void operatorSquit(IrcMessage msg) {
		RemoteUser from = userOrigin(msg);
		if( from == null || !from.hasMode('o') || msg.getParamCount() < 1 ) {
			return;
		}
		String name = msg.getParam(0);
		String comment = msg.getParamCount() > 1 ? msg.getParam(1) : "No reason";
		if( node.getCaseMapping().equals(name, node.getName()) ) {
			// the server told to disconnect its peer says why, in a WALLOPS
			node.wallopsFromHere(comment+" (SQUIT "+name+" from "+from.getNickname()+")");
			session.closeLink("SQUIT "+name+" by "+from.getNickname()+": "+comment);
			return;
		}
		RemoteServer target = node.findServer(name);
		if( target != null && target.getLink() != session ) {
			target.getLink().send(msg);
		}
	}

	private void kill(IrcUser u, String comment) {
		node.reserveNick(u.getNickname());
		node.sendToLinks(IrcMessage.of(Prefix.server(node.getName()), "KILL", Arrays.asList(u.getNickname(), comment)), null);
		if( u instanceof RemoteUser ) {
			node.dropRemoteUser((RemoteUser)u, "Killed ("+comment+")");
		} else {
			u.send(IrcMessage.of(Prefix.server(node.getName()), "KILL", Arrays.asList(u.getNickname(), comment)));
			u.getSession().closeLink("Killed ("+comment+")");
		}
	}

	/**
	 * Two users with one nickname (RFC 2813 section 6.2.1): both are killed, as there are no
	 * timestamps to tell which is older (decision D75).
	 *
	 * @param nick the nickname both want
	 * @param incoming the user of another server who changed to it, or null if a user came with it
	 *            (it is not added then)
	 */
	private void collision(String nick, RemoteUser incoming) {
		IrcUser existing = node.findUser(nick);
		String comment = "Nickname collision ("+(existing instanceof RemoteUser ? ((RemoteUser)existing).getServer().getName() : node.getName())
				+" <- "+(incoming == null ? peer.getName() : incoming.getServer().getName())+")";
		if( existing != null ) {
			// every server drops it, the one the other user came from included
			kill(existing, comment);
		}
		if( incoming != null ) {
			node.dropRemoteUser(incoming, "Killed ("+comment+")");
			node.sendToLinks(IrcMessage.of(Prefix.server(node.getName()), "KILL", Arrays.asList(incoming.getNickname(), comment)), null);
		}
	}

	/**
	 * RFC 2813 section 4.1.3: the server form {@code NICK nick hopcount user host servertoken umode realname}
	 * introduces a user; {@code :old NICK new} changes a nickname.
	 */
	private void nick(IrcMessage msg) {
		if( msg.getParamCount() < 7 ) {
			changeNick(msg);
			return;
		}
		String nick = msg.getParam(0);
		int hops;
		int token;
		try {
			hops = Integer.parseInt(msg.getParam(1));
			token = Integer.parseInt(msg.getParam(4));
		} catch (NumberFormatException e) {
			hops = -1;
			token = -1;
		}
		RemoteServer on = inTokens.get(token);
		if( !IrcSyntax.isNickname(nick, Math.max(node.getNickLength(), IrcSyntax.RFC_NICKNAME_LENGTH)) || nick.equalsIgnoreCase("anonymous")
				|| hops < 1 || on == null || !IrcSyntax.isUser(msg.getParam(2)) ) {
			session.closeLink("Bad NICK message");
			return;
		}
		RemoteUser u = new RemoteUser(on, hops, nick, msg.getParam(2), msg.getParam(3), msg.getParam(6));
		String modes = msg.getParam(5);
		for (char c : modes.toCharArray()) {
			if( c != '+' && c != '-' ) {
				u.setMode(c);
			}
		}
		if( node.findUser(nick) != null ) {
			collision(nick, null);
			return;
		}
		node.releaseReserved(nick);
		node.addRemoteUser(u);
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				other.send(nickMessage(u, hops+1, other.getLink().tokenFor(on), node.getName()));
			}
		}
	}

	// :old NICK new, from the user's server
	// :server SERVICE name token distribution type hopcount :info (RFC 2813 section 4.1.4)
	private void service(IrcMessage msg) {
		if( msg.getParamCount() < 6 ) {
			session.closeLink("Bad SERVICE message");
			return;
		}
		String nick = msg.getParam(0);
		int hops;
		int token;
		try {
			token = Integer.parseInt(msg.getParam(1));
			hops = Integer.parseInt(msg.getParam(4));
		} catch (NumberFormatException e) {
			hops = -1;
			token = -1;
		}
		RemoteServer on = inTokens.get(token);
		if( !IrcSyntax.isNickname(nick, Math.max(node.getNickLength(), IrcSyntax.RFC_NICKNAME_LENGTH)) || nick.equalsIgnoreCase("anonymous")
				|| hops < 1 || on == null ) {
			session.closeLink("Bad SERVICE message");
			return;
		}
		RemoteUser u = new RemoteUser(on, hops, nick, nick, on.getName(), msg.getParam(5));
		u.becomeService(msg.getParam(2), msg.getParam(3), msg.getParam(5));
		if( node.findUser(nick) != null ) {
			collision(nick, null);
			return;
		}
		node.releaseReserved(nick);
		node.addRemoteUser(u);
		for (ClientSession other : node.getLinks()) {
			if( other != session && other.getLink().distributionAllows(u, other.getLink().peer.getName()) ) {
				other.send(serviceMessage(u, hops+1, other.getLink().tokenFor(on)));
			}
		}
	}

	// :nick SQUERY service :text, from a user of another server
	private void squery(IrcMessage msg) {
		RemoteUser from = userOrigin(msg);
		if( from == null || msg.getParamCount() < 2 ) {
			return;
		}
		IrcUser to = node.findUser(msg.getParam(0));
		if( to == null || !to.isService() ) {
			from.send(IrcMessage.numeric(node.getPrefix(), us.bringardner.parley.irc.protocol.Numeric.ERR_NOSUCHSERVICE, from.getNickname(), msg.getParam(0), "No such service"));
			return;
		}
		if( to instanceof RemoteUser ) {
			to.send(msg);
		} else {
			to.send(IrcMessage.of(from.getPrefix(), "SQUERY", Arrays.asList(to.getNickname(), msg.getParam(1))));
		}
	}

	private void changeNick(IrcMessage msg) {
		RemoteUser u = userOrigin(msg);
		if( u == null || msg.getParamCount() < 1 ) {
			return;
		}
		String to = msg.getParam(0);
		if( !IrcSyntax.isNickname(to, Math.max(node.getNickLength(), IrcSyntax.RFC_NICKNAME_LENGTH)) || to.equalsIgnoreCase("anonymous") ) {
			session.closeLink("Bad NICK message");
			return;
		}
		IrcUser taken = node.findUser(to);
		if( taken != null && taken != u && !node.getCaseMapping().equals(to, u.getNickname()) ) {
			collision(to, u);
			return;
		}
		String old = u.getNickname();
		node.remember(old, u.getUser(), u.getHost(), u.getRealName(), to);
		IrcMessage told = IrcMessage.of(u.getPrefix(), "NICK", Collections.singletonList(to));
		node.renameRemoteUser(u, to);
		ChannelCommands.nickChangedRemote(u, told);
		node.sendToLinks(IrcMessage.of(Prefix.server(old), "NICK", Collections.singletonList(to)), session);
	}

	// :nick QUIT :reason
	private void quit(IrcMessage msg) {
		RemoteUser u = userOrigin(msg);
		if( u == null ) {
			return;
		}
		node.remember(u.getNickname(), u.getUser(), u.getHost(), u.getRealName());
		node.dropRemoteUser(u, msg.getParamCount() > 0 ? msg.getParam(0) : "");
		node.sendToLinks(msg, session);
	}

	// :origin KILL nick :comment
	private void kill(IrcMessage msg) {
		if( origin(msg) == null && userOrigin(msg) == null || msg.getParamCount() < 1 ) {
			return;
		}
		IrcUser u = node.findUserOrPast(msg.getParam(0));
		if( u == null ) {
			return;
		}
		node.sendToLinks(msg, session);
		node.reserveNick(u.getNickname());
		if( u instanceof RemoteUser ) {
			node.dropRemoteUser((RemoteUser)u, "Killed ("+(msg.getParamCount() > 1 ? msg.getParam(1) : "")+")");
		} else {
			u.send(msg);
			u.getSession().closeLink("Killed ("+(msg.getParamCount() > 1 ? msg.getParam(1) : "")+")");
		}
	}

	// :user PRIVMSG|NOTICE target :text, to a user: delivered here or passed toward the user (channels come with the next part)
	private void message(IrcMessage msg, String cmd) {
		if( msg.getPrefix() != null && node.findUser(msg.getPrefix().getName()) == null && msg.getParamCount() >= 2
				&& !IrcSyntax.looksLikeChannel(msg.getParam(0)) ) {
			// from a server, to a user (the answer to an operator's remote command)
			RemoteServer fromServer = origin(msg);
			IrcUser to = node.findUser(msg.getParam(0));
			if( fromServer != null && to != null ) {
				to.send(IrcMessage.of(Prefix.server(fromServer.getName()), cmd, Arrays.asList(to.getNickname(), msg.getParam(1))));
			}
			return;
		}
		RemoteUser from = userOrigin(msg);
		if( from == null || msg.getParamCount() < 2 ) {
			return;
		}
		String target = msg.getParam(0);
		if( IrcSyntax.looksLikeChannel(target) ) {
			// the server of the sender checked who may speak; the members here are told, and the servers beyond
			IrcChannel ch = node.findChannel(target);
			if( ch != null ) {
				ch.sendFrom(from, cmd, Arrays.asList(ch.getName(), msg.getParam(1)), from);
				for (ClientSession link : ch.linksWithMembers(session)) {
					link.send(msg);
				}
			}
			return;
		}
		IrcUser to = node.findUser(target);
		if( to == null ) {
			if( cmd.equals("PRIVMSG") ) {
				from.send(IrcMessage.numeric(node.getPrefix(), us.bringardner.parley.irc.protocol.Numeric.ERR_NOSUCHNICK, from.getNickname(), target, "No such nick/channel"));
			}
			return;
		}
		if( to instanceof RemoteUser ) {
			to.send(msg);
		} else {
			to.send(IrcMessage.of(from.getPrefix(), cmd, Arrays.asList(to.getNickname(), msg.getParam(1))));
		}
	}

	// :nick MODE nick +i-w, the user modes of a user of another server
	private void mode(IrcMessage msg) {
		if( msg.getParamCount() >= 2 && IrcSyntax.looksLikeChannel(msg.getParam(0)) ) {
			channelMode(msg);
			return;
		}
		RemoteUser u = userOrigin(msg);
		if( u == null || msg.getParamCount() < 2 || !node.getCaseMapping().equals(msg.getParam(0), u.getNickname()) ) {
			return;
		}
		boolean adding = true;
		for (char c : msg.getParam(1).toCharArray()) {
			if( c == '+' || c == '-' ) {
				adding = c == '+';
			} else if( adding ) {
				u.setMode(c);
			} else {
				u.clearMode(c);
			}
		}
		node.sendToLinks(msg, session);
	}

	// ------------------------------------------------------------------ channels of the other servers (RFC 2813 section 4.2)

	// the user, or the server, a channel message comes from: the user as the member to tell the channel from, else null
	private RemoteUser channelUser(IrcMessage msg) {
		RemoteUser u = userOrigin(msg);
		return u;
	}

	private void leave(IrcChannel ch, IrcUser u) {
		boolean last = ch.remove(u);
		u.left(ch);
		if( last ) {
			node.channelEmptied(ch);
		}
	}

	// :nick JOIN channel[^Gmodes]
	private void join(IrcMessage msg) {
		RemoteUser u = channelUser(msg);
		if( u == null || msg.getParamCount() < 1 ) {
			return;
		}
		String name = msg.getParam(0);
		String modes = "";
		int bell = name.indexOf('\u0007');
		if( bell >= 0 ) {
			modes = name.substring(bell+1);
			name = name.substring(0, bell);
		}
		if( !IrcSyntax.isChannelName(name) || name.charAt(0) == '&' ) {
			return;
		}
		node.clearChannelDelay(name);
		while( true ) {
			IrcChannel ch = node.channelToJoin(name);
			synchronized (ch) {
				if( ch.isGone() ) {
					continue;
				}
				if( ch.isMember(u) ) {
					return;
				}
				ch.addRemote(u, modes.indexOf('o') >= 0 && !ch.isModeless() || modes.indexOf('O') >= 0 && ch.isSafe(), modes.indexOf('v') >= 0,
						modes.indexOf('O') >= 0 && ch.isSafe());
				u.joined(ch);
				ch.announce(u, null, "JOIN", Collections.singletonList(ch.getName()));
			}
			break;
		}
		node.sendToLinks(msg, session);
	}

	// :server NJOIN channel :[@@|@][+]nick,...
	private void njoin(IrcMessage msg) {
		if( origin(msg) == null || msg.getParamCount() < 2 || !IrcSyntax.isChannelName(msg.getParam(0)) || msg.getParam(0).charAt(0) == '&' ) {
			return;
		}
		String name = msg.getParam(0);
		for (String item : msg.getParam(1).split(",")) {
			boolean creator = item.startsWith("@@");
			String rest = creator ? item.substring(2) : item;
			boolean op = creator || rest.startsWith("@");
			if( rest.startsWith("@") ) {
				rest = rest.substring(1);
			}
			boolean voice = rest.startsWith("+");
			if( voice ) {
				rest = rest.substring(1);
			}
			IrcUser u = node.findUser(rest);
			if( !(u instanceof RemoteUser) ) {
				// a nickname that isn't known (it is gone) or is one of ours: nothing to join
				continue;
			}
			node.clearChannelDelay(name);
			while( true ) {
				IrcChannel ch = node.channelToJoin(name);
				synchronized (ch) {
					if( ch.isGone() ) {
						continue;
					}
					if( !ch.isMember(u) ) {
						ch.addRemote(u, op && !ch.isModeless(), voice, creator && ch.isSafe());
						u.joined(ch);
						ch.announce(u, null, "JOIN", Collections.singletonList(ch.getName()));
					}
				}
				break;
			}
		}
		node.sendToLinks(msg, session);
	}

	// :nick PART channel [:reason]
	private void part(IrcMessage msg) {
		RemoteUser u = channelUser(msg);
		IrcChannel ch = u == null || msg.getParamCount() < 1 ? null : node.findChannel(msg.getParam(0));
		if( ch == null ) {
			return;
		}
		synchronized (ch) {
			if( !ch.isMember(u) ) {
				return;
			}
			ch.announce(u, null, "PART", msg.getParams());
			leave(ch, u);
		}
		node.sendToLinks(msg, session);
	}

	// :nick KICK channel nick :comment
	private void kick(IrcMessage msg) {
		RemoteUser u = channelUser(msg);
		IrcChannel ch = u == null || msg.getParamCount() < 2 ? null : node.findChannel(msg.getParam(0));
		if( ch == null ) {
			return;
		}
		synchronized (ch) {
			IrcUser target = node.findUserOrPast(msg.getParam(1));
			if( !ch.isMember(u) || target == null || !ch.isMember(target) ) {
				return;
			}
			ch.announce(u, target, "KICK", msg.getParams());
			leave(ch, target);
		}
		node.sendToLinks(msg, session);
	}

	// :nick TOPIC channel :text
	private void topic(IrcMessage msg) {
		RemoteUser u = channelUser(msg);
		IrcChannel ch = u == null || msg.getParamCount() < 2 ? null : node.findChannel(msg.getParam(0));
		if( ch == null ) {
			return;
		}
		synchronized (ch) {
			ch.setTopic(msg.getParam(1), u.getNickname());
			ch.sendFrom(u, "TOPIC", Arrays.asList(ch.getName(), msg.getParam(1)), null);
		}
		node.sendToLinks(msg, session);
	}

	// :nick INVITE target channel
	private void invite(IrcMessage msg) {
		RemoteUser from = channelUser(msg);
		if( from == null || msg.getParamCount() < 2 ) {
			return;
		}
		IrcUser to = node.findUser(msg.getParam(0));
		if( to == null ) {
			return;
		}
		if( to instanceof RemoteUser ) {
			to.send(msg);
			return;
		}
		IrcChannel ch = node.findChannel(msg.getParam(1));
		if( ch != null ) {
			synchronized (ch) {
				ch.invite(to);
			}
		}
		to.send(IrcMessage.of(from.getPrefix(), "INVITE", Arrays.asList(to.getNickname(), msg.getParam(1))));
	}

	// :nick|server MODE channel modes [params]: what the other server did, applied as it is (it checked who may)
	private void channelMode(IrcMessage msg) {
		RemoteUser u = userOrigin(msg);
		RemoteServer s = u == null ? origin(msg) : null;
		IrcChannel ch = node.findChannel(msg.getParam(0));
		if( ch == null || (u == null && s == null) ) {
			return;
		}
		synchronized (ch) {
			int next = 2;
			boolean adding = true;
			for (char c : msg.getParam(1).toCharArray()) {
				if( c == '+' || c == '-' ) {
					adding = c == '+';
					continue;
				}
				String arg = null;
				if( "ovbeIk".indexOf(c) >= 0 || (c == 'l' && adding) ) {
					arg = next < msg.getParamCount() ? msg.getParam(next++) : null;
				}
				switch (c) {
					case 'o':
					case 'v': {
						IrcUser target = arg == null ? null : node.findUserOrPast(arg);
						IrcChannel.Member m = target == null ? null : ch.member(target);
						if( m != null ) {
							if( c == 'o' ) {
								m.op = adding;
							} else {
								m.voice = adding;
							}
						}
						break;
					}
					case 'b':
					case 'e':
					case 'I':
						if( arg != null ) {
							if( adding ) {
								ch.addMask(c, arg);
							} else {
								ch.removeMask(c, arg);
							}
						}
						break;
					case 'k':
						ch.setKey(adding ? arg : null);
						break;
					case 'l': {
						int limit = 0;
						try {
							limit = adding && arg != null ? Integer.parseInt(arg) : 0;
						} catch (NumberFormatException e) {
							// no limit
						}
						ch.setLimit(limit);
						break;
					}
					default:
						if( IrcChannel.FLAG_MODES.indexOf(c) >= 0 ) {
							ch.setFlag(c, adding);
						}
				}
			}
			if( u != null ) {
				ch.sendFrom(u, "MODE", msg.getParams(), null);
			} else {
				ch.send(IrcMessage.of(Prefix.server(s.getName()), "MODE", msg.getParams()), null);
			}
		}
		node.sendToLinks(msg, session);
	}

	// :origin WALLOPS :text, for the users of this server who have mode w
	private void wallops(IrcMessage msg) {
		RemoteUser from = userOrigin(msg);
		if( msg.getParamCount() < 1 ) {
			return;
		}
		RemoteServer fromServer = from == null ? origin(msg) : null;
		if( from == null && fromServer == null ) {
			return;
		}
		IrcMessage out = IrcMessage.of(from != null ? from.getPrefix() : Prefix.server(fromServer.getName()), "WALLOPS", Collections.singletonList(msg.getParam(0)));
		for (IrcUser u : node.getUsers()) {
			if( u.hasMode('w') && !(u instanceof RemoteUser) ) {
				u.send(out);
			}
		}
		node.sendToLinks(msg, session);
	}

	/**
	 * This server is breaking the link: RFC 2813 section 4.1.6, the peer is told with a SQUIT that
	 * names it (before the ERROR).
	 */
	void closing(String reason) {
		if( peer != null ) {
			send(node.getName(), "SQUIT", peer.getName(), reason);
		}
	}

	/**
	 * The link has gone: take the peer and the servers behind it off the table and tell the other
	 * links of each (RFC 2813 section 4.1.6: they MUST be told). Once.
	 */
	synchronized void cut(String reason) {
		if( cut || peer == null ) {
			return;
		}
		cut = true;
		List<RemoteServer> gone = node.removeServer(peer);
		node.removeUsersOf(gone);
		List<ClientSession> others = new ArrayList<ClientSession>(node.getLinks());
		others.remove(session);
		for (ClientSession other : others) {
			for (RemoteServer s : gone) {
				other.getLink().send(node.getName(), "SQUIT", s.getName(), reason);
			}
		}
	}
}
