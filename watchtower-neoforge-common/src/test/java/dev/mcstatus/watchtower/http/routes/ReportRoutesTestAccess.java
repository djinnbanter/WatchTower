package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.runtime.ServerContext;

/** Test door to the package-private {@link ReportRoutes#sqliteOrder}. */
public final class ReportRoutesTestAccess {
    private ReportRoutesTestAccess() {
    }

    public static boolean sqliteOrder(ServerContext ctx) {
        return ReportRoutes.sqliteOrder(ctx);
    }
}
