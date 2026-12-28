package com.on.ebx.observability.access;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bulk import of users from a CSV file (the columns of {@link UserCsv}), in two steps: a simulation that says, line by
 * line, what would happen (add, change, unchanged, skipped, error) without changing anything, then the same plan
 * applied in one write, only when no line has an error. Users not in the file are kept as they are. A new user gets the
 * first password given with the import and chooses their own at the first sign-in. Nobody takes the administrator role
 * away from themselves or switches their own account off, as on the screen.
 */
public final class UserImport {

    /** At most this many users in one file. */
    static final int MAX_LINES = 1000;

    public enum Action { ADD, CHANGE, SAME, SKIP, ERROR }

    /**
     * One line of the file: what would happen and the values it gives (null = the column is not in the file); was holds
     * the saved value of each changed field (roles, fullName, email, enabled).
     */
    public record Line(int line, String name, Action action, List<String> roles, String fullName, String email, Boolean enabled,
                       Map<String, String> was, String message) { }

    /** The whole simulation; problem stops the import as a whole (no columns, no first password for new users...). */
    public record Plan(List<Line> lines, Map<Action, Integer> counts, List<String> notInFile, boolean newUsers, String problem,
                       boolean canApply) { }

    private UserImport() { }

    /** Works out what importing this CSV text would do, changing nothing. */
    public static Plan simulate(String csv, String password, String byWhom, UserStore store) {
        List<List<String>> rows = UserCsv.read(csv);
        List<Line> lines = new ArrayList<>();
        if (rows.isEmpty()) {
            return plan(lines, store, "The file is empty: start from Export, which has the right columns.", false);
        }
        int[] col = new int[UserCsv.COLUMNS.size()];
        Arrays.fill(col, -1);
        List<String> head = rows.get(0);
        for (int i = 0; i < head.size(); i++) {
            int c = UserCsv.column(head.get(i));
            if (c >= 0 && col[c] < 0) {
                col[c] = i;
            }
        }
        if (col[0] < 0 || col[3] < 0) {
            return plan(lines, store, "The first line names the columns: user, full name, email, roles, on (user and roles are needed).", false);
        }
        if (rows.size() - 1 > MAX_LINES) {
            return plan(lines, store, "At most " + MAX_LINES + " users in one file.", false);
        }
        Map<String, Integer> seen = new HashMap<>();
        for (int r = 1; r < rows.size(); r++) {
            lines.add(line(r + 1, rows.get(r), col, seen, byWhom, store));
        }
        boolean adds = lines.stream().anyMatch(l -> l.action() == Action.ADD);
        String problem = null;
        if (adds && PasswordRules.SSO.equals(store.policy())) {
            problem = "Named users sign in with single sign-on (Password rules: Single sign-on), so new users cannot be added here.";
        } else if (adds) {
            try {
                PasswordRules.checkChosenForSomeone(password);
            } catch (IllegalArgumentException e) {
                problem = "Give a first password for the new users: they choose their own at their first sign-in.";
            }
        }
        return plan(lines, store, problem, adds);
    }

    private static Plan plan(List<Line> lines, UserStore store, String problem, boolean adds) {
        Map<Action, Integer> counts = new LinkedHashMap<>();
        for (Action a : Action.values()) {
            counts.put(a, (int) lines.stream().filter(l -> l.action() == a).count());
        }
        Set<String> named = new HashSet<>();
        lines.forEach(l -> named.add(l.name() == null ? "" : l.name().toLowerCase(Locale.ROOT)));
        List<String> notInFile = store.list().stream().map(LocalUser.View::name).filter(n -> !named.contains(n.toLowerCase(Locale.ROOT))).toList();
        boolean can = problem == null && counts.get(Action.ERROR) == 0 && counts.get(Action.ADD) + counts.get(Action.CHANGE) > 0;
        return new Plan(lines, counts, notInFile, adds, problem, can);
    }

    private static String cell(List<String> row, int c) {
        return c < 0 ? null : c < row.size() ? row.get(c) : "";
    }

    private static Line line(int n, List<String> row, int[] col, Map<String, Integer> seen, String byWhom, UserStore store) {
        String name = cell(row, col[0]).strip();
        try {
            if (name.isEmpty()) {
                throw new IllegalArgumentException("No user name.");
            }
            Integer before = seen.putIfAbsent(name.toLowerCase(Locale.ROOT), n);
            if (before != null) {
                throw new IllegalArgumentException("This user is already on line " + before + ".");
            }
            if (store.builtIn(name)) {
                return new Line(n, name, Action.SKIP, null, null, null, null, Map.of(),
                        "A built-in account: its role is fixed and its password is set in Passwords.");
            }
            Set<Role> roles = roles(cell(row, col[3]));
            String full = col[1] < 0 ? null : nz(UserStore.fullName(cell(row, col[1])));
            String mail = col[2] < 0 ? null : nz(UserStore.email(cell(row, col[2])));
            Boolean on = on(cell(row, col[4]));
            List<String> roleIds = roles.stream().map(Role::id).toList();
            LocalUser u = store.find(name).orElse(null);
            if (u == null) {
                if (!name.matches(UserStore.NAME)) {
                    throw new IllegalArgumentException("User name: 1 to 64 letters, digits, . _ - or @ (no spaces).");
                }
                if (store.list().stream().anyMatch(x -> x.name().equalsIgnoreCase(name))) {
                    throw new IllegalArgumentException("A user named " + name + " already exists, with other capitals: use the same name.");
                }
                return new Line(n, name, Action.ADD, roleIds, full, mail, on == null ? Boolean.TRUE : on, Map.of(), null);
            }
            Map<String, String> was = new LinkedHashMap<>();
            if (!roles.equals(u.roles())) {
                if (name.equals(byWhom) && u.roles().contains(Role.ADMIN) && !roles.contains(Role.ADMIN)) {
                    throw new IllegalArgumentException("You cannot take the administrator role away from yourself: ask another administrator.");
                }
                was.put("roles", String.join("+", u.roles().stream().map(Role::id).toList()));
            }
            if (full != null && !full.equals(nz(u.fullName()))) {
                was.put("fullName", nz(u.fullName()));
            }
            if (mail != null && !mail.equals(nz(u.email()))) {
                was.put("email", nz(u.email()));
            }
            if (on != null && on != u.enabled()) {
                if (!on && name.equals(byWhom)) {
                    throw new IllegalArgumentException("You cannot switch off your own account: ask another administrator.");
                }
                was.put("enabled", u.enabled() ? "yes" : "no");
            }
            return new Line(n, name, was.isEmpty() ? Action.SAME : Action.CHANGE, roleIds, full, mail, on, was, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return new Line(n, name.isEmpty() ? null : name, Action.ERROR, null, null, null, null, Map.of(), e.getMessage());
        }
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }

    private static Set<Role> roles(String text) {
        Set<Role> out = EnumSet.noneOf(Role.class);
        for (String part : (text == null ? "" : text).split("[+;|,\\s]+")) {
            if (!part.isBlank()) {
                out.add(Role.parse(part));
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("Give at least one role: admin, operator or viewer.");
        }
        return out;
    }

    private static Boolean on(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        return switch (v.strip().toLowerCase(Locale.ROOT)) {
            case "yes", "y", "true", "1", "on", "oui", "si", "sí" -> Boolean.TRUE;
            case "no", "n", "false", "0", "off", "non" -> Boolean.FALSE;
            default -> throw new IllegalArgumentException("On: yes or no.");
        };
    }

    /** Applies a plan with no error: the new users and the changes, in one write. Returns the plan applied. */
    public static Plan apply(String csv, String password, String byWhom, UserStore store) {
        Plan p = simulate(csv, password, byWhom, store);
        if (p.problem() != null) {
            throw new IllegalArgumentException(p.problem());
        }
        if (!p.canApply()) {
            throw new IllegalArgumentException(p.counts().get(Action.ERROR) > 0
                    ? "Some lines have errors: fix them in the file and simulate again; nothing was imported."
                    : "Nothing to import: every user in the file is already as it says.");
        }
        List<UserStore.NewUser> adds = new ArrayList<>();
        List<UserStore.Change> changes = new ArrayList<>();
        for (Line l : p.lines()) {
            Set<Role> roles = l.roles() == null ? null : EnumSet.copyOf(l.roles().stream().map(Role::parse).toList());
            if (l.action() == Action.ADD) {
                adds.add(new UserStore.NewUser(l.name(), roles, l.fullName(), l.email(), l.enabled()));
            } else if (l.action() == Action.CHANGE) {
                changes.add(new UserStore.Change(l.name(), l.was().containsKey("roles") ? roles : null,
                        l.was().containsKey("enabled") ? l.enabled() : null,
                        l.was().containsKey("fullName") ? l.fullName() : null, l.was().containsKey("email") ? l.email() : null));
            }
        }
        store.importAll(adds, password, changes, byWhom);
        return p;
    }
}
