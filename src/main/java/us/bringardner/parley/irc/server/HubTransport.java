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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;

import us.bringardner.parley.irc.protocol.IrcHubDecoder;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.io.compress.Compression;
import us.bringardner.parley.io.compress.StreamEncoder;
import us.bringardner.parley.net.server.LoginSession;
import us.bringardner.parley.net.server.AbstractEventProcessor;

/**
 * An {@link IrcTransport} on a connection the hub made. The hub has one deadline, but a session has two timers, so this
 * keeps them: the session's deadline and the time to see if the connection has been quiet. The connection gets the
 * earliest. IRC's flood control (RFC 2813 section 5.8) is the hub connection's message throttle.
 */
final class HubTransport implements IrcTransport {

	private final HubConnection connection;
	private final AbstractEventProcessor login;
	private final IrcHubDecoder decoder;
	// What is written from the start of compression is compressed; the lock keeps the order of what is written
	private final Object writeLock = new Object();
	private StreamEncoder encoder;
	private final Object lock = new Object();
	// epoch milliseconds, 0 = none
	private long sessionDeadline;
	private long idleCheckDue;

	/** @param login the connection's login state; null for a connection this server dialed, on which nobody logs in */
	HubTransport(HubConnection connection, AbstractEventProcessor login, IrcHubDecoder decoder) {
		this.connection = connection;
		this.login = login;
		this.decoder = decoder;
	}

	@Override
	public SocketAddress getRemoteAddress() {
		if( login != null ) {
			return login.getRemoteAddress();
		}
		try {
			return new InetSocketAddress(InetAddress.getByName(connection.getRemoteHost()), connection.getRemotePort());
		} catch (IOException e) {
			return InetSocketAddress.createUnresolved(connection.getRemoteHost(), connection.getRemotePort());
		}
	}

	@Override
	public void write(ByteBuffer data) throws IOException {
		synchronized (writeLock) {
			ByteBuffer out = encoder == null ? data : encoder.encode(data);
			byte[] bytes = new byte[out.remaining()];
			out.get(bytes);
			connection.write(bytes);
		}
	}

	@Override
	public long getPendingWriteBytes() {
		return connection.getPendingBytes();
	}

	@Override
	public void close() {
		connection.close();
	}

	@Override
	public void closeAfterFlush() {
		connection.closeAfterFlush();
	}

	@Override
	public void startCompression() throws IOException {
		synchronized (writeLock) {
			if( encoder != null ) {
				throw new IOException("The link is compressed already");
			}
			// the hub does not compress: what is written from here is deflated here, and what is read is inflated by the decoder
			encoder = Compression.DEFLATE.newEncoder(-1);
			decoder.startCompression();
		}
	}

	@Override
	public boolean isCompressed() {
		synchronized (writeLock) {
			return encoder != null;
		}
	}

	/** Free what the compression holds */
	void closeCompression() {
		synchronized (writeLock) {
			if( encoder != null ) {
				encoder.close();
			}
		}
		decoder.close();
	}

	@Override
	public void setInputThrottle(long penaltyMillis, long limitMillis) {
		connection.setInputThrottle(penaltyMillis, limitMillis);
	}

	@Override
	public void setDeadline(long millis) {
		synchronized (lock) {
			sessionDeadline = System.currentTimeMillis()+Math.max(1, millis);
			apply();
		}
	}

	@Override
	public void clearDeadline() {
		synchronized (lock) {
			sessionDeadline = 0;
			apply();
		}
	}

	@Override
	public LoginSession getLogin() {
		return login;
	}

	@Override
	public boolean isTlsRequiredButMissing() {
		return login != null && login.isRequireTls() && !connection.isSecure();
	}

	/** @return true if the session's deadline is due (it is cleared; the session sets the next) */
	boolean isSessionDue(long now) {
		synchronized (lock) {
			if( sessionDeadline == 0 || now < sessionDeadline ) {
				return false;
			}
			sessionDeadline = 0;
			apply();
			return true;
		}
	}

	/** Check at this time (epoch milliseconds) whether the connection has been quiet; 0 for never */
	void setIdleCheck(long at) {
		synchronized (lock) {
			idleCheckDue = at;
			apply();
		}
	}

	/** @return true if the idle check is due (it is cleared; set the next) */
	boolean isIdleCheckDue(long now) {
		synchronized (lock) {
			if( idleCheckDue == 0 || now < idleCheckDue ) {
				return false;
			}
			idleCheckDue = 0;
			apply();
			return true;
		}
	}

	// the connection's deadline is the earliest of the two; called with the lock held
	private void apply() {
		long at = 0;
		for (long due : new long[] {sessionDeadline, idleCheckDue}) {
			if( due != 0 && (at == 0 || due < at) ) {
				at = due;
			}
		}
		connection.setDeadline(at);
	}

	@Override
	public String toString() {
		return connection.toString();
	}
}
