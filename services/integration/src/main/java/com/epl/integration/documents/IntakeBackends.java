package com.epl.integration.documents;

import com.epl.inbound.v1.Arrival;

import java.util.Optional;

/**
 * The other services document intake needs, called as the user ({@link CallerCredentials}):
 * masterdata to recognise products, inbound to find duplicates and to create the arrival.
 * {@link GrpcIntakeBackends} in production.
 */
public interface IntakeBackends {

    Products products(CallerCredentials caller);

    Arrivals arrivals(CallerCredentials caller);

    interface Products {

        /** The product with this code, if it exists (not deleted). */
        Optional<ProductRef> byCode(String code);

        /** The product with this barcode, if any. */
        Optional<ProductRef> byBarcode(String barcode);
    }

    interface Arrivals {

        /** Arrival numbers of arrivals (not cancelled) with this invoice number. */
        java.util.List<String> withInvoice(String invoiceNo);

        /** Creates the arrival; returns its number. */
        String create(Arrival arrival);
    }

    record ProductRef(String code, String name) {
    }
}
