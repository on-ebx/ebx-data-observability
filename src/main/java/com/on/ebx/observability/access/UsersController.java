package com.on.ebx.observability.access;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;

/**
 * Users and permissions (Configuration > Users and permissions, administrators only): the named users and their
 * roles, the built-in accounts, the permissions of each role per screen area; and, for every named user, changing
 * their own password. Every change is recorded in the audit trail with what changed (never a password).
 */
@RestController
@RequestMapping(Area.API)
public class UsersController {

    /**
     * A new user: name, roles (admin, operator, viewer), a first password they change at their first sign-in and,
     * optional, the person's full name and e-mail address.
     */
    public record NewUser(String name, List<String> roles, String password, String fullName, String email) { }

    /** An import: the CSV text, the first password of the new users, and whether to apply it (false = simulate only). */
    public record ImportRequest(String csv, String password, boolean apply) { }

    /** The CSV text of an import is at most this long. */
    static final int MAX_IMPORT_CHARS = 1_000_000;

    /** A change of a user: new roles and/or on or off (null = unchanged). */
    public record UserChange(List<String> roles, Boolean enabled) { }

    public record PasswordChange(String current, String password) { }

    /**
     * A change of a user in the batch save: new roles, on or off, full name, e-mail address (null = unchanged; a blank
     * full name or e-mail address removes it).
     */
    public record UserEdit(String name, List<String> roles, Boolean enabled, String fullName, String email) { }

    /**
     * Everything the Users and permissions screen changes, saved at once: the roles and on/off of users, and the
     * permissions ({"viewer": {"events": "hidden"}}). Each part may be missing.
     */
    public record AccessChange(List<UserEdit> users, Map<String, Map<String, String>> permissions) { }

    private final UserStore users;
    private final Permissions permissions;
    private final ConfigService config;
    private final ApplicationEventPublisher events;
    private final BuiltInAccounts builtIn;
    private final SignIns signIns;

    public UsersController(UserStore users, Permissions permissions, ConfigService config, ApplicationEventPublisher events,
                           BuiltInAccounts builtIn, SignIns signIns) {
        this.builtIn = builtIn;
        this.signIns = signIns;
        this.users = users;
        this.permissions = permissions;
        this.config = config;
        this.events = events;
    }

    /** The named users and the built-in accounts (whether each is on, the last sign-in; never a password). */
    @GetMapping("/admin/users")
    public Map<String, Object> list() {
        ObsConfig.Security s = config.get().getSecurity();
        List<Map<String, Object>> builtIn = new ArrayList<>();
        builtIn.add(builtIn(s.getAdmin(), "admin", Role.ADMIN, true));
        builtIn.add(builtIn(s.getOperator(), "operator", Role.OPERATOR, set(s.getOperator().getPassword())));
        builtIn.add(builtIn(s.getViewer(), "viewer", Role.VIEWER, set(s.getViewer().getPassword())));
        builtIn.forEach(b -> b.put("lastSignIn", signIns.last((String) b.get("name"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("users", users.list(signIns::last));
        out.put("builtIn", builtIn);
        out.put("passwordPolicy", users.policy());
        out.put("passwordRule", PasswordRules.describe(users.policy()));
        out.put("ssoOn", s.getSso().active());
        return out;
    }

    /** The named users as a CSV file (user, full name, email, roles, on); never a password. */
    @GetMapping("/admin/users/export")
    public ResponseEntity<byte[]> export(Authentication who) {
        List<LocalUser.View> list = users.list();
        note(who, "exported the users (" + list.size() + ")");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"ebx-observability-users-" + LocalDate.now() + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(("\uFEFF" + UserCsv.write(list)).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Imports users from CSV text: with apply false, says line by line what would happen and changes nothing; with
     * apply true, does it in one write, only when the simulation has no error.
     */
    @PostMapping("/admin/users/import")
    public UserImport.Plan importUsers(@RequestBody ImportRequest body, Authentication who) {
        if (body.csv() != null && body.csv().length() > MAX_IMPORT_CHARS) {
            throw new IllegalArgumentException("The file is too large: at most " + UserImport.MAX_LINES + " users.");
        }
        if (!body.apply()) {
            return UserImport.simulate(body.csv(), body.password(), who.getName(), users);
        }
        UserImport.Plan p = UserImport.apply(body.csv(), body.password(), who.getName(), users);
        List<String> added = p.lines().stream().filter(l -> l.action() == UserImport.Action.ADD).map(UserImport.Line::name).toList();
        List<String> changed = p.lines().stream().filter(l -> l.action() == UserImport.Action.CHANGE).map(UserImport.Line::name).toList();
        note(who, "imported users: added " + (added.isEmpty() ? "none" : String.join(", ", added))
                + "; changed " + (changed.isEmpty() ? "none" : String.join(", ", changed)));
        return p;
    }

    @PostMapping("/admin/users")
    public LocalUser.View create(@RequestBody NewUser body, Authentication who) {
        LocalUser.View u = users.create(body.name(), body.fullName(), body.email(), roles(body.roles()), body.password());
        note(who, "added user " + u.name() + " with the role(s) " + String.join(", ", u.roles()));
        return u;
    }

    @PutMapping("/admin/users/{name}")
    public LocalUser.View change(@PathVariable String name, @RequestBody UserChange body, Authentication who) {
        LocalUser.View u = null;
        if (body.roles() != null) {
            u = users.setRoles(name, roles(body.roles()), who.getName());
            note(who, "gave user " + name + " the role(s) " + String.join(", ", u.roles()));
        }
        if (body.enabled() != null) {
            u = users.setEnabled(name, body.enabled(), who.getName());
            note(who, (body.enabled() ? "switched on" : "switched off") + " user " + name);
        }
        if (u == null) {
            throw new IllegalArgumentException("Nothing to change: send roles or enabled.");
        }
        return u;
    }

    @PostMapping("/admin/users/{name}/password")
    public LocalUser.View resetPassword(@PathVariable String name, @RequestBody PasswordChange body, Authentication who) {
        LocalUser.View u = users.resetPassword(name, body.password());
        note(who, "chose a new password for user " + name + " (to change at the next sign-in)");
        return u;
    }

    @DeleteMapping("/admin/users/{name}")
    public Map<String, Object> delete(@PathVariable String name, Authentication who) {
        users.delete(name, who.getName());
        signIns.forget(name);
        note(who, "deleted user " + name);
        return Map.of("deleted", name);
    }

    /**
     * Saves every change of the screen at once. Everything is checked first: when one change is refused, nothing is
     * saved, and the answer says why. Returns the screen's state (users and permissions).
     */
    @PutMapping("/admin/access")
    public Map<String, Object> saveAll(@RequestBody AccessChange body, Authentication who) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        List<String> said = new ArrayList<>();
        if (body.permissions() != null && !body.permissions().isEmpty()) {
            values.putAll(permissions.settingsFor(body.permissions()));
            said.add("permissions " + describe(body.permissions()));
        }
        List<UserStore.Change> changes = new ArrayList<>();
        if (body.users() != null) {
            for (UserEdit e : body.users()) {
                changes.add(new UserStore.Change(e.name(), e.roles() == null ? null : roles(e.roles()), e.enabled(), e.fullName(), e.email()));
                // the audit trail says what kind of detail changed, not the person's name or address
                said.add("user " + e.name() + (e.roles() == null ? "" : " roles " + String.join(", ", e.roles()))
                        + (e.enabled() == null ? "" : e.enabled() ? " on" : " off")
                        + (e.fullName() == null ? "" : " full name") + (e.email() == null ? "" : " email"));
            }
        }
        if (values.isEmpty() && changes.isEmpty()) {
            throw new IllegalArgumentException("Nothing to save.");
        }
        // the users are checked and written first: a refused change there leaves the settings as they were
        users.apply(changes, who.getName());
        if (!values.isEmpty()) {
            config.setValues(values);
        }
        note(who, "changed " + String.join("; ", said));
        Map<String, Object> out = new LinkedHashMap<>(list());
        out.putAll(permissions());
        return out;
    }

    /** Every screen area with each role's permission, its default and whether it can be changed. */
    @GetMapping("/admin/permissions")
    public Map<String, Object> permissions() {
        return Map.of("areas", permissions.matrix(), "roles", List.of(Role.ADMIN.id(), Role.OPERATOR.id(), Role.VIEWER.id()));
    }

    /** Changes permissions: {"roles": {"viewer": {"events": "hidden"}}}; a value equal to the default removes the setting. */
    @PutMapping("/admin/permissions")
    public Map<String, Object> setPermissions(@RequestBody Map<String, Map<String, Map<String, String>>> body, Authentication who) throws IOException {
        Map<String, Map<String, String>> wanted = body.get("roles");
        if (wanted == null || wanted.isEmpty()) {
            throw new IllegalArgumentException("Nothing to change: send roles, each with its areas.");
        }
        Map<String, String> values = permissions.settingsFor(wanted);
        if (!values.isEmpty()) {
            config.setValues(values);
            note(who, "changed permissions: " + describe(wanted));
        }
        return permissions();
    }

    /** Puts every area back to the default permissions of each role. */
    @PostMapping("/admin/permissions/reset")
    public Map<String, Object> resetPermissions(Authentication who) throws IOException {
        Map<String, String> values = permissions.resetSettings();
        if (!values.isEmpty()) {
            config.setValues(values);
            note(who, "put all permissions back to their defaults");
        }
        return permissions();
    }

    /**
     * Someone signed in with a password changes it, giving the current one; the new one follows the password rules.
     * A built-in account's new password is written to the settings, encrypted.
     */
    @PostMapping("/me/password")
    public Map<String, Object> changeOwnPassword(@RequestBody PasswordChange body, Authentication who) throws IOException {
        if (who instanceof UsernamePasswordAuthenticationToken && users.find(who.getName()).isPresent()) {
            users.changeOwnPassword(who.getName(), body.current(), body.password());
        } else if (who instanceof UsernamePasswordAuthenticationToken && builtIn.find(who.getName()).isPresent()) {
            builtIn.changePassword(who.getName(), body.current(), body.password());
        } else {
            throw new IllegalStateException("Your password is managed by your company sign-in.");
        }
        note(who, "changed their own password");
        return Map.of("changed", true);
    }

    private static Map<String, Object> builtIn(ObsConfig.Account a, String defaultName, Role role, boolean on) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", a.getUser() == null || a.getUser().isBlank() ? defaultName : a.getUser());
        m.put("role", role.id());
        m.put("enabled", on);
        return m;
    }

    private static boolean set(String password) {
        return password != null && !password.isBlank();
    }

    private static Set<Role> roles(List<String> ids) {
        Set<Role> out = EnumSet.noneOf(Role.class);
        if (ids != null) {
            ids.forEach(id -> out.add(Role.parse(id)));
        }
        return out;
    }

    private static String describe(Map<String, Map<String, String>> wanted) {
        List<String> parts = new ArrayList<>();
        wanted.forEach((role, areas) -> areas.forEach((area, v) -> parts.add(role + " " + area + "=" + v)));
        return String.join(", ", parts);
    }

    private void note(Authentication who, String what) {
        events.publishEvent(AuditNote.info(who.getName() + " " + what));
    }
}
