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
package us.bringardner.parley.irc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

/** How the client cuts a long line into messages */
class CutTest {

	@Test
	void aShortLineIsOnePiece() {
		assertEquals(java.util.Arrays.asList("hello"), IrcClient.cut("hello"));
		assertTrue(IrcClient.cut("").isEmpty());
	}

	@Test
	void pieceNeverPassTheLimitAndKeepEveryCharacter() {
		StringBuilder text = new StringBuilder();
		// two-byte characters and a surrogate pair (four bytes), so a cut could fall inside one
		for (int i = 0; i < 400; i++) {
			text.append(i%7 == 0 ? "\uD83D\uDE00" : "\u00e9");
		}
		List<String> parts = IrcClient.cut(text.toString());
		assertTrue(parts.size() > 1);
		StringBuilder back = new StringBuilder();
		for (String p : parts) {
			assertTrue(p.getBytes(StandardCharsets.UTF_8).length <= IrcClient.MAX_TEXT_BYTES, "piece of "+p.getBytes(StandardCharsets.UTF_8).length);
			back.append(p);
		}
		assertEquals(text.toString(), back.toString());
	}
}
