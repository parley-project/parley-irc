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

import java.util.Arrays;

import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.iam.permission.BasicParleyPermission;
import us.bringardner.parley.iam.permission.StandardPermissions;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.Numeric;
import us.bringardner.parley.irc.protocol.Prefix;
import us.bringardner.parley.net.server.LoginSession;

/**
 * The operator commands of stage 1 step (c) for one client (decision D48): OPER and KILL (RFC 2812
 * sections 3.1.4 and 3.7.1). WALLOPS, which operators send, is in {@link QueryCommands}.
 * <p>
 * OPER logs in against the user registry of the server the client is connected to: the name and
 * password are a {@link PasswordCredential}, and a principal that holds the standard permission
 * {@code admin} on the server as a whole becomes an operator (user mode o). The connection is
 * logged out again at once, so nothing else sees the principal.
 *
 * @author Tony Bringardner
 */
class OperatorCommands {

	private final ClientSession session;
	private final IrcNode node;

	OperatorCommands(ClientSession session, IrcNode node) {
		this.session = session;
		this.node = node;
	}

	private IrcUser me() {
		return session.getUser();
	}

	private void numeric(Numeric numeric, String... params) {
		session.numeric(numeric, params);
	}

	/** How {@link #adminLogin} ended */
	enum Login {
		/** Logged in, and the principal holds the permission asked for */
		ALLOWED,
		/** The registry refused the name or password (the framework counted a failure) */
		WRONG,
		/** Anything else: no such permission, or a registry that couldn't answer */
		DENIED,
		/** The port requires TLS and the connection has none: the password was not checked */
		TLS_REQUIRED
	}

	/**
	 * Log in against the user registry of the server the client is connected to and check for the
	 * standard {@code admin} permission on the server as a whole (decisions D48 and D50), then log
	 * out again. Shared by OPER and SERVICE.
	 */
	Login adminLogin(String name, String password, String command) {
		return login(name, password, StandardPermissions.ADMIN, command);
	}

	/**
	 * Log in against the user registry and check for a permission on the server as a whole, then
	 * log out again (decisions D48 and D73: OPER and SERVICE need {@code admin}, a server link
	 * needs {@link IrcNode#PERMISSION_LINK}).
	 */
	Login login(String name, String password, String permission, String command) {
		LoginSession c = session.getConnection().getLogin();
		if( c == null ) {
			// a connection this server dialed has no login: nobody logs in on it
			return Login.DENIED;
		}
		if( session.getConnection().isTlsRequiredButMissing() ) {
			return Login.TLS_REQUIRED;
		}
		PasswordCredential credential = new PasswordCredential(name, password.toCharArray(), c.getRequester());
		Login ret = Login.DENIED;
		try {
			AuthenticationResult result;
			try {
				result = c.authenticate(credential);
			} finally {
				credential.clear();
			}
			if( result.getStatus() == AuthenticationResult.Status.AUTHENTICATED ) {
				AuthorizationResult allowed = c.checkPermission(new BasicParleyPermission(permission, null), null);
				if( allowed != null && allowed.isAllowed() ) {
					ret = Login.ALLOWED;
				}
			} else if( result.getStatus() == AuthenticationResult.Status.REFUSED ) {
				ret = Login.WRONG;
			}
		} catch (RuntimeException e) {
			// No registry or one that failed: not a wrong password
			session.logDebug(command+" login of "+name+" failed: "+e);
		} finally {
			c.logout();
		}
		return ret;
	}

	/**
	 * RFC 2812 section 3.1.4: {@code OPER name password}. A wrong name or password is 464, as the
	 * framework counts it (the failure delay, and the connection is closed after too many); a right
	 * one without the {@code admin} permission, or a registry that can't answer, is 491.
	 */
	void oper(IrcMessage msg) {
		if( !session.needParams(msg, 2) ) {
			return;
		}
		IrcUser u = me();
		LoginSession c = session.getConnection().getLogin();
		Login login = adminLogin(msg.getParam(0), msg.getParam(1), "OPER");
		if( login == Login.ALLOWED ) {
			boolean changed = u.setMode('o');
			numeric(Numeric.RPL_YOUREOPER, "You are now an IRC operator");
			if( changed ) {
				session.send(IrcMessage.of(node.getPrefix(), "MODE", Arrays.asList(u.getNickname(), "+o")));
			}
		} else if( login == Login.WRONG ) {
			numeric(Numeric.ERR_PASSWDMISMATCH, "Password incorrect");
		} else if( login == Login.TLS_REQUIRED ) {
			numeric(Numeric.ERR_NOOPERHOST, "TLS is required to log in");
		} else {
			numeric(Numeric.ERR_NOOPERHOST, "No O-lines for your host");
		}
		if( c != null && c.isTooManyLoginFailures() ) {
			session.closeLink("Too many failed OPER attempts");
		}
	}

	// ------------------------------------------------------------------ REHASH, DIE, RESTART

	/**
	 * RFC 2812 section 4.1, for operators: read the message of the day again, then tell the host's rehash hook, if there
	 * is one, so it can read what else it keeps. The reply is 382. A MOTD that can't be read is reported with a NOTICE
	 * and the old one stays (decision D98).
	 */
	void rehash(IrcMessage msg) {
		if( !operatorOnly() ) {
			return;
		}
		IrcUser u = me();
		numeric(Numeric.RPL_REHASHING, IrcNode.SETTINGS_FILE, "Rehashing");
		node.wallopsFromHere(u.getNickname()+" is rehashing the server");
		try {
			node.reloadMotd();
		} catch (java.io.IOException e) {
			node.logWarn("REHASH by "+u.getNickname()+": the MOTD can't be read: "+e);
			session.send(IrcMessage.of(node.getPrefix(), "NOTICE", Arrays.asList(u.getNickname(), "The MOTD can't be read; the old one is kept")));
		}
		IrcServer.OperatorHook hook = session.getServer().getRehashHook();
		if( hook != null ) {
			run("REHASH", hook, u.getNickname());
		}
	}

	/** RFC 2812 section 4.2, for operators: the host's die hook decides; with none set it is an unknown command */
	void die(IrcMessage msg) {
		hooked(msg, "DIE", session.getServer().getDieHook(), "is shutting down the server");
	}

	/** RFC 2812 section 4.3, for operators: the host's restart hook decides; with none set it is an unknown command */
	void restart(IrcMessage msg) {
		hooked(msg, "RESTART", session.getServer().getRestartHook(), "is restarting the server");
	}

	private void hooked(IrcMessage msg, String command, IrcServer.OperatorHook hook, String text) {
		if( !operatorOnly() ) {
			return;
		}
		if( hook == null ) {
			session.unknown(command);
			return;
		}
		IrcUser u = me();
		node.wallopsFromHere(u.getNickname()+" "+text);
		run(command, hook, u.getNickname());
	}

	// 481 and false for a user who isn't an operator
	private boolean operatorOnly() {
		if( !me().isOperator() ) {
			numeric(Numeric.ERR_NOPRIVILEGES, "Permission Denied- You're not an IRC operator");
			return false;
		}
		return true;
	}

	// A hook runs on a thread of its own: it may stop this very server, which can't be done from the thread that is serving the connection
	private void run(String command, IrcServer.OperatorHook hook, String operator) {
		session.getServer().logInfo(command+" by "+operator);
		Thread t = new Thread(() -> {
			try {
				hook.run(operator);
			} catch (RuntimeException e) {
				session.getServer().logWarn(command+" hook failed: "+e);
			}
		}, "irc-"+command.toLowerCase(java.util.Locale.ROOT));
		t.setDaemon(true);
		t.start();
	}

	/**
	 * RFC 2812 section 3.7.1: {@code KILL nickname comment}, for operators. The user is told with a
	 * KILL message and an ERROR, their link is closed, and the others on their channels see QUIT
	 * with {@code Killed (operator (comment))}.
	 */
	void kill(IrcMessage msg) {
		if( !session.needParams(msg, 2) ) {
			return;
		}
		IrcUser u = me();
		if( !u.isOperator() ) {
			numeric(Numeric.ERR_NOPRIVILEGES, "Permission Denied- You're not an IRC operator");
			return;
		}
		String nick = msg.getParam(0);
		IrcUser target = node.findUser(nick);
		if( target == null ) {
			if( node.getCaseMapping().equals(nick, node.getName()) ) {
				numeric(Numeric.ERR_CANTKILLSERVER, "You can't kill a server!");
			} else {
				numeric(Numeric.ERR_NOSUCHNICK, nick, "No such nick/channel");
			}
			return;
		}
		String comment = msg.getParam(1);
		node.reserveNick(target.getNickname());
		IrcMessage kill = IrcMessage.of(u.getPrefix(), "KILL",
				Arrays.asList(target.getNickname(), node.getName()+"!"+u.getNickname()+" ("+comment+")"));
		if( target instanceof RemoteUser ) {
			// every server drops the user; its own server disconnects it (RFC 2813 section 5.6)
			node.dropRemoteUser((RemoteUser)target, "Killed ("+u.getNickname()+" ("+comment+"))");
			node.sendToLinks(kill.withPrefix(Prefix.server(u.getNickname())), null);
			return;
		}
		target.send(kill);
		target.getSession().closeLink("Killed ("+u.getNickname()+" ("+comment+"))");
	}

	private void notice(String text) {
		me().send(IrcMessage.of(node.getPrefix(), "NOTICE", Arrays.asList(me().getNickname(), text)));
	}

	/**
	 * RFC 2812 section 3.4.7: {@code CONNECT target server}, for operators. Here the target is the name of a server
	 * this one is set to dial (decision D76): the host and port are the settings', so an operator gives none, and a
	 * request for another server to connect is not supported. The operator is told by NOTICE; whether the other
	 * server accepts the link shows in LINKS.
	 */
	void connect(IrcMessage msg) {
		if( !session.needParams(msg, 1) ) {
			return;
		}
		if( !me().isOperator() ) {
			numeric(Numeric.ERR_NOPRIVILEGES, "Permission Denied- You're not an IRC operator");
			return;
		}
		String name = msg.getParam(0);
		if( msg.getParamCount() > 2 && !msg.getParam(2).isEmpty()
				&& !us.bringardner.parley.irc.protocol.Masks.matches(msg.getParam(2), node.getName(), node.getCaseMapping()) ) {
			// RFC 2812 section 3.4.7: the first server that matches is asked to make the attempt
			RemoteServer remote = node.findServerByMask(msg.getParam(2));
			if( remote == null ) {
				numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(2), "No such server");
				return;
			}
			remote.getLink().send(IrcMessage.of(Prefix.server(me().getNickname()), "CONNECT",
					Arrays.asList(name, msg.getParamCount() > 1 ? msg.getParam(1) : "0", msg.getParam(2))));
			notice("Connect request for "+name+" sent to "+remote.getName());
			return;
		}
		LinkDialer dialer = session.getServer().getDialer();
		if( dialer == null || dialer.find(name) == null ) {
			numeric(Numeric.ERR_NOSUCHSERVER, name, "No such server");
			return;
		}
		dial(session, name, this::notice);
	}

	/** Try the link {@code name}, as configured; what happens goes to {@code report} */
	static void dial(ClientSession session, String name, java.util.function.Consumer<String> report) {
		LinkDialer dialer = session.getServer().getDialer();
		LinkDialer.Target t = dialer == null ? null : dialer.find(name);
		if( t == null ) {
			report.accept("No such server: "+name);
			return;
		}
		try {
			report.accept("Connecting to "+t.name);
			dialer.connect(t.name).whenComplete((v, e) -> report.accept(e == null
					? "Connection to "+t.name+" opened: waiting for it to answer"
					: "Connection to "+t.name+" failed: "+(e.getCause() != null ? e.getCause() : e).getMessage()));
		} catch (java.io.IOException e) {
			report.accept("Connection to "+t.name+" failed: "+e.getMessage());
		}
	}

	void squit(IrcMessage msg) {
		if( !session.needParams(msg, 2) ) {
			return;
		}
		if( !me().isOperator() ) {
			numeric(Numeric.ERR_NOPRIVILEGES, "Permission Denied- You're not an IRC operator");
			return;
		}
		RemoteServer target = node.findServer(msg.getParam(0));
		if( target == null ) {
			numeric(Numeric.ERR_NOSUCHSERVER, msg.getParam(0), "No such server");
			return;
		}
		if( target.isPeer() ) {
			target.getLink().closeLink(msg.getParam(1));
			return;
		}
		// RFC 2812 section 3.1.8: sent on to the remote server, which breaks its link toward this one
		target.getLink().send(IrcMessage.of(Prefix.server(me().getNickname()), "SQUIT", Arrays.asList(target.getName(), msg.getParam(1))));
		notice("Disconnect request for "+target.getName()+" sent");
	}
}
