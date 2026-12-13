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

import java.util.List;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.Prefix;

/**
 * What an {@link IrcClient} tells its owner. Every method does nothing until it is overridden, so a
 * listener implements only the events it wants. They are called one at a time, in the order the
 * messages came, on the client's connection thread: don't block in one, and don't call
 * {@link IrcClient#connect()} from one.
 *
 * @author Tony Bringardner
 */
public interface IrcListener {

	/** The server accepted the registration (001); {@code nick} is the nickname it gave */
	default void onRegistered(String nick, IrcMessage welcome) {
	}

	/** Every message from the server, before the more specific methods below */
	default void onMessage(IrcMessage msg) {
	}

	/** A PRIVMSG; the target is a channel or this client's nickname */
	default void onPrivmsg(Prefix from, String target, String text) {
	}

	/** A NOTICE; the target is a channel or this client's nickname */
	default void onNotice(Prefix from, String target, String text) {
	}

	default void onJoin(Prefix who, String channel) {
	}

	default void onPart(Prefix who, String channel, String reason) {
	}

	default void onQuit(Prefix who, String reason) {
	}

	default void onKick(Prefix by, String channel, String nick, String reason) {
	}

	/** Someone, or this client, has a new nickname */
	default void onNick(Prefix who, String newNick) {
	}

	default void onTopic(Prefix who, String channel, String topic) {
	}

	/** MODE for a channel or a user; {@code modes} is the mode string and its parameters */
	default void onMode(Prefix who, String target, List<String> modes) {
	}

	default void onInvite(Prefix who, String nick, String channel) {
	}

	/** A numeric reply or error (RFC 2812 section 5) the client has no event of its own for */
	default void onNumeric(IrcMessage msg) {
	}

	/** The connection ended; {@code reason} is the server's ERROR text or a description */
	default void onDisconnected(String reason) {
	}
}
