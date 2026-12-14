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

/**
 * A server of the network other than this one (RFC 2810 section 5, RFC 2813 section 4.1.2): a
 * peer linked to this server or one further along the spanning tree. Everything that is on a
 * server's side of a link is reached through that link ({@link #getLink()}).
 *
 * @author Tony Bringardner
 */
public final class RemoteServer {

	private final String name;
	private final int hopCount;
	private final int token;
	private final String info;
	private final ClientSession link;
	private final RemoteServer parent;

	/**
	 * @param name the server's name
	 * @param hopCount servers between it and this one, 1 for a peer
	 * @param token the number the link toward it uses for it (unique on that link)
	 * @param info its description
	 * @param link the connection to the peer this server is reached through
	 * @param parent the server that introduced it, or null for a peer
	 */
	RemoteServer(String name, int hopCount, int token, String info, ClientSession link, RemoteServer parent) {
		this.name = name;
		this.hopCount = hopCount;
		this.token = token;
		this.info = info;
		this.link = link;
		this.parent = parent;
	}

	public String getName() {
		return name;
	}

	public int getHopCount() {
		return hopCount;
	}

	/** @return the number the link toward this server uses for it */
	public int getToken() {
		return token;
	}

	public String getInfo() {
		return info;
	}

	/** @return the connection to the peer this server is reached through */
	public ClientSession getLink() {
		return link;
	}

	/** @return the server that introduced this one, or null if it is a peer of this server */
	public RemoteServer getParent() {
		return parent;
	}

	/** @return true if this server is linked directly to this one */
	public boolean isPeer() {
		return parent == null;
	}

	@Override
	public String toString() {
		return name+" (hops "+hopCount+")";
	}
}
