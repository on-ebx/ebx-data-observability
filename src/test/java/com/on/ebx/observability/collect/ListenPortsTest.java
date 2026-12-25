package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The process listening on each port, from lsof (macOS), ss (Linux) and netstat (Windows, in any language). */
class ListenPortsTest {

    @Test
    void readsLsof() {
        String out = "p501\nn*:8080\nn127.0.0.1:8005\np777\nn[::1]:8180\np900\nnlocalhost:48090\n";
        assertThat(ListenPorts.fromLsof(out)).containsEntry(8080, 501L).containsEntry(8005, 501L)
                .containsEntry(8180, 777L).containsEntry(48090, 900L).hasSize(4);
    }

    @Test
    void readsSs() {
        String out = "LISTEN 0      100          *:8080       *:*    users:((\"java\",pid=1234,fd=45))\n"
                + "LISTEN 0      4096   127.0.0.53%lo:53    0.0.0.0:*\n"
                + "LISTEN 0      128    [::ffff:127.0.0.1]:8180 *:* users:((\"java\",pid=88,fd=9))\n";
        assertThat(ListenPorts.fromSs(out)).containsEntry(8080, 1234L).containsEntry(8180, 88L).hasSize(2);
    }

    @Test
    void readsNetstatInEnglishAndGerman() {
        String out = "Active Connections\r\n\r\n  Proto  Local Address  Foreign Address  State  PID\r\n"
                + "  TCP    0.0.0.0:8080           0.0.0.0:0              LISTENING       4321\r\n"
                + "  TCP    [::]:8180              [::]:0                 ABH\u00d6REN         99\r\n"
                + "  TCP    10.0.0.5:51000         20.1.2.3:443           ESTABLISHED     4321\r\n";
        assertThat(ListenPorts.fromNetstat(out)).containsEntry(8080, 4321L).containsEntry(8180, 99L).hasSize(2);
    }

    @Test
    void portOfAnAddress() {
        assertThat(HostProbe.port("http://localhost:8080/ebx")).isEqualTo(8080);
        assertThat(HostProbe.port("https://ebx.example")).isEqualTo(443);
        assertThat(HostProbe.port("http://ebx.example")).isEqualTo(80);
        assertThat(HostProbe.port("not a url")).isEqualTo(-1);
    }
}
