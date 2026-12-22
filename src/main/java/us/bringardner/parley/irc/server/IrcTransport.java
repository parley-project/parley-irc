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

import java.io.IOException;
import java.net.SocketAddress;
import java.nio.ByteBuffer;

import us.bringardner.parley.net.server.LoginSession;

/**
 * What a {@link ClientSession} needs from its connection, so one session class serves both the connections the hub gives
 * the server ({@link HubTransport}) and the links it dials (a {@link HubTransport} too, without a login).
 * Times are milliseconds from now.
 */
interface IrcTransport {

	SocketAddress getRemoteAddress();

	void write(ByteBuffer data) throws IOException;

	long getPendingWriteBytes();

	void close();

	void closeAfterFlush();

	/** From here on what is sent and what is received is compressed (DEFLATE) */
	void startCompression() throws IOException;

	boolean isCompressed();

	/** @param penaltyMillis 0 or less turns the throttle off (see HubConnection.setInputThrottle(long, long)) */
	void setInputThrottle(long penaltyMillis, long limitMillis);

	/** @param millis from now; the session's timers */
	void setDeadline(long millis);

	void clearDeadline();

	/** @return the connection's login state: OPER and SERVICE log in on it, a wrong PASS is refused on it; null for a connection this server dialed */
	LoginSession getLogin();

	/** @return true if a password must be refused here: the client's port requires TLS and the connection has none */
	boolean isTlsRequiredButMissing();
}
