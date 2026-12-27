package com.on.ebx.observability.access;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Who may see and change each screen area: the defaults of each role, with what an administrator changed in
 * obs.security.permissions.&lt;role&gt;.&lt;area&gt; (rw, ro or hidden), within the limits of the role:
 * <ul>
 *   <li>Viewers and operators never change shared settings: at most read-only.</li>
 *   <li>Admin-only areas (passwords, server, sign-in, diagnostics...) are always hidden from the other roles.</li>
 *   <li>Control is for operators only; Users and permissions always stays read-write for administrators.</li>
 *   <li>EBX logs: read-only for administrators and operators, hidden for viewers, by default; any role may see them.</li>
 *   <li>Download logs: on for administrators only, by default; any role may be allowed.</li>
 * </ul>
 * The table is worked out once per settings version and kept in memory, so a check is one look-up.
 */
@Component
public class Permissions {

    /** The prefix of the settings; the role and the area follow. */
    public static final String PREFIX = "obs.security.permissions.";

    private record Table(ObsConfig source, Map<Role, Map<Area, Access>> levels) { }

    private final ConfigService config;
    private volatile Table table;

    public Permissions(ConfigService config) {
        this.config = config;
    }

    /** What a person with these roles may do in this area: the most any of their roles allows. */
    public Access level(Collection<Role> roles, Area area) {
        Map<Role, Map<Area, Access>> t = current();
        Access best = Access.HIDDEN;
        for (Role r : roles) {
            best = best.or(t.get(r).get(area));
        }
        return best;
    }

    /** Every area with what these roles may do there, for the screen (/api/v1/me). */
    public Map<String, String> areas(Collection<Role> roles) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Area a : Area.values()) {
            out.put(a.id(), level(roles, a).id());
        }
        return out;
    }

    /** One row of the permissions screen: an area, and for each role its level, default and whether it can change. */
    public record Row(String area, String title, boolean configPane, boolean feature, Map<String, Cell> roles) { }

    public record Cell(String access, String defaultAccess, boolean editable, List<String> choices) { }

    /** The whole table for the permissions screen. */
    public List<Row> matrix() {
        Map<Role, Map<Area, Access>> t = current();
        List<Row> out = new ArrayList<>();
        for (Area a : Area.values()) {
            Map<String, Cell> cells = new LinkedHashMap<>();
            for (Role r : Role.values()) {
                List<String> choices = editable(r, a) ? choices(r, a) : List.of();
                cells.put(r.id(), new Cell(t.get(r).get(a).id(), defaultFor(r, a).id(), editable(r, a), choices));
            }
            out.add(new Row(a.id(), a.title(), a.configPane(), a.feature(), cells));
        }
        return out;
    }

    /**
     * The settings to write for a change of the permissions screen: role id to area id to rw, ro or hidden. A value
     * equal to the default removes the setting (blank), so the file keeps only what differs. Refuses values outside the
     * role's limits, with a sentence people can act on.
     */
    public Map<String, String> settingsFor(Map<String, Map<String, String>> wanted) {
        Map<String, String> out = new LinkedHashMap<>();
        wanted.forEach((roleId, areas) -> {
            Role r = Role.parse(roleId);
            areas.forEach((areaId, value) -> {
                Area a = Area.parse(areaId);
                Access v = Access.parse(value);
                if (!editable(r, a)) {
                    if (v != defaultFor(r, a)) {
                        throw new IllegalArgumentException(a.title() + " is always " + describe(defaultFor(r, a)) + " for the " + r.label() + " role.");
                    }
                    return;
                }
                if (a.feature() && v == Access.RO) {
                    throw new IllegalArgumentException(a.title() + " is allowed (rw) or not (hidden), for the " + r.label() + " role.");
                }
                if (v.atMost(ceiling(r, a)) != v) {
                    throw new IllegalArgumentException(a.title() + ": the " + r.label() + " role can be at most " + describe(ceiling(r, a)) + ".");
                }
                out.put(PREFIX + r.id() + "." + a.id(), v == defaultFor(r, a) ? "" : v.id());
            });
        });
        return out;
    }

    /** The settings that put every area back to its default. */
    public Map<String, String> resetSettings() {
        Map<String, String> out = new LinkedHashMap<>();
        config.get().getSecurity().getPermissions().forEach((role, areas) ->
                areas.keySet().forEach(area -> out.put(PREFIX + role + "." + area, "")));
        return out;
    }

    /**
     * The entries of obs.security.permissions that are not used (unknown role, area or value, outside the limits of
     * the role), by setting name, each with why.
     */
    public static Map<String, String> problems(Map<String, Map<String, String>> settings) {
        Map<String, String> out = new LinkedHashMap<>();
        settings.forEach((role, areas) -> areas.forEach((area, value) -> {
            String key = PREFIX + role + "." + area;
            try {
                Role r = Role.parse(role);
                Area a = Area.parse(area);
                Access v = Access.parse(value);
                if (!editable(r, a) && v != defaultFor(r, a) || v.atMost(ceiling(r, a)) != v) {
                    out.put(key, a.title() + " cannot be " + v.id() + " for the " + r.label() + " role; "
                            + defaultFor(r, a).id() + " is used.");
                }
            } catch (IllegalArgumentException e) {
                out.put(key, e.getMessage() + " This line is not used.");
            }
        }));
        return out;
    }

    /** The default of each role: administrators change everything they may see, the other roles look. */
    static Access defaultFor(Role r, Area a) {
        return switch (a.kind()) {
            case SHARED -> r == Role.ADMIN ? Access.RW : Access.RO;
            case ADMIN_ONLY, LOCKED -> r == Role.ADMIN ? Access.RW : Access.HIDDEN;
            case OPERATOR_ONLY -> r == Role.OPERATOR ? Access.RW : Access.HIDDEN;
            case LOGS -> r == Role.VIEWER ? Access.HIDDEN : Access.RO;
            case FEATURE -> r == Role.ADMIN ? Access.RW : Access.HIDDEN;
        };
    }

    /** The most a role may be given in an area. */
    static Access ceiling(Role r, Area a) {
        return switch (a.kind()) {
            case SHARED -> r == Role.ADMIN ? Access.RW : Access.RO;
            case LOGS -> Access.RO;
            case FEATURE -> Access.RW;
            default -> defaultFor(r, a);
        };
    }

    /** Whether administrators may change this role's level in this area. */
    static boolean editable(Role r, Area a) {
        return switch (a.kind()) {
            case SHARED, LOGS, FEATURE -> true;
            case ADMIN_ONLY -> r == Role.ADMIN;
            default -> false;
        };
    }

    private static List<String> choices(Role r, Area a) {
        if (a.feature()) {
            return List.of("rw", "hidden");
        }
        return ceiling(r, a) == Access.RW ? List.of("rw", "ro", "hidden") : List.of("ro", "hidden");
    }

    private static String describe(Access a) {
        return switch (a) {
            case RW -> "read-write";
            case RO -> "read-only";
            case HIDDEN -> "hidden";
        };
    }

    /** The table of the current settings, worked out again only when the settings changed. */
    private Map<Role, Map<Area, Access>> current() {
        ObsConfig c = config.get();
        Table t = table;
        if (t == null || t.source() != c) {
            t = new Table(c, build(c.getSecurity().getPermissions()));
            table = t;
        }
        return t.levels();
    }

    static Map<Role, Map<Area, Access>> build(Map<String, Map<String, String>> settings) {
        Map<Role, Map<Area, Access>> out = new EnumMap<>(Role.class);
        for (Role r : Role.values()) {
            Map<Area, Access> levels = new EnumMap<>(Area.class);
            for (Area a : Area.values()) {
                levels.put(a, effective(r, a, settings));
            }
            out.put(r, levels);
        }
        return out;
    }

    private static Access effective(Role r, Area a, Map<String, Map<String, String>> settings) {
        String set = settings.getOrDefault(r.id(), Map.of()).get(a.id());
        if (set == null || set.isBlank() || !editable(r, a)) {
            return defaultFor(r, a);
        }
        try {
            return Access.parse(set).atMost(ceiling(r, a));
        } catch (IllegalArgumentException e) {
            return defaultFor(r, a);
        }
    }
}
