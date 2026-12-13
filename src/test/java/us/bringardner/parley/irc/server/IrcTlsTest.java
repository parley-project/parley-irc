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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.client.IrcClient;
import us.bringardner.parley.irc.client.IrcListener;
import us.bringardner.parley.irc.protocol.Prefix;

/**
 * IRC over TLS (RFC 7194): a server with the framework's {@code secure} setting and a client with
 * {@code setSecure(true)}, using the test certificate (for localhost) of the test resources
 */
class IrcTlsTest extends ServerTestBase {

	private final List<IrcClient> made = new ArrayList<IrcClient>();

	@AfterEach
	void closeClients() {
		for (IrcClient c : made) {
			c.close();
		}
		made.clear();
	}

	private IrcServer secureServer() throws IOException {
		Properties p = new Properties();
		p.setProperty("parley.irc.secure", "true");
		p.setProperty("parley.irc.keyStoreName", "/test-keystore.p12");
		p.setProperty("parley.irc.keyStoreType", "PKCS12");
		p.setProperty("parley.irc.keyStorePassword", "changeit");
		return start(new IrcNode(nodeSettings()), p);
	}

	private static TrustManager[] trustTheTestCertificate() throws Exception {
		KeyStore ks = KeyStore.getInstance("PKCS12");
		try (InputStream in = IrcTlsTest.class.getResourceAsStream("/test-keystore.p12")) {
			ks.load(in, "changeit".toCharArray());
		}
		TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		f.init(ks);
		return f.getTrustManagers();
	}

	private IrcClient client(IrcServer s, String host, String nick, boolean trusting) throws Exception {
		IrcClient c = new IrcClient();
		made.add(c);
		c.setHost(host);
		c.setPort(s.getLocalPort());
		c.setSecure(true);
		c.setNick(nick);
		c.setRegistrationTimeout(5000);
		if( trusting ) {
			c.getNioClient().setTrustManagers(trustTheTestCertificate());
		}
		return c;
	}

	@Test
	void secureClientsChat() throws Exception {
		IrcServer s = secureServer();
		BlockingQueue<String> got = new LinkedBlockingQueue<String>();
		IrcClient a = client(s, "localhost", "alice", true);
		a.connect();
		IrcClient b = client(s, "localhost", "bob", true);
		b.addListener(new IrcListener() {
			@Override
			public void onPrivmsg(Prefix from, String target, String text) {
				got.add(from.getNickname()+": "+text);
			}
		});
		b.connect();
		assertTrue(a.isConnected());
		assertTrue(s.getNode().findUser("alice") != null);
		a.privmsg("bob", "over TLS");
		assertEquals("alice: over TLS", got.poll(5, TimeUnit.SECONDS));
	}

	@Test
	void theHostNameMustMatchTheCertificate() throws Exception {
		IrcServer s = secureServer();
		// the certificate is for localhost
		IrcClient bad = client(s, "127.0.0.1", "alice", true);
		assertThrows(IOException.class, () -> bad.connect());
		// with the check off, the same connection is made
		IrcClient ok = client(s, "127.0.0.1", "alice", true);
		ok.setVerifyHostname(false);
		ok.connect();
		assertTrue(ok.isConnected());
	}

	@Test
	void anUntrustedCertificateIsRefused() throws Exception {
		IrcServer s = secureServer();
		IrcClient c = client(s, "localhost", "alice", false);
		assertThrows(IOException.class, () -> c.connect());
		assertTrue(s.getNode().findUser("alice") == null);
	}

	@Test
	void aPlainClientGetsNowhereOnTheSecurePort() throws Exception {
		IrcServer s = secureServer();
		IrcClient c = client(s, "localhost", "alice", true);
		c.setSecure(false);
		c.setRegistrationTimeout(1500);
		assertThrows(IOException.class, () -> c.connect());
		assertTrue(s.getNode().findUser("alice") == null);
	}
}
