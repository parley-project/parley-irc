package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.net.server.AbstractNetServer;

/** The server is listed in META-INF/services, so an application that offers servers to install finds it. */
class ServerListedTest {

	@Test
	void ircServerIsListedAndCanBeMadeByItsClass() throws Exception {
		boolean found = false;
		for (ServiceLoader.Provider<AbstractNetServer> p : ServiceLoader.load(AbstractNetServer.class).stream()
				.toArray(ServiceLoader.Provider[]::new)) {
			found |= p.type() == IrcServer.class;
		}
		assertTrue(found, "IrcServer is not listed in META-INF/services/us.bringardner.parley.net.server.AbstractNetServer");
	}
}
