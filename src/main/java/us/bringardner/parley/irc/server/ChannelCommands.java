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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Prefix;
import us.bringardner.parley.irc.protocol.Masks;
import us.bringardner.parley.irc.protocol.Numeric;

/**
 * The commands of stage 1 step (b), channels and messages, for one {@link ClientSession}: JOIN,
 * PART, MODE for channels, TOPIC, NAMES, LIST, INVITE, KICK (RFC 2812 section 3.2), PRIVMSG and
 * NOTICE (section 3.3), and what a user's NICK and QUIT tell the people on their channels.
 * <p>
 * Called on the session's own connection thread. A channel's state is read and changed holding
 * its lock (see {@link IrcChannel}).
 * <p>
 * Private and secret channels (RFC 2811 section 4.2.6, decision D44): to someone not on it, a
 * secret channel acts as if it doesn't exist (TOPIC, NAMES, LIST, MODE, PART), and a private one
 * is listed by LIST as "Prv" with no topic and left out of NAMES with no parameter.
 *
 * @author Tony Bringardner
 */
class ChannelCommands {

	/** The most mode changes with a parameter in one MODE (RFC 2812 section 3.2.3) */
	static final int MAX_MODE_PARAMS = 3;
	/** Room left in a 353 line for the names, so it stays under 512 bytes */
	private static final int NAMES_ROOM = 400;

	private final ClientSession session;
	private final IrcNode node;

	ChannelCommands(ClientSession session, IrcNode node) {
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

	/** @return the channel, unless it doesn't exist or is secret and the user isn't on it */
	private IrcChannel visible(String name) {
		IrcChannel ch = node.findChannel(name);
		if( ch == null || (ch.isSecret() && !ch.isMember(me())) ) {
			return null;
		}
		return ch;
	}

	// Called with the channel's lock held
	private void removeMember(IrcChannel ch, IrcUser u) {
		boolean last = ch.remove(u);
		u.left(ch);
		if( last ) {
			node.channelEmptied(ch);
		}
	}

	// ------------------------------------------------------------------ JOIN

	/** RFC 2812 section 3.2.1 */
	void join(IrcMessage msg) {
		if( !session.needParams(msg, 1) ) {
			return;
		}
		if( msg.getParam(0).equals("0") ) {
			for (IrcChannel ch : me().getChannels()) {
				part(ch, null);
			}
			return;
		}
		List<String> names = split(msg.getParam(0));
		List<String> keys = msg.getParamCount() > 1 ? Arrays.asList(msg.getParam(1).split(",", -1)) : Collections.<String>emptyList();
		for (int i = 0; i < names.size(); i++) {
			join(names.get(i), i < keys.size() ? keys.get(i) : null);
		}
	}

	private void join(String name, String key) {
		IrcUser u = me();
		char type = name.charAt(0);
		// !!shortname makes a safe channel with a new ID; !IDshortname joins one (RFC 2811 section 3.2)
		boolean make = name.startsWith("!!");
		String valid = make ? "!AAAAA"+name.substring(2) : name;
		if( (type != '#' && type != '&' && type != '+' && type != '!') || !IrcSyntax.isChannelName(valid) ) {
			numeric(Numeric.ERR_NOSUCHCHANNEL, name, "No such channel");
			return;
		}
		if( !make && node.isChannelDelayed(name) && node.findChannel(name) == null ) {
			// it lost an operator to a split: only a user of another server brings it back (RFC 2811 section 5.1)
			numeric(Numeric.ERR_UNAVAILRESOURCE, name, "Nick/channel is temporarily unavailable");
			return;
		}
		if( make && node.isSafeNameDelayed(name.substring(2)) ) {
			// a safe channel of that name lost members to a split (RFC 2811 sections 3.2, 5.2.2 and 5.2.3)
			numeric(Numeric.ERR_UNAVAILRESOURCE, name, "Nick/channel is temporarily unavailable");
			return;
		}
		IrcChannel made = null;
		if( make ) {
			made = node.createSafeChannel(name.substring(2));
			if( made == null ) {
				numeric(Numeric.ERR_UNAVAILRESOURCE, name, "Channel name is already in use");
				return;
			}
		}
		while( true ) {
			IrcChannel ch = made != null ? made : type == '!' ? node.findChannel(name) : node.channelToJoin(name);
			if( ch == null ) {
				// a safe channel is only made by !!shortname, and this one isn't there
				numeric(Numeric.ERR_NOSUCHCHANNEL, name, "No such channel");
				return;
			}
			synchronized (ch) {
				if( ch.isGone() ) {
					if( made != null ) {
						numeric(Numeric.ERR_NOSUCHCHANNEL, name, "No such channel");
						return;
					}
					// its last member left as we found it; make it again
					continue;
				}
				if( ch.isMember(u) ) {
					return;
				}
				if( u.getChannelCount() >= node.getMaxChannels() ) {
					numeric(Numeric.ERR_TOOMANYCHANNELS, name, "You have joined too many channels");
					leaveIfEmpty(ch);
					return;
				}
				if( ch.getMemberCount() > 0 ) {
					boolean invited = ch.isInvited(u);
					if( ch.isBanned(u) ) {
						numeric(Numeric.ERR_BANNEDFROMCHAN, ch.getName(), "Cannot join channel (+b)");
						return;
					}
					if( ch.hasFlag('i') && !invited && !ch.isInviteMasked(u) ) {
						numeric(Numeric.ERR_INVITEONLYCHAN, ch.getName(), "Cannot join channel (+i)");
						return;
					}
					if( ch.getKey() != null && !ch.getKey().equals(key) ) {
						numeric(Numeric.ERR_BADCHANNELKEY, ch.getName(), "Cannot join channel (+k)");
						return;
					}
					if( ch.getLimit() > 0 && ch.getMemberCount() >= ch.getLimit() ) {
						numeric(Numeric.ERR_CHANNELISFULL, ch.getName(), "Cannot join channel (+l)");
						return;
					}
				}
				boolean first = ch.getMemberCount() == 0;
				ch.add(u);
				if( made != null && first ) {
					ch.setCreator(u);
				}
				u.joined(ch);
				ch.announce(u, null, "JOIN", Collections.singletonList(ch.getName()));
				if( ch.getTopic() != null ) {
					numeric(Numeric.RPL_TOPIC, ch.getName(), ch.getTopic());
				}
				sendNames(ch);
				numeric(Numeric.RPL_ENDOFNAMES, ch.getName(), "End of NAMES list");
				return;
			}
		}
	}

	// A channel made for a JOIN that then failed has no members; it mustn't stay
	private void leaveIfEmpty(IrcChannel ch) {
		if( ch.getMemberCount() == 0 ) {
			node.channelEmptied(ch);
		}
	}

	// ------------------------------------------------------------------ PART

	/** RFC 2812 section 3.2.2 */
	void part(IrcMessage msg) {
		if( !session.needParams(msg, 1) ) {
			return;
		}
		String reason = msg.getParamCount() > 1 ? msg.getParam(1) : null;
		for (String name : split(msg.getParam(0))) {
			IrcChannel ch = visible(name);
			if( ch == null ) {
				numeric(Numeric.ERR_NOSUCHCHANNEL, name, "No such channel");
				continue;
			}
			part(ch, reason);
		}
	}

	private void part(IrcChannel ch, String reason) {
		IrcUser u = me();
		synchronized (ch) {
			if( !ch.isMember(u) ) {
				numeric(Numeric.ERR_NOTONCHANNEL, ch.getName(), "You're not on that channel");
				return;
			}
			List<String> params = reason == null ? Collections.singletonList(ch.getName()) : Arrays.asList(ch.getName(), reason);
			ch.announce(u, null, "PART", params);
			removeMember(ch, u);
		}
	}

	// ------------------------------------------------------------------ MODE

	/** RFC 2812 section 3.2.3, RFC 2811 section 4 */
	void mode(IrcMessage msg) {
		String name = msg.getParam(0);
		IrcChannel ch = visible(name);
		if( ch == null ) {
			numeric(Numeric.ERR_NOSUCHCHANNEL, name, "No such channel");
			return;
		}
		IrcUser u = me();
		synchronized (ch) {
			if( msg.getParamCount() == 1 ) {
				List<String> params = new ArrayList<String>();
				params.add(ch.getName());
				params.addAll(ch.modes(ch.isMember(u)));
				numeric(Numeric.RPL_CHANNELMODEIS, params.toArray(new String[0]));
				return;
			}
			if( ch.isModeless() ) {
				numeric(Numeric.ERR_NOCHANMODES, ch.getName(), "Channel doesn't support modes");
				return;
			}
			changeModes(ch, u, msg);
		}
	}

	// Called with the channel's lock held
	private void changeModes(IrcChannel ch, IrcUser u, IrcMessage msg) {
		boolean op = ch.isOperator(u);
		boolean refused = false;
		java.util.Set<Character> listed = new java.util.HashSet<Character>();
		int withParams = 0;
		StringBuilder changes = new StringBuilder();
		List<String> changeParams = new ArrayList<String>();
		char written = 0;
		int next = 1;
		while( next < msg.getParamCount() ) {
			String modes = msg.getParam(next++);
			char sign = '+';
			for (char c : modes.toCharArray()) {
				if( c == '+' || c == '-' ) {
					sign = c;
					continue;
				}
				boolean adding = sign == '+';
				String arg = null;
				boolean takesArg = c == 'o' || c == 'v' || (c == 'O' && ch.isSafe()) || IrcChannel.LIST_MODES.indexOf(c) >= 0 || c == 'k' || (c == 'l' && adding);
				if( takesArg && next < msg.getParamCount() ) {
					arg = msg.getParam(next++);
				}
				if( IrcChannel.LIST_MODES.indexOf(c) >= 0 && arg == null ) {
					if( listed.add(c) ) {
						listMasks(ch, c);
					}
					continue;
				}
				if( c == 'O' && ch.isSafe() ) {
					// RFC 2811 section 4.1.1: no user sets or clears it; MODE !chan O asks who it is (RFC 2812 3.2.3)
					if( arg == null ) {
						IrcUser creator = ch.getCreator();
						if( creator != null ) {
							numeric(Numeric.RPL_UNIQOPIS, ch.getName(), creator.getNickname());
						}
					} else {
						numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "Channel creator status can't be changed by users");
					}
					continue;
				}
				boolean anonymousHere = ch.isSafe() || ch.getName().charAt(0) == '&';
				if( c == 'q' || (c == 'a' && !anonymousHere) ) {
					// q is for servers only (RFC 2811 4.2.5); a is only for & and ! channels (4.2.1)
					numeric(Numeric.ERR_UNKNOWNMODE, String.valueOf(c), "is unknown mode char to me for "+ch.getName());
					continue;
				}
				if( c == 'r' ) {
					// RFC 2811 section 4.2.7: only on a safe channel, and only its creator sets or clears it
					IrcChannel.Member me = ch.member(u);
					if( !ch.isSafe() ) {
						numeric(Numeric.ERR_UNKNOWNMODE, "r", "is unknown mode char to me for "+ch.getName());
						continue;
					}
					if( me == null || !me.creator ) {
						numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "Only the channel creator can set the reop mode");
						continue;
					}
				} else if( c == 'a' && ch.isSafe() ) {
					// RFC 2811 section 4.2.1: only the channel creator sets it, and it is never cleared
					IrcChannel.Member me = ch.member(u);
					if( me == null || !me.creator ) {
						numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "Only the channel creator can set the anonymous mode");
						continue;
					}
					if( !adding ) {
						numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "The anonymous mode of a safe channel can't be cleared");
						continue;
					}
				} else if( "abeiIklmnopstv".indexOf(c) >= 0 && !op ) {
					refused = true;
					continue;
				}
				if( "abeiIklmnoprstv".indexOf(c) < 0 ) {
					numeric(Numeric.ERR_UNKNOWNMODE, String.valueOf(c), "is unknown mode char to me for "+ch.getName());
					continue;
				}
				if( takesArg ) {
					if( arg == null && (c == 'o' || c == 'v' || (adding && (c == 'k' || c == 'l'))) ) {
						// RFC 1459 section 4.2.3.1 and RFC 2812 section 3.2.3: a mode that needs its parameter, without it (decision D99)
						numeric(Numeric.ERR_NEEDMOREPARAMS, "MODE", "Not enough parameters");
						continue;
					}
					if( arg == null && c != 'k' ) {
						// -l and the lists: nothing to do
						continue;
					}
					if( withParams >= MAX_MODE_PARAMS ) {
						continue;
					}
					withParams++;
				}
				String shown = applyMode(ch, c, adding, arg);
				if( shown == null ) {
					continue;
				}
				if( written != sign ) {
					changes.append(sign);
					written = sign;
				}
				changes.append(c);
				if( !shown.isEmpty() ) {
					changeParams.add(shown);
				}
			}
		}
		if( refused ) {
			numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "You're not channel operator");
		}
		if( changes.length() > 0 ) {
			List<String> params = new ArrayList<String>();
			params.add(ch.getName());
			params.add(changes.toString());
			params.addAll(changeParams);
			ch.sendFrom(u, "MODE", params, null);
		}
	}

	/** The list of a channel's bans, exceptions or invitations, as the reply to MODE with no mask (RFC 2812 section 3.2.3) */
	private void listMasks(IrcChannel ch, char mode) {
		Numeric item;
		Numeric end;
		String what;
		switch (mode) {
			case 'e':
				item = Numeric.RPL_EXCEPTLIST;
				end = Numeric.RPL_ENDOFEXCEPTLIST;
				what = "End of channel exception list";
				break;
			case 'I':
				item = Numeric.RPL_INVITELIST;
				end = Numeric.RPL_ENDOFINVITELIST;
				what = "End of channel invite list";
				break;
			default:
				item = Numeric.RPL_BANLIST;
				end = Numeric.RPL_ENDOFBANLIST;
				what = "End of channel ban list";
				break;
		}
		for (String mask : ch.getList(mode)) {
			numeric(item, ch.getName(), mask);
		}
		numeric(end, ch.getName(), what);
	}

	/**
	 * Apply one mode change, the channel's lock held.
	 * @return null if nothing changed, else the parameter to show with it ("" for none)
	 */
	private String applyMode(IrcChannel ch, char c, boolean adding, String arg) {
		switch (c) {
			case 'o':
			case 'v': {
				IrcUser target = node.findUser(arg);
				if( target == null ) {
					numeric(Numeric.ERR_NOSUCHNICK, arg, "No such nick/channel");
					return null;
				}
				IrcChannel.Member m = ch.member(target);
				if( m == null ) {
					numeric(Numeric.ERR_USERNOTINCHANNEL, target.getNickname(), ch.getName(), "They aren't on that channel");
					return null;
				}
				boolean was = c == 'o' ? m.op : m.voice;
				if( was == adding ) {
					return null;
				}
				if( c == 'o' ) {
					m.op = adding;
				} else {
					m.voice = adding;
				}
				return target.getNickname();
			}
			case 'b':
			case 'e':
			case 'I': {
				String mask = IrcChannel.normalizeMask(arg);
				if( adding ) {
					if( ch.hasMask(c, mask) ) {
						return null;
					}
					if( ch.isListFull(c) ) {
						numeric(Numeric.ERR_BANLISTFULL, ch.getName(), String.valueOf(c), "Channel list is full");
						return null;
					}
					return ch.addMask(c, mask) ? mask : null;
				}
				return ch.removeMask(c, mask);
			}
			case 'k':
				if( adding ) {
					if( arg == null || !IrcSyntax.isKey(arg) ) {
						return null;
					}
					if( ch.getKey() != null ) {
						numeric(Numeric.ERR_KEYSET, ch.getName(), "Channel key already set");
						return null;
					}
					ch.setKey(arg);
					return arg;
				} else {
					String old = ch.getKey();
					if( old == null ) {
						return null;
					}
					ch.setKey(null);
					return old;
				}
			case 'l':
				if( adding ) {
					int limit;
					try {
						limit = Integer.parseInt(arg);
					} catch (NumberFormatException e) {
						return null;
					}
					if( limit <= 0 || limit == ch.getLimit() ) {
						return null;
					}
					ch.setLimit(limit);
					return Integer.toString(limit);
				}
				if( ch.getLimit() == 0 ) {
					return null;
				}
				ch.setLimit(0);
				return "";
			default:
				return ch.setFlag(c, adding) ? "" : null;
		}
	}

	// ------------------------------------------------------------------ TOPIC

	/** RFC 2812 section 3.2.4 */
	void topic(IrcMessage msg) {
		if( !session.needParams(msg, 1) ) {
			return;
		}
		String name = msg.getParam(0);
		IrcChannel ch = visible(name);
		if( ch == null ) {
			numeric(Numeric.ERR_NOSUCHCHANNEL, name, "No such channel");
			return;
		}
		IrcUser u = me();
		synchronized (ch) {
			if( msg.getParamCount() == 1 ) {
				if( ch.getTopic() == null ) {
					numeric(Numeric.RPL_NOTOPIC, ch.getName(), "No topic is set");
				} else {
					numeric(Numeric.RPL_TOPIC, ch.getName(), ch.getTopic());
				}
				return;
			}
			if( !ch.isMember(u) ) {
				numeric(Numeric.ERR_NOTONCHANNEL, ch.getName(), "You're not on that channel");
				return;
			}
			if( ch.hasFlag('t') && !ch.isModeless() && !ch.isOperator(u) ) {
				// (a '+' channel has t set and no operators: any member sets the topic, decision D64)
				numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "You're not channel operator");
				return;
			}
			String topic = msg.getParam(1);
			ch.setTopic(topic, u.getNickname());
			ch.sendFrom(u, "TOPIC", Arrays.asList(ch.getName(), topic), null);
		}
	}

	// ------------------------------------------------------------------ NAMES

	/** RFC 2812 section 3.2.5 */
	void names(IrcMessage msg) {
		if( msg.getParamCount() > 1 && !session.isThisServer(msg.getParam(1)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(1), "No such server");
			return;
		}
		IrcUser u = me();
		if( msg.getParamCount() == 0 || msg.getParam(0).isEmpty() ) {
			Set<IrcUser> shown = new LinkedHashSet<IrcUser>();
			for (IrcChannel ch : node.getChannels()) {
				synchronized (ch) {
					boolean member = ch.isMember(u);
					if( ch.isGone() || ((ch.isSecret() || ch.isPrivate()) && !member) ) {
						continue;
					}
					sendNames(ch);
					for (IrcUser m : ch.getMembers()) {
						// (a member the channel hides is on a channel: not one of the "*" list's users with none)
						if( (member || !m.isInvisible()) || ch.hides(u, m) ) {
							shown.add(m);
						}
					}
				}
			}
			List<String> rest = new ArrayList<String>();
			for (IrcUser other : node.getUsers()) {
				if( !shown.contains(other) && (other == u || !other.isInvisible()) ) {
					rest.add(other.getNickname());
				}
			}
			sendNameLines("*", "*", rest);
			numeric(Numeric.RPL_ENDOFNAMES, "*", "End of NAMES list");
			return;
		}
		for (String name : split(msg.getParam(0))) {
			IrcChannel ch = visible(name);
			if( ch != null ) {
				synchronized (ch) {
					sendNames(ch);
				}
			}
			numeric(Numeric.RPL_ENDOFNAMES, ch == null ? name : ch.getName(), "End of NAMES list");
		}
	}

	// 353 lines for a channel, the channel's lock held; RFC 2812: "@" secret, "*" private, "=" public
	private void sendNames(IrcChannel ch) {
		String type = ch.isSecret() ? "@" : ch.isPrivate() ? "*" : "=";
		sendNameLines(type, ch.getName(), ch.names(ch.isMember(me()), me()));
	}

	private void sendNameLines(String type, String channel, List<String> names) {
		StringBuilder line = new StringBuilder();
		for (String n : names) {
			if( line.length() > 0 && line.length()+1+n.getBytes(StandardCharsets.UTF_8).length > NAMES_ROOM ) {
				numeric(Numeric.RPL_NAMREPLY, type, channel, line.toString());
				line.setLength(0);
			}
			if( line.length() > 0 ) {
				line.append(' ');
			}
			line.append(n);
		}
		if( line.length() > 0 ) {
			numeric(Numeric.RPL_NAMREPLY, type, channel, line.toString());
		}
	}

	// ------------------------------------------------------------------ LIST

	/** RFC 2812 section 3.2.6 */
	void list(IrcMessage msg) {
		if( msg.getParamCount() > 1 && !session.isThisServer(msg.getParam(1)) ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(1), "No such server");
			return;
		}
		List<IrcChannel> channels;
		if( msg.getParamCount() == 0 || msg.getParam(0).isEmpty() ) {
			channels = node.getChannels();
		} else {
			channels = new ArrayList<IrcChannel>();
			for (String name : split(msg.getParam(0))) {
				IrcChannel ch = node.findChannel(name);
				if( ch != null ) {
					channels.add(ch);
				}
			}
		}
		IrcUser u = me();
		numeric(Numeric.RPL_LISTSTART, "Channel", "Users  Name");
		for (IrcChannel ch : channels) {
			synchronized (ch) {
				boolean member = ch.isMember(u);
				if( ch.isGone() || (ch.isSecret() && !member) ) {
					continue;
				}
				String count = Integer.toString(ch.getMemberCount());
				if( ch.isPrivate() && !member ) {
					numeric(Numeric.RPL_LIST, "Prv", count, "");
				} else {
					numeric(Numeric.RPL_LIST, ch.getName(), count, ch.getTopic() == null ? "" : ch.getTopic());
				}
			}
		}
		numeric(Numeric.RPL_LISTEND, "End of LIST");
	}

	// ------------------------------------------------------------------ INVITE

	/** RFC 2812 section 3.2.7 */
	void invite(IrcMessage msg) {
		if( !session.needParams(msg, 2) ) {
			return;
		}
		String nick = msg.getParam(0);
		String name = msg.getParam(1);
		IrcUser target = node.findUser(nick);
		if( target == null ) {
			numeric(Numeric.ERR_NOSUCHNICK, nick, "No such nick/channel");
			return;
		}
		IrcUser u = me();
		IrcChannel ch = node.findChannel(name);
		if( ch != null ) {
			synchronized (ch) {
				if( !ch.isMember(u) ) {
					numeric(Numeric.ERR_NOTONCHANNEL, ch.getName(), "You're not on that channel");
					return;
				}
				if( ch.isMember(target) ) {
					numeric(Numeric.ERR_USERONCHANNEL, target.getNickname(), ch.getName(), "is already on channel");
					return;
				}
				if( ch.hasFlag('i') && !ch.isOperator(u) ) {
					numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "You're not channel operator");
					return;
				}
				ch.invite(target);
				name = ch.getName();
			}
		}
		// RFC 2812 gives RPL_INVITING as "<channel> <nick>"
		numeric(Numeric.RPL_INVITING, name, target.getNickname());
		target.send(IrcMessage.of(u.getPrefix(), "INVITE", Arrays.asList(target.getNickname(), name)));
	}

	// ------------------------------------------------------------------ KICK

	/** RFC 2812 section 3.2.8: one channel and many users, or as many channels as users */
	void kick(IrcMessage msg) {
		if( !session.needParams(msg, 2) ) {
			return;
		}
		List<String> names = split(msg.getParam(0));
		List<String> nicks = split(msg.getParam(1));
		if( names.isEmpty() || nicks.isEmpty() || (names.size() != 1 && names.size() != nicks.size()) ) {
			numeric(Numeric.ERR_NEEDMOREPARAMS, "KICK", "Not enough parameters");
			return;
		}
		IrcUser u = me();
		String comment = msg.getParamCount() > 2 ? msg.getParam(2) : u.getNickname();
		for (int i = 0; i < nicks.size(); i++) {
			String name = names.get(names.size() == 1 ? 0 : i);
			String nick = nicks.get(i);
			IrcChannel ch = visible(name);
			if( ch == null ) {
				numeric(Numeric.ERR_NOSUCHCHANNEL, name, "No such channel");
				continue;
			}
			synchronized (ch) {
				if( !ch.isMember(u) ) {
					numeric(Numeric.ERR_NOTONCHANNEL, ch.getName(), "You're not on that channel");
					continue;
				}
				if( !ch.isOperator(u) ) {
					numeric(Numeric.ERR_CHANOPRIVSNEEDED, ch.getName(), "You're not channel operator");
					continue;
				}
				IrcUser target = node.findUser(nick);
				if( target == null || !ch.isMember(target) ) {
					numeric(Numeric.ERR_USERNOTINCHANNEL, nick, ch.getName(), "They aren't on that channel");
					continue;
				}
				ch.announce(u, target, "KICK", Arrays.asList(ch.getName(), target.getNickname(), comment));
				removeMember(ch, target);
			}
		}
	}

	// ------------------------------------------------------------------ PRIVMSG and NOTICE

	/**
	 * RFC 2812 sections 3.3.1 and 3.3.2: to channels and nicknames, comma separated. NOTICE gets
	 * no error replies. Operators may also send to server masks ({@code $mask}) and host masks
	 * ({@code #mask}), see {@link #maskMessage}; decision D51.
	 */
	void message(IrcMessage msg, boolean notice) {
		String cmd = notice ? "NOTICE" : "PRIVMSG";
		if( msg.getParamCount() < 1 || msg.getParam(0).isEmpty() ) {
			if( !notice ) {
				numeric(Numeric.ERR_NORECIPIENT, "No recipient given ("+cmd+")");
			}
			return;
		}
		if( msg.getParamCount() < 2 || msg.getParam(1).isEmpty() ) {
			if( !notice ) {
				numeric(Numeric.ERR_NOTEXTTOSEND, "No text to send");
			}
			return;
		}
		IrcUser u = me();
		u.touch();
		String text = msg.getParam(1);
		for (String target : new LinkedHashSet<String>(split(msg.getParam(0)))) {
			if( isMaskTarget(target, u) ) {
				maskMessage(u, target, cmd, text, notice);
			} else if( IrcSyntax.looksLikeChannel(target) ) {
				IrcChannel ch = node.findChannel(target);
				if( ch == null ) {
					if( !notice ) {
						numeric(Numeric.ERR_NOSUCHNICK, target, "No such nick/channel");
					}
					continue;
				}
				synchronized (ch) {
					IrcChannel.Member m = ch.member(u);
					boolean speaks = m != null && (m.op || m.voice);
					boolean allowed = !(ch.hasFlag('n') && m == null)
							&& !(ch.hasFlag('m') && !speaks)
							&& !(!speaks && ch.isBanned(u));
					if( !allowed ) {
						if( !notice ) {
							numeric(Numeric.ERR_CANNOTSENDTOCHAN, ch.getName(), "Cannot send to channel");
						}
						continue;
					}
					ch.sendFrom(u, cmd, Arrays.asList(ch.getName(), text), u);
				}
			} else {
				IrcUser to = node.findUser(target);
				if( to == null ) {
					if( !notice ) {
						numeric(Numeric.ERR_NOSUCHNICK, target, "No such nick/channel");
					}
					continue;
				}
				to.send(IrcMessage.of(u.getPrefix(), cmd, Arrays.asList(to.getNickname(), text)));
				if( !notice && to.isAway() ) {
					// RFC 2812 section 4.1: the sender is told the user is away
					numeric(Numeric.RPL_AWAY, to.getNickname(), to.getAwayMessage());
				}
			}
		}
	}

	/**
	 * A {@code $} target is always a server mask. A {@code #} target is a host mask only when the
	 * sender is an operator, it has a '.', and no channel has that name: a channel always wins.
	 */
	private boolean isMaskTarget(String target, IrcUser u) {
		if( target.startsWith("$") ) {
			return true;
		}
		return target.startsWith("#") && u.isOperator() && target.indexOf('.') > 0 && node.findChannel(target) == null;
	}

	/**
	 * RFC 2812 section 3.3.1: to every user of the servers whose name matches ({@code $mask}) or
	 * whose host matches ({@code #mask}), for operators only. The mask must end in a top level
	 * domain with no wildcard: 413 without a '.', 414 with a wildcard after the last one.
	 */
	private void maskMessage(IrcUser u, String target, String cmd, String text, boolean notice) {
		if( !u.isOperator() ) {
			if( !notice ) {
				numeric(Numeric.ERR_NOPRIVILEGES, "Permission Denied- You're not an IRC operator");
			}
			return;
		}
		String mask = target.substring(1);
		int dot = mask.lastIndexOf('.');
		if( dot < 0 ) {
			if( !notice ) {
				numeric(Numeric.ERR_NOTOPLEVEL, target, "No toplevel domain specified");
			}
			return;
		}
		if( Masks.hasWildcards(mask.substring(dot+1)) ) {
			if( !notice ) {
				numeric(Numeric.ERR_WILDTOPLEVEL, target, "Wildcard in toplevel domain");
			}
			return;
		}
		boolean serverMask = target.startsWith("$");
		if( serverMask && !Masks.matches(mask, node.getName(), node.getCaseMapping()) ) {
			return;
		}
		IrcMessage out = IrcMessage.of(u.getPrefix(), cmd, Arrays.asList(target, text));
		for (IrcUser to : node.getUsers()) {
			if( to != u && !(to instanceof RemoteUser) && (serverMask || Masks.matches(mask, to.getHost(), node.getCaseMapping())) ) {
				to.send(out);
			}
		}
	}

	// ------------------------------------------------------------------ NICK and QUIT

	/** @return everyone on a channel with the user, once each, not the user */
	private static Set<IrcUser> neighbours(IrcUser u) {
		Set<IrcUser> ret = new LinkedHashSet<IrcUser>();
		for (IrcChannel ch : u.getChannels()) {
			if( ch.isAnonymous() || ch.isQuiet() ) {
				// a nickname change would show who is behind the mask (RFC 2811 sections 4.2.1 and 4.2.5)
				continue;
			}
			ret.addAll(ch.getMembers());
		}
		ret.remove(u);
		return ret;
	}

	/** Tell everyone on the user's channels (and the user) of a new nickname */
	static void nickChanged(IrcUser u, IrcMessage nickMessage) {
		u.send(nickMessage);
		for (IrcUser other : neighbours(u)) {
			if( !(other instanceof RemoteUser) ) {
				other.send(nickMessage);
			}
		}
		// the other servers: the old nickname is the prefix (RFC 2813 section 4.1.3)
		u.getSession().getNode().sendToLinks(nickMessage.withPrefix(Prefix.server(nickMessage.getPrefix().getName())), null);
	}

	/** A user of another server has a new nickname: the users of this server who share a channel with it are told */
	static void nickChangedRemote(RemoteUser u, IrcMessage nickMessage) {
		for (IrcUser other : neighbours(u)) {
			if( !(other instanceof RemoteUser) ) {
				other.send(nickMessage);
			}
		}
	}

	/** Take the user off every channel, telling the others on them once each with QUIT */
	static void quit(IrcUser u, String reason) {
		Set<IrcUser> others = new LinkedHashSet<IrcUser>();
		for (IrcChannel ch : u.getChannels()) {
			synchronized (ch) {
				if( !ch.isMember(u) ) {
					continue;
				}
				if( ch.isAnonymous() ) {
					// RFC 2811 section 4.2.1: a PART from "anonymous", never a QUIT
					ch.sendFrom(u, "PART", Collections.singletonList(ch.getName()), u);
				} else if( !ch.isQuiet() ) {
					for (IrcUser m : ch.getMembers()) {
						if( m != u ) {
							others.add(m);
						}
					}
				}
				boolean last = ch.remove(u);
				u.left(ch);
				if( last ) {
					ch.getNode().channelEmptied(ch);
				}
			}
		}
		IrcMessage q = IrcMessage.of(u.getPrefix(), "QUIT", Collections.singletonList(reason));
		for (IrcUser other : others) {
			if( !(other instanceof RemoteUser) ) {
				other.send(q);
			}
		}
		// the other servers drop the user too, once (this runs again when the connection closes)
		if( u instanceof RemoteUser ) {
			// its own server told them
			return;
		}
		IrcNode node = u.getSession().getNode();
		if( node.findUser(u.getNickname()) == u ) {
			node.sendToLinks(q.withPrefix(Prefix.server(u.getNickname())), null);
		}
	}
}
