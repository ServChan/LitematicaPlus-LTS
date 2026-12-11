package org.lts.litematicaplus.render;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.verify.MismatchType;
import org.lts.litematicaplus.verify.SectionVerdict;
import org.lts.litematicaplus.world.GhostSection;
import org.lts.litematicaplus.world.LayerRange;
import org.lts.litematicaplus.world.WorldCache;
import org.lts.litematicaplus.world.PlacementVolume;
import org.lwjgl.system.MemoryUtil;

public final class SectionMesher {
    private static final ThreadLocal<SectionMesher> LOCAL = ThreadLocal.withInitial(SectionMesher::new);
    private static final float EXPAND = 0.002F;
    private static final float LINE_WIDTH = 2.5F;
    private static final byte MISSING = (byte) MismatchType.MISSING.ordinal();
    private static final byte EXTRA = (byte) MismatchType.EXTRA.ordinal();
    private static final byte WRONG_BLOCK = (byte) MismatchType.WRONG_BLOCK.ordinal();
    private static final byte WRONG_STATE = (byte) MismatchType.WRONG_STATE.ordinal();
    private static final byte UNKNOWN = (byte) MismatchType.UNKNOWN.ordinal();
    private static final byte NONE = (byte) MismatchType.NONE.ordinal();
    private static final int DOWN = 1;
    private static final int UP = 2;
    private static final int NORTH = 4;
    private static final int SOUTH = 8;
    private static final int WEST = 16;
    private static final int EAST = 32;
    private static final int FACE_CELLS = 6 * 16 * GreedyFaces.AREA;
    private static final int[] DX = {0, 0, 0, 0, -1, 1};
    private static final int[] DY = {-1, 1, 0, 0, 0, 0};
    private static final int[] DZ = {0, 0, -1, 1, 0, 0};
    private static final int[][] EDGE_FACES = {{0, 2}, {0, 3}, {1, 2}, {1, 3}, {4, 2}, {5, 2}, {4, 3}, {5, 3},
            {4, 0}, {5, 0}, {4, 1}, {5, 1}};

    private static final java.util.concurrent.atomic.AtomicInteger MESH_FAILURES = new java.util.concurrent.atomic.AtomicInteger();
    private final BlockVertexWriter ghost = new BlockVertexWriter(1 << 18);
    private final NativeWriter fill = new NativeWriter(1 << 14);
    private final NativeWriter lines = new NativeWriter(1 << 14);
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final IntArrayList specials = new IntArrayList();
    private final int[] faceColors = new int[FACE_CELLS];
    private final boolean[] faceUsed = new boolean[FACE_CELLS / GreedyFaces.AREA];
    private float baseX;
    private float baseY;
    private float baseZ;

    private SectionMesher() {
    }

    public static void releaseThread() {
        SectionMesher mesher = LOCAL.get();
        LOCAL.remove();
        mesher.ghost.free();
        mesher.fill.free();
        mesher.lines.free();
    }

    public static MeshResult run(SectionJob job) {
        try {
            return LOCAL.get().build(job);
        } catch (Throwable throwable) {
            return MeshResult.failed(job, throwable);
        }
    }

    private MeshResult build(SectionJob live) {
        SectionJob.Options options = live.options();
        PlacementVolume volume = live.volume();
        GhostSection section = live.section();
        SectionJob job = live;
        if (live.world() == null && live.remembered() == null && options.worldCache()) {
            WorldCache.Snapshot cached = WorldCache.section(live.level(), SectionPos.x(live.sectionKey()),
                    SectionPos.y(live.sectionKey()), SectionPos.z(live.sectionKey()));
            if (cached != null) {
                job = new SectionJob(live.sectionKey(), live.generation(), live.revision(), section, volume,
                        live.specialByPalette(), live.hiddenByPalette(), cached.world(), cached.border(), 0, live.neighbours(), null, live.layer(), live.level(),
                        live.blockModels(), live.fluidModels(), live.blockColors(), options);
            }
        } else if (live.world() != null && live.border() != null && live.unknownFaces() != 0 && options.worldCache()) {
            WorldCache.Snapshot around = WorldCache.section(live.level(), SectionPos.x(live.sectionKey()),
                    SectionPos.y(live.sectionKey()), SectionPos.z(live.sectionKey()));
            if (around != null) {
                long[] border = live.border().clone();
                for (int face = 0; face < 6; face++) {
                    if ((live.unknownFaces() & 1 << face) != 0) {
                        SectionVerdict.copyBorderFace(around.border(), border, face);
                    }
                }
                job = new SectionJob(live.sectionKey(), live.generation(), live.revision(), section, volume,
                        live.specialByPalette(), live.hiddenByPalette(), live.world(), border, 0, live.neighbours(), null, live.layer(), live.level(),
                        live.blockModels(), live.fluidModels(), live.blockColors(), options);
            }
        }
        SectionVerdict verdict = job.world() == null && job.remembered() != null ? job.remembered()
                : SectionVerdict.compute(section, volume.globalIds(), volume.solid(), job.world(), options.lenientStates(), options.looseBlocks(), options.soilSwap(),
                        options.trustHidden(), job.border());
        int sectionX = SectionPos.x(job.sectionKey());
        int sectionY = SectionPos.y(job.sectionKey());
        int sectionZ = SectionPos.z(job.sectionKey());
        GhostBlockView view = new GhostBlockView(volume, job.layer(), job.level());
        view.bind(sectionX, sectionY, sectionZ);
        ByteBuffer ghostData = null;
        ByteBuffer fillData = null;
        ByteBuffer lineData = null;
        int ghostVertices = 0;
        int fillVertices = 0;
        int lineVertices = 0;
        this.specials.clear();
        boolean inLayer = job.layer().intersects(sectionX << 4, sectionY << 4, sectionZ << 4,
                (sectionX << 4) + 15, (sectionY << 4) + 15, (sectionZ << 4) + 15);
        try {
            if (inLayer && options.ghostBlocks() && section.solidCount() > 0) {
                this.ghost.reset();
                this.ghost.offset((sectionX << 4) & GhostRenderer.ANCHOR_MASK, (sectionY << 4) & GhostRenderer.ANCHOR_MASK,
                        (sectionZ << 4) & GhostRenderer.ANCHOR_MASK);
                buildGhost(job, verdict, view, sectionX << 4, sectionY << 4, sectionZ << 4);
                ghostVertices = this.ghost.vertices();
                ghostData = this.ghost.copy();
            }
            if (inLayer && options.overlay() && verdict.worldKnown() && verdict.errors() > 0
                    && (live.world() != null || options.throughWalls())) {
                this.fill.reset();
                this.lines.reset();
                this.baseX = (sectionX << 4) & GhostRenderer.ANCHOR_MASK;
                this.baseY = (sectionY << 4) & GhostRenderer.ANCHOR_MASK;
                this.baseZ = (sectionZ << 4) & GhostRenderer.ANCHOR_MASK;
                buildOverlay(job, verdict, view, sectionX << 4, sectionY << 4, sectionZ << 4);
                fillVertices = this.fill.size() / 16;
                lineVertices = this.lines.size() / 24;
                fillData = this.fill.copy();
                lineData = this.lines.copy();
            }
        } catch (RuntimeException | LinkageError exception) {
            MemoryUtil.memFree(ghostData);
            MemoryUtil.memFree(fillData);
            MemoryUtil.memFree(lineData);
            ghostData = null;
            fillData = null;
            lineData = null;
            ghostVertices = 0;
            fillVertices = 0;
            lineVertices = 0;
            this.specials.clear();
            java.util.Arrays.fill(this.faceColors, 0);
            java.util.Arrays.fill(this.faceUsed, false);
            if (MESH_FAILURES.getAndIncrement() < 5) {
                LitematicaPlusClient.LOGGER.error("Could not mesh a schematic section; it keeps its verdict without a mesh",
                        exception);
            }
        } catch (Throwable throwable) {
            MemoryUtil.memFree(ghostData);
            MemoryUtil.memFree(fillData);
            MemoryUtil.memFree(lineData);
            throw throwable;
        }
        return new MeshResult(job.sectionKey(), job.generation(), job.revision(), verdict,
                this.specials.toIntArray(), ghostData, ghostVertices, fillData, fillVertices, lineData, lineVertices, null);
    }

    private void buildGhost(SectionJob job, SectionVerdict verdict, GhostBlockView view, int originX, int originY,
            int originZ) {
        PlacementVolume volume = job.volume();
        BlockState[] palette = volume.palette();
        boolean[] solid = volume.solid();
        boolean[] special = job.specialByPalette();
        boolean[] hidden = job.hiddenByPalette();
        short[] raw = job.section().raw();
        byte[] categories = verdict.categories();
        LayerRange layer = job.layer();
        boolean colliding = job.options().renderColliding();
        boolean errorsOnly = job.options().ghostErrorsOnly();
        BlockModelLighter.enableCaching();
        try {
            ModelBlockRenderer blockRenderer = new ModelBlockRenderer(true, true, job.blockColors());
            FluidRenderer fluidRenderer = new FluidRenderer(job.fluidModels());
            BlockQuadOutput output = this.ghost::putBlockBakedQuad;
            FluidRenderer.Output fluidOutput = (layerType, x, y, z, quad, color, brightness, light) ->
                    this.ghost.putFluidQuad(x, y, z, quad, color, brightness, light);
            for (int index = 0; index < GhostSection.VOLUME; index++) {
                short value = raw[index];
                if (value == GhostSection.OUTSIDE) {
                    continue;
                }
                int paletteIndex = value & 0xFFFF;
                if (!solid[paletteIndex] || paletteIndex < hidden.length && hidden[paletteIndex]) {
                    continue;
                }
                byte category = categories[index];
                boolean wrong = category == WRONG_BLOCK || category == WRONG_STATE;
                boolean render = errorsOnly ? wrong : category == MISSING || category == UNKNOWN || colliding && wrong;
                if (!render) {
                    continue;
                }
                int x = index & 15;
                int z = index >> 4 & 15;
                int y = index >> 8;
                if (!layer.contains(originX + x, originY + y, originZ + z)) {
                    continue;
                }
                BlockState state = palette[paletteIndex];
                this.cursor.set(originX + x, originY + y, originZ + z);
                FluidState fluidState = state.getFluidState();
                if (!fluidState.isEmpty()) {
                    fluidRenderer.tesselate(view, this.cursor, fluidOutput, state, fluidState);
                }
                if (state.getRenderShape() == RenderShape.MODEL) {
                    blockRenderer.tesselateBlock(output, x, y, z, view, this.cursor, state,
                            job.blockModels().get(state), state.getSeed(this.cursor));
                }
                if (special != null && paletteIndex < special.length && special[paletteIndex]) {
                    this.specials.add(index);
                    this.specials.add(paletteIndex);
                }
            }
        } finally {
            BlockModelLighter.clearCache();
        }
    }

    private void buildOverlay(SectionJob job, SectionVerdict verdict, GhostBlockView view, int originX, int originY,
            int originZ) {
        SectionJob.Options options = job.options();
        byte[] categories = withoutHidden(job, verdict.categories());
        LayerRange layer = job.layer();
        boolean layered = !layer.unrestricted();
        BlockState[] world = job.world();
        long[] border = job.border();
        boolean surfaceOnly = !options.throughWalls() && world != null;
        byte[][] planes = job.neighbours();
        for (int index = 0; index < GhostSection.VOLUME; index++) {
            byte category = categories[index];
            if (!shown(category, options)) {
                continue;
            }
            int x = index & 15;
            int z = index >> 4 & 15;
            int y = index >> 8;
            if (layered && !layer.contains(originX + x, originY + y, originZ + z)) {
                continue;
            }
            int sameMask = 0;
            for (int face = 0; face < 6; face++) {
                if (same(categories, planes, view, category, x + DX[face], y + DY[face], z + DZ[face], originX, originY,
                        originZ, layer, layered)) {
                    sameMask |= 1 << face;
                }
            }
            int exposed = ~sameMask & 63;
            if (exposed != 0 && surfaceOnly) {
                if ((exposed & DOWN) != 0 && SectionVerdict.covers(world, border, x, y - 1, z)) {
                    exposed &= ~DOWN;
                }
                if ((exposed & UP) != 0 && SectionVerdict.covers(world, border, x, y + 1, z)) {
                    exposed &= ~UP;
                }
                if ((exposed & NORTH) != 0 && SectionVerdict.covers(world, border, x, y, z - 1)) {
                    exposed &= ~NORTH;
                }
                if ((exposed & SOUTH) != 0 && SectionVerdict.covers(world, border, x, y, z + 1)) {
                    exposed &= ~SOUTH;
                }
                if ((exposed & WEST) != 0 && SectionVerdict.covers(world, border, x - 1, y, z)) {
                    exposed &= ~WEST;
                }
                if ((exposed & EAST) != 0 && SectionVerdict.covers(world, border, x + 1, y, z)) {
                    exposed &= ~EAST;
                }
            }
            if (exposed == 0) {
                continue;
            }
            int rgb = options.color(category) & 0xFFFFFF;
            float fillAlpha = category == MISSING ? options.fillAlpha() * 0.45F : options.fillAlpha();
            if (fillAlpha > 0.004F) {
                collectFaces(x, y, z, exposed, abgr(rgb, fillAlpha));
            }
            if (options.lineAlpha() > 0.004F) {
                int concave = 0;
                for (int edge = 0; edge < EDGE_FACES.length; edge++) {
                    int first = EDGE_FACES[edge][0];
                    int second = EDGE_FACES[edge][1];
                    boolean firstSame = (sameMask & 1 << first) != 0;
                    boolean secondSame = (sameMask & 1 << second) != 0;
                    if (firstSame == secondSame || (exposed & 1 << (firstSame ? second : first)) == 0) {
                        continue;
                    }
                    if (same(categories, planes, view, category, x + DX[first] + DX[second], y + DY[first] + DY[second],
                            z + DZ[first] + DZ[second], originX, originY, originZ, layer, layered)) {
                        concave |= 1 << edge;
                    }
                }
                emitEdges(x, y, z, exposed, concave, abgr(rgb, options.lineAlpha()));
            }
        }
        emitFaces();
    }

    private static byte[] withoutHidden(SectionJob job, byte[] categories) {
        boolean[] hidden = job.hiddenByPalette();
        boolean any = false;
        for (boolean value : hidden) {
            any |= value;
        }
        if (!any) {
            return categories;
        }
        short[] raw = job.section().raw();
        byte[] visible = categories.clone();
        for (int index = 0; index < GhostSection.VOLUME; index++) {
            short value = raw[index];
            int paletteIndex = value & 0xFFFF;
            if (value != GhostSection.OUTSIDE && paletteIndex < hidden.length && hidden[paletteIndex]) {
                visible[index] = NONE;
            }
        }
        return visible;
    }

    private static boolean shown(byte category, SectionJob.Options options) {
        if (category == MISSING) {
            return options.showMissing();
        }
        if (category == EXTRA) {
            return options.showExtra();
        }
        if (category == WRONG_BLOCK) {
            return options.showWrongBlock();
        }
        if (category == WRONG_STATE) {
            return options.showWrongState();
        }
        return false;
    }

    private static boolean same(byte[] categories, byte[][] planes, GhostBlockView view, byte category, int x, int y,
            int z, int originX, int originY, int originZ, LayerRange layer, boolean layered) {
        if (layered && !layer.contains(originX + x, originY + y, originZ + z)) {
            return false;
        }
        boolean outX = x < 0 || x > 15;
        boolean outY = y < 0 || y > 15;
        boolean outZ = z < 0 || z > 15;
        if (!outX && !outY && !outZ) {
            return categories[GhostSection.index(x, y, z)] == category;
        }
        if (planes != null && (outX ? 1 : 0) + (outY ? 1 : 0) + (outZ ? 1 : 0) == 1) {
            int face = outY ? (y < 0 ? 0 : 1) : outZ ? (z < 0 ? 2 : 3) : (x < 0 ? 4 : 5);
            byte[] plane = planes[face];
            if (plane != null) {
                int a = face < 4 ? x : z;
                int b = face < 2 ? z : y;
                return plane[a + b * 16] == category;
            }
        }
        return category == MISSING && !view.stateAt(originX + x, originY + y, originZ + z).isAir();
    }

    private static int abgr(int rgb, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255.0F)));
        return a << 24 | (rgb & 0xFF) << 16 | rgb & 0xFF00 | rgb >> 16 & 0xFF;
    }

    private void collectFaces(int x, int y, int z, int exposed, int color) {
        if ((exposed & DOWN) != 0) {
            mark(0, y, x, z, color);
        }
        if ((exposed & UP) != 0) {
            mark(1, y, x, z, color);
        }
        if ((exposed & NORTH) != 0) {
            mark(2, z, x, y, color);
        }
        if ((exposed & SOUTH) != 0) {
            mark(3, z, x, y, color);
        }
        if ((exposed & WEST) != 0) {
            mark(4, x, z, y, color);
        }
        if ((exposed & EAST) != 0) {
            mark(5, x, z, y, color);
        }
    }

    private void mark(int face, int plane, int a, int b, int color) {
        int slice = face * 16 + plane;
        this.faceUsed[slice] = true;
        this.faceColors[slice * GreedyFaces.AREA + a + b * GreedyFaces.SIDE] = color;
    }

    private void emitFaces() {
        for (int slice = 0; slice < this.faceUsed.length; slice++) {
            if (!this.faceUsed[slice]) {
                continue;
            }
            this.faceUsed[slice] = false;
            int face = slice / 16;
            int plane = slice % 16;
            GreedyFaces.merge(this.faceColors, slice * GreedyFaces.AREA,
                    (a, b, width, height, color) -> emitFace(face, plane, a, b, width, height, color));
        }
    }

    private void emitFace(int face, int plane, int a, int b, int width, int height, int color) {
        float a0 = a - EXPAND;
        float a1 = a + width + EXPAND;
        float b0 = b - EXPAND;
        float b1 = b + height + EXPAND;
        float low = plane - EXPAND;
        float high = plane + 1 + EXPAND;
        this.fill.ensure(4 * 16);
        switch (face) {
            case 0 -> {
                vertex(a0, low, b0, color);
                vertex(a1, low, b0, color);
                vertex(a1, low, b1, color);
                vertex(a0, low, b1, color);
            }
            case 1 -> {
                vertex(a0, high, b0, color);
                vertex(a0, high, b1, color);
                vertex(a1, high, b1, color);
                vertex(a1, high, b0, color);
            }
            case 2 -> {
                vertex(a0, b0, low, color);
                vertex(a0, b1, low, color);
                vertex(a1, b1, low, color);
                vertex(a1, b0, low, color);
            }
            case 3 -> {
                vertex(a0, b0, high, color);
                vertex(a1, b0, high, color);
                vertex(a1, b1, high, color);
                vertex(a0, b1, high, color);
            }
            case 4 -> {
                vertex(low, b0, a0, color);
                vertex(low, b0, a1, color);
                vertex(low, b1, a1, color);
                vertex(low, b1, a0, color);
            }
            default -> {
                vertex(high, b0, a0, color);
                vertex(high, b1, a0, color);
                vertex(high, b1, a1, color);
                vertex(high, b0, a1, color);
            }
        }
    }

    private void vertex(float x, float y, float z, int color) {
        this.fill.positionColor(this.baseX + x, this.baseY + y, this.baseZ + z, color);
    }

    private void emitEdges(int x, int y, int z, int exposed, int concave, int color) {
        float x0 = x - EXPAND;
        float y0 = y - EXPAND;
        float z0 = z - EXPAND;
        float x1 = x + 1 + EXPAND;
        float y1 = y + 1 + EXPAND;
        float z1 = z + 1 + EXPAND;
        this.lines.ensure(12 * 4 * 24);
        edge(exposed, concave, 0, x0, y0, z0, x1, y0, z0, color);
        edge(exposed, concave, 1, x0, y0, z1, x1, y0, z1, color);
        edge(exposed, concave, 2, x0, y1, z0, x1, y1, z0, color);
        edge(exposed, concave, 3, x0, y1, z1, x1, y1, z1, color);
        edge(exposed, concave, 4, x0, y0, z0, x0, y1, z0, color);
        edge(exposed, concave, 5, x1, y0, z0, x1, y1, z0, color);
        edge(exposed, concave, 6, x0, y0, z1, x0, y1, z1, color);
        edge(exposed, concave, 7, x1, y0, z1, x1, y1, z1, color);
        edge(exposed, concave, 8, x0, y0, z0, x0, y0, z1, color);
        edge(exposed, concave, 9, x1, y0, z0, x1, y0, z1, color);
        edge(exposed, concave, 10, x0, y1, z0, x0, y1, z1, color);
        edge(exposed, concave, 11, x1, y1, z0, x1, y1, z1, color);
    }

    private void edge(int exposed, int concave, int edge, float ax, float ay, float az, float bx, float by, float bz,
            int color) {
        int faces = 1 << EDGE_FACES[edge][0] | 1 << EDGE_FACES[edge][1];
        if ((exposed & faces) != faces && (concave & 1 << edge) == 0) {
            return;
        }
        byte nx = (byte) (bx > ax ? 127 : 0);
        byte ny = (byte) (by > ay ? 127 : 0);
        byte nz = (byte) (bz > az ? 127 : 0);
        float startX = this.baseX + ax;
        float startY = this.baseY + ay;
        float startZ = this.baseZ + az;
        float endX = this.baseX + bx;
        float endY = this.baseY + by;
        float endZ = this.baseZ + bz;
        this.lines.lineVertex(startX, startY, startZ, color, nx, ny, nz, LINE_WIDTH);
        this.lines.lineVertex(startX, startY, startZ, color, nx, ny, nz, LINE_WIDTH);
        this.lines.lineVertex(endX, endY, endZ, color, nx, ny, nz, LINE_WIDTH);
        this.lines.lineVertex(endX, endY, endZ, color, nx, ny, nz, LINE_WIDTH);
    }
}
