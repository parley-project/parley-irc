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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import us.bringardner.parley.irc.protocol.IrcFormatException;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.IrcSyntax;
import us.bringardner.parley.irc.protocol.Prefix;

/**
 * {@code pirc}, a line oriented terminal IRC client on {@link IrcClient}. What it prints is what
 * the server sends, one line each; what is typed is a command starting with '/', or text for the
 * current target (the last channel joined, or what {@code /query} named).
 * <pre>
 * pirc [-s] [-p port] [-n nick] [-u user] [-r realname] [-w password] [-j #chan,#chan] [--no-verify] host
 * </pre>
 * Commands: /join /part /msg /me /notice /nick /query /topic /names /list /who /whois /away
 * /invite /kick /mode /oper /quit /raw /help. Anything else is sent to the server as it is.
 *
 * @author Tony Bringardner
 */
public class Pirc {

	private static final String HELP = String.join("\n",
			"/join #chan [key]   /part [#chan] [reason]   /msg target text   /me text   /notice target text",
			"/nick name   /query target   /topic [text]   /names [#chan]   /list   /who mask   /whois nick",
			"/away [text]   /invite nick #chan   /kick nick [reason]   /mode target [modes]   /oper name password",
			"/quit [reason]   /raw line   /help; text without a '/' goes to the current target");

	private final BufferedReader in;
	private final PrintStream out;
	private final IrcClient client = new IrcClient();
	private volatile String target;
	private volatile boolean ended;

	/**
	 * @param in where the commands and text are read from
	 * @param out where everything is printed
	 */
	public Pirc(Reader in, PrintStream out) {
		this.in = in instanceof BufferedReader ? (BufferedReader)in : new BufferedReader(in);
		this.out = out;
	}

	public static void main(String[] args) throws IOException {
		Pirc pirc = new Pirc(new InputStreamReader(System.in, StandardCharsets.UTF_8), System.out);
		System.exit(pirc.run(args));
	}

	/** @return the exit code: 0 when the session ended normally, 1 for bad arguments, 2 if it couldn't connect */
	public int run(String... args) throws IOException {
		List<String> join = new ArrayList<String>();
		String host = null;
		String nick = System.getProperty("user.name", "pirc").replaceAll("[^A-Za-z0-9_\\-\\[\\]\\\\`^{}|]", "");
		try {
			for (int i = 0; i < args.length; i++) {
				switch (args[i]) {
					case "-s": client.setSecure(true); break;
					case "-p": client.setPort(Integer.parseInt(args[++i])); break;
					case "-n": nick = args[++i]; break;
					case "-u": client.setUser(args[++i]); break;
					case "-r": client.setRealName(args[++i]); break;
					case "-w": client.setPassword(args[++i]); break;
					case "-j": join.addAll(java.util.Arrays.asList(args[++i].split(","))); break;
					case "--no-verify": client.setVerifyHostname(false); break;
					default:
						if( args[i].startsWith("-") || host != null ) {
							throw new IllegalArgumentException("unknown argument "+args[i]);
						}
						host = args[i];
				}
			}
			if( host == null ) {
				throw new IllegalArgumentException("no host given");
			}
		} catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
			out.println("pirc: "+e.getMessage());
			out.println("usage: pirc [-s] [-p port] [-n nick] [-u user] [-r realname] [-w password] [-j #chan,#chan] [--no-verify] host");
			return 1;
		}
		if( nick.isEmpty() ) {
			nick = "pirc";
		}
		client.setHost(host);
		client.setNick(nick);
		client.addListener(new Printer());
		try {
			client.connect();
		} catch (IOException e) {
			out.println("pirc: can't connect to "+host+": "+e.getMessage());
			client.close();
			return 2;
		}
		try {
			for (String channel : join) {
				if( !channel.isEmpty() ) {
					command("/join "+channel);
				}
			}
			String line;
			while( !ended && (line = in.readLine()) != null ) {
				if( !line.isEmpty() ) {
					command(line);
				}
			}
			if( !ended ) {
				client.quit("Client closing");
			}
		} finally {
			client.close();
		}
		return 0;
	}

	/** Run one line typed by the user */
	void command(String line) {
		try {
			if( !line.startsWith("/") ) {
				say(line);
				return;
			}
			String[] parts = line.substring(1).split(" +", 2);
			String cmd = parts[0].toLowerCase(Locale.ROOT);
			String rest = parts.length > 1 ? parts[1] : "";
			switch (cmd) {
				case "join": {
					String[] a = rest.split(" +");
					if( a[0].isEmpty() ) {
						out.println("usage: /join #channel [key]");
					} else {
						if( a.length > 1 ) {
							client.join(a[0], a[1]);
						} else {
							client.join(a[0]);
						}
						target = a[0];
					}
					break;
				}
				case "part": {
					String[] a = rest.split(" +", 2);
					boolean named = !a[0].isEmpty() && IrcSyntax.looksLikeChannel(a[0]);
					String channel = named ? a[0] : target;
					String reason = named ? (a.length > 1 ? a[1] : "") : rest;
					if( channel == null ) {
						out.println("usage: /part [#channel] [reason]");
					} else {
						client.part(channel, reason);
					}
					break;
				}
				case "msg":
				case "notice": {
					String[] a = rest.split(" +", 2);
					if( a.length < 2 || a[0].isEmpty() ) {
						out.println("usage: /"+cmd+" target text");
					} else if( cmd.equals("msg") ) {
						client.privmsg(a[0], a[1]);
						out.println("-> "+a[0]+": "+a[1]);
					} else {
						client.notice(a[0], a[1]);
					}
					break;
				}
				case "me":
					if( target == null || rest.isEmpty() ) {
						out.println("usage: /me text (to the current target)");
					} else {
						client.action(target, rest);
						out.println("["+target+"] * "+client.getNick()+" "+rest);
					}
					break;
				case "query":
					target = rest.isEmpty() ? null : rest;
					out.println(target == null ? "no current target" : "talking to "+target);
					break;
				case "nick":
					if( rest.isEmpty() ) {
						out.println("usage: /nick name");
					} else {
						client.nick(rest);
					}
					break;
				case "topic": {
					if( target == null ) {
						out.println("no current channel");
					} else {
						client.topic(target, rest.isEmpty() ? null : rest);
					}
					break;
				}
				case "names":
					client.names(rest.isEmpty() ? target : rest);
					break;
				case "list":
					client.list();
					break;
				case "who":
					client.who(rest.isEmpty() ? "*" : rest);
					break;
				case "whois":
					if( rest.isEmpty() ) {
						out.println("usage: /whois nick");
					} else {
						client.whois(rest);
					}
					break;
				case "away":
					client.away(rest);
					break;
				case "invite": {
					String[] a = rest.split(" +");
					if( a.length < 2 ) {
						out.println("usage: /invite nick #channel");
					} else {
						client.invite(a[0], a[1]);
					}
					break;
				}
				case "kick": {
					String[] a = rest.split(" +", 2);
					if( target == null || a[0].isEmpty() ) {
						out.println("usage: /kick nick [reason] (on the current channel)");
					} else {
						client.kick(target, a[0], a.length > 1 ? a[1] : "");
					}
					break;
				}
				case "mode":
					if( rest.isEmpty() ) {
						out.println("usage: /mode target [modes]");
					} else {
						client.raw("MODE "+rest);
					}
					break;
				case "oper": {
					String[] a = rest.split(" +");
					if( a.length < 2 ) {
						out.println("usage: /oper name password");
					} else {
						client.oper(a[0], a[1]);
					}
					break;
				}
				case "quit":
					client.quit(rest);
					ended = true;
					break;
				case "raw":
					client.raw(rest);
					break;
				case "help":
					out.println(HELP);
					break;
				default:
					// not one of ours: sent as it is
					client.raw(line.substring(1));
			}
		} catch (IOException | IrcFormatException e) {
			out.println("pirc: "+e.getMessage());
		}
	}

	// Text without a '/': to the current target
	private void say(String text) throws IOException {
		String t = target;
		if( t == null ) {
			out.println("no current target: /join a channel or /query a nick");
			return;
		}
		client.privmsg(t, text);
		out.println("["+t+"] <"+client.getNick()+"> "+text);
	}

	private static String who(Prefix p) {
		return p == null ? "?" : p.isServer() ? p.getServerName() : p.getNickname();
	}

	/** Prints what the server says */
	private final class Printer implements IrcListener {

		@Override
		public void onRegistered(String nick, IrcMessage welcome) {
			out.println("* connected as "+nick);
		}

		@Override
		public void onPrivmsg(Prefix from, String to, String text) {
			if( text.startsWith("\u0001ACTION ") && text.endsWith("\u0001") ) {
				out.println("["+to+"] * "+who(from)+" "+text.substring(8, text.length()-1));
			} else {
				out.println("["+to+"] <"+who(from)+"> "+text);
			}
		}

		@Override
		public void onNotice(Prefix from, String to, String text) {
			out.println("["+to+"] -"+who(from)+"- "+text);
		}

		@Override
		public void onJoin(Prefix who, String channel) {
			out.println("* "+who(who)+" joined "+channel);
		}

		@Override
		public void onPart(Prefix who, String channel, String reason) {
			out.println("* "+who(who)+" left "+channel+(reason.isEmpty() ? "" : " ("+reason+")"));
		}

		@Override
		public void onQuit(Prefix who, String reason) {
			out.println("* "+who(who)+" quit ("+reason+")");
		}

		@Override
		public void onKick(Prefix by, String channel, String nick, String reason) {
			out.println("* "+nick+" was kicked from "+channel+" by "+who(by)+(reason.isEmpty() ? "" : " ("+reason+")"));
		}

		@Override
		public void onNick(Prefix who, String newNick) {
			out.println("* "+who(who)+" is now "+newNick);
		}

		@Override
		public void onTopic(Prefix who, String channel, String topic) {
			out.println("* "+who(who)+" set the topic of "+channel+": "+topic);
		}

		@Override
		public void onMode(Prefix who, String to, List<String> modes) {
			out.println("* "+who(who)+" sets mode "+String.join(" ", modes)+" on "+to);
		}

		@Override
		public void onInvite(Prefix who, String nick, String channel) {
			out.println("* "+who(who)+" invited "+nick+" to "+channel);
		}

		@Override
		public void onNumeric(IrcMessage msg) {
			// the parameters after the nickname that the server put first
			List<String> p = msg.getParams();
			out.println("- "+msg.getCommand()+" "+String.join(" ", p.subList(Math.min(1, p.size()), p.size())));
		}

		@Override
		public void onDisconnected(String reason) {
			out.println("* disconnected: "+reason);
			ended = true;
		}
	}
}
