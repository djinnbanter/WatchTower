/**
 * Port of FramePackages.java: class prefixes that belong to the game, the loader or a shared library, never to a mod.
 */

// Fallback for a bundle without lists; useFramePrefixes gives the scanner the rulebook's
// list.frames.framework_prefixes. modLists.test.mjs pins this equal to rulebook/lists/frames-framework.yaml.
export const FRAME_PREFIXES = [
  'java.', 'javax.', 'jdk.', 'sun.', 'com.sun.', 'net.minecraft.', 'net.minecraftforge.', 'com.mojang.',
  'net.neoforged.', 'cpw.mods.', 'org.spongepowered.', 'io.netty.', 'com.google.', 'org.apache.',
  'org.slf4j.', 'it.unimi.dsi.', 'org.objectweb.asm.', 'com.electronwill.nightconfig.', 'org.openjdk.',
  // Added in R66 T6 from real logs.
  'org.jline.', 'org.h2.', 'com.lmax.', 'org.xnio.',
  // Added in LL2 #6: loader and graphics library frames never name a mod.
  'net.fabricmc.', 'org.lwjgl.',
  // Added in LL5 #14: hybrid servers that run Bukkit plugins on a mod loader. org.cardboardpowered. is Fabric only.
  'org.bukkit.', 'io.papermc.', 'org.spigotmc.', 'com.destroystokyo.paper.', 'io.izzel.arclight.', 'com.mohistmc.',
  'org.cardboardpowered.',
];

let active = FRAME_PREFIXES;

/** Use the bundle's `lists` block; no argument or no such list restores the literal. */
export function useFramePrefixes(lists) {
  const items = lists && Array.isArray(lists['list.frames.framework_prefixes'])
    ? lists['list.frames.framework_prefixes'] : null;
  active = items ? items.map((x) => String(x).toLowerCase()) : FRAME_PREFIXES;
}

/** The text after the last slash, with the address of a lambda or hidden class (/0x00007f..) removed first: real frames carry TRANSFORMER/mod@1/, MC-BOOTSTRAP/module@1/, java.base@21/ and so on. */
export function classPart(frameLocation) {
  const s = String(frameLocation ?? '').replace(/\/0x[0-9a-fA-F]+/g, '');
  return s.slice(s.lastIndexOf('/') + 1);
}

/** True when the class sits under a framework prefix. A slash counts as a dot; case is ignored. */
export function isFramework(className) {
  if (!className) return false;
  const c = String(className).replace(/\//g, '.').toLowerCase();
  return active.some((p) => c.startsWith(p));
}
