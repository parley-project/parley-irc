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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Properties;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3 step (d): this server dials another one (decision D76; RFC 2813 section 5.3, RFC 2812 sections 3.4.5,
 * 3.4.7 and 3.7.3). Two servers run in one test: "irc.example.net" is dialed by "hub.example.net", which has
 * the account of the first in its registry.
 */
class Stage3DialTest extends ServerTestBase {

	private static final String A_PREFIX = "parley.irca";
	private static final String B_NAME = "irc.example.net";

	private static void await(BooleanSupplier condition) throws InterruptedException {
		for (int i = 0; i < 400 && !condition.getAsBoolean(); i++) {
			Thread.sleep(25);
		}
		assertTrue(condition.getAsBoolean(), "timed out");
	}

	private boolean compressA;
	private boolean compressB;
	private boolean protectA;
	private boolean protectB;

	private Path secret(Path dir, String password) throws IOException {
		Path f = dir.resolve("link.secret");
		Files.write(f, (password+"\n").getBytes(StandardCharsets.UTF_8));
		Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
		return f;
	}

	/** B is the server that is dialed; A, named hub.example.net, is set to dial it */
	private IrcServer[] pair(Path dir, String passwordA, boolean auto) throws IOException {
		return pair(dir, passwordA, auto, false);
	}

	/** With {@code tls} B takes TLS from the first byte, with the test certificate (for localhost), and A dials it so */
	private IrcServer[] pair(Path dir, String passwordA, boolean auto, boolean tls) throws IOException {
		Properties bSettings = new Properties();
		Properties bNode = nodeSettings();
		Properties aNode = nodeSettings();
		if( compressB ) {
			bSettings.setProperty("parley.irc.linkCompression", "true");
		}
		if( compressA ) {
			System.setProperty(A_PREFIX+".linkCompression", "true");
			setHere.add(A_PREFIX+".linkCompression");
		}
		if( protectB ) {
			bNode.setProperty(IrcNode.PROPERTY_NICK_DELAY, "60");
			bNode.setProperty(IrcNode.PROPERTY_FLOOD_PENALTY, "2s");
		}
		if( protectA ) {
			aNode.setProperty(IrcNode.PROPERTY_NICK_DELAY, "60");
			aNode.setProperty(IrcNode.PROPERTY_FLOOD_PENALTY, "2s");
		}
		if( tls ) {
			bSettings.setProperty("parley.irc.secure", "true");
			bSettings.setProperty("parley.irc.keyStoreName", "/test-keystore.p12");
			bSettings.setProperty("parley.irc.keyStoreType", "PKCS12");
			bSettings.setProperty("parley.irc.keyStorePassword", "changeit");
		}
		IrcServer b = start(new IrcNode(bNode), bSettings);
		String p = A_PREFIX+".";
		String link = p+"link."+B_NAME+".";
		System.setProperty(p+"links", B_NAME);
		System.setProperty(link+"host", tls ? "localhost" : "127.0.0.1");
		System.setProperty(link+"secure", Boolean.toString(tls));
		System.setProperty(link+"port", Integer.toString(b.getLocalPort()));
		System.setProperty(link+"password", "@file:"+secret(dir, passwordA));
		System.setProperty(link+"autoConnect", Boolean.toString(auto));
		System.setProperty(p+"linkRetry", "1");
		for (String n : new String[] { "links", "link."+B_NAME+".host", "link."+B_NAME+".secure", "link."+B_NAME+".port", "link."+B_NAME+".password",
				"link."+B_NAME+".autoConnect", "linkRetry" }) {
			setHere.add(p+n);
		}
		Properties settings = aNode;
		settings.setProperty(IrcNode.PROPERTY_NAME, HUB_NAME);
		IrcServer a = new IrcServer(A_PREFIX, 0);
		a.setUserRegistry(registry());
		a.setNode(new IrcNode(settings));
		servers.add(a);
		a.startAndWait(5000);
		return new IrcServer[] { a, b };
	}

	private TestClient oper(IrcServer s) throws IOException {
		TestClient c = register(s, "oper");
		c.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		c.readCommand("381");
		return c;
	}

	@Test
	void anOperatorConnectsAndTheTwoServersAreOne(@TempDir Path dir) throws IOException, InterruptedException {
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		IrcServer a = ab[0];
		IrcServer b = ab[1];
		TestClient bob = register(b, "bob");
		TestClient oper = oper(a);
		oper.send("CONNECT "+B_NAME);
		assertTrue(oper.readCommand("NOTICE").getLastParam().startsWith("Connecting to "));
		await(() -> a.getNode().findServer(B_NAME) != null && b.getNode().findServer(HUB_NAME) != null);
		await(() -> a.getNode().findUser("bob") instanceof RemoteUser);
		// a message crosses the link
		oper.send("PRIVMSG bob :hello over there");
		IrcMessage got = bob.readCommand("PRIVMSG");
		assertEquals("oper", got.getPrefix().getName());
		assertEquals("hello over there", got.getLastParam());
		// LINKS and STATS l
		oper.send("LINKS");
		IrcMessage first = oper.readCommand("364");
		assertEquals(HUB_NAME, first.getParam(2));
		assertEquals(B_NAME, oper.readCommand("364").getParam(2));
		oper.readCommand("365");
		oper.send("STATS l");
		IrcMessage info = oper.readCommand("211");
		assertEquals(B_NAME, info.getParam(1));
		oper.readCommand("219");
		// SQUIT breaks it, and the users of the other server go
		oper.send("SQUIT "+B_NAME+" :done");
		await(() -> a.getNode().findServer(B_NAME) == null && b.getNode().findServer(HUB_NAME) == null);
		await(() -> a.getNode().findUser("bob") == null);
	}

	private static javax.net.ssl.TrustManager[] trustTheTestCertificate() throws Exception {
		java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
		try (java.io.InputStream in = Stage3DialTest.class.getResourceAsStream("/test-keystore.p12")) {
			ks.load(in, "changeit".toCharArray());
		}
		javax.net.ssl.TrustManagerFactory f = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
		f.init(ks);
		return f.getTrustManagers();
	}

	@Test
	void aLinkOverTlsIsDialedAndMustBeTrusted(@TempDir Path dir) throws Exception {
		javax.net.ssl.TrustManager[] before = us.bringardner.parley.core.SecureBaseObject.getDefaultTrustManagers();
		us.bringardner.parley.core.SecureBaseObject.setDefaultTrustManagers(trustTheTestCertificate());
		try {
			IrcServer[] ab = pair(dir, HUB_PASSWORD, false, true);
			TestClient oper = oper(ab[0]);
			oper.send("CONNECT "+B_NAME);
			oper.readCommand("NOTICE");
			await(() -> ab[0].getNode().findServer(B_NAME) != null && ab[1].getNode().findServer(HUB_NAME) != null);
		} finally {
			us.bringardner.parley.core.SecureBaseObject.setDefaultTrustManagers(before);
		}
	}

	@Test
	void aLinkOverTlsToACertificateNobodyTrustsMakesNoLink(@TempDir Path dir) throws Exception {
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false, true);
		TestClient oper = oper(ab[0]);
		oper.send("CONNECT "+B_NAME);
		oper.readCommand("NOTICE");
		// the second NOTICE says it failed
		assertTrue(oper.readCommand("NOTICE").getLastParam().contains("failed"));
		assertNull(ab[0].getNode().findServer(B_NAME));
	}

	@Test
	void connectIsForOperatorsAndForServersThatAreSet(@TempDir Path dir) throws IOException {
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		TestClient alice = register(ab[0], "alice");
		alice.send("CONNECT "+B_NAME);
		alice.readCommand("481");
		alice.send("SQUIT "+B_NAME+" :x");
		alice.readCommand("481");
		TestClient oper = oper(ab[0]);
		oper.send("CONNECT nowhere.example.net");
		oper.readCommand("402");
		oper.send("CONNECT "+B_NAME+" 6667 other.example.net");
		oper.readCommand("402");
		oper.send("SQUIT "+B_NAME+" :not linked");
		oper.readCommand("402");
		assertNull(ab[0].getNode().findServer(B_NAME));
	}

	@Test
	void aWrongPasswordMakesNoLink(@TempDir Path dir) throws IOException, InterruptedException {
		IrcServer[] ab = pair(dir, "not-the-password", false);
		TestClient oper = oper(ab[0]);
		oper.send("CONNECT "+B_NAME);
		oper.readCommand("NOTICE");
		Thread.sleep(500);
		assertNull(ab[0].getNode().findServer(B_NAME));
		assertNull(ab[1].getNode().findServer(HUB_NAME));
		assertEquals(0, ab[0].getNode().getLinks().size());
	}

	@Test
	void autoConnectDialsAtStartAndAgainAfterTheLinkEnds(@TempDir Path dir) throws IOException, InterruptedException {
		IrcServer[] ab = pair(dir, HUB_PASSWORD, true);
		IrcServer a = ab[0];
		await(() -> a.getNode().findServer(B_NAME) != null);
		TestClient oper = oper(a);
		oper.send("SQUIT "+B_NAME+" :break it");
		await(() -> a.getNode().findServer(B_NAME) == null);
		// the retry is every second
		await(() -> a.getNode().findServer(B_NAME) != null);
		assertNotNull(ab[1].getNode().findServer(HUB_NAME));
		assertFalse(a.getNode().getLinks().isEmpty());
	}

	private static long near(long expected, long actual) {
		return Math.abs(expected-actual);
	}

	@Test
	void eachFailureInARowDoublesTheWaitUpToLinkRetryMax(@TempDir Path dir) throws IOException {
		System.setProperty(A_PREFIX+".linkRetryMax", "4");
		setHere.add(A_PREFIX+".linkRetryMax");
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		LinkDialer.Target t = ab[0].getDialer().find(B_NAME);
		long[] expected = { 1000, 2000, 4000, 4000, 4000 };
		for (long e : expected) {
			t.health.failed();
			long wait = ab[0].getDialer().nextDelay(t);
			assertTrue(near(e, wait) < 500, "wait "+wait+", expected about "+e);
		}
	}

	@Test
	void aLinkThatComesUpEndsTheFailures(@TempDir Path dir) throws IOException, InterruptedException {
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		LinkDialer.Target t = ab[0].getDialer().find(B_NAME);
		t.health.failed();
		t.health.failed();
		assertEquals(2, t.health.getConsecutiveFailures());
		TestClient oper = oper(ab[0]);
		oper.send("CONNECT "+B_NAME);
		oper.readCommand("NOTICE");
		await(() -> ab[0].getNode().findServer(B_NAME) != null);
		await(() -> t.health.getConsecutiveFailures() == 0);
		assertEquals(0, ab[0].getDialer().nextDelay(t));
	}

	@Test
	void aServerThatRefusesTheLinkCountsAsAFailureEachTime(@TempDir Path dir) throws IOException, InterruptedException {
		// the connection is made, then the server answers ERROR: that is no link, so the wait grows, and nothing else runs
		IrcServer[] ab = pair(dir, "not-the-password", true);
		LinkDialer.Target t = ab[0].getDialer().find(B_NAME);
		await(() -> t.health.getConsecutiveFailures() >= 3);
		assertNull(ab[0].getNode().findServer(B_NAME));
		assertNull(ab[1].getNode().findServer(HUB_NAME));
	}

	@Test
	void aLinkRetryMaxThatIsNotANumberStopsTheServer(@TempDir Path dir) throws IOException {
		String p = A_PREFIX+".";
		System.setProperty(p+"links", "x.example.net");
		System.setProperty(p+"link.x.example.net.host", "127.0.0.1");
		System.setProperty(p+"linkRetryMax", "soon");
		for (String n : new String[] { "links", "link.x.example.net.host", "linkRetryMax" }) {
			setHere.add(p+n);
		}
		IrcServer a = new IrcServer(A_PREFIX, 0);
		a.setUserRegistry(registry());
		a.setNode(new IrcNode(nodeSettings()));
		servers.add(a);
		IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> a.startAndWait(5000));
		assertTrue(e.getMessage().contains("linkRetryMax"), e.getMessage());
	}

	@Test
	void badSettingsStopTheServer(@TempDir Path dir) throws IOException {
		String p = A_PREFIX+".";
		System.setProperty(p+"links", "x.example.net");
		setHere.add(p+"links");
		IrcServer a = new IrcServer(A_PREFIX, 0);
		a.setUserRegistry(registry());
		a.setNode(new IrcNode(nodeSettings()));
		servers.add(a);
		IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> a.startAndWait(5000));
		assertNotNull(e);
	}

	private static boolean compressed(IrcServer s) {
		for (ClientSession c : s.getNode().getLinks()) {
			if( c.isCompressed() ) {
				return true;
			}
		}
		return false;
	}

	private void linkAndTalk(IrcServer a, IrcServer b) throws Exception {
		TestClient bob = register(b, "bob");
		TestClient alice = register(a, "alice");
		TestClient oper = oper(a);
		oper.send("CONNECT "+B_NAME);
		await(() -> a.getNode().findServer(B_NAME) != null && b.getNode().findServer(HUB_NAME) != null);
		await(() -> a.getNode().findUser("bob") instanceof RemoteUser && b.getNode().findUser("alice") instanceof RemoteUser);
		// messages both ways, a long one too
		bob.send("PRIVMSG alice :hello over the link");
		assertEquals("hello over the link", alice.readCommand("PRIVMSG").getLastParam());
		StringBuilder longText = new StringBuilder();
		for (int i = 0; i < 20; i++) {
			longText.append("word").append(i).append(' ');
		}
		for (int i = 0; i < 200; i++) {
			alice.send("PRIVMSG bob :"+longText+i);
		}
		for (int i = 0; i < 200; i++) {
			assertEquals(longText.toString()+i, bob.readCommand("PRIVMSG").getLastParam());
		}
	}

	@Test
	void aLinkBothServersWantCompressedIsCompressed(@TempDir Path dir) throws Exception {
		compressA = true;
		compressB = true;
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		linkAndTalk(ab[0], ab[1]);
		assertTrue(compressed(ab[0]));
		assertTrue(compressed(ab[1]));
	}

	@Test
	void aLinkOnlyOneServerWantsCompressedIsNot(@TempDir Path dir) throws Exception {
		compressA = true;
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		linkAndTalk(ab[0], ab[1]);
		assertFalse(compressed(ab[0]));
		assertFalse(compressed(ab[1]));
	}

	@Test
	void aLinkTheDialedServerWantsCompressedAndTheDialerDoesNotIsNot(@TempDir Path dir) throws Exception {
		compressB = true;
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		linkAndTalk(ab[0], ab[1]);
		assertFalse(compressed(ab[0]));
		assertFalse(compressed(ab[1]));
	}

	@Test
	void aServerWithTheProtectionsRequiresThemOfTheServerItLinksTo(@TempDir Path dir) throws Exception {
		protectA = true;
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		TestClient oper = oper(ab[0]);
		oper.send("CONNECT "+B_NAME);
		Thread.sleep(500);
		assertNull(ab[0].getNode().findServer(B_NAME));
		assertNull(ab[1].getNode().findServer(HUB_NAME));
	}

	@Test
	void serversThatBothHaveTheProtectionsLink(@TempDir Path dir) throws Exception {
		protectA = true;
		protectB = true;
		IrcServer[] ab = pair(dir, HUB_PASSWORD, false);
		TestClient oper = oper(ab[0]);
		oper.send("CONNECT "+B_NAME);
		await(() -> ab[0].getNode().findServer(B_NAME) != null && ab[1].getNode().findServer(HUB_NAME) != null);
	}
}
