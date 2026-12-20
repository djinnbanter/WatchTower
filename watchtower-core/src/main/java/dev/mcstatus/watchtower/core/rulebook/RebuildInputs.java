package dev.mcstatus.watchtower.core.rulebook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * What {@link RulebookSources#rebuild} needs besides the server folder and the saved switches.
 *
 * @param includeOfficial false loads no official copy at all (the admin turned official updates off)
 * @param conf            the parsed watchtower.conf, for group switches (sprint R11); read-only
 * @param jarVersion      the running WatchTower version, for the official copy's range check (R15 D9, D18);
 *                        null or blank skips that check
 * @param publicKeys      the keys the official copy's signature is checked against (R15 D19); only read when
 *                        {@code checkSignature} is true, and then null or empty refuses the copy
 * @param checkSignature  true when the caller passed keys (the four-argument form). The older forms leave it
 *                        false and load the official copy without a signature check, as before
 */
public record RebuildInputs(boolean includeOfficial, Map<String, String> conf, String jarVersion,
                            List<byte[]> publicKeys, boolean checkSignature) {

    public RebuildInputs {
        conf = conf == null ? Map.of() : Map.copyOf(conf);
        // A plain copy: the caller's list may count its walks (RulebookUpdateTest), and a key may be null.
        publicKeys = publicKeys == null ? null : Collections.unmodifiableList(new ArrayList<>(publicKeys));
    }

    /** With a signature check against {@code publicKeys} (R15 D19). Null or empty keys refuse the official copy. */
    public RebuildInputs(boolean includeOfficial, Map<String, String> conf, String jarVersion,
                         List<byte[]> publicKeys) {
        this(includeOfficial, conf, jarVersion, publicKeys, true);
    }

    public RebuildInputs(boolean includeOfficial, Map<String, String> conf, String jarVersion) {
        this(includeOfficial, conf, jarVersion, null, false);
    }

    public RebuildInputs(boolean includeOfficial, Map<String, String> conf) {
        this(includeOfficial, conf, null);
    }

    public static RebuildInputs defaults() {
        return new RebuildInputs(true, Map.of());
    }
}
