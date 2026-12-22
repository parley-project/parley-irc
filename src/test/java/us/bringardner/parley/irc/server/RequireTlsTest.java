package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.server.ParleyListener;

/** A port that requires TLS takes no password in the clear: OPER, SERVICE, a linking server and the server's own password. */
class RequireTlsTest extends ServerTestBase {

	private IrcServer server(String password) throws IOException {
		Properties p = new Properties();
		p.setProperty("parley.irc.keyStoreName", "/test-keystore.p12");
		p.setProperty("parley.irc.keyStoreType", "PKCS12");
		p.setProperty("parley.irc.keyStorePassword", "changeit");
		p.setProperty("parley.irc.listeners", "name=strict,port=0,requireTls=true");
		if( password != null ) {
			// made readable by its owner only, as a password file has to be
			java.io.File secret = java.nio.file.Files.createTempFile("ircpass", null).toFile();
			secret.deleteOnExit();
			java.nio.file.Files.write(secret.toPath(), password.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			p.setProperty("parley.irc." + IrcServer.PROPERTY_PASSWORD, "@file:"+secret.getAbsolutePath());
		}
		return start(new IrcNode(nodeSettings()), p);
	}

	private TestClient strict(IrcServer s) throws IOException {
		for (ParleyListener l : s.getListeners()) {
			if( l.getName().equals("strict") ) {
				TestClient c = new TestClient(l.getLocalPort());
				clients.add(c);
				return c;
			}
		}
		throw new AssertionError("no port named strict");
	}

	private static void register(TestClient c, String nick) throws IOException {
		c.send("NICK "+nick);
		c.send("USER "+nick+" 0 * :Test");
		c.readUntil(m -> m.is("376") || m.is("422"));
	}

	@Test
	void operAndServiceAndLinkAreRefused() throws Exception {
		IrcServer s = server(null);
		TestClient c = strict(s);
		register(c, "alice");
		c.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		assertTrue(c.readCommand("491").toString().contains("TLS is required"));

		TestClient service = strict(s);
		service.send("PASS "+OPER_PASSWORD);
		service.send("SERVICE "+OPER_NAME+" * * 0 0 :a service");
		assertTrue(service.readCommand("492").toString().contains("TLS is required"));

		TestClient link = strict(s);
		link.send("PASS "+HUB_PASSWORD+" 0210010000 IRC|");
		link.send("SERVER "+HUB_NAME+" 1 1 :a hub");
		assertTrue(link.readCommand("ERROR").toString().contains("TLS is required"));

		// the server's own port doesn't require TLS
		TestClient main = connect(s);
		register(main, "bob");
		main.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		main.readCommand("381");
	}

	@Test
	void theServersPasswordIsRefused() throws Exception {
		IrcServer s = server("letmein");
		TestClient c = strict(s);
		c.send("PASS letmein");
		c.send("NICK alice");
		c.send("USER alice 0 * :Test");
		assertTrue(c.readCommand("464").toString().contains("TLS is required"));
		assertTrue(c.closedByServer());

		TestClient main = connect(s);
		main.send("PASS letmein");
		register(main, "bob");
	}
}
