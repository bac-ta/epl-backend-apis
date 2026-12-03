package com.epl.integration.documents;

/**
 * Who a document is processed for: the access token and tenant of the call that submitted (or approved) it.
 * The other services are called with these, so they check the caller's own grants and roles, and the arrival
 * is created by the approving user. Kept in memory only, for one run.
 */
public record CallerCredentials(String accessToken, String companyCode, String warehouseCode, String customerCode,
                                String requestId) {

    @Override
    public String toString() {
        // never the token
        return "CallerCredentials[" + companyCode + "/" + warehouseCode + "/" + customerCode + "]";
    }
}
