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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * This server linked to a real ngIRCd (the {@code ngircd} program, found on the PATH or in /usr/sbin), both ways: ngIRCd dials this
 * server, and this server dials ngIRCd. Each test is skipped when ngircd is not installed. ngIRCd is the node
 * {@link #HUB_NAME} to this server (the link permission is the one the test registry gives that name), and this server is
 * {@code irc.example.net} to ngIRCd. Both ports are on 127.0.0.1.
 */
class NgircdInteropTest extends ServerTestBase {

	private static final String PASSWORD = HUB_PASSWORD;
	private static final String OURS = "irc.example.net";

	@TempDir
	Path dir;

	private Process ngircd;
	private int ngPort;

	private static String program() {
		for (String d : System.getenv("PATH").split(File.pathSeparator)) {
			File f = new File(d, "ngircd");
			if( f.canExecute() ) {
				return f.getPath();
			}
		}
		File f = new File("/usr/sbin/ngircd");
		return f.canExecute() ? f.getPath() : null;
	}

	private static int freePort() throws IOException {
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	private static void await(BooleanSupplier condition, String what) throws InterruptedException {
		long end = System.currentTimeMillis()+20000;
		while( !condition.getAsBoolean() && System.currentTimeMillis() < end ) {
			Thread.sleep(25);
		}
		assertTrue(condition.getAsBoolean(), "timed out waiting for "+what);
	}

	/**
	 * Start ngIRCd. With {@code dialUs} it dials this server's port (it is Passive otherwise, and this server dials it).
	 * {@code serverPort} is this server's port when ngIRCd dials it.
	 */
	private void startNgircd(boolean dialUs, int serverPort, boolean compress) throws IOException {
		String exe = program();
		assumeTrue(exe != null, "ngircd is not installed");
		ngPort = freePort();
		StringBuilder c = new StringBuilder();
		c.append("[Global]\n");
		c.append("Name = ").append(HUB_NAME).append("\n");
		c.append("Info = ngIRCd under test\n");
		c.append("Listen = 127.0.0.1\n");
		c.append("Ports = ").append(ngPort).append("\n");
		c.append("MotdPhrase = test\n");
		c.append("[Limits]\nConnectRetry = 5\nPongTimeout = 20\nPingTimeout = 120\n");
		c.append("[Options]\nDNS = no\nIdent = no\nPAM = no\nOperCanUseMode = yes\n");
		c.append("[Server]\n");
		c.append("Name = ").append(OURS).append("\n");
		c.append("Host = 127.0.0.1\n");
		c.append("Port = ").append(dialUs ? serverPort : 1).append("\n");
		c.append("MyPassword = ").append(PASSWORD).append("\n");
		c.append("PeerPassword = ").append(PASSWORD).append("\n");
		c.append("Passive = ").append(dialUs ? "no" : "yes").append("\n");
		if( !compress ) {
			c.append("; compression is chosen by the flags both ends send, see the test's compress argument\n");
		}
		Path conf = dir.resolve("ngircd.conf");
		Files.write(conf, c.toString().getBytes(StandardCharsets.UTF_8));
		ProcessBuilder pb = new ProcessBuilder(exe, "-n", "-f", conf.toString());
		pb.redirectErrorStream(true);
		pb.redirectOutput(dir.resolve("ngircd.log").toFile());
		ngircd = pb.start();
		long end = System.currentTimeMillis()+10000;
		while( System.currentTimeMillis() < end ) {
			try (java.net.Socket s = new java.net.Socket("127.0.0.1", ngPort)) {
				return;
			} catch (IOException e) {
				if( !ngircd.isAlive() ) {
					throw new IOException("ngircd stopped: "+log());
				}
				try {
					Thread.sleep(50);
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					throw new IOException(ie);
				}
			}
		}
		throw new IOException("ngircd did not listen: "+log());
	}

	private String log() {
		try {
			return new String(Files.readAllBytes(dir.resolve("ngircd.log")), StandardCharsets.UTF_8);
		} catch (IOException e) {
			return "(no log)";
		}
	}

	@AfterEach
	void stopNgircd() throws InterruptedException {
		if( ngircd != null ) {
			ngircd.destroy();
			if( !ngircd.waitFor(5, TimeUnit.SECONDS) ) {
				ngircd.destroyForcibly().waitFor();
			}
		}
	}

	private TestClient ngClient(String nick) throws IOException {
		TestClient c = new TestClient(ngPort);
		clients.add(c);
		c.send("NICK "+nick);
		c.send("USER "+nick+" 0 * :ng "+nick);
		c.readUntil(m -> m.is("376") || m.is("422"));
		return c;
	}

	private static void sync(TestClient c) throws IOException {
		c.send("PING sync");
		c.readCommand("PONG");
	}

	private IrcServer ours(boolean compress, boolean dial) throws IOException {
		Properties settings = new Properties();
		if( compress ) {
			settings.setProperty("parley.irc.linkCompression", "true");
		}
		if( dial ) {
			String p = "parley.irc.link."+HUB_NAME+".";
			Path secret = dir.resolve("link.secret");
			Files.write(secret, (PASSWORD+"\n").getBytes(StandardCharsets.UTF_8));
			Files.setPosixFilePermissions(secret, PosixFilePermissions.fromString("rw-------"));
			settings.setProperty("parley.irc.links", HUB_NAME);
			settings.setProperty(p+"host", "127.0.0.1");
			settings.setProperty(p+"port", Integer.toString(ngPort));
			settings.setProperty(p+"password", "@file:"+secret);
		}
		// ngIRCd's PASS has the option P: the server it links to must have the protections (RFC 2813 section 5.3.1.2)
		Properties node = nodeSettings();
		node.setProperty(IrcNode.PROPERTY_NICK_DELAY, "60");
		node.setProperty(IrcNode.PROPERTY_FLOOD_PENALTY, "50ms");
		node.setProperty(IrcNode.PROPERTY_FLOOD_LIMIT, "2s");
		return start(new IrcNode(node), settings);
	}

	// ------------------------------------------------------------------ the tests

	@Test
	void ngircdDialsUsAndUsersAndChannelsCross() throws Exception {
		startNgircdThenCheck(false);
	}

	@Test
	void ngircdDialsUsWithCompression() throws Exception {
		startNgircdThenCheck(true);
	}

	private void startNgircdThenCheck(boolean compress) throws Exception {
		IrcServer s = ours(compress, false);
		startNgircd(true, s.getLocalPort(), compress);
		await(() -> s.getNode().findServer(HUB_NAME) != null, "ngircd to link: "+log());
		exercise(s);
	}

	@Test
	void weDialNgircdAndUsersAndChannelsCross() throws Exception {
		dialNgircdThenCheck(false);
	}

	@Test
	void weDialNgircdWithCompression() throws Exception {
		dialNgircdThenCheck(true);
	}

	private void dialNgircdThenCheck(boolean compress) throws Exception {
		startNgircd(false, 0, compress);
		IrcServer s = ours(compress, true);
		s.getDialer().connect(HUB_NAME).get(5, TimeUnit.SECONDS);
		await(() -> s.getNode().findServer(HUB_NAME) != null, "the link to ngircd: "+log());
		exercise(s);
	}

	/** Users, a channel, messages both ways, a nickname change, a topic and a quit across the link */
	private void exercise(IrcServer s) throws Exception {
		TestClient bob = ngClient("bob");
		TestClient alice = register(s, "alice");
		await(() -> s.getNode().findUser("bob") != null, "bob to be known here: "+log());
		await(() -> { try { alice.send("WHOIS alice"); return true; } catch (IOException e) { return false; } }, "alice");

		// a channel made on the ngIRCd side, joined here
		bob.send("JOIN #lounge");
		bob.readCommand("366");
		await(() -> s.getNode().findChannel("#lounge") != null, "#lounge to be known here: "+log());
		alice.send("JOIN #lounge");
		IrcMessage names = alice.readCommand("353");
		assertTrue(names.getLastParam().contains("bob"), names.toLine());
		IrcMessage joined = bob.readCommand("JOIN");
		assertEquals("alice", joined.getPrefix().toString().replaceAll("!.*", ""));

		// messages both ways, to the channel and to a nickname
		alice.send("PRIVMSG #lounge :hello across");
		assertEquals("hello across", bob.readCommand("PRIVMSG").getLastParam());
		bob.send("PRIVMSG #lounge :and back");
		assertEquals("and back", alice.readCommand("PRIVMSG").getLastParam());
		alice.send("PRIVMSG bob :private");
		assertEquals("private", bob.readCommand("PRIVMSG").getLastParam());
		bob.send("PRIVMSG alice :private back");
		assertEquals("private back", alice.readCommand("PRIVMSG").getLastParam());

		// a long message goes through whole
		String longText = "x".repeat(400);
		alice.send("PRIVMSG #lounge :"+longText);
		assertEquals(longText, bob.readCommand("PRIVMSG").getLastParam());

		// a topic and a nickname change
		bob.send("TOPIC #lounge :a topic from ngircd");
		assertEquals("a topic from ngircd", alice.readCommand("TOPIC").getLastParam());
		bob.send("NICK robert");
		IrcMessage nick = alice.readCommand("NICK");
		assertEquals("robert", nick.getParam(0));
		assertNull(s.getNode().findUser("bob"));
		assertNotNull(s.getNode().findUser("robert"));

		// a channel mode set by the operator there, seen here
		bob.send("MODE #lounge +m");
		assertEquals("+m", alice.readCommand("MODE").getParam(1));

		// the end of a user
		bob.send("QUIT :bye");
		IrcMessage quit = alice.readCommand("QUIT");
		assertEquals("robert", quit.getPrefix().toString().replaceAll("!.*", ""));
		await(() -> s.getNode().findUser("robert") == null, "robert to be gone");
	}

	@Test
	void whenNgircdStopsItsUsersAreGone() throws Exception {
		IrcServer s = ours(false, false);
		startNgircd(true, s.getLocalPort(), false);
		await(() -> s.getNode().findServer(HUB_NAME) != null, "ngircd to link: "+log());
		TestClient bob = ngClient("bob");
		TestClient alice = register(s, "alice");
		await(() -> s.getNode().findUser("bob") != null, "bob to be known here");
		alice.send("JOIN #lounge");
		alice.readCommand("366");
		bob.send("JOIN #lounge");
		bob.readCommand("366");
		alice.readCommand("JOIN");
		ngircd.destroy();
		assertTrue(ngircd.waitFor(5, TimeUnit.SECONDS));
		List<IrcMessage> got = alice.readUntil(m -> m.is("QUIT"));
		assertEquals("bob", got.get(got.size()-1).getPrefix().toString().replaceAll("!.*", ""));
		await(() -> s.getNode().findServer(HUB_NAME) == null, "the server to be dropped");
		assertNull(s.getNode().findUser("bob"));
	}
}
