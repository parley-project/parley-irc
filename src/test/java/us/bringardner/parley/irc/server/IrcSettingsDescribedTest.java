package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.setting.SettingType;

/** An application that asks an IrcServer for its settings gets the IRC ones with the ones every Parley server has. */
class IrcSettingsDescribedTest {

	private final IrcServer server = new IrcServer(IrcServer.PROPERTY_PREFIX, 0);

	private SettingDescriptor describe(String key) {
		for (SettingDescriptor d : server.getSettingDescriptors()) {
			if( d.getKey().equals(key) ) {
				return d;
			}
		}
		return null;
	}

	private List<SettingProblem> check(String key, String value) {
		Map<String, String> m = new HashMap<String, String>();
		m.put(server.propertyName(key), value);
		return server.validateSettings(m);
	}

	@Test
	void theIrcSettingsAreDescribedAlongsideTheFrameworksOnes() {
		String[] mine = { IrcServer.PROPERTY_PASSWORD, IrcServer.PROPERTY_NUMERIC_005, IrcServer.PROPERTY_LINKS,
				IrcServer.PROPERTY_LINK_RETRY, IrcServer.PROPERTY_LINK_RETRY_MAX, IrcServer.PROPERTY_LINK_COMPRESSION };
		for (String key : mine) {
			SettingDescriptor d = describe(key);
			assertNotNull(d, key+" is described");
			assertNotNull(d.getLabel(), key+" has a label");
			assertFalse(d.getDescription() == null || d.getDescription().isEmpty(), key+" has a description");
		}
		assertNotNull(describe("port"), "and the settings every Parley server has");
		assertNotNull(describe("maxConnections"), "and the settings every Parley server has");
		assertEquals(SettingType.SECRET, describe(IrcServer.PROPERTY_PASSWORD).getType());
		assertEquals(SettingType.CHOICE, describe(IrcServer.PROPERTY_NUMERIC_005).getType());
		assertEquals(List.of("isupport", "bounce"), describe(IrcServer.PROPERTY_NUMERIC_005).getAllowed());
		assertEquals("30", describe(IrcServer.PROPERTY_LINK_RETRY).getDefaultValue());
		assertEquals("600", describe(IrcServer.PROPERTY_LINK_RETRY_MAX).getDefaultValue());
		assertEquals("false", describe(IrcServer.PROPERTY_LINK_COMPRESSION).getDefaultValue());
	}

	@Test
	void aServerThatWasNotGivenThemHasTheDefaults() {
		assertEquals("isupport", describe(IrcServer.PROPERTY_NUMERIC_005).currentValue());
		assertEquals("30", describe(IrcServer.PROPERTY_LINK_RETRY).currentValue());
		assertEquals("", describe(IrcServer.PROPERTY_PASSWORD).currentValue());
		assertEquals("", describe(IrcServer.PROPERTY_LINKS).currentValue());
	}

	@Test
	void whatAnApplicationGivesIsWhatTheServerUses() {
		Map<String, String> m = new HashMap<String, String>();
		m.put(server.propertyName(IrcServer.PROPERTY_NUMERIC_005), "bounce");
		m.put(server.propertyName(IrcServer.PROPERTY_LINK_RETRY), "45");
		m.put(server.propertyName(IrcServer.PROPERTY_LINKS), "irc2.example, irc3.example");
		m.put(server.propertyName(IrcServer.PROPERTY_LINK_COMPRESSION), "true");
		assertTrue(server.validateSettings(m).isEmpty());
		server.applySettings(m);
		assertEquals("bounce", server.setting(IrcServer.PROPERTY_NUMERIC_005, "isupport"));
		assertEquals("45", server.setting(IrcServer.PROPERTY_LINK_RETRY, "30"));
		assertEquals("irc2.example, irc3.example", server.setting(IrcServer.PROPERTY_LINKS, null));
		assertEquals("true", server.setting(IrcServer.PROPERTY_LINK_COMPRESSION, "false"));
		assertEquals("bounce", describe(IrcServer.PROPERTY_NUMERIC_005).currentValue());
	}

	@Test
	void theServerRefusesWhatItCanNotUse() {
		assertEquals(1, check(IrcServer.PROPERTY_NUMERIC_005, "both").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_RETRY, "soon").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_RETRY, "0").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_RETRY_MAX, "-5").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_COMPRESSION, "maybe").size());
		// a password is a reference, never the password
		assertEquals(1, check(IrcServer.PROPERTY_PASSWORD, "hunter2").size());
		assertTrue(check(IrcServer.PROPERTY_PASSWORD, "@env:IRC_PASSWORD").isEmpty());
		assertTrue(check(IrcServer.PROPERTY_PASSWORD, "").isEmpty());
		// the links are server names
		assertEquals(1, check(IrcServer.PROPERTY_LINKS, "good.example,not a name").size());
		assertTrue(check(IrcServer.PROPERTY_LINKS, "irc2.example").isEmpty());
		assertTrue(check(IrcServer.PROPERTY_LINKS, "").isEmpty());
	}
}
