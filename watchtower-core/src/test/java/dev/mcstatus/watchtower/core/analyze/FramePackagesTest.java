package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FramePackagesTest {

    @Test
    void librariesAreFramework() {
        for (String c : List.of("io.netty.channel.X", "com.google.common.Y", "org.apache.logging.Z",
                "it.unimi.dsi.fastutil.A", "org.objectweb.asm.B", "net.minecraftforge.C"))
            assertTrue(FramePackages.isFramework(c), c);
    }

    @Test
    void modsAreNot() {
        assertFalse(FramePackages.isFramework("com.simibubi.create.Foo"));
        assertFalse(FramePackages.isFramework("net.minecraftmod.Foo"));
    }

    @Test
    void slashesCount() {
        assertTrue(FramePackages.isFramework("io/netty/channel/X"));
    }

    @Test
    void classPartIsAfterLastSlash() {
        assertEquals("io.netty.X.run", FramePackages.classPart("MC-BOOTSTRAP/io.netty.common@4.1.97.Final/io.netty.X.run"));
        assertEquals("a.B.c", FramePackages.classPart("LAYER PLUGIN/x@1/a.B.c"));
        assertEquals("a.B.c", FramePackages.classPart("a.B.c"));
    }

    @Test
    void builtinListHasNineteenAndOldPrefixes() {
        List<String> p = FramePackages.prefixes();
        assertTrue(p.size() >= 19, "at least the 19 spec items");
        assertEquals(List.of("java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "net.minecraftforge.",
                "com.mojang.", "net.neoforged.", "cpw.mods.", "org.spongepowered.", "io.netty.", "com.google.",
                "org.apache.", "org.slf4j.", "it.unimi.dsi.", "org.objectweb.asm.",
                "com.electronwill.nightconfig.", "org.openjdk."), p.subList(0, 19));
        for (String added : List.of("org.jline.", "org.h2.", "com.lmax.", "org.xnio."))
            assertTrue(p.contains(added), added);
        for (String old : List.of("java.", "jdk.", "sun.", "javax.", "net.minecraft", "com.mojang",
                "net.neoforged", "cpw.mods", "org.spongepowered"))
            assertTrue(p.stream().anyMatch(x -> x.startsWith(old)), old);
    }

    @Test
    void classPartDropsHiddenClassSuffix() {
        assertEquals("com.mojang.serialization.MapDecoder$$Lambda.apply",
                FramePackages.classPart("datafixerupper@8.0.16/com.mojang.serialization.MapDecoder$$Lambda/0x000071e75f9e0450.apply"));
        assertEquals("net.minecraft.X$$Lambda.accept",
                FramePackages.classPart("net.minecraft.X$$Lambda/0x00007f590d7a4f48.accept"));
        assertEquals("a.B.c", FramePackages.classPart("m@1/a.B.c"));
    }

    @Test
    void caseIgnored() {
        assertTrue(FramePackages.isFramework("IO.Netty.X"));
    }
}
