package com.on.ebx.observability.collect;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which process listens on each TCP port of this machine, so the Server card can mark the EBX of an environment
 * that has no JMX (its process is then not known): the application server listening on the environment's port is
 * its EBX. Read with {@code lsof} (macOS, and Linux where it is installed), {@code ss} (Linux) or {@code netstat}
 * (Windows, in any language: a listening socket is the one whose remote address ends in :0).
 */
final class ListenPorts {

    private static final Pattern PORT_END = Pattern.compile(":(\\d+)$");
    private static final Pattern SS_PID = Pattern.compile("pid=(\\d+)");

    private ListenPorts() {
    }

    static List<String> lsofCommand() {
        return List.of("lsof", "-nP", "-iTCP", "-sTCP:LISTEN", "-Fpn");
    }

    static List<String> ssCommand() {
        return List.of("ss", "-Htlnp");
    }

    static List<String> netstatCommand() {
        return List.of("netstat", "-ano", "-p", "TCP");
    }

    /** lsof -F output: a "p&lt;pid&gt;" line, then one "n&lt;address&gt;:&lt;port&gt;" line per listening socket. */
    static Map<Integer, Long> fromLsof(String out) {
        Map<Integer, Long> ports = new HashMap<>();
        Long pid = null;
        for (String line : out.split("\\R")) {
            if (line.startsWith("p") && line.substring(1).matches("\\d+")) {
                pid = Long.parseLong(line.substring(1));
            } else if (line.startsWith("n") && pid != null) {
                Matcher m = PORT_END.matcher(line);
                if (m.find()) {
                    ports.putIfAbsent(Integer.parseInt(m.group(1)), pid);
                }
            }
        }
        return ports;
    }

    /** ss -Htlnp: "LISTEN 0 100 *:8080 *:* users:(("java",pid=123,fd=45))". */
    static Map<Integer, Long> fromSs(String out) {
        Map<Integer, Long> ports = new HashMap<>();
        for (String line : out.split("\\R")) {
            String[] f = line.trim().split("\\s+");
            Matcher pid = SS_PID.matcher(line);
            if (f.length >= 4 && pid.find()) {
                Matcher port = PORT_END.matcher(f[3]);
                if (port.find()) {
                    ports.putIfAbsent(Integer.parseInt(port.group(1)), Long.parseLong(pid.group(1)));
                }
            }
        }
        return ports;
    }

    /** netstat -ano -p TCP: "TCP  0.0.0.0:8080  0.0.0.0:0  LISTENING  1234"; the state word depends on the language. */
    static Map<Integer, Long> fromNetstat(String out) {
        Map<Integer, Long> ports = new HashMap<>();
        for (String line : out.split("\\R")) {
            String[] f = line.trim().split("\\s+");
            if (f.length >= 5 && f[0].equalsIgnoreCase("TCP") && f[2].endsWith(":0") && f[f.length - 1].matches("\\d+")) {
                Matcher port = PORT_END.matcher(f[1]);
                if (port.find()) {
                    ports.putIfAbsent(Integer.parseInt(port.group(1)), Long.parseLong(f[f.length - 1]));
                }
            }
        }
        return ports;
    }
}
