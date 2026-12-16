package org.lts.litematicaplus.gui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.Session;
import org.lts.litematicaplus.compat.AxiomActions;
import org.lts.litematicaplus.compat.AxiomBridge;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.schematic.EmbeddedPlacement;
import org.lts.litematicaplus.schematic.SchematicIo;
import org.lts.litematicaplus.schematic.SchematicTrim;
import org.lts.litematicaplus.selection.AreaBox;
import org.lts.litematicaplus.selection.SchematicCapture;
import org.lts.litematicaplus.selection.SelectionManager;
import org.lts.litematicaplus.util.Notify;
import org.lts.litematicaplus.util.Workers;

final class AreaView extends TabView {
    private static String fileName = "";
    private static boolean embedPlacement;
    private static String[] placeFields = {"", "", ""};
    private static boolean placeEdited;
    private static Rotation placeRotation = Rotation.NONE;
    private static Mirror placeMirror = Mirror.NONE;

    private ListPanel<AreaBox> list;
    private FlatButton saveButton;
    private Component status = Component.empty();
    private int statusColor = Theme.TEXT_DIM;
    private boolean overwriteArmed;
    private BasicFileAttributes overwriteStamp;
    private boolean saving;
    private int detailX;
    private int detailWidth;
    private int cornerTop;
    private static final int CORNER_HEADER = 15;
    private static final int CORNER_GAP = 2;
    private final boolean[] invalidCorners = new boolean[2];
    private int saveTop;
    private int axiomTop;
    private int placeTop;
    private int coverageTicks;
    private long missingChunks;
    private long totalChunks;

    @Override
    void tick() {
        if (--this.coverageTicks > 0) {
            return;
        }
        this.coverageTicks = 20;
        this.missingChunks = 0L;
        this.totalChunks = 0L;
        if (this.minecraft.level == null || this.minecraft.hasSingleplayerServer()) {
            return;
        }
        it.unimi.dsi.fastutil.longs.LongSet seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        for (AreaBox box : SelectionManager.get().completeBoxes()) {
            for (int chunkZ = box.minZ() >> 4; chunkZ <= box.maxZ() >> 4 && seen.size() < 65536; chunkZ++) {
                for (int chunkX = box.minX() >> 4; chunkX <= box.maxX() >> 4 && seen.size() < 65536; chunkX++) {
                    if (seen.add(net.minecraft.world.level.ChunkPos.pack(chunkX, chunkZ))) {
                        this.totalChunks++;
                        if (!this.minecraft.level.getChunkSource().hasChunk(chunkX, chunkZ)) {
                            this.missingChunks++;
                        }
                    }
                }
            }
        }
    }

    AreaView(HubScreen screen) {
        super(screen);
    }

    @Override
    Component summary() {
        SelectionManager selection = SelectionManager.get();
        return tr("litematicaplus.area.summary", selection.boxes().size(), selection.totalVolume());
    }

    @Override
    void init() {
        SelectionManager selection = SelectionManager.get();
        int listWidth = Math.max(68, this.width * 34 / 100);
        this.invalidCorners[0] = this.invalidCorners[1] = false;
        this.detailX = this.left + listWidth + Theme.GAP;
        this.detailWidth = this.width - listWidth - Theme.GAP;
        int buttonsY = this.top + this.height - Theme.CONTROL_HEIGHT;
        int boxesActionWidth = this.font.width(tr("litematicaplus.area.add_box"))
                + this.font.width(tr("litematicaplus.area.remove_box")) + Theme.GAP + 20;
        boolean stackBoxActions = listWidth < boxesActionWidth;
        int addBoxY = stackBoxActions ? buttonsY - Theme.CONTROL_HEIGHT - 4 : buttonsY;
        this.list = add(new ListPanel<AreaBox>(this.left, this.top, listWidth, addBoxY - this.top - 4,
                Theme.ROW_HEIGHT, tr("litematicaplus.tab.area"), this::renderRow)
                .describe(AreaBox::name)
                .onSelect(box -> {
                    selection.select(selection.boxes().indexOf(box));
                    this.screen.refresh();
                })
                .empty(tr("litematicaplus.area.empty_title"), tr("litematicaplus.area.empty_hint")));
        this.list.setItems(new ArrayList<>(selection.boxes()));
        this.list.select(selection.boxes().isEmpty() ? -1 : selection.selectedIndex());
        int half = (listWidth - Theme.GAP) / 2;
        add(FlatButton.secondary(this.left, addBoxY, stackBoxActions ? listWidth : half,
                tr("litematicaplus.area.add_box"), button -> {
            selection.addBox();
            this.screen.refresh();
        }));
        int removeX = stackBoxActions ? this.left : this.left + half + Theme.GAP;
        FlatButton remove = add(FlatButton.danger(removeX, buttonsY, this.left + listWidth - removeX,
                tr("litematicaplus.area.remove_box"), button -> {
                    selection.removeSelected();
                    this.screen.refresh();
                }));
        remove.active = selection.selectedBox() != null;
        int x = this.detailX;
        int y = this.top;
        int cornersBottom = this.top;
        AreaBox box = selection.selectedBox();
        if (box != null) {
            EditBox name = field(x, y, this.detailWidth, box.name(), tr("litematicaplus.area.box_name"), 64);
            name.setResponder(value -> {
                box.setName(value.strip());
                selection.notifyChanged();
            });
            y += Theme.CONTROL_HEIGHT + 4;
            this.cornerTop = y;
            y = cornerRow(x, y + CORNER_HEADER, box, true);
            y = cornerRow(x, y + CORNER_HEADER, box, false);
            cornersBottom = y;
        } else {
            this.cornerTop = 0;
        }
        this.saveTop = this.top + this.height - Theme.CONTROL_HEIGHT * 2 - 4 - 22;
        this.placeTop = 0;
        int above = this.saveTop;
        int placeTop = this.saveTop - Theme.CONTROL_HEIGHT * 2 - 2 - 4 - 11;
        if (placeTop >= cornersBottom + 2) {
            this.placeTop = placeTop;
            addPlacementRow(x, placeTop + 11);
            above = placeTop;
        }
        this.axiomTop = 0;
        int axiomTop = above - Theme.CONTROL_HEIGHT - 4 - 11;
        if (AxiomBridge.available() && axiomTop >= cornersBottom + 2) {
            this.axiomTop = axiomTop;
            addAxiomRow(x, axiomTop + 11);
        }
        int saveWidth = Math.min(110, Math.max(this.detailWidth / 3,
                Math.min(this.detailWidth - 54, this.font.width(tr("litematicaplus.area.save")) + 16)));
        boolean stackSave = this.detailWidth < 200;
        int trimWidth = stackSave ? this.detailWidth - saveWidth - Theme.GAP : Math.min(110, this.detailWidth / 3);
        int trimX = stackSave ? x : x + this.detailWidth - trimWidth;
        int trimY = stackSave ? buttonsY : this.saveTop + 11;
        EditBox file = field(x, this.saveTop + 11, stackSave ? this.detailWidth : this.detailWidth - trimWidth - Theme.GAP,
                fileName, tr("litematicaplus.area.file_name"), 80);
        FlatButton trim = add(FlatButton.toggle(trimX, trimY, trimWidth, tr("litematicaplus.area.trim"), () -> LitematicaPlusConfig.current().trimOnSave, button -> {
                    LitematicaPlusConfig config = LitematicaPlusConfig.currentCopy();
                    config.trimOnSave = !config.trimOnSave;
                    LitematicaPlusConfig.save(config);
                }));
        if (stackSave) {
            trim.withCompactBadge();
            if (this.font.width(trim.getMessage()) + 28 > trimWidth) {
                trim.withDisplayLabel(tr("litematicaplus.compact.area.trim"));
            }
        }
        trim.withHint(tr("litematicaplus.area.trim.tip"));
        file.setResponder(value -> {
            fileName = value;
            disarmOverwrite();
            updateSave();
        });
        this.saveButton = add(FlatButton.primary(x + this.detailWidth - saveWidth,
                this.top + this.height - Theme.CONTROL_HEIGHT, saveWidth,
                tr(this.overwriteArmed ? "litematicaplus.area.replace" : "litematicaplus.area.save"), button -> save()));
        updateSave();
    }

    private void addPlacementRow(int x, int y) {
        if (embedPlacement && !placeEdited) {
            fillPlacementFromSelection();
        }
        boolean compact = this.detailWidth < 204;
        int turnWidth = compact ? Math.min(26, this.detailWidth / 5)
                : Math.min(Math.max(48, this.detailWidth / 4), (this.detailWidth - 2 * Theme.GAP) / 3);
        int mirrorWidth = compact ? Math.min(51, this.detailWidth * 36 / 100) : turnWidth;
        int toggleWidth = this.detailWidth - turnWidth - mirrorWidth - 2 * Theme.GAP;
        int cell = (this.detailWidth - Theme.GAP * 2) / 3;
        FlatButton toggle = add(FlatButton.toggle(x, y, toggleWidth, tr("litematicaplus.area.place_embed"),
                () -> embedPlacement, button -> {
                    embedPlacement = !embedPlacement;
                    if (embedPlacement) {
                        placeEdited = false;
                        fillPlacementFromSelection();
                    }
                    this.screen.refresh();
                }));
        if (compact) {
            toggle.withDisplayLabel(tr("litematicaplus.compact.area.place_embed")).withCompactBadge();
        }
        toggle.withHint(tr("litematicaplus.area.place_embed.tip"));
        int fieldY = y + Theme.CONTROL_HEIGHT + 2;
        for (int axis = 0; axis < 3; axis++) {
            int index = axis;
            int fieldWidth = axis == 2 ? this.detailWidth - (cell + Theme.GAP) * 2 : cell;
            EditBox field = field(x + axis * (cell + Theme.GAP), fieldY, fieldWidth, placeFields[axis],
                    Component.literal(axis == 0 ? "X" : axis == 1 ? "Y" : "Z"), 9);
            field.setTooltip(Tooltip.create(tr("litematicaplus.area.place_coordinate.tip")));
            field.setEditable(embedPlacement);
            field.setResponder(value -> {
                if (!value.equals(placeFields[index])) {
                    placeFields[index] = value;
                    placeEdited = true;
                }
                parse(field);
            });
            if (embedPlacement) {
                parse(field);
            }
        }
        int turnX = x + toggleWidth + Theme.GAP;
        FlatButton rotate = add(FlatButton.secondary(turnX, y, turnWidth,
                tr("litematicaplus.rotation." + placeRotation.name().toLowerCase(Locale.ROOT)), button -> {
                    placeRotation = placeRotation.getRotated(Rotation.CLOCKWISE_90);
                    this.screen.refresh();
                }));
        rotate.active = embedPlacement;
        if (compact) {
            int degrees = switch (placeRotation) {
                case NONE -> 0;
                case CLOCKWISE_90 -> 90;
                case CLOCKWISE_180 -> 180;
                case COUNTERCLOCKWISE_90 -> 270;
            };
            rotate.withDisplayLabel(Component.literal(degrees + "\u00b0"));
        }
        int mirrorX = turnX + turnWidth + Theme.GAP;
        FlatButton mirror = add(FlatButton.secondary(mirrorX, y, x + this.detailWidth - mirrorX,
                tr("litematicaplus.mirror." + placeMirror.name().toLowerCase(Locale.ROOT)), button -> {
                    Mirror[] values = Mirror.values();
                    placeMirror = values[(placeMirror.ordinal() + 1) % values.length];
                    this.screen.refresh();
                }));
        mirror.active = embedPlacement;
        if (compact) {
            mirror.withDisplayLabel(placeMirror == Mirror.NONE ? tr("litematicaplus.compact.area.mirror_off")
                    : tr("litematicaplus.compact.area.mirror_axis", placeMirror == Mirror.LEFT_RIGHT ? "Z" : "X"));
        }
    }

    private static void fillPlacementFromSelection() {
        List<AreaBox> boxes = SelectionManager.get().completeBoxes();
        if (boxes.isEmpty()) {
            placeFields = new String[] {"", "", ""};
            return;
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        for (AreaBox box : boxes) {
            minX = Math.min(minX, box.minX());
            minY = Math.min(minY, box.minY());
            minZ = Math.min(minZ, box.minZ());
        }
        placeFields = new String[] {Integer.toString(minX), Integer.toString(minY), Integer.toString(minZ)};
    }

    private EmbeddedPlacement placementToEmbed() {
        if (!embedPlacement) {
            return null;
        }
        if (!placeEdited) {
            fillPlacementFromSelection();
        }
        int[] values = new int[3];
        for (int axis = 0; axis < 3; axis++) {
            try {
                values[axis] = Integer.parseInt(placeFields[axis].strip());
            } catch (NumberFormatException exception) {
                return null;
            }
            if (values[axis] < -30000000 || values[axis] > 30000000) {
                return null;
            }
        }
        return EmbeddedPlacement.at(values[0], values[1], values[2], placeRotation, placeMirror,
                Session.dimension(this.minecraft), Session.world(this.minecraft));
    }

    private void addAxiomRow(int x, int y) {
        int third = (this.detailWidth - Theme.GAP * 2) / 3;
        FlatButton take = add(FlatButton.secondary(x, y, third, tr("litematicaplus.axiom.take_selection"), button -> {
            Component message = AxiomActions.importSelection();
            this.screen.refresh();
            setStatus(message, Theme.TEXT_DIM);
        }));
        take.setTooltip(Tooltip.create(tr("litematicaplus.axiom.take_selection.tip")));
        FlatButton give = add(FlatButton.secondary(x + third + Theme.GAP, y, third, tr("litematicaplus.axiom.give_selection"),
                button -> setStatus(AxiomActions.selectAreas(SelectionManager.get().completeBoxes()), Theme.TEXT_DIM)));
        give.setTooltip(Tooltip.create(tr("litematicaplus.axiom.give_selection.tip")));
        give.active = !SelectionManager.get().completeBoxes().isEmpty();
        FlatButton clipboard = add(FlatButton.secondary(x + (third + Theme.GAP) * 2, y,
                this.detailWidth - (third + Theme.GAP) * 2, tr("litematicaplus.axiom.save_clipboard"),
                button -> saveAxiomClipboard()));
        clipboard.setTooltip(Tooltip.create(tr("litematicaplus.axiom.save_clipboard.tip")));
    }

    private void saveAxiomClipboard() {
        if (this.saving) {
            return;
        }
        String name = cleanName(fileName);
        if (name.isEmpty()) {
            name = "axiom_clipboard";
        }
        Path directory = PlacementManager.schematicsDirectory();
        Path target = directory.resolve(name + SchematicIo.LITEMATIC_EXTENSION);
        for (int suffix = 2; Files.exists(target); suffix++) {
            target = directory.resolve(name + "_" + suffix + SchematicIo.LITEMATIC_EXTENSION);
        }
        String author = LitematicaPlusConfig.current().defaultAuthor.isBlank() && this.minecraft.player != null
                ? this.minecraft.player.getGameProfile().name() : LitematicaPlusConfig.current().defaultAuthor;
        this.saving = true;
        updateSave();
        setStatus(tr("litematicaplus.area.saving"), Theme.TEXT_DIM);
        Component problem = AxiomActions.saveClipboard(this.minecraft, target, name, author, (message, saved) -> {
            this.saving = false;
            setStatus(message, saved ? Theme.SUCCESS : Theme.DANGER);
            updateSave();
        });
        if (problem != null) {
            this.saving = false;
            setStatus(problem, Theme.WARNING);
            updateSave();
        }
    }

    static int nudged(int value, int direction, boolean shift) {
        return Math.clamp((long) value + direction * (shift ? 16L : 1L), -30000000, 30000000);
    }

    private void nudgeButton(EditBox field, Component hint, int x, int y, int width, int direction) {
        add(new FlatButton(x, y, width, CORNER_HEADER - 2, Component.literal(direction < 0 ? "-" : "+"),
                FlatButton.Style.SECONDARY, button -> {
                    Integer value = parse(field);
                    if (value != null) {
                        field.setValue(Integer.toString(nudged(value, direction, button.shiftHeld())));
                    } else {
                        this.screen.setFocused(field);
                    }
                }).withHint(hint));
    }

    private int cornerCell() {
        return (this.detailWidth - CORNER_GAP * 3) / 4;
    }

    private int cornerRow(int x, int y, AreaBox box, boolean first) {
        SelectionManager selection = SelectionManager.get();
        BlockPos corner = first ? box.corner1() : box.corner2();
        int cell = cornerCell();
        int nudgeWidth = Math.min(20, (cell - 8) / 2);
        EditBox[] fields = new EditBox[3];
        for (int axis = 0; axis < 3; axis++) {
            String value = corner == null ? "" : Integer.toString(axis == 0 ? corner.getX() : axis == 1 ? corner.getY() : corner.getZ());
            int fieldX = x + axis * (cell + CORNER_GAP);
            String name = "XYZ".substring(axis, axis + 1);
            fields[axis] = field(fieldX, y, cell, value, Component.literal(name), 9);
            Component hint = tr("litematicaplus.area.nudge", first ? 1 : 2, name);
            fields[axis].setTooltip(Tooltip.create(hint));
            nudgeButton(fields[axis], hint, fieldX, y - CORNER_HEADER, nudgeWidth, -1);
            nudgeButton(fields[axis], hint, fieldX + cell - nudgeWidth, y - CORNER_HEADER, nudgeWidth, 1);
        }
        for (EditBox field : fields) {
            field.setResponder(ignored -> {
                Integer px = parse(fields[0]);
                Integer py = parse(fields[1]);
                Integer pz = parse(fields[2]);
                boolean valid = px != null && py != null && pz != null;
                this.invalidCorners[first ? 0 : 1] = !valid;
                if (valid) {
                    BlockPos pos = new BlockPos(px, py, pz);
                    if (first) {
                        box.setCorner1(pos);
                    } else {
                        box.setCorner2(pos);
                    }
                    selection.notifyChanged();
                }
                disarmOverwrite();
                updateSave();
            });
        }
        int hereX = x + (cell + CORNER_GAP) * 3;
        FlatButton here = add(FlatButton.secondary(hereX, y, x + this.detailWidth - hereX,
                tr("litematicaplus.area.here"), button -> {
                    if (this.minecraft.player != null) {
                        selection.setCorner(first, this.minecraft.player.blockPosition());
                        this.screen.refresh();
                    }
                }));
        here.active = this.minecraft.player != null;
        return y + Theme.CONTROL_HEIGHT + 2;
    }

    private static Integer parse(EditBox field) {
        String text = field.getValue().strip();
        try {
            int value = Integer.parseInt(text);
            if (value < -30000000 || value > 30000000) {
                throw new NumberFormatException();
            }
            field.setTextColor(Theme.TEXT);
            return value;
        } catch (NumberFormatException exception) {
            field.setTextColor(Theme.DANGER);
            return null;
        }
    }

    private void disarmOverwrite() {
        this.overwriteArmed = false;
        this.overwriteStamp = null;
        if (this.saveButton != null) {
            this.saveButton.setMessage(tr("litematicaplus.area.save"));
        }
    }

    static String cleanName(String raw) {
        String clean = raw.strip().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (clean.toLowerCase(java.util.Locale.ROOT).endsWith(SchematicIo.LITEMATIC_EXTENSION)) {
            clean = clean.substring(0, clean.length() - SchematicIo.LITEMATIC_EXTENSION.length());
        }
        while (clean.endsWith(".") || clean.endsWith(" ")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")) {
            clean = "_" + clean;
        }
        return clean;
    }

    private void updateSave() {
        if (this.saveButton != null) {
            this.saveButton.active = !this.saving && !this.invalidCorners[0] && !this.invalidCorners[1]
                    && !cleanName(fileName).isEmpty()
                    && !SelectionManager.get().completeBoxes().isEmpty() && this.minecraft.level != null;
        }
    }

    private Component saveBlockedHint() {
        var boxes = SelectionManager.get().boxes();
        if (boxes.isEmpty()) {
            return tr("litematicaplus.area.save_hint_zone");
        }
        if (boxes.stream().noneMatch(AreaBox::isComplete)) {
            return tr("litematicaplus.area.save_hint_corners");
        }
        if (this.invalidCorners[0] || this.invalidCorners[1]) {
            return tr("litematicaplus.area.save_hint_coordinates");
        }
        if (cleanName(fileName).isEmpty()) {
            return tr("litematicaplus.area.save_hint_name");
        }
        return null;
    }

    private void setStatus(Component message, int color) {
        this.status = message;
        this.statusColor = color;
    }

    private void save() {
        String name = cleanName(fileName);
        int selectedBoxes = SelectionManager.get().boxes().size();
        List<SchematicCapture.Box> boxes = SchematicCapture.freeze(SelectionManager.get().completeBoxes());
        if (this.invalidCorners[0] || this.invalidCorners[1] || name.isEmpty() || boxes.isEmpty() || this.minecraft.level == null) {
            setStatus(tr("litematicaplus.area.error_nothing"), Theme.DANGER);
            return;
        }
        Path target = PlacementManager.schematicsDirectory().resolve(name + SchematicIo.LITEMATIC_EXTENSION);
        BasicFileAttributes approved = null;
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (boxes.size() != selectedBoxes) {
                disarmOverwrite();
                setStatus(tr("litematicaplus.area.incomplete_overwrite", boxes.size(), selectedBoxes), Theme.WARNING);
                return;
            }
            try {
                BasicFileAttributes stamp = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!stamp.isRegularFile()) {
                    throw new IOException("Not a regular schematic file: " + target.getFileName());
                }
                if (!this.overwriteArmed || !sameFile(stamp, this.overwriteStamp)) {
                    this.overwriteArmed = true;
                    this.overwriteStamp = stamp;
                    this.saveButton.setMessage(tr("litematicaplus.area.replace"));
                    setStatus(tr("litematicaplus.area.error_exists", target.getFileName().toString()), Theme.WARNING);
                    return;
                }
                approved = stamp;
            } catch (IOException exception) {
                disarmOverwrite();
                setStatus(tr("litematicaplus.area.error_write", Notify.describe(exception)), Theme.DANGER);
                return;
            }
        }
        BasicFileAttributes approvedTarget = approved;
        EmbeddedPlacement embedded = placementToEmbed();
        if (embedPlacement && embedded == null) {
            setStatus(tr("litematicaplus.area.place_invalid"), Theme.DANGER);
            return;
        }
        disarmOverwrite();
        this.saving = true;
        updateSave();
        setStatus(tr("litematicaplus.area.saving"), Theme.TEXT_DIM);
        String author = LitematicaPlusConfig.current().defaultAuthor.isBlank() && this.minecraft.player != null
                ? this.minecraft.player.getGameProfile().name() : LitematicaPlusConfig.current().defaultAuthor;
        SchematicCapture.capture(this.minecraft, boxes, name, author, "").whenComplete((result, failure) -> {
            if (failure != null || result == null) {
                finish(tr("litematicaplus.area.error_capture", Notify.describe(failure)), Theme.DANGER);
                return;
            }
            result.schematic().metadata().placement = embedded;
            boolean trim = LitematicaPlusConfig.current().trimOnSave;
            try {
                Workers.save().execute(() -> {
                    try {
                        if (approvedTarget != null) {
                            if (result.unloadedChunks() > 0) {
                                finish(tr("litematicaplus.area.partial_overwrite", result.unloadedChunks()), Theme.WARNING);
                                return;
                            }
                            if (result.voxyChunks() > 0) {
                                finish(tr("litematicaplus.area.cache_overwrite", result.voxyChunks()), Theme.WARNING);
                                return;
                            }
                            if (!sameFile(approvedTarget, Files.readAttributes(target, BasicFileAttributes.class,
                                    LinkOption.NOFOLLOW_LINKS))) {
                                finish(tr("litematicaplus.area.changed_overwrite"), Theme.WARNING);
                                return;
                            }
                            SchematicIo.write(target, trim ? SchematicTrim.trim(result.schematic()) : result.schematic());
                        } else {
                            SchematicIo.writeNew(target, trim ? SchematicTrim.trim(result.schematic()) : result.schematic());
                        }
                        long blocks = result.schematic().metadata().totalBlocks;
                        this.minecraft.execute(() -> PlacementManager.get().invalidate(target));
                        String file = target.getFileName().toString();
                        Component saved = result.unloadedChunks() > 0
                                ? tr("litematicaplus.area.saved_partial", blocks, file, result.unloadedChunks())
                                : result.voxyChunks() > 0 ? tr("litematicaplus.area.saved_voxy", blocks, file, result.voxyChunks())
                                : tr("litematicaplus.area.saved", blocks, file);
                        boolean complete = result.unloadedChunks() == 0 && result.voxyChunks() == 0 && boxes.size() == selectedBoxes;
                        finish(tr("litematicaplus.area.coverage", boxes.size(), selectedBoxes, saved),
                                complete ? Theme.SUCCESS : Theme.WARNING);
                    } catch (Throwable exception) {
                        LitematicaPlusClient.LOGGER.error("Could not save schematic {}", target, exception);
                        finish(tr("litematicaplus.area.error_write", Notify.describe(exception)), Theme.DANGER);
                    }
                });
            } catch (Throwable exception) {
                finish(tr("litematicaplus.area.error_write", Notify.describe(exception)), Theme.DANGER);
            }
        });
    }

    private static boolean sameFile(BasicFileAttributes first, BasicFileAttributes second) {
        return first != null && second != null && first.isRegularFile() && second.isRegularFile()
                && first.size() == second.size() && first.lastModifiedTime().equals(second.lastModifiedTime())
                && Objects.equals(first.fileKey(), second.fileKey());
    }

    private void finish(Component message, int color) {
        this.minecraft.execute(() -> {
            this.saving = false;
            setStatus(message, color);
            updateSave();
            Notify.chat(message.copy().withColor(color & 0xFFFFFF));
        });
    }

    private int step(GuiGraphicsExtractor graphics, int number, Component text, int y, int limit) {
        int textX = this.detailX + 20;
        int textWidth = this.detailWidth - 20;
        int lines = this.font.split(text, textWidth).size();
        if (y + lines * 9 > limit) {
            return limit;
        }
        graphics.fill(this.detailX, y - 2, this.detailX + 13, y + 11, Theme.SURFACE_RAISED);
        graphics.outline(this.detailX, y - 2, 13, 13, Theme.BORDER);
        graphics.centeredText(this.font, Integer.toString(number), this.detailX + 7, y + 1, Theme.AMBER);
        graphics.textWithWordWrap(this.font, text, textX, y, textWidth, Theme.TEXT_DIM, false);
        return y + Math.max(13, lines * 9) + 8;
    }

    private void renderRow(GuiGraphicsExtractor graphics, Font rowFont, AreaBox box, int x, int y, int rowWidth,
            int rowHeight, boolean isSelected, boolean hovered) {
        int textY = y + (rowHeight - 8) / 2;
        String size = box.isEmpty() ? "-" : box.isComplete() ? box.sizeX() + "x" + box.sizeY() + "x" + box.sizeZ()
                : tr("litematicaplus.area.incomplete").getString();
        int sizeWidth = rowFont.width(size);
        Ui.clipped(graphics, rowFont, box.name().isBlank() ? "?" : box.name(), x + 8, textY, rowWidth - sizeWidth - 22,
                Theme.TEXT_BRIGHT);
        Ui.right(graphics, rowFont, size, x + rowWidth - 6, textY, box.isComplete() ? Theme.TEXT_DIM : Theme.WARNING);
    }

    @Override
    void extract(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (this.cornerTop > 0) {
            int cell = cornerCell();
            int hereX = this.detailX + 3 * (cell + CORNER_GAP);
            for (int row = 0; row < 2; row++) {
                int y = this.cornerTop + 3 + row * (CORNER_HEADER + Theme.CONTROL_HEIGHT + 2);
                for (int axis = 0; axis < 3; axis++) {
                    int center = this.detailX + axis * (cell + CORNER_GAP) + cell / 2;
                    graphics.centeredText(this.font, "XYZ".substring(axis, axis + 1), center, y, Theme.TEXT_BRIGHT);
                }
                Component title = tr(row == 0 ? "litematicaplus.area.corner_first" : "litematicaplus.area.corner_second");
                String shown = this.font.width(title) <= cell ? title.getString() : "#" + (row + 1);
                graphics.centeredText(this.font, shown, hereX + cell / 2, y, Theme.TEXT_BRIGHT);
            }
        } else {
            int y = this.top + 2;
            int limit = (this.axiomTop > 0 ? this.axiomTop : this.placeTop > 0 ? this.placeTop : this.saveTop) - 14;
            Component[] steps = {tr("litematicaplus.area.step1", LitematicaPlusConfig.current().toolItem),
                    tr("litematicaplus.area.step2"), tr("litematicaplus.area.step3")};
            int needed = 0;
            for (Component text : steps) {
                needed += Math.max(13, this.font.split(text, this.detailWidth - 20).size() * 9) + 8;
            }
            int introHeight = this.font.split(tr("litematicaplus.area.intro"), this.detailWidth).size() * 9 + 10;
            if (y + introHeight + needed <= limit) {
                graphics.textWithWordWrap(this.font, tr("litematicaplus.area.intro"), this.detailX, y, this.detailWidth,
                        Theme.TEXT, false);
                y += introHeight;
            }
            y = step(graphics, 1, steps[0], y, limit);
            y = step(graphics, 2, steps[1], y, limit);
            y = step(graphics, 3, steps[2], y, limit);
            if (y + 20 < limit) {
                graphics.textWithWordWrap(this.font, tr("litematicaplus.area.step_note"), this.detailX, y + 4,
                        this.detailWidth, Theme.TEXT_DIM, false);
            }
        }
        if (this.axiomTop > 0) {
            Ui.label(graphics, this.font, tr("litematicaplus.axiom.row_label"), this.detailX, this.axiomTop);
        }
        if (this.placeTop > 0) {
            Ui.label(graphics, this.font, tr("litematicaplus.area.place_label"), this.detailX, this.placeTop);
        }
        Ui.label(graphics, this.font, tr("litematicaplus.area.save_label"), this.detailX, this.saveTop);
        // The narrow layout stacks Trim beside Save. Its button would cover the old status slot.
        // Use the reserved gap between the filename field and the action row instead.
        boolean stackedSave = this.detailWidth < 200;
        int statusY = stackedSave ? this.saveTop + 11 + Theme.CONTROL_HEIGHT + 3
                : this.top + this.height - Theme.CONTROL_HEIGHT + 1;
        int statusWidth = stackedSave ? this.detailWidth : this.detailWidth - this.saveButton.getWidth() - 8;
        int statusLines = stackedSave ? 1 : 2;
        Component blocked = this.saveButton.active || this.saving ? null : saveBlockedHint();
        if (blocked != null && (this.status.getString().isEmpty() || this.statusColor == Theme.SUCCESS)) {
            Ui.wrapped(graphics, this.font, blocked, this.detailX, statusY, statusWidth, statusLines, Theme.WARNING, mouseX, mouseY);
        } else if (this.status.getString().isEmpty() && this.missingChunks > 0L && !this.saving) {
            boolean voxy = LitematicaPlusConfig.current().useWorldCache && org.lts.litematicaplus.world.WorldCache.available();
            Ui.wrapped(graphics, this.font, tr(voxy ? "litematicaplus.area.unloaded_voxy" : "litematicaplus.area.unloaded_warning",
                    this.missingChunks, this.totalChunks),
                    this.detailX, statusY, statusWidth, statusLines, Theme.WARNING, mouseX, mouseY);
        } else {
            Ui.wrapped(graphics, this.font, this.status, this.detailX, statusY, statusWidth, statusLines, this.statusColor, mouseX, mouseY);
        }
    }
}
