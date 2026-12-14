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
	 * @return null, or why the link is refused (the connection is closed with it)
	 */
	String register(String name, int hopCount, int token, String info, String password) {
		RemoteServer added = node.addServer(name, 1, token, info, session, null);
		if( added == null ) {
			// RFC 2813 section 4.1.2: a server that is known already would make a loop; close this connection
			return "Server "+name+" is already known";
		}
		peer = added;
		inTokens.put(token, added);
		// A password for the peer is not configured yet (outgoing links, decision D76): the one it
		// logged in with goes back, which only shows the peer that this server has seen it
		send(null, "PASS", password, VERSION, FLAGS);
		send(null, "SERVER", node.getName(), "1", "1", node.getDescription());
		for (RemoteServer s : node.getServers()) {
			if( s != added ) {
				introduce(s);
			}
		}
		// then the users (RFC 2813 section 5.3.2)
		for (IrcUser u : node.getUsers()) {
			session.send(nickMessage(u, u.getHopCount()+1, u instanceof RemoteUser ? tokenFor(((RemoteUser)u).getServer()) : 1));
		}
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				other.getLink().introduce(added);
			}
		}
		return null;
	}

	/** RFC 2813 section 4.1.3: {@code NICK nickname hopcount username host servertoken umode realname} */
	static IrcMessage nickMessage(IrcUser u, int hopCount, int token) {
		return IrcMessage.of(null, "NICK", Arrays.asList(u.getNickname(), Integer.toString(hopCount), u.getUser(), u.getHost(),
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
	private void squit(IrcMessage msg) {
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
	private void kill(IrcUser u, String comment) {
		node.sendToLinks(IrcMessage.of(Prefix.server(node.getName()), "KILL", Arrays.asList(u.getNickname(), comment)), null);
		if( u instanceof RemoteUser ) {
			node.removeUser(u);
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
			node.removeUser(incoming);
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
		node.addRemoteUser(u);
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				other.send(nickMessage(u, hops+1, other.getLink().tokenFor(on)));
			}
		}
	}

	// :old NICK new, from the user's server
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
		node.remember(old, u.getUser(), u.getHost(), u.getRealName());
		node.renameRemoteUser(u, to);
		node.sendToLinks(IrcMessage.of(Prefix.server(old), "NICK", Collections.singletonList(to)), session);
	}

	// :nick QUIT :reason
	private void quit(IrcMessage msg) {
		RemoteUser u = userOrigin(msg);
		if( u == null ) {
			return;
		}
		node.remember(u.getNickname(), u.getUser(), u.getHost(), u.getRealName());
		node.removeUser(u);
		node.sendToLinks(msg, session);
	}

	// :origin KILL nick :comment
	private void kill(IrcMessage msg) {
		if( origin(msg) == null && userOrigin(msg) == null || msg.getParamCount() < 1 ) {
			return;
		}
		IrcUser u = node.findUser(msg.getParam(0));
		if( u == null ) {
			return;
		}
		node.sendToLinks(msg, session);
		if( u instanceof RemoteUser ) {
			node.removeUser(u);
		} else {
			u.send(msg);
			u.getSession().closeLink("Killed ("+(msg.getParamCount() > 1 ? msg.getParam(1) : "")+")");
		}
	}

	// :user PRIVMSG|NOTICE target :text, to a user: delivered here or passed toward the user (channels come with the next part)
	private void message(IrcMessage msg, String cmd) {
		RemoteUser from = userOrigin(msg);
		if( from == null || msg.getParamCount() < 2 ) {
			return;
		}
		String target = msg.getParam(0);
		if( IrcSyntax.looksLikeChannel(target) ) {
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
