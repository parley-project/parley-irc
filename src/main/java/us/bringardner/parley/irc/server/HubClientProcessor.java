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
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.net.server.ParleySession;

/**
 * A client or link the hub gave the server: passes the hub's events to a {@link ClientSession}, and does what the hub
 * doesn't, the flood control by messages. A message that has to wait is kept (one at a time: reading is paused until it goes).
 */
final class HubClientProcessor implements HubProcessor {

	private final ClientSession session;
	private final HubTransport transport;
	private final IrcHubDecoder decoder;
	// the messages not handled yet, the first being the one the throttle made wait; touched only by the hub's events, which never overlap
	private final java.util.ArrayDeque<ByteBuffer> waiting = new java.util.ArrayDeque<ByteBuffer>();

	// For a connection this server dialed: what the dial reports, and whether it is told when the other side first speaks
	// (a TLS handshake has then gone through) instead of when the connection is made
	private final CompletableFuture<Void> dialed;
	private final boolean awaitFirstMessage;

	/** The processor of a client or link that came in on a listener */
	HubClientProcessor(ClientSession session, HubConnection connection, ParleySession login, IrcHubDecoder decoder) {
		this.session = session;
		this.decoder = decoder;
		this.transport = new HubTransport(connection, login, decoder);
		this.dialed = null;
		this.awaitFirstMessage = false;
	}

	/**
	 * The processor of a link this server dialed
	 *
	 * @param dialed completed when the other server is there (when it first speaks if the link is secure, as then it has passed
	 * the TLS handshake), or when the connection ends before that, with why
	 */
	HubClientProcessor(ClientSession session, HubConnection connection, IrcHubDecoder decoder, CompletableFuture<Void> dialed, boolean secure) {
		this.session = session;
		this.decoder = decoder;
		this.transport = new HubTransport(connection, null, decoder);
		this.dialed = dialed;
		this.awaitFirstMessage = secure;
	}

	@Override
	public void onConnect(HubConnection connection) {
		run(connection, () -> {
			session.opened(transport);
			transport.setIdleCheck(System.currentTimeMillis()+session.getNode().getPingInterval());
			if( dialed != null && !awaitFirstMessage ) {
				dialed.complete(null);
			}
		});
	}

	@Override
	public void onMessage(HubConnection connection, Object message) {
		if( message == IrcHubDecoder.SKIPPED ) {
			return;
		}
		if( dialed != null ) {
			dialed.complete(null);
		}
		waiting.add((ByteBuffer)message);
		pump(connection);
	}

	// Handle the waiting messages while the throttle lets them go; when none is left, take what the inflater still has
	private void pump(HubConnection connection) {
		for (;;) {
			ByteBuffer frame = waiting.peek();
			if( frame == null ) {
				frame = decoder.drain();
				if( frame == null ) {
					return;
				}
				waiting.add(frame);
				continue;
			}
			long wait = transport.admit(System.currentTimeMillis());
			if( wait > 0 ) {
				transport.hold(wait);
				return;
			}
			waiting.poll();
			ByteBuffer line = frame;
			run(connection, () -> session.received(line));
		}
	}

	@Override
	public void onIdle(HubConnection connection) {
		run(connection, session::idle);
	}

	@Override
	public void onDeadline(HubConnection connection) {
		long now = System.currentTimeMillis();
		if( transport.isHoldOver(now) ) {
			pump(connection);
		}
		if( transport.isSessionDue(now) ) {
			run(connection, session::deadline);
		}
		if( transport.isIdleCheckDue(now) ) {
			checkIdle(connection, now);
		}
	}

	// The node's pingInterval of quiet is when the session asks whether the client is there; the check is then made again
	private void checkIdle(HubConnection connection, long now) {
		IrcNode node = session.getNode();
		if( node == null || !connection.isOpen() ) {
			return;
		}
		long interval = node.getPingInterval();
		long due = connection.getLastActivity()+interval;
		if( due <= now ) {
			run(connection, session::idle);
			due = now+interval;
		}
		transport.setIdleCheck(due);
	}

	@Override
	public void onError(HubConnection connection, Throwable error) {
		session.failed(connection, error);
		if( dialed != null ) {
			dialed.completeExceptionally(error);
		}
		// the hub leaves a connection open after an error; the Nio server closed it
		connection.close();
	}

	@Override
	public void onClose(HubConnection connection) {
		waiting.clear();
		transport.closeCompression();
		if( dialed != null ) {
			dialed.completeExceptionally(new IOException("The connection ended before the server answered"));
		}
		session.closed();
	}

	// a handler that throws goes to onError, as it did on the Nio server
	private void run(HubConnection connection, ClientSession.Action action) {
		try {
			action.run();
		} catch (Exception e) {
			onError(connection, e);
		}
	}
}
