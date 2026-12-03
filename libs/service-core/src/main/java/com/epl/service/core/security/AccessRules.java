package com.epl.service.core.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Who may call each gRPC method (role-based; the ABAC policies of iam.policy come later).
 * <p>
 * The first matching entry wins. A pattern is a full method name ({@code epl.auth.v1.AuthService/Login}),
 * or ends with {@code *} to match by prefix ({@code epl.auth.v1.TenantService/*}, {@code .../Upsert*}).
 * A method no entry matches is a tenant operation: reads (Get / List / Search / Resolve / Check / Export) are open
 * to every role of the requested tenant, other methods to {@link #WRITERS}. Unknown methods are therefore never
 * open to more than the tenant's operators.
 */
public final class AccessRules {

    public static final String ADMIN = "WMS_ADMIN";
    public static final String SUPERVISOR = "WMS_SUPERVISOR";
    public static final String OPERATOR = "WMS_OPERATOR";
    public static final String BILLING = "WMS_BILLING";
    public static final String CUSTOMER_VIEWER = "CUSTOMER_VIEWER";
    public static final String BATCH = "SYSTEM_BATCH";

    /** Default for tenant methods that change data. */
    public static final Set<String> WRITERS = Set.of(ADMIN, SUPERVISOR, OPERATOR, BATCH);

    private static final List<String> READ_PREFIXES = List.of("Get", "List", "Search", "Resolve", "Check", "Export");
    private static final AccessRule TENANT_READ = AccessRule.tenant(Set.of());
    private static final AccessRule TENANT_WRITE = AccessRule.tenant(WRITERS);

    private final List<Entry> entries;

    private AccessRules(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    public AccessRule ruleFor(String fullMethodName) {
        for (var entry : entries) {
            if (entry.matches(fullMethodName)) {
                return entry.rule();
            }
        }
        return isRead(fullMethodName) ? TENANT_READ : TENANT_WRITE;
    }

    /** Same split as the gateway's GraphQL schema (queries vs mutations), plus Export. */
    public static boolean isRead(String fullMethodName) {
        var method = fullMethodName.substring(fullMethodName.indexOf('/') + 1);
        return READ_PREFIXES.stream().anyMatch(method::startsWith);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The rules of every EPL service; kept in one place so they can be reviewed together. */
    public static AccessRules defaults() {
        var managers = Set.of(ADMIN, SUPERVISOR);
        return builder()
                // standard gRPC services (health probes, reflection)
                .add("grpc.*", AccessRule.PUBLIC)

                // auth: sign-in and what other services call without a user token
                .add("epl.auth.v1.AuthService/Login", AccessRule.PUBLIC)
                .add("epl.auth.v1.AuthService/Refresh", AccessRule.PUBLIC)
                .add("epl.auth.v1.AuthService/Logout", AccessRule.PUBLIC)
                .add("epl.auth.v1.AuthService/GetJwks", AccessRule.PUBLIC)
                .add("epl.auth.v1.TenantService/ResolveTenant", AccessRule.PUBLIC)
                .add("epl.auth.v1.AuthService/GetSession", AccessRule.AUTHENTICATED)
                // the service checks the user is the caller (or the caller is a platform admin)
                .add("epl.auth.v1.UserService/GetUser", AccessRule.AUTHENTICATED)
                .add("epl.auth.v1.UserService/ChangePassword", AccessRule.AUTHENTICATED)
                .add("epl.auth.v1.RoleService/ListRoles", AccessRule.AUTHENTICATED)
                .add("epl.auth.v1.AuthorizationService/Check", AccessRule.AUTHENTICATED)
                .add("epl.auth.v1.AuthorizationService/BatchCheck", AccessRule.AUTHENTICATED)
                // users, grants, roles, policies and the tenant registry
                .add("epl.auth.v1.*", AccessRule.PLATFORM_ADMIN)

                // masterdata: the warehouse layout and configuration belong to its administrators
                .add("epl.masterdata.v1.LocationService/Upsert*", AccessRule.tenant(Set.of(ADMIN)))
                .add("epl.masterdata.v1.LocationService/Delete*", AccessRule.tenant(Set.of(ADMIN)))
                .add("epl.masterdata.v1.ConfigService/Upsert*", AccessRule.tenant(Set.of(ADMIN)))
                .add("epl.masterdata.v1.ConfigService/Delete*", AccessRule.tenant(Set.of(ADMIN)))
                .add("epl.masterdata.v1.ProductService/Upsert*", AccessRule.tenant(Set.of(ADMIN, SUPERVISOR, BATCH)))
                .add("epl.masterdata.v1.ProductService/Delete*", AccessRule.tenant(managers))

                // inventory: changes the stock without a document
                .add("epl.inventory.v1.StockService/Adjust", AccessRule.tenant(managers))
                .add("epl.inventory.v1.StocktakeService/Confirm", AccessRule.tenant(managers))
                .add("epl.inventory.v1.StocktakeService/Cancel", AccessRule.tenant(managers))

                // billing
                .add("epl.billing.v1.ChargeService/Get", AccessRule.tenant(Set.of(ADMIN, SUPERVISOR, BILLING, CUSTOMER_VIEWER)))
                .add("epl.billing.v1.MonthEndService/GetStatus", AccessRule.tenant(Set.of(ADMIN, SUPERVISOR, BILLING)))
                .add("epl.billing.v1.RateService/Get*", AccessRule.tenant(Set.of(ADMIN, SUPERVISOR, BILLING)))
                .add("epl.billing.v1.RateService/List*", AccessRule.tenant(Set.of(ADMIN, SUPERVISOR, BILLING)))
                .add("epl.billing.v1.*", AccessRule.tenant(Set.of(ADMIN, BILLING)))

                // integration
                .add("epl.integration.v1.JobService/CreateJob", AccessRule.tenant(Set.of(ADMIN, BATCH)))
                .add("epl.integration.v1.JobService/DeleteJob", AccessRule.tenant(Set.of(ADMIN, BATCH)))
                .add("epl.integration.v1.JobService/RunPurge", AccessRule.tenant(Set.of(ADMIN, BATCH)))
                .add("epl.integration.v1.EdiService/Resend", AccessRule.tenant(Set.of(ADMIN, SUPERVISOR, BATCH)))

                // report: rendering is a read; printers are warehouse configuration
                .add("epl.report.v1.ReportService/Render", TENANT_READ)
                .add("epl.report.v1.PrinterService/Upsert*", AccessRule.tenant(Set.of(ADMIN)))
                .add("epl.report.v1.PrinterService/Delete*", AccessRule.tenant(Set.of(ADMIN)))
                .build();
    }

    public static final class Builder {

        private final List<Entry> entries = new ArrayList<>();

        public Builder add(String pattern, AccessRule rule) {
            entries.add(new Entry(pattern, rule));
            return this;
        }

        public AccessRules build() {
            return new AccessRules(entries);
        }
    }

    private record Entry(String pattern, AccessRule rule) {

        boolean matches(String fullMethodName) {
            return pattern.endsWith("*")
                    ? fullMethodName.startsWith(pattern.substring(0, pattern.length() - 1))
                    : fullMethodName.equals(pattern);
        }
    }
}
