package org.lts.litematicaplus.materials;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import org.lts.litematicaplus.mhud.HudExport;
import org.lts.litematicaplus.util.Workers;

public final class MaterialExport {
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final int MAX_NAME_LENGTH = 64;

    public enum Format {
        XLSX("xlsx", false),
        CSV("csv", false),
        MARKDOWN("md", false),
        JSON("json", false),
        TSV("tsv", true),
        LITEMATICA("txt", true),
        PNG("png", true),
        SHEETS("xlsx", true);

        public static final List<Format> FILES = List.of(XLSX, CSV, MARKDOWN, JSON);
        public static final List<Format> HUD = List.of(TSV, LITEMATICA, PNG, SHEETS);

        private final String extension;
        private final boolean hud;

        Format(String extension, boolean hud) {
            this.extension = extension;
            this.hud = hud;
        }

        public String extension() {
            return this.extension;
        }

        public boolean hud() {
            return this.hud;
        }
    }

    public record Labels(String sheetSummary, String sheetNeeded, String sheetAll, String schematic, String exportedAt,
            String itemTypes, String total, String missing, String toGather, String stacks, String shulkers,
            String[] columns, String collected, String everything, String sheetRaw, String sheetSteps, String rawTotal,
            String[] rawColumns, String[] stepColumns) {
        public Labels(String sheetSummary, String sheetNeeded, String sheetAll, String schematic, String exportedAt,
                String itemTypes, String total, String missing, String toGather, String stacks, String shulkers,
                String[] columns) {
            this(sheetSummary, sheetNeeded, sheetAll, schematic, exportedAt, itemTypes, total, missing, toGather, stacks,
                    shulkers, columns, "Collected by hand", "all", "Raw materials", "Crafting", "Raw materials to get",
                    new String[] {"Item", "ID", "Needed", "From stock", "To get", "Stacks"},
                    new String[] {"Item", "ID", "Needed", "From stock", "Crafts", "Made", "Left over", "Recipe"});
        }

        public static Labels capture() {
            return new Labels(text("sheet_summary"), text("sheet_needed"), text("sheet_all"), text("schematic"),
                    text("exported_at"), text("item_types"), text("total"), text("missing"), text("to_gather"),
                    text("stacks"), text("shulkers"), new String[] {text("column.item"), text("column.id"),
                        text("column.total"), text("column.missing"), text("column.available"), text("column.to_gather"),
                        text("column.stacks"), text("column.shulkers"), text("column.stack_size")},
                    text("column.collected"), text("collected_all"), text("sheet_raw"), text("sheet_steps"),
                    text("raw_total"), new String[] {text("column.item"), text("column.id"), text("raw.column.need"),
                        text("raw.column.stock"), text("raw.column.to_get"), text("column.stacks")},
                    new String[] {text("column.item"), text("column.id"), text("raw.column.need"),
                        text("raw.column.stock"), text("raw.column.crafts"), text("raw.column.made"),
                        text("raw.column.leftover"), text("raw.column.recipe")});
        }

        private static String text(String key) {
            return Component.translatable("litematicaplus.export." + key).getString();
        }
    }

    private MaterialExport() {
    }

    public static Path directory() {
        return FabricLoader.getInstance().getGameDir().resolve("litematica-plus").resolve("materials");
    }

    public static String fileName(String title, LocalDateTime now, Format format) {
        String cleaned = title == null ? "" : title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        while (cleaned.endsWith(".")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).strip();
        }
        if (cleaned.isEmpty()) {
            cleaned = "materials";
        }
        if (cleaned.length() > MAX_NAME_LENGTH) {
            cleaned = cleaned.substring(0, MAX_NAME_LENGTH).strip();
        }
        if (format == Format.SHEETS) {
            cleaned += "_google";
        }
        return cleaned + "_" + FILE_TIME.format(now) + "." + format.extension();
    }

    public static CompletableFuture<Path> export(MaterialReport report, Labels labels, Format format, LocalDateTime now) {
        HudExport.Context context = format.hud() ? HudExport.Context.capture(report) : null;
        Path first = directory().resolve(fileName(report.title(), now, format));
        return CompletableFuture.supplyAsync(() -> {
            try {
                return writeUnique(first, target -> outputs(format, report, target),
                        target -> write(report, labels, format, target, context));
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }, Workers.io());
    }

    static List<Path> outputs(Format format, MaterialReport report, Path target) {
        return switch (format) {
            case LITEMATICA -> List.of(target, HudExport.listSidecar(target));
            case PNG -> HudExport.cardPaths(target, HudExport.pages(HudExport.lines(report).size()));
            default -> List.of(target);
        };
    }

    @FunctionalInterface
    interface ExportWriter {
        void write(Path target) throws IOException;
    }

    static Path writeUnique(Path first, Function<Path, List<Path>> outputs, ExportWriter writer) throws IOException {
        Files.createDirectories(first.toAbsolutePath().getParent());
        String name = first.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String stem = dot < 0 ? name : name.substring(0, dot);
        String extension = dot < 0 ? "" : name.substring(dot);
        for (int suffix = 1; suffix > 0; suffix++) {
            Path target = suffix == 1 ? first : first.resolveSibling(stem + "-" + suffix + extension);
            List<Path> reserved = new ArrayList<>();
            try {
                for (Path output : outputs.apply(target)) {
                    Files.createFile(output);
                    reserved.add(output);
                }
            } catch (FileAlreadyExistsException occupied) {
                removeReserved(reserved, occupied);
                if (occupied.getSuppressed().length > 0) {
                    throw occupied;
                }
                continue;
            } catch (IOException | RuntimeException failure) {
                removeReserved(reserved, failure);
                throw failure;
            }
            try {
                writer.write(target);
                return target;
            } catch (IOException | RuntimeException failure) {
                removeReserved(reserved, failure);
                throw failure;
            }
        }
        throw new IOException("No available export filename for " + first);
    }

    private static void removeReserved(List<Path> reserved, Exception failure) {
        for (Path output : reserved) {
            try {
                Files.deleteIfExists(output);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    public static void write(MaterialReport report, Labels labels, Format format, Path target) throws IOException {
        write(report, labels, format, target, format.hud() ? HudExport.Context.plain() : null);
    }

    public static void write(MaterialReport report, Labels labels, Format format, Path target, HudExport.Context context)
            throws IOException {
        HudExport.Context hud = context == null ? HudExport.Context.plain() : context;
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        switch (format) {
            case XLSX -> workbook(report, labels).write(target);
            case CSV -> Files.writeString(target, csv(report, labels), StandardCharsets.UTF_8);
            case MARKDOWN -> Files.writeString(target, markdown(report, labels), StandardCharsets.UTF_8);
            case JSON -> Files.writeString(target, json(report), StandardCharsets.UTF_8);
            case TSV -> Files.writeString(target, HudExport.tsv(report, hud.texts()), StandardCharsets.UTF_8);
            case LITEMATICA -> HudExport.writeList(report, hud.texts(), target);
            case PNG -> HudExport.writeCards(report, hud, target);
            case SHEETS -> workbook(report, labels).write(target);
        }
    }

    static XlsxWriter workbook(MaterialReport report, Labels labels) {
        XlsxWriter workbook = new XlsxWriter();
        XlsxWriter.Sheet summary = workbook.sheet(labels.sheetSummary()).widths(34, 26)
                .title(report.title())
                .blank()
                .row(labels.schematic(), report.title())
                .row(labels.exportedAt(), report.exportedAt())
                .row(labels.itemTypes(), report.rows().size())
                .row(labels.total(), report.total())
                .row(labels.missing(), report.missing())
                .row(labels.toGather(), report.toGather())
                .row(labels.stacks(), report.stacks())
                .row(labels.shulkers(), report.shulkerBoxes());
        MaterialReport.RawSection raw = report.raw();
        if (raw != null) {
            long toGet = 0L;
            for (MaterialReport.RawRow row : raw.raw()) {
                toGet += row.toGet();
            }
            summary.row(labels.rawTotal(), toGet);
        }
        table(workbook.sheet(labels.sheetNeeded()), report.needed(), labels, report.anyCollected());
        table(workbook.sheet(labels.sheetAll()), report.rows(), labels, report.anyCollected());
        if (raw != null) {
            XlsxWriter.Sheet rawSheet = workbook.sheet(labels.sheetRaw()).widths(32, 34, 12, 14, 12, 10)
                    .header(labels.rawColumns());
            for (MaterialReport.RawRow row : raw.raw()) {
                rawSheet.row(row.name(), row.id(), row.need(), row.fromStock(), row.toGet(), row.stacks());
            }
            XlsxWriter.Sheet stepSheet = workbook.sheet(labels.sheetSteps()).widths(32, 34, 12, 14, 10, 10, 12, 60)
                    .header(labels.stepColumns());
            for (MaterialReport.StepRow row : raw.steps()) {
                stepSheet.row(row.name(), row.id(), row.demand(), row.fromStock(), row.crafts(), row.produced(),
                        row.leftover(), row.recipe());
            }
        }
        return workbook;
    }

    private static String[] columns(Labels labels, boolean collected) {
        if (!collected) {
            return labels.columns();
        }
        String[] columns = Arrays.copyOf(labels.columns(), labels.columns().length + 1);
        columns[columns.length - 1] = labels.collected();
        return columns;
    }

    private static String collected(MaterialReport.Row row, Labels labels) {
        return row.marked() ? labels.everything() : Long.toString(Math.max(0L, row.collected()));
    }

    private static void table(XlsxWriter.Sheet sheet, List<MaterialReport.Row> rows, Labels labels, boolean withCollected) {
        sheet.widths(32, 34, 11, 11, 14, 12, 10, 16, 12, 16).header(columns(labels, withCollected));
        for (MaterialReport.Row row : rows) {
            if (withCollected) {
                sheet.row(row.name(), row.id(), row.total(), row.missing(), row.available(), row.toGather(), row.stacks(),
                        row.shulkerBoxes(), row.stackSize(), row.marked() ? labels.everything() : row.collected());
            } else {
                sheet.row(row.name(), row.id(), row.total(), row.missing(), row.available(), row.toGather(), row.stacks(),
                        row.shulkerBoxes(), row.stackSize());
            }
        }
    }

    static String csv(MaterialReport report, Labels labels) {
        StringBuilder out = new StringBuilder("\uFEFF");
        boolean withCollected = report.anyCollected();
        csvLine(out, columns(labels, withCollected));
        for (MaterialReport.Row row : report.rows()) {
            String[] values = {row.name(), row.id(), Long.toString(row.total()), Long.toString(row.missing()),
                Long.toString(row.available()), Long.toString(row.toGather()), Long.toString(row.stacks()),
                decimal(row.shulkerBoxes()), Integer.toString(row.stackSize())};
            if (withCollected) {
                values = Arrays.copyOf(values, values.length + 1);
                values[values.length - 1] = collected(row, labels);
            }
            csvLine(out, values);
        }
        return out.toString();
    }

    private static void csvLine(StringBuilder out, String... values) {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            String value = values[i];
            if (i < 2 && !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0) {
                value = "'" + value;
            }
            if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
                out.append('"').append(value.replace("\"", "\"\"")).append('"');
            } else {
                out.append(value);
            }
        }
        out.append("\r\n");
    }

    static String markdown(MaterialReport report, Labels labels) {
        StringBuilder out = new StringBuilder();
        out.append("# ").append(cell(report.title())).append("\n\n");
        out.append("- ").append(labels.exportedAt()).append(": ").append(report.exportedAt()).append('\n');
        out.append("- ").append(labels.total()).append(": ").append(report.total()).append('\n');
        out.append("- ").append(labels.missing()).append(": ").append(report.missing()).append('\n');
        out.append("- ").append(labels.toGather()).append(": ").append(report.toGather()).append('\n');
        out.append("- ").append(labels.stacks()).append(": ").append(report.stacks()).append('\n');
        out.append("- ").append(labels.shulkers()).append(": ").append(report.shulkerBoxes()).append("\n\n");
        boolean withCollected = report.anyCollected();
        header(out, columns(labels, withCollected));
        for (MaterialReport.Row row : report.rows()) {
            out.append("| ").append(cell(row.name())).append(" | `").append(row.id()).append("` | ").append(row.total())
                    .append(" | ").append(row.missing()).append(" | ").append(row.available()).append(" | ")
                    .append(row.toGather()).append(" | ").append(row.stacks()).append(" | ")
                    .append(decimal(row.shulkerBoxes())).append(" | ").append(row.stackSize());
            if (withCollected) {
                out.append(" | ").append(cell(collected(row, labels)));
            }
            out.append(" |\n");
        }
        MaterialReport.RawSection raw = report.raw();
        if (raw != null) {
            out.append("\n## ").append(cell(labels.sheetRaw())).append("\n\n");
            header(out, labels.rawColumns());
            for (MaterialReport.RawRow row : raw.raw()) {
                out.append("| ").append(cell(row.name())).append(" | `").append(row.id()).append("` | ").append(row.need())
                        .append(" | ").append(row.fromStock()).append(" | ").append(row.toGet()).append(" | ")
                        .append(row.stacks()).append(" |\n");
            }
            out.append("\n## ").append(cell(labels.sheetSteps())).append("\n\n");
            header(out, labels.stepColumns());
            for (MaterialReport.StepRow row : raw.steps()) {
                out.append("| ").append(cell(row.name())).append(" | `").append(row.id()).append("` | ").append(row.demand())
                        .append(" | ").append(row.fromStock()).append(" | ").append(row.crafts()).append(" | ")
                        .append(row.produced()).append(" | ").append(row.leftover()).append(" | ").append(cell(row.recipe()))
                        .append(" |\n");
            }
        }
        return out.toString();
    }

    private static void header(StringBuilder out, String[] columns) {
        out.append('|');
        for (String column : columns) {
            out.append(' ').append(cell(column)).append(" |");
        }
        out.append("\n|");
        for (int i = 0; i < columns.length; i++) {
            out.append(i < 2 ? " --- |" : " ---: |");
        }
        out.append('\n');
    }

    private static String cell(String value) {
        return value.replace("|", "\\|").replace('\n', ' ').replace('\r', ' ');
    }

    private static String decimal(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    static String json(MaterialReport report) {
        JsonObject root = new JsonObject();
        root.addProperty("schematic", report.title());
        root.addProperty("exportedAt", report.exportedAt());
        root.addProperty("total", report.total());
        root.addProperty("missing", report.missing());
        root.addProperty("toGather", report.toGather());
        root.addProperty("stacks", report.stacks());
        root.addProperty("shulkerBoxes", report.shulkerBoxes());
        JsonArray items = new JsonArray();
        for (MaterialReport.Row row : report.rows()) {
            JsonObject item = new JsonObject();
            item.addProperty("id", row.id());
            item.addProperty("name", row.name());
            item.addProperty("total", row.total());
            item.addProperty("missing", row.missing());
            item.addProperty("available", row.available());
            item.addProperty("toGather", row.toGather());
            item.addProperty("stacks", row.stacks());
            item.addProperty("shulkerBoxes", row.shulkerBoxes());
            item.addProperty("stackSize", row.stackSize());
            if (row.marked()) {
                item.addProperty("markedCollected", true);
            } else if (row.collected() > 0L) {
                item.addProperty("collected", row.collected());
            }
            items.add(item);
        }
        root.add("items", items);
        MaterialReport.RawSection raw = report.raw();
        if (raw != null) {
            JsonArray rawItems = new JsonArray();
            for (MaterialReport.RawRow row : raw.raw()) {
                JsonObject item = new JsonObject();
                item.addProperty("id", row.id());
                item.addProperty("name", row.name());
                item.addProperty("need", row.need());
                item.addProperty("fromStock", row.fromStock());
                item.addProperty("toGet", row.toGet());
                rawItems.add(item);
            }
            JsonArray steps = new JsonArray();
            for (MaterialReport.StepRow row : raw.steps()) {
                JsonObject step = new JsonObject();
                step.addProperty("id", row.id());
                step.addProperty("name", row.name());
                step.addProperty("need", row.demand());
                step.addProperty("fromStock", row.fromStock());
                step.addProperty("crafts", row.crafts());
                step.addProperty("made", row.produced());
                step.addProperty("leftover", row.leftover());
                step.addProperty("recipe", row.recipe());
                steps.add(step);
            }
            root.add("raw", rawItems);
            root.add("crafting", steps);
        }
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }
}
