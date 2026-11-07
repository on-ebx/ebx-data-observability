package com.on.ebx.observability.config;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.Console;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * Command line for passwords, run without starting the service:
 * <pre>
 *   java -jar ebx-data-observability.jar encrypt            (asks for the password, hidden)
 *   java -jar ebx-data-observability.jar encrypt "s3cret"   (value on the command line)
 *   java -jar ebx-data-observability.jar genkey [file]      (new master key, printed or written to a file)
 *   java -jar ebx-data-observability.jar verify "ENC(...)"  (checks a value decrypts with this host's key)
 * </pre>
 * The master key is the one the service uses: obs.secrets.master-key from the properties file
 * (OBS_CONFIG, or ./ebx-data-observability.properties), by default the OBS_MASTER_KEY variable.
 * Add {@code --key-file path} to use another key file.
 */
public final class SecretsCli {

    private SecretsCli() { }

    public static boolean handles(String[] args) {
        return args.length > 0 && Arrays.asList("encrypt", "genkey", "verify").contains(args[0]);
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            return switch (args[0]) {
                case "genkey" -> genkey(args, out);
                case "encrypt" -> encrypt(args, out, err);
                case "verify" -> verify(args, out, err);
                default -> 2;
            };
        } catch (IllegalArgumentException | IllegalStateException e) {
            err.println(e.getMessage());
            return 1;
        } catch (Exception e) {
            err.println("Failed: " + e);
            return 1;
        }
    }

    private static int genkey(String[] args, PrintStream out) throws Exception {
        String key = SecretCipher.generateKey();
        String file = positional(args, 1);
        if (file == null) {
            out.println(key);
            out.println();
            out.println("Keep this key outside the properties file, for example:");
            out.println("  Windows:  setx OBS_MASTER_KEY \"" + key + "\"");
            out.println("  Linux:    export OBS_MASTER_KEY='" + key + "'");
            out.println("or save it in a file readable only by the service account and set");
            out.println("  obs.secrets.master-key=file:/path/to/master.key");
            return 0;
        }
        Path p = Path.of(file).toAbsolutePath().normalize();
        if (Files.exists(p)) {
            throw new IllegalArgumentException(p + " already exists; it is never overwritten (every ENC value depends on it).");
        }
        if (p.getParent() != null) {
            Files.createDirectories(p.getParent());
        }
        Files.writeString(p, key + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        out.println("Master key written to " + p);
        out.println("Set in ebx-data-observability.properties:");
        out.println("  obs.secrets.master-key=file:" + p.toString().replace('\\', '/'));
        out.println("Restrict the file to the account that runs the service, and back it up: without it, ENC values cannot be read.");
        return 0;
    }

    private static int encrypt(String[] args, PrintStream out, PrintStream err) throws Exception {
        String key = masterKey(args);
        String value = positional(args, 1);
        if (value == null) {
            value = readSecret(err);
        }
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Nothing to encrypt.");
        }
        out.println(SecretCipher.encrypt(value, key));
        err.println("Paste the ENC(...) text as the value in ebx-data-observability.properties (key fingerprint "
                + SecretCipher.fingerprint(key) + ").");
        return 0;
    }

    private static int verify(String[] args, PrintStream out, PrintStream err) throws Exception {
        String value = positional(args, 1);
        if (value == null) {
            throw new IllegalArgumentException("Usage: verify \"ENC(...)\"");
        }
        SecretCipher.decrypt(value.trim(), masterKey(args));
        out.println("OK: the value decrypts with this master key.");
        return 0;
    }

    /** The master key: --key-file, else what the service would use (obs.secrets.master-key, default env:OBS_MASTER_KEY). */
    static String masterKey(String[] args) throws Exception {
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].equals("--key-file")) {
                return firstLine(Path.of(args[i + 1]));
            }
        }
        String cfgPath = System.getenv("OBS_CONFIG") != null ? System.getenv("OBS_CONFIG") : "./ebx-data-observability.properties";
        ObsConfig cfg = Files.exists(Path.of(cfgPath))
                ? ConfigService.bind(Files.readString(Path.of(cfgPath), StandardCharsets.UTF_8)) : new ObsConfig();
        SecretResolver r = new SecretResolver(new ObjectMapper());
        r.configure(cfg.getSecrets());
        String key = r.masterKey();
        if (key == null) {
            throw new IllegalArgumentException("No master key found (" + r.masterKeyRef() + "). Create one with 'genkey', set OBS_MASTER_KEY, "
                    + "or pass --key-file path.");
        }
        return key;
    }

    private static String firstLine(Path p) throws Exception {
        String s = Files.readString(p, StandardCharsets.UTF_8);
        int nl = s.indexOf('\n');
        return (nl >= 0 ? s.substring(0, nl) : s).trim();
    }

    private static String positional(String[] args, int index) {
        int n = 0;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--key-file")) {
                i++;
                continue;
            }
            if (n++ == index) {
                return args[i];
            }
        }
        return null;
    }

    private static String readSecret(PrintStream err) throws Exception {
        Console c = System.console();
        if (c != null) {
            char[] a = c.readPassword("Password to encrypt: ");
            char[] b = c.readPassword("Again: ");
            if (a == null || b == null || !Arrays.equals(a, b)) {
                throw new IllegalArgumentException("The two entries differ; nothing was encrypted.");
            }
            String v = new String(a);
            Arrays.fill(a, ' ');
            Arrays.fill(b, ' ');
            return v;
        }
        err.println("Reading the password from standard input (one line)...");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line = in.readLine();
        return line == null ? null : line.stripTrailing();
    }
}
