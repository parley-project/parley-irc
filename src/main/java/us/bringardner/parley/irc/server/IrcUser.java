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
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.Prefix;

/**
 * A registered client of this server (RFC 2812 section 1.2.1): its nickname, user name, host,
 * real name and user modes. Owned by its {@link ClientSession}; other sessions may read it.
 *
 * @author Tony Bringardner
 */
public class IrcUser {

	private final ClientSession session;
	private final String user;
	private final String host;
	private final String realName;
	private final long signOn = System.currentTimeMillis();
	private volatile String nickname;
	// The AWAY text; null when the user isn't away (user mode a is set with it)
	private volatile String awayMessage;
	// When the user last sent a PRIVMSG or NOTICE (System.currentTimeMillis() time), for WHOIS idle
	private volatile long lastActive = signOn;
	// Sorted, so "+iw" always reads the same way
	private final Set<Character> modes = Collections.synchronizedSet(new TreeSet<Character>());
	// The channels the user is on, in the order joined
	private final Set<IrcChannel> channels = Collections.synchronizedSet(new LinkedHashSet<IrcChannel>());

	// Set for a service (RFC 2812 section 3.1.6); null for a user
	private volatile ServiceInfo service;

	/** What a service gave with SERVICE: its distribution mask, its type and its description */
	public static final class ServiceInfo {
		private final String distribution;
		private final String type;
		private final String info;

		ServiceInfo(String distribution, String type, String info) {
			this.distribution = distribution;
			this.type = type;
			this.info = info;
		}

		public String getDistribution() {
			return distribution;
		}

		public String getType() {
			return type;
		}

		public String getInfo() {
			return info;
		}
	}

	IrcUser(ClientSession session, String nickname, String user, String host, String realName) {
		this.session = session;
		this.nickname = nickname;
		this.user = user;
		this.host = host;
		this.realName = realName;
	}

	/** @return the user's connection, or null for a user of another server ({@link RemoteUser}) */
	public ClientSession getSession() {
		return session;
	}

	/** Queue a message for the user; for a user of another server it goes out the link toward it */
	public void send(IrcMessage msg) {
		ClientSession s = session;
		if( s != null ) {
			s.send(msg);
		}
	}

	/** @return how many servers the user is from this one: 0 for a user of this server */
	public int getHopCount() {
		return 0;
	}

	/** @return the name of the server the user is on; {@code thisServer} for a user of this server */
	public String getServerName(String thisServer) {
		return thisServer;
	}

	public String getNickname() {
		return nickname;
	}

	void setNickname(String nickname) {
		this.nickname = nickname;
	}

	public String getUser() {
		return user;
	}

	public String getHost() {
		return host;
	}

	public String getRealName() {
		return realName;
	}

	/** @return when the user registered (System.currentTimeMillis() time) */
	public long getSignOn() {
		return signOn;
	}

	/** @return the AWAY text, or null when the user isn't away */
	public String getAwayMessage() {
		return awayMessage;
	}

	public boolean isAway() {
		return awayMessage != null;
	}

	/** Mark the user away with a text (user mode a), or back with null */
	void setAway(String text) {
		awayMessage = text;
		if( text == null ) {
			clearMode('a');
		} else {
			setMode('a');
		}
	}

	/** @return when the user last sent a message to anyone (System.currentTimeMillis() time) */
	public long getLastActive() {
		return lastActive;
	}

	void touch() {
		lastActive = System.currentTimeMillis();
	}

	/** @return {@code nick!user@host} */
	public Prefix getPrefix() {
		return Prefix.user(nickname, user, host);
	}

	public boolean hasMode(char mode) {
		return modes.contains(mode);
	}

	/** @return true if the mode was not set before */
	boolean setMode(char mode) {
		return modes.add(mode);
	}

	/** @return true if the mode was set */
	boolean clearMode(char mode) {
		return modes.remove(mode);
	}

	/** @return the user's modes, e.g. "+iw", or "+" for none */
	public String getModes() {
		StringBuilder ret = new StringBuilder("+");
		synchronized (modes) {
			for (Character c : modes) {
				ret.append(c.charValue());
			}
		}
		return ret.toString();
	}

	/** @return the channels the user is on (a copy, in the order joined) */
	public List<IrcChannel> getChannels() {
		synchronized (channels) {
			return new ArrayList<IrcChannel>(channels);
		}
	}

	public int getChannelCount() {
		return channels.size();
	}

	void joined(IrcChannel channel) {
		channels.add(channel);
	}

	void left(IrcChannel channel) {
		channels.remove(channel);
	}

	/** @return true if this is a service (registered with SERVICE), not a user */
	public boolean isService() {
		return service != null;
	}

	/** @return what the service gave when it registered, or null for a user */
	public ServiceInfo getService() {
		return service;
	}

	void becomeService(String distribution, String type, String info) {
		service = new ServiceInfo(distribution, type, info);
	}

	/** @return true for an operator (user mode o or O) */
	public boolean isOperator() {
		return hasMode('o') || hasMode('O');
	}

	public boolean isInvisible() {
		return hasMode('i');
	}

	/** @return true for a restricted connection (user mode r) */
	public boolean isRestricted() {
		return hasMode('r');
	}

	@Override
	public String toString() {
		return getPrefix().toString();
	}
}
