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
import java.util.List;

import us.bringardner.parley.net.server.ServerMain;

/**
 * The IRC server as a service: {@code java -cp ... us.bringardner.parley.irc.server.IrcMain
 * [settings files]}, through parley-net's {@link ServerMain#run}, so settings, start-up checks,
 * stopping on SIGTERM and exit codes are those of every Parley server.
 * <p>
 * It runs one server, {@value IrcServer#PROPERTY_PREFIX}: the same server with TLS or without, which
 * is its {@code secure} setting (with {@code keyStoreName}, {@code keyStoreType} and
 * {@code keyStorePassword}, as for any Parley server). Its port is 6667 unless {@code port} says
 * otherwise (6697 for TLS, RFC 7194, is a setting too). How the server is used, and whether more than
 * one runs (each with its own prefix, see {@link IrcServer#IrcServer(String, int)}), is for the
 * application that starts it.
 *
 * @author Tony Bringardner
 */
public final class IrcMain {

	private IrcMain() {
	}

	public static void main(String[] args) throws InterruptedException {
		ServerMain.run("IrcServer", args, IrcMain::services);
	}

	/** The server, made but not started */
	static IrcServer server() {
		return new IrcServer();
	}

	/** The server as {@link ServerMain} runs it */
	static List<ServerMain.Service> services() {
		List<ServerMain.Service> ret = new ArrayList<ServerMain.Service>();
		ret.add(ServerMain.service(server(), "IRC server"));
		return ret;
	}
}
