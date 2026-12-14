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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Masks;

/**
 * A channel of stage 1 (RFC 2811 section 2): '#' (network-wide) or '&amp;' (this server's),
 * with the modes abeiIklmnopqstv (RFC 2811 section 4).
 * <p>
 * Every method that reads or changes the channel's state holds the channel's lock, and messages to
 * the members are queued ({@link ClientSession#send(IrcMessage)}) while it is held, so every
 * member sees the channel's changes in the same order. Sending never blocks.
 * <p>
 * A channel is made by the first JOIN and goes when its last member leaves ({@link IrcNode}).
 *
 * @author Tony Bringardner
 */
public class IrcChannel {

	/** The modes that are flags, with no parameter */
	public static final String FLAG_MODES = "aimnpqrst";
	/** The most masks each of a channel's lists (bans, exceptions, invitations) holds */
	public static final int MAX_BANS = 100;
	/** The modes that hold a list of masks (RFC 2811 sections 4.3.1 to 4.3.3): ban, exception, invitation */
	public static final String LIST_MODES = "beI";

	/** What a member may do on the channel */
	static final class Member {
		boolean op;
		boolean voice;
		/** the channel creator of a safe channel (mode O, RFC 2811 section 4.1.1) */
		boolean creator;

		/** @return "@", "+" or "" (RFC 2812 section 3.2.5) */
		String prefix() {
			return op ? "@" : voice ? "+" : "";
		}
	}

	/** The origin of what a member sends to an anonymous channel (RFC 2811 section 4.2.1) */
	static final us.bringardner.parley.irc.protocol.Prefix ANONYMOUS =
			us.bringardner.parley.irc.protocol.Prefix.user("anonymous", "anonymous", "anonymous.");

	private final IrcNode node;
	private final String name;
	private final long created = System.currentTimeMillis();
	private final LinkedHashMap<IrcUser, Member> members = new LinkedHashMap<IrcUser, Member>();
	private final Set<Character> flags = new TreeSet<Character>();
	private final List<String> bans = new ArrayList<String>();
	private final List<String> exceptions = new ArrayList<String>();
	private final List<String> invitations = new ArrayList<String>();
	private final Set<IrcUser> invited = new HashSet<IrcUser>();
	private String key;
	private int limit;
	private String topic;
	private String topicBy;
	private long topicTime;
	// Set once the last member has left; a JOIN racing with that makes a new channel
	private boolean gone;

	IrcChannel(IrcNode node, String name) {
		this.node = node;
		this.name = name;
		if( isModeless() ) {
			// RFC 2811 section 2.3: all modes unset except t, which is set
			flags.add('t');
		}
	}

	/** @return true for a safe channel ('!', RFC 2811 section 3.2) */
	public boolean isSafe() {
		return name.charAt(0) == '!';
	}

	/** @return a safe channel's short name, the part of its name after the ID, else its name */
	public String getShortName() {
		return isSafe() ? name.substring(1+IrcSyntax.CHANNEL_ID_LENGTH) : name;
	}

	/** @return the channel creator while the creator is on the channel (a safe channel), else null */
	public synchronized IrcUser getCreator() {
		for (Map.Entry<IrcUser, Member> e : members.entrySet()) {
			if( e.getValue().creator ) {
				return e.getKey();
			}
		}
		return null;
	}

	/** Make a member the channel creator (mode O): the one who made the safe channel */
	synchronized void setCreator(IrcUser u) {
		Member m = members.get(u);
		if( m != null ) {
			m.creator = true;
			m.op = true;
		}
	}

	/**
	 * @return true for a '+' channel: it supports no channel modes (all unset except {@code t}) and has no
	 *         channel operators (RFC 2811 sections 2.3 and 2.4.1)
	 */
	public boolean isModeless() {
		return name.charAt(0) == '+';
	}

	public String getName() {
		return name;
	}

	public IrcNode getNode() {
		return node;
	}

	/** @return when the channel was made (System.currentTimeMillis() time) */
	public long getCreated() {
		return created;
	}

	synchronized boolean isGone() {
		return gone;
	}

	void markGone() {
		gone = true;
	}

	// ------------------------------------------------------------------ members

	public synchronized boolean isMember(IrcUser u) {
		return members.containsKey(u);
	}

	public synchronized boolean isOperator(IrcUser u) {
		Member m = members.get(u);
		return m != null && m.op;
	}

	public synchronized boolean isVoiced(IrcUser u) {
		Member m = members.get(u);
		return m != null && m.voice;
	}

	public synchronized int getMemberCount() {
		return members.size();
	}

	/** @return the members (a copy) */
	public synchronized List<IrcUser> getMembers() {
		return new ArrayList<IrcUser>(members.keySet());
	}

	synchronized Member member(IrcUser u) {
		return members.get(u);
	}

	/** @return the members as NAMES shows them ("@nick", "+nick", "nick"); invisible users only if asked for */
	synchronized List<String> names(boolean includeInvisible, IrcUser viewer) {
		List<String> ret = new ArrayList<String>();
		for (Map.Entry<IrcUser, Member> e : members.entrySet()) {
			if( hides(viewer, e.getKey()) ) {
				continue;
			}
			if( includeInvisible || !e.getKey().isInvisible() ) {
				ret.add(e.getValue().prefix()+e.getKey().getNickname());
			}
		}
		return ret;
	}

	/** Add a member (the first one becomes the channel's operator, RFC 2811 section 3.1, but not on a '+' channel) */
	synchronized void add(IrcUser u) {
		Member m = new Member();
		m.op = members.isEmpty() && !isModeless();
		members.put(u, m);
		invited.remove(u);
	}

	/** @return true if this was the last member */
	synchronized boolean remove(IrcUser u) {
		members.remove(u);
		invited.remove(u);
		return members.isEmpty();
	}

	/** @return true for an anonymous channel (mode a, RFC 2811 section 4.2.1) */
	public synchronized boolean isAnonymous() {
		return flags.contains('a');
	}

	/** @return true for a quiet channel (mode q, RFC 2811 section 4.2.5): the channel seems to hold only the user */
	public synchronized boolean isQuiet() {
		return flags.contains('q');
	}

	/**
	 * @return true if NAMES, WHO and WHOIS must not show this member to the viewer: on an
	 *         anonymous or a quiet channel nobody sees anybody but themselves
	 */
	public synchronized boolean hides(IrcUser viewer, IrcUser member) {
		return member != viewer && (isAnonymous() || isQuiet());
	}

	/**
	 * Queue a message from a member for the members but one (null: all). On an anonymous channel
	 * the origin is "anonymous!anonymous@anonymous." for everyone but the member (RFC 2811
	 * section 4.2.1).
	 */
	synchronized void sendFrom(IrcUser from, String command, List<String> params, IrcUser except) {
		IrcMessage real = IrcMessage.of(from.getPrefix(), command, params);
		IrcMessage masked = isAnonymous() ? IrcMessage.of(ANONYMOUS, command, params) : real;
		for (IrcUser u : members.keySet()) {
			if( u != except && !(u instanceof RemoteUser) ) {
				u.send(u == from ? real : masked);
			}
		}
		forward(from, command, params);
	}

	private long noOpSince;
	private long reopJitter;

	/** @return true if some member is an operator */
	synchronized boolean hasOperator() {
		for (Member m : members.values()) {
			if( m.op ) {
				return true;
			}
		}
		return false;
	}

	synchronized long getNoOpSince() {
		return noOpSince;
	}

	synchronized long getReopJitter() {
		return reopJitter;
	}

	/** When the channel was seen with no operator (0: it has one) and the random wait added to the reop delay */
	synchronized void setNoOpSince(long when, long jitter) {
		this.noOpSince = when;
		this.reopJitter = jitter;
	}

	/** @return true for a channel of this server alone: '&' channels are never told to other servers (RFC 2811 section 2.1) */
	public boolean isLocalOnly() {
		return getName().charAt(0) == '&';
	}

	/** @return the links toward the servers of this channel's remote members, but the one given */
	synchronized java.util.Set<ClientSession> linksWithMembers(ClientSession except) {
		java.util.Set<ClientSession> ret = new java.util.LinkedHashSet<ClientSession>();
		for (IrcUser u : members.keySet()) {
			if( u instanceof RemoteUser ) {
				ClientSession link = ((RemoteUser)u).getServer().getLink();
				if( link != except ) {
					ret.add(link);
				}
			}
		}
		return ret;
	}

	/**
	 * Tell the other servers what a user of this server did on the channel (RFC 2813 sections 4.2 and
	 * 4.3): the user is named by the nickname alone. Messages go to the servers that have members, the rest
	 * to every server. A JOIN that makes the channel carries the creator's modes (section 4.2.1).
	 */
	private void forward(IrcUser from, String command, List<String> params) {
		if( from instanceof RemoteUser || isLocalOnly() || from.getSession() == null ) {
			return;
		}
		List<String> out = params;
		if( command.equals("JOIN") && members.size() == 1 && !isModeless() ) {
			out = Collections.singletonList(getName()+"\u0007"+(isSafe() ? "O" : "o"));
		}
		IrcMessage msg = IrcMessage.of(us.bringardner.parley.irc.protocol.Prefix.server(from.getNickname()), command, out);
		if( command.equals("PRIVMSG") || command.equals("NOTICE") ) {
			for (ClientSession link : linksWithMembers(null)) {
				link.send(msg);
			}
		} else {
			node.sendToLinks(msg, null);
		}
	}

	/** Add a member of another server with the modes its server told (NJOIN, RFC 2813 section 4.2.2) */
	synchronized void addRemote(IrcUser u, boolean op, boolean voice, boolean creator) {
		Member m = new Member();
		m.op = op || creator;
		m.voice = voice;
		m.creator = creator;
		members.put(u, m);
		if( creator ) {
			setCreator(u);
		}
	}

	/**
	 * Tell the members what a member did to the channel list (JOIN, PART, KICK): on a quiet
	 * channel only the member, and whom it affects, are told (RFC 2811 section 4.2.5).
	 */
	synchronized void announce(IrcUser from, IrcUser also, String command, List<String> params) {
		if( !isQuiet() ) {
			sendFrom(from, command, params, null);
			return;
		}
		IrcMessage real = IrcMessage.of(from.getPrefix(), command, params);
		from.send(real);
		if( also != null && also != from ) {
			also.send(real);
		}
		forward(from, command, params);
	}

	/** Queue a message for every member but one (null: all) */
	synchronized void send(IrcMessage msg, IrcUser except) {
		for (IrcUser u : members.keySet()) {
			if( u != except && !(u instanceof RemoteUser) ) {
				u.send(msg);
			}
		}
	}

	// ------------------------------------------------------------------ modes

	public synchronized boolean hasFlag(char flag) {
		return flags.contains(flag);
	}

	/** @return true if the flag changed */
	synchronized boolean setFlag(char flag, boolean on) {
		return on ? flags.add(flag) : flags.remove(flag);
	}

	public synchronized boolean isSecret() {
		return flags.contains('s');
	}

	public synchronized boolean isPrivate() {
		return flags.contains('p');
	}

	public synchronized String getKey() {
		return key;
	}

	synchronized void setKey(String key) {
		this.key = key;
	}

	/** @return the most members, 0 for no limit */
	public synchronized int getLimit() {
		return limit;
	}

	synchronized void setLimit(int limit) {
		this.limit = limit;
	}

	/**
	 * @param showKey whether to show the key's value (to a member) or not
	 * @return the mode string and its parameters, e.g. ["+klnt", "secret", "10"]
	 */
	synchronized List<String> modes(boolean showKey) {
		StringBuilder m = new StringBuilder("+");
		for (char c : flags) {
			m.append(c);
		}
		List<String> params = new ArrayList<String>();
		if( key != null ) {
			m.append('k');
			params.add(showKey ? key : "*");
		}
		if( limit > 0 ) {
			m.append('l');
			params.add(Integer.toString(limit));
		}
		List<String> ret = new ArrayList<String>();
		ret.add(m.toString());
		ret.addAll(params);
		return ret;
	}

	// ------------------------------------------------------------------ bans and invitations

	private List<String> list(char mode) {
		switch (mode) {
			case 'b':
				return bans;
			case 'e':
				return exceptions;
			case 'I':
				return invitations;
			default:
				throw new IllegalArgumentException("not a list mode: "+mode);
		}
	}

	/** @return the masks of the list b (bans), e (exceptions) or I (invitations), a copy */
	public synchronized List<String> getList(char mode) {
		return new ArrayList<String>(list(mode));
	}

	/** @return the ban masks (a copy) */
	public synchronized List<String> getBans() {
		return getList('b');
	}

	/** @return the exception masks: a user who matches one is not held back by a ban (a copy) */
	public synchronized List<String> getExceptions() {
		return getList('e');
	}

	/** @return the invitation masks: a user who matches one may join an invite-only channel (a copy) */
	public synchronized List<String> getInvitations() {
		return getList('I');
	}

	/** @return true if the mask was added; false if it was there or the list is full */
	synchronized boolean addMask(char mode, String mask) {
		List<String> l = list(mode);
		for (String b : l) {
			if( node.getCaseMapping().equals(b, mask) ) {
				return false;
			}
		}
		if( l.size() >= MAX_BANS ) {
			return false;
		}
		l.add(mask);
		return true;
	}

	/** @return true if the list b, e or I holds the mask (as it is set, ignoring case as the node does) */
	synchronized boolean hasMask(char mode, String mask) {
		for (String b : list(mode)) {
			if( node.getCaseMapping().equals(b, mask) ) {
				return true;
			}
		}
		return false;
	}

	/** @return true if the list b, e or I can take no more masks */
	synchronized boolean isListFull(char mode) {
		return list(mode).size() >= MAX_BANS;
	}

	/** @return the mask removed (as it was set), or null */
	synchronized String removeMask(char mode, String mask) {
		List<String> l = list(mode);
		for (int i = 0; i < l.size(); i++) {
			if( node.getCaseMapping().equals(l.get(i), mask) ) {
				return l.remove(i);
			}
		}
		return null;
	}

	/** @return true if the user matches a mask of the list b, e or I */
	public synchronized boolean matches(char mode, IrcUser u) {
		String who = u.getPrefix().toString();
		for (String b : list(mode)) {
			if( Masks.matches(b, who, node.getCaseMapping()) ) {
				return true;
			}
		}
		return false;
	}

	/** @return true if the user matches a ban and no exception (RFC 2811 section 4.3.1) */
	public synchronized boolean isBanned(IrcUser u) {
		return matches('b', u) && !matches('e', u);
	}

	/** @return true if the user may join an invite-only channel on an invitation mask (RFC 2811 section 4.3.2) */
	public synchronized boolean isInviteMasked(IrcUser u) {
		return matches('I', u);
	}

	synchronized void invite(IrcUser u) {
		invited.add(u);
	}

	public synchronized boolean isInvited(IrcUser u) {
		return invited.contains(u);
	}

	// ------------------------------------------------------------------ topic

	/** @return the topic, or null */
	public synchronized String getTopic() {
		return topic;
	}

	/** @return who set the topic (a nickname), or null */
	public synchronized String getTopicBy() {
		return topicBy;
	}

	/** @return when the topic was set (System.currentTimeMillis() time), 0 if never */
	public synchronized long getTopicTime() {
		return topicTime;
	}

	/** @param topic the new topic; empty clears it */
	synchronized void setTopic(String topic, String by) {
		this.topic = topic == null || topic.isEmpty() ? null : topic;
		this.topicBy = by;
		this.topicTime = System.currentTimeMillis();
	}

	/**
	 * A ban mask in full form: {@code nick} becomes {@code nick!*@*}, {@code user@host}
	 * {@code *!user@host}, {@code nick!user} {@code nick!user@*}.
	 */
	static String normalizeMask(String mask) {
		int bang = mask.indexOf('!');
		int at = mask.indexOf('@');
		if( bang < 0 && at < 0 ) {
			return mask+"!*@*";
		}
		if( bang < 0 ) {
			return "*!"+mask;
		}
		if( at < 0 ) {
			return mask+"@*";
		}
		return mask;
	}

	@Override
	public String toString() {
		return name;
	}
}
