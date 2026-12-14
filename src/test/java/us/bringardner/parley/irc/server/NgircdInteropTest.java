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

	/** One ngircd process: its ports, the process and its log */
	private final class Ng {
		final String name;
		final Path home;
		int port;
		int sslPort;
		Process process;

		Ng(String name) throws IOException {
			this.name = name;
			this.home = Files.createDirectory(dir.resolve("ng-"+name));
		}

		String log() {
			try {
				return new String(Files.readAllBytes(home.resolve("ngircd.log")), StandardCharsets.UTF_8);
			} catch (IOException e) {
				return "(no log)";
			}
		}

		void stop() throws InterruptedException {
			if( process != null ) {
				process.destroy();
				if( !process.waitFor(5, TimeUnit.SECONDS) ) {
					process.destroyForcibly().waitFor();
				}
			}
		}
	}

	private final List<Ng> started = new java.util.ArrayList<Ng>();

	/** A [Server] block: the peer's name, where to dial it (port 1 for a peer that dials this one), and the shared password */
	private static String peer(String name, int port, boolean dial, boolean ssl) {
		return "[Server]\nName = "+name+"\nHost = 127.0.0.1\nPort = "+(dial ? port : 1)+"\nMyPassword = "+PASSWORD+"\nPeerPassword = "+PASSWORD
				+"\nPassive = "+(dial ? "no" : "yes")+"\n"+(ssl ? "SSLConnect = yes\n" : "");
	}

	/** Start an ngircd called {@code name}, listening on a free port (and a TLS port when a certificate is given) with the [Server] blocks in {@code peers} */
	private Ng launch(String name, Path cert, Path key, String peers) throws IOException {
		String exe = program();
		assumeTrue(exe != null, "ngircd is not installed");
		Ng ng = new Ng(name);
		ng.port = freePort();
		StringBuilder c = new StringBuilder();
		c.append("[Global]\nName = ").append(name).append("\nInfo = ngIRCd under test\nListen = 127.0.0.1\nPorts = ").append(ng.port).append("\nMotdPhrase = test\n");
		c.append("[Limits]\nConnectRetry = 5\nPongTimeout = 20\nPingTimeout = 120\n");
		c.append("[Options]\nDNS = no\nIdent = no\nPAM = no\nOperCanUseMode = yes\n");
		if( cert != null ) {
			ng.sslPort = freePort();
			c.append("[SSL]\nCertFile = ").append(cert).append("\nKeyFile = ").append(key).append("\nPorts = ").append(ng.sslPort).append("\n");
		}
		c.append(peers);
		Path conf = ng.home.resolve("ngircd.conf");
		Files.write(conf, c.toString().getBytes(StandardCharsets.UTF_8));
		ProcessBuilder pb = new ProcessBuilder(exe, "-n", "-f", conf.toString());
		pb.redirectErrorStream(true);
		pb.redirectOutput(ng.home.resolve("ngircd.log").toFile());
		ng.process = pb.start();
		started.add(ng);
		long end = System.currentTimeMillis()+10000;
		while( System.currentTimeMillis() < end ) {
			try (java.net.Socket sock = new java.net.Socket("127.0.0.1", ng.port)) {
				return ng;
			} catch (IOException e) {
				if( !ng.process.isAlive() ) {
					throw new IOException("ngircd stopped: "+ng.log());
				}
				try {
					Thread.sleep(50);
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					throw new IOException(ie);
				}
			}
		}
		throw new IOException("ngircd did not listen: "+ng.log());
	}

	/**
	 * Start ngIRCd (called {@link #HUB_NAME}). With {@code dialUs} it dials this server's port (it is Passive otherwise, and this
	 * server dials it). {@code serverPort} is this server's port when ngIRCd dials it.
	 */
	private void startNgircd(boolean dialUs, int serverPort, boolean compress) throws IOException {
		hub = launch(HUB_NAME, null, null, peer(OURS, serverPort, dialUs, false));
		ngircd = hub.process;
		ngPort = hub.port;
	}

	private Ng hub;

	private String log() {
		return hub == null ? "(no ngircd)" : hub.log();
	}

	@AfterEach
	void stopNgircd() throws InterruptedException {
		for (Ng ng : started) {
			ng.stop();
		}
	}

	private TestClient ngClient(String nick) throws IOException {
		return ngClient(ngPort, nick);
	}

	private TestClient ngClient(int port, String nick) throws IOException {
		TestClient c = new TestClient(port);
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
		return ours(compress, dial, false, 0, false);
	}

	/**
	 * This server. {@code listenTls}: clients and links come in over TLS (the test certificate for localhost). {@code dial}: it may dial
	 * ngIRCd at {@code dialPort}, over TLS if {@code dialTls} (then to the name localhost, which the certificate ngIRCd was given is for).
	 */
	private IrcServer ours(boolean compress, boolean dial, boolean listenTls, int dialPort, boolean dialTls) throws IOException {
		Properties settings = new Properties();
		if( listenTls ) {
			settings.setProperty("parley.irc.secure", "true");
			settings.setProperty("parley.irc.keyStoreName", "/test-keystore.p12");
			settings.setProperty("parley.irc.keyStoreType", "PKCS12");
			settings.setProperty("parley.irc.keyStorePassword", "changeit");
		}
		if( compress ) {
			settings.setProperty("parley.irc.linkCompression", "true");
		}
		if( dial ) {
			String p = "parley.irc.link."+HUB_NAME+".";
			Path secret = dir.resolve("link.secret");
			Files.write(secret, (PASSWORD+"\n").getBytes(StandardCharsets.UTF_8));
			Files.setPosixFilePermissions(secret, PosixFilePermissions.fromString("rw-------"));
			settings.setProperty("parley.irc.links", HUB_NAME);
			settings.setProperty(p+"host", dialTls ? "localhost" : "127.0.0.1");
			settings.setProperty(p+"port", Integer.toString(dialPort != 0 ? dialPort : ngPort));
			settings.setProperty(p+"secure", Boolean.toString(dialTls));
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
		exercise(s, () -> register(s, "alice"));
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
		exercise(s, () -> register(s, "alice"));
	}

	/** Makes the client of this server that the exercise talks to */
	private interface LocalClient {
		TestClient connect() throws Exception;
	}

	/** Users, a channel, messages both ways, a nickname change, a topic and a quit across the link */
	private void exercise(IrcServer s, LocalClient local) throws Exception {
		TestClient bob = ngClient("bob");
		TestClient alice = local.connect();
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
		await(() -> s.getNode().findUser("bob") == null, "bob to be gone");
	}

	// ------------------------------------------------------------------ TLS on the link

	/** A self-signed certificate for localhost, made with openssl: {cert, key} as PEM files that ngircd reads */
	private Path[] certificate() throws Exception {
		assumeTrue(new File("/usr/bin/openssl").canExecute() || new File("/usr/local/bin/openssl").canExecute()
				|| new File("/opt/homebrew/bin/openssl").canExecute(), "openssl is not installed");
		Path cert = dir.resolve("ng-cert.pem");
		Path key = dir.resolve("ng-key.pem");
		Process p = new ProcessBuilder("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=localhost",
				"-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1", "-keyout", key.toString(), "-out", cert.toString())
				.redirectErrorStream(true).redirectOutput(dir.resolve("openssl.log").toFile()).start();
		assertTrue(p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0, "openssl failed");
		// ngircd reads them as the user it drops to
		Files.setPosixFilePermissions(cert, PosixFilePermissions.fromString("rw-r--r--"));
		Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r--r--"));
		return new Path[] { cert, key };
	}

	private static javax.net.ssl.TrustManager[] trust(Path pem) throws Exception {
		java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
		ks.load(null, null);
		try (java.io.InputStream in = Files.newInputStream(pem)) {
			ks.setCertificateEntry("ngircd", java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(in));
		}
		javax.net.ssl.TrustManagerFactory f = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
		f.init(ks);
		return f.getTrustManagers();
	}

	/** A client of this server over TLS: the server's certificate is not what is tested here */
	private TestClient registerOverTls(IrcServer s, String nick) throws Exception {
		javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
		ctx.init(null, new javax.net.ssl.TrustManager[] { new javax.net.ssl.X509TrustManager() {
			public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String type) {
			}

			public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String type) {
			}

			public java.security.cert.X509Certificate[] getAcceptedIssuers() {
				return new java.security.cert.X509Certificate[0];
			}
		} }, null);
		TestClient c = new TestClient(ctx.getSocketFactory().createSocket("127.0.0.1", s.getLocalPort()));
		clients.add(c);
		c.send("NICK "+nick);
		c.send("USER "+nick+" 0 * :Test "+nick);
		c.readUntil(m -> m.is("376") || m.is("422"));
		return c;
	}

	@Test
	void ngircdDialsUsOverTls() throws Exception {
		IrcServer s = ours(false, false, true, 0, false);
		// ngircd needs a key of its own to start with TLS, though it only dials here
		Path[] pair = certificate();
		hub = launch(HUB_NAME, pair[0], pair[1], peer(OURS, s.getLocalPort(), true, true));
		ngircd = hub.process;
		ngPort = hub.port;
		await(() -> s.getNode().findServer(HUB_NAME) != null, "ngircd to link over TLS: "+log());
		exercise(s, () -> registerOverTls(s, "alice"));
	}

	@Test
	void weDialNgircdOverTls() throws Exception {
		Path[] pair = certificate();
		javax.net.ssl.TrustManager[] before = us.bringardner.parley.core.SecureBaseObject.getDefaultTrustManagers();
		us.bringardner.parley.core.SecureBaseObject.setDefaultTrustManagers(trust(pair[0]));
		try {
			hub = launch(HUB_NAME, pair[0], pair[1], peer(OURS, 1, false, false));
			ngircd = hub.process;
			ngPort = hub.port;
			IrcServer s = ours(false, true, false, hub.sslPort, true);
			s.getDialer().connect(HUB_NAME).get(10, TimeUnit.SECONDS);
			await(() -> s.getNode().findServer(HUB_NAME) != null, "the link over TLS to ngircd: "+log());
			exercise(s, () -> register(s, "alice"));
		} finally {
			us.bringardner.parley.core.SecureBaseObject.setDefaultTrustManagers(before);
		}
	}

	@Test
	void weDontTrustACertificateNobodyGaveUs() throws Exception {
		Path[] pair = certificate();
		hub = launch(HUB_NAME, pair[0], pair[1], peer(OURS, 1, false, false));
		ngircd = hub.process;
		ngPort = hub.port;
		IrcServer s = ours(false, true, false, hub.sslPort, true);
		try {
			s.getDialer().connect(HUB_NAME).get(10, TimeUnit.SECONDS);
		} catch (java.util.concurrent.ExecutionException e) {
			}
		Thread.sleep(500);
		assertNull(s.getNode().findServer(HUB_NAME), "an untrusted certificate makes no link");
	}

	// ------------------------------------------------------------------ a server behind ngIRCd

	private static final String LEAF_NAME = "leaf.example.net";

	/** ours <-> ngircd (hub.example.net) <-> a second ngircd (leaf.example.net) */
	@Test
	void aServerBehindNgircdAndItsUsersAreKnownAndGoWithTheLink() throws Exception {
		IrcServer s = ours(false, false);
		hub = launch(HUB_NAME, null, null, peer(OURS, s.getLocalPort(), true, false)+peer(LEAF_NAME, 1, false, false));
		ngircd = hub.process;
		ngPort = hub.port;
		Ng leaf = launch(LEAF_NAME, null, null, peer(HUB_NAME, hub.port, true, false));
		await(() -> s.getNode().findServer(HUB_NAME) != null, "ngircd to link: "+log());
		await(() -> s.getNode().findServer(LEAF_NAME) != null, "the server behind it to be known here: "+hub.log()+leaf.log());
		assertEquals(2, s.getNode().findServer(LEAF_NAME).getHopCount());
		assertEquals(2, s.getNode().getServers().size());

		TestClient bob = ngClient(hub.port, "bob");
		TestClient carol = ngClient(leaf.port, "carol");
		TestClient alice = register(s, "alice");
		await(() -> s.getNode().findUser("carol") != null, "carol to be known here: "+leaf.log());
		assertEquals(2, s.getNode().findUser("carol").getHopCount());

		// a channel with a user of each server, and messages two hops away both ways
		carol.send("JOIN #lounge");
		carol.readCommand("366");
		await(() -> s.getNode().findChannel("#lounge") != null, "#lounge to be known here");
		alice.send("JOIN #lounge");
		assertTrue(alice.readCommand("353").getLastParam().contains("carol"));
		bob.send("JOIN #lounge");
		bob.readCommand("366");
		alice.readCommand("JOIN");
		alice.send("PRIVMSG #lounge :hello far away");
		assertEquals("hello far away", carol.readCommand("PRIVMSG").getLastParam());
		carol.send("PRIVMSG alice :hello back");
		assertEquals("hello back", alice.readCommand("PRIVMSG").getLastParam());
		alice.send("PRIVMSG carol :private");
		assertEquals("private", carol.readCommand("PRIVMSG").getLastParam());

		// the server behind ngircd goes: its users go with it, ngircd's stay
		leaf.stop();
		IrcMessage quit = alice.readCommand("QUIT");
		assertEquals("carol", quit.getPrefix().toString().replaceAll("!.*", ""));
		await(() -> s.getNode().findServer(LEAF_NAME) == null, "the server behind ngircd to be dropped");
		await(() -> s.getNode().findUser("carol") == null, "carol to be gone");
		assertNotNull(s.getNode().findUser("bob"));
		assertNotNull(s.getNode().findServer(HUB_NAME));
	}
}
