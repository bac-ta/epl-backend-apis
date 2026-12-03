-- =============================================================================
-- Platform administrators: manage the tenant registry, users, roles and policies
-- (every epl.auth.v1 RPC except sign-in). Not tenant data: a platform administrator
-- still needs a grant to work in a tenant.
-- The flag goes into the access token as "adm". No API sets it: the bootstrap user
-- gets it, others are promoted with SQL by the operators.
-- =============================================================================

SET search_path = iam;

ALTER TABLE app_user ADD COLUMN platform_admin boolean NOT NULL DEFAULT false;
