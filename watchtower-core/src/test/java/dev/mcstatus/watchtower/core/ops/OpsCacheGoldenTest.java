package dev.mcstatus.watchtower.core.ops;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** The golden cases against the JSON file store. */
class OpsCacheGoldenTest extends OpsCacheGoldenCases {

    @Override
    protected OpsStore store(Path statePath) {
        return OpsStores.at(ops, statePath);
    }

    @Override
    protected void seedOps(String renderedOpsText) throws IOException {
        Files.writeString(ops, renderedOpsText, StandardCharsets.UTF_8);
    }

    @Override
    protected String actualOpsText() throws IOException {
        return actualText(ops);
    }
}
