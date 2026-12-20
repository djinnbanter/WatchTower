package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-time move of the old {@code TPS_WARN=19.5} template line to {@code TPS_WARN=18} (D10, C-8).
 *
 * <p>This class only decides. The write, the owner-only copy and the strict read belong to
 * {@link WatchtowerConfStore#update(java.util.function.UnaryOperator, String)}. The check runs once per server,
 * ever: the first boot with this code records {@link #STATE_KEY} in the state, which lives on whichever storage
 * engine is in use, whether or not a line moved. A later boot skips, so an owner who sets 19.5 afterwards keeps it.
 */
public final class TpsWarnMove {

    private static final Logger LOG = LoggerFactory.getLogger(TpsWarnMove.class);

    /** The copy of the file as it was before the move. */
    public static final String COPY_NAME = "watchtower.conf.pre-tps18";
    /** State key set on the first check; its presence means the check already ran. */
    public static final String STATE_KEY = "tps_warn_move_checked";

    private static final String OLD_LINE = "TPS_WARN=19.5";
    private static final String NEW_LINE = "TPS_WARN=18";

    private TpsWarnMove() {
    }

    /**
     * Runs the check once per server. Call it after storage is open, so the flag is kept on the engine in use.
     * Returns true only when the conf was rewritten. A conf that is not valid UTF-8 is left untouched and the check
     * is not recorded, so it can run once the file is fixed. Never throws.
     */
    public static boolean apply(WatchtowerConfStore store, Path statePath) {
        try {
            boolean[] moved = {false};
            StateManager.batch(statePath, e -> {
                JsonObject state = e.document();
                if (state.has(STATE_KEY)) {
                    return;
                }
                try {
                    moved[0] = store.update(TpsWarnMove::moveLine, COPY_NAME);
                } catch (CharacterCodingException bad) {
                    LOG.warn("watchtower.conf is not valid UTF-8, so TPS_WARN was not checked and the file was left as it is.");
                    return;
                } catch (IOException io) {
                    throw new java.io.UncheckedIOException(io);
                }
                JsonObject flag = new JsonObject();
                flag.addProperty("moved", moved[0]);
                flag.addProperty("checked_at", Instant.now().toString());
                state.add(STATE_KEY, flag);
            });
            if (moved[0]) {
                LOG.info("TPS_WARN moved from the old default 19.5 to 18. Your old file is saved as {}.", COPY_NAME);
            }
            return moved[0];
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not check TPS_WARN in watchtower.conf: {}", e.toString());
            return false;
        }
    }

    /** Replaces a line that is exactly {@code TPS_WARN=19.5} (spaces around it ignored); line endings are kept. */
    static String moveLine(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int nl = text.indexOf('\n', i);
            int end = nl < 0 ? text.length() : nl + 1;
            String line = text.substring(i, end);
            String body = line.endsWith("\r\n") ? line.substring(0, line.length() - 2)
                    : line.endsWith("\n") ? line.substring(0, line.length() - 1) : line;
            if (body.trim().equals(OLD_LINE)) {
                int lead = body.indexOf('T');
                out.append(body, 0, lead).append(NEW_LINE).append(line, body.length(), line.length());
            } else {
                out.append(line);
            }
            i = end;
        }
        return out.toString();
    }
}
