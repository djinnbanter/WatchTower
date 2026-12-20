package dev.mcstatus.watchtower.core.panel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

public final class AmpDetector implements PanelDetector {

    private static final String PGREP = "AMP_|InstanceManager|ampinstmgr";

    @Override
    public String id() {
        return "amp";
    }

    @Override
    public int priority() {
        return 75;
    }

    @Override
    public Optional<PanelMatch> detect(PanelContext ctx) {
        boolean forced = "amp".equals(ctx.panelMode());
        Path fromPath = rootFromPath(ctx.serverDir());
        for (Path root : roots(ctx)) {
            Path instances = root.resolve("Instances");
            if (!PanelPaths.isDirectory(instances)) {
                instances = root.resolve("instances");
            }
            boolean layoutOnDisk = PanelPaths.isDirectory(instances);
            boolean layoutInPath = fromPath != null && fromPath.equals(root);
            if (!layoutOnDisk && !layoutInPath) {
                continue;
            }
            if (!forced && !layoutInPath && !underInstances(ctx.serverDir(), instances)
                    && !PanelPaths.pathContains(ctx.serverDir(), ".ampdata")) {
                continue;
            }
            String unit = ctx.confOrEnv("SYSTEMD_UNIT");
            return Optional.of(new PanelMatch(
                    "amp",
                    root.toString(),
                    PGREP,
                    unit.isEmpty() ? null : unit,
                    false,
                    true
            ));
        }
        return Optional.empty();
    }

    /**
     * AMP keeps local backups in the instance's {@code Backups} folder, one level above the Minecraft folder.
     * Returns that folder when AMP matches and it exists; read only, empty on any problem.
     */
    public static Optional<Path> localBackupsDir(Map<String, String> conf, Path serverDir, boolean knownAmp) {
        if (serverDir == null) {
            return Optional.empty();
        }
        try {
            Path abs = serverDir.toAbsolutePath().normalize();
            if (!knownAmp
                    && new AmpDetector().detect(new PanelContext(conf != null ? conf : Map.of(), abs)).isEmpty()) {
                return Optional.empty();
            }
            Path instance = abs.getParent();
            if (instance == null) {
                return Optional.empty();
            }
            try (Stream<Path> kids = Files.list(instance)) {
                return kids.filter(p -> p.getFileName() != null
                                && "backups".equalsIgnoreCase(p.getFileName().toString())
                                && Files.isDirectory(p))
                        .sorted()
                        .findFirst();
            }
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private List<Path> roots(PanelContext ctx) {
        List<Path> out = new ArrayList<>();
        Path configured = ctx.pathFromConf("AMP_ROOT");
        if (configured != null) {
            out.add(configured);
        }
        if (PanelPaths.pathContains(ctx.serverDir(), ".ampdata")) {
            Path ampData = findAmpDataRoot(ctx.serverDir());
            if (ampData != null) {
                out.add(ampData);
            }
        }
        Path fromPath = rootFromPath(ctx.serverDir());
        if (fromPath != null && !out.contains(fromPath)) {
            out.add(fromPath);
        }
        out.add(Path.of("/home/amp/.ampdata"));
        return out;
    }

    /**
     * AMP keeps instances in {@code .ampdata/instances/<name>} (or under {@code cubecoders/amp}). When the server
     * folder sits in one of those, the path alone says it is AMP, so the check does not need the folder on disk.
     */
    private static Path rootFromPath(Path serverDir) {
        if (serverDir == null) {
            return null;
        }
        Path cur = serverDir.getParent();
        Path child = serverDir;
        while (cur != null) {
            String name = cur.getFileName() != null ? cur.getFileName().toString() : "";
            String childName = child.getFileName() != null ? child.getFileName().toString() : "";
            boolean instancesBelow = "instances".equalsIgnoreCase(childName);
            if (name.equalsIgnoreCase(".ampdata") && instancesBelow) {
                return cur;
            }
            Path parent = cur.getParent();
            String parentName = parent != null && parent.getFileName() != null
                    ? parent.getFileName().toString() : "";
            if (name.equalsIgnoreCase("amp") && parentName.equalsIgnoreCase("cubecoders") && instancesBelow) {
                return cur;
            }
            child = cur;
            cur = parent;
        }
        return null;
    }

    private Path findAmpDataRoot(Path serverDir) {
        Path cur = serverDir;
        while (cur != null) {
            if (".ampdata".equalsIgnoreCase(String.valueOf(cur.getFileName()))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private boolean underInstances(Path serverDir, Path instancesDir) {
        if (serverDir == null) {
            return false;
        }
        Path parent = serverDir.getParent();
        return parent != null && parent.normalize().equals(instancesDir.normalize());
    }
}
