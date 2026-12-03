package com.epl.integration.documents;

import com.epl.inbound.v1.Arrival;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Products, barcodes, aliases and arrivals in memory, counting the product lookups. */
class FakeLookups {

    final Map<String, String> products = new HashMap<>();   // code -> name
    final Map<String, String> barcodes = new HashMap<>();   // barcode -> code
    final Map<String, String> aliases = new HashMap<>();    // supplier|code -> product
    final Map<String, List<String>> invoices = new HashMap<>();
    final List<Arrival> created = new ArrayList<>();
    int productLookups;

    FakeLookups product(String code, String name) {
        products.put(code, name);
        return this;
    }

    DraftChecker.Lookups lookups() {
        return new DraftChecker.Lookups(products(), arrivals(), (supplier, code) ->
                Optional.ofNullable(aliases.get(supplier + "|" + code)).or(() -> Optional.ofNullable(aliases.get("|" + code))));
    }

    IntakeBackends.Products products() {
        return new IntakeBackends.Products() {
            @Override
            public Optional<IntakeBackends.ProductRef> byCode(String code) {
                productLookups++;
                return Optional.ofNullable(products.get(code)).map(name -> new IntakeBackends.ProductRef(code, name));
            }

            @Override
            public Optional<IntakeBackends.ProductRef> byBarcode(String barcode) {
                productLookups++;
                return Optional.ofNullable(barcodes.get(barcode)).flatMap(this::byCode);
            }
        };
    }

    IntakeBackends.Arrivals arrivals() {
        return new IntakeBackends.Arrivals() {
            @Override
            public List<String> withInvoice(String invoiceNo) {
                return invoices.getOrDefault(invoiceNo, List.of());
            }

            @Override
            public String create(Arrival arrival) {
                created.add(arrival);
                return "AR%08d".formatted(created.size());
            }
        };
    }

    static ExtractedArrival.Line line(String supplierCode, String productCode, String quantity) {
        return new ExtractedArrival.Line(supplierCode, productCode, "", quantity, "", "");
    }

    static ExtractedArrival arrival(String date, String declaredTotal, ExtractedArrival.Line... lines) {
        return new ExtractedArrival(date, "INV-1", "", "", "SUP1", "Supplier One", "", "", declaredTotal, List.of(lines));
    }
}
