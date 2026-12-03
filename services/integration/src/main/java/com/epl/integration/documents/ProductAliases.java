package com.epl.integration.documents;

import java.util.Optional;

/** Supplier product code -> own product code, learnt from approved documents (intg.product_alias). */
public interface ProductAliases {

    /** The supplier's own mapping first, then one recorded for any supplier. */
    Optional<String> find(String supplierCode, String supplierProductCode);
}
