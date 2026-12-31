package com.episteme.api;

import com.episteme.db.DatabaseManager;
import com.episteme.db.JavaSemanticsDao;
import io.javalin.Javalin;

final class JavaSemanticsRoutes {
    private JavaSemanticsRoutes() {}

    static void register(Javalin app, DatabaseManager database) {
        var semantics = new JavaSemanticsDao(database);
        app.get("/api/symbols/{id}/semantics", ctx -> {
            long symbolId = GraphRoutes.symbolId(ctx);
            int limit = (int) GraphRoutes.number(ctx.queryParam("limit"), "limit", 5, 1, 50);
            int offset = (int) GraphRoutes.number(ctx.queryParam("offset"), "offset", 0, 0, Integer.MAX_VALUE);
            var page = semantics.find(symbolId, limit, offset);
            if (page.isEmpty()) {
                GraphRoutes.error(ctx, 404, "symbol_not_found", "No symbol has that ID");
                return;
            }
            ctx.json(page.get());
        });
    }
}
