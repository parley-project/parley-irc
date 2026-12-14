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

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.Prefix;

/**
 * A user who is connected to another server of the network (decision D80). It is an
 * {@link IrcUser} so everything that takes a user (WHOIS, WHO, NAMES, a channel's members,
 * nickname lookups) works with it; what is sent to it goes out the link toward its server.
 *
 * @author Tony Bringardner
 */
public class RemoteUser extends IrcUser {

	private final RemoteServer server;
	private final int hopCount;

	/**
	 * @param server the server the user is connected to
	 * @param hopCount servers between the user and this one
	 */
	RemoteUser(RemoteServer server, int hopCount, String nickname, String user, String host, String realName) {
		super(null, nickname, user, host, realName);
		this.server = server;
		this.hopCount = hopCount;
	}

	/** @return the server the user is connected to */
	public RemoteServer getServer() {
		return server;
	}

	@Override
	public int getHopCount() {
		return hopCount;
	}

	@Override
	public String getServerName(String thisServer) {
		return server.getName();
	}

	/**
	 * Send a message toward the user's server. Between servers a user is named by the nickname
	 * alone (RFC 2813 section 3.3), so a message from a user goes out with that as its prefix.
	 */
	@Override
	public void send(IrcMessage msg) {
		Prefix p = msg.getPrefix();
		server.getLink().send(p == null || p.isServer() ? msg : msg.withPrefix(Prefix.server(p.getName())));
	}
}
