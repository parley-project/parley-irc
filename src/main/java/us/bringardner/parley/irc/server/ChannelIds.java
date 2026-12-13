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

import us.bringardner.parley.irc.protocol.IrcSyntax;

/**
 * The channel ID of a safe channel, the five characters after its '!' (RFC 2811 section 5.2.1): the
 * Unix time in seconds, written in five characters of the base
 * {@value #ALPHABET}, where A is 0, Z is 25, 1 is 26, 9 is 34 and 0 is 35. It repeats every
 * {@value #PERIOD} seconds (about 700 days). Decision D65.
 *
 * @author Tony Bringardner
 */
public final class ChannelIds {

	/** RFC 2811 section 5.2.1's base, in order of value (A=0 through 0=35) */
	public static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890";
	/** 36 to the power of 5: the seconds after which an ID repeats */
	public static final long PERIOD = 60466176L;

	private ChannelIds() {
	}

	/**
	 * @param epochSeconds seconds since 00:00:00 GMT, January 1, 1970
	 * @return the five characters, most significant first
	 */
	public static String of(long epochSeconds) {
		long v = Math.floorMod(epochSeconds, PERIOD);
		char[] ret = new char[IrcSyntax.CHANNEL_ID_LENGTH];
		for (int i = ret.length-1; i >= 0; i--) {
			ret[i] = ALPHABET.charAt((int) (v % ALPHABET.length()));
			v /= ALPHABET.length();
		}
		return new String(ret);
	}
}
