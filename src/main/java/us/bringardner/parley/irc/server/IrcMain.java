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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import us.bringardner.parley.net.server.ServerMain;

/**
 * The IRC server as a service: {@code java -cp ... us.bringardner.parley.irc.server.IrcMain
 * [settings files]}, through parley-net's {@link ServerMain#run}, so settings, start-up checks,
 * stopping on SIGTERM and exit codes are those of every Parley server.
 * <p>
 * It starts the server of {@value IrcServer#PROPERTY_PREFIX} (port 6667), and a second one for
 * IRC over TLS (RFC 7194) when any {@code parley.ircs.*} setting is given: that server is secure
 * unless {@code parley.ircs.secure} says otherwise, and listens on 6697 unless
 * {@code parley.ircs.port} says otherwise. Each has its own settings and DataStore; give them the
 * same {@code dataStore} to share one IRC node (decision D45). TLS is set up as for any Parley
 * server ({@code keyStoreName}, {@code keyStoreType}, {@code keyStorePassword}).
 *
 * @author Tony Bringardner
 */
public final class IrcMain {

	/** The prefix of the TLS server's settings */
	public static final String TLS_PREFIX = "parley.ircs";
	/** RFC 7194 section 1 */
	public static final int TLS_PORT = 6697;

	private IrcMain() {
	}

	public static void main(String[] args) throws InterruptedException {
		ServerMain.run("IrcServer", args, IrcMain::services);
	}

	/**
	 * The servers, made but not started: the plain one and the TLS one. Which of them runs, and whether
	 * the TLS one is secure, is decided by each server when it starts, after its settings file is read.
	 *
	 * @return the plain server, then the TLS server
	 */
	static List<IrcServer> servers() {
		List<IrcServer> ret = new ArrayList<IrcServer>();
		ret.add(new IrcServer());
		IrcServer tls = new IrcServer(TLS_PREFIX, TLS_PORT);
		tls.setEnabledByDefault(false);
		tls.setSecureByDefault(true);
		ret.add(tls);
		return ret;
	}

	/** The servers as {@link ServerMain} runs them */
	static List<ServerMain.Service> services() {
		List<ServerMain.Service> ret = new ArrayList<ServerMain.Service>();
		for (IrcServer s : servers()) {
			ret.add(service(s, s.getPropertyPrefix().equals(TLS_PREFIX) ? "IRC server (TLS)" : "IRC server"));
		}
		return ret;
	}

	/** A server as {@link ServerMain} runs it; one whose settings say it is off is not a failure, it just isn't running */
	static ServerMain.Service service(IrcServer server, String name) {
		ServerMain.Service s = ServerMain.service(server, name);
		return new ServerMain.Service() {
			private volatile boolean off;

			@Override
			public String name() {
				return off ? name+" is off: set "+server.propertyName(IrcServer.PROPERTY_ENABLED)+"=true to run it, and it was not" : name;
			}

			@Override
			public void startAndWait(long timeoutMillis) throws IOException {
				try {
					s.startAndWait(timeoutMillis);
				} catch (IOException e) {
					if( !isNotEnabled(e) ) {
						throw e;
					}
					off = true;
				}
			}

			@Override
			public int port() {
				return off ? 0 : s.port();
			}

			@Override
			public void stop(long timeoutMillis) throws InterruptedException {
				if( !off ) {
					s.stop(timeoutMillis);
				}
			}

			@Override
			public void awaitStop() throws InterruptedException {
				if( !off ) {
					s.awaitStop();
				}
			}

			@Override
			public int connections() {
				return off ? 0 : s.connections();
			}

			@Override
			public java.util.List<us.bringardner.parley.net.server.ParleyConnection> connectionList() {
				return off ? java.util.Collections.emptyList() : s.connectionList();
			}
		};
	}

	private static boolean isNotEnabled(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if( t instanceof IrcServer.NotEnabledException ) {
				return true;
			}
		}
		return false;
	}
}
