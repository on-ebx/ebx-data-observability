package com.on.ebx.observability.access;

/**
 * A sentence for the audit trail, published as an application event by the services that change who may do what
 * (users, roles, permissions) or that act on EBX (the control plane); security/AuditTrail records it. Never holds a
 * password, a token or a request body.
 */
public record AuditNote(String level, String message) {

    public static AuditNote info(String message) {
        return new AuditNote("INFO", message);
    }

    public static AuditNote warn(String message) {
        return new AuditNote("WARN", message);
    }
}
