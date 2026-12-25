package com.jobwatcher.config;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.DocumentEndEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.MappingStartEvent;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.events.SequenceStartEvent;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

public final class LocalIntervalWriter {
    private static final String INTERVAL = "interval";
    private static final String RUN_ON_START = "runOnStart";
    private static final String UI = "ui";
    private static final String THEME = "theme";
    private static final String UI_THEME = UI + "." + THEME;
    private static final String UI_HIDDEN_COLUMNS = UI + ".hiddenColumns";
    private static final String UI_LEVEL_FILTER = UI + ".levelFilter";
    private static final String UI_COMPANY_FILTER = UI + ".companyFilter";
    private static final String BOM = "\uFEFF";
    private static final Pattern YAML_NON_LITERAL = Pattern.compile("[\\u007F-\\u009F\\u2028\\u2029\\uFFFE\\uFFFF]");
    private static final Pattern LINE_BREAK = Pattern.compile("\\r\\n|[\\r\\n\\u0085\\u2028\\u2029]");
    private static final Pattern WHITESPACE = Pattern.compile("\\p{javaWhitespace}+");
    private static final Pattern YAML_TRIVIA = Pattern.compile("(?:[ \\t\\r\\n\\u0085\\u2028\\u2029]++|#[^\\r\\n\\u0085\\u2028\\u2029]*+)*+");
    private static final Pattern FLOW_SEPARATOR = Pattern.compile("(" + YAML_TRIVIA + "),(" + YAML_TRIVIA + ")");

    private LocalIntervalWriter() { }

    public static void write(Path mainConfig, String interval) throws IOException {
        if (!ConfigLoader.isYaml(mainConfig)) throw new IOException("Интервал можно сохранить только для YAML-конфига");
        if (interval == null) throw new IOException("Некорректный интервал");
        String value = WHITESPACE.matcher(interval.strip()).replaceAll(" ");
        try {
            ConfigLoader.parseInterval(value, null);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Некорректный интервал");
        }
        writeScalar(mainConfig, INTERVAL, value, () -> null);
    }

    public static void writeRunOnStart(Path mainConfig, boolean enabled) throws IOException {
        writeRunOnStart(mainConfig, enabled, () -> null);
    }

    /** Перечитывает настройки после записи и восстанавливает прежний файл при ошибке проверки. */
    public static <T> T writeRunOnStart(Path mainConfig, boolean enabled, Reload<T> reload) throws IOException {
        if (!ConfigLoader.isYaml(mainConfig)) throw new IOException("runOnStart можно сохранить только для YAML-конфига");
        if (mainConfig.toAbsolutePath().normalize().equals(ConfigLoader.localConfigPath(mainConfig))) {
            throw new IOException("Общий и локальный YAML-конфиги должны быть разными файлами");
        }
        return writeScalar(mainConfig, RUN_ON_START, Boolean.toString(enabled), reload);
    }

    public static void writeTheme(Path mainConfig, String theme) throws IOException {
        writeTheme(mainConfig, theme, () -> null);
    }

    public static <T> T writeTheme(Path mainConfig, String theme, Reload<T> reload) throws IOException {
        requireSharedYaml(mainConfig, UI_THEME);
        try {
            AppConfig.UiSettings.validateTheme(theme);
        } catch (IllegalArgumentException ex) {
            throw new IOException(ex.getMessage());
        }
        return writeScalar(mainConfig, UI_THEME, theme, reload);
    }

    public static void writeHiddenColumns(Path mainConfig, Collection<String> hiddenColumns) throws IOException {
        requireSharedYaml(mainConfig, UI_HIDDEN_COLUMNS);
        var values = TablePreferences.normalizeHidden(hiddenColumns);
        writeLocal(mainConfig, UI_HIDDEN_COLUMNS, flowSequence(values), values, () -> null);
    }

    public static void writeLevelFilter(Path mainConfig, Collection<String> levelFilter) throws IOException {
        requireSharedYaml(mainConfig, UI_LEVEL_FILTER);
        var values = TablePreferences.normalizeLevels(levelFilter);
        writeLocal(mainConfig, UI_LEVEL_FILTER, flowSequence(values), values, () -> null);
    }

    public static void writeCompanyFilter(Path mainConfig, Collection<String> companyFilter) throws IOException {
        requireSharedYaml(mainConfig, UI_COMPANY_FILTER);
        var values = TablePreferences.normalizeCompanies(companyFilter).stream()
                .map(LocalIntervalWriter::quoteCompany).toList();
        writeLocal(mainConfig, UI_COMPANY_FILTER, flowSequence(values), values, () -> null);
    }

    private static String quoteCompany(String company) {
        String escaped = new String(JsonStringEncoder.getInstance().quoteAsString(company));
        // JSON оставляет эти символы как есть, но YAML может считать их переносом строки или отклонить.
        escaped = YAML_NON_LITERAL.matcher(escaped).replaceAll(match -> "\\\\u%04x".formatted((int) match.group().charAt(0)));
        return '"' + escaped + '"';
    }

    private static void requireSharedYaml(Path mainConfig, String key) throws IOException {
        if (!ConfigLoader.isYaml(mainConfig)) throw new IOException(key + " можно сохранить только для YAML-конфига");
        if (mainConfig.toAbsolutePath().normalize().equals(ConfigLoader.localConfigPath(mainConfig))) {
            throw new IOException("Общий и локальный YAML-конфиги должны быть разными файлами");
        }
    }

    @FunctionalInterface
    public interface Reload<T> {
        T load() throws IOException;
    }

    private static <T> T writeScalar(Path mainConfig, String key, String value, Reload<T> reload) throws IOException {
        return writeLocal(mainConfig, key, value, null, reload);
    }

    private static synchronized <T> T writeLocal(Path mainConfig, String key, String value, List<String> values,
                                                 Reload<T> reload) throws IOException {
        Path local = ConfigLoader.localConfigPath(mainConfig).toAbsolutePath();
        String original = readLocal(local);
        String updated = update(original == null ? "" : original, key, value, values);
        boolean changed = !updated.equals(original);
        if (changed) replaceAtomically(local, updated);
        try {
            return reload.load();
        } catch (IOException | RuntimeException ex) {
            if (changed) {
                try {
                    // Не затираем правки, сделанные другим процессом после нашей записи.
                    if (!updated.equals(readLocal(local))) throw new IOException();
                    if (original == null) Files.delete(local);
                    else replaceAtomically(local, original);
                } catch (IOException | RuntimeException ignored) {
                    throw new RollbackException();
                }
            }
            throw ex;
        }
    }

    public static final class RollbackException extends IOException {
        private RollbackException() { super("Не удалось восстановить локальный YAML-конфиг после ошибки проверки"); }
    }

    private static String readLocal(Path local) throws IOException {
        if (Files.isSymbolicLink(local)) throw new IOException("Локальный YAML-конфиг является символической ссылкой");
        try {
            return Files.readString(local, StandardCharsets.UTF_8);
        } catch (NoSuchFileException ex) {
            return null;
        }
    }

    private static String update(String original, String key, String value, List<String> values) throws IOException {
        String bom = original.startsWith(BOM) ? BOM : "";
        String text = original.substring(bom.length());
        Layout layout = inspect(text, key, values != null);
        ScalarEvent scalar = layout.scalar();
        if (scalar != null) return bom + replaceScalar(text, key, value, scalar);

        var breaks = LINE_BREAK.matcher(text);
        String newline = breaks.find() ? breaks.group() : "\n";
        if (layout.sequence() != null) return bom + replaceSequence(text, key, values, layout.sequence(), newline);
        Mark root = layout.root();
        int rootIndent = root == null ? 0 : root.getColumn();
        String entry = key + ": " + value;
        if (isUiKey(key)) {
            String uiEntry = key.substring(UI.length() + 1) + ": " + value;
            if (layout.uiMapping() != null) {
                var mapping = layout.uiMapping();
                if (mapping.isFlow()) return bom + insertFlowEntry(text, mapping.getStartMark(), uiEntry, layout.uiHasKeys());
                int start = offset(text, mapping.getStartMark());
                String indent = " ".repeat(mapping.getStartMark().getColumn());
                return bom + insert(text, start, uiEntry + newline + indent);
            }
            if (layout.emptyUi() != null) {
                if (layout.rootFlow()) return bom + replaceScalar(text, key, "{" + uiEntry + "}", layout.emptyUi());
                int start = offset(text, layout.emptyUi().getEndMark());
                String child = " ".repeat(rootIndent + 2) + uiEntry + newline;
                if (breaks.find(start)) return bom + insert(text, breaks.end(), child);
                return bom + text + newline + child;
            }
            if (layout.rootFlow()) return bom + insertFlowEntry(text, root, UI + ": {" + uiEntry + "}", layout.rootHasKeys());
            entry = UI + ":" + newline + " ".repeat(rootIndent + 2) + uiEntry;
        }
        entry = " ".repeat(rootIndent) + entry + newline;
        if (layout.documentEnd() != null) {
            int position = offset(text, layout.documentEnd());
            return bom + text.substring(0, position) + entry + text.substring(position);
        }
        boolean endsWithBreak = !text.isEmpty() && LINE_BREAK.matcher(text.substring(text.length() - 1)).matches();
        if (!endsWithBreak && layout.blockAtEof()) {
            // Перевод строки в конце файла изменил бы значение последнего блочного скаляра.
            int position = offset(text, root) - root.getColumn();
            return bom + text.substring(0, position) + entry + text.substring(position);
        }
        return bom + text + (text.isEmpty() || endsWithBreak ? "" : newline) + entry;
    }

    private static String replaceScalar(String text, String key, String value, ScalarEvent scalar) throws IOException {
        int start = offset(text, scalar.getStartMark());
        if (isEmpty(scalar)) {
            // У пустого значения метка SnakeYAML указывает сразу за двоеточием.
            if (start == 0 || text.charAt(start - 1) != ':') throw unsupported(key);
            return insert(text, start, " " + value);
        }
        return text.substring(0, start) + styledScalar(key, value, scalar) + text.substring(offset(text, scalar.getEndMark()));
    }

    private static String styledScalar(String key, String value, ScalarEvent scalar) throws IOException {
        return switch (scalar.getScalarStyle()) {
            case PLAIN -> value;
            case SINGLE_QUOTED -> "'" + value + "'";
            case DOUBLE_QUOTED -> "\"" + value + "\"";
            default -> throw unsupported(key);
        };
    }

    private static String flowSequence(List<String> values) {
        return "[" + String.join(", ", values) + "]";
    }

    private static String renderSequenceItem(String key, String value, ScalarEvent item) throws IOException {
        return UI_COMPANY_FILTER.equals(key) ? value : styledScalar(key, value, item);
    }

    private static String replaceSequence(String text, String key, List<String> values, SequenceLayout layout,
                                          String newline) throws IOException {
        return layout.start().isFlow() ? replaceFlowSequence(text, key, values, layout)
                : replaceBlockSequence(text, key, values, layout, newline);
    }

    private static String replaceFlowSequence(String text, String key, List<String> values, SequenceLayout layout)
            throws IOException {
        int start = offset(text, layout.start().getEndMark());
        int end = offset(text, layout.end()) - 1;
        var items = layout.items();
        var result = new StringBuilder(text.substring(0, start));
        int position = start;
        if (items.isEmpty()) result.append(String.join(", ", values));
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            int itemStart = offset(text, item.getStartMark());
            String gap = text.substring(position, itemStart);
            if (i > 0 && i >= values.size()) gap = withoutComma(gap, key);
            result.append(gap);
            if (i < values.size()) result.append(renderSequenceItem(key, values.get(i), item));
            position = offset(text, item.getEndMark());
        }
        if (!items.isEmpty() && values.size() > items.size()) {
            result.append(", ").append(String.join(", ", values.subList(items.size(), values.size())));
        }
        String tail = text.substring(position, end);
        if (values.size() < items.size() && !YAML_TRIVIA.matcher(tail).matches()) tail = withoutComma(tail, key);
        return result.append(tail).append(text, end, text.length()).toString();
    }

    private static String withoutComma(String text, String key) throws IOException {
        var separator = FLOW_SEPARATOR.matcher(text);
        if (!separator.matches()) throw unsupported(key);
        String before = separator.group(1);
        String after = separator.group(2);
        // Запятая могла отделять комментарий от скаляра без пробела.
        return before + (before.isEmpty() && after.startsWith("#") ? " " : "") + after;
    }

    private static String replaceBlockSequence(String text, String key, List<String> values, SequenceLayout layout,
                                               String newline) throws IOException {
        int indent = layout.start().getStartMark().getColumn();
        String prefix = " ".repeat(indent) + "-";
        var result = new StringBuilder(text.length());
        int position = 0;
        if (values.isEmpty()) {
            int colon = offset(text, layout.keyEnd());
            while (colon < text.length() && text.charAt(colon) == ' ') colon++;
            if (colon == text.length() || text.charAt(colon) != ':') throw unsupported(key);
            result.append(text, 0, ++colon).append(" []");
            position = colon;
        }
        var breaks = LINE_BREAK.matcher(text);
        var items = layout.items();
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            int itemStart = offset(text, item.getStartMark());
            int itemEnd = offset(text, item.getEndMark());
            int lineStart = itemStart - item.getStartMark().getColumn();
            boolean hasBreak = breaks.find(itemEnd);
            int lineEnd = hasBreak ? breaks.start() : text.length();
            int nextLine = hasBreak ? breaks.end() : lineEnd;
            boolean addItems = i == items.size() - 1 && values.size() > items.size();
            if (i < values.size()) {
                result.append(text, position, itemStart);
                if (isEmpty(item) && itemStart == lineStart + prefix.length()) result.append(' ');
                result.append(renderSequenceItem(key, values.get(i), item));
                position = itemEnd;
            } else {
                if (lineStart < position || !text.startsWith(prefix, lineStart)
                        || !YAML_TRIVIA.matcher(text.substring(itemEnd, lineEnd)).matches()) throw unsupported(key);
                result.append(text, position, lineStart);
                if (!text.substring(itemEnd, lineEnd).isBlank()) {
                    result.append(" ".repeat(indent)).append(text, itemEnd, nextLine);
                }
                position = nextLine;
            }
            if (addItems) {
                result.append(text, position, nextLine);
                if (!hasBreak) result.append(newline);
                for (String value : values.subList(items.size(), values.size())) {
                    result.append(prefix).append(' ').append(value).append(newline);
                }
                position = nextLine;
            }
        }
        return result.append(text, position, text.length()).toString();
    }

    private static String insertFlowEntry(String text, Mark start, String entry, boolean hasKeys) {
        return insert(text, offset(text, start) + 1, entry + (hasKeys ? ", " : ""));
    }

    private static String insert(String text, int start, String entry) {
        return text.substring(0, start) + entry + text.substring(start);
    }

    private static boolean isUiKey(String key) { return key.startsWith(UI + "."); }

    private static Layout inspect(String text, String target, boolean listTarget) throws IOException {
        var options = new LoaderOptions();
        options.setCodePointLimit(1_048_576);
        int documents = 0;
        int depth = 0;
        String key = null;
        var keys = new HashSet<String>();
        var uiKeys = new HashSet<String>();
        boolean nested = isUiKey(target);
        String targetKey = nested ? target.substring(UI.length() + 1) : target;
        Mark root = null;
        boolean rootFlow = false;
        Mark documentEnd = null;
        ScalarEvent targetValue = null;
        ScalarEvent emptyUi = null;
        MappingStartEvent uiMapping = null;
        boolean insideUi = false;
        Mark blockEnd = null;
        Mark keyEnd = null;
        SequenceStartEvent sequenceStart = null;
        Mark sequenceEnd = null;
        var sequenceItems = new ArrayList<ScalarEvent>();
        try {
            for (Event event : new Yaml(options).parse(new StringReader(text))) {
                if (event.is(Event.ID.DocumentStart) && ++documents > 1) throw unsupported(target);
                if (event instanceof DocumentEndEvent end && end.getExplicit()) documentEnd = end.getStartMark();
                if (event.is(Event.ID.Alias) || event instanceof NodeEvent node && node.getAnchor() != null) {
                    throw unsupported(target);
                }
                if (event instanceof CollectionStartEvent collection) {
                    if (collection.getTag() != null || depth == 64) throw unsupported(target);
                    if (depth == 0) {
                        if (!(collection instanceof MappingStartEvent) || (!nested && collection.isFlow())) throw unsupported(target);
                        root = collection.getStartMark();
                        rootFlow = collection.isFlow();
                    } else if (depth == 1) {
                        if (key == null || target.equals(key)) throw unsupported(target);
                        if (nested && UI.equals(key)) {
                            if (!(collection instanceof MappingStartEvent mapping)) throw unsupported(target);
                            uiMapping = mapping;
                            insideUi = true;
                        }
                        key = null;
                    } else if (insideUi && depth == 2) {
                        if (key == null) throw unsupported(target);
                        if (targetKey.equals(key)) {
                            if (!listTarget || !(collection instanceof SequenceStartEvent sequence)) throw unsupported(target);
                            sequenceStart = sequence;
                        }
                        key = null;
                    } else if (sequenceStart != null && sequenceEnd == null) {
                        throw unsupported(target);
                    }
                    depth++;
                } else if (event.is(Event.ID.MappingEnd) || event.is(Event.ID.SequenceEnd)) {
                    if (depth == 3 && sequenceStart != null && sequenceEnd == null) sequenceEnd = event.getEndMark();
                    depth--;
                    if (depth == 1) insideUi = false;
                } else if (event instanceof ScalarEvent scalar) {
                    if (scalar.getTag() != null) throw unsupported(target);
                    if (depth == 0 && !isEmpty(scalar)) throw unsupported(target);
                    if (depth == 1 || insideUi && depth == 2) {
                        if (key == null) {
                            key = scalar.getValue();
                            if (!(insideUi ? uiKeys : keys).add(key)) throw unsupported(target);
                            if (insideUi && targetKey.equals(key)) keyEnd = scalar.getEndMark();
                        } else {
                            if (nested && depth == 1 && UI.equals(key)) {
                                if (!isEmpty(scalar)) throw unsupported(target);
                                emptyUi = scalar;
                            } else if (nested ? insideUi && targetKey.equals(key) : target.equals(key)) {
                                if (isMultiline(scalar) || listTarget && !isEmpty(scalar)
                                        && !(scalar.isPlain() && ("~".equals(scalar.getValue()) || "null".equalsIgnoreCase(scalar.getValue())))) {
                                    throw unsupported(target);
                                }
                                targetValue = scalar;
                            }
                            key = null;
                        }
                    } else if (sequenceStart != null && sequenceEnd == null) {
                        if (isMultiline(scalar) || scalar.isLiteral() || scalar.isFolded()) throw unsupported(target);
                        sequenceItems.add(scalar);
                    }
                    if (scalar.isLiteral() || scalar.isFolded()) {
                        blockEnd = scalar.getEndMark();
                    }
                }
            }
        } catch (YAMLException | IllegalArgumentException ex) {
            // Ошибка парсера может содержать текст файла, включая секреты.
            throw unsupported(target);
        }
        return new Layout(root, documentEnd, targetValue, blockEnd != null && offset(text, blockEnd) == text.length(),
                rootFlow, !keys.isEmpty(), uiMapping, !uiKeys.isEmpty(), emptyUi,
                sequenceStart == null ? null : new SequenceLayout(keyEnd, sequenceStart, sequenceEnd, sequenceItems));
    }

    private static boolean isMultiline(ScalarEvent scalar) {
        return scalar.getStartMark().getLine() != scalar.getEndMark().getLine();
    }

    private static boolean isEmpty(ScalarEvent scalar) {
        return scalar.getStartMark().getIndex() == scalar.getEndMark().getIndex();
    }

    private static int offset(String text, Mark mark) {
        // SnakeYAML считает кодовые точки, String — единицы UTF-16.
        return text.offsetByCodePoints(0, mark.getIndex());
    }

    private static IOException unsupported(String key) {
        return new IOException("Не удалось обновить " + key + ": проверьте синтаксис и структуру локального YAML-конфига");
    }

    private static void replaceAtomically(Path local, String contents) throws IOException {
        Path temp = Files.createTempFile(local.getParent(), ".job-watcher-", ".tmp");
        try {
            Files.writeString(temp, contents, StandardCharsets.UTF_8);
            Files.move(temp, local, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    private record Layout(Mark root, Mark documentEnd, ScalarEvent scalar, boolean blockAtEof,
                          boolean rootFlow, boolean rootHasKeys, MappingStartEvent uiMapping,
                          boolean uiHasKeys, ScalarEvent emptyUi, SequenceLayout sequence) { }

    private record SequenceLayout(Mark keyEnd, SequenceStartEvent start, Mark end, List<ScalarEvent> items) { }
}
