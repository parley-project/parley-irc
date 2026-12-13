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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.net.server.KnownSettings;
import us.bringardner.parley.net.server.ServerMain;

/** The service entry point and the module's list of settings (step (e)) */
class IrcMainTest extends ServerTestBase {

	private final List<String> set = new ArrayList<String>();

	private void property(String name, String value) {
		System.setProperty(name, value);
		set.add(name);
	}

	@AfterEach
	void clear() {
		for (String n : set) {
			System.clearProperty(n);
		}
		set.clear();
	}

	@Test
	void theSettingsListHasEveryNameTheCodeReads() throws IOException {
		KnownSettings k = KnownSettings.load();
		assertTrue(k.isKnown("parley.irc.numeric005"));
		assertTrue(k.isKnown("parley.ircs.password"));
		// the framework's names under our prefixes
		assertTrue(k.isKnown("parley.irc.maxConnections"));
		assertTrue(k.isKnown("parley.ircs.keyStoreName"));
		assertFalse(k.isKnown("parley.irc.numeric05"));
		assertEquals(List.of(), k.undeclared(KnownSettings.settingConstants(IrcServer.class)));
		assertEquals(List.of(), k.undeclared(KnownSettings.settingConstants(IrcMain.class)));
	}

	/** Every name a running server reads is in the list */
	@Test
	void aRunningServersSettingsAreListed() throws Exception {
		KnownSettings k = KnownSettings.load();
		KnownSettings.RecordingProperties recording = new KnownSettings.RecordingProperties();
		java.util.Properties saved = System.getProperties();
		recording.putAll(saved);
		System.setProperties(recording);
		try {
			IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
			try (Socket c = new Socket("127.0.0.1", s.getLocalPort())) {
				c.getOutputStream().write("NICK a\r\nUSER a 0 * :a\r\n".getBytes(StandardCharsets.US_ASCII));
				Thread.sleep(300);
			}
		} finally {
			System.setProperties(saved);
		}
		List<String> asked = new ArrayList<String>(recording.asked());
		asked.removeIf(n -> !n.startsWith("parley."));
		assertTrue(asked.contains("parley.irc.maxConnections"), asked.toString());
		assertEquals(List.of(), k.undeclared(asked));
	}

	/** Both servers are made, as Pop3Server.main makes POP3 and POP3S; the launcher decides which run */
	@Test
	void bothServersAreMade() {
		List<IrcServer> servers = IrcMain.servers();
		assertEquals(2, servers.size());
		assertFalse(servers.get(0).isSecure());
		assertEquals(IrcServer.DEFAULT_PORT, servers.get(0).getPort());
		assertEquals(IrcMain.TLS_PREFIX, servers.get(1).getPropertyPrefix());
		assertTrue(servers.get(1).isSecure());
		assertEquals(IrcMain.TLS_PORT, servers.get(1).getPort());
		assertEquals("IRC server", IrcMain.services().get(0).name());
		assertEquals("IRC server (TLS)", IrcMain.services().get(1).name());
	}

	/** With its key store the TLS server runs, secure */
	@Test
	void theTlsServerRunsWithItsKeyStore() throws Exception {
		property("parley.ircs.keyStoreName", "/test-keystore.p12");
		property("parley.ircs.keyStoreType", "PKCS12");
		property("parley.ircs.keyStorePassword", "changeit");
		IrcServer tls = IrcMain.servers().get(1);
		tls.setPort(0);
		tls.setUserRegistry(registry());
		tls.setNode(new IrcNode(nodeSettings()));
		try {
			ServerMain.Service service = ServerMain.service(tls, "IRC server (TLS)");
			service.startAndWait(5000);
			assertTrue(service.port() > 0);
			assertTrue(tls.isSecure());
			service.stop(1000);
		} finally {
			tls.stop(1000, false);
		}
	}

	/** A server that can't start still fails */
	@Test
	void aServerThatCantStartStillFails() throws InterruptedException {
		IrcServer s = new IrcServer(IrcServer.PROPERTY_PREFIX, 0); // no user registry (D48)
		try {
			s.startAndWait(5000);
			org.junit.jupiter.api.Assertions.fail("no registry: it must not start");
		} catch (IOException e) {
			assertTrue(e.getMessage().contains("user registry"), e.getMessage());
		}
	}

	/** The port setting is read when the server starts, so a settings file can give it */
	@Test
	void thePortCanComeFromTheServersSettingsFile(@TempDir Path dir) throws IOException {
		int port;
		try (ServerSocket free = new ServerSocket(0)) {
			port = free.getLocalPort();
		}
		File file = new File(dir.toFile(), "irc.properties");
		Files.write(file.toPath(), ("parley.irc.port="+port+"\n").getBytes(StandardCharsets.US_ASCII));
		Properties settings = new Properties();
		settings.setProperty("parley.irc.configFile", file.getAbsolutePath());
		try {
			IrcServer s = start(new IrcNode(nodeSettings()), settings);
			assertEquals(port, s.getLocalPort());
		} finally {
			// what a settings file holds is kept for every later server: forget it
			us.bringardner.parley.core.BaseObject.clearSettings();
		}
	}
}
