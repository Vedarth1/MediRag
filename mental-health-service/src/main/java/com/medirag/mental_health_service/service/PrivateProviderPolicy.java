package com.medirag.mental_health_service.service;

import java.net.URI;

final class PrivateProviderPolicy {
    private PrivateProviderPolicy() {}
    static boolean permitted(String endpoint, boolean authorized) {
        try {
            URI uri = URI.create(endpoint);
            if (uri.getUserInfo() != null || uri.getHost() == null) return false;
            String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
            return (authorized && "https".equals(uri.getScheme()))
                    || (("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                    && java.util.Set.of("localhost", "127.0.0.1", "[::1]").contains(host));
        } catch (RuntimeException ex) { return false; }
    }
}
