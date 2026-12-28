package com.bankfake.ops.load;

/** Chamadas que a carga faz pelo gateway, com o endpoint do serviço de trás onde a latência e o erro de base entram. */
public enum LoadOperation {

    BALANCE("account-service", "GET", "/accounts/*", false),
    TRANSFER("transfer-service", "POST", "/transfers", false),
    INTERBANK("transfer-service", "POST", "/transfers", true),
    STATEMENT("statement-service", "GET", "/statements/*", true),
    NOTIFICATION("notification-service", "GET", "/notifications", true);

    private final String service;
    private final String method;
    private final String route;
    private final boolean fullOnly;

    LoadOperation(String service, String method, String route, boolean fullOnly) {
        this.service = service;
        this.method = method;
        this.route = route;
        this.fullOnly = fullOnly;
    }

    public String service() {
        return service;
    }

    public String method() {
        return method;
    }

    public String route() {
        return route;
    }

    public boolean fullOnly() {
        return fullOnly;
    }
}
