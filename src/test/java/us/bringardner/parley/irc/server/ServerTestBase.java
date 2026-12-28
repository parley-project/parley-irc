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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Predicate;

import org.junit.jupiter.api.AfterEach;

import us.bringardner.parley.iam.EntityId;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.iam.permission.StandardPermissions;
import us.bringardner.parley.iam.principal.BasicParleyPrincipal;
import us.bringardner.parley.iam.registry.BasicUserRegistry;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Starts IRC servers on free ports and talks to them as a plain socket client would.
 */
abstract class ServerTestBase {

	protected final List<IrcServer> servers = new ArrayList<IrcServer>();
	protected final List<TestClient> clients = new ArrayList<TestClient>();
	/** false: the next server is started without a user registry (it must refuse to start, decision D48) */
	protected boolean withRegistry = true;

	/** The operator's name and password in {@link #registry()}: it holds the admin permission */
	protected static final String OPER_NAME = "oper";
	protected static final String OPER_PASSWORD = "opsecret";
	/** A user in {@link #registry()} with a password but no admin permission */
	protected static final String PLAIN_NAME = "plain";
	protected static final String PLAIN_PASSWORD = "plainpw";

	/** Servers in {@link #registry()}: the first has the link permission, the second a password but not the permission */
	protected static final String HUB_NAME = "hub.example.net";
	protected static final String HUB_PASSWORD = "linkpw";
	protected static final String SPOKE_NAME = "spoke.example.net";
	protected static final String SPOKE_PASSWORD = "spokepw";
	protected static final String NOLINK_NAME = "nolink.example.net";
	protected static final String NOLINK_PASSWORD = "nolinkpw";

	/** A user registry for OPER: one operator (admin permission), one user without it */
	protected static BasicUserRegistry registry() {
		return new TestRegistry();
	}

	// BasicUserRegistry's way to add users is for the application that owns it, so a subclass does it
	private static final class TestRegistry extends BasicUserRegistry {
		TestRegistry() {
			super(1000); // fewer iterations, to keep the tests quick
			ParleyPrincipal op = BasicParleyPrincipal.user(EntityId.random(), OPER_NAME);
			addPrincipal(op);
			setPassword(op.getId(), OPER_PASSWORD.toCharArray());
			grant(op.getId(), new BasicParleyPermission(StandardPermissions.ADMIN, null));
			ParleyPrincipal plain = BasicParleyPrincipal.user(EntityId.random(), PLAIN_NAME);
			addPrincipal(plain);
			setPassword(plain.getId(), PLAIN_PASSWORD.toCharArray());
			for (String[] server : new String[][] { { HUB_NAME, HUB_PASSWORD }, { SPOKE_NAME, SPOKE_PASSWORD } }) {
				ParleyPrincipal link = BasicParleyPrincipal.user(EntityId.random(), server[0]);
				addPrincipal(link);
				setPassword(link.getId(), server[1].toCharArray());
				grant(link.getId(), new BasicParleyPermission(IrcNode.PERMISSION_LINK, null));
			}
			ParleyPrincipal nolink = BasicParleyPrincipal.user(EntityId.random(), NOLINK_NAME);
			addPrincipal(nolink);
			setPassword(nolink.getId(), NOLINK_PASSWORD.toCharArray());
		}
	}

	protected static Properties nodeSettings() {
		Properties p = new Properties();
		p.setProperty(IrcNode.PROPERTY_NAME, "irc.example.net");
		// No flood control unless a test sets it: these tests send bursts of commands
		p.setProperty(IrcNode.PROPERTY_FLOOD_PENALTY, "0");
		return p;
	}

	protected IrcServer start(Properties node) throws IOException {
		return start(new IrcNode(node), new Properties());
	}

	protected IrcServer start(IrcNode node, Properties serverSettings) throws IOException {
		for (String n : serverSettings.stringPropertyNames()) {
			System.setProperty(n, serverSettings.getProperty(n));
			setHere.add(n);
		}
		IrcServer s = new IrcServer(IrcServer.PROPERTY_PREFIX, 0);
		if( withRegistry ) {
			s.setUserRegistry(registry());
		}
		if( node != null ) {
			s.setNode(node);
		}
		servers.add(s);
		s.loadSettings();
		s.startAndWait(5000);
		return s;
	}

	/** A server whose DataStore is the node's folder (decision D45); {@code settings} are its settings */
	protected IrcServer startIn(FileSource store, Properties settings) throws IOException {
		for (String n : settings.stringPropertyNames()) {
			System.setProperty(n, settings.getProperty(n));
			setHere.add(n);
		}
		IrcServer s = new IrcServer(IrcServer.PROPERTY_PREFIX, 0);
		if( withRegistry ) {
			s.setUserRegistry(registry());
		}
		s.setDataStore(store);
		servers.add(s);
		s.startAndWait(5000);
		return s;
	}

	protected TestClient connect(IrcServer s) throws IOException {
		TestClient c = new TestClient(s.getLocalPort());
		clients.add(c);
		return c;
	}

	/** Connect, register as nick and read the welcome up to the end of the MOTD */
	protected TestClient register(IrcServer s, String nick) throws IOException {
		TestClient c = connect(s);
		c.send("NICK "+nick);
		c.send("USER "+nick+" 0 * :Test "+nick);
		c.readUntil(m -> m.is("376") || m.is("422"));
		return c;
	}

	/**
	 * Wait (up to 2 seconds) for the server's state to be what a reply says it is: the server sends a reply as it makes its
	 * change, so a test that has read the reply can be ahead of the change.
	 */
	protected static boolean settled(java.util.function.BooleanSupplier condition) {
		long end = System.currentTimeMillis()+2000;
		while( !condition.getAsBoolean() && System.currentTimeMillis() < end ) {
			try {
				Thread.sleep(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		return condition.getAsBoolean();
	}

	@AfterEach
	void stopAll() {
		for (TestClient c : clients) {
			c.close();
		}
		for (IrcServer s : servers) {
			s.stop();
		}
		for (String n : setHere) {
			System.clearProperty(n);
		}
		setHere.clear();
	}

	/** The system properties a serverSettings's settings were put in */
	protected final java.util.Set<String> setHere = new java.util.HashSet<>();

	static class TestClient {
		final Socket socket;
		final BufferedReader in;
		final OutputStream out;

		TestClient(int port) throws IOException {
			this(new Socket("127.0.0.1", port));
		}

		/** A client on a socket the test made (a TLS socket, for one) */
		TestClient(Socket socket) throws IOException {
			this.socket = socket;
			socket.setSoTimeout(5000);
			in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
			out = socket.getOutputStream();
		}

		void send(String line) throws IOException {
			sendRaw(line+"\r\n");
		}

		void sendRaw(String text) throws IOException {
			out.write(text.getBytes(StandardCharsets.UTF_8));
			out.flush();
		}

		/** @return the next message, or null at the end of the stream */
		IrcMessage read() throws IOException {
			String line = in.readLine();
			return line == null ? null : IrcMessage.parse(line);
		}

		/** Read messages until one matches; @return all of them, the match last */
		List<IrcMessage> readUntil(Predicate<IrcMessage> match) throws IOException {
			List<IrcMessage> ret = new ArrayList<IrcMessage>();
			while( true ) {
				IrcMessage m = read();
				if( m == null ) {
					throw new IOException("Closed before the expected message; read "+ret);
				}
				ret.add(m);
				if( match.test(m) ) {
					return ret;
				}
			}
		}

		IrcMessage readCommand(String command) throws IOException {
			List<IrcMessage> got = readUntil(m -> m.is(command));
			return got.get(got.size()-1);
		}

		/** @return true if the server closes the connection within the socket timeout */
		boolean closedByServer() throws IOException {
			try {
				while( in.readLine() != null ) {
					// skip
				}
				return true;
			} catch (SocketTimeoutException e) {
				return false;
			} catch (IOException e) {
				// reset
				return true;
			}
		}

		void close() {
			try {
				socket.close();
			} catch (IOException e) {
				// ignore
			}
		}
	}
}
