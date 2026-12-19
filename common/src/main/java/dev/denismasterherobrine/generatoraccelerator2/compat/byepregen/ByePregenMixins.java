package dev.denismasterherobrine.generatoraccelerator2.compat.byepregen;

import dev.denismasterherobrine.generatoraccelerator2.compat.Takeover;

/**
 * ByePregen's mixins (the rules in {@link Takeover}). Contains no Minecraft types, because the mixin plugin reads it.
 *
 * <p>ByePregen's Arena gives every new chunk a subclass of {@code PalettedContainer} that keeps the blocks in storage of its own. The
 * {@code data} field GA2 reads and writes is one dummy shared by all of them. GA2's ores and trees went there and were lost. No method
 * of {@code PalettedContainer} changes, so no hook notices. The Arena mixins are therefore cancelled even with {@code takeOver = false}.
 *
 * <p>Kept: the accessors and raw id lookups (nothing but added interfaces), and ByePregen's optional light engine and chunk ticking.
 * None of the kept code casts to an interface of a cancelled mixin.
 */
public final class ByePregenMixins {
    private ByePregenMixins() {}

    public static final String MOD_ID = "byepregen";
    public static final String PACKAGE = "com.moepus.byepregen.mixin.";
}
