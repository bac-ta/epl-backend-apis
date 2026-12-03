package com.epl.integration.repositories;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * intg.product_alias, through SQL (an upsert counting how often a mapping was confirmed). Runs in the caller's
 * transaction, so Row-Level Security limits it to the tenant of the request context.
 */
@Repository
public class ProductAliasRepository {

    private final JdbcClient jdbc;

    public ProductAliasRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The supplier's own mapping first, then one for any supplier (''). */
    public Optional<String> find(UUID tenantId, String supplierCode, String supplierProductCode) {
        return jdbc.sql("""
                        SELECT product_code FROM product_alias
                        WHERE tenant_id = :tenantId AND supplier_product_code = :code AND supplier_code IN (:supplier, '')
                        ORDER BY supplier_code DESC
                        LIMIT 1
                        """)
                .param("tenantId", tenantId)
                .param("code", supplierProductCode)
                .param("supplier", supplierCode)
                .query(String.class)
                .optional();
    }

    /** Records a confirmed mapping; a different product for the same code replaces the old one. */
    public void confirm(UUID tenantId, String supplierCode, String supplierProductCode, String productCode, String by) {
        jdbc.sql("""
                        INSERT INTO product_alias (tenant_id, supplier_code, supplier_product_code, product_code, created_by)
                        VALUES (:tenantId, :supplier, :code, :product, :by)
                        ON CONFLICT (tenant_id, supplier_code, supplier_product_code) DO UPDATE
                        SET times_used   = CASE WHEN product_alias.product_code = EXCLUDED.product_code
                                                THEN product_alias.times_used + 1 ELSE 1 END,
                            product_code = EXCLUDED.product_code,
                            last_used_at = now()
                        """)
                .param("tenantId", tenantId)
                .param("supplier", supplierCode)
                .param("code", supplierProductCode)
                .param("product", productCode)
                .param("by", by)
                .update();
    }
}
