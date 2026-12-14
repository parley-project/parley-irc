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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
	// The tokens the peer gave the servers it introduced (unique on the link, RFC 2813 section 4.1.2)
	private final Set<Integer> inTokens = new HashSet<Integer>();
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
		inTokens.add(token);
		// A password for the peer is not configured yet (outgoing links, decision D76): the one it
		// logged in with goes back, which only shows the peer that this server has seen it
		send(null, "PASS", password, VERSION, FLAGS);
		send(null, "SERVER", node.getName(), "1", "1", node.getDescription());
		for (RemoteServer s : node.getServers()) {
			if( s != added ) {
				introduce(s);
			}
		}
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				other.getLink().introduce(added);
			}
		}
		return null;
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
		if( !inTokens.add(token) ) {
			session.closeLink("Token "+token+" is in use on this link");
			return;
		}
		RemoteServer added = node.addServer(name, hops, token, msg.getParam(3), session, from);
		if( added == null ) {
			// RFC 2813 section 4.1.2: the connection it came on is closed, or the tree would have a loop
			session.closeLink("Server "+name+" is already known");
			return;
		}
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
		for (ClientSession other : node.getLinks()) {
			if( other != session ) {
				for (RemoteServer s : gone) {
					other.getLink().send(from.getName(), "SQUIT", s.getName(), comment);
				}
			}
		}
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
		List<ClientSession> others = new ArrayList<ClientSession>(node.getLinks());
		others.remove(session);
		for (ClientSession other : others) {
			for (RemoteServer s : gone) {
				other.getLink().send(node.getName(), "SQUIT", s.getName(), reason);
			}
		}
	}
}
