package org.lts.litematicaplus.engine;

import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import java.util.Arrays;
import java.util.Map;
import net.minecraft.world.item.Item;
import org.lts.litematicaplus.verify.MismatchType;
import org.lts.litematicaplus.verify.SectionVerdict;
import org.lts.litematicaplus.world.GhostSection;
import org.lts.litematicaplus.world.LayerRange;

public final class ScopeTally {
    private static final int[] NONE = new int[0];
    private static final int UNKNOWN = MismatchType.UNKNOWN.ordinal();
    private static final int CORRECT = MismatchType.CORRECT.ordinal();
    private static final int WRONG_STATE = MismatchType.WRONG_STATE.ordinal();
    static final ScopeTally EMPTY = new ScopeTally(new int[MismatchType.VALUES.length], 0, NONE, NONE, NONE, NONE, Map.of());

    final int[] counts;
    final int blocks;
    final int[] paletteIndices;
    final int[] totals;
    final int[] correct;
    final int[] restate;
    final Map<Item, Long> creditedMaterials;

    private ScopeTally(int[] counts, int blocks, int[] paletteIndices, int[] totals, int[] correct, int[] restate,
            Map<Item, Long> creditedMaterials) {
        this.counts = counts;
        this.blocks = blocks;
        this.paletteIndices = paletteIndices;
        this.totals = totals;
        this.correct = correct;
        this.restate = restate;
        this.creditedMaterials = creditedMaterials;
    }

    public int count(MismatchType type) {
        return this.counts[type.ordinal()];
    }

    public int blocks() {
        return this.blocks;
    }

    static final class Scratch {
        private int[] totals = NONE;
        private int[] correct = NONE;
        private int[] restate = NONE;
        private int[] touched = new int[64];
        private int touchedCount;

        private void ensure(int size) {
            if (this.totals.length < size) {
                this.totals = new int[size];
                this.correct = new int[size];
                this.restate = new int[size];
            }
        }

        private void touch(int index) {
            if (this.totals[index] == 0 && this.correct[index] == 0 && this.restate[index] == 0) {
                if (this.touchedCount == this.touched.length) {
                    this.touched = Arrays.copyOf(this.touched, this.touched.length * 2);
                }
                this.touched[this.touchedCount++] = index;
            }
        }
    }

    public static ScopeTally compute(GhostSection section, boolean[] solid, SectionVerdict verdict, LayerRange scope,
            int originX, int originY, int originZ) {
        return compute(section, solid, verdict, scope, originX, originY, originZ, new Scratch());
    }

    static ScopeTally compute(GhostSection section, boolean[] solid, SectionVerdict verdict, LayerRange scope,
            int originX, int originY, int originZ, Scratch scratch) {
        return compute(section, solid, verdict, scope, originX, originY, originZ, scratch, true);
    }

    static ScopeTally compute(GhostSection section, boolean[] solid, SectionVerdict verdict, LayerRange scope,
            int originX, int originY, int originZ, Scratch scratch, boolean includeCredits) {
        if (section == null || !scope.intersects(originX, originY, originZ, originX + 15, originY + 15, originZ + 15)) {
            return EMPTY;
        }
        boolean whole = scope.encloses(originX, originY, originZ, originX + 15, originY + 15, originZ + 15);
        short[] raw = section.raw();
        boolean verified = verdict != null;
        byte[] categories = verified ? verdict.categories() : null;
        boolean known = verified && verdict.worldKnown();
        int[] counts = new int[MismatchType.VALUES.length];
        scratch.ensure(solid.length);
        int[] totals = scratch.totals;
        int[] correct = scratch.correct;
        int[] restate = scratch.restate;
        scratch.touchedCount = 0;
        int blocks = 0;
        for (int index = 0; index < GhostSection.VOLUME; index++) {
            short value = raw[index];
            if (value == GhostSection.OUTSIDE) {
                continue;
            }
            if (!whole && !scope.contains(originX + (index & 15), originY + (index >> 8), originZ + (index >> 4 & 15))) {
                continue;
            }
            int paletteIndex = value & 0xFFFF;
            if (paletteIndex >= solid.length) {
                continue;
            }
            boolean isSolid = solid[paletteIndex];
            if (isSolid) {
                blocks++;
            }
            if (paletteIndex != 0) {
                scratch.touch(paletteIndex);
                totals[paletteIndex]++;
            }
            if (known) {
                int category = categories[index];
                counts[category]++;
                if (category == CORRECT && paletteIndex != 0) {
                    correct[paletteIndex]++;
                } else if (category == WRONG_STATE && paletteIndex != 0) {
                    restate[paletteIndex]++;
                }
            } else if (isSolid && verified) {
                counts[UNKNOWN]++;
            }
        }
        int distinct = scratch.touchedCount;
        int[] indices = distinct == 0 ? NONE : new int[distinct];
        int[] packedTotals = distinct == 0 ? NONE : new int[distinct];
        int[] packedCorrect = distinct == 0 ? NONE : new int[distinct];
        int[] packedRestate = distinct == 0 ? NONE : new int[distinct];
        for (int i = 0; i < distinct; i++) {
            int paletteIndex = scratch.touched[i];
            indices[i] = paletteIndex;
            packedTotals[i] = totals[paletteIndex];
            packedCorrect[i] = correct[paletteIndex];
            packedRestate[i] = restate[paletteIndex];
            totals[paletteIndex] = 0;
            correct[paletteIndex] = 0;
            restate[paletteIndex] = 0;
        }
        scratch.touchedCount = 0;
        Map<Item, Long> credits = Map.of();
        if (includeCredits && known && !verdict.creditedMaterials().isEmpty()) {
            if (whole) {
                credits = verdict.creditedMaterials();
            } else {
                Reference2LongOpenHashMap<Item> scoped = new Reference2LongOpenHashMap<>();
                verdict.forEachCredit((index, item, count) -> {
                    if (scope.contains(originX + (index & 15), originY + (index >> 8), originZ + (index >> 4 & 15))) {
                        scoped.addTo(item, count);
                    }
                });
                credits = Map.copyOf(scoped);
            }
        }
        return new ScopeTally(counts, blocks, indices, packedTotals, packedCorrect, packedRestate, credits);
    }
}
