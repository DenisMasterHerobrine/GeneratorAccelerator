package dev.denismasterherobrine.generatoraccelerator2.compat.bclib;

/**
 * BCLib's template features ({@code TemplateFeature}). Each placement reads its template through {@code StructureNBT.readStructureFromJar},
 * which memoizes the template per location in a static {@code HashMap} ({@code READER_CACHE}): {@code containsKey}, {@code get} and
 * {@code put}, nothing else, read in 20.0.9. A location gets the same template whichever placement reads it first, and a failed read
 * keeps a null. GA2 swaps in a synchronized map ({@code mixin.StructureNbtCacheMixin}), which keeps nulls, so the features no longer
 * place one at a time.
 *
 * <p>BCLib's surface conditions ({@code RoughNoiseCondition}, {@code ThresholdCondition}, {@code VolumeThresholdCondition}) draw
 * from random sources shared by every test, so their answers depend on the order of the tests. They keep running as objects.
 */
public final class BCLibTemplates {
    private BCLibTemplates() {}

    public static final String MOD_ID = "bclib";
    /** The memo, as the scan names fields. */
    public static final String READER_CACHE = "org/betterx/bclib/api/v2/levelgen/structures/StructureNBT.READER_CACHE";
}
