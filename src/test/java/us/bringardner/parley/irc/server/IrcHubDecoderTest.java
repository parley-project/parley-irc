/**
 * Copyright 1998-2026 Tony Bringardner
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *
 *	@author Tony Bringardner
 */
package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.hub.HubFrame;

/** What the hub is given of an IRC connection's bytes: whole lines, and the bytes the line decoder drops */
class IrcHubDecoderTest {

	private static byte[] bytes(String s) {
		return s.getBytes(StandardCharsets.ISO_8859_1);
	}

	private static String text(HubFrame f) {
		ByteBuffer b = (ByteBuffer)f.getMessage();
		byte[] a = new byte[b.remaining()];
		b.get(a);
		return new String(a, StandardCharsets.ISO_8859_1);
	}

	@Test
	void aLineIsAFrameAndItsEndIsConsumed() {
		IrcHubDecoder d = new IrcHubDecoder();
		byte[] in = bytes("NICK a\r\nUSER b");
		HubFrame f = d.decode(in, in.length);
		assertEquals("NICK a", text(f));
		assertEquals(8, f.getConsumed());
	}

	@Test
	void halfALineIsNotAFrame() {
		IrcHubDecoder d = new IrcHubDecoder();
		byte[] in = bytes("PING irc.ex");
		assertNull(d.decode(in, in.length));
	}

	@Test
	void crAloneEndsALineAndAFollowingLfBelongsToIt() {
		IrcHubDecoder d = new IrcHubDecoder();
		byte[] one = bytes("A\r");
		HubFrame f = d.decode(one, one.length);
		assertEquals("A", text(f));
		assertEquals(2, f.getConsumed());
		// the hub gives what is left of the input: the LF that follows is dropped, then the next line is found
		byte[] two = bytes("\nB\n");
		HubFrame g = d.decode(two, two.length);
		assertEquals("B", text(g));
		assertEquals(3, g.getConsumed());
	}

	@Test
	void emptyLinesUseUpBytesWithoutAMessage() {
		IrcHubDecoder d = new IrcHubDecoder();
		byte[] in = bytes("\r\n\r\n");
		HubFrame f = d.decode(in, in.length);
		assertSame(IrcHubDecoder.SKIPPED, f.getMessage());
		assertEquals(4, f.getConsumed());
	}

	@Test
	void aLineThatIsTooLongIsCutAndTheRestDropped() {
		IrcHubDecoder d = new IrcHubDecoder();
		StringBuilder big = new StringBuilder("PRIVMSG #p :");
		while( big.length() < 2000 ) {
			big.append('x');
		}
		byte[] first = bytes(big.toString());
		HubFrame dropped = d.decode(first, first.length);
		assertNotNull(dropped);
		assertSame(IrcHubDecoder.SKIPPED, dropped.getMessage());
		// the end of the line comes later: what was cut is the frame, and the next line is whole
		byte[] rest = bytes("xxx\r\nQUIT\r\n");
		HubFrame cut = d.decode(rest, rest.length);
		assertEquals(IrcMessageLimit.MAX, text(cut).length());
	}

	/** The longest line, as the protocol package says */
	private static final class IrcMessageLimit {
		static final int MAX = us.bringardner.parley.irc.protocol.IrcMessage.MAX_LINE_BYTES;
	}
}
